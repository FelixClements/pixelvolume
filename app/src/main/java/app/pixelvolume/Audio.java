package app.pixelvolume;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Volume and ringer changes. AudioManager calls block for tens of milliseconds on this phone, so they run on
 * one background thread; slider drags are coalesced so only the latest value is applied.
 */
final class Audio {
    static final String TAG = "PixelVolume";

    final AudioManager am;
    private final Context ctx;
    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private int pendingStream = -1;
    private int pendingIndex;
    private boolean setQueued;
    private int adjustsQueued;

    Audio(Context c) {
        ctx = c;
        am = c.getSystemService(AudioManager.class);
    }

    int get(int stream) {
        return am.getStreamVolume(stream);
    }

    int min(int stream) {
        return am.getStreamMinVolume(stream);
    }

    int max(int stream) {
        return am.getStreamMaxVolume(stream);
    }

    float fraction(int stream) {
        int min = min(stream);
        int max = max(stream);
        return max <= min ? 0f : (get(stream) - min) / (float) (max - min);
    }

    int indexFor(int stream, float f) {
        int min = min(stream);
        int max = max(stream);
        return min + Math.round(f * (max - min));
    }

    /** One key press worth of volume change, without the system volume UI. */
    void adjust(int stream, int direction, Runnable done) {
        synchronized (lock) {
            if (adjustsQueued >= 2) {
                return; // key repeat faster than the audio service; drop
            }
            adjustsQueued++;
        }
        ex.execute(() -> {
            try {
                am.adjustStreamVolume(stream, direction, 0);
                Log.i(TAG, "adjust " + stream + " " + direction + " -> " + am.getStreamVolume(stream) + "/" + am.getStreamMaxVolume(stream));
            } catch (Throwable t) {
                Log.w(TAG, "adjust failed", t);
            }
            synchronized (lock) {
                adjustsQueued--;
            }
            if (done != null) {
                main.post(done);
            }
        });
    }

    /** Sets a stream to an absolute index; repeated calls before the first one runs keep only the latest. */
    void set(int stream, int index) {
        synchronized (lock) {
            if (pendingStream != -1 && pendingStream != stream) {
                flushLocked();
            }
            pendingStream = stream;
            pendingIndex = index;
            if (setQueued) {
                return;
            }
            setQueued = true;
        }
        ex.execute(() -> {
            int s;
            int i;
            synchronized (lock) {
                s = pendingStream;
                i = pendingIndex;
                pendingStream = -1;
                setQueued = false;
            }
            if (s != -1) {
                apply(s, i);
            }
        });
    }

    private void flushLocked() {
        int s = pendingStream;
        int i = pendingIndex;
        pendingStream = -1;
        ex.execute(() -> apply(s, i));
    }

    private void apply(int stream, int index) {
        try {
            if (am.getStreamVolume(stream) != index) {
                am.setStreamVolume(stream, index, 0);
            }
        } catch (SecurityException e) {
            // Turning the ringer all the way down can need Do Not Disturb access.
            Log.w(TAG, "setStreamVolume " + stream + " " + index + " denied", e);
        } catch (Throwable t) {
            Log.w(TAG, "setStreamVolume failed", t);
        }
    }

    boolean canSilence() {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        return nm != null && nm.isNotificationPolicyAccessGranted();
    }

    void setRinger(int mode, Runnable done) {
        ex.execute(() -> {
            try {
                am.setRingerMode(mode);
            } catch (Throwable t) {
                Log.w(TAG, "setRingerMode " + mode + " failed", t);
            }
            if (done != null) {
                main.post(done);
            }
        });
    }

    /** In a phone or VoIP call the keys change call volume, like on a Pixel. */
    boolean inCall() {
        int mode = am.getMode();
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                || mode == AudioManager.MODE_CALL_SCREENING || mode == AudioManager.MODE_CALL_REDIRECT
                || mode == AudioManager.MODE_COMMUNICATION_REDIRECT;
    }

    /** Phone ringing, or an alarm / ringtone sounding: the system (or the alarm app) should get the key. */
    boolean somethingRinging() {
        if (am.getMode() == AudioManager.MODE_RINGTONE) {
            return true;
        }
        try {
            for (AudioPlaybackConfiguration c : am.getActivePlaybackConfigurations()) {
                int usage = c.getAudioAttributes().getUsage();
                if (usage == AudioAttributes.USAGE_ALARM || usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** The stream the volume keys should change right now. */
    int keyStream() {
        return inCall() ? AudioManager.STREAM_VOICE_CALL : AudioManager.STREAM_MUSIC;
    }
}
