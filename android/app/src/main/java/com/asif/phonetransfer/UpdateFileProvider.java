package com.asif.phonetransfer;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * Serves two cache folders only (framework-only app, no AndroidX
 * FileProvider): cache/updates (the downloaded update APK, to the
 * installer) and cache/share (laptop files prepared for the Android
 * share sheet, e.g. WhatsApp — temp copy, never the gallery).
 * Exported=false; receivers get a one-off read grant.
 * Share URIs: content://…fileprovider/share/<batch>/<name>
 */
public final class UpdateFileProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    private File resolve(Uri uri) throws Exception {
        List<String> seg = uri.getPathSegments();
        File base;
        if (seg.size() == 3 && "share".equals(seg.get(0))) {
            base = new File(getContext().getCacheDir(), "share")
                    .getCanonicalFile();
            File batch = new File(base, seg.get(1)).getCanonicalFile();
            if (!base.equals(batch.getParentFile())) return null;
            File f = new File(batch, seg.get(2)).getCanonicalFile();
            return batch.equals(f.getParentFile()) ? f : null;
        }
        if (seg.size() == 1) {
            String name = seg.get(0);
            if (!name.toLowerCase(java.util.Locale.US).endsWith(".apk")) {
                return null;
            }
            base = new File(getContext().getCacheDir(), "updates")
                    .getCanonicalFile();
            File f = new File(base, name).getCanonicalFile();
            return base.equals(f.getParentFile()) ? f : null;
        }
        return null;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        try {
            File f = resolve(uri);
            if (f == null || !f.isFile()) {
                throw new FileNotFoundException("file not found");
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
        List<String> seg = uri.getPathSegments();
        if (seg.size() == 3 && "share".equals(seg.get(0))) {
            return HelperClient.mimeForName(seg.get(2));
        }
        return "application/vnd.android.package-archive";
    }

    @Override public Cursor query(Uri uri, String[] projection,
                                  String selection, String[] selectionArgs,
                                  String sortOrder) {
        try {
            File f = resolve(uri);
            if (f == null || !f.isFile()) return null;
            MatrixCursor c = new MatrixCursor(new String[]{
                    OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            c.addRow(new Object[]{f.getName(), f.length()});
            return c;
        } catch (Exception e) {
            return null;
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }

    @Override public int delete(Uri uri, String selection,
                                String[] selectionArgs) { return 0; }

    @Override public int update(Uri uri, ContentValues values,
                                String selection, String[] selectionArgs) {
        return 0;
    }
}
