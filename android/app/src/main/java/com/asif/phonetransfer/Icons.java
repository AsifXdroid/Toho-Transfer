package com.asif.phonetransfer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * Drawn line icons (Mimi's rule, 2027-01-01): one stroke weight, round caps
 * and joins, no text glyphs (never ↑ › ✓ ⌄ ▶ as icons), no coloured discs.
 * Paths live on a 24-unit grid and scale to the view; stroke is ~2 units at
 * 28dp, i.e. the 1.75–2px-at-28px weight from the spec.
 */
public final class Icons {
    public enum Kind {
        UPLOAD, DOWNLOAD, CHEVRON_RIGHT, CHEVRON_LEFT, CHEVRON_DOWN, CHEVRON_UP,
        CHECK, PAUSE, PLAY, FOLDER, FILE, IMAGE, VIDEO, PLUS, MORE, SEARCH, TRASH, LOGO,
        GEAR, REFRESH, EXPAND, SHARE
    }

    private Icons() {}

    public static View view(Context ctx, Kind kind, int sizeDp, int color) {
        IconView v = new IconView(ctx, kind, color);
        int px = (int) (sizeDp * ctx.getResources().getDisplayMetrics().density + 0.5f);
        v.setLayoutParams(new android.view.ViewGroup.LayoutParams(px, px));
        return v;
    }

    public static final class IconView extends View {
        private final Kind kind;
        private int color;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        public IconView(Context ctx, Kind kind, int color) {
            super(ctx);
            this.kind = kind;
            this.color = color;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        public Kind kind() { return kind; }

        public void setColor(int color) {
            this.color = color;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            try {
                float w = getWidth(), h = getHeight();
                float s = Math.min(w, h) / 24f;          // 24-unit grid
                if (s <= 0f) return;
                float ox = (w - 24f * s) / 2f, oy = (h - 24f * s) / 2f;
                stroke.setColor(color);
                stroke.setStrokeWidth(1.8f * s);
                fill.setColor(color);
                c.save();
                try {
                    c.translate(ox, oy);
                    c.scale(s, s);
                    drawKind(c);
                } finally {
                    c.restore();
                }
            } catch (Throwable ignored) {
                // An icon quirk must never crash a screen.
            }
        }

        private Path path(float... pts) {
            Path p = new Path();
            p.moveTo(pts[0], pts[1]);
            for (int i = 2; i + 1 < pts.length; i += 2) p.lineTo(pts[i], pts[i + 1]);
            return p;
        }

        /** Open tray shared by UPLOAD/DOWNLOAD: rim at y=17, base y=20.4. */
        private Path tray() {
            Path p = new Path();
            p.moveTo(4.5f, 17f);
            p.lineTo(4.5f, 18.9f);
            p.quadTo(4.5f, 20.4f, 6f, 20.4f);
            p.lineTo(18f, 20.4f);
            p.quadTo(19.5f, 20.4f, 19.5f, 18.9f);
            p.lineTo(19.5f, 17f);
            return p;
        }

        private void drawKind(Canvas c) {
            switch (kind) {
                case UPLOAD:
                    // Arrow floats well clear of the tray (Asif 2027-01-01:
                    // arrow + tray were merging, gap too small). Shaft ends
                    // at 13, tray rim at 17 — 4 units of open space.
                    c.drawPath(path(12, 13f, 12, 4f), stroke);
                    c.drawPath(path(6.8f, 8.6f, 12, 3.6f, 17.2f, 8.6f), stroke);
                    c.drawPath(tray(), stroke);
                    break;
                case DOWNLOAD:
                    // Same tray, arrow tip at 13.4 — same clear gap.
                    c.drawPath(path(12, 3.8f, 12, 12.8f), stroke);
                    c.drawPath(path(6.8f, 8.4f, 12, 13.4f, 17.2f, 8.4f), stroke);
                    c.drawPath(tray(), stroke);
                    break;
                case CHEVRON_RIGHT:
                    c.drawPath(path(9, 5, 16, 12, 9, 19), stroke);
                    break;
                case CHEVRON_LEFT:
                    c.drawPath(path(15, 5, 8, 12, 15, 19), stroke);
                    break;
                case CHEVRON_DOWN:
                    c.drawPath(path(5, 9, 12, 16, 19, 9), stroke);
                    break;
                case CHEVRON_UP:
                    c.drawPath(path(5, 15, 12, 8, 19, 15), stroke);
                    break;
                case CHECK:
                    c.drawPath(path(4.5f, 12.5f, 9.5f, 17.5f, 19.5f, 6.5f), stroke);
                    break;
                case PAUSE: {
                    RectF a = new RectF(6.5f, 5, 10f, 19);
                    RectF b = new RectF(14f, 5, 17.5f, 19);
                    c.drawRoundRect(a, 1.6f, 1.6f, fill);
                    c.drawRoundRect(b, 1.6f, 1.6f, fill);
                    break;
                }
                case PLAY: {
                    Path p = new Path();
                    p.moveTo(8, 5.2f);
                    p.lineTo(18.5f, 12);
                    p.lineTo(8, 18.8f);
                    p.close();
                    Paint join = new Paint(fill);
                    join.setStrokeJoin(Paint.Join.ROUND);
                    c.drawPath(p, join);
                    break;
                }
                case FOLDER: {
                    Path p = new Path();
                    p.moveTo(3.5f, 18.5f);
                    p.lineTo(3.5f, 6.5f);
                    p.quadTo(3.5f, 5f, 5f, 5f);
                    p.lineTo(9.5f, 5f);
                    p.lineTo(12f, 7.5f);
                    p.lineTo(19f, 7.5f);
                    p.quadTo(20.5f, 7.5f, 20.5f, 9f);
                    p.lineTo(20.5f, 17f);
                    p.quadTo(20.5f, 18.5f, 19f, 18.5f);
                    p.close();
                    c.drawPath(p, stroke);
                    break;
                }
                case FILE: {
                    Path p = new Path();
                    p.moveTo(6, 20);
                    p.lineTo(6, 4);
                    p.lineTo(14.5f, 4);
                    p.lineTo(18.5f, 8);
                    p.lineTo(18.5f, 20);
                    p.close();
                    c.drawPath(p, stroke);
                    c.drawPath(path(14.5f, 4, 14.5f, 8, 18.5f, 8), stroke);
                    break;
                }
                case IMAGE:
                    c.drawRoundRect(new RectF(3.5f, 5, 20.5f, 19), 2.5f, 2.5f, stroke);
                    c.drawCircle(8.5f, 10, 1.7f, stroke);
                    c.drawPath(path(4.5f, 17.5f, 10, 12.5f, 13.5f, 15.5f, 16, 13.5f, 19.5f, 17.5f), stroke);
                    break;
                case VIDEO:
                    c.drawRoundRect(new RectF(3.5f, 5.5f, 20.5f, 18.5f), 2.5f, 2.5f, stroke);
                    Path tri = new Path();
                    tri.moveTo(10.2f, 9.2f);
                    tri.lineTo(15.2f, 12);
                    tri.lineTo(10.2f, 14.8f);
                    tri.close();
                    c.drawPath(tri, fill);
                    break;
                case PLUS:
                    c.drawPath(path(12, 5, 12, 19), stroke);
                    c.drawPath(path(5, 12, 19, 12), stroke);
                    break;
                case MORE:
                    c.drawCircle(5, 12, 1.9f, fill);
                    c.drawCircle(12, 12, 1.9f, fill);
                    c.drawCircle(19, 12, 1.9f, fill);
                    break;
                case SEARCH:
                    c.drawCircle(10.5f, 10.5f, 6.5f, stroke);
                    c.drawPath(path(15.5f, 15.5f, 20, 20), stroke);
                    break;
                case LOGO:
                    // Geometry lives in Logo.drawMark (Asif's chosen mark).
                    Logo.drawMark(c, 12f, 12f, 9.5f, 1f);
                    break;
                case GEAR: {
                    // Drawn gear: ring + 8 teeth + centre hole, one stroke.
                    c.drawCircle(12, 12, 6.2f, stroke);
                    c.drawCircle(12, 12, 2.6f, stroke);
                    float[][] teeth = {
                            {18.2f, 12, 20.8f, 12}, {16.4f, 16.4f, 18.2f, 18.2f},
                            {12, 18.2f, 12, 20.8f}, {7.6f, 16.4f, 5.8f, 18.2f},
                            {5.8f, 12, 3.2f, 12}, {7.6f, 7.6f, 5.8f, 5.8f},
                            {12, 5.8f, 12, 3.2f}, {16.4f, 7.6f, 18.2f, 5.8f}};
                    for (float[] t : teeth) c.drawPath(path(t[0], t[1], t[2], t[3]), stroke);
                    break;
                }
                case REFRESH: {
                    Path arc = new Path();
                    arc.addArc(new RectF(5, 5, 19, 19), -55, 295);
                    c.drawPath(arc, stroke);
                    c.drawPath(path(18.6f, 3.6f, 18.9f, 8.2f, 14.4f, 7.4f), stroke);
                    break;
                }
                case EXPAND:
                    // Full-screen corners, drawn: four open corner brackets.
                    c.drawPath(path(9, 4, 4, 4, 4, 9), stroke);
                    c.drawPath(path(15, 4, 20, 4, 20, 9), stroke);
                    c.drawPath(path(20, 15, 20, 20, 15, 20), stroke);
                    c.drawPath(path(9, 20, 4, 20, 4, 15), stroke);
                    break;
                case SHARE:
                    // Three linked dots, drawn (share to another app).
                    c.drawPath(path(8.2f, 10.8f, 15.8f, 6.2f), stroke);
                    c.drawPath(path(8.2f, 13.2f, 15.8f, 17.8f), stroke);
                    c.drawCircle(6, 12, 2.6f, stroke);
                    c.drawCircle(18, 5, 2.6f, stroke);
                    c.drawCircle(18, 19, 2.6f, stroke);
                    break;
                case TRASH:
                    c.drawPath(path(4.5f, 6.5f, 19.5f, 6.5f), stroke);
                    c.drawPath(path(9.5f, 6.5f, 9.5f, 4.5f, 14.5f, 4.5f, 14.5f, 6.5f), stroke);
                    c.drawPath(path(6.5f, 6.5f, 7.5f, 19.5f, 16.5f, 19.5f, 17.5f, 6.5f), stroke);
                    break;
            }
        }
    }
}
