package dev.kenjiro.coldtune;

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
 * Serves saved ColdTune .log files to the Android share sheet.
 * Pure-Java stand-in for FileProvider (no AndroidX in this app):
 * exported=false, grantUriPermissions=true in the manifest, and
 * only files inside cache/shared_logs with a plain .log name are
 * ever served. No path traversal, no other files.
 */
public class LogFileProvider extends ContentProvider {
    static final String AUTHORITY = "dev.kenjiro.coldtune.fileprovider";

    static Uri uriFor(String filename) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("logs")
                .appendPath(filename)
                .build();
    }

    static File sharedDir(android.content.Context context) {
        return new File(context.getCacheDir(), "shared_logs");
    }

    @Override public boolean onCreate() { return true; }

    private File fileFor(Uri uri) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("no context");
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("coldtune-[0-9]{8}-[0-9]{6}\\.log")) {
            throw new FileNotFoundException("bad log name");
        }
        File file = new File(sharedDir(getContext()), name);
        if (!file.isFile()) throw new FileNotFoundException(name);
        return file;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(
                fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        try {
            File file = fileFor(uri);
            MatrixCursor cursor = new MatrixCursor(new String[]{
                    OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            cursor.addRow(new Object[]{file.getName(), file.length()});
            return cursor;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override public String getType(Uri uri) { return "text/plain"; }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }
}
