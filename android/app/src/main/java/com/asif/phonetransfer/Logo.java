package com.asif.phonetransfer;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Matrix;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Asif's chosen Toho Transfer mark (his image, 2027-01-01): a bold white
 * T whose top bar bends down on the right into a big green arrowhead
 * pointing down-left (transfer), stem a curved leaf shape. T + arrow in
 * one mark. Flat vector recreation of his glossy tile image — glow and
 * gradients are lost in vector; geometry and colours are kept.
 *
 * Same geometry in res/drawable/splash_mark.xml +
 * ic_launcher_foreground.xml. Green is his exact #4ADE80 (Ui.ACCENT);
 * his image green reads brighter mint from the glow, flat fill uses
 * #4ADE80. Black ~70 / white ~20 / green ~10.
 */
public final class Logo {
    private Logo() {}

    /**
     * Draw the mark centred at (cx, cy); r is the half-size of the
     * 108-unit design box. progress 0..1: bar reveals left-to-right,
     * stem fades/rises, green arrowhead lands last sliding down-left
     * into place. 1 = finished mark.
     */
    public static void drawMark(Canvas c, float cx, float cy, float r, float progress) {
        float t = clamp(progress);
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setStyle(Paint.Style.FILL);

        float scale = 0.96f + 0.04f * ease(t);
        c.save();
        c.translate(cx, cy);
        c.scale(scale, scale);
        c.translate(-cx, -cy);
        // Design space: 108x108, mark centred at (54,54).
        Matrix m = new Matrix();
        m.setTranslate(cx - r, cy - r);
        m.preScale(r / 54f, r / 54f);

        // Top bar, bending down on the right (reveals 0 -> 0.5).
        float bar = phase(t, 0f, 0.5f);
        if (bar > 0f) {
            Path p = barPath(); p.transform(m);
            fill.setColor(Ui.TEXT);
            fill.setAlpha((int) (255 * ease(bar)));
            c.save();
            c.clipRect(cx - r, cy - r, cx - r + 2 * r * ease(bar), cy + r);
            c.drawPath(p, fill);
            c.restore();
        }
        // Leaf stem (fades/rises 0.25 -> 0.7).
        float stem = phase(t, 0.25f, 0.7f);
        if (stem > 0f) {
            Path p = stemPath(); p.transform(m);
            fill.setColor(Ui.TEXT);
            fill.setAlpha((int) (255 * ease(stem)));
            c.save();
            c.translate(0, (1f - ease(stem)) * r * 0.08f);
            c.drawPath(p, fill);
            c.restore();
        }
        // Green arrowhead lands last (0.55 -> 1), settling down-left.
        float arrow = phase(t, 0.55f, 1f);
        if (arrow > 0f) {
            Path p = arrowPath(); p.transform(m);
            fill.setColor(Ui.ACCENT);
            fill.setAlpha((int) (255 * ease(arrow)));
            float off = (1f - ease(arrow)) * r * 0.10f;
            c.save();
            c.translate(off, -off);
            c.drawPath(p, fill);
            c.restore();
        }
        c.restore();
    }

    private static Path barPath() {
        Path p = new Path();
        p.moveTo(23f, 42.7f);
        p.cubicTo(25.5f, 35.5f, 29.5f, 30.6f, 36f, 30.6f);
        p.lineTo(70.5f, 30.6f);
        p.cubicTo(76.5f, 30.6f, 80.4f, 34.2f, 80.4f, 40.5f);
        p.lineTo(80.4f, 55f);
        p.cubicTo(79.5f, 47.5f, 75f, 42.8f, 68.5f, 42.8f);
        p.lineTo(25.5f, 42.8f);
        p.quadTo(23f, 42.8f, 23f, 42.7f);
        p.close();
        return p;
    }

    private static Path stemPath() {
        Path p = new Path();
        p.moveTo(54.1f, 45.6f);
        p.lineTo(54.1f, 62.5f);
        p.cubicTo(54.1f, 69.5f, 48.5f, 74.8f, 43.8f, 77.2f);
        p.quadTo(41.8f, 78.2f, 41.8f, 75.5f);
        p.lineTo(41.8f, 57.5f);
        p.cubicTo(41.8f, 50.8f, 47.2f, 45.6f, 54.1f, 45.6f);
        p.close();
        return p;
    }

    private static Path arrowPath() {
        Path p = new Path();
        p.moveTo(68f, 42.5f);
        p.cubicTo(76f, 44f, 80f, 48f, 80.4f, 54.8f);
        p.lineTo(84.6f, 54.8f);
        p.quadTo(86.2f, 54.8f, 85f, 56.2f);
        p.lineTo(67.8f, 68.6f);
        p.quadTo(64.7f, 70.4f, 64.7f, 66.8f);
        p.lineTo(64.7f, 57.2f);
        p.quadTo(64.7f, 54.8f, 67.2f, 54.8f);
        p.lineTo(68.8f, 54.8f);
        p.cubicTo(71.2f, 50.5f, 71f, 46.2f, 68f, 42.5f);
        p.close();
        return p;
    }

