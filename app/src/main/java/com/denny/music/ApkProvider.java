package com.denny.music;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal FileProvider-style provider (no AndroidX in this manual
 * build) that serves the downloaded update APK from cacheDir to
 * the system installer. Only files inside cacheDir/updates are
 * exposed, read-only.
 */
public class ApkProvider extends ContentProvider {

    public static final String AUTHORITY = "com.denny.music.fileprovider";

    public static Uri uriFor(File file) {
        return new Uri.Builder().scheme("content")
                .authority(AUTHORITY)
                .appendPath(file.getName()).build();
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || name.contains("/") || name.contains("..")) {
            throw new FileNotFoundException("bad name");
        }
        if (!name.matches("WaveBeat-v[0-9]+(\\.[0-9]+)*\\.apk")) {
            throw new FileNotFoundException("bad name");
        }
        File dir = new File(getContext().getCacheDir(), "updates");
        File f = new File(dir, name);
        try {
            String canonDir = dir.getCanonicalPath();
            String canon = f.getCanonicalPath();
            if (!canon.startsWith(canonDir + File.separator)) {
                throw new FileNotFoundException("outside");
            }
        } catch (FileNotFoundException e) { throw e; }
        catch (Throwable t) { throw new FileNotFoundException(name); }
        if (!f.isFile()) throw new FileNotFoundException(name);
        return f;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        if (mode != null && !mode.equals("r")) {
            throw new FileNotFoundException("read only");
        }
        return ParcelFileDescriptor.open(resolve(uri),
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        try { resolve(uri);
            return "application/vnd.android.package-archive";
        } catch (Throwable t) { return null; }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        String[] cols = projection == null || projection.length == 0
                ? new String[]{OpenableColumns.DISPLAY_NAME,
                        OpenableColumns.SIZE} : projection;
        MatrixCursor c = new MatrixCursor(cols);
        try {
            File f = resolve(uri);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i]))
                    row[i] = f.getName();
                else if (OpenableColumns.SIZE.equals(cols[i]))
                    row[i] = f.length();
            }
            c.addRow(row);
        } catch (Throwable ignored) {
        }
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
