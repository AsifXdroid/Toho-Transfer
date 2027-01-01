package com.asif.phonetransfer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Keeps the loopback stream proxy alive while ANOTHER app (MX Player,
 * VLC, a document viewer…) plays/views a laptop file. The external app
 * only ever sees http://127.0.0.1:<ephemeral>/<random-token>; this
 * service forwards its Range requests to the helper over pinned TLS
 * with the pairing token, exactly like the built-in player.
 *
 * Notification: "Streaming to another app — tap to stop". Stopping (tap,
 * action, or a new stream replacing this one) closes the proxy cleanly.
 */
public final class StreamService extends Service {
    public static final String ACTION_STREAM = "com.asif.phonetransfer.STREAM_EXTERNAL";
    public static final String ACTION_STOP = "com.asif.phonetransfer.STREAM_STOP";
    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_PATH = "path";
    public static final String EXTRA_NAME = "name";

    private static final String CHANNEL_ID = "streaming";
    private static final int NOTIF_ID = 1003;

    public interface UrlCallback { void onUrl(String url); }
    private static UrlCallback pendingCallback;
    private static volatile String currentUrl;
    private static volatile String currentPath;

    private StreamProxy proxy;

    /**
     * Start (or reuse, same file) the external stream; callback on main
     * thread with the loopback URL to hand to ACTION_VIEW, or null.
     */
    public static void streamExternal(Context ctx, String host, int port,
                                      String path, String name, UrlCallback cb) {
        if (path != null && path.equals(currentPath) && currentUrl != null) {
            new Handler(Looper.getMainLooper()).post(() -> cb.onUrl(currentUrl));
            return;
        }
        pendingCallback = cb;
        Intent intent = new Intent(ctx, StreamService.class)
                .setAction(ACTION_STREAM)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_PATH, path)
                .putExtra(EXTRA_NAME, name);
        ctx.startForegroundService(intent);
    }

    public static void stopStreaming(Context ctx) {
        ctx.startService(new Intent(ctx, StreamService.class).setAction(ACTION_STOP));
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Streaming", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Shows while another app plays a file from your laptop");
        nm.createNotificationChannel(channel);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopProxy();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        String host = intent != null ? intent.getStringExtra(EXTRA_HOST) : null;
        int port = intent != null ? intent.getIntExtra(EXTRA_PORT, 47821) : 47821;
        String path = intent != null ? intent.getStringExtra(EXTRA_PATH) : null;
        String name = intent != null ? intent.getStringExtra(EXTRA_NAME) : null;

        // Foreground first (Android requires it promptly), then the proxy.
        Notification notif = buildNotification(name);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notif);
        }

        stopProxy();
        String url = null;
        if (host != null && path != null) {
            try {
                Prefs prefs = new Prefs(this);
                HelperClient client = new HelperClient(
                        host, port, prefs.fingerprint(), prefs.token());
                proxy = new StreamProxy(client, path);
                url = proxy.start();
                currentUrl = url;
                currentPath = path;
            } catch (Exception e) {
                proxy = null;
                currentUrl = null;
                currentPath = null;
            }
        }
        UrlCallback cb = pendingCallback;
        pendingCallback = null;
        final String result = url;
        if (cb != null) {
            new Handler(Looper.getMainLooper()).post(() -> cb.onUrl(result));
        }
        if (url == null) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String name) {
        Intent stop = new Intent(this, StreamService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 7, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String text = (name == null || name.isEmpty() ? "A file" : name)
                + " — streaming to another app. Tap to stop.";
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Streaming from your laptop")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(stopPi)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
                .setOngoing(true)
                .build();
    }

    private void stopProxy() {
        if (proxy != null) {
            proxy.stop();
            proxy = null;
        }
        currentUrl = null;
        currentPath = null;
    }

    @Override public void onDestroy() {
        stopProxy();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
