package com.asif.phonetransfer;

import android.app.Activity;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Share laptop files via WhatsApp/other apps without saving to the
 * gallery: download to cache/share/<batch> with progress + cancel,
 * hand content URIs to the Android share sheet. Placement (Asif):
 * selection bottom bar + preview More sheet only — never a pill or
 * badge on the normal Get screen.
 */
final class ShareFiles {
    private static final android.os.Handler MAIN =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static Ui.DownloadProgress active;
    private static volatile HelperClient shareClient;

    private ShareFiles() {}

    // ---- share from laptop (temp cache only, never gallery) -------------------

    static void cleanCache(android.content.Context ctx) {
        new Thread(() -> deleteTree(new java.io.File(ctx.getCacheDir(), "share"))).start();
    }

    static void deleteTree(java.io.File f) {
        if (f == null || !f.exists()) return;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Share laptop files via WhatsApp/other apps without saving them:
     *  download to cache/share/<batch>, hand content URIs to the
     *  Android share sheet, old batches cleaned on next Get launch. */
    static void share(Activity activity, Prefs prefs, String host, int port,
                      List<HelperClient.RemoteFile> files) {
        if (files == null || files.isEmpty() || active != null) return;
        final List<HelperClient.RemoteFile> chosen = new ArrayList<>(files);
        final Activity a = activity;
        active = Ui.downloadProgress(a, "Preparing to share");
        Ui.DownloadProgress shareProgress = active;
        shareProgress.setStage("Downloading from laptop… not saved to gallery.");
        // Cancel (button or back) aborts the socket at once.
        Runnable watcher = new Runnable() {
            @Override public void run() {
                if (shareProgress == null) return;
                if (shareProgress.cancelled && shareClient != null) {
                    shareClient.abortAll();
                    return;
                }
                MAIN.postDelayed(this, 300);
            }
        };
        MAIN.postDelayed(watcher, 300);
        new Thread(() -> {
            java.io.File batch = new java.io.File(
                    new java.io.File(a.getCacheDir(), "share"),
                    String.valueOf(System.currentTimeMillis()));
            try {
                // Old temp copies go first; only this batch stays.
                java.io.File shareRoot = batch.getParentFile();
                java.io.File[] old = shareRoot == null ? null : shareRoot.listFiles();
                if (old != null) for (java.io.File o : old) deleteTree(o);
                if (!batch.mkdirs() && !batch.isDirectory()) {
                    throw new java.io.IOException("could not prepare share folder");
                }
                HelperClient client = new HelperClient(host, port,
                        prefs.fingerprint(), prefs.token());
                shareClient = client;
                long total = 0;
                for (HelperClient.RemoteFile f : chosen) {
                    if (f.size > 0) total += f.size;
                }
                long done = 0;
                int lastPct = -1;
                List<android.net.Uri> uris = new ArrayList<>();
                Set<String> usedNames = new HashSet<>();
                for (HelperClient.RemoteFile f : chosen) {
                    if (shareProgress != null && shareProgress.cancelled) {
                        throw new java.io.IOException("cancelled");
                    }
                    String name = f.name.replace("/", " ").replace("\\", " ").trim();
                    if (name.isEmpty()) name = "file";
                    String base = name, ext = "";
                    int dot = name.lastIndexOf('.');
                    if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
                    int n = 2;
                    while (!usedNames.add(name.toLowerCase(java.util.Locale.US))) {
                        name = base + " (" + n++ + ")" + ext;
                    }
                    java.io.File out = new java.io.File(batch, name);
                    try (java.io.InputStream in = client.openDownload(f.path, 0);
                         java.io.OutputStream os = new java.io.FileOutputStream(out)) {
                        byte[] buf = new byte[65536];
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            if (shareProgress != null && shareProgress.cancelled) {
                                throw new java.io.IOException("cancelled");
                            }
                            os.write(buf, 0, read);
                            done += read;
                            int pct = total > 0 ? (int) (done * 100 / total) : -1;
                            if (pct != lastPct) {
                                lastPct = pct;
                                final long d = done, t = total;
                                MAIN.post(() -> {
                                    if (shareProgress != null) {
                                        shareProgress.setProgress(d, t);
                                    }
                                });
                            }
                        }
                    }
                    if (f.size > 0 && out.length() != f.size) {
                        throw new java.io.IOException(
                                "download incomplete for " + f.name);
                    }
                    uris.add(new android.net.Uri.Builder()
                            .scheme("content")
                            .authority("com.asif.phonetransfer.fileprovider")
                            .appendPath("share")
                            .appendPath(batch.getName())
                            .appendPath(name)
                            .build());
                }
                MAIN.post(() -> finishShare(a, chosen, uris));
            } catch (Exception e) {
                boolean cancelled = shareProgress != null && shareProgress.cancelled;
                deleteTree(batch);
                MAIN.post(() -> {
                    if (active != null) active.dismiss();
                    active = null;
                    shareClient = null;
                    if (a.isFinishing()) return;
                    if (cancelled) {
                        Toast.makeText(a, "Share cancelled. Nothing was saved.",
                                Toast.LENGTH_SHORT).show();
                    } else {
                        Ui.resultSheet(a, "Could not prepare share",
                                "Check the laptop is on and on the same Wi-Fi — or "
                                        + "turn on the phone hotspot, or plug in the "
                                        + "USB cable and turn on USB tethering.",
                                "Nothing was saved to the gallery. The file stays on your laptop.",
                                "Try again", () -> share(a, prefs, host, port, chosen), String.valueOf(e));
                    }
                });
            }
        });
    }

    private static void finishShare(Activity a,
                             List<HelperClient.RemoteFile> chosen,
                             List<android.net.Uri> uris) {
        if (active != null) active.dismiss();
        active = null;
        shareClient = null;
        if (a.isFinishing() || uris.isEmpty()) return;
        android.content.Intent send = new android.content.Intent(
                uris.size() == 1 ? android.content.Intent.ACTION_SEND
                        : android.content.Intent.ACTION_SEND_MULTIPLE);
        String type;
        if (uris.size() == 1) {
            type = HelperClient.mimeForName(chosen.get(0).name);
            send.putExtra(android.content.Intent.EXTRA_STREAM, uris.get(0));
        } else {
            String top = null;
            boolean sameTop = true;
            for (HelperClient.RemoteFile f : chosen) {
                String m = HelperClient.mimeForName(f.name);
                String t = m.contains("/") ? m.substring(0, m.indexOf('/')) : m;
                if (top == null) top = t;
                else if (!top.equals(t)) sameTop = false;
            }
            type = sameTop && top != null ? top + "/*" : "*/*";
            send.putParcelableArrayListExtra(
                    android.content.Intent.EXTRA_STREAM, new ArrayList<>(uris));
        }
        send.setType(type);
        android.content.ClipData clip = android.content.ClipData.newUri(
                a.getContentResolver(), "Toho Transfer", uris.get(0));
        for (int i = 1; i < uris.size(); i++) {
            clip.addItem(new android.content.ClipData.Item(uris.get(i)));
        }
        send.setClipData(clip);
        send.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivity(android.content.Intent.createChooser(send, "Share via"));
        } catch (android.content.ActivityNotFoundException e) {
            Ui.resultSheet(a, "No app can receive this",
                    "Install WhatsApp or another app that accepts this kind of file, "
                            + "or save it to the gallery instead.",
                    "Nothing was saved to the gallery.",
                    "Got it", () -> {}, null, false);
        }
    }

}
