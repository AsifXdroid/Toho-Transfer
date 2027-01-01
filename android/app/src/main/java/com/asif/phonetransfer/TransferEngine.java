package com.asif.phonetransfer;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The actual moving of files. Chunked + resumable both ways (SPEC):
 * upload = hash, init (skip receivedOffsets), 2 MiB PUT chunks with
 * per-chunk SHA-256, complete (helper verifies full hash).
 * download = Range-resume into a cache temp file, then save to gallery.
 * Runs on TransferService's thread; never touches UI directly.
 */
public final class TransferEngine {
    public interface Listener {
        void onProgress(TransferJob.Progress p);
    }

    private final Context ctx;
    private final TransferJob job;
    private HelperClient client; // recreated if the laptop's address changes
    private final Listener listener;
    private final AtomicBoolean cancelled;
    private final AtomicBoolean paused;
    private final TransferJob.Progress progress = new TransferJob.Progress();
    private long lastEmitAt = 0;
    private final Object rediscoverLock = new Object();
    private long lastRediscoverAt = 0;

    public TransferEngine(Context ctx, TransferJob job, Listener listener,
                          AtomicBoolean cancelled) {
        this(ctx, job, listener, cancelled, new AtomicBoolean(false));
    }

    public TransferEngine(Context ctx, TransferJob job, Listener listener,
                          AtomicBoolean cancelled, AtomicBoolean paused) {
        this.ctx = ctx.getApplicationContext();
        this.job = job;
        this.client = new HelperClient(job.host, job.port, job.fingerprint, job.token);
        this.listener = listener;
        this.cancelled = cancelled;
        this.paused = paused;
        progress.total = job.total();
        progress.kind = job.kind;
    }

    /**
     * Pause is real: no new chunks/buffers start while paused (in-flight
     * ones may finish), job state stays, Resume continues and the existing
     * resume mechanism skips what the laptop already has. Returns true if
     * cancelled while waiting — Cancel while paused works.
     */
    /** Abort in-flight network requests now; cleanup finishes async. */
    public void abortInFlight() {
        client.abortAll();
    }

    private boolean waitWhilePaused() {
        if (!paused.get() || cancelled.get()) return cancelled.get();
        progress.paused = true;
        emitForce();
        while (paused.get() && !cancelled.get()) {
            sleepQuietly(200);
        }
        progress.paused = false;
        emitForce();
        return cancelled.get();
    }

    /**
     * Connection trouble: the laptop's address may have changed (new IP on
     * Wi-Fi/hotspot). Rediscover it and point the client at the new address
     * before bothering the user. Returns true if a path was found.
     */
    private boolean rediscover() {
        // Single-flight + throttled: 4 parallel chunks failing together
        // must not run 4 discoveries at once competing with the transfer.
        synchronized (rediscoverLock) {
            long now = System.currentTimeMillis();
            if (now - lastRediscoverAt < 5000) return true;
            lastRediscoverAt = now;
            return rediscoverLocked();
        }
    }

