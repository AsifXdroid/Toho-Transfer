package com.asif.phonetransfer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTPS client for the laptop helper (SPEC: TCP 47821, /v1 API).
 *
 * The helper uses a self-signed certificate, so normal CA trust cannot work.
 * Instead we pin the certificate's SHA-256 fingerprint: learned from UDP
 * discovery at pairing time (TOFU while Asif guides the setup), stored in
 * Prefs, and checked on every connection after that. A different
 * fingerprint = connection refused, even if the IP looks right.
 * Hostname verification is intentionally not used: we connect by IP and
 * the fingerprint pin is the identity check.
 */
public final class HelperClient {
    public static final int CHUNK_SIZE = 2 * 1024 * 1024; // 2 MiB, per SPEC

    public final String host;
    public final int port;
    private final String expectedFingerprint; // normalized hex, may be "" pre-pairing TOFU
    private final String token;               // null before pairing
    private SSLSocketFactory socketFactory;
    // Live connections, so Cancel can abort in-flight requests instantly
    // instead of waiting for a 2 MiB chunk or a network timeout.
    private final java.util.Set<HttpsURLConnection> active =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /** Disconnect every in-flight request right now (Cancel). */
    public void abortAll() {
        synchronized (active) {
            for (HttpsURLConnection c : new ArrayList<>(active)) {
                try { c.disconnect(); } catch (Exception ignored) {}
            }
        }
    }

    public HelperClient(String host, int port, String fingerprint, String token) {
        this.host = host;
        this.port = port;
        this.expectedFingerprint = HashUtil.normalizeFingerprint(fingerprint);
        this.token = token;
    }

    public static class HttpError extends IOException {
        public final int code;
        public HttpError(int code, String body) {
            super("HTTP " + code + (body == null || body.isEmpty() ? "" : ": " + body));
            this.code = code;
        }
    }

    // ---- connection plumbing -------------------------------------------------

