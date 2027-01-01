package com.asif.phonetransfer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground service that owns transfer batches, so sending a big video
 * keeps going in the background while the user browses, selects more, or
 * leaves the app. Jobs queue: a new send/get waits its turn after the
 * current one (plain and predictable). Pause/Resume and Cancel act on the
 * current job; Cancel does not kill queued jobs. Progress notification
 * carries Pause/Resume + Cancel actions. Activities observe via a static
 * listener and re-attach after navigation (snapshots kept statically).
 *
 * OEM foreground-service behaviour is unverified on Asif's phone — some
 * makers throttle background work; his phone test decides.
 */
public final class TransferService extends Service {
    public static final String ACTION_START = "com.asif.phonetransfer.START";
    public static final String ACTION_CANCEL = "com.asif.phonetransfer.CANCEL";
    public static final String ACTION_PAUSE = "com.asif.phonetransfer.PAUSE";
    public static final String ACTION_RESUME = "com.asif.phonetransfer.RESUME";
    private static final String CHANNEL_ID = "transfers";
    private static final int NOTIF_ID = 1001;
    private static final int DONE_NOTIF_ID = 1002;

    public interface UiListener {
        void onProgress(TransferJob.Progress p);
        void onFinished(List<TransferJob.Result> results, TransferJob.Kind kind);
    }

    public static final class Finished {
        public final List<TransferJob.Result> results;
        public final TransferJob.Kind kind;
        Finished(List<TransferJob.Result> r, TransferJob.Kind k) { results = r; kind = k; }
    }

    // Static hand-off: job objects contain Uris/lists that don't belong in Intents.
    private static final Deque<TransferJob> queue = new ArrayDeque<>();
    private static final Deque<Finished> finishedQueue = new ArrayDeque<>();
    private static final AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private static final AtomicBoolean pauseFlag = new AtomicBoolean(false);
    private static volatile boolean running = false;
    private static volatile TransferJob.Progress lastProgress;
    private static volatile TransferJob.Kind currentKind;
    private static volatile TransferEngine currentEngine;
    private static UiListener uiListener;

    /**
     * Start now, or queue after the current transfer. Returns jobs ahead
     * of this one (0 = starts immediately).
     */
    public static synchronized int startJob(Context ctx, TransferJob job) {
        int ahead = (running ? 1 : 0) + queue.size();
        queue.addLast(job);
        Intent intent = new Intent(ctx, TransferService.class).setAction(ACTION_START);
        ctx.startForegroundService(intent); // minSdk 29
        return ahead;
    }

    /** Instant: flag + abort in-flight requests; UI settles immediately,
     *  background cleanup finishes however long it takes. */
    public static void requestCancel() {
        cancelFlag.set(true);
        pauseFlag.set(false);
        TransferEngine e = currentEngine;
        if (e != null) e.abortInFlight();
    }
    public static void requestPause() { pauseFlag.set(true); }
    public static void requestResume() { pauseFlag.set(false); }
    public static void togglePause() { pauseFlag.set(!pauseFlag.get()); }
    public static boolean isPaused() { return pauseFlag.get(); }
    public static boolean isRunning() { return running; }
    public static TransferJob.Progress lastProgress() { return lastProgress; }
    public static TransferJob.Kind currentKind() { return currentKind; }
    public static synchronized int queuedCount() { return queue.size(); }
    public static void setUiListener(UiListener l) { uiListener = l; }

    /** Oldest finished batch of the given kind, once. Null if none waiting. */
    public static synchronized Finished takeFinished(TransferJob.Kind kind) {
        for (Finished f : finishedQueue) {
            if (f.kind == kind) {
                finishedQueue.remove(f);
                return f;
            }
        }
        return null;
    }

    /** Any finished batch, once (home screen drains these for its strip). */
    public static synchronized Finished takeAnyFinished() {
        return finishedQueue.pollFirst();
    }

    private Handler mainHandler;
    private long lastNotifAt = 0;
    private boolean workerActive = false;

