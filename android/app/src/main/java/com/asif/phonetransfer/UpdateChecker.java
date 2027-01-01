package com.asif.phonetransfer;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * GitHub Releases update check (Asif, 2027-01-01). One config place for
 * the repo. Plain words only: an update sheet, a download, then the
 * Android installer — never a silent install. The release APK must be
 * signed with the same certificate as the installed app or Android
 * will refuse to install it over the top (workflow enforces this).
 */
public final class UpdateChecker {
    // Confirmed by Asif 2027-01-01: public repo.
    public static final String GITHUB_OWNER = "AsifXdroid";
    public static final String GITHUB_REPO = "Toho-Transfer";
    private static final String LATEST_API =
            "https://api.github.com/repos/" + GITHUB_OWNER + "/" + GITHUB_REPO
                    + "/releases/latest";

    private UpdateChecker() {}

    // APK downloaded but waiting on "install unknown apps" permission:
    // returning from that Android screen resumes the installer.
    private static volatile String pendingApkPath = null;

    public interface ProgressCallback {
        /** Return false to cancel the download. */
        boolean onProgress(long done, long total);
    }

    public static final class Result {
        public String currentVersion;
        public String latestVersion;
        public String apkName;
        public String apkUrl;
        public String apkDigest; // "sha256:..." from GitHub, may be empty
        public boolean updateAvailable;
    }

