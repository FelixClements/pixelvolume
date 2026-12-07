package app.pixelvolume;

import android.animation.ValueAnimator;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The Pixel "Volume panel" bottom sheet the dialog's settings button opens: horizontal sliders for every
 * stream, the first one with an expand button, then Settings / Done. Follows SystemUI's
 * volume/panel compose UI (VolumeSlider.kt, ColumnVolumeSliders.kt, BottomBarComponent.kt).
 */
final class Sheet {
    private static final PathInterpolator EMPHASIZED = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final PathInterpolator DECEL = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    private static final PathInterpolator ACCEL = new PathInterpolator(0.3f, 0f, 0.8f, 0.15f);

    private final VolumeService svc;
    private final Audio audio;
    private final WindowManager wm;
    private Root root;
    private View scrim;
    private LinearLayout card;
    private LinearLayout more;
    private ImageView expand;
    private boolean expanded;
    private boolean showing;
    private final List<Row> rows = new ArrayList<>();

    private static final class Row {
        int stream;
        Slider slider;
        int lastIndex = -1;
    }

    Sheet(VolumeService svc, Audio audio) {
        this.svc = svc;
        this.audio = audio;
        wm = svc.getSystemService(WindowManager.class);
    }

    boolean isShowing() {
        return showing;
    }

    private final class Root extends FrameLayout {
        Root(Context c) {
            super(c);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    dismiss();
                }
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
    }

    void show() {
        if (showing) {
            refresh();
            return;
        }
        showing = true;
        expanded = false;
        Pal pal = new Pal(svc);
        root = new Root(svc);
        scrim = new View(svc);
        scrim.setBackgroundColor(pal.scrim);
        scrim.setOnClickListener(v -> dismiss());
        root.addView(scrim, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));

