package com.asif.phonetransfer;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

/**
 * Finger-follow swipe between preview pages (Asif, 2027-01-01: swiping
 * an image snapped out with no sliding animation).
 *
 * The page follows the finger, the neighbour slides in from the side
 * (preloaded by the activity, so it is never blank), a partial drag
 * springs back, a fling or a drag past a quarter of the width commits
 * with a calm decelerate slide, and at the first/last item the page
 * resists (moves at a third of the finger) then springs back.
 * Animator-scale off = instant final state (Ui.dur returns 0).
 */
final class PreviewSwipe {
    interface Callback {
        /** Neighbour page view for dir (+1 next, -1 previous), or null at edge. */
        View makeNeighbour(int dir);
        /** Slide finished: swap to the neighbour at index+dir. */
        void commit(int dir);
        /** Dragged past the edge and released: first/last feedback. */
        void edge(int dir);
    }

    private final View page;
    private final Callback callback;
    private final int touchSlop;
    // Raw (screen) coordinates ONLY. View-relative getX() shifts as
    // the page itself translates, so dx cancelled itself out: page
    // followed finger, coords jumped back, page snapped home, loop
    // = the swipe jitter in Asif's 2027-01-02 video.
    private float downX, downY, dragX;
    private float lastRawX; private long lastMoveAt; private float velocityX;
    private boolean dragging;
    private boolean horizontal; // direction decided for this gesture
    private View neighbour;
    private int neighbourDir;
    private ValueAnimator animator;
    private Runnable pendingEnd;

    PreviewSwipe(View page, Callback callback) {
        this.page = page;
        page.setBackgroundColor(android.graphics.Color.BLACK);
        this.callback = callback;
        touchSlop = ViewConfiguration.get(page.getContext())
                .getScaledTouchSlop();
    }

    boolean isDragging() { return dragging; }

