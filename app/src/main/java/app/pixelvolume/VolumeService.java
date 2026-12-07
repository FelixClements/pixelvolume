package app.pixelvolume;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.view.KeyEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.HashSet;
import java.util.Set;

/**
 * Takes the volume keys (screen on, including the lock screen), changes the volume itself without the system
 * UI and shows the Pixel panel instead. Nothing is changed in the system: if this service stops or is turned
 * off, the keys simply reach ColorOS again and its own panel comes back.
 */
public class VolumeService extends AccessibilityService {
    static final String TAG = Audio.TAG;
    static VolumeService instance;

    private final Handler h = new Handler(Looper.getMainLooper());
    private Audio audio;
    private Panel panel;
    private Sheet sheet;
    private PowerManager pm;
    private final Set<String> cameras = new HashSet<>();

    /** Keys whose DOWN we consumed, so their UP is consumed too (and the others pass through untouched). */
    private final Set<Integer> consumed = new HashSet<>();
    private int heldKey;
    private int heldStream;
    private long heldSince;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("volume", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("enabled", true);
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                stopRepeat();
                panel.hideNow();
                sheet.dismissNow();
            } else if (Intent.ACTION_CLOSE_SYSTEM_DIALOGS.equals(a)) {
                panel.hide();
                sheet.dismiss();
            } else {
                // volume or ringer changed somewhere (our own changes, other apps, Bluetooth)
                if (panel.isShowing()) {
                    panel.refresh(true);
                }
                sheet.refresh();
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        instance = this;
        Ui.init(this);
        audio = new Audio(this);
        panel = new Panel(this, audio);
        sheet = new Sheet(this, audio);
        pm = getSystemService(PowerManager.class);
        loadCameras();
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
        f.addAction("android.media.VOLUME_CHANGED_ACTION");
        f.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
        f.addAction("android.media.INTERNAL_RINGER_MODE_CHANGED_ACTION");
        registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        applyEnabled();
        Log.i(TAG, "service connected, enabled=" + enabled(this));
    }

    Sheet sheet() {
        return sheet;
    }

    Panel panel() {
        return panel;
    }

    /** Only asks for key events while the panel is switched on; otherwise the keys don't come through us at all. */
    void applyEnabled() {
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) {
            return;
        }
        if (enabled(this)) {
            info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        } else {
            info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            stopRepeat();
            consumed.clear();
            if (panel != null) {
                panel.hideNow();
                sheet.dismissNow();
            }
        }
        setServiceInfo(info);
    }

    /** Apps that use the volume keys as a shutter. */
    private void loadCameras() {
        cameras.clear();
        String[] actions = {MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE,
                MediaStore.INTENT_ACTION_VIDEO_CAMERA, MediaStore.ACTION_IMAGE_CAPTURE, MediaStore.ACTION_VIDEO_CAPTURE};
        for (String a : actions) {
            try {
                for (ResolveInfo ri : getPackageManager().queryIntentActivities(new Intent(a), 0)) {
                    cameras.add(ri.activityInfo.packageName);
                }
            } catch (Throwable ignored) {
            }
        }
        cameras.add("com.oplus.camera");
        cameras.add("com.google.android.GoogleCamera");
        Log.i(TAG, "camera apps: " + cameras);
    }

    private String frontPackage() {
        try {
            AccessibilityNodeInfo n = getRootInActiveWindow();
            if (n != null) {
                CharSequence p = n.getPackageName();
                return p == null ? null : p.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Why the key should go to the system / app as usual instead of our panel (null = it is ours). */
    private String passReason() {
        if (!pm.isInteractive()) {
            return "screen off"; // screen off: music volume, and whatever ColorOS does, stay as they are
        }
        if (audio.somethingRinging()) {
            return "ringing"; // ringing phone / alarm: let the system silence it or the alarm app snooze
        }
        if (prefs(this).getBoolean("camera", true)) {
            String front = frontPackage();
            if (front != null && cameras.contains(front)) {
                return "camera " + front; // shutter / zoom in camera apps
            }
        }
        return null;
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k != KeyEvent.KEYCODE_VOLUME_UP && k != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false;
        }
        try {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                String why = enabled(this) ? passReason() : "switched off";
                if (why != null) {
                    Log.i(TAG, "pass " + KeyEvent.keyCodeToString(k) + ": " + why);
                    consumed.remove(k);
                    return false;
                }
                consumed.add(k);
                Log.i(TAG, "take " + KeyEvent.keyCodeToString(k) + " stream " + audio.keyStream());
                if (e.getRepeatCount() == 0) {
                    startPress(k);
                }
                return true;
            } else if (e.getAction() == KeyEvent.ACTION_UP) {
                if (consumed.remove(k)) {
                    if (heldKey == k) {
                        stopRepeat();
                    }
                    return true;
                }
                return false;
            }
        } catch (Throwable t) {
            // Never let an exception here take the keys away (or crash the service).
            Log.w(TAG, "key handling failed", t);
            consumed.remove(k);
        }
        return false;
    }

    private final Runnable repeat = new Runnable() {
        @Override
        public void run() {
            if (heldKey == 0) {
                return;
            }
            // safety: give up if the screen went off or the key-up got lost
            if (!pm.isInteractive() || SystemClock.uptimeMillis() - heldSince > 15000) {
                stopRepeat();
                return;
            }
            step();
            h.postDelayed(this, ViewConfiguration.getKeyRepeatDelay());
        }
    };

    private void startPress(int key) {
        stopRepeat();
        heldKey = key;
        heldSince = SystemClock.uptimeMillis();
        heldStream = audio.keyStream();
        panel.show(heldStream);
        step();
        h.postDelayed(repeat, ViewConfiguration.getKeyRepeatTimeout());
    }

    private void step() {
        int dir = heldKey == KeyEvent.KEYCODE_VOLUME_UP ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER;
        int stream = heldStream;
        audio.adjust(stream, dir, () -> {
            panel.show(stream);
            sheet.refresh();
        });
    }

    private void stopRepeat() {
        heldKey = 0;
        h.removeCallbacks(repeat);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (panel == null) {
            return;
        }
        if (e.getEventType() == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            CharSequence pkg = e.getPackageName();
            if (pkg != null && "com.android.systemui".contentEquals(pkg)) {
                AccessibilityNodeInfo src = e.getSource();
                String id = src != null ? src.getViewIdResourceName() : null;
                if (id != null && (id.endsWith(":id/home") || id.endsWith(":id/recent_apps") || id.endsWith(":id/back"))) {
                    panel.hide();
                    sheet.dismiss();
                }
            }
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        teardown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        teardown();
        super.onDestroy();
    }

    private void teardown() {
        stopRepeat();
        try {
            unregisterReceiver(receiver);
        } catch (Throwable ignored) {
        }
        if (panel != null) {
            panel.destroy();
        }
        if (sheet != null) {
            sheet.dismissNow();
        }
        instance = null;
    }
}
