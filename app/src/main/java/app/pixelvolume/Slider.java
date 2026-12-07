package app.pixelvolume;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * The Material 3 Expressive slider Pixel's volume UI uses: a 40dp track split by a 4dp thumb bar with
 * 6dp gaps, 12dp outer and 2dp inner corners, and an icon that sits at the far end of the track until the
 * thumb gets close, then moves inside the filled part just behind the thumb.
 */
final class Slider extends View {
    interface Listener {
        void onStartTracking();

        /** f is 0..1. */
        void onValueChanged(float f);

        void onStopTracking();

        /** Signed distance (px) the finger is past the start (negative) or end (positive) of the track. */
        default void onOverscroll(float px) {
        }
    }

    private final boolean vertical;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final float[] radii = new float[8];
    private final Spring spring;
    private final Vibrator vibrator;
    private final boolean lowTick;
    private final boolean clickPrim;

    private final float trackSize = Ui.dp(40);
    private final float thumbLong = Ui.dp(52);
    private final float thumbShort = Ui.dp(4);
    private final float gap = Ui.dp(6);
    private final float outer = Ui.dp(12);
    private final float inner = Ui.dp(2);
    private final int iconSize;

    int activeColor;
    int inactiveColor;
    int iconOnActive;
    int iconOnInactive;
    private Drawable icon;
    private float shown;
    private boolean enabled = true;
    private Listener listener;

    // icon crossfade between "at the end of the track" and "just behind the thumb"
    private boolean iconAtEnd = true;
    private long iconSwitchAt;

    // touch
    private boolean dragging;
    private long lastTouchEnd;
    private VelocityTracker vt;
    private float lastHapticValue = -1f;
    private long lastHapticAt;

    Slider(Context c, boolean vertical, int iconSizeDp) {
        super(c);
        this.vertical = vertical;
        this.iconSize = Ui.dp(iconSizeDp);
        spring = new Spring(1500f, 1f, 0.0005f, v -> {
            shown = v;
            invalidate();
        });
        vibrator = c.getSystemService(Vibrator.class);
        lowTick = vibrator != null && vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK);
        clickPrim = vibrator != null && vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setColors(int active, int inactive, int iconOnActive, int iconOnInactive) {
        this.activeColor = active;
        this.inactiveColor = inactive;
        this.iconOnActive = iconOnActive;
        this.iconOnInactive = iconOnInactive;
        invalidate();
    }

    void setIcon(Drawable d) {
        if (d != null) {
            d = d.mutate();
        }
        icon = d;
        invalidate();
    }

    void setSliderEnabled(boolean on) {
        enabled = on;
        setAlpha(on ? 1f : 0.38f);
    }

    boolean isTracking() {
        return dragging;
    }

    /** Sets the value from outside (keys, other apps). Ignored while the user drags, and for 1s after, like Pixel. */
    void setValue(float f, boolean animate) {
        f = clamp(f);
        if (dragging || SystemClock.uptimeMillis() - lastTouchEnd < 1000) {
            return;
        }
        if (animate && isShown()) {
            spring.animateTo(f);
        } else {
            spring.snapTo(f);
        }
    }

    float getValue() {
        return spring.target;
    }

    private static float clamp(float f) {
        return Math.max(0f, Math.min(1f, f));
    }

    private float length() {
        return vertical ? getHeight() : getWidth();
    }

    /** Position along the track, 0 at the start (bottom / left). */
    private float along(MotionEvent e) {
        return vertical ? getHeight() - e.getY() : e.getX();
    }

