package app.pixelvolume;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * The collapsed Pixel volume dialog (Android 16 QPR1+): a 60dp pill on the right edge with the ringer
 * button on top, a tall vertical slider and the volume-panel button below. Sizes and motion follow
 * SystemUI's volume_dialog.xml / dimens.xml and the binders in com.android.systemui.volume.dialog.
 */
final class Panel {
    private static final String TAG = Audio.TAG;
    /** Bottom-to-top order of the ringer drawer, as in VolumeDialogRingerDrawerViewModel. */
    private static final int[] RINGER_MODES = {AudioManager.RINGER_MODE_NORMAL, AudioManager.RINGER_MODE_SILENT,
            AudioManager.RINGER_MODE_VIBRATE};
    private static final PathInterpolator DRAWER = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);

    private final VolumeService svc;
    private final Audio audio;
    private final WindowManager wm;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Vibrator vibrator;
    private Pal pal;

    private DialogLayout root;
    private WindowManager.LayoutParams lp;
    private Slider slider;
    private AudioBars settings;
    private final ImageView[] ringer = new ImageView[3];
    private Spring slide;
    private Spring overscroll;
    private boolean showing;
    private boolean drawerOpen;
    private float drawer; // 0 closed .. 1 open
    private float bgMorph; // 0 round (30dp top) .. 1 squared (12dp top, open & top button unselected)
    private ValueAnimator drawerAnim;
    private int stream = AudioManager.STREAM_MUSIC;
    private int ringerMode = -1;
    private int lastIndex = -1;
    private final Runnable timeout = this::timedOut;
    private final Runnable closeDrawerTask = () -> closeDrawer(true);
    /** Until when the panel waits for ColorOS's own lock-screen volume window to go first (uptime ms). */
    private long coverUntil, coverFrom;

    Panel(VolumeService svc, Audio audio) {
        this.svc = svc;
        this.audio = audio;
        wm = svc.getSystemService(WindowManager.class);
        vibrator = svc.getSystemService(Vibrator.class);
    }

    boolean isShowing() {
        return showing;
    }

    // ---- window ------------------------------------------------------------------------------

    private void ensureWindow() {
        if (root != null) {
            return;
        }
        pal = new Pal(svc);
        root = new DialogLayout(svc);
        root.setVisibility(View.GONE);

        slider = new Slider(svc, true, 20);
        slider.setListener(new Slider.Listener() {
            @Override
            public void onStartTracking() {
                h.removeCallbacks(timeout);
            }

            @Override
            public void onValueChanged(float f) {
                int idx = audio.indexFor(stream, f);
                if (idx != lastIndex) {
                    lastIndex = idx;
                    audio.set(stream, idx);
                    updateIcon(idx);
                }
            }

            @Override
            public void onStopTracking() {
                rescheduleTimeout();
            }

            @Override
            public void onOverscroll(float px) {
                // Dragging past either end stretches the whole dialog (finger / 3, at most 56dp).
                float max = Ui.dp(56);
                float d = Math.min(max, Math.abs(px) / 3f);
                float eased = Slider.OVERSCROLL.getInterpolation(d / max) * max;
                // positive px = past the top (volume end) -> move up
                float y = px > 0 ? -eased : px < 0 ? eased : 0f;
                if (px == 0f) {
                    overscroll.animateTo(0f);
                } else {
                    overscroll.snapTo(y);
                }
            }
        });
        root.addView(slider);

        for (int i = 0; i < 3; i++) {
            final int slot = i;
            ImageView b = new ImageView(svc);
            b.setScaleType(ImageView.ScaleType.CENTER);
            b.setOnClickListener(v -> onRingerTapped(slot));
            ringer[i] = b;
            root.addView(b);
        }
        settings = new AudioBars(svc);
        settings.setOnClickListener(v -> {
            hide();
            svc.sheet().show();
        });
        settings.setContentDescription("Volume settings");
        root.addView(settings);

        slide = new Spring(700f, 0.9f, 0.5f, v -> root.setTranslationX(v));
        overscroll = new Spring(800f, 0.6f, 0.5f, v -> root.setTranslationY(v));

        lp = new WindowManager.LayoutParams(Ui.dp(176), ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.END | Gravity.TOP;
        lp.setTitle("PixelVolumeDialog");
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.windowAnimations = 0;
        try {
            wm.addView(root, lp);
        } catch (Throwable t) {
            Log.w(TAG, "addView failed", t);
            root = null;
            return;
        }
        touchRegion(root);
        applyColors();
    }

    /**
     * Only the visible pill takes touches; the rest of the 176dp-wide window lets them through to the app
     * below (and reports them as "outside", which closes the dialog), like SystemUI's touchable region.
     */
    private void touchRegion(DialogLayout v) {
        try {
            Class<?> l = Class.forName("android.view.ViewTreeObserver$OnComputeInternalInsetsListener");
            Object proxy = Proxy.newProxyInstance(l.getClassLoader(), new Class<?>[]{l}, (p, m, args) -> {
                switch (m.getName()) {
                    case "onComputeInternalInsets": {
                        Object info = args[0];
                        info.getClass().getMethod("setTouchableInsets", int.class).invoke(info, 3);
                        Region r = (Region) info.getClass().getField("touchableRegion").get(info);
                        r.set(v.touchable());
                        return null;
                    }
                    case "hashCode":
                        return System.identityHashCode(p);
                    case "equals":
                        return p == args[0];
                    case "toString":
                        return "PixelVolumeInsets";
                    default:
                        return null;
                }
            });
            Method add = ViewTreeObserver.class.getMethod("addOnComputeInternalInsetsListener", l);
            add.invoke(v.getViewTreeObserver(), proxy);
        } catch (Throwable t) {
            Log.w(TAG, "touchable region unavailable; whole window takes touches", t);
        }
    }

    void destroy() {
        h.removeCallbacksAndMessages(null);
        if (root != null) {
            try {
                wm.removeViewImmediate(root);
            } catch (Throwable ignored) {
            }
            root = null;
        }
        showing = false;
    }

    /** Rebuilds colours (called on show, so wallpaper / dark-mode changes are picked up). */
    private void applyColors() {
        pal = new Pal(svc);
        slider.setColors(pal.primary, pal.surfaceContainerHighest, pal.surfaceContainerHighest, pal.primary);
        settings.setColor(pal.primary);
        settings.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(pal.onSurface, 0.12f)), null,
                Ui.rect(Color.WHITE, 20)));
        styleRinger(false);
        root.invalidate();
    }

    // ---- show / hide ---------------------------------------------------------------------------

    /** Shows the dialog for a stream (or refreshes it if already open) and restarts the dismiss timer. */
    void show(int stream) {
        ensureWindow();
        if (root == null) {
            return;
        }
        boolean streamChanged = this.stream != stream;
        this.stream = stream;
        if (!showing) {
            showing = true;
            applyColors();
            closeDrawer(false);
            root.setVisibility(View.VISIBLE);
            slide.snapTo(hiddenOffset());
            slide.animateTo(0f);
            overscroll.snapTo(0f);
            settings.setPlaying(audio.am.isMusicActive());
            refresh(false);
        } else {
            refresh(!streamChanged);
            if (slide.target != 0f) {
                slide.animateTo(0f);
            }
        }
        rescheduleTimeout();
    }

    void hide() {
        h.removeCallbacks(timeout);
        if (!showing || root == null) {
            return;
        }
        showing = false;
        settings.setPlaying(false);
        slide.animateTo(hiddenOffset(), () -> {
            if (!showing && root != null) {
                root.setVisibility(View.GONE);
                closeDrawer(false);
            }
        });
    }

    /**
     * ColorOS draws its own volume window for every physical key press, in the key policy, before the
     * accessibility filter sees the key. It sits under our panel, so stay up until it has gone away.
     */
    void coverColorOs() {
        coverFrom = android.os.SystemClock.uptimeMillis();
        coverUntil = coverFrom + 8000;
    }

    private void timedOut() {
        if (!showing || android.os.SystemClock.uptimeMillis() > coverUntil) {
            hide();
            return;
        }
        Shell.background(() -> {
            Boolean seen = svc.colorOsDialogShowing();
            h.post(() -> {
                // without Shizuku we can't look; ColorOS keeps it ~3.4 s after the last press
                boolean theirs = seen != null ? seen
                        : android.os.SystemClock.uptimeMillis() < coverFrom + 3900;
                if (!showing) {
                    return;
                }
                if (theirs && android.os.SystemClock.uptimeMillis() < coverUntil) {
                    h.removeCallbacks(timeout);
                    h.postDelayed(timeout, 150);
                } else {
                    coverUntil = 0;
                    hide();
                }
            });
        });
    }

    void hideNow() {
        h.removeCallbacks(timeout);
        showing = false;
        if (root != null) {
            slide.cancel();
            root.setVisibility(View.GONE);
            closeDrawer(false);
        }
    }

    private float hiddenOffset() {
        return Ui.dp(84);
    }

    void rescheduleTimeout() {
        h.removeCallbacks(timeout);
        if (showing && (slider == null || !slider.isTracking())) {
            h.postDelayed(timeout, timeoutMs());
        }
    }

    /** 3s like Pixel, honouring the hidden secure setting and the accessibility "time to take action". */
    private int timeoutMs() {
        int base = 3000;
        try {
            base = Settings.Secure.getInt(svc.getContentResolver(), "volume_dialog_dismiss_timeout", 3000);
        } catch (Throwable ignored) {
        }
        AccessibilityManager a = svc.getSystemService(AccessibilityManager.class);
        return a == null ? base : a.getRecommendedTimeoutMillis(base,
                AccessibilityManager.FLAG_CONTENT_CONTROLS | AccessibilityManager.FLAG_CONTENT_ICONS);
    }

    // ---- state -------------------------------------------------------------------------------

    /** Re-reads volume and ringer state. */
    void refresh(boolean animate) {
        if (root == null) {
            return;
        }
        int idx = audio.get(stream);
        lastIndex = idx;
        slider.setValue(audio.fraction(stream), animate);
        updateIcon(idx);
        int mode = audio.am.getRingerMode();
        if (mode != ringerMode) {
            ringerMode = mode;
            styleRinger(false);
        }
    }

    private int ringerModeInternalSafe() {
        return ringerMode < 0 ? AudioManager.RINGER_MODE_NORMAL : ringerMode;
    }

    private void updateIcon(int idx) {
        int res;
        if (stream == AudioManager.STREAM_VOICE_CALL) {
            res = R.drawable.ic_call;
        } else {
            res = idx <= audio.min(stream) ? R.drawable.ic_volume_media_mute : R.drawable.ic_volume_media;
        }
        if (!Integer.valueOf(res).equals(slider.getTag(R.id.icon_tag))) {
            slider.setIcon(svc.getDrawable(res));
            slider.setTag(R.id.icon_tag, res);
        }
    }

    // ---- ringer drawer -----------------------------------------------------------------------

    private int slotOf(int mode) {
        for (int i = 0; i < RINGER_MODES.length; i++) {
            if (RINGER_MODES[i] == mode) {
                return i;
            }
        }
        return 0;
    }

    private int ringerIcon(int mode, boolean closedSelected) {
        switch (mode) {
            case AudioManager.RINGER_MODE_SILENT:
                return R.drawable.ic_speaker_mute;
            case AudioManager.RINGER_MODE_VIBRATE:
                return R.drawable.ic_volume_ringer_vibrate;
            default:
                return closedSelected && audio.get(AudioManager.STREAM_RING) == 0
                        ? R.drawable.ic_speaker_mute : R.drawable.ic_speaker_on;
        }
    }

    private void updateRingerIcons() {
        int selected = slotOf(ringerModeInternalSafe());
        for (int i = 0; i < 3; i++) {
            if (ringer[i] != null) {
                ringer[i].setImageResource(ringerIcon(RINGER_MODES[i], !drawerOpen && i == selected));
            }
        }
    }

    /** Selected = filled primary circle (20dp radius); others = surfaceContainerHighest, 12dp corners. */
    private void styleRinger(boolean animate) {
        if (pal == null) {
            return;
        }
        int selected = slotOf(ringerModeInternalSafe());
        int topSlot = RINGER_MODES.length - 1;
        for (int i = 0; i < 3; i++) {
            ImageView b = ringer[i];
            boolean sel = i == selected;
            b.setImageResource(ringerIcon(RINGER_MODES[i], !drawerOpen && sel));
            int fg = sel ? pal.onPrimary : pal.onSurface;
            int bg = sel ? pal.primary : pal.surfaceContainerHighest;
            float radius = Ui.dp(sel ? 20 : 12);
            GradientDrawable shape;
            if (b.getTag() instanceof GradientDrawable) {
                shape = (GradientDrawable) b.getTag();
            } else {
                shape = new GradientDrawable();
                b.setTag(shape);
                b.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(pal.onSurface, 0.12f)),
                        new InsetDrawable(shape, Ui.dp(4)), null));
            }
            if (animate) {
                animateShape(b, shape, bg, fg, radius, i == topSlot);
            } else {
                shape.setColor(bg);
                shape.setCornerRadius(radius);
                b.setImageTintList(ColorStateList.valueOf(fg));
                b.setTag(R.id.ringer_color_tag, bg);
                b.setTag(R.id.ringer_radius_tag, radius);
            }
            b.setContentDescription(ringerName(RINGER_MODES[i]));
        }
        if (!animate) {
            bgMorph = selected == topSlot ? 0f : drawer;
            if (root != null) {
                root.invalidate();
            }
        }
        layoutRinger();
    }

    private void animateShape(ImageView b, GradientDrawable shape, int toBg, int toFg, float toRadius, boolean isTop) {
        Object c = b.getTag(R.id.ringer_color_tag);
        Object r = b.getTag(R.id.ringer_radius_tag);
        int fromBg = c instanceof Integer ? (Integer) c : toBg;
        float fromRadius = r instanceof Float ? (Float) r : toRadius;
        int fromFg = b.getImageTintList() != null ? b.getImageTintList().getDefaultColor() : toFg;
        b.setTag(R.id.ringer_color_tag, toBg);
        b.setTag(R.id.ringer_radius_tag, toRadius);
        boolean morphTopBg = isTop && Math.abs(toRadius - fromRadius) > 0.5f;
        boolean becomingRound = toRadius > fromRadius;
        // Corner morph: spring (800, 0.6); colour: fast spring (3800, 1).
        Spring corner = new Spring(800f, 0.6f, 0.001f, v -> {
            shape.setCornerRadius(fromRadius + (toRadius - fromRadius) * v);
            if (morphTopBg && root != null) {
                float t = Math.max(0f, Math.min(1f, v));
                bgMorph = becomingRound ? 1f - t : t;
                root.invalidate();
            }
        });
        Spring color = new Spring(3800f, 1f, 0.001f, v -> {
            float t = Math.max(0f, Math.min(1f, v));
            shape.setColor(blend(fromBg, toBg, t));
            b.setImageTintList(ColorStateList.valueOf(blend(fromFg, toFg, t)));
        });
        corner.snapTo(0f);
        color.snapTo(0f);
        corner.animateTo(1f);
        color.animateTo(1f);
    }

    private static int blend(int a, int b, float t) {
        return Color.argb(
                Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t),
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private static String ringerName(int mode) {
        return mode == AudioManager.RINGER_MODE_SILENT ? "Mute"
                : mode == AudioManager.RINGER_MODE_VIBRATE ? "Vibrate" : "Ring";
    }

    private void onRingerTapped(int slot) {
        rescheduleTimeout();
        int selected = slotOf(ringerModeInternalSafe());
        if (!drawerOpen) {
            openDrawer();
            return;
        }
        if (slot == selected) {
            closeDrawer(true);
            return;
        }
        int mode = RINGER_MODES[slot];
        if (mode == AudioManager.RINGER_MODE_SILENT && !audio.canSilence()) {
            Log.w(TAG, "no Do Not Disturb access; mute may be refused");
        }
        h.removeCallbacks(closeDrawerTask);
        ringerMode = mode;
        styleRinger(true);
        haptic(mode);
        audio.setRinger(mode, () -> {
            int actual = audio.am.getRingerMode();
            if (actual != ringerMode) {
                ringerMode = actual;
                styleRinger(false);
            }
            svc.sheet().refresh();
        });
        h.postDelayed(closeDrawerTask, 300);
    }

    private void haptic(int mode) {
        if (vibrator == null) {
            return;
        }
        if (mode == AudioManager.RINGER_MODE_SILENT) {
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
        } else if (mode == AudioManager.RINGER_MODE_VIBRATE) {
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK));
        }
    }

    void openDrawer() {
        if (root == null) {
            return;
        }
        h.removeCallbacks(closeDrawerTask);
        drawerOpen = true;
        updateRingerIcons();
        animateDrawer(1f);
    }

    private void closeDrawer(boolean animate) {
        h.removeCallbacks(closeDrawerTask);
        drawerOpen = false;
        updateRingerIcons();
        if (animate) {
            animateDrawer(0f);
        } else {
            if (drawerAnim != null) {
                drawerAnim.cancel();
            }
            setDrawer(0f);
        }
    }

    private void animateDrawer(float to) {
        if (drawerAnim != null) {
            drawerAnim.cancel();
        }
        drawerAnim = ValueAnimator.ofFloat(drawer, to);
        drawerAnim.setDuration(400);
        drawerAnim.setInterpolator(DRAWER);
        drawerAnim.addUpdateListener(a -> setDrawer((float) a.getAnimatedValue()));
        drawerAnim.start();
    }

    private void setDrawer(float f) {
        drawer = f;
        if (slotOf(ringerModeInternalSafe()) != RINGER_MODES.length - 1) {
            bgMorph = f;
        } else if (f == 0f) {
            bgMorph = 0f;
        }
        layoutRinger();
        if (root != null) {
            root.invalidate();
            root.requestLayout(); // touchable region follows the drawer
        }
    }

    /** Places the ringer buttons: the selected one at the bottom slot when closed, all three fanned up when open. */
    private void layoutRinger() {
        int selected = slotOf(ringerModeInternalSafe());
        for (int i = 0; i < 3; i++) {
            ImageView b = ringer[i];
            if (b == null) {
                continue;
            }
            float open = -i * Ui.dp(48);
            float closed = 0f;
            if (i == selected) {
                b.setTranslationY(closed + (open - closed) * drawer);
                b.setAlpha(1f);
                b.setVisibility(View.VISIBLE);
            } else {
                b.setTranslationY(open * drawer);
                b.setAlpha(Math.min(1f, drawer * 2f));
                b.setVisibility(drawer > 0.001f ? View.VISIBLE : View.INVISIBLE);
            }
        }
    }

    // ---- layout ------------------------------------------------------------------------------

    /** Positions everything like volume_dialog.xml and draws the two pill backgrounds. */
    private final class DialogLayout extends ViewGroup {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF bg = new RectF();
        private final RectF tmp = new RectF();
        private int cx;
        private int sliderTop;

        DialogLayout(Context c) {
            super(c);
            setWillNotDraw(false);
            setClipChildren(false);
        }

        @Override
        protected void onMeasure(int w, int hs) {
            setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(hs));
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                c.measure(MeasureSpec.makeMeasureSpec(Ui.dp(52), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(Ui.dp(48), MeasureSpec.EXACTLY));
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l;
            int hgt = b - t;
            int sliderH = Math.max(Ui.dp(120), Math.min(Ui.dp(254), hgt - 2 * Ui.dp(124)));
            int sRight = w - Ui.dp(12);
            int sLeft = sRight - Ui.dp(52);
            sliderTop = (hgt - sliderH) / 2;
            int sBottom = sliderTop + sliderH;
            cx = sLeft + Ui.dp(26);
            bg.set(cx - Ui.dp(30), sliderTop - Ui.dp(28), cx + Ui.dp(30), sBottom + Ui.dp(4 + 48 + 6));
            slider.layout(sLeft, sliderTop, sRight, sBottom);
            settings.layout(cx - Ui.dp(24), sBottom + Ui.dp(4), cx + Ui.dp(24), sBottom + Ui.dp(52));
            int rb = sliderTop - Ui.dp(4);
            for (ImageView v : ringer) {
                v.layout(cx - Ui.dp(24), rb - Ui.dp(48), cx + Ui.dp(24), rb);
            }
        }

        /** Top of the ringer drawer pill at the current drawer progress. */
        private float drawerTop() {
            float closedTop = sliderTop - Ui.dp(4 + 48) - Ui.dp(6);
            float openTop = sliderTop - Ui.dp(4 + 48 * 3) - Ui.dp(6);
            return closedTop + (openTop - closedTop) * drawer;
        }

        Region touchable() {
            return new Region(Math.round(bg.left), Math.round(drawerTop()), Math.round(bg.right), Math.round(bg.bottom));
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            if (pal != null) {
                bgPaint.setColor(pal.surface);
                // Single pill matching volume_dialog_background + ringer_buttons_background:
                // wraps the closed ringer button with 10dp top margin (30dp top radius), grows up
                // with the drawer, and morphs top corners 30dp -> 12dp when the top button is square.
                tmp.set(bg.left, drawerTop(), bg.right, bg.bottom);
                float top = Ui.dp(30) + (Ui.dp(12) - Ui.dp(30)) * Math.max(0f, Math.min(1f, bgMorph));
                float bottom = Ui.dp(30);
                float[] radii = {top, top, top, top, bottom, bottom, bottom, bottom};
                path.reset();
                path.addRoundRect(tmp, radii, Path.Direction.CW);
                canvas.drawPath(path, bgPaint);
            }
            super.dispatchDraw(canvas);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                hide();
                return true;
            }
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                h.removeCallbacks(timeout);
            } else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                rescheduleTimeout();
            }
            return super.dispatchTouchEvent(e);
        }
    }

    /**
     * The volume-panel button. Pixel shows three small dots, which become bouncing audio bars while
     * media plays (the audio_bars_idle / audio_bars_playing Lottie icons).
     */
    static final class AudioBars extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean playing;
        private float amp; // 0 dots .. 1 bars
        private long start;

        AudioBars(Context c) {
            super(c);
            setClickable(true);
        }

        void setColor(int c) {
            p.setColor(c);
            invalidate();
        }

        void setPlaying(boolean on) {
            if (playing != on) {
                playing = on;
                start = System.currentTimeMillis();
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float dot = Ui.dp(2.85f);
            float pitch = Ui.dp(4.35f);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float target = playing ? 1f : 0f;
            amp += (target - amp) * 0.15f;
            if (Math.abs(target - amp) < 0.01f) {
                amp = target;
            }
            long t = System.currentTimeMillis() - start;
            for (int i = -1; i <= 1; i++) {
                float x = cx + i * pitch;
                float wave = (float) (0.5 + 0.5 * Math.sin(t / 180.0 + (i + 1) * 1.9));
                float hgt = dot + amp * wave * Ui.dp(9);
                c.drawRoundRect(x - dot / 2, cy - hgt / 2, x + dot / 2, cy + hgt / 2, dot / 2, dot / 2, p);
            }
            if (playing || amp > 0) {
                postInvalidateOnAnimation();
            }
        }
    }
}