        card = Ui.column(svc);
        card.setClickable(true); // touches on the sheet don't reach the scrim
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pal.surfaceContainer);
        float r = Ui.dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        card.setBackground(bg);
        card.setPadding(Ui.dp(24), Ui.dp(24), Ui.dp(24), Ui.dp(20));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(card, clp);

        // sliders: the stream the keys control first, the rest behind the expand button
        rows.clear();
        boolean call = audio.inCall();
        int first = call ? AudioManager.STREAM_VOICE_CALL : AudioManager.STREAM_MUSIC;
        int[] others = call
                ? new int[]{AudioManager.STREAM_MUSIC, AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_ALARM}
                : new int[]{AudioManager.STREAM_VOICE_CALL, AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_ALARM};

        LinearLayout sliders = Ui.column(svc);
        sliders.addView(sliderRow(pal, first, true), Ui.lp(Ui.MATCH, Ui.WRAP));
        more = Ui.column(svc);
        for (int s : others) {
            more.addView(sliderRow(pal, s, false), Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(4), 0, 0));
        }
        more.setVisibility(View.GONE);
        sliders.addView(more, Ui.lp(Ui.MATCH, Ui.WRAP));
        card.addView(sliders, Ui.lp(Ui.MATCH, Ui.WRAP));

        // bottom bar: outlined Settings, filled Done
        LinearLayout bar = Ui.row(svc);
        bar.setMinimumHeight(Ui.dp(48));
        TextView settings = button(pal, "Settings", false);
        settings.setOnClickListener(v -> {
            dismiss();
            try {
                svc.startActivity(new Intent(Settings.ACTION_SOUND_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Throwable t) {
                Log.w(Audio.TAG, "sound settings", t);
            }
        });
        KeyguardManager km = svc.getSystemService(KeyguardManager.class);
        if (km != null && km.isKeyguardLocked()) {
            settings.setVisibility(View.INVISIBLE); // no settings from the lock screen
        }
        bar.addView(settings, Ui.lp(Ui.WRAP, Ui.dp(40)));
        bar.addView(new View(svc), Ui.lp(0, 1, 1f));
        TextView done = button(pal, "Done", true);
        done.setOnClickListener(v -> dismiss());
        bar.addView(done, Ui.lp(Ui.WRAP, Ui.dp(40)));
        card.addView(bar, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(24), 0, 0));

        // Accessibility overlays sit above the navigation bar, so stop the window right above it (when there is one).
        int height = ViewGroup.LayoutParams.MATCH_PARENT;
        try {
            android.view.WindowMetrics m = wm.getCurrentWindowMetrics();
            int nav = m.getWindowInsets().getInsets(WindowInsets.Type.navigationBars()).bottom;
            if (nav > 0) {
                height = m.getBounds().height() - nav;
            }
        } catch (Throwable ignored) {
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.setTitle("PixelVolumePanel");
        lp.setFitInsetsTypes(0);
        lp.gravity = Gravity.TOP;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.windowAnimations = 0;
        try {
            wm.addView(root, lp);
        } catch (Throwable t) {
            Log.w(Audio.TAG, "sheet addView failed", t);
            showing = false;
            root = null;
            return;
        }
        refresh();
        root.setFocusableInTouchMode(true);
        root.requestFocus();

        // slide up + fade the scrim in
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(250).start();
        card.setVisibility(View.INVISIBLE);
        card.post(() -> {
            if (card == null) {
                return;
            }
            card.setTranslationY(card.getHeight());
            card.setVisibility(View.VISIBLE);
            card.animate().translationY(0f).setDuration(450).setInterpolator(DECEL).start();
        });
    }

    private View sliderRow(Pal pal, int stream, boolean withExpand) {
        LinearLayout col = Ui.column(svc);
        TextView label = Ui.line(svc, 16, pal.onSurface, 500);
        label.setText(label(stream));
        col.addView(label, Ui.lp(Ui.WRAP, Ui.WRAP, 0, 0, 0, Ui.dp(8)));
        LinearLayout line = Ui.row(svc);
        Row row = new Row();
        row.stream = stream;
        Slider s = new Slider(svc, false, 24);
        s.setColors(pal.primary, pal.surfaceContainerHigh, pal.surfaceContainerHigh, pal.primary);
        s.setContentDescription(label(stream));
        s.setListener(new Slider.Listener() {
            @Override
            public void onStartTracking() {
            }

            @Override
            public void onValueChanged(float f) {
                int idx = audio.indexFor(stream, f);
                if (idx != row.lastIndex) {
                    row.lastIndex = idx;
                    audio.set(stream, idx);
                    icon(row, idx);
                }
            }

            @Override
            public void onStopTracking() {
            }
        });
        row.slider = s;
        rows.add(row);
        line.addView(s, Ui.lp(0, Ui.dp(52), 1f));
        if (withExpand) {
            expand = new ImageView(svc);
            expand.setImageResource(R.drawable.ic_expand);
            expand.setImageTintList(ColorStateList.valueOf(pal.onSurface));
            expand.setScaleType(ImageView.ScaleType.CENTER);
            expand.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(pal.onSurface, 0.12f)),
                    Ui.rect(pal.surfaceContainerHighest, 12), null));
            expand.setContentDescription("Show all volume sliders");
            expand.setOnClickListener(v -> setExpanded(!expanded));
            line.addView(expand, Ui.lp(Ui.dp(40), Ui.dp(40), Ui.dp(8), 0, 0, 0));
        }
        col.addView(line, Ui.lp(Ui.MATCH, Ui.WRAP));
        return col;
    }

    private static String label(int stream) {
        switch (stream) {
            case AudioManager.STREAM_VOICE_CALL:
                return "Call";
            case AudioManager.STREAM_RING:
                return "Ring";
            case AudioManager.STREAM_NOTIFICATION:
                return "Notification";
            case AudioManager.STREAM_ALARM:
                return "Alarm";
            default:
                return "Media";
        }
    }

    private void icon(Row row, int idx) {
        int min = audio.min(row.stream);
        int ringer = audio.am.getRingerMode();
        int res;
        switch (row.stream) {
            case AudioManager.STREAM_VOICE_CALL:
                res = R.drawable.ic_call;
                break;
            case AudioManager.STREAM_RING:
                res = ringer == AudioManager.RINGER_MODE_VIBRATE ? R.drawable.ic_volume_ringer_vibrate
                        : ringer == AudioManager.RINGER_MODE_SILENT || idx <= min ? R.drawable.ic_ring_volume_off
                        : R.drawable.ic_ring_volume;
                break;
            case AudioManager.STREAM_NOTIFICATION:
                res = ringer != AudioManager.RINGER_MODE_NORMAL || idx <= min ? R.drawable.ic_volume_ringer_mute
                        : R.drawable.ic_volume_ringer;
                break;
            case AudioManager.STREAM_ALARM:
                res = R.drawable.ic_alarm;
                break;
            default:
                res = idx <= min ? R.drawable.ic_volume_media_mute : R.drawable.ic_volume_media;
        }
        if (!Integer.valueOf(res).equals(row.slider.getTag(R.id.icon_tag))) {
            row.slider.setIcon(svc.getDrawable(res));
            row.slider.setTag(R.id.icon_tag, res);
        }
    }

    private TextView button(Pal pal, String text, boolean filled) {
        TextView b = Ui.text(svc, 14, filled ? pal.onPrimary : pal.onSurfaceVariant, 500);
        b.setText(text);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(24), 0, Ui.dp(24), 0);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(Ui.dp(20));
        if (filled) {
            shape.setColor(pal.primary);
        } else {
            shape.setColor(0);
            shape.setStroke(Ui.dp(1), pal.outline);
        }
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(filled ? pal.onPrimary : pal.onSurface, 0.12f)),
                shape, null));
        b.setClickable(true);
        return b;
    }

    private void setExpanded(boolean on) {
        if (more == null) {
            return;
        }
        expanded = on;
        expand.animate().rotation(on ? 180f : 0f).setDuration(on ? 500 : 300).setInterpolator(EMPHASIZED).start();
        int width = more.getWidth() > 0 ? more.getWidth() : ((View) more.getParent()).getWidth();
        more.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int full = more.getMeasuredHeight();
        int from = more.getVisibility() == View.VISIBLE ? more.getHeight() : 0;
        int to = on ? full : 0;
        more.setVisibility(View.VISIBLE);
        ValueAnimator a = ValueAnimator.ofInt(from, to);
        a.setDuration(on ? 500 : 300);
        a.setInterpolator(EMPHASIZED);
        a.addUpdateListener(an -> {
            ViewGroup.LayoutParams p = more.getLayoutParams();
            p.height = (int) an.getAnimatedValue();
            more.setLayoutParams(p);
            more.setAlpha(full == 0 ? 1f : Math.min(1f, p.height / (float) full * 1.3f));
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (more == null) {
                    return;
                }
                ViewGroup.LayoutParams p = more.getLayoutParams();
                p.height = expanded ? ViewGroup.LayoutParams.WRAP_CONTENT : 0;
                more.setLayoutParams(p);
                if (!expanded) {
                    more.setVisibility(View.GONE);
                }
            }
        });
        a.start();
    }

    /** For adb screenshots: expand once the sheet has laid out. */
    void expandForTest() {
        if (card != null) {
            card.postDelayed(() -> {
                if (showing && !expanded) {
                    setExpanded(true);
                }
            }, 700);
        }
    }

    /** Re-reads every stream (keys, other apps, ringer changes). */
    void refresh() {
        if (!showing) {
            return;
        }
        int ringer = audio.am.getRingerMode();
        for (Row r : rows) {
            int idx = audio.get(r.stream);
            r.lastIndex = idx;
            float f = audio.fraction(r.stream);
            if (r.stream == AudioManager.STREAM_RING && ringer != AudioManager.RINGER_MODE_NORMAL) {
                f = 0f;
            }
            r.slider.setValue(f, true);
            if (r.stream == AudioManager.STREAM_NOTIFICATION) {
                // Pixel: unavailable while the ringer is on vibrate or mute
                r.slider.setSliderEnabled(ringer == AudioManager.RINGER_MODE_NORMAL);
            }
            icon(r, idx);
        }
    }

    void dismiss() {
        if (!showing) {
            return;
        }
        showing = false;
        Root r = root;
        View c = card;
        root = null;
        card = null;
        more = null;
        rows.clear();
        if (r == null) {
            return;
        }
        scrim.animate().alpha(0f).setDuration(200).start();
        c.animate().translationY(c.getHeight()).setDuration(200).setInterpolator(ACCEL)
                .withEndAction(() -> removeQuietly(r)).start();
    }

    void dismissNow() {
        if (!showing) {
            return;
        }
        showing = false;
        Root r = root;
        root = null;
        card = null;
        more = null;
        rows.clear();
        removeQuietly(r);
    }

    private void removeQuietly(View v) {
        if (v == null) {
            return;
        }
        try {
            wm.removeViewImmediate(v);
        } catch (Throwable ignored) {
        }
    }
}