    private float valueAt(float pos) {
        float usable = length() - thumbShort;
        return usable <= 0 ? 0 : clamp((pos - thumbShort / 2f) / usable);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!enabled) {
            return false;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                vt = VelocityTracker.obtain();
                vt.addMovement(e);
                if (listener != null) {
                    listener.onStartTracking();
                }
                float f = valueAt(along(e));
                spring.animateTo(f);
                lastHapticValue = f;
                if (listener != null) {
                    listener.onValueChanged(f);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!dragging) {
                    return false;
                }
                vt.addMovement(e);
                float pos = along(e);
                float f = valueAt(pos);
                spring.snapTo(f);
                if (listener != null) {
                    listener.onValueChanged(f);
                    float over = pos < 0 ? pos : pos > length() ? pos - length() : 0f;
                    listener.onOverscroll(over);
                }
                dragHaptics(f);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!dragging) {
                    return false;
                }
                dragging = false;
                lastTouchEnd = SystemClock.uptimeMillis();
                if (vt != null) {
                    vt.recycle();
                    vt = null;
                }
                if (listener != null) {
                    listener.onOverscroll(0f);
                    listener.onStopTracking();
                }
                return true;
            }
            default:
                return true;
        }
    }

    /**
     * Pixel's continuous slider haptics: a soft low tick every 2% of travel, stronger further along the
     * track and when dragging fast, and a click when the slider hits either end.
     */
    private void dragHaptics(float f) {
        if (vibrator == null || lastHapticValue < 0) {
            return;
        }
        boolean atEnd = f <= 0.01f || f >= 0.99f;
        boolean wasAtEnd = lastHapticValue <= 0.01f || lastHapticValue >= 0.99f;
        if (atEnd && !wasAtEnd) {
            lastHapticValue = f;
            vibrator.vibrate(clickPrim
                    ? VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.5f).compose()
                    : VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
            return;
        }
        if (Math.abs(f - lastHapticValue) < 0.02f) {
            return;
        }
        lastHapticValue = f;
        long now = SystemClock.uptimeMillis();
        if (now - lastHapticAt < 12) {
            return;
        }
        lastHapticAt = now;
        float speed = 0f;
        if (vt != null) {
            vt.computeCurrentVelocity(1000);
            float v = Math.abs(vertical ? vt.getYVelocity() : vt.getXVelocity()) / Math.max(1f, length());
            speed = Math.min(1f, v / 2f);
        }
        float scale = (float) Math.pow(0.2f * f + 0.1f * speed, 1 / 0.89f);
        scale = Math.max(0.03f, Math.min(1f, scale));
        if (lowTick) {
            VibrationEffect.Composition c = VibrationEffect.startComposition();
            for (int i = 0; i < 4; i++) {
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, scale);
            }
            vibrator.vibrate(c.compose());
        } else {
            vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float len = length();
        if (len <= 0) {
            return;
        }
        float f = clamp(shown);
        float thumbCenter = thumbShort / 2f + f * (len - thumbShort);
        float activeEnd = thumbCenter - thumbShort / 2f - gap;
        float inactiveStart = thumbCenter + thumbShort / 2f + gap;

        // active (filled) part, from the start to just before the thumb
        if (activeEnd > 0.5f) {
            segment(canvas, 0, activeEnd, activeColor);
        }
        // inactive part, from just after the thumb to the end
        if (len - inactiveStart > 0.5f) {
            segment(canvas, inactiveStart, len, inactiveColor);
        }
        // thumb: a bar across the track
        paint.setColor(activeColor);
        if (vertical) {
            float cy = getHeight() - thumbCenter;
            float cx = getWidth() / 2f;
            rect.set(cx - thumbLong / 2f, cy - thumbShort / 2f, cx + thumbLong / 2f, cy + thumbShort / 2f);
        } else {
            float cx = thumbCenter;
            float cy = getHeight() / 2f;
            rect.set(cx - thumbShort / 2f, cy - thumbLong / 2f, cx + thumbShort / 2f, cy + thumbLong / 2f);
        }
        canvas.drawRoundRect(rect, thumbShort / 2f, thumbShort / 2f, paint);

        drawIcon(canvas, len, f);
    }

    private void drawIcon(Canvas canvas, float len, float f) {
        if (icon == null) {
            return;
        }
        float box = trackSize;
        // Room for the icon at the far end of the track, past the thumb?
        boolean atEnd = len * (1 - f) - gap > box;
        long now = SystemClock.uptimeMillis();
        if (atEnd != iconAtEnd) {
            iconAtEnd = atEnd;
            iconSwitchAt = now;
        }
        // fade out the old spot in 50ms, fade the new one in over 100ms after 33ms
        float t = now - iconSwitchAt;
        float in = Math.max(0f, Math.min(1f, (t - 33f) / 100f));
        float out = Math.max(0f, 1f - t / 50f);
        float endAlpha = iconAtEnd ? in : out;
        float thumbAlpha = iconAtEnd ? out : in;
        if (iconSwitchAt == 0) {
            endAlpha = iconAtEnd ? 1f : 0f;
            thumbAlpha = iconAtEnd ? 0f : 1f;
        }
        if (t < 140 && iconSwitchAt != 0) {
            postInvalidateOnAnimation();
        }
        float endCenter = len - box / 2f;
        float thumbSide = f * len - gap - box / 2f;
        if (endAlpha > 0) {
            placeIcon(canvas, endCenter, iconOnInactive, endAlpha);
        }
        if (thumbAlpha > 0 && thumbSide - box / 2f > -gap) {
            placeIcon(canvas, thumbSide, iconOnActive, thumbAlpha);
        }
    }

    private void placeIcon(Canvas canvas, float centerAlong, int color, float alpha) {
        int half = iconSize / 2;
        int cx;
        int cy;
        if (vertical) {
            cx = getWidth() / 2;
            cy = Math.round(getHeight() - centerAlong);
        } else {
            cx = Math.round(centerAlong);
            cy = getHeight() / 2;
        }
        icon.setBounds(cx - half, cy - half, cx + half, cy + half);
        icon.setTint(color);
        icon.setAlpha(Math.round(alpha * 255));
        icon.draw(canvas);
    }

    /** Draws one piece of the track between two positions along it (0 = start). */
    private void segment(Canvas canvas, float from, float to, int color) {
        float len = to - from;
        boolean startIsOuter = from <= 0.5f;
        boolean endIsOuter = to >= length() - 0.5f;
        float rs = Math.min(startIsOuter ? outer : inner, len / 2f);
        float re = Math.min(endIsOuter ? outer : inner, len / 2f);
        float half = trackSize / 2f;
        if (vertical) {
            float cx = getWidth() / 2f;
            float h = getHeight();
            rect.set(cx - half, h - to, cx + half, h - from);
            // top corners belong to the "end", bottom corners to the "start"
            setRadii(re, re, rs, rs);
        } else {
            float cy = getHeight() / 2f;
            rect.set(from, cy - half, to, cy + half);
            // left corners = start, right corners = end
            radii[0] = radii[1] = rs; // top-left
            radii[2] = radii[3] = re; // top-right
            radii[4] = radii[5] = re; // bottom-right
            radii[6] = radii[7] = rs; // bottom-left
        }
        path.reset();
        path.addRoundRect(rect, radii, Path.Direction.CW);
        paint.setColor(color);
        canvas.drawPath(path, paint);
    }

    private void setRadii(float topLeft, float topRight, float bottomRight, float bottomLeft) {
        radii[0] = radii[1] = topLeft;
        radii[2] = radii[3] = topRight;
        radii[4] = radii[5] = bottomRight;
        radii[6] = radii[7] = bottomLeft;
    }

    static final PathInterpolator OVERSCROLL = new PathInterpolator(0.15f, 0f, 0.2f, 1f);
}