    /** True only with a real internet-capable network right now. */
    public static boolean hasInternet(Activity a) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    a.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            android.net.Network net = cm.getActiveNetwork();
            if (net == null) return false;
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            return caps != null && caps.hasCapability(
                    android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String currentVersion(Activity a) {
        try {
            String v = a.getPackageManager()
                    .getPackageInfo(a.getPackageName(), 0).versionName;
            return v == null ? "0" : v;
        } catch (Exception e) {
            return "0";
        }
    }

    /** Blocking network call — run off the main thread. */
    public static Result check(Activity a) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(LATEST_API).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "TohoTransfer-Android");
        int code = c.getResponseCode();
        if (code == 404) throw new java.io.IOException("no-release");
        if (code != 200) throw new java.io.IOException("http-" + code);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                c.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        } finally {
            c.disconnect();
        }
        JSONObject rel = new JSONObject(sb.toString());
        Result res = new Result();
        res.currentVersion = currentVersion(a);
        res.latestVersion = stripV(rel.optString("tag_name", ""));
        JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                if (!name.toLowerCase(java.util.Locale.US).endsWith(".apk")) continue;
                // Prefer our named APK if a release ever carries more.
                if (res.apkUrl == null
                        || name.startsWith("TohoTransfer")) {
                    res.apkName = name;
                    res.apkUrl = asset.optString("browser_download_url", "");
                    res.apkDigest = asset.optString("digest", "");
                }
            }
        }
        res.updateAvailable = !res.latestVersion.isEmpty()
                && res.apkUrl != null && !res.apkUrl.isEmpty()
                && compareVersions(res.latestVersion, res.currentVersion) > 0;
        return res;
    }

    static String stripV(String tag) {
        if (tag == null) return "";
        String t = tag.trim();
        return (t.startsWith("v") || t.startsWith("V")) ? t.substring(1) : t;
    }

    /** Numeric dotted compare: 1.3.13 > 1.3.9. Non-numeric parts = 0. */
    static int compareVersions(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? leadingInt(pa[i]) : 0;
            int vb = i < pb.length ? leadingInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int leadingInt(String s) {
        int v = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < '0' || ch > '9') break;
            v = v * 10 + (ch - '0');
        }
        return v;
    }

    /**
     * Download the release APK into app cache (verifying GitHub's
     * sha256 digest when present), then open the Android installer.
     * Blocking — run off the main thread; installer intent is posted
     * back through {@code done} on the caller's thread handling.
     */
    public static File downloadApk(Activity a, Result res) throws Exception {
        return downloadApk(a, res, null);
    }

    public static File downloadApk(Activity a, Result res,
                                   ProgressCallback progress) throws Exception {
        File dir = new File(a.getCacheDir(), "updates");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new java.io.IOException("no-cache-dir");
        }
        String safeName = res.apkName == null ? "TohoTransfer-update.apk"
                : res.apkName.replaceAll("[^A-Za-z0-9._-]", "_");
        File out = new File(dir, safeName);
        HttpURLConnection c = (HttpURLConnection) new URL(res.apkUrl).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "TohoTransfer-Android");
        if (c.getResponseCode() != 200) {
            throw new java.io.IOException("download-http-" + c.getResponseCode());
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        long total = 0;
        long contentLength = c.getContentLengthLong();
        try (InputStream in = c.getInputStream();
             FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                md.update(buf, 0, n);
                total += n;
                if (progress != null && !progress.onProgress(total, contentLength)) {
                    throw new java.io.IOException("cancelled");
                }
            }
        } finally {
            c.disconnect();
        }
        if (total <= 0) throw new java.io.IOException("empty-download");
        if (res.apkDigest != null && res.apkDigest.startsWith("sha256:")) {
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b));
            if (!hex.toString().equalsIgnoreCase(
                    res.apkDigest.substring("sha256:".length()))) {
                out.delete();
                throw new java.io.IOException("checksum-mismatch");
            }
        }
        return out;
    }

    /**
     * Call from onResume: if an update APK is waiting on the
     * "install unknown apps" permission and it is now granted,
     * resume straight into the system installer.
     */
    public static void resumePendingInstall(Activity a) {
        String path = pendingApkPath;
        if (path == null) return;
        if (Build.VERSION.SDK_INT >= 26
                && !a.getPackageManager().canRequestPackageInstalls()) {
            return; // still not granted; keep waiting, no nag loop
        }
        pendingApkPath = null;
        File apk = new File(path);
        if (apk.isFile()) openInstaller(a, apk);
    }

    /** Open the system installer for a downloaded APK. Main thread. */
    public static void openInstaller(Activity a, File apk) {
        if (Build.VERSION.SDK_INT >= 26
                && !a.getPackageManager().canRequestPackageInstalls()) {
            pendingApkPath = apk.getAbsolutePath();
            Ui.resultSheet(a, "Allow installing updates",
                    "Android needs your permission before Toho Transfer can "
                            + "install the update. Turn on \"Allow from this "
                            + "source\" for Toho Transfer, then come back — "
                            + "installing continues by itself.",
                    "The update file is already downloaded on this phone.",
                    "Open permission settings", () -> {
                        Intent i = new Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + a.getPackageName()));
                        a.startActivity(i);
                    }, null);
            return;
        }
        Uri uri = Uri.parse("content://" + a.getPackageName()
                + ".fileprovider/" + Uri.encode(apk.getName()));
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_ACTIVITY_NEW_TASK);
        a.startActivity(i);
    }

    /** Update sheet: Update + Not now only. Not now = do not nag
     *  about this version again (Settings check still shows it). */
    public static void showUpdateSheet(Activity a, Result res,
                                       Runnable onDownload, Runnable onIgnore) {
        Ui.resultSheet(a, "Update available",
                "Toho Transfer " + res.latestVersion + " is ready. You have "
                        + res.currentVersion + ".",
                "Pairing and files stay as they are.",
                "Update", onDownload,
                "Not now", onIgnore, null, false);
    }

    /**
     * Download inside the app with progress, then open the installer
     * (permission sheet first if Android needs it). Main thread entry.
     */
    public static void downloadAndOpen(Activity a, Result res) {
        Ui.DownloadProgress progress =
                Ui.downloadProgress(a, "Downloading update " + res.latestVersion);
        new Thread(() -> {
            File apk = null;
            String error = null;
            try {
                apk = downloadApk(a, res, (done, total) -> {
                    a.runOnUiThread(() -> progress.setProgress(done, total));
                    return !progress.cancelled;
                });
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
            }
            File finalApk = apk;
            String finalError = error;
            a.runOnUiThread(() -> {
                progress.dismiss();
                if (a.isFinishing()) return;
                if (finalApk != null) {
                    openInstaller(a, finalApk);
                } else if ("cancelled".equals(finalError)) {
                    Ui.resultSheet(a, "Download cancelled",
                            "Nothing was installed. You can update any time "
                                    + "from Settings, Check for updates.",
                            null, "OK", () -> {}, null, false);
                } else {
                    Ui.resultSheet(a, "Download did not finish",
                            "Check the internet connection, then try again "
                                    + "from Settings, Check for updates.",
                            "Nothing was installed.",
                            "Try again", () -> downloadAndOpen(a, res),
                            finalError);
                }
            });
        }, "toho-update-download").start();
    }

}