    private SSLSocketFactory socketFactory() throws IOException {
        if (socketFactory != null) return socketFactory;
        try {
            TrustManager pinning = new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType)
                        throws CertificateException {
                    throw new CertificateException("client certs not used");
                }
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                        throws CertificateException {
                    if (chain == null || chain.length == 0) {
                        throw new CertificateException("no certificate");
                    }
                    String actual = HashUtil.sha256Hex(chain[0].getEncoded());
                    if (!expectedFingerprint.isEmpty()
                            && !expectedFingerprint.equals(actual)) {
                        throw new CertificateException(
                                "laptop certificate changed (fingerprint mismatch)");
                    }
                }
                @Override public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            };
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{pinning}, new SecureRandom());
            socketFactory = ctx.getSocketFactory();
            return socketFactory;
        } catch (Exception e) {
            throw new IOException("TLS setup failed: " + e.getMessage(), e);
        }
    }

    private HttpsURLConnection open(String method, String pathAndQuery) throws IOException {
        URL url = new URL("https://" + host + ":" + port + pathAndQuery);
        HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
        conn.setSSLSocketFactory(socketFactory());
        HostnameVerifier ipPinVerifier = (hostname, session) -> true; // pin checked above
        conn.setHostnameVerifier(ipPinVerifier);
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(60000);
        conn.setUseCaches(false);
        if (token != null && !token.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        active.add(conn);
        return conn;
    }

    private static String readAll(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1) sb.append(buf, 0, n);
        }
        return sb.toString();
    }

    private JSONObject jsonRequest(String method, String path, JSONObject body) throws IOException {
        HttpsURLConnection conn = open(method, path);
        try {
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = conn.getOutputStream()) { out.write(bytes); }
            }
            int code = conn.getResponseCode();
            String text = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code >= 400) throw new HttpError(code, text);
            if (text.trim().isEmpty()) return new JSONObject();
            try {
                return new JSONObject(text);
            } catch (Exception e) {
                throw new IOException("laptop sent an unreadable reply");
            }
        } finally {
            active.remove(conn); /* keep-alive: reuse, no disconnect */
        }
    }

    // ---- API -----------------------------------------------------------------

    /** POST /v1/pair {code, deviceName} -> {token, helperId, folderName} */
    public JSONObject pair(String code, String deviceName) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("code", code);
            body.put("deviceName", deviceName);
        } catch (Exception ignored) {}
        return jsonRequest("POST", "/v1/pair", body);
    }

    /** GET /v1/status (authenticated): folder, free/total, version... */
    public JSONObject status() throws IOException {
        return jsonRequest("GET", "/v1/status", null);
    }

    /** POST /v1/unpair (authenticated): laptop forgets this phone and
     *  reopens pairing with a fresh code on its page. */
    public JSONObject unpair() throws IOException {
        return jsonRequest("POST", "/v1/unpair", new JSONObject());
    }

    /** GET /v1/info (unauthenticated minimum). */
    public JSONObject info() throws IOException {
        return jsonRequest("GET", "/v1/info", null);
    }

    public static final class RemoteFile {
        public String name;
        public String path;
        public long size;
        public long modifiedUnix;
        public boolean isDir;
        public boolean isVideo;
    }

    /**
     * GET /v1/files — tolerant parsing (SPEC: unknown fields tolerated both
     * ways; exact envelope is the helper's choice, so accept a top-level
     * array or {files|items|entries:[...]} and several field spellings).
     */
    public List<RemoteFile> listFiles() throws IOException {
        return listFiles("", "date", "desc", "");
    }

    /**
     * GET /v1/files?path=&q=&sort=name|date|size&order=asc|desc
     * Helper returns one folder level (folders first) or recursive search
     * matches when q is set. Entries carry isDir — full folder browsing.
     */
    public List<RemoteFile> listFiles(String path, String sort, String order, String q)
            throws IOException {
        String url = "/v1/files?limit=2000"
                + "&path=" + URLEncoder.encode(path == null ? "" : path, "UTF-8")
                + "&sort=" + URLEncoder.encode(sort == null ? "name" : sort, "UTF-8")
                + "&order=" + URLEncoder.encode(order == null ? "asc" : order, "UTF-8");
        if (q != null && !q.trim().isEmpty()) {
            url += "&q=" + URLEncoder.encode(q.trim(), "UTF-8");
        }
        HttpsURLConnection conn = open("GET", url);
        try {
            int code = conn.getResponseCode();
            String text = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code >= 400) throw new HttpError(code, text);
            JSONArray arr;
            String trimmed = text.trim();
            if (trimmed.startsWith("[")) {
                arr = new JSONArray(trimmed);
            } else {
                JSONObject obj = new JSONObject(trimmed);
                arr = obj.optJSONArray("files");
                if (arr == null) arr = obj.optJSONArray("items");
                if (arr == null) arr = obj.optJSONArray("entries");
                if (arr == null) arr = new JSONArray();
            }
            List<RemoteFile> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject j = arr.optJSONObject(i);
                if (j == null) continue;
                RemoteFile f = new RemoteFile();
                f.path = firstString(j, "path", "relativePath", "name");
                f.name = firstString(j, "name", "fileName");
                if (f.name.isEmpty() && !f.path.isEmpty()) {
                    int slash = Math.max(f.path.lastIndexOf('/'), f.path.lastIndexOf('\\'));
                    f.name = slash >= 0 ? f.path.substring(slash + 1) : f.path;
                }
                if (f.path.isEmpty()) f.path = f.name;
                f.size = j.optLong("size", j.optLong("sizeBytes", -1));
                f.modifiedUnix = j.optLong("modifiedUnix",
                        j.optLong("modified", j.optLong("dateModified", 0)));
                String type = j.optString("type", "");
                f.isDir = j.optBoolean("isDir", j.optBoolean("dir",
                        "dir".equalsIgnoreCase(type) || "directory".equalsIgnoreCase(type)));
                String mime = j.optString("mimeType", j.optString("mime", ""));
                f.isVideo = mime.startsWith("video/") || isVideoName(f.name);
                if (!f.name.isEmpty()) out.add(f);
            }
            return out;
        } catch (HttpError e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("could not read file list from laptop: " + e.getMessage(), e);
        } finally {
            active.remove(conn); /* keep-alive: reuse, no disconnect */
        }
    }

    private static String firstString(JSONObject j, String... keys) {
        for (String k : keys) {
            String v = j.optString(k, "");
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    public static boolean isVideoName(String name) {
        String n = name.toLowerCase(java.util.Locale.US);
        return n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".mkv")
                || n.endsWith(".avi") || n.endsWith(".webm") || n.endsWith(".3gp")
                || n.endsWith(".m4v");
    }

    public static boolean isAudioName(String name) {
        String n = name.toLowerCase(java.util.Locale.US);
        return n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".aac")
                || n.endsWith(".ogg") || n.endsWith(".opus") || n.endsWith(".wav")
                || n.endsWith(".flac");
    }

    /** Can the phone preview this without saving first? (Watch / View / Listen) */
    public static boolean isPreviewableName(String name) {
        return isVideoName(name) || isImageName(name) || isAudioName(name);
    }

    /** MIME type for handing a stream to another app (MX Player, VLC, docs…). */
    public static String mimeForName(String name) {
        String n = name.toLowerCase(java.util.Locale.US);
        if (n.endsWith(".mp4") || n.endsWith(".m4v")) return "video/mp4";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".3gp")) return "video/3gpp";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".aac")) return "audio/aac";
        if (n.endsWith(".ogg") || n.endsWith(".opus")) return "audio/ogg";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".heic")) return "image/heic";
        if (n.endsWith(".heif")) return "image/heif";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".txt")) return "text/plain";
        if (n.endsWith(".doc") || n.endsWith(".docx")) return "application/msword";
        if (n.endsWith(".xls") || n.endsWith(".xlsx")) return "application/vnd.ms-excel";
        if (n.endsWith(".ppt") || n.endsWith(".pptx")) return "application/vnd.ms-powerpoint";
        String guessed = java.net.URLConnection.guessContentTypeFromName(name);
        return guessed != null ? guessed : "application/octet-stream";
    }

    public static boolean isImageName(String name) {
        String n = name.toLowerCase(java.util.Locale.US);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".gif") || n.endsWith(".webp") || n.endsWith(".bmp")
                || n.endsWith(".heic") || n.endsWith(".heif");
    }

    /** GET /v1/thumb?path=&w= -> JPEG bytes, or null (501 for video/other).
     *  Grid default 512px (v1.3.19, Asif: quality very low): a 3-col
     *  cell is ~360px on a 1080p phone, so 256 was upscaled blurry.
     *  Preview progressive first paint asks 1024. */
    public byte[] thumbnail(String path) { return thumbnail(path, 768); }

    public byte[] thumbnail(String path, int width) {
        HttpsURLConnection conn = null;
        try {
            conn = open("GET", "/v1/thumb?w=" + width + "&path="
                    + URLEncoder.encode(path, "UTF-8"));
            conn.setReadTimeout(8000);
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                return bos.toByteArray();
            }
        } catch (Exception e) {
            return null;
        } finally {
            // No disconnect: body fully read, connection returns to the
            // keep-alive pool for the next thumbnail (lag fix).
            if (conn != null) active.remove(conn);
        }
    }

    public static final class UploadInit {
        public String uploadId;
        public int chunkSize = CHUNK_SIZE;
        public Set<Long> receivedOffsets = new HashSet<>();
        public boolean duplicate;
        public String existingPath;
    }

    /** POST /v1/uploads {name,path,size,sha256,modifiedUnix} */
    public UploadInit initUpload(String name, long size, String sha256, long modifiedUnix)
            throws IOException {
        return initUpload(name, "", size, sha256, modifiedUnix);
    }

    /** Destination folder is the user's choice; "" = main PhoneTransfer folder. */
    public UploadInit initUpload(String name, String destPath, long size,
                                 String sha256, long modifiedUnix) throws IOException {
        return initUpload(name, destPath, size, sha256, modifiedUnix, false);
    }

    /** force = user chose "Send anyway" for an already-on-laptop duplicate. */
    public UploadInit initUpload(String name, String destPath, long size,
                                 String sha256, long modifiedUnix, boolean force)
            throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("name", name);
            body.put("path", destPath == null ? "" : destPath);
            if (force) body.put("force", true);
            body.put("size", size);
            body.put("sha256", sha256);
            body.put("modifiedUnix", modifiedUnix);
        } catch (Exception ignored) {}
        JSONObject j = jsonRequest("POST", "/v1/uploads", body);
        UploadInit u = new UploadInit();
        u.uploadId = j.optString("uploadId", "");
        u.chunkSize = j.optInt("chunkSize", CHUNK_SIZE);
        if (u.chunkSize <= 0) u.chunkSize = CHUNK_SIZE;
        u.duplicate = j.optBoolean("duplicate", false);
        u.existingPath = j.optString("existingPath", "");
        JSONArray received = j.optJSONArray("receivedOffsets");
        if (received != null) {
            for (int i = 0; i < received.length(); i++) {
                u.receivedOffsets.add(received.optLong(i, -1));
            }
        }
        return u;
    }

    /** PUT /v1/uploads/{id}/chunks/{offset} with X-Chunk-Sha256. Idempotent. */
    public void putChunk(String uploadId, long offset, byte[] data, int len) throws IOException {
        HttpsURLConnection conn = open("PUT",
                "/v1/uploads/" + URLEncoder.encode(uploadId, "UTF-8") + "/chunks/" + offset);
        try {
            conn.setReadTimeout(120000); // 2 MiB on slow Wi-Fi must not time out
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setRequestProperty("X-Chunk-Sha256", HashUtil.sha256Hex(data, 0, len));
            conn.setFixedLengthStreamingMode(len);
            try (OutputStream out = conn.getOutputStream()) { out.write(data, 0, len); }
            int code = conn.getResponseCode();
            if (code >= 400) {
                String text = "";
                try { text = readAll(conn.getErrorStream()); } catch (Exception ignored) {}
                throw new HttpError(code, text);
            }
            try { readAll(conn.getInputStream()); } catch (Exception ignored) {}
        } finally {
            active.remove(conn); /* keep-alive: reuse, no disconnect */
        }
    }

    /** POST /v1/uploads/{id}/complete -> final placement info (tolerant fields). */
    public JSONObject completeUpload(String uploadId) throws IOException {
        return jsonRequest("POST",
                "/v1/uploads/" + URLEncoder.encode(uploadId, "UTF-8") + "/complete",
                new JSONObject());
    }

    /** DELETE /v1/uploads/{id} — best effort cancel. */
    public void deleteUpload(String uploadId) {
        try {
            jsonRequest("DELETE",
                    "/v1/uploads/" + URLEncoder.encode(uploadId, "UTF-8"), null);
        } catch (Exception ignored) {}
    }


    // ---- file management (POST /v1/ops, /v1/ops/batch) -------------------------
    // Helper already supports all of this; delete always goes to its trash
    // (recoverable), never instant-permanent. Move dest is a folder path;
    // "." means the main folder (helper requires a non-empty dest).

    private JSONObject op(String op, String path, String newName, String dest)
            throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("op", op);
            body.put("path", path);
            if (newName != null) body.put("newName", newName);
            if (dest != null) body.put("dest", dest);
        } catch (Exception ignored) {}
        return jsonRequest("POST", "/v1/ops", body);
    }

    public JSONObject mkdir(String path) throws IOException {
        return op("mkdir", path, null, null);
    }

    public JSONObject rename(String path, String newName) throws IOException {
        return op("rename", path, newName, null);
    }

    /** Move into a folder; destPath "" = main folder. */
    public JSONObject move(String path, String destPath) throws IOException {
        return op("move", path, null,
                destPath == null || destPath.isEmpty() ? "." : destPath);
    }

    /** Delete to the laptop trash (recoverable there). */
    public JSONObject deleteToTrash(String path) throws IOException {
        return op("delete", path, null, null);
    }

    /** Batch ops; returns per-op results array (each has ok / error). */
    public JSONArray opsBatch(List<JSONObject> ops) throws IOException {
        JSONArray arr = new JSONArray();
        for (JSONObject o : ops) arr.put(o);
        JSONObject body = new JSONObject();
        try { body.put("ops", arr); } catch (Exception ignored) {}
        JSONObject res = jsonRequest("POST", "/v1/ops/batch", body);
        JSONArray results = res.optJSONArray("results");
        return results == null ? new JSONArray() : results;
    }

    public static JSONObject moveOp(String path, String destPath) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "move");
            o.put("path", path);
            o.put("dest", destPath == null || destPath.isEmpty() ? "." : destPath);
        } catch (Exception ignored) {}
        return o;
    }

    public static JSONObject deleteOp(String path) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "delete");
            o.put("path", path);
        } catch (Exception ignored) {}
        return o;
    }

    /**
     * GET /v1/download?path= with optional Range resume.
     * Caller reads and closes the returned stream; check {@link #lastDownloadStatus}.
     */
    public int lastDownloadStatus = -1;

    public InputStream openDownload(String path, long resumeFrom) throws IOException {
        HttpsURLConnection conn = open("GET",
                "/v1/download?path=" + URLEncoder.encode(path, "UTF-8"));
        if (resumeFrom > 0) conn.setRequestProperty("Range", "bytes=" + resumeFrom + "-");
        int code = conn.getResponseCode();
        lastDownloadStatus = code;
        if (code >= 400) {
            String text = "";
            try { text = readAll(conn.getErrorStream()); } catch (Exception ignored) {}
            active.remove(conn);
            conn.disconnect();
            throw new HttpError(code, text);
        }
        final InputStream raw = conn.getInputStream();
        final HttpsURLConnection c = conn;
        return new java.io.FilterInputStream(raw) {
            @Override public void close() throws IOException {
                active.remove(c);
                super.close();
            }
        };
    }

    /** One streaming response: status + headers + body (caller closes body). */
    public static final class StreamResponse {
        public int status;
        public String contentType;
        public long contentLength = -1;
        public String contentRange;
        public InputStream body;
    }

    /**
     * GET /v1/download?path= forwarding the player's Range header verbatim
     * (streaming preview / seek). Same pinned TLS + bearer token as every
     * other call — the loopback proxy in StreamProxy is the only caller,
     * so the token never reaches the player or any other app.
     */
    public StreamResponse openStream(String path, String rangeHeader) throws IOException {
        HttpsURLConnection conn = open("GET",
                "/v1/download?path=" + URLEncoder.encode(path, "UTF-8"));
        conn.setReadTimeout(30000);
        if (rangeHeader != null && !rangeHeader.isEmpty()) {
            conn.setRequestProperty("Range", rangeHeader);
        }
        StreamResponse r = new StreamResponse();
        r.status = conn.getResponseCode();
        r.contentType = conn.getContentType();
        r.contentLength = conn.getContentLengthLong();
        r.contentRange = conn.getHeaderField("Content-Range");
        InputStream raw = r.status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        final HttpsURLConnection c = conn;
        final InputStream in = raw == null ? new java.io.ByteArrayInputStream(new byte[0]) : raw;
        r.body = new java.io.FilterInputStream(in) {
            @Override public void close() throws IOException {
                active.remove(c);
                try { super.close(); } finally { c.disconnect(); }
            }
        };
        return r;
    }
}