    /**
     * Feed touch events. Returns true when the gesture is (or became) a
     * horizontal drag, so the caller can skip tap handling. When
     * {@code enabled} is false (photo zoomed in) drags never start.
     */
    boolean handle(MotionEvent e, boolean enabled) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // New touch mid-slide: finish the slide instantly instead
                // of freezing both pages half-overlapping (ghost/flicker).
                finishAnimationNow();
                downX = lastRawX = e.getRawX();
                downY = e.getRawY();
                dragX = 0; velocityX = 0; lastMoveAt = e.getEventTime();
                dragging = false;
                horizontal = false;
                return false;
            case MotionEvent.ACTION_MOVE:
                long now = e.getEventTime();
                if (now > lastMoveAt) {
                    float v = (e.getRawX() - lastRawX) * 1000f / (now - lastMoveAt);
                    velocityX = velocityX * 0.7f + v * 0.3f; // smoothed px/s
                }
                lastRawX = e.getRawX(); lastMoveAt = now;
                if (!enabled || e.getPointerCount() > 1) {
                    if (dragging) springBack(false);
                    return dragging;
                }
                float dx = e.getRawX() - downX;
                float dy = e.getRawY() - downY;
                if (!dragging) {
                    if (Math.abs(dx) < touchSlop
                            || Math.abs(dx) < Math.abs(dy)) {
                        return false;
                    }
                    dragging = true;
                    horizontal = true;
                    // Hardware layer once per drag, not per MOVE
                    // (toggling it every event forces layer rebuilds).
                    page.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                    // Anchor at slop crossing so page does not jump.
                    downX = e.getRawX() - Math.signum(dx) * touchSlop;
                    dx = e.getRawX() - downX;
                }
                dragX = dx;
                applyDrag(dx);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                boolean wasDragging = dragging;
                if (dragging) {
                    float vx = e.getActionMasked()
                            == MotionEvent.ACTION_UP ? velocityX : 0;
                    release(vx, e.getActionMasked()
                            == MotionEvent.ACTION_CANCEL);
                }
                dragging = false;
                return wasDragging;
            default:
                return dragging;
        }
    }

    /** Pinch started mid-drag: let go of the page gently. */
    void cancelDrag() {
        if (dragging) springBack(false);
        dragging = false;
    }

    private void applyDrag(float dx) {
        int width = page.getWidth();
        if (width <= 0) return;
        int dir = dx < 0 ? 1 : -1; // drag left = next
        if (neighbour != null && neighbourDir != dir
                && Math.abs(dx) < touchSlop * 2) {
            // Tiny reversal: keep the same neighbour, no remove/add
            // layout churn mid-drag.
            page.setTranslationX(dx);
            neighbour.setTranslationX(neighbourDir * width + dx);
            return;
        }
        if (neighbour == null || neighbourDir != dir) {
            removeNeighbour();
            neighbourDir = dir;
            neighbour = callback.makeNeighbour(dir);
            if (neighbour != null && page.getParent() instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) page.getParent();
                // Opaque black, positioned BEFORE it is added, and BELOW
                // the current page: only current+neighbour, clipped to
                // the stage, never a transparent overlap ghost.
                neighbour.setBackgroundColor(android.graphics.Color.BLACK);
                neighbour.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                neighbour.setTranslationX(dir * width + dx);
                parent.setClipChildren(true);
                parent.setClipToPadding(true);
                int at = parent.indexOfChild(page);
                parent.addView(neighbour, Math.max(0, at), makeParams());
            }
        }
        if (neighbour == null) {
            // Edge resistance: page follows at a third of the finger.
            page.setTranslationX(dx * 0.35f);
        } else {
            page.setTranslationX(dx);
            neighbour.setTranslationX(dir * width + dx);
        }
    }

    private static android.widget.FrameLayout.LayoutParams makeParams() {
        return new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private void release(float vx, boolean cancelled) {
        int width = Math.max(1, page.getWidth());
        int dir = dragX < 0 ? 1 : -1;
        float fling = -dir * vx; // positive when flung toward neighbour
        boolean commit = !cancelled && neighbour != null
                && (Math.abs(dragX) > width * 0.25f || fling > 900f);
        if (commit) {
            animateTo(-dir * width, () -> {
                // Commit first: activity rebuilds the stage in the same
                // frame, so the old page never flashes back at x=0.
                callback.commit(dir);
                removeNeighbour();
                page.setTranslationX(0);
            });
        } else {
            boolean atEdge = neighbour == null
                    && Math.abs(dragX) > width * 0.18f;
            springBack(atEdge);
            if (atEdge && !cancelled) callback.edge(dir);
        }
    }

    private void springBack(boolean quick) {
        animateTo(0, this::removeNeighbour);
    }

    private void animateTo(float target, Runnable end) {
        finishAnimationNow();
        pendingEnd = end;
        final float from = page.getTranslationX();
        final View n = neighbour;
        final int dir = neighbourDir;
        final int width = Math.max(1, page.getWidth());
        float remain = Math.abs(target - from) / width;
        long duration = Ui.dur(page.getContext(),
                Math.max(90, Math.round(250 * remain)));
        if (duration == 0) {
            page.setTranslationX(target);
            if (n != null) n.setTranslationX(dir * width + target);
            pendingEnd = null;
            end.run();
            return;
        }
        animator = ValueAnimator.ofFloat(from, target);
        animator.setDuration(duration);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            float x = (Float) a.getAnimatedValue();
            page.setTranslationX(x);
            if (n != null) n.setTranslationX(dir * width + x);
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (animator == a) animator = null;
                end.run();
            }
        });
        animator.start();
    }

    /** Cancel any running slide and run its end state once, now. */
    private void finishAnimationNow() {
        if (animator != null) {
            animator.removeAllListeners();
            animator.cancel();
            animator = null;
        }
        Runnable end = pendingEnd;
        pendingEnd = null;
        if (end != null) end.run();
    }

    private void removeNeighbour() {
        page.setLayerType(View.LAYER_TYPE_NONE, null);
        if (neighbour != null) {
            neighbour.setLayerType(View.LAYER_TYPE_NONE, null);
        }
        if (neighbour != null && neighbour.getParent() instanceof ViewGroup) {
            ((ViewGroup) neighbour.getParent()).removeView(neighbour);
        }
        neighbour = null;
    }
}
