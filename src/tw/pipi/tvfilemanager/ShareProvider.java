package tw.pipi.tvfilemanager;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Minimal FileProvider replacement (no AndroidX dependency). URI: content://.../file/<url-encoded absolute path> */
public class ShareProvider extends ContentProvider {
    public static Uri uriFor(File f) {
        return new Uri.Builder()
                .scheme("content")
                .authority("tw.pipi.tvfilemanager.fileprovider")
                .appendPath("file")
                .appendPath(f.getAbsolutePath())
                .build();
    }

    private File fileFrom(Uri uri) {
        String path = uri.getLastPathSegment();
        if (path == null) throw new IllegalArgumentException("bad uri");
        return new File(path);
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = fileFrom(uri);
        if (!f.exists()) throw new FileNotFoundException(f.getAbsolutePath());
        int m = ParcelFileDescriptor.MODE_READ_ONLY;
        if (mode != null && mode.contains("w")) m = ParcelFileDescriptor.MODE_READ_WRITE;
        return ParcelFileDescriptor.open(f, m);
    }

    @Override public Cursor query(Uri uri, String[] projection, String sel, String[] args, String sort) {
        File f = fileFrom(uri);
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{f.getName(), f.length()});
        return c;
    }

    @Override public String getType(Uri uri) {
        return Util.mime(fileFrom(uri).getName());
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String sel, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String sel, String[] args) { return 0; }
}
