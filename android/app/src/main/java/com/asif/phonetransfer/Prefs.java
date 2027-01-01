package com.asif.phonetransfer;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Pairing secrets in app-private storage (SPEC: token not Keystore-wrapped in V1,
 * documented known risk). Nothing here leaves the phone except the token,
 * sent only to the pinned laptop helper over HTTPS.
 *
 * Defensive (v1.3.8 startup crash): every read is guarded — a corrupt
 * or wrong-typed value returns the default instead of crashing home
 * on open. Pairing itself is never silently wiped by a read failure;
 * only an explicit disconnect clears it.
 */
public final class Prefs {
    private static final String FILE = "pairing";
    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        SharedPreferences s = null;
        try {
            s = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        } catch (Throwable ignored) {
            s = null;
        }
        sp = s;
    }

    private String getString(String key, String def) {
        try {
            return sp == null ? def : sp.getString(key, def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    private boolean getBoolean(String key, boolean def) {
        try {
            return sp == null ? def : sp.getBoolean(key, def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    public boolean isPaired() {
        String t = token();
        return t != null && !t.isEmpty();
    }

    public String token()        { return getString("token", null); }
    public String helperId()     { return getString("helperId", null); }
    public String fingerprint()  { return getString("fingerprint", null); }
    public String helperName()   { return getString("helperName", null); }
    public String folderName()   { return getString("folderName", null); }
    public boolean explainedPermissions() { return getBoolean("explainedPermissions", false); }
    public boolean sendHintSeen() { return getBoolean("sendHintSeen", false); }
    public void setSendHintSeen() {
        try { if (sp != null) sp.edit().putBoolean("sendHintSeen", true).apply(); }
        catch (Throwable ignored) {}
    }

    public void savePairing(String token, String helperId, String fingerprint,
                            String helperName, String folderName) {
        if (sp == null) return;
        sp.edit()
                .putString("token", token)
                .putString("helperId", helperId)
                .putString("fingerprint", fingerprint)
                .putString("helperName", helperName)
                .putString("folderName", folderName)
                // commit, not apply: pairing must survive the process being
                // killed right after pairing — code is entered only once.
                .commit();
    }

    public void clearPairing() {
        if (sp == null) return;
        sp.edit()
                .remove("token").remove("helperId").remove("fingerprint")
                .remove("helperName").remove("folderName")
                .commit();
    }

    /** Last folder the user chose to send into; "" = main folder. */
    public String lastDestFolder() {
        String v = getString("lastDestFolder", "");
        return v == null ? "" : v;
    }
    public void setLastDestFolder(String path) {
        try {
            if (sp != null) sp.edit()
                    .putString("lastDestFolder", path == null ? "" : path).apply();
        } catch (Throwable ignored) {}
    }
    /** Remembered send folder per type. null = never chosen (suggest
     *  "Photos"/"Videos"); "" = main folder chosen on purpose. */
    public String photosDestFolder() { return getString("photosDestFolder", null); }
    public String videosDestFolder() { return getString("videosDestFolder", null); }
    public void setPhotosDestFolder(String path) {
        try {
            if (sp != null) sp.edit()
                    .putString("photosDestFolder", path == null ? "" : path).apply();
        } catch (Throwable ignored) {}
    }
    public void setVideosDestFolder(String path) {
        try {
            if (sp != null) sp.edit()
                    .putString("videosDestFolder", path == null ? "" : path).apply();
        } catch (Throwable ignored) {}
    }
    /** Laptop list sort: name|date|size + asc|desc. */
    public String sortBy() {
        String v = getString("sortBy", "date");
        return v == null || v.isEmpty() ? "date" : v;
    }
    public String sortOrder() {
        String v = getString("sortOrder", "desc");
        return v == null || v.isEmpty() ? "desc" : v;
    }
    public void setSort(String by, String order) {
        try {
            if (sp != null) sp.edit().putString("sortBy", by)
                    .putString("sortOrder", order).apply();
        } catch (Throwable ignored) {}
    }

    /** Default OFF: videos play inside Toho; another app is offered only
     *  when our player cannot play it. ON: videos always open externally. */
    public boolean alwaysExternalVideo() {
        return getBoolean("alwaysExternalVideo", false);
    }
    public void setAlwaysExternalVideo(boolean on) {
        try {
            if (sp != null) sp.edit().putBoolean("alwaysExternalVideo", on).apply();
        } catch (Throwable ignored) {}
    }

    /** Fake glass on floating surfaces. Default OFF (Asif,
     *  2027-01-02): flat black unless he turns glass on in Settings. */
    public boolean glassEnabled() {
        return getBoolean("glassEnabled", false);
    }
    public void setGlassEnabled(boolean on) {
        try {
            if (sp != null) sp.edit().putBoolean("glassEnabled", on).commit();
        } catch (Throwable ignored) {}
    }

    /** Auto-update check (GitHub Releases). Default ON; the user
     *  still confirms download + install, nothing is silent. */
    public boolean autoUpdate() {
        return getBoolean("autoUpdate", true);
    }
    public void setAutoUpdate(boolean on) {
        try {
            if (sp != null) sp.edit().putBoolean("autoUpdate", on).apply();
        } catch (Throwable ignored) {}
    }

    /** Update version the user tapped Ignore on: don't nag again on
     *  app open for that same version. Settings manual check still
     *  shows it. A newer version than this asks again. */
    public String ignoredUpdateVersion() {
        return getString("ignoredUpdateVersion", "");
    }
    public void setIgnoredUpdateVersion(String v) {
        try {
            if (sp != null) sp.edit()
                    .putString("ignoredUpdateVersion", v == null ? "" : v).apply();
        } catch (Throwable ignored) {}
    }

    public void setExplainedPermissions() {
        try {
            if (sp != null) sp.edit().putBoolean("explainedPermissions", true).apply();
        } catch (Throwable ignored) {}
    }
}
