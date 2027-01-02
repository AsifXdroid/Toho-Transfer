package com.asif.phonetransfer;

import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.animation.DecelerateInterpolator;
import android.transition.ChangeBounds;
import android.transition.ChangeTransform;
import android.transition.Fade;
import android.transition.TransitionSet;
import android.graphics.Typeface;
import android.os.Build;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Design system, v1.2 polish (Mimi's rules, 2027-01-01):
 * pure black, monochrome, one soft-green accent for state/progress only —
 * never decoration. Drawn line icons (Icons.java), no glyphs, no coloured
 * discs. Three weights only (400/500/600), tight type scale, 8dp grid,
 * 24dp margins, hairline borders, radii 20/14/full. Fake glass only on
 * floating surfaces (Mimi fake-glass recipe, v1.3.17, corrected
 * v1.3.18): flat translucent white 8% over near-black (dark first,
 * glassy second — NO vertical gradient wash), 1px white ~18%
 * border, thin barely-there inset line on the top edge only,
 * no heavy shadow, no live blur. Only floating pill /
 * progress sheet / menus / Sent strip / selection + floating progress
 * pills — never list items, grid cells, rows, hero, white Pause.
 * Subtraction is the polish.
 *
 * Asif colour rule (2027-01-01): black ~70%, white ~20%, green ~10%.
 * Green is rare and small, only where needed (state/progress/logo), and
 * ONLY the exact logo green #4ADE80 — no other green anywhere; opacity
 * variants of that same hue only if ever needed.
 */
public final class Ui {
    public static final int BG = Color.BLACK;
    public static final int SURFACE = Color.rgb(20, 20, 20);       // #141414
    public static final int SURFACE_2 = Color.rgb(13, 13, 13);     // #0D0D0D
    public static final int BORDER = Color.rgb(38, 38, 38);        // #262626 hairline
    public static final int TEXT = Color.WHITE;
    public static final int MUTED = Color.rgb(154, 154, 154);      // #9A9A9A
    public static final int FAINT = Color.rgb(102, 102, 102);      // #666666
    public static final int ACCENT = Color.rgb(74, 222, 128);      // #4ADE80 state/progress only
    public static final int DANGER = Color.rgb(248, 113, 113);     // #F87171 destructive text only
    public static final int GLASS = Color.argb(235, 13, 13, 13);   // near-black base under glass fill
    public static final int GLASS_SHEET = Color.argb(242, 10, 10, 10); // sheet near-black, dark first
    public static final int GLASS_FILL = Color.argb(20, 255, 255, 255);   // flat white 8%
    public static final int GLASS_FILL_PRESSED = Color.argb(31, 255, 255, 255); // flat white 12% pressed
    public static final int GLASS_BORDER = Color.argb(46, 255, 255, 255); // 1px white 18%
    public static final int GLASS_HANDLE = Color.argb(64, 255, 255, 255); // white 25%
    public static final int CELL = Color.rgb(26, 26, 26);          // thumbnail placeholder
    /** Highlighted-but-not-primary fill: translucent white ~11%. */
    public static final int HIGHLIGHT_FILL = Color.argb(28, 255, 255, 255);
    /** Container fill when one is truly needed: translucent white ~7%. */
    public static final int CONTAINER_FILL = Color.argb(18, 255, 255, 255);
    /** Big home-button fill/border: boundary must read at a glance
     *  (Asif, 2027-01-01: Send hero did not look like a button). */
    public static final int BUTTON_FILL = Color.argb(24, 255, 255, 255);
    public static final int BUTTON_PRESSED_FILL = Color.argb(52, 255, 255, 255);
    public static final int BUTTON_BORDER = Color.rgb(92, 92, 92); // #5C5C5C

    public static final int W_REGULAR = 400;
    public static final int W_MEDIUM = 500;
    public static final int W_SEMIBOLD = 600;

    private Ui() {}

    // Glass toggle (Asif, 2027-01-02): Settings switch, default OFF =
    // flat black floating surfaces; ON = corrected v1.3.18 glass.
    // GlassDrawable reads this on every draw, so flipping it applies
    // immediately to surfaces already on screen (refreshGlass below
    // invalidates the tree; onResume refresh covers other screens).
    private static volatile boolean glassOn = false;

    public static boolean glassEnabled() { return glassOn; }

    /** Re-read the persisted toggle (called from applyTheme). */
    public static void syncGlass(Context c) {
        try { glassOn = new Prefs(c).glassEnabled(); }
        catch (Throwable ignored) { glassOn = false; }
    }

    /** Flip + persist + repaint this screen now. */
    public static void setGlassEnabled(Activity a, boolean on) {
        glassOn = on;
        try { new Prefs(a).setGlassEnabled(on); }
        catch (Throwable ignored) {}
        refreshGlass(a);
    }

    /** Repaint every view so existing glass/flat surfaces swap now. */
    public static void refreshGlass(Activity a) {
        if (a == null) return;
        syncGlass(a);
        try {
            View decor = a.getWindow() == null ? null
                    : a.getWindow().getDecorView();
            invalidateTree(decor);
        } catch (Throwable ignored) {}
    }

    private static void invalidateTree(View v) {
        if (v == null) return;
        v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                invalidateTree(g.getChildAt(i));
            }
        }
    }

    public static int dp(Activity a, int dp) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, a.getResources().getDisplayMetrics());
    }

    /**
     * Edge-to-edge on every page (Asif 2027-01-01: black strips / not true
     * full screen, seen on other pages too): content draws behind
     * transparent system bars and into the display cutout; each screen
     * pads only its interactive chrome by the real insets (helpers
     * below), so no wasted strip and nothing hides under the bars.
     * Pure black ground stays; bar icons stay white.
     */
    public static void applyTheme(Activity a) {
        initFonts(a);
        syncGlass(a);
        // Defensive (v1.3.8 startup crash): window dressing must never
        // kill the app. Any OEM quirk here falls back to the theme's
        // black ground and the screen still renders.
        try {
            Window w = a.getWindow();
            if (w == null) return;
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 29) {
                w.setStatusBarContrastEnforced(false);
                w.setNavigationBarContrastEnforced(false);
            }
            WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(attrs);
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                WindowInsetsController c = w.getInsetsController();
                if (c != null) c.setSystemBarsAppearance(0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            } else {
                w.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }
            w.getDecorView().setBackgroundColor(BG);
        } catch (Throwable ignored) {
            // Theme already paints pure black; home must still open.
        }
    }

    /** [left, top, right, bottom] system-bar + cutout insets, px. */
    private static int[] barInsets(View v, WindowInsets insets, boolean cutoutOnly) {
        try {
        if (Build.VERSION.SDK_INT >= 30) {
            int types = WindowInsets.Type.displayCutout()
                    | (cutoutOnly ? 0 : WindowInsets.Type.systemBars());
            android.graphics.Insets i = insets.getInsets(types);
            return new int[]{i.left, i.top, i.right, i.bottom};
        }
        int l = cutoutOnly ? 0 : insets.getSystemWindowInsetLeft();
        int t = cutoutOnly ? 0 : insets.getSystemWindowInsetTop();
        int r = cutoutOnly ? 0 : insets.getSystemWindowInsetRight();
        int b = cutoutOnly ? 0 : insets.getSystemWindowInsetBottom();
        android.view.DisplayCutout cut = insets.getDisplayCutout();
        if (cut != null) {
            l = Math.max(l, cut.getSafeInsetLeft());
            t = Math.max(t, cut.getSafeInsetTop());
            r = Math.max(r, cut.getSafeInsetRight());
            b = Math.max(b, cut.getSafeInsetBottom());
        }
        return new int[]{l, t, r, b};
        } catch (Throwable ignored) {
            return new int[]{0, 0, 0, 0}; // base padding still applies
        }
    }

    /** Padding = base dp + real bar/cutout insets. For page chrome. */
    public static void insetPadding(Activity a, View v,
                                    int l, int t, int r, int b) {
        insetPadding(a, v, l, t, r, b, false);
    }

    /** Cutout-only variant: player overlay must not jump when the
     *  transient system bars swipe in over immersive video. */
    public static void insetPaddingCutout(Activity a, View v,
                                          int l, int t, int r, int b) {
        insetPadding(a, v, l, t, r, b, true);
    }

    private static void insetPadding(Activity a, View v,
                                     int l, int t, int r, int b,
                                     boolean cutoutOnly) {
        v.setPadding(dp(a, l), dp(a, t), dp(a, r), dp(a, b));
        v.setOnApplyWindowInsetsListener((view, insets) -> {
            int[] i = barInsets(view, insets, cutoutOnly);
            int nl = dp(a, l) + i[0], nt = dp(a, t) + i[1];
            int nr = dp(a, r) + i[2], nb = dp(a, b) + i[3];
            // Change-only: never feed a layout/insets loop at startup.
            if (view.getPaddingLeft() != nl || view.getPaddingTop() != nt
                    || view.getPaddingRight() != nr
                    || view.getPaddingBottom() != nb) {
                view.setPadding(nl, nt, nr, nb);
            }
            return insets;
        });
        v.post(v::requestApplyInsets);
    }

    /** Margins = base dp + real bar/cutout insets. Floating chrome. */
    public static void insetMargins(Activity a, View v,
                                    int l, int t, int r, int b) {
        insetMargins(a, v, l, t, r, b, false);
    }

    public static void insetMarginsCutout(Activity a, View v,
                                          int l, int t, int r, int b) {
        insetMargins(a, v, l, t, r, b, true);
    }

    private static void insetMargins(Activity a, View v,
                                     int l, int t, int r, int b,
                                     boolean cutoutOnly) {
        v.setOnApplyWindowInsetsListener((view, insets) -> {
            int[] i = barInsets(view, insets, cutoutOnly);
            ViewGroup.LayoutParams raw = view.getLayoutParams();
            if (raw instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp =
                        (ViewGroup.MarginLayoutParams) raw;
                int nl = dp(a, l) + i[0], nt = dp(a, t) + i[1];
                int nr = dp(a, r) + i[2], nb = dp(a, b) + i[3];
                if (lp.leftMargin != nl || lp.topMargin != nt
                        || lp.rightMargin != nr || lp.bottomMargin != nb) {
                    lp.leftMargin = nl;
                    lp.topMargin = nt;
                    lp.rightMargin = nr;
                    lp.bottomMargin = nb;
                    view.setLayoutParams(lp);
                }
            }
            return insets;
        });
        v.post(v::requestApplyInsets);
    }

    public static GradientDrawable rounded(Activity a, int fill, int stroke,
                                           int strokeDp, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(a, radiusDp));
        if (strokeDp > 0) d.setStroke(Math.max(1, dp(a, strokeDp)), stroke);
        return d;
    }

    /** Hairline-bordered rounded background (1px stroke, not 1dp). */
    public static GradientDrawable hairline(Activity a, int fill, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(a, radiusDp));
        d.setStroke(1, BORDER);
        return d;
    }

    /**
     * Tappable surface with a visible ending: filled + bordered at rest,
     * clearly brighter while pressed/focused. Every tappable on home uses
     * this (or a pill below) so nothing tappable looks like plain text,
     * and nothing plain looks tappable.
     */
    public static android.graphics.drawable.StateListDrawable buttonBackground(
            Activity a, int fill, int pressedFill, int stroke, int radiusDp) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(fill);
        normal.setCornerRadius(dp(a, radiusDp));
        if (stroke != 0) normal.setStroke(Math.max(1, dp(a, 1)), stroke);
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(pressedFill);
        pressed.setCornerRadius(dp(a, radiusDp));
        if (stroke != 0) pressed.setStroke(Math.max(1, dp(a, 1)), TEXT);
        android.graphics.drawable.StateListDrawable states =
                new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{android.R.attr.state_focused}, pressed);
        states.addState(new int[]{}, normal);
        return states;
    }


    /**
     * Fake glass (Mimi recipe, corrected v1.3.18): near-black base +
     * FLAT translucent white fill (8%, 12% pressed — no gradient wash,
     * sheet read washed light-grey before) + 1px white-18% border +
     * thin inset highlight line on the top edge only, barely-there.
     * No live blur, no heavy shadow. Floating surfaces only.
     */
    public static final class GlassDrawable
            extends android.graphics.drawable.Drawable {
        private final float radiusPx;
        private final float oneDp;
        private final boolean topOnly;
        private final boolean pressed;
        private final int base;
        private final boolean sheet;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        private final android.graphics.RectF rect = new android.graphics.RectF();

        GlassDrawable(Activity a, int radiusDp, boolean topOnly,
                      boolean pressed, boolean sheet) {
            this.radiusPx = dp(a, Math.min(radiusDp, 40));
            this.oneDp = dp(a, 1);
            this.topOnly = topOnly;
            this.pressed = pressed;
            this.base = sheet ? GLASS_SHEET : GLASS;
            this.sheet = sheet;
        }

        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            float r = Math.min(radiusPx, b.height() / 2f);
            rect.set(b.left, b.top, b.right, b.bottom);
            path.reset();
            if (topOnly) {
                path.addRoundRect(rect, new float[]{r, r, r, r, 0, 0, 0, 0},
                        android.graphics.Path.Direction.CW);
            } else {
                path.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW);
            }
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setShader(null);
            if (!glassOn) {
                // Flat black (glass OFF, the default): opaque near-black,
                // hairline border, pressed a touch lighter. No translucent
                // fill, no top sheen — nothing glassy left.
                paint.setColor(pressed ? Color.rgb(26, 26, 26)
                        : (sheet ? Color.rgb(10, 10, 10)
                                 : Color.rgb(13, 13, 13)));
                c.drawPath(path, paint);
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeWidth(1f);
                paint.setColor(pressed
                        ? Color.argb(115, 255, 255, 255) : BORDER);
                rect.inset(0.5f, 0.5f);
                path.reset();
                if (topOnly) {
                    path.addRoundRect(rect,
                            new float[]{r, r, r, r, 0, 0, 0, 0},
                            android.graphics.Path.Direction.CW);
                } else {
                    path.addRoundRect(rect, r, r,
                            android.graphics.Path.Direction.CW);
                }
                c.drawPath(path, paint);
                return;
            }
            paint.setColor(base);
            c.drawPath(path, paint);
            // Flat fill only — no vertical gradient (v1.3.18: the wash
            // made sheets read light-grey; dark first, glassy second).
            paint.setColor(pressed ? GLASS_FILL_PRESSED : GLASS_FILL);
            c.drawPath(path, paint);
            // Top highlight: thin inset line on the top edge only,
            // barely-there (white ~9%, 1dp, ends clear of the corners).
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(oneDp);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setColor(Color.argb(22, 255, 255, 255));
            float inset = Math.max(r * 0.7f, oneDp * 12f);
            float hy = b.top + oneDp * 1.5f;
            if (b.width() > inset * 2f) {
                c.drawLine(b.left + inset, hy, b.right - inset, hy, paint);
            }
            paint.setStrokeCap(android.graphics.Paint.Cap.BUTT);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(1f);
            paint.setColor(pressed
                    ? Color.argb(115, 255, 255, 255) : GLASS_BORDER);
            rect.inset(0.5f, 0.5f);
            path.reset();
            if (topOnly) {
                path.addRoundRect(rect, new float[]{r, r, r, r, 0, 0, 0, 0},
                        android.graphics.Path.Direction.CW);
            } else {
                path.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW);
            }
            c.drawPath(path, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter f) {
            paint.setColorFilter(f);
        }
        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /** Glass background, full radius (999 = pill). */
    public static GlassDrawable glass(Activity a, int radiusDp) {
        return new GlassDrawable(a, radiusDp, false, false, false);
    }

    /** Glass sheet background: radius 20 top corners only, slightly higher. */
    public static GlassDrawable glassSheet(Activity a) {
        return new GlassDrawable(a, 20, true, false, true);
    }

    /** Tappable glass: brighter fill + border while pressed/focused. */
    public static android.graphics.drawable.StateListDrawable glassButton(
            Activity a, int radiusDp) {
        android.graphics.drawable.StateListDrawable states =
                new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed},
                new GlassDrawable(a, radiusDp, false, true, false));
        states.addState(new int[]{android.R.attr.state_focused},
                new GlassDrawable(a, radiusDp, false, true, false));
        states.addState(new int[]{}, glass(a, radiusDp));
        return states;
    }

    // App's own embedded clean sans (v1.3.20): the phone remapped the
    // system "sans-serif" alias to Asif's script font, so no system
    // family can be trusted. Noto Sans subset (OFL) ships in res/font;
    // every TextView/EditText/dialog goes through weight()/text().
    private static Typeface fontRegular;
    private static Typeface fontMedium;
    private static Typeface fontSemibold;

    public static void initFonts(Context c) {
        if (fontRegular != null || c == null) return;
        try {
            fontRegular = c.getResources().getFont(R.font.toho_regular);
            fontMedium = c.getResources().getFont(R.font.toho_medium);
            fontSemibold = c.getResources().getFont(R.font.toho_semibold);
        } catch (Throwable ignored) {
            fontRegular = fontMedium = fontSemibold = null;
        }
    }

    public static Typeface weight(int w) {
        Typeface t = w >= W_SEMIBOLD ? fontSemibold
                : w >= W_MEDIUM ? fontMedium : fontRegular;
        if (t != null) return t;
        // Only before first Activity init; never the script-mapped alias
        // once embedded fonts are loaded.
        return Typeface.create("sans-serif",
                w >= W_SEMIBOLD ? Typeface.BOLD : Typeface.NORMAL);
    }

    // ---- type scale -------------------------------------------------------------
    // Hero 28–32 semibold, tracking −0.5, line-height 1.15. Section label 12
    // medium uppercase +1.2 grey. Body 15–16/1.45. Hint 13 grey.

    public static TextView text(Activity a, String s, float sp, int color, int weight) {
        initFonts(a);
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(weight(weight));
        return t;
    }

    /** Legacy shim for untouched call sites. */
    public static TextView text(Activity a, String s, float sp, int color, boolean bold) {
        return text(a, s, sp, color, bold ? W_SEMIBOLD : W_REGULAR);
    }

    public static TextView hero(Activity a, String s) {
        TextView t = text(a, s, 30, TEXT, W_SEMIBOLD);
        t.setLetterSpacing(-0.5f / 30f);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    public static TextView title(Activity a, String s, float sp) {
        TextView t = text(a, s, sp, TEXT, W_SEMIBOLD);
        t.setLetterSpacing(-0.4f / sp);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    public static TextView sectionLabel(Activity a, String s) {
        TextView t = text(a, s.toUpperCase(java.util.Locale.US), 12, FAINT, W_MEDIUM);
        t.setLetterSpacing(1.2f / 12f);
        return t;
    }

    public static TextView body(Activity a, String s) {
        TextView t = text(a, s, 15.5f, MUTED, W_REGULAR);
        t.setLineSpacing(0, 1.45f);
        return t;
    }

    public static TextView hint(Activity a, String s) {
        TextView t = text(a, s, 13, FAINT, W_REGULAR);
        t.setLineSpacing(0, 1.4f);
        return t;
    }

    /** Tabular numbers so %, speed and sizes don't jitter. */
    public static void tabular(TextView t) {
        t.setFontFeatureSettings("tnum");
    }

    // ---- animation (calm premium, 2027-01-01) -----------------------------------
    // Transform/opacity only (scale/translation/alpha), decelerate, no
    // bounce/overshoot, 120–350ms, never blocks input: every animation is
    // interruptible and touch stays live throughout. Respects the system
    // animator duration scale — 0 (animations off) means instant final state.

    public static float animScale(Context ctx) {
        if (ctx == null) return 1f;
        try {
            return Settings.Global.getFloat(ctx.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        } catch (Exception e) {
            return 1f;
        }
    }

    /** Duration in ms after the system scale; 0 when animations are off. */
    public static long dur(Context ctx, long ms) {
        float s = animScale(ctx);
        if (s <= 0f) return 0;
        return Math.max(1, Math.round(ms * Math.min(s, 2f)));
    }

    private static float dpF(View v, float dp) {
        return dp * v.getResources().getDisplayMetrics().density;
    }

    /** Fade + rise into place. dyDp = starting offset below final spot. */
    public static void fadeSlideIn(View v, float dyDp, long ms, long delayMs) {
        if (v == null) return;
        v.animate().cancel();
        long d = dur(v.getContext(), ms);
        if (d == 0) {
            v.setAlpha(1f); v.setTranslationY(0f);
            v.setScaleX(1f); v.setScaleY(1f);
            return;
        }
        v.setAlpha(0f);
        v.setTranslationY(dpF(v, dyDp));
        v.animate().alpha(1f).translationY(0f)
                .setDuration(d).setStartDelay(dur(v.getContext(), delayMs))
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Scale 0.8 -> 1 + fade in (digit landing, badge, check). */
    public static void popIn(View v, long delayMs) {
        if (v == null) return;
        v.animate().cancel();
        long d = dur(v.getContext(), 160);
        if (d == 0) { v.setAlpha(1f); v.setScaleX(1f); v.setScaleY(1f); return; }
        v.setAlpha(0f); v.setScaleX(0.8f); v.setScaleY(0.8f);
        v.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(d).setStartDelay(dur(v.getContext(), delayMs))
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Small settle tick 0.96 -> 1 (selection tap, count change). */
    public static void tick(View v) {
        if (v == null) return;
        long d = dur(v.getContext(), 140);
        if (d == 0) return;
        v.animate().cancel();
        v.setAlpha(1f); v.setTranslationY(0f);
        v.setScaleX(0.96f); v.setScaleY(0.96f);
        v.animate().scaleX(1f).scaleY(1f).setDuration(d)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Gentle wrong-code shake: ~6dp, two cycles, no red flash. */
    public static void shake(View v) {
        if (v == null) return;
        long d = dur(v.getContext(), 280);
        if (d == 0) { v.setTranslationX(0f); return; }
        float x = dpF(v, 6);
        ObjectAnimator a = ObjectAnimator.ofFloat(v, "translationX",
                0f, -x, x, -x * 0.6f, x * 0.6f, 0f);
        a.setDuration(d);
        a.setInterpolator(new DecelerateInterpolator());
        a.start();
    }

    /**
     * Press feedback: scale to 0.97 while touched, settle back on release.
     * Returns false from the touch listener so click/long-click are untouched.
     */
    public static void pressScale(View v) { pressScale(v, 0.97f); }

    public static void pressScale(final View v, final float pressed) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            long d = dur(view.getContext(),
                    ev.getActionMasked() == MotionEvent.ACTION_DOWN ? 120 : 160);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (d > 0) view.animate().scaleX(pressed).scaleY(pressed)
                            .setDuration(d)
                            .setInterpolator(new DecelerateInterpolator()).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (d > 0) view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(d)
                            .setInterpolator(new DecelerateInterpolator()).start();
                    else { view.setScaleX(1f); view.setScaleY(1f); }
                    break;
                default:
                    break;
            }
            return false; // never consume: clicks keep working
        });
    }

    /** Crossfade alpha to a target (dim/undim, disabled<->enabled settle). */
    public static void fadeTo(View v, float alpha, long ms) {
        if (v == null) return;
        if (Math.abs(v.getAlpha() - alpha) < 0.01f) { v.setAlpha(alpha); return; }
        long d = dur(v.getContext(), ms);
        v.animate().cancel();
        if (d == 0) { v.setAlpha(alpha); return; }
        v.animate().alpha(alpha).setDuration(d)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Slide a floating surface up into place (pill, strip, sheet). */
    public static void slideUpIn(View v, float dyDp, long ms) {
        fadeSlideIn(v, dyDp, ms, 0);
    }

    /** Slide down + fade out, then run end (usually remove/hide). */
    public static void slideDownOut(final View v, float dyDp, long ms,
                                    final Runnable end) {
        if (v == null) { if (end != null) end.run(); return; }
        v.animate().cancel();
        long d = dur(v.getContext(), ms);
        if (d == 0) {
            v.setAlpha(1f); v.setTranslationY(0f);
            if (end != null) end.run();
            return;
        }
        v.animate().alpha(0f).translationY(dpF(v, dyDp)).setDuration(d)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    v.setAlpha(1f); v.setTranslationY(0f);
                    if (end != null) end.run();
                }).start();
    }

    /** Smooth height expand (Sent strip fold). Input stays live. */
    public static void expandView(final View v) {
        if (v == null) return;
        long d = dur(v.getContext(), 260);
        v.setVisibility(View.VISIBLE);
        if (d == 0) { v.setAlpha(1f); return; }
        int w = v.getWidth() > 0 ? v.getWidth()
                : v.getResources().getDisplayMetrics().widthPixels;
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int target = v.getMeasuredHeight();
        final ViewGroup.LayoutParams lp = v.getLayoutParams();
        final int oldH = lp.height;
        lp.height = 0;
        v.setLayoutParams(lp);
        v.setAlpha(0f);
        ValueAnimator a = ValueAnimator.ofInt(0, target);
        a.setDuration(d);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(anim -> {
            lp.height = (Integer) anim.getAnimatedValue();
            v.setLayoutParams(lp);
            v.setAlpha(target == 0 ? 1f
                    : Math.min(1f, (Integer) anim.getAnimatedValue() / (float) target));
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator anim) {
                lp.height = oldH;
                v.setLayoutParams(lp);
                v.setAlpha(1f);
            }
            @Override public void onAnimationCancel(android.animation.Animator anim) {
                lp.height = oldH;
                v.setLayoutParams(lp);
                v.setAlpha(1f);
            }
        });
        a.start();
    }

    /** Smooth height collapse, then GONE (Sent strip fold). */
    public static void collapseView(final View v) {
        if (v == null) return;
        long d = dur(v.getContext(), 220);
        if (d == 0 || v.getHeight() == 0) {
            v.setVisibility(View.GONE); v.setAlpha(1f); return;
        }
        final int start = v.getHeight();
        final ViewGroup.LayoutParams lp = v.getLayoutParams();
        final int oldH = lp.height;
        ValueAnimator a = ValueAnimator.ofInt(start, 0);
        a.setDuration(d);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(anim -> {
            lp.height = (Integer) anim.getAnimatedValue();
            v.setLayoutParams(lp);
            v.setAlpha(start == 0 ? 0f
                    : (Integer) anim.getAnimatedValue() / (float) start);
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator anim) {
                v.setVisibility(View.GONE);
                lp.height = oldH;
                v.setLayoutParams(lp);
                v.setAlpha(1f);
            }
            @Override public void onAnimationCancel(android.animation.Animator anim) {
                v.setVisibility(View.GONE);
                lp.height = oldH;
                v.setLayoutParams(lp);
                v.setAlpha(1f);
            }
        });
        a.start();
    }

    /** Entrance stagger for list rows: first screenful only, cap 8, 30ms apart. */
    public static void staggerChildren(ViewGroup parent, int cap) {
        if (parent == null) return;
        int n = Math.min(parent.getChildCount(), cap);
        for (int i = 0; i < n; i++) {
            fadeSlideIn(parent.getChildAt(i), 8, 220, i * 30L);
        }
    }

    /** Fade a text colour (status word grey <-> green). */
    public static void colorFade(final TextView t, int toColor, long ms) {
        if (t == null) return;
        int from = t.getCurrentTextColor();
        if (from == toColor) return;
        long d = dur(t.getContext(), ms);
        if (d == 0) { t.setTextColor(toColor); return; }
        ValueAnimator a = ValueAnimator.ofObject(new ArgbEvaluator(), from, toColor);
        a.setDuration(d);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(anim -> t.setTextColor((Integer) anim.getAnimatedValue()));
        a.start();
    }

    /** One soft pulse (laptop just found). */
    public static void pulseOnce(View v) {
        if (v == null) return;
        long d = dur(v.getContext(), 320);
        if (d == 0) return;
        v.animate().cancel();
        v.setScaleX(1f); v.setScaleY(1f);
        v.animate().scaleX(1.7f).scaleY(1.7f).setDuration(d / 2)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(d / 2)
                        .setInterpolator(new DecelerateInterpolator()).start())
                .start();
    }

    /** Slow alpha breathing while searching; caller must stop it (no leak). */
    public static ValueAnimator startPulse(final View v) {
        if (v == null || dur(v.getContext(), 900) == 0) return null;
        ValueAnimator a = ValueAnimator.ofFloat(1f, 0.3f);
        a.setDuration(dur(v.getContext(), 900));
        a.setRepeatMode(ValueAnimator.REVERSE);
        a.setRepeatCount(ValueAnimator.INFINITE);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(anim -> v.setAlpha((Float) anim.getAnimatedValue()));
        a.start();
        return a;
    }

    public static void stopPulse(View v, ValueAnimator a) {
        if (a != null) a.cancel();
        if (v != null) {
            v.animate().cancel(); v.setAlpha(1f);
            if (v instanceof ViewGroup && ((ViewGroup) v).getChildCount() > 0) {
                ((ViewGroup) v).getChildAt(0).setAlpha(1f);
            }
        }
    }

    /**
     * Calm loading skeleton (Asif): dark grey rounded thumbnail
     * placeholders with a gentle alpha pulse, so an empty black
     * grid never reads as "nothing there". No shimmer sweep, no
     * bounce; animator-scale off = still placeholders. Caller
     * shows/hides it and stops the pulse on hide/destroy.
     */
    public static LinearLayout skeletonGrid(Activity a) {
        // Root stays fully opaque: pulsing the whole skeleton alpha
        // let the old grid ghost through during folder opens (Asif
        // video lag/ghosting). Only the inner cells breathe.
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setClickable(true); // taps don't fall through to grid
        root.setFocusable(true);
        LinearLayout cells = new LinearLayout(a);
        cells.setOrientation(LinearLayout.VERTICAL);
        root.addView(cells, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int r = 0; r < 5; r++) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                View cell = new View(a);
                cell.setBackground(rounded(a, Color.rgb(30, 30, 30), 0, 0, 8));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, dp(a, 118), 1f);
                lp.setMargins(dp(a, 1), dp(a, 1), dp(a, 1), dp(a, 1));
                row.addView(cell, lp);
            }
            cells.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return root;
    }

    /** Gentle skeleton breathing; null when animations are off. */
    public static ValueAnimator startSkeletonPulse(final View v) {
        if (v == null || dur(v.getContext(), 900) == 0) return null;
        // Pulse only the cells container; the opaque root must never
        // fade or the previous screen shows through (ghosting).
        final View target = (v instanceof ViewGroup
                && ((ViewGroup) v).getChildCount() > 0)
                ? ((ViewGroup) v).getChildAt(0) : v;
        ValueAnimator a = ValueAnimator.ofFloat(1f, 0.55f);
        a.setDuration(dur(v.getContext(), 900));
        a.setRepeatMode(ValueAnimator.REVERSE);
        a.setRepeatCount(ValueAnimator.INFINITE);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(anim -> target.setAlpha((Float) anim.getAnimatedValue()));
        a.start();
        return a;
    }

    // Screen transitions via res/anim (looked up by name so no generated R
    // is needed for the local javac check; packaged build resolves the same).
    private static int animRes(Activity a, String name, int fallback) {
        int id = a.getResources().getIdentifier(name, "anim", a.getPackageName());
        return id != 0 ? id : fallback;
    }

    /** Home -> Send/Get: new screen slides in, home settles back. */
    public static void transitionForward(Activity a) {
        if (a == null || dur(a, 260) == 0) return;
        a.overridePendingTransition(
                animRes(a, "slide_in_right", android.R.anim.slide_in_left),
                animRes(a, "slide_out_left", android.R.anim.fade_out));
    }

    /** Back to home: reverse of transitionForward. */
    public static void transitionBack(Activity a) {
        if (a == null || dur(a, 260) == 0) return;
        a.overridePendingTransition(
                animRes(a, "slide_in_left", android.R.anim.fade_in),
                animRes(a, "slide_out_right", android.R.anim.slide_out_right));
    }


    // ---- Asif animations v1.3.21: tab glide / shared element / number
    // roll / stack recede. Calm, meaningful, all <300ms, transform+alpha
    // only, animator-scale respected (0 = instant final state). ----

    /** Number roll: new value rolls in from below (up) / above (down). */
    public static void rollText(TextView t, String next, boolean up) {
        if (t == null || next == null) return;
        CharSequence old = t.getText();
        if (next.contentEquals(old == null ? "" : old)) return;
        t.setText(next);
        long d = dur(t.getContext(), 180);
        if (d == 0) { t.setAlpha(1f); t.setTranslationY(0f); return; }
        t.animate().cancel();
        t.setAlpha(0.35f);
        t.setTranslationY(dpF(t, up ? 7 : -7));
        t.animate().alpha(1f).translationY(0f).setDuration(d)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Roll the number inside a count pill ("N selected"). */
    public static void rollCountPill(LinearLayout pill, int count) {
        if (pill == null) return;
        for (int i = 0; i < pill.getChildCount(); i++) {
            if (pill.getChildAt(i) instanceof TextView) {
                TextView t = (TextView) pill.getChildAt(i);
                int old = -1;
                try {
                    String cur = String.valueOf(t.getText());
                    old = Integer.parseInt(cur.split(" ")[0]);
                } catch (Exception ignored) {}
                rollText(t, count + " selected", count >= old);
                return;
            }
        }
    }

    public static final String SHARED_PREVIEW = "toho-preview-shared";

    /** Destination side: stage carries the shared element. Call before
     *  setContentView. No-op when animations are off. */
    public static void prepareSharedPreview(Activity a, View stage) {
        if (a == null || stage == null || dur(a, 260) == 0) return;
        try {
            Window w = a.getWindow();
            w.requestFeature(Window.FEATURE_CONTENT_TRANSITIONS);
            TransitionSet shared = new TransitionSet()
                    .addTransition(new ChangeBounds())
                    .addTransition(new ChangeTransform())
                    .setDuration(dur(a, 260))
                    .setInterpolator(new DecelerateInterpolator());
            w.setSharedElementEnterTransition(shared);
            w.setSharedElementReturnTransition(shared);
            Fade fade = new Fade();
            fade.setDuration(dur(a, 180));
            w.setEnterTransition(fade);
            w.setReturnTransition(fade);
            stage.setTransitionName(SHARED_PREVIEW);
        } catch (Throwable ignored) {
            stage.setTransitionName(null);
        }
    }

    private static View sharedSource(View cell) {
        // Thumbnail itself (child 0), not badges/markers on the cell.
        if (cell instanceof ViewGroup && ((ViewGroup) cell).getChildCount() > 0) {
            return ((ViewGroup) cell).getChildAt(0);
        }
        return cell;
    }

    /** Source side: grid thumbnail grows into the preview stage.
     *  Returns false when animations off / no cell (caller falls back
     *  to the plain slide transition). */
    public static boolean startSharedPreview(Activity a, Intent intent,
                                             View cell, int requestCode) {
        if (a == null || intent == null || cell == null || dur(a, 260) == 0) {
            return false;
        }
        try {
            View src = sharedSource(cell);
            src.setTransitionName(SHARED_PREVIEW);
            android.os.Bundle opts = ActivityOptions
                    .makeSceneTransitionAnimation(a, src, SHARED_PREVIEW)
                    .toBundle();
            if (requestCode >= 0) a.startActivityForResult(intent, requestCode, opts);
            else a.startActivity(intent, opts);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** True when this preview arrived via the shared element and the
     *  stage still carries it (not swiped away from the tapped item). */
    public static boolean hasSharedPreview(Activity a, View stage) {
        return a != null && stage != null && dur(a, 260) > 0
                && SHARED_PREVIEW.equals(stage.getTransitionName());
    }

    // Stack recede: content behind a sheet scales back a touch and
    // dims, so the sheet reads as the top of a stack. Restored on
    // dismiss; nested sheets counted so restore happens once.
    private static final java.util.Map<Activity, Integer> recedeDepth =
            new java.util.WeakHashMap<>();

    private static View activityContent(Activity a) {
        try {
            ViewGroup content = a.findViewById(android.R.id.content);
            return content != null && content.getChildCount() > 0
                    ? content.getChildAt(0) : null;
        } catch (Throwable ignored) { return null; }
    }

    public static void recedeBehindSheet(Activity a) {
        if (a == null) return;
        synchronized (recedeDepth) {
            Integer n = recedeDepth.get(a);
            recedeDepth.put(a, n == null ? 1 : n + 1);
            if (n != null && n > 0) return;
        }
        View root = activityContent(a);
        if (root == null) return;
        long d = dur(a, 260);
        root.animate().cancel();
        if (d == 0) return;
        root.setPivotX(root.getWidth() / 2f);
        root.setPivotY(root.getHeight() / 2f);
        root.animate().scaleX(0.965f).scaleY(0.965f).alpha(0.78f)
                .translationY(-dpF(root, 6)).setDuration(d)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    public static void restoreBehindSheet(Activity a) {
        if (a == null) return;
        synchronized (recedeDepth) {
            Integer n = recedeDepth.get(a);
            if (n == null) return;
            if (n > 1) { recedeDepth.put(a, n - 1); return; }
            recedeDepth.remove(a);
        }
        View root = activityContent(a);
        if (root == null) return;
        long d = dur(a, 240);
        root.animate().cancel();
        if (d == 0) {
            root.setScaleX(1f); root.setScaleY(1f);
            root.setAlpha(1f); root.setTranslationY(0f);
            return;
        }
        root.animate().scaleX(1f).scaleY(1f).alpha(1f).translationY(0f)
                .setDuration(d)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Bottom-sheet window animation (slide up + dim fade). */
    public static void applySheetWindowAnimation(Activity a, Window w) {
        if (a == null || w == null) return;
        int id = a.getResources().getIdentifier(
                "SheetAnimation", "style", a.getPackageName());
        if (id != 0 && dur(a, 300) > 0) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.windowAnimations = id;
            w.setAttributes(lp);
        }
    }

    public static LinearLayout column(Activity a) {
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        int pad = dp(a, 24);
        root.setPadding(pad, pad, pad, pad);
        return root;
    }

    /** Quiet text action — only for things that can wait. Big tap area. */
    public static TextView quietAction(Activity a, String s, int color) {
        TextView t = text(a, s, 15, color, W_MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(a, 12), dp(a, 12), dp(a, 12), dp(a, 12));
        // Quiet at rest, but pressed state proves it is tappable.
        t.setBackground(buttonBackground(a, Color.TRANSPARENT,
                HIGHLIGHT_FILL, 0, 999));
        t.setClickable(true);
        t.setFocusable(true);
        pressScale(t, 0.98f);
        return t;
    }

    /** Screen header: title left, quiet action right. */
    public static LinearLayout header(Activity a, String title, View action) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = title(a, title, 24);
        row.addView(t, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (action != null) row.addView(action);
        return row;
    }

    /** White filled pill — the one primary action. Black semibold words. */
    public static LinearLayout primaryPill(Activity a, Icons.Kind icon, String label) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBackground(buttonBackground(a, Color.WHITE,
                Color.rgb(214, 214, 214), 0, 999));
        row.setPadding(dp(a, 24), 0, dp(a, 24), 0);
        row.setClickable(true);
        row.setFocusable(true);
        if (icon != null) {
            View iv = Icons.view(a, icon, 20, Color.BLACK);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(a, 20), dp(a, 20));
            lp.rightMargin = dp(a, 8);
            row.addView(iv, lp);
        }
        TextView t = text(a, label, 15.5f, Color.BLACK, W_SEMIBOLD);
        tabular(t);
        t.setGravity(Gravity.CENTER);
        row.addView(t);
        pressScale(row);
        return row;
    }

    /** Highlighted secondary pill: translucent white + hairline, white words. */
    public static LinearLayout highlightPill(Activity a, Icons.Kind icon, String label) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBackground(buttonBackground(a, HIGHLIGHT_FILL,
                BUTTON_PRESSED_FILL, BUTTON_BORDER, 999));
        row.setPadding(dp(a, 24), 0, dp(a, 24), 0);
        row.setClickable(true);
        row.setFocusable(true);
        if (icon != null) {
            View iv = Icons.view(a, icon, 20, TEXT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(a, 20), dp(a, 20));
            lp.rightMargin = dp(a, 8);
            row.addView(iv, lp);
        }
        TextView t = text(a, label, 15.5f, TEXT, W_SEMIBOLD);
        tabular(t);
        t.setGravity(Gravity.CENTER);
        row.addView(t);
        pressScale(row);
        return row;
    }

    public static void setPillLabel(LinearLayout pill, String label) {
        for (int i = 0; i < pill.getChildCount(); i++) {
            View v = pill.getChildAt(i);
            if (v instanceof TextView) ((TextView) v).setText(label);
        }
    }

    public static void setPillIcon(LinearLayout pill, Icons.Kind kind, int color) {
        for (int i = 0; i < pill.getChildCount(); i++) {
            View v = pill.getChildAt(i);
            if (v instanceof Icons.IconView) {
                Icons.IconView old = (Icons.IconView) v;
                if (old.kind() == kind) { old.setColor(color); return; }
                Icons.IconView fresh = new Icons.IconView(pill.getContext(), kind, color);
                fresh.setLayoutParams(old.getLayoutParams());
                pill.removeViewAt(i);
                pill.addView(fresh, i);
                fadeSlideIn(fresh, 0, 180, 0); // icon crossfade (alpha only)
                return;
            }
        }
    }

    /**
     * Floating selection pill, only when something is selected:
     * "12 selected · Send". White filled — it is the primary action.
     */
    public static LinearLayout pill(Activity a, String left, String actionWord) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBackground(rounded(a, Color.WHITE, 0, 0, 999));
        row.setPadding(dp(a, 24), dp(a, 15), dp(a, 24), dp(a, 15));
        row.setClickable(true);
        row.setFocusable(true);
        TextView l = text(a, left, 15.5f, Color.rgb(90, 90, 90), W_MEDIUM);
        tabular(l);
        row.addView(l);
        TextView dot = text(a, "  ·  ", 15.5f, Color.rgb(160, 160, 160), W_REGULAR);
        row.addView(dot);
        TextView act = text(a, actionWord, 15.5f, Color.BLACK, W_SEMIBOLD);
        row.addView(act);
        pressScale(row);
        return row;
    }

    /** Update a selection pill in place (no rebuild, so no entrance replay). */
    public static void setSelectionPill(LinearLayout pill, String left, String actionWord) {
        if (pill == null || pill.getChildCount() < 3) return;
        if (pill.getChildAt(0) instanceof TextView) {
            ((TextView) pill.getChildAt(0)).setText(left);
        }
        if (pill.getChildAt(2) instanceof TextView) {
            ((TextView) pill.getChildAt(2)).setText(actionWord);
        }
    }

    /**
     * Selection-mode count pill (Asif, 2027-01-01): replaces the
     * screen title while picking — "N selected", small and plain.
     * The count lives here, never crammed into the Send/Save button.
     */
    public static LinearLayout countPill(Activity a, String label) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(glassButton(a, 999));
        row.setPadding(dp(a, 12), 0, dp(a, 12), 0);
        row.setMinimumHeight(dp(a, 38));
        row.setElevation(dp(a, 3));
        TextView t = text(a, label, 13.5f, TEXT, W_SEMIBOLD);
        tabular(t);
        t.setMaxLines(1);
        row.addView(t);
        return row;
    }

    /**
     * Big primary action for the selection bar (Asif): Send/Save
     * only, taking most of the bar's width, with just a little
     * icon button beside it. White filled, clearly tappable.
     */
    public static LinearLayout bigActionPill(Activity a, String actionWord) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBackground(buttonBackground(a, Color.WHITE,
                Color.rgb(214, 214, 214), 0, 999));
        row.setPadding(dp(a, 24), 0, dp(a, 24), 0);
        row.setMinimumHeight(dp(a, 56));
        row.setElevation(dp(a, 3));
        row.setClickable(true);
        row.setFocusable(true);
        TextView act = text(a, actionWord, 16f, Color.BLACK, W_SEMIBOLD);
        act.setGravity(Gravity.CENTER);
        act.setMaxLines(1);
        row.addView(act);
        pressScale(row, 0.98f);
        return row;
    }

    public static void setBigActionLabel(LinearLayout pill, String actionWord) {
        if (pill == null) return;
        for (int i = 0; i < pill.getChildCount(); i++) {
            if (pill.getChildAt(i) instanceof TextView) {
                ((TextView) pill.getChildAt(i)).setText(actionWord);
            }
        }
    }

    /** Full-width bottom selection bar: big action + little icon. */
    public static FrameLayout.LayoutParams selectionBarParams(Activity a) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.bottomMargin = dp(a, 24);
        lp.leftMargin = dp(a, 16);
        lp.rightMargin = dp(a, 16);
        return lp;
    }

    public static FrameLayout.LayoutParams pillParams(Activity a) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(a, 24);
        lp.leftMargin = dp(a, 16);
        lp.rightMargin = dp(a, 16);
        return lp;
    }

    /** Selection count badge (white circle, black number) for grid cells. */
    public static TextView countBadge(Activity a) {
        TextView t = new TextView(a);
        t.setTextSize(12);
        t.setTypeface(weight(W_SEMIBOLD));
        tabular(t);
        t.setTextColor(Color.BLACK);
        t.setGravity(Gravity.CENTER);
        t.setBackground(rounded(a, Color.WHITE, 0, 0, 999));
        return t;
    }

    /** White selection ring drawn over a thumbnail cell. */
    public static GradientDrawable selectionRing(Activity a) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.TRANSPARENT);
        d.setStroke(dp(a, 3), Color.WHITE);
        return d;
    }

    /** Small marker inside a thumbnail corner (duration, size, tag). */
    public static TextView cellMarker(Activity a, String s, float sp) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTypeface(weight(W_MEDIUM));
        tabular(t);
        t.setTextColor(TEXT);
        t.setBackground(rounded(a, Color.argb(165, 0, 0, 0), 0, 0, 6));
        t.setPadding(dp(a, 6), dp(a, 2), dp(a, 6), dp(a, 2));
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    // ---- bottom-sheet dialogs (menus, confirms, text input) ---------------------

    public static final class SheetAction {
        public final String label;
        public final String sub;
        public final Icons.Kind icon;
        public final boolean danger;
        public final Runnable run;
        public SheetAction(String label, String sub, Icons.Kind icon, boolean danger, Runnable run) {
            this.label = label; this.sub = sub; this.icon = icon;
            this.danger = danger; this.run = run;
        }
    }

    private static Dialog bottomDialog(Activity a) {
        initFonts(a);
        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.55f;
            w.setAttributes(lp);
            applySheetWindowAnimation(a, w);
        }
        return d;
    }

    /**
     * Show a bottom sheet FULL WIDTH. The width must be forced AFTER
     * show(): setLayout() before setContentView()/show() is reset by the
     * Dialog window, which left every sheet a narrow squeezed column in
     * the centre with text truncated mid-word (Asif screenshot,
     * 2027-01-01). Shell also gets MATCH_PARENT params so its children
     * measure against the real sheet width and wrap normally.
     * Edge-to-edge on phones; capped + centred on very wide screens.
     */
    public static void showSheet(Activity a, Dialog d, View shell) {
        showSheet(a, d, shell, null);
    }

    public static void showSheet(Activity a, Dialog d, View shell,
                                 Runnable onDismiss) {
        recedeBehindSheet(a);
        final boolean[] restored = {false};
        d.setOnDismissListener(dialog -> {
            if (!restored[0]) { restored[0] = true; restoreBehindSheet(a); }
            if (onDismiss != null) onDismiss.run();
        });
        d.setContentView(shell, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            int screenW = a.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(screenW, dp(a, 560));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.width = width;
            lp.horizontalMargin = 0f;
            w.setAttributes(lp);
        }
    }

    /** Add a view at full sheet width so its text wraps, never squeezes. */
    private static void addFull(LinearLayout shell, View v) {
        shell.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static LinearLayout sheetShell(Activity a) {
        LinearLayout shell = new LinearLayout(a);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackground(glassSheet(a));
        shell.setPadding(dp(a, 24), dp(a, 12), dp(a, 24), dp(a, 24));
        View handle = new View(a);
        handle.setBackground(rounded(a, GLASS_HANDLE, 0, 0, 999));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(a, 36), dp(a, 4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = dp(a, 20);
        shell.addView(handle, hLp);
        return shell;
    }

    /** Update download progress: big %, thin bar, MB line, Cancel. */
    public static final class DownloadProgress {
        private final Dialog dialog;
        private final TextView pct;
        private final TextView line;
        private final ProgressBar bar;
        public volatile boolean cancelled = false;

        private DownloadProgress(Activity a, String title) {
            dialog = bottomDialog(a);
            dialog.setCancelable(true); // back = cancel this step only
            dialog.setOnCancelListener(d -> { cancelled = true; line.setText("Cancelling…"); });
            LinearLayout shell = sheetShell(a);
            addFull(shell, title(a, title, 22));
            pct = text(a, "0%", 44, TEXT, W_SEMIBOLD);
            tabular(pct);
            pct.setPadding(0, dp(a, 14), 0, 0);
            addFull(shell, pct);
            bar = new ProgressBar(a, null,
                    android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(BORDER));
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 4));
            barLp.topMargin = dp(a, 14);
            barLp.bottomMargin = dp(a, 14);
            shell.addView(bar, barLp);
            line = text(a, "Starting download…", 14, MUTED, W_REGULAR);
            tabular(line);
            addFull(shell, line);
            TextView cancel = quietAction(a, "Cancel download", MUTED);
            cancel.setOnClickListener(v -> {
                cancelled = true;
                line.setText("Cancelling…");
            });
            addFull(shell, cancel);
            showSheet(a, dialog, shell);
        }

        /** Main thread. total <= 0 = size unknown. */
        public void setProgress(long done, long total) {
            if (total > 0) {
                int p = (int) Math.min(100, done * 100 / total);
                rollText(pct, p + "%", true);
                bar.setProgress(p * 10);
                line.setText(String.format(java.util.Locale.US,
                        "%.1f MB of %.1f MB", done / 1048576.0,
                        total / 1048576.0));
            } else {
                line.setText(String.format(java.util.Locale.US,
                        "%.1f MB downloaded", done / 1048576.0));
            }
        }

        /** Main thread: stage words under the bar (share prep). */
        public void setStage(String s) { line.setText(s); }

        public void dismiss() {
            try { dialog.dismiss(); } catch (Throwable ignored) {}
        }
    }

    public static DownloadProgress downloadProgress(Activity a, String title) {
        return new DownloadProgress(a, title);
    }

    /** Plain-words action sheet. Cancel is a quiet row at the bottom. */
    public static void actionSheet(Activity a, String title, String subtitle,
                                   List<SheetAction> actions) {
        Dialog d = bottomDialog(a);
        LinearLayout shell = sheetShell(a);
        if (title != null && !title.isEmpty()) {
            TextView t = title(a, title, 20);
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            addFull(shell, t);
        }
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = body(a, subtitle);
            s.setPadding(0, dp(a, 8), 0, 0);
            addFull(shell, s);
        }
        ScrollView scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(a, 16), 0, 0);
        for (SheetAction act : actions) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(a, 4), dp(a, 14), dp(a, 4), dp(a, 14));
            row.setClickable(true);
            row.setFocusable(true);
            int color = act.danger ? DANGER : TEXT;
            if (act.icon != null) {
                View iv = Icons.view(a, act.icon, 24, color);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(a, 24), dp(a, 24));
                lp.rightMargin = dp(a, 16);
                row.addView(iv, lp);
            }
            LinearLayout texts = new LinearLayout(a);
            texts.setOrientation(LinearLayout.VERTICAL);
            addFull(texts, text(a, act.label, 16, color, W_MEDIUM));
            if (act.sub != null && !act.sub.isEmpty()) {
                TextView sub = hint(a, act.sub);
                sub.setPadding(0, dp(a, 2), 0, 0);
                addFull(texts, sub);
            }
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pressScale(row, 0.99f);
            row.setOnClickListener(v -> {
                d.dismiss();
                if (act.run != null) act.run.run();
            });
            list.addView(row);
        }
        scroll.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        shell.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView cancel = quietAction(a, "Cancel", MUTED);
        cancel.setOnClickListener(v -> d.dismiss());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(a, 8);
        shell.addView(cancel, cLp);
        showSheet(a, d, shell);
    }

    public interface TextInputCallback { void onText(String value); }

    /** One-field sheet: new folder, rename. Plain words, white confirm pill. */
    public static void textInputSheet(Activity a, String title, String subtitle,
                                      String initial, String confirmWord,
                                      TextInputCallback cb) {
        Dialog d = bottomDialog(a);
        LinearLayout shell = sheetShell(a);
        addFull(shell, title(a, title, 20));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = body(a, subtitle);
            s.setPadding(0, dp(a, 8), 0, 0);
            addFull(shell, s);
        }
        EditText input = new EditText(a);
        input.setText(initial == null ? "" : initial);
        input.setTextSize(17);
        input.setTypeface(weight(W_MEDIUM));
        input.setTextColor(TEXT);
        input.setHintTextColor(FAINT);
        input.setHint("Name");
        input.setSingleLine(true);
        input.setBackground(hairline(a, SURFACE_2, 14));
        input.setPadding(dp(a, 16), dp(a, 14), dp(a, 16), dp(a, 14));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iLp.topMargin = dp(a, 20);
        shell.addView(input, iLp);
        if (initial != null && !initial.isEmpty()) {
            int dot = initial.lastIndexOf('.');
            input.setSelection(0, dot > 0 ? dot : initial.length());
        }
        LinearLayout confirm = primaryPill(a, null, confirmWord);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 52));
        pLp.topMargin = dp(a, 16);
        confirm.setOnClickListener(v -> {
            String v2 = input.getText().toString().trim();
            d.dismiss();
            cb.onText(v2);
        });
        shell.addView(confirm, pLp);
        TextView cancel = quietAction(a, "Cancel", MUTED);
        cancel.setOnClickListener(v -> d.dismiss());
        addFull(shell, cancel);
        showSheet(a, d, shell);
        input.requestFocus();
        Window w = d.getWindow();
        if (w != null) w.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
    }


    /** Minimal bullet sheet (Asif: bullets, not excessive info). */
    public static void bulletSheet(Activity a, String title, String[] bullets,
                                   String primaryLabel, Runnable primaryAction) {
        Dialog d = bottomDialog(a);
        LinearLayout shell = sheetShell(a);
        addFull(shell, title(a, title, 21));
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(a, 18), 0, dp(a, 4));
        for (String b : bullets) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView dot = text(a, "\u2022", 15, ACCENT, W_SEMIBOLD);
            dot.setPadding(0, 0, dp(a, 12), 0);
            row.addView(dot);
            TextView line = text(a, b, 15.5f, MUTED, W_REGULAR);
            line.setLineSpacing(0, 1.35f);
            row.addView(line, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(a, 14);
            list.addView(row, rLp);
        }
        addFull(shell, list);
        LinearLayout pill = primaryPill(a, null, primaryLabel);
        pill.setOnClickListener(v -> {
            d.dismiss();
            if (primaryAction != null) primaryAction.run();
        });
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 52));
        pLp.topMargin = dp(a, 10);
        shell.addView(pill, pLp);
        TextView close = quietAction(a, "Not now", MUTED);
        close.setOnClickListener(v -> d.dismiss());
        addFull(shell, close);
        showSheet(a, d, shell);
    }

    /**
     * Polished result/error sheet: what happened, what is safe, one proper
     * pill for the next action. Technical detail only behind "Details".
     */
    public static void resultSheet(Activity a, String title, String body,
                                   String safeLine, String primaryLabel,
                                   Runnable primaryAction, String details) {
        resultSheet(a, title, body, safeLine, primaryLabel, primaryAction,
                null, null, details);
    }

    public static void resultSheet(Activity a, String title, String body,
                                   String safeLine, String primaryLabel,
                                   Runnable primaryAction, String details,
                                   boolean showClose) {
        resultSheet(a, title, body, safeLine, primaryLabel, primaryAction,
                null, null, details, showClose);
    }

    /** Every error: what happened + concrete next actions, never OK-only. */
    public static void resultSheet(Activity a, String title, String body,
                                   String safeLine, String primaryLabel,
                                   Runnable primaryAction, String secondaryLabel,
                                   Runnable secondaryAction, String details) {
        resultSheet(a, title, body, safeLine, primaryLabel, primaryAction,
                secondaryLabel, secondaryAction, details, true);
    }

    /**
     * showClose=false when a pill already only dismisses (Keep, Skip,
     * Got it, Not now): one dismiss button, never two doing the same
     * work (Asif, 2027-01-02).
     */
    public static void resultSheet(Activity a, String title, String body,
                                   String safeLine, String primaryLabel,
                                   Runnable primaryAction, String secondaryLabel,
                                   Runnable secondaryAction, String details,
                                   boolean showClose) {
        Dialog d = bottomDialog(a);
        LinearLayout shell = sheetShell(a);
        addFull(shell, title(a, title, 22));
        if (body != null && !body.isEmpty()) {
            TextView b = body(a, body);
            b.setPadding(0, dp(a, 10), 0, 0);
            addFull(shell, b);
        }
        if (safeLine != null && !safeLine.isEmpty()) {
            TextView safe = text(a, safeLine, 15, TEXT, W_MEDIUM);
            safe.setLineSpacing(0, 1.4f);
            safe.setPadding(0, dp(a, 14), 0, 0);
            addFull(shell, safe);
        }
        if (primaryLabel != null && primaryAction != null) {
            LinearLayout pill = primaryPill(a, null, primaryLabel);
            pill.setOnClickListener(v -> {
                d.dismiss();
                primaryAction.run();
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 52));
            pLp.topMargin = dp(a, 24);
            shell.addView(pill, pLp);
        }
        if (secondaryLabel != null && secondaryAction != null) {
            LinearLayout pill2 = highlightPill(a, null, secondaryLabel);
            pill2.setOnClickListener(v -> {
                d.dismiss();
                secondaryAction.run();
            });
            LinearLayout.LayoutParams p2Lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 52));
            p2Lp.topMargin = dp(a, 10);
            shell.addView(pill2, p2Lp);
        }
        if (details != null && !details.trim().isEmpty()) {
            TextView detailText = hint(a, details.trim());
            detailText.setPadding(0, dp(a, 4), 0, 0);
            detailText.setVisibility(View.GONE);
            LinearLayout detailsRow = new LinearLayout(a);
            detailsRow.setOrientation(LinearLayout.HORIZONTAL);
            detailsRow.setGravity(Gravity.CENTER);
            detailsRow.setPadding(0, dp(a, 10), 0, dp(a, 4));
            detailsRow.setClickable(true);
            detailsRow.setFocusable(true);
            detailsRow.addView(text(a, "Details", 13.5f, FAINT, W_MEDIUM));
            View chev = Icons.view(a, Icons.Kind.CHEVRON_DOWN, 16, FAINT);
            LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(dp(a, 16), dp(a, 16));
            chLp.leftMargin = dp(a, 4);
            detailsRow.addView(chev, chLp);
            detailsRow.setOnClickListener(v -> {
                boolean show = detailText.getVisibility() != View.VISIBLE;
                if (show) {
                    detailText.setVisibility(View.VISIBLE);
                    fadeSlideIn(detailText, 6, 200, 0);
                } else {
                    detailText.setVisibility(View.GONE);
                }
            });
            addFull(shell, detailsRow);
            addFull(shell, detailText);
        }
        if (showClose) {
            TextView close = quietAction(a, primaryLabel == null ? "OK" : "Not now", MUTED);
            close.setOnClickListener(v -> d.dismiss());
            addFull(shell, close);
        }
        showSheet(a, d, shell);
    }

    /**
     * Progress sheet: handle, phase label, big tabular %, thin 4dp bar,
     * count/size line, current file + speed/ETA, then two 52dp pills —
     * Pause/Resume white filled (safe, reversible), Cancel highlighted
     * translucent (needed under pressure, never quiet, never hidden).
     * "Keep in background" quiet row leaves the sheet; transfer continues.
     */
    public static final class ProgressSheet extends LinearLayout {
        public interface Callbacks {
            void onPauseToggle();
            void onCancel();
            void onBackground();
        }

        private final Activity activity;
        private final TextView phaseLabel;
        private final TextView pct;
        private final ProgressBar bar;
        private final TextView line1;
        private final TextView line2;
        private final LinearLayout pausePill;
        private final LinearLayout cancelPill;
        private final TextView backgroundAction;
        private boolean paused = false;
        private boolean shownPaused = false;
        private boolean cancelling = false;
        private final View checkIcon;
        private float shownPct = 0f;
        private int shownPctInt = 0;
        private ValueAnimator pctAnim;
        private boolean celebrated = false;
        private long lastBytes = -1;
        private long lastAtMs = 0;
        private double speedBps = 0;

        public ProgressSheet(Activity a, Callbacks cb) {
            super(a);
            this.activity = a;
            setOrientation(VERTICAL);
            setBackground(glassSheet(a));
            setPadding(dp(a, 24), dp(a, 12), dp(a, 24), dp(a, 20));
            setElevation(dp(a, 4));

            View handle = new View(a);
            handle.setBackground(rounded(a, GLASS_HANDLE, 0, 0, 999));
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(a, 36), dp(a, 4));
            hLp.gravity = Gravity.CENTER_HORIZONTAL;
            hLp.bottomMargin = dp(a, 20);
            addView(handle, hLp);

            phaseLabel = sectionLabel(a, "Sending");
            addView(phaseLabel);

            // Completion check, hidden until 100% (scale/fade in, green small).
            checkIcon = Icons.view(a, Icons.Kind.CHECK, 30, ACCENT);
            checkIcon.setVisibility(View.GONE);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
                    dp(a, 30), dp(a, 30));
            checkLp.topMargin = dp(a, 10);
            addView(checkIcon, checkLp);

            pct = text(a, "0%", 52, TEXT, W_SEMIBOLD);
            pct.setLetterSpacing(-1f / 52f);
            tabular(pct);
            LinearLayout.LayoutParams pctLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pctLp.topMargin = dp(a, 8);
            addView(pct, pctLp);

            bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000); // x10 so interpolation is smooth, not stepped
            bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(BORDER));
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 4));
            barLp.topMargin = dp(a, 16);
            barLp.bottomMargin = dp(a, 16);
            addView(bar, barLp);

            line1 = text(a, "", 15, TEXT, W_MEDIUM);
            tabular(line1);
            addView(line1, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            line2 = text(a, "", 13.5f, MUTED, W_REGULAR);
            tabular(line2);
            line2.setLineSpacing(0, 1.4f);
            line2.setPadding(0, dp(a, 6), 0, 0);
            addView(line2, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout buttons = new LinearLayout(a);
            buttons.setOrientation(HORIZONTAL);
            pausePill = primaryPill(a, Icons.Kind.PAUSE, "Pause");
            pausePill.setOnClickListener(v -> { if (!cancelling) cb.onPauseToggle(); });
            LinearLayout.LayoutParams pauseLp = new LinearLayout.LayoutParams(0, dp(a, 52), 1f);
            pauseLp.rightMargin = dp(a, 10);
            buttons.addView(pausePill, pauseLp);
            cancelPill = highlightPill(a, null, "Cancel");
            cancelPill.setOnClickListener(v -> { if (!cancelling) cb.onCancel(); });
            buttons.addView(cancelPill, new LinearLayout.LayoutParams(0, dp(a, 52), 1f));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(a, 24);
            addView(buttons, bLp);

            backgroundAction = quietAction(a, "Keep in background", MUTED);
            backgroundAction.setOnClickListener(v -> cb.onBackground());
            LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bgLp.topMargin = dp(a, 4);
            addView(backgroundAction, bgLp);
        }

        public void setPhaseLine(String s) {
            phaseLabel.setText(s.toUpperCase(java.util.Locale.US));
            line1.setText("");
            line2.setText("");
        }

        public void setCancelling() {
            cancelling = true;
            setPillLabel(cancelPill, "Cancelling…");
            fadeTo(pausePill, 0.6f, 220);
        }

        /** Smoothly move bar + % toward target; never jumps, % stays tabular. */
        private void animatePct(int target) {
            if (pctAnim != null) pctAnim.cancel();
            long d = dur(activity, 280);
            if (d == 0 || Math.abs(target - shownPct) < 0.5f) {
                shownPct = target;
                shownPctInt = target;
                pct.setText(target + "%");
                bar.setProgress(target * 10);
                return;
            }
            pctAnim = ValueAnimator.ofFloat(shownPct, target);
            pctAnim.setDuration(d);
            pctAnim.setInterpolator(new DecelerateInterpolator());
            pctAnim.addUpdateListener(anim -> {
                shownPct = (Float) anim.getAnimatedValue();
                int v = Math.round(shownPct);
                if (v != shownPctInt) { // number roll per integer step
                    rollText(pct, v + "%", v > shownPctInt);
                    shownPctInt = v;
                }
                bar.setProgress(Math.round(shownPct * 10f));
            });
            pctAnim.start();
        }

        /** Completion: check pops in, % settles at 100. */
        public void celebrateComplete() {
            phaseLabel.setText("DONE");
            if (celebrated) return;
            celebrated = true;
            animatePct(100);
            checkIcon.setVisibility(View.VISIBLE);
            popIn(checkIcon, 0);
            tick(pct);
        }

        private TransferJob.Progress lastProgress;

        /** Instant UI settle on Cancel — never wait for network cleanup. */
        public void setCancelledUi() {
            cancelling = true;
            int done = lastProgress == null ? 0 : lastProgress.completed;
            phaseLabel.setText("CANCELLED");
            line1.setText(done == 0
                    ? "Cancelled — nothing was lost."
                    : "Cancelled — " + done + (done == 1 ? " item" : " items")
                            + " already on laptop");
            line2.setText("Already-sent files are kept safe.");
            bar.setProgressTintList(ColorStateList.valueOf(FAINT));
            if (pctAnim != null) pctAnim.cancel();
            fadeTo(pausePill, 0.6f, 240);
            fadeTo(cancelPill, 0.85f, 240);
            setPillLabel(cancelPill, "Cancelled");
        }

        /** Instant Paused/Resumed UI; engine catches up asynchronously. */
        public void setPausedUi(boolean nowPaused) {
            paused = nowPaused;
            applyPausedUi();
            if (lastProgress != null) {
                TransferJob.Progress p = lastProgress;
                boolean was = p.paused;
                p.paused = nowPaused;
                update(p, 0);
                p.paused = was;
                paused = nowPaused;
                applyPausedUi();
            }
        }

        public boolean isPausedUi() { return paused; }

        private void applyPausedUi() {
            bar.setProgressTintList(ColorStateList.valueOf(paused ? FAINT : ACCENT));
            if (paused == shownPaused) return; // updates arrive often; swap once
            shownPaused = paused;
            final boolean now = paused;
            long d = dur(activity, 90);
            if (d == 0) {
                setPillLabel(pausePill, now ? "Resume" : "Pause");
                setPillIcon(pausePill, now ? Icons.Kind.PLAY : Icons.Kind.PAUSE, Color.BLACK);
                return;
            }
            // Icon+label crossfade: fade down, swap, fade back. Tap stays live.
            pausePill.animate().cancel();
            pausePill.animate().alpha(0.45f).setDuration(d)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        setPillLabel(pausePill, now ? "Resume" : "Pause");
                        setPillIcon(pausePill,
                                now ? Icons.Kind.PLAY : Icons.Kind.PAUSE, Color.BLACK);
                        pausePill.animate().alpha(1f).setDuration(dur(activity, 140))
                                .setInterpolator(new DecelerateInterpolator()).start();
                    }).start();
        }

        public void update(TransferJob.Progress p, int queuedJobs) {
            if (cancelling) return; // settled UI wins over late progress
            lastProgress = p;
            paused = p.paused;
            applyPausedUi();
            bar.setIndeterminate(false);
            animatePct(p.percent());
            phaseLabel.setText((p.phase == null || p.phase.isEmpty() ? "Working" : p.phase)
                    .toUpperCase(java.util.Locale.US));
            if (p.percent() >= 100) celebrateComplete();

            long now = System.currentTimeMillis();
            if (!paused && lastBytes >= 0 && p.bytesDone > lastBytes && now > lastAtMs) {
                double inst = (p.bytesDone - lastBytes) * 1000.0 / (now - lastAtMs);
                speedBps = speedBps == 0 ? inst : speedBps * 0.7 + inst * 0.3;
            }
            if (p.bytesDone != lastBytes) {
                lastBytes = p.bytesDone;
                lastAtMs = now;
            }

            if (paused) {
                String verb = p.kind == TransferJob.Kind.GET ? "saved" : "sent";
                line1.setText("Paused — " + p.completed + " of " + p.total + " " + verb
                        + ". Nothing is lost.");
                line2.setText(p.currentName == null ? "" : p.currentName);
                return;
            }

            line1.setText(p.index + " of " + p.total
                    + "  ·  " + humanSize(p.bytesDone) + " of " + humanSize(p.bytesTotal));
            StringBuilder sb = new StringBuilder();
            if (p.currentName != null && !p.currentName.isEmpty()) sb.append(p.currentName);
            if (speedBps > 0 && p.bytesTotal > p.bytesDone) {
                long etaSec = Math.round((p.bytesTotal - p.bytesDone) / speedBps);
                if (sb.length() > 0) sb.append("\n");
                sb.append(humanSize(Math.round(speedBps))).append("/s");
                sb.append("  ·  ").append(humanEta(etaSec)).append(" left");
            } else if (now - lastAtMs > 8000 && lastAtMs > 0) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("Still working — connection is slow");
            }
            if (queuedJobs > 0) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(queuedJobs == 1
                        ? "1 more transfer waiting after this"
                        : queuedJobs + " more transfers waiting after this");
            }
            line2.setText(sb.toString());
        }

        public void resetSpeed() {
            lastBytes = -1;
            lastAtMs = 0;
            speedBps = 0;
            paused = false;
            cancelling = false;
            celebrated = false;
            checkIcon.setVisibility(View.GONE);
            if (pctAnim != null) pctAnim.cancel();
            shownPct = 0f;
            shownPctInt = 0;
            pct.setText("0%");
            bar.setProgress(0);
            bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
            pausePill.animate().cancel();
            pausePill.setAlpha(1f);
            cancelPill.animate().cancel();
            cancelPill.setAlpha(1f);
            setPillLabel(cancelPill, "Cancel");
            setPillLabel(pausePill, "Pause");
            setPillIcon(pausePill, Icons.Kind.PAUSE, Color.BLACK);
            shownPaused = false;
        }
    }

    public static FrameLayout.LayoutParams sheetParams(Activity a) {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
    }

    /**
     * Floating background-transfer pill: glass, drawn pause/play icon + %.
     * Tap reopens the sheet. Visible on every screen while a transfer runs.
     */
    public static LinearLayout floatingPill(Activity a) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(glassButton(a, 999));
        row.setPadding(dp(a, 18), dp(a, 12), dp(a, 20), dp(a, 12));
        row.setClickable(true);
        row.setFocusable(true);
        row.setElevation(dp(a, 3));
        View iv = Icons.view(a, Icons.Kind.PAUSE, 18, TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(a, 18), dp(a, 18));
        lp.rightMargin = dp(a, 10);
        row.addView(iv, lp);
        TextView t = text(a, "", 14.5f, TEXT, W_SEMIBOLD);
        tabular(t);
        row.addView(t);
        pressScale(row);
        return row;
    }

    public static void updateFloatingPill(LinearLayout pill, TransferJob.Progress p) {
        if (p == null) return;
        setPillIcon(pill, p.paused ? Icons.Kind.PLAY : Icons.Kind.PAUSE, TEXT);
        String verb = p.paused ? "Paused"
                : (p.kind == TransferJob.Kind.GET ? "Saving" : "Sending");
        // Number roll on the % (label text child rolls in place).
        for (int i = 0; i < pill.getChildCount(); i++) {
            if (pill.getChildAt(i) instanceof TextView) {
                rollText((TextView) pill.getChildAt(i),
                        verb + "  \u00b7  " + p.percent() + "%", true);
                return;
            }
        }
        setPillLabel(pill, verb + "  \u00b7  " + p.percent() + "%");
    }

    /**
     * Small floating top pill (Asif, 2027-01-01): replaces big screen
     * headers. Fake glass, drawn icon + plain small words, clear border
     * and pressed state when tappable; label pills stay quiet glass.
     */
    public static LinearLayout topPill(Activity a, Icons.Kind icon, String label,
                                       boolean clickable) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(glassButton(a, 999));
        row.setPadding(dp(a, 12), 0, dp(a, 12), 0);
        row.setMinimumHeight(dp(a, 38));
        row.setElevation(dp(a, 3));
        if (icon != null) {
            View iv = Icons.view(a, icon, 16, TEXT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(a, 16), dp(a, 16));
            lp.rightMargin = dp(a, 6);
            row.addView(iv, lp);
        }
        TextView t = text(a, label, 13.5f, TEXT, W_SEMIBOLD);
        tabular(t);
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(t);
        if (clickable) {
            row.setClickable(true);
            row.setFocusable(true);
            pressScale(row, 0.97f);
        }
        return row;
    }

    /** Small text-only top pill (Select all): squeezed, quiet,
     *  still clearly tappable (Asif compact top row). */
    public static LinearLayout smallTopPill(Activity a, String label) {
        LinearLayout row = topPill(a, null, label, true);
        row.setPadding(dp(a, 10), 0, dp(a, 10), 0);
        row.setMinimumHeight(dp(a, 32));
        TextView t = topPillText(row);
        if (t != null) t.setTextSize(12.5f);
        return row;
    }

    /** Icon-only glass pill (38dp, compact): one quiet actions/settings button
     *  instead of a cluster of labelled plates (Asif minimal rule). */
    public static LinearLayout iconPill(Activity a, Icons.Kind icon) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBackground(glassButton(a, 999));
        row.setMinimumWidth(dp(a, 38));
        row.setMinimumHeight(dp(a, 38));
        row.setElevation(dp(a, 3));
        row.addView(Icons.view(a, icon, 18, TEXT),
                new LinearLayout.LayoutParams(dp(a, 18), dp(a, 18)));
        row.setClickable(true);
        row.setFocusable(true);
        pressScale(row, 0.94f);
        return row;
    }

    /** Empty glass pill container (status) at top-pill height. */
    public static LinearLayout glassPill(Activity a) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(glass(a, 999));
        row.setPadding(dp(a, 12), 0, dp(a, 12), 0);
        row.setMinimumHeight(dp(a, 38));
        row.setElevation(dp(a, 3));
        return row;
    }

    /** First text label inside a top pill (for Select all <-> Clear etc.). */
    public static TextView topPillText(LinearLayout pill) {
        for (int i = 0; i < pill.getChildCount(); i++) {
            if (pill.getChildAt(i) instanceof TextView) {
                return (TextView) pill.getChildAt(i);
            }
        }
        return null;
    }

    public static void setTopPillLabel(LinearLayout pill, String label) {
        TextView t = topPillText(pill);
        if (t != null) t.setText(label);
    }

    /**
     * Hideable floating header (Asif, 2027-01-01): scrolling the grid
     * down hides the pill bar (calm fade + slide up), scrolling up or
     * reaching the top brings it back. The floating back button lives
     * outside this bar, so it always stays. Lock visible while e.g.
     * search is open. Input is never blocked: hidden = INVISIBLE.
     */
    public static final class HideOnScroll
            implements android.widget.AbsListView.OnScrollListener {
        private final View bar;
        private boolean shown = true;
        private boolean locked = false;
        private int lastY = Integer.MIN_VALUE;
        private int accum = 0;

        public HideOnScroll(View bar) { this.bar = bar; }

        public void setLockedVisible(boolean lock) {
            locked = lock;
            if (lock) show();
        }

        public void show() {
            if (shown && bar.getVisibility() == View.VISIBLE) return;
            shown = true;
            accum = 0;
            bar.animate().cancel();
            bar.setVisibility(View.VISIBLE);
            long d = dur(bar.getContext(), 220);
            if (d == 0) { bar.setAlpha(1f); bar.setTranslationY(0f); return; }
            bar.animate().alpha(1f).translationY(0f).setDuration(d)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }

        public void hide() {
            if (!shown || locked) return;
            shown = false;
            accum = 0;
            bar.animate().cancel();
            long d = dur(bar.getContext(), 220);
            if (d == 0) {
                bar.setAlpha(0f);
                bar.setVisibility(View.INVISIBLE);
                return;
            }
            bar.animate().alpha(0f).translationY(-dpF(bar, 14)).setDuration(d)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        if (!shown) bar.setVisibility(View.INVISIBLE);
                    }).start();
        }

        @Override public void onScrollStateChanged(
                android.widget.AbsListView view, int scrollState) {}

        @Override public void onScroll(android.widget.AbsListView view,
                                       int firstVisibleItem, int visibleItemCount,
                                       int totalItemCount) {
            if (totalItemCount == 0 || visibleItemCount == 0) return;
            View child = view.getChildAt(0);
            if (child == null) return;
            // At the very top the pills always show.
            if (firstVisibleItem == 0
                    && child.getTop() >= view.getPaddingTop() - 2) {
                lastY = -child.getTop();
                accum = 0;
                show();
                return;
            }
            int y = firstVisibleItem * child.getHeight() - child.getTop();
            if (lastY == Integer.MIN_VALUE) { lastY = y; return; }
            int dy = y - lastY;
            lastY = y;
            if (locked) { show(); return; }
            if (dy > 0) {           // scrolling down through content
                accum = Math.max(0, accum) + dy;
                if (accum > dpF(bar, 28)) hide();
            } else if (dy < 0) {    // scrolling back up
                accum = Math.min(0, accum) + dy;
                if (accum < -dpF(bar, 16)) show();
            }
        }
    }

    /**
     * Floating back button: fake-glass circle at the top, drawn icon,
     * 48dp touch target, always reachable above content and grids.
     */
    public static LinearLayout floatingBack(Activity a, Runnable onBack) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBackground(glassButton(a, 999));
        row.setClickable(true);
        row.setFocusable(true);
        row.setElevation(dp(a, 3));
        row.setContentDescription("Back");
        row.addView(Icons.view(a, Icons.Kind.CHEVRON_LEFT, 24, TEXT),
                new LinearLayout.LayoutParams(dp(a, 24), dp(a, 24)));
        row.setOnClickListener(v -> onBack.run());
        pressScale(row, 0.94f);
        return row;
    }

    public static FrameLayout.LayoutParams floatingBackParams(Activity a) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                dp(a, 48), dp(a, 48), Gravity.TOP | Gravity.START);
        lp.topMargin = dp(a, 12);
        lp.leftMargin = dp(a, 16);
        return lp;
    }

    /**
     * Floating plus button (Asif, 2027-01-01): new folder is a plus
     * icon bottom-right, not a "New folder" plate. Circular glass,
     * 56dp, clear border + pressed state so it reads tappable.
     */
    public static LinearLayout floatingPlus(Activity a, Runnable onTap) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setBackground(glassButton(a, 999));
        row.setClickable(true);
        row.setFocusable(true);
        row.setElevation(dp(a, 3));
        row.setContentDescription("New folder");
        row.addView(Icons.view(a, Icons.Kind.PLUS, 26, TEXT),
                new LinearLayout.LayoutParams(dp(a, 26), dp(a, 26)));
        row.setOnClickListener(v -> onTap.run());
        pressScale(row, 0.94f);
        return row;
    }

    public static FrameLayout.LayoutParams floatingPlusParams(Activity a) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                dp(a, 56), dp(a, 56), Gravity.BOTTOM | Gravity.END);
        lp.bottomMargin = dp(a, 24);
        lp.rightMargin = dp(a, 20);
        return lp;
    }

    public static String humanEta(long sec) {
        if (sec < 60) return sec + "s";
        long m = sec / 60;
        if (m < 60) return m + "m " + (sec % 60) + "s";
        return (m / 60) + "h " + (m % 60) + "m";
    }

    public static String humanDuration(long ms) {
        if (ms <= 0) return "";
        long sec = ms / 1000;
        long m = sec / 60;
        long s = sec % 60;
        if (m >= 60) return (m / 60) + ":" + String.format(java.util.Locale.US, "%02d:%02d", m % 60, s);
        return m + ":" + String.format(java.util.Locale.US, "%02d", s);
    }

    public static String humanSize(long bytes) {
        if (bytes < 0) return "?";
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        do { v /= 1024.0; i++; } while (v >= 1024 && i < units.length - 1);
        return String.format(java.util.Locale.US, "%.1f %s", v, units[i]);
    }
}