    private boolean rediscoverLocked() {
        try {
            Discovery.Found best = Discovery.best(Discovery.discover(), job.helperId);
            if (best == null) return false;
            String stored = HashUtil.normalizeFingerprint(job.fingerprint);
            String seen = HashUtil.normalizeFingerprint(best.tlsFingerprint);
            if (!stored.isEmpty() && !seen.isEmpty() && !stored.equals(seen)) return false;
            job.host = best.host;
            job.port = best.port;
            client = new HelperClient(job.host, job.port, job.fingerprint, job.token);
            AppState.remember(best);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Interruptible backoff; false if cancelled meanwhile. */
    private boolean backoff(int attempt) {
        long ms = Math.min(8000L, 1000L << attempt); // 1s,2s,4s,8s…
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            if (cancelled.get()) return false;
            if (paused.get() && waitWhilePaused()) return false;
            sleepQuietly(200);
        }
        return !cancelled.get();
    }

    private interface IoCall<T> { T run() throws Exception; }

    /**
     * Run a helper call; on connection failure rediscover + retry with
     * backoff a few times before giving up to the user as a plain state.
     */
    private <T> T withRetry(IoCall<T> call) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            if (cancelled.get()) throw new IOException("cancelled");
            try {
                return call.run();
            } catch (HelperClient.HttpError e) {
                if (e.code == 401 || e.code == 403 || e.code == 404 || e.code == 507) throw e;
                last = e;
            } catch (IOException e) {
                if (cancelled.get()) throw e;
                last = e;
            }
            if (attempt == 4) break;
            progress.phase = "Reconnecting";
            emitForce();
            rediscover();
            if (!backoff(attempt)) throw new IOException("cancelled");
        }
        throw last != null ? last : new IOException("connection failed");
    }

    public List<TransferJob.Result> run() {
        List<TransferJob.Result> results = new ArrayList<>();
        if (job.kind == TransferJob.Kind.SEND) {
            long totalBytes = 0;
            for (TransferJob.MediaItem m : job.sendItems) totalBytes += Math.max(0, m.size);
            progress.bytesTotal = totalBytes;
            long doneBefore = 0;
            for (int i = 0; i < job.sendItems.size(); i++) {
                TransferJob.MediaItem m = job.sendItems.get(i);
                progress.index = i + 1;
                progress.currentName = m.name;
                if (cancelled.get()) {
                    results.add(result(m.name, m.uri.toString(),
                            TransferJob.Outcome.CANCELLED, "Stopped before sending"));
                    continue;
                }
                if (waitWhilePaused()) {
                    results.add(result(m.name, m.uri.toString(),
                            TransferJob.Outcome.CANCELLED, "Stopped before sending"));
                    continue;
                }
                TransferJob.Result r = uploadOne(m, doneBefore);
                results.add(r);
                if (r.confirmedOnLaptop()) progress.completed++;
                doneBefore += Math.max(0, m.size);
                progress.bytesDone = doneBefore;
                emit();
            }
        } else {
            long totalBytes = 0;
            for (HelperClient.RemoteFile f : job.getItems) totalBytes += Math.max(0, f.size);
            progress.bytesTotal = totalBytes;
            long doneBefore = 0;
            for (int i = 0; i < job.getItems.size(); i++) {
                HelperClient.RemoteFile f = job.getItems.get(i);
                progress.index = i + 1;
                progress.currentName = f.name;
                if (cancelled.get()) {
                    results.add(result(f.name, null,
                            TransferJob.Outcome.CANCELLED, "Stopped before downloading"));
                    continue;
                }
                if (waitWhilePaused()) {
                    results.add(result(f.name, null,
                            TransferJob.Outcome.CANCELLED, "Stopped before downloading"));
                    continue;
                }
                TransferJob.Result r = downloadOne(f, doneBefore);
                results.add(r);
                if (r.confirmedOnLaptop()) progress.completed++;
                doneBefore += Math.max(0, f.size);
                progress.bytesDone = doneBefore;
                emit();
            }
        }
        return results;
    }

    private TransferJob.Result result(String name, String uri,
                                      TransferJob.Outcome outcome, String message) {
        TransferJob.Result r = new TransferJob.Result();
        r.name = name;
        r.uriString = uri;
        r.outcome = outcome;
        r.message = message;
        return r;
    }

    /** Progress throttled to ~5/s; phase/pause/final states force. */
    private synchronized void emit() {
        long now = System.currentTimeMillis();
        if (now - lastEmitAt < 200) return;
        lastEmitAt = now;
        if (listener != null) listener.onProgress(progress);
    }

    private synchronized void emitForce() {
        lastEmitAt = System.currentTimeMillis();
        if (listener != null) listener.onProgress(progress);
    }

    // ---- upload ----------------------------------------------------------------

    private TransferJob.Result uploadOne(TransferJob.MediaItem m, long doneBefore) {
        String uri = m.uri.toString();
        try {
            // 1. Full-file hash (helper needs it at init for duplicate check).
            progress.phase = "Preparing";
            progress.bytesDone = doneBefore;
            emit();
            String sha256;
            try (InputStream in = ctx.getContentResolver().openInputStream(m.uri)) {
                if (in == null) throw new IOException("could not open file on phone");
                sha256 = HashUtil.sha256Hex(in, total -> {
                    if (cancelled.get()) throw new RuntimeException("cancelled");
                    // Pause during Preparing: hold here, hash state kept.
                    if (paused.get()) waitWhilePaused();
                    if (cancelled.get()) throw new RuntimeException("cancelled");
                });
            }
            if (cancelled.get()) {
                return result(m.name, uri, TransferJob.Outcome.CANCELLED, "Stopped");
            }

            // 2. Init / resume.
            if (waitWhilePaused()) {
                return result(m.name, uri, TransferJob.Outcome.CANCELLED, "Stopped");
            }
            HelperClient.UploadInit init = withRetry(() -> client.initUpload(
                    m.name, job.destPath, m.size, sha256, m.modifiedUnix,
                    job.forceDuplicate));
            if (init.duplicate) {
                return result(m.name, uri, TransferJob.Outcome.DUPLICATE,
                        "Already on the laptop — no need to send again");
            }
            if (init.uploadId == null || init.uploadId.isEmpty()) {
                throw new IOException("laptop did not accept the upload");
            }

            // 3. Chunks in parallel (helper accepts any order; offsets are
            // independent). One sequential stream left Wi-Fi mostly idle
            // waiting for each reply, so keep several in flight. Skip ones
            // the laptop already has (resume).
            progress.phase = "Sending";
            int chunkSize = init.chunkSize;
            final int parallel = 4;
            ExecutorService pool = Executors.newFixedThreadPool(parallel);
            Semaphore inFlight = new Semaphore(parallel * 2);
            List<Future<?>> futures = new ArrayList<>();
            AtomicLong sentBytes = new AtomicLong(0);
            AtomicReference<Exception> firstError = new AtomicReference<>();
            try (InputStream in = ctx.getContentResolver().openInputStream(m.uri)) {
                if (in == null) throw new IOException("could not open file on phone");
                long offset = 0;
                while (offset < m.size) {
                    if (cancelled.get() || firstError.get() != null) break;
                    if (paused.get()) {
                        // In-flight chunks finish; no new ones start.
                        if (waitWhilePaused()) break;
                        if (firstError.get() != null) break;
                    }
                    int want = (int) Math.min(chunkSize, m.size - offset);
                    byte[] buf = new byte[want];
                    int got = readFully(in, buf, want);
                    if (got <= 0) throw new IOException("file changed while sending");
                    final long chunkOffset = offset;
                    final int chunkLen = got;
                    if (init.receivedOffsets.contains(chunkOffset)) {
                        sentBytes.addAndGet(chunkLen);
                    } else {
                        inFlight.acquire();
                        if (cancelled.get() || firstError.get() != null) {
                            inFlight.release();
                            break;
                        }
                        if (paused.get() && waitWhilePaused()) {
                            inFlight.release();
                            break;
                        }
                        futures.add(pool.submit(() -> {
                            try {
                                putChunkWithRetry(init.uploadId, chunkOffset, buf, chunkLen);
                                progress.bytesDone = doneBefore + sentBytes.addAndGet(chunkLen);
                                emit();
                            } catch (Exception e) {
                                firstError.compareAndSet(null, e);
                            } finally {
                                inFlight.release();
                            }
                            return null;
                        }));
                    }
                    offset += got;
                    progress.bytesDone = doneBefore + sentBytes.get();
                    emit();
                }
                for (Future<?> f : futures) {
                    try { f.get(); } catch (Exception ignored) { /* in firstError */ }
                }
            } finally {
                pool.shutdownNow();
            }
            if (cancelled.get()) {
                // Leave partial on laptop: a later send resumes it.
                return result(m.name, uri, TransferJob.Outcome.CANCELLED,
                        "Stopped — sending again later will continue from here");
            }
            if (firstError.get() != null) throw firstError.get();
            progress.bytesDone = doneBefore + m.size;
            emit();

            if (waitWhilePaused()) {
                return result(m.name, uri, TransferJob.Outcome.CANCELLED,
                        "Stopped — sending again later will continue from here");
            }
            // 4. Complete: helper verifies the full SHA-256 before placing the file.
            progress.phase = "Checking on laptop";
            emitForce();
            JSONObject done = withRetry(() -> client.completeUpload(init.uploadId));
            String finalPath = done.optString("path",
                    done.optString("finalPath", done.optString("existingPath", "")));
            String finalName = finalPath.isEmpty() ? m.name : baseName(finalPath);
            if (!finalName.equals(m.name)) {
                return result(m.name, uri, TransferJob.Outcome.VERIFIED,
                        "Saved on laptop as \"" + finalName
                                + "\" (a different file already had this name)");
            }
            return result(m.name, uri, TransferJob.Outcome.VERIFIED, "Saved on laptop");
        } catch (Exception e) {
            if (cancelled.get()) {
                return result(m.name, uri, TransferJob.Outcome.CANCELLED, "Stopped");
            }
            return failedResult(m.name, uri, e, true);
        }
    }

    private void putChunkWithRetry(String uploadId, long offset, byte[] buf, int len)
            throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 6; attempt++) {
            if (cancelled.get()) throw new IOException("cancelled");
            try {
                client.putChunk(uploadId, offset, buf, len);
                return;
            } catch (HelperClient.HttpError e) {
                if (e.code == 401 || e.code == 403 || e.code == 507) throw e;
                last = e;
            } catch (IOException e) {
                if (cancelled.get()) throw e;
                last = e;
            }
            if (attempt == 5) break;
            // Address may have changed mid-transfer: find the laptop again,
            // then resume this chunk. Partial progress is kept on the laptop.
            progress.phase = "Reconnecting";
            emitForce();
            rediscover();
            progress.phase = "Sending";
            if (!backoff(attempt)) throw new IOException("cancelled");
        }
        throw last != null ? last : new IOException("chunk upload failed");
    }

    // ---- download --------------------------------------------------------------

    private TransferJob.Result downloadOne(HelperClient.RemoteFile f, long doneBefore) {
        try {
            progress.phase = "Downloading";
            emitForce();
            File dir = new File(ctx.getCacheDir(), "downloads");
            if (!dir.exists()) dir.mkdirs();
            String key = HashUtil.sha256Hex(
                    (f.path + "|" + f.size).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            File temp = new File(dir, key + ".part");

            long written = temp.exists() ? temp.length() : 0;
            // Pause closes the stream; Resume reopens with Range from the
            // .part length, so nothing already downloaded is fetched again.
            while (f.size <= 0 || written < f.size) {
                if (cancelled.get()) {
                    return result(f.name, null, TransferJob.Outcome.CANCELLED,
                            "Stopped — downloading again later will continue");
                }
                if (waitWhilePaused()) {
                    return result(f.name, null, TransferJob.Outcome.CANCELLED,
                            "Stopped — downloading again later will continue");
                }
                long resumeFrom = written;
                boolean pausedMidStream = false;
                try (InputStream in = withRetry(() -> client.openDownload(f.path, resumeFrom))) {
                    boolean append = resumeFrom > 0 && client.lastDownloadStatus == 206;
                    if (!append) written = 0;
                    try (OutputStream out = new java.io.BufferedOutputStream(
                            new FileOutputStream(temp, append), 256 * 1024)) {
                        byte[] buf = new byte[256 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            if (cancelled.get()) {
                                return result(f.name, null, TransferJob.Outcome.CANCELLED,
                                        "Stopped — downloading again later will continue");
                            }
                            out.write(buf, 0, n);
                            written += n;
                            progress.bytesDone = doneBefore + written;
                            emit();
                            if (paused.get()) { pausedMidStream = true; break; }
                        }
                    }
                }
                if (!pausedMidStream) break; // stream ended: done or short (checked below)
            }
            if (f.size > 0 && temp.length() != f.size) {
                return result(f.name, null, TransferJob.Outcome.FAILED,
                        "Download incomplete — try again, it will continue");
            }

            progress.phase = "Saving to gallery";
            emitForce();
            saveToGallery(temp, f);
            temp.delete();
            return result(f.name, null, TransferJob.Outcome.VERIFIED,
                    "Saved to your gallery (PhoneTransfer folder)");
        } catch (Exception e) {
            if (cancelled.get()) {
                return result(f.name, null, TransferJob.Outcome.CANCELLED, "Stopped");
            }
            return failedResult(f.name, null, e, false);
        }
    }

    /** Save into Pictures/PhoneTransfer or Movies/PhoneTransfer via MediaStore. */
    private void saveToGallery(File temp, HelperClient.RemoteFile f) throws IOException {
        ContentResolver resolver = ctx.getContentResolver();
        boolean video = f.isVideo || HelperClient.isVideoName(f.name);
        Uri collection = video
                ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        // Non-image/video files still land via Images collection only if image;
        // anything else goes to Downloads so nothing is lost.
        boolean image = HelperClient.isImageName(f.name);
        if (!video && !image) {
            collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        }

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, f.name);
        String mime = mimeFor(f.name);
        if (mime != null) values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            String relative = video ? "Movies/PhoneTransfer"
                    : image ? "Pictures/PhoneTransfer" : "Download/PhoneTransfer";
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, relative);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        }
        Uri item = resolver.insert(collection, values);
        if (item == null) throw new IOException("phone gallery refused the file");
        try (InputStream in = new FileInputStream(temp);
             OutputStream out = resolver.openOutputStream(item)) {
            if (out == null) throw new IOException("could not write to gallery");
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        } catch (IOException e) {
            try { resolver.delete(item, null, null); } catch (Exception ignored) {}
            throw e;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(item, done, null, null);
        }
    }

    private static String mimeFor(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0) return null;
        String ext = name.substring(dot + 1).toLowerCase(java.util.Locale.US);
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
    }

    // ---- small helpers -----------------------------------------------------------

    private static int readFully(InputStream in, byte[] buf, int want) throws IOException {
        int total = 0;
        while (total < want) {
            int n = in.read(buf, total, want - total);
            if (n == -1) break;
            total += n;
        }
        return total;
    }

    private static String baseName(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    /** Classify into a plain human state; raw detail kept separately. */
    static TransferJob.Result failedResult(String name, String uri, Exception e,
                                           boolean sending) {
        TransferJob.Result r = new TransferJob.Result();
        r.name = name;
        r.uriString = uri;
        r.outcome = TransferJob.Outcome.FAILED;
        r.detail = String.valueOf(e);
        if (e instanceof HelperClient.HttpError) {
            int code = ((HelperClient.HttpError) e).code;
            if (code == 401 || code == 403) {
                r.errorKind = "pairing";
                r.message = "The laptop does not recognise this phone any more.";
            } else if (code == 507) {
                r.errorKind = "full";
                r.message = "The laptop disk is full.";
            } else if (code == 404) {
                r.errorKind = "file";
                r.message = "That file is not on the laptop any more.";
            } else {
                r.errorKind = "other";
                r.message = "The laptop could not finish this one.";
            }
        } else if (isConnectionError(e)) {
            r.errorKind = "unreachable";
            r.message = "The laptop could not be reached. It may be off, asleep, "
                    + "or on a different Wi-Fi.";
        } else {
            r.errorKind = "file";
            r.message = sending
                    ? "This file could not be read on the phone."
                    : "This file could not be saved on the phone.";
        }
        return r;
    }

    static boolean isConnectionError(Exception e) {
        return e instanceof java.net.ConnectException
                || e instanceof java.net.SocketTimeoutException
                || e instanceof java.net.UnknownHostException
                || e instanceof javax.net.ssl.SSLException
                || (e instanceof IOException && e.getMessage() != null
                        && (e.getMessage().contains("failed to connect")
                                || e.getMessage().contains("Connection reset")
                                || e.getMessage().contains("Broken pipe")
                                || e.getMessage().contains("timed out")
                                || e.getMessage().contains("fingerprint")));
    }

    static String plainHttpError(HelperClient.HttpError e) {
        return failedResult("", null, e, true).message;
    }

    /** Plain words for any failure. Never raw exceptions, IPs or ports. */
    static String plainMessage(Exception e) {
        if (e instanceof HelperClient.HttpError) return plainHttpError((HelperClient.HttpError) e);
        String m = e.getMessage();
        if (m != null && m.contains("fingerprint")) {
            return "The laptop identity changed. Pair again from the home screen.";
        }
        if (m != null && m.contains("laptop not found")) {
            return "Laptop not found. Check it is on, and this phone is on the "
                    + "same Wi-Fi, hotspot, or USB cable with USB tethering.";
        }
        if (isConnectionError(e)) {
            return "The laptop could not be reached. Check it is on and on the "
                    + "same Wi-Fi, hotspot, or USB cable, then try again.";
        }
        return "Something went wrong. Try again.";
    }

    private static void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
