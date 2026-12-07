package app.pixelvolume;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

/** Setup screen: what is ready, the on/off switch, and test buttons. */
public class MainActivity extends Activity {
    private TextView info;
    private Switch enabled;
    private Switch camera;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        Ui.init(this);
        int pad = Ui.dp(24);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad * 3, pad, pad);

        TextView title = new TextView(this);
        title.setText("Pixel Volume");
        title.setTextSize(28);
        root.addView(title);

        info = new TextView(this);
        info.setTextSize(16);
        info.setPadding(0, pad, 0, pad);
        root.addView(info);

        enabled = new Switch(this);
        enabled.setText("Use the Pixel volume panel");
        enabled.setTextSize(16);
        root.addView(enabled);

        camera = new Switch(this);
        camera.setText("Camera apps keep the volume keys (shutter)");
        camera.setTextSize(16);
        root.addView(camera);

        Button shizuku = new Button(this);
        shizuku.setText("Grant Shizuku access");
        shizuku.setOnClickListener(v -> {
            try {
                Shizuku.requestPermission(1);
            } catch (Throwable ignored) {
            }
        });
        root.addView(shizuku);

        Button setup = new Button(this);
        setup.setText("Finish setup with Shizuku");
        setup.setOnClickListener(v -> Shell.background(() -> {
            if (Shell.ready()) {
                String me = getPackageName() + "/" + VolumeService.class.getName();
                String cur = Shell.exec("settings get secure enabled_accessibility_services");
                cur = cur == null ? "" : cur.trim();
                if (!cur.contains(me)) {
                    // append, never replace: other accessibility services must stay on
                    String next = cur.isEmpty() || cur.equals("null") ? me : cur + ":" + me;
                    Shell.exec("settings put secure enabled_accessibility_services '" + next + "'");
                    Shell.exec("settings put secure accessibility_enabled 1");
                }
                Shell.grantAll(getPackageName());
            }
            runOnUiThread(this::refresh);
            info.postDelayed(this::refresh, 1500);
        }));
        root.addView(setup);

        Button a11y = new Button(this);
        a11y.setText("Accessibility settings");
        a11y.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(a11y);

        Button test = new Button(this);
        test.setText("Show the panel");
        test.setOnClickListener(v -> {
            VolumeService s = VolumeService.instance;
            if (s != null) {
                s.panel().show(android.media.AudioManager.STREAM_MUSIC);
            }
        });
        root.addView(test);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
        boolean night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        if (!night) {
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(light, light);
        }
        Shizuku.addRequestPermissionResultListener((c, r) -> runOnUiThread(this::refresh));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean running;
        boolean granted = false;
        try {
            running = Shizuku.pingBinder();
            granted = running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            running = false;
        }
        String list = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        String me = new ComponentName(this, VolumeService.class).flattenToString();
        boolean service = list != null && list.contains(me);
        boolean dnd = getSystemService(NotificationManager.class).isNotificationPolicyAccessGranted();
        info.setText("Volume service: " + yes(service)
                + "\nDo Not Disturb access (for Mute): " + yes(dnd)
                + "\nShizuku running: " + yes(running) + ", access: " + yes(granted)
                + "\n\nPress a volume key to see the panel. Keys change media volume (call volume during a call)."
                + " Tap the round button on top for ring / vibrate / mute, and the dots below the slider for all volumes."
                + "\n\nNothing in ColorOS is changed: turn the switch off, or stop this app, and the ColorOS volume panel is back straight away.");
        enabled.setOnCheckedChangeListener(null);
        enabled.setChecked(VolumeService.enabled(this));
        enabled.setOnCheckedChangeListener((b, on) -> {
            VolumeService.prefs(this).edit().putBoolean("enabled", on).apply();
            VolumeService s = VolumeService.instance;
            if (s != null) {
                s.applyEnabled();
            }
        });
        camera.setOnCheckedChangeListener(null);
        camera.setChecked(VolumeService.prefs(this).getBoolean("camera", true));
        camera.setOnCheckedChangeListener((b, on) -> VolumeService.prefs(this).edit().putBoolean("camera", on).apply());
    }

    private static String yes(boolean b) {
        return b ? "yes" : "no";
    }
}
