package app.pixelvolume;

import android.content.pm.PackageManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/** Runs things as the shell user through Shizuku. */
final class Shell {
    static final String TAG = "PixelVolume";

    private static final ExecutorService EX = Executors.newSingleThreadExecutor();
    private static Process sh;
    private static OutputStream shIn;

    static boolean ready() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Process newProcess(String... cmd) throws ReflectiveOperationException {
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null, cmd, null, null);
    }

    /** Fire-and-forget command on a long-lived shell, so it starts fast. */
    static void run(String cmd) {
        EX.execute(() -> {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    if (sh == null) {
                        sh = newProcess("sh");
                        shIn = sh.getOutputStream();
                        drain(sh.getInputStream());
                        drain(sh.getErrorStream());
                    }
                    shIn.write((cmd + "\n").getBytes(StandardCharsets.UTF_8));
                    shIn.flush();
                    return;
                } catch (Throwable t) {
                    Log.w(TAG, "shell run failed: " + cmd, t);
                    sh = null;
                }
            }
        });
    }

    private static void drain(InputStream in) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[4096];
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    Log.d(TAG, "sh: " + new String(buf, 0, n, StandardCharsets.UTF_8).trim());
                }
            } catch (Throwable ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /** Blocking command with output. Call off the main thread. */
    static String exec(String cmd) {
        try {
            Process p = newProcess("sh", "-c", cmd);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            p.waitFor();
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (Throwable t) {
            Log.w(TAG, "exec failed: " + cmd, t);
            return null;
        }
    }

    private static final ExecutorService FAST = Executors.newSingleThreadExecutor();
    private static Object activityManager;
    private static Method broadcast;

    /**
     * Sends ACTION_CLOSE_SYSTEM_DIALOGS (with our own "reason") as the shell user, straight through the Shizuku
     * binder, which takes a few ms instead of the ~100 ms of spawning `am`. Falls back to `am` if the hidden
     * IActivityManager call can't be made.
     */
    static void closeSystemDialogs(String reason) {
        FAST.execute(() -> {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
                    .addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra("reason", reason);
            try {
                if (broadcast == null) {
                    android.os.IBinder b = new rikka.shizuku.ShizukuBinderWrapper(
                            rikka.shizuku.SystemServiceHelper.getSystemService("activity"));
                    activityManager = Class.forName("android.app.IActivityManager$Stub")
                            .getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
                    for (Method m : activityManager.getClass().getMethods()) {
                        if (m.getName().equals("broadcastIntentWithFeature")) {
                            broadcast = m;
                        }
                    }
                }
                Class<?>[] types = broadcast.getParameterTypes();
                Object[] args = new Object[types.length];
                // ints in order: resultCode, appOp (OP_NONE), userId
                int[] ints = {0, -1, android.os.Process.myUid() / 100000};
                int n = 0;
                for (int k = 0; k < types.length; k++) {
                    Class<?> t = types[k];
                    if (t == android.content.Intent.class) {
                        args[k] = i;
                    } else if (t == int.class) {
                        args[k] = n < ints.length ? ints[n++] : 0;
                    } else if (t == boolean.class) {
                        args[k] = false;
                    }
                }
                broadcast.invoke(activityManager, args);
            } catch (Throwable t) {
                Log.w(TAG, "binder broadcast failed, using am", t);
                broadcast = null;
                run("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS --es reason " + reason + " >/dev/null");
            }
        });
    }

    static void background(Runnable r) {
        EX.execute(r);
    }

    /** One-time permissions this app needs (Do Not Disturb access, so the ringer can be muted); idempotent. */
    static void grantAll(String pkg) {
        exec("cmd notification allow_dnd " + pkg);
    }
}
