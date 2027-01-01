package com.asif.phonetransfer;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class HashUtil {
    private HashUtil() {}

    public static String sha256Hex(byte[] data, int off, int len) {
        MessageDigest md = newDigest();
        md.update(data, off, len);
        return toHex(md.digest());
    }

    public static String sha256Hex(byte[] data) {
        return sha256Hex(data, 0, data.length);
    }

    /** Stream hash; caller keeps ownership of the stream. Progress may be null. */
    public interface Progress { void onBytes(long totalSoFar); }

    public static String sha256Hex(InputStream in, Progress progress) throws IOException {
        MessageDigest md = newDigest();
        byte[] buf = new byte[256 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            md.update(buf, 0, n);
            total += n;
            if (progress != null) progress.onBytes(total);
        }
        return toHex(md.digest());
    }

    public static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256 is mandatory on Android
        }
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    /** Fingerprints compare equal regardless of colons / case / spaces. */
    public static String normalizeFingerprint(String fp) {
        if (fp == null) return "";
        return fp.replace(":", "").replace(" ", "").trim().toLowerCase(java.util.Locale.US);
    }
}
