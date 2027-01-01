package com.asif.phonetransfer;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/**
 * Shared transfer surface for every screen: progress sheet + floating pill.
 * Leaving the sheet ("Keep in background") or the screen never cancels —
 * the foreground service keeps going, the pill stays visible, tap reopens.
 * Pause/Cancel settle the UI instantly; cleanup finishes asynchronously.
 */
public final class TransferUi {
    private final Activity activity;
    private final Ui.ProgressSheet sheet;
    private final FrameLayout frame;
    private final LinearLayout floatingPill;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean sheetVisible = false;
    private boolean settledCancelled = false;
    /** True after Cancel tap, until next job start — guards discovery races. */
    public boolean cancelRequested = false;

    public TransferUi(Activity activity, FrameLayout frame) {
        this.activity = activity;
        this.frame = frame;
        sheet = new Ui.ProgressSheet(activity, new Ui.ProgressSheet.Callbacks() {
            @Override public void onPauseToggle() {
                boolean nowPaused = !TransferService.isPaused();
                if (nowPaused) TransferService.requestPause();
                else TransferService.requestResume();
                sheet.setPausedUi(nowPaused); // instant, engine catches up
                refreshPill();
            }
            @Override public void onCancel() {
                sheet.setCancelledUi();       // instant settle
                settledCancelled = true;
                cancelRequested = true;
                TransferService.requestCancel(); // aborts in-flight requests
                main.postDelayed(() -> {
                    hideSheet();
                    refresh();
                }, 900);
            }
            @Override public void onBackground() {
                hideSheet();
                refresh();
            }
        });
        sheet.setVisibility(View.GONE);
        frame.addView(sheet, Ui.sheetParams(activity));
        Ui.insetPadding(activity, sheet, 24, 12, 24, 20); // clear nav bar

        floatingPill = Ui.floatingPill(activity);
        floatingPill.setVisibility(View.GONE);
        floatingPill.setOnClickListener(v -> showSheet());
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        lp.bottomMargin = Ui.dp(activity, 92);
        lp.rightMargin = Ui.dp(activity, 16);
        frame.addView(floatingPill, lp);
        Ui.insetMargins(activity, floatingPill, 0, 0, 16, 92);
    }

    public void showSheet() {
        boolean wasVisible = sheetVisible && sheet.getVisibility() == View.VISIBLE;
        sheetVisible = true;
        sheet.animate().cancel();
        sheet.setVisibility(View.VISIBLE);
        hidePill();
        if (!wasVisible) {
            Ui.slideUpIn(sheet, 56, 280); // sheet slides up + fades
            recedeStack(true);
        }
        TransferJob.Progress p = TransferService.lastProgress();
        if (p != null && !settledCancelled) {
            sheet.update(p, TransferService.queuedCount());
        }
    }

    public void hideSheet() {
        if (!sheetVisible && sheet.getVisibility() != View.VISIBLE) return;
        sheetVisible = false;
        recedeStack(false);
        // Slide down + fade, then GONE. Input on the screen behind stays live.
        Ui.slideDownOut(sheet, 56, 240, () -> {
            if (!sheetVisible) sheet.setVisibility(View.GONE);
        });
    }

    /** Stack recede: everything behind the progress sheet scales
     *  back a touch + dims; restored when the sheet leaves. */
    private void recedeStack(boolean recede) {
        long d = Ui.dur(activity, recede ? 260 : 240);
        for (int i = 0; i < frame.getChildCount(); i++) {
            View v = frame.getChildAt(i);
            if (v == sheet || v == floatingPill) continue;
            v.animate().cancel();
            if (d == 0) {
                v.setScaleX(1f); v.setScaleY(1f); v.setAlpha(1f);
                continue;
            }
            if (v.getWidth() > 0) {
                v.setPivotX(v.getWidth() / 2f);
                v.setPivotY(v.getHeight() / 2f);
            }
            v.animate().scaleX(recede ? 0.965f : 1f)
                    .scaleY(recede ? 0.965f : 1f)
                    .alpha(recede ? 0.78f : 1f)
                    .setDuration(d)
                    .setInterpolator(
                            new android.view.animation.DecelerateInterpolator())
                    .start();
        }
    }

    private void hidePill() {
        if (floatingPill.getVisibility() != View.VISIBLE) return;
        Ui.slideDownOut(floatingPill, 16, 180,
                () -> floatingPill.setVisibility(View.GONE));
    }

    public boolean isSheetVisible() { return sheetVisible; }

    /** Call when a job is started/queued from this screen. */
    public void onJobStarted(boolean queued) {
        settledCancelled = false;
        cancelRequested = false;
        sheet.resetSpeed();
        sheet.setPhaseLine(queued ? "Waiting its turn" : "Finding laptop");
        showSheet();
    }

    public void onProgress(TransferJob.Progress p) {
        if (settledCancelled) {
            // A queued job may have started after the cancelled one.
            if (!TransferService.isRunning()) return;
            settledCancelled = false;
            sheet.resetSpeed();
        }
        if (sheetVisible) {
            sheet.update(p, TransferService.queuedCount());
        } else {
            refreshPill();
        }
    }

    public void onFinished() {
        settledCancelled = false;
        if (!TransferService.isRunning()) {
            TransferJob.Progress p = TransferService.lastProgress();
            if (sheetVisible && p != null && p.percent() >= 100) {
                sheet.celebrateComplete(); // check pops, then sheet settles away
                main.postDelayed(() -> { hideSheet(); refresh(); }, 500);
            } else {
                hideSheet();
            }
        } else if (sheetVisible) {
            sheet.resetSpeed();
            sheet.setPhaseLine("Starting next transfer");
        }
        refresh();
    }

    /** Re-sync with service state (onResume, after navigation). */
    public void refresh() {
        if (!TransferService.isRunning()) {
            hideSheet();
            hidePill();
            return;
        }
        if (sheetVisible) {
            TransferJob.Progress p = TransferService.lastProgress();
            if (p != null) sheet.update(p, TransferService.queuedCount());
            hidePill();
        } else {
            refreshPill();
        }
    }

    private void refreshPill() {
        if (!TransferService.isRunning() || sheetVisible) {
            hidePill();
            return;
        }
        TransferJob.Progress p = TransferService.lastProgress();
        if (p == null) {
            Ui.setPillLabel(floatingPill, "Working");
        } else {
            // Optimistic pause state wins over the last engine snapshot.
            boolean was = p.paused;
            p.paused = TransferService.isPaused();
            Ui.updateFloatingPill(floatingPill, p);
            p.paused = was;
        }
        if (floatingPill.getVisibility() != View.VISIBLE) {
            floatingPill.animate().cancel();
            floatingPill.setVisibility(View.VISIBLE);
            Ui.slideUpIn(floatingPill, 20, 260); // entrance only, not per update
        }
    }
}