    @Override public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "File transfers", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Shows progress while photos and videos move");
        nm.createNotificationChannel(channel);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_CANCEL.equals(action)) {
            requestCancel();
            return START_NOT_STICKY;
        }
        if (ACTION_PAUSE.equals(action)) {
            pauseFlag.set(true);
            refreshNotification();
            return START_NOT_STICKY;
        }
        if (ACTION_RESUME.equals(action)) {
            pauseFlag.set(false);
            refreshNotification();
            return START_NOT_STICKY;
        }
        synchronized (TransferService.class) {
            if (workerActive) return START_NOT_STICKY; // queue picked up by worker
            if (queue.isEmpty()) {
                stopSelf();
                return START_NOT_STICKY;
            }
            workerActive = true;
        }
        running = true;
        startForeground(NOTIF_ID, buildNotification("Starting", 0, true, false),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        new Thread(this::runQueue, "transfer").start();
        return START_NOT_STICKY;
    }

    private void runQueue() {
        while (true) {
            TransferJob job;
            synchronized (TransferService.class) {
                job = queue.pollFirst();
                if (job == null) {
                    workerActive = false;
                    running = false;
                    currentKind = null;
                    break;
                }
            }
            cancelFlag.set(false);
            pauseFlag.set(false);
            currentKind = job.kind;
            lastProgress = null;
            TransferEngine engine = new TransferEngine(this, job, p -> {
                lastProgress = p;
                notifyProgress(p);
                UiListener l = uiListener;
                if (l != null) mainHandler.post(() -> l.onProgress(p));
            }, cancelFlag, pauseFlag);
            currentEngine = engine;
            List<TransferJob.Result> results = engine.run();
            currentEngine = null;
            boolean wasCancelled = cancelFlag.get();
            synchronized (TransferService.class) {
                finishedQueue.addLast(new Finished(results, job.kind));
            }
            showDoneNotification(results, job.kind, wasCancelled);
            UiListener l = uiListener;
            if (l != null) mainHandler.post(() -> l.onFinished(results, job.kind));
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void refreshNotification() {
        TransferJob.Progress p = lastProgress;
        if (p == null) return;
        lastNotifAt = 0;
        notifyProgress(p);
        UiListener l = uiListener;
        if (l != null) mainHandler.post(() -> l.onProgress(p));
    }

    private void notifyProgress(TransferJob.Progress p) {
        long now = System.currentTimeMillis();
        if (now - lastNotifAt < 500 && !p.paused) return; // don't spam the shade
        lastNotifAt = now;
        String verb = p.paused ? "Paused"
                : (p.kind == TransferJob.Kind.GET ? "Saving" : "Sending");
        String text = verb + " " + p.index + " of " + p.total
                + " · " + p.percent() + "%";
        int queued = queuedCount();
        if (queued > 0) text += " · " + queued + " waiting";
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(NOTIF_ID, buildNotification(text, p.percent(), true, p.paused));
    }

    private Notification buildNotification(String text, int percent,
                                           boolean withActions, boolean paused) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Toho Transfer")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentIntent(openPi)
                .setOnlyAlertOnce(true)
                .setOngoing(withActions);
        if (withActions) {
            b.setProgress(100, percent, percent == 0 && !paused);
            Intent toggle = new Intent(this, TransferService.class)
                    .setAction(paused ? ACTION_RESUME : ACTION_PAUSE);
            PendingIntent togglePi = PendingIntent.getService(this, 2, toggle,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(paused
                            ? android.R.drawable.ic_media_play
                            : android.R.drawable.ic_media_pause,
                    paused ? "Resume" : "Pause", togglePi);
            Intent cancel = new Intent(this, TransferService.class).setAction(ACTION_CANCEL);
            PendingIntent cancelPi = PendingIntent.getService(this, 1, cancel,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi);
        } else {
            b.setAutoCancel(true);
        }
        return b.build();
    }

    private void showDoneNotification(List<TransferJob.Result> results,
                                      TransferJob.Kind kind, boolean wasCancelled) {
        int ok = 0;
        for (TransferJob.Result r : results) if (r.confirmedOnLaptop()) ok++;
        String text;
        if (wasCancelled) {
            text = "Cancelled — " + ok + " of " + results.size()
                    + " already finished and kept safe.";
        } else if (ok == results.size()) {
            text = kind == TransferJob.Kind.SEND
                    ? ok + (ok == 1 ? " item is" : " items are") + " on the laptop."
                    : ok + (ok == 1 ? " item" : " items") + " saved to your gallery.";
        } else {
            text = ok + " of " + results.size() + " finished. Open the app to see details.";
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(DONE_NOTIF_ID, buildNotification(text, 100, false, false));
    }
}
