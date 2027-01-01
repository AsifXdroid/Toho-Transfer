package com.asif.phonetransfer;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Serves only the downloaded update APK from cache/updates to the
 * Android installer (framework-only app, no AndroidX FileProvider).
 * Exported=false; the installer gets a one-off read grant.
 */
public final class UpdateFileProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        try {
            File dir = new File(getContext().getCacheDir(), "updates")
                    .getCanonicalFile();
            String name = uri.getLastPathSegment();
            if (name == null || name.contains("/") || name.contains("\\")
                    || !name.toLowerCase(java.util.Locale.US).endsWith(".apk")) {
                throw new FileNotFoundException("not an update file");
            }
            File f = new File(dir, name).getCanonicalFile();
            if (!dir.equals(f.getParentFile()) || !f.isFile()) {
                throw new FileNotFoundException("update file not found");
            }
            return ParcelFileDescriptor.open(
                    f, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new FileNotFoundException(String.valueOf(e.getMessage()));
        }
    }

    @Override public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override public Cursor query(Uri uri, String[] projection,
                                  String selection, String[] selectionArgs,
                                  String sortOrder) {
        return null;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }

    @Override public int delete(Uri uri, String selection,
                                String[] selectionArgs) { return 0; }

    @Override public int update(Uri uri, ContentValues values,
                                String selection, String[] selectionArgs) {
        return 0;
    }
}