    /**
     * Small static mark for the home screen's top-left corner (Asif,
     * 2027-01-01). No tile, no glow — the drawn mark only, exact green
     * via Ui.ACCENT inside drawMark. Sized so the visible mark fills
     * the view: the design-box mark spans ~63 of 108 units wide, so
     * r = 0.8 x view size makes a 32dp view show a ~30dp-wide mark,
     * left edge flush with the view (24dp screen margin grid).
     */
    public static View markView(Context ctx, int sizeDp) {
        MarkView v = new MarkView(ctx);
        int px = (int) (sizeDp * ctx.getResources().getDisplayMetrics().density + 0.5f);
        v.setLayoutParams(new android.view.ViewGroup.LayoutParams(px, px));
        return v;
    }

    private static final class MarkView extends View {
        MarkView(Context ctx) {
            super(ctx);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            try {
                float r = Math.min(getWidth(), getHeight()) * 0.8f;
                if (r > 0f) drawMark(c, getWidth() / 2f, getHeight() / 2f, r, 1f);
            } catch (Throwable ignored) {
            }
        }
    }

    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }

    private static float phase(float t, float from, float to) {
        return clamp((t - from) / (to - from));
    }

    private static float ease(float v) {
        // Decelerate: fast start, calm landing. No bounce — premium, not playful.
        float inv = 1f - clamp(v);
        return 1f - inv * inv * inv;
    }

    /**
     * Full-screen opening splash: pure black, centred mark drawing itself
     * (~950ms, green arrowhead lands last), app name fading in under it. Cheap path animation only.
     * The host decides when to dismiss (ready + animation done, capped);
     * this view never blocks work behind it.
     */
    public static final class SplashView extends View {
        public static final long ANIMATION_MS = 950;

        private float progress = 0f;
        private ValueAnimator animator;
        private Runnable onAnimationDone;
        private boolean doneFired = false;
        private final Paint namePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public SplashView(Context ctx) {
            super(ctx);
            setBackgroundColor(Ui.BG);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            namePaint.setColor(Ui.TEXT);
            namePaint.setTextAlign(Paint.Align.CENTER);
            namePaint.setTypeface(Ui.weight(Ui.W_SEMIBOLD));
        }

        public void setOnAnimationDone(Runnable r) { this.onAnimationDone = r; }

        public void start() {
            if (animator != null) return;
            try {
                animator = ValueAnimator.ofFloat(0f, 1f);
                animator.setDuration(ANIMATION_MS);
                animator.setInterpolator(new DecelerateInterpolator(1.2f));
                animator.addUpdateListener(a -> {
                    try {
                        progress = (Float) a.getAnimatedValue();
                        invalidate();
                        if (progress >= 1f && !doneFired) {
                            doneFired = true;
                            if (onAnimationDone != null) onAnimationDone.run();
                        }
                    } catch (Throwable ignored) {
                        // Host hard-cap dismisses the splash regardless.
                    }
                });
                animator.start();
            } catch (Throwable ignored) {
                progress = 1f;
                if (!doneFired) {
                    doneFired = true;
                    if (onAnimationDone != null) onAnimationDone.run();
                }
            }
        }

        public void cancel() {
            if (animator != null) animator.cancel();
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            // Defensive: a drawing quirk must never freeze/crash startup;
            // black ground + host hard-cap still exit to home.
            try {
                float cx = getWidth() / 2f;
                float cy = getHeight() * 0.44f;
                float r = Math.min(getWidth(), getHeight()) * 0.21f;
                if (r <= 0f) return;
                // Whole splash fades in from black over the first fifth.
                float fade = phase(progress, 0f, 0.2f);
                c.saveLayerAlpha(0, 0, getWidth(), getHeight(), (int) (255 * fade));
                try {
                    drawMark(c, cx, cy, r, progress);
                    // Name settles in after the mark, quiet and plain.
                    float nameIn = phase(progress, 0.55f, 0.95f);
                    if (nameIn > 0f) {
                        namePaint.setTextSize(r * 0.34f);
                        namePaint.setAlpha((int) (255 * ease(nameIn)));
                        float rise = (1f - ease(nameIn)) * r * 0.12f;
                        c.drawText("Toho Transfer", cx, cy + r * 1.55f + rise, namePaint);
                    }
                } finally {
                    c.restore();
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
