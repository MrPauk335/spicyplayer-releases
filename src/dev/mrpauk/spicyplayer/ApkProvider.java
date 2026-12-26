package dev.mrpauk.spicyplayer;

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
 * Минимальный ContentProvider (без AndroidX FileProvider) для передачи скачанного update.apk
 * системному установщику Android через content:// URI с FLAG_GRANT_READ_URI_PERMISSION.
 */
public final class ApkProvider extends ContentProvider {

    public static final String AUTHORITY = "dev.mrpauk.spicyplayer.apkprovider";
    public static final String FILE_NAME = "update.apk";

    public static Uri updateUri() {
        return Uri.parse("content://" + AUTHORITY + "/" + FILE_NAME);
    }

    public static Uri backupUri() {
        return Uri.parse("content://" + AUTHORITY + "/" + BackupManager.FILE_NAME);
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        if (uri == null || getContext() == null) throw new FileNotFoundException("no context");
        String seg = uri.getLastPathSegment();
        if (!FILE_NAME.equals(seg) && !BackupManager.FILE_NAME.equals(seg)) {
            throw new FileNotFoundException("forbidden path");
        }
        if (FILE_NAME.equals(seg)) {
            File cf = new File(getContext().getCacheDir(), seg);
            if (cf.exists() && cf.isFile()) return cf;
        }
        File f = new File(LocalLibrary.baseDir(getContext()), seg);
        if (!f.exists() || !f.isFile()) throw new FileNotFoundException(seg + " not found");
        return f;
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolve(uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        String seg = uri == null ? "" : uri.getLastPathSegment();
        if (BackupManager.FILE_NAME.equals(seg)) return "application/json";
        return "application/vnd.android.package-archive";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = resolve(uri);
            String seg = uri.getLastPathSegment();
            String[] cols = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            MatrixCursor mc = new MatrixCursor(cols, 1);
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                    row[i] = BackupManager.FILE_NAME.equals(seg) ? BackupManager.FILE_NAME : "SpicyPlayer-update.apk";
                } else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
                else row[i] = null;
            }
            mc.addRow(row);
            return mc;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
