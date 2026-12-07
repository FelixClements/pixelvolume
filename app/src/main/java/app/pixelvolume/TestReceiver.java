package app.pixelvolume;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;

/** adb-only (DUMP permission) hooks for screenshots: SHOW, DRAWER, SHEET, EXPAND, HIDE. */
public class TestReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        VolumeService s = VolumeService.instance;
        if (s == null || i.getAction() == null) {
            return;
        }
        switch (i.getAction()) {
            case "app.pixelvolume.SHOW":
                s.panel().show(i.getIntExtra("stream", AudioManager.STREAM_MUSIC));
                break;
            case "app.pixelvolume.DRAWER":
                s.panel().show(AudioManager.STREAM_MUSIC);
                s.panel().openDrawer();
                break;
            case "app.pixelvolume.SHEET":
                s.sheet().show();
                if (i.getBooleanExtra("expand", false)) {
                    s.sheet().expandForTest();
                }
                break;
            case "app.pixelvolume.ADJUST":
                s.testAdjust(i.getIntExtra("dir", AudioManager.ADJUST_RAISE));
                break;
            case "app.pixelvolume.HIDE":
                s.panel().hide();
                s.sheet().dismiss();
                break;
            default:
                break;
        }
    }
}
