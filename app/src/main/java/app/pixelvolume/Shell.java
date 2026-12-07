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

    static void background(Runnable r) {
        EX.execute(r);
    }

    /** One-time permissions this app needs (Do Not Disturb access, so the ringer can be muted); idempotent. */
    static void grantAll(String pkg) {
        exec("cmd notification allow_dnd " + pkg);
    }
}
