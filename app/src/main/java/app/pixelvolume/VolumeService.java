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
import android.view.accessibility.AccessibilityWindowInfo;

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
    /** Last time a volume key we handled changed the volume (uptime ms). */
    private long lastKeyChange;
    private static final String CLOSE_REASON = "pixelvolume";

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
                if (CLOSE_REASON.equals(i.getStringExtra("reason"))) {
                    return; // our own, sent to close ColorOS's volume window
                }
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
                lastKeyChange = SystemClock.uptimeMillis();
                Log.i(TAG, "take " + KeyEvent.keyCodeToString(k) + " stream " + audio.keyStream());
                if (e.getRepeatCount() == 0) {
                    startPress(k);
                }
                // ColorOS adds its own volume window for every physical press (locked or not)
                panel.coverColorOs();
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
        boolean first = SystemClock.uptimeMillis() - heldSince < 200;
        audio.adjust(stream, dir, () -> {
            lastKeyChange = SystemClock.uptimeMillis();
            if (first && Shell.ready()) {
                // ColorOS shows its window right after this change; close it before it gets on screen.
                h.postDelayed(() -> Shell.closeSystemDialogs(CLOSE_REASON), 30);
            }
            panel.show(stream);
            sheet.refresh();
        });
    }

    /** Whether ColorOS's own volume window is on screen. Blocking; call off the main thread. */
    Boolean colorOsDialogShowing() {
        if (!Shell.ready()) {
            return null;
        }
        String out = Shell.exec("dumpsys window windows | grep -c ' OplusVolumeDialogImpl}'");
        return out == null ? null : !out.trim().equals("0");
    }

    /** adb test hook: one key press worth of change, exactly like a real key. */
    void testAdjust(int dir) {
        heldStream = audio.keyStream();
        heldKey = dir > 0 ? KeyEvent.KEYCODE_VOLUME_UP : KeyEvent.KEYCODE_VOLUME_DOWN;
        panel.show(heldStream);
        step();
        heldKey = 0;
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
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                && (e.getWindowChanges() & AccessibilityEvent.WINDOWS_CHANGE_ADDED) != 0
                && SystemClock.uptimeMillis() - lastKeyChange < 1500) {
            closeColorOsWindow(e.getWindowId());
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

    /**
     * ColorOS SystemUI watches the raw volume keys (OplusKeyEventManager, ahead of the accessibility filter) and
     * shows its own volume window when the next volume change comes in. We can't stop that, so close it as soon
     * as it appears. Only system windows from SystemUI that look like the volume dialog are touched.
     */
    private void closeColorOsWindow(int windowId) {
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.getId() != windowId || w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) {
                    continue;
                }
                AccessibilityNodeInfo root = w.getRoot();
                CharSequence pkg = root != null ? root.getPackageName() : null;
                CharSequence title = w.getTitle();
                String id = root != null ? root.getViewIdResourceName() : null;
                boolean volume = (title != null && title.toString().toLowerCase(java.util.Locale.ROOT).contains("volume"))
                        || (id != null && id.toLowerCase(java.util.Locale.ROOT).contains("volume"));
                Log.i(TAG, "window added: " + title + " pkg " + pkg + " id " + id + " -> " + (volume ? "close" : "keep"));
                if (volume && pkg != null && "com.android.systemui".contentEquals(pkg) && Shell.ready()) {
                    Shell.closeSystemDialogs(CLOSE_REASON);
                }
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "closeColorOsWindow failed", t);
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
