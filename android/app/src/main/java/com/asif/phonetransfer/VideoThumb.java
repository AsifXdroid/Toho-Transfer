package com.asif.phonetransfer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.concurrent.Semaphore;

/**
 * Video thumbnails for the Get grid (Asif v1.3.14: last video tile
 * showed only a grey play icon, no picture).
 *
 * Cause: the helper is Go stdlib-only — it can decode jpeg/png/gif
 * but has no video decoder, so /v1/thumb answers 501 for videos,
 * and the grid adapter only ever requested thumbnails for images.
 * No ffmpeg on the laptop either (helper must stay one small exe).
 *
 * Fix, phone-side: MediaMetadataRetriever reads the video through
 * the existing StreamProxy (loopback -> pinned TLS -> helper Range
 * download), so it fetches only the bytes around the frame it
 * grabs — never the whole 68 MB video. The frame is scaled to
 * 320px and cached on disk keyed by path|size|mtime, so a changed
 * file never serves a stale thumb and repeat opens are instant.
 */
public final class VideoThumb {
    private VideoThumb() {}

    /** Frame grabs are heavier than image thumbs; cap at 2 at once. */
    private static final Semaphore GATE = new Semaphore(2);
    private static final int WIDTH = 768; // v1.3.19: 256 read blurry in grid/poster

    public static String key(HelperClient.RemoteFile f) {
        return f.path + "|" + f.size + "|" + f.modifiedUnix;
    }

    private static File cacheFile(Context ctx, HelperClient.RemoteFile f) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(key(f).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            File dir = new File(ctx.getCacheDir(), "video-thumbs-v3"); // v3: 768px/q92, old cache never reused
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, sb + ".jpg");
        } catch (Exception e) {
            return null;
        }
    }

    /** Disk-cached thumb only (no network), or null. Cheap. */
    public static Bitmap cached(Context ctx, HelperClient.RemoteFile f) {
        File file = cacheFile(ctx, f);
        if (file == null || !file.isFile() || file.length() == 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (bmp == null) file.delete(); // corrupt cache: drop, re-extract
        return bmp;
    }

    /**
     * Extract (or read cache) on a background thread. Returns null
     * when the phone cannot decode this video at all — caller keeps
     * the drawn play icon, plain fallback, no error sheet for a tile.
     */
    public static Bitmap load(Context ctx, Discovery.Found ep, Prefs prefs,
                              HelperClient.RemoteFile f) {
        Bitmap hit = cached(ctx, f);
        if (hit != null) return hit;
        boolean gated = false;
        StreamProxy proxy = null;
        MediaMetadataRetriever retriever = null;
        try {
            GATE.acquire();
            gated = true;
            // Own client: proxy.stop() aborts its client's in-flight
            // fetches, which must not kill other tiles' thumbnails.
            HelperClient client = new HelperClient(ep.host, ep.port,
                    prefs.fingerprint(), prefs.token());
            proxy = new StreamProxy(client, f.path);
            String url = proxy.start();
            retriever = new MediaMetadataRetriever();
            retriever.setDataSource(url);
            long durationMs = 0;
            try {
                String d = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) durationMs = Long.parseLong(d);
            } catch (Exception ignored) {}
            // ~1s in (first frame is often black), never past the end.
            long atUs = durationMs > 2000 ? 1_000_000L
                    : Math.max(0, durationMs * 500);
            Bitmap frame = retriever.getFrameAtTime(atUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null) {
                frame = retriever.getFrameAtTime(0,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            }
            if (frame == null) frame = retriever.getFrameAtTime();
            if (frame == null) return null;
            Bitmap thumb = scale(frame);
            if (thumb != frame) frame.recycle();
            File file = cacheFile(ctx, f);
            if (file != null) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    thumb.compress(Bitmap.CompressFormat.JPEG, 92, out);
                } catch (Exception ignored) {
                    file.delete();
                }
            }
            return thumb;
        } catch (Exception e) {
            return null;
        } finally {
            if (retriever != null) {
                try { retriever.release(); } catch (Exception ignored) {}
            }
            if (proxy != null) proxy.stop();
            if (gated) GATE.release();
        }
    }

    private static Bitmap scale(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        if (w <= WIDTH) return src;
        int nh = Math.max(1, (int) Math.round(h * (WIDTH / (double) w)));
        return Bitmap.createScaledBitmap(src, WIDTH, nh, true);
    }
}
