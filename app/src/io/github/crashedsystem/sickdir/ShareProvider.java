package io.github.crashedsystem.sickdir;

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
 * Hands a file in this app's cache to another app as {@code content://}.
 *
 * <p>Why not androidx's FileProvider: the build resolves no dependencies at all - there is no
 * Gradle, and android.jar is the only classpath. Adding androidx would mean shipping its AARs
 * and a resource merger for one class. What the framework actually needs from a provider is
 * three things: resolve a URI to a file descriptor, declare a MIME type, and answer the two
 * columns a chooser reads, which is what this does.
 *
 * <p>The path is resolved inside {@code getCacheDir()/share} and nowhere else. A URI naming
 * anything outside it - a dot-dot segment, an absolute path, a symlink target - throws, so the
 * provider cannot be turned into a reader for the rest of the app's storage.
 */
public final class ShareProvider extends ContentProvider {

    static final String AUTHORITY = "io.github.crashedsystem.sickdir.files";

    /** The one directory this provider will serve from. */
    private File shareDir() {
        File dir = new File(getContext().getCacheDir(), "share");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    static Uri uriFor(File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(file.getName())
                .build();
    }

    /** The file a URI names, or null when it would escape the share directory. */
    private File resolve(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("..")) {
            return null;
        }
        File dir = shareDir();
        File candidate = new File(dir, name);
        try {
            String dirPath = dir.getCanonicalPath();
            String targetPath = candidate.getCanonicalPath();
            if (!targetPath.startsWith(dirPath + File.separator)) {
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        return candidate.isFile() ? candidate : null;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolve(uri);
        if (file == null) {
            throw new FileNotFoundException(String.valueOf(uri));
        }
        // Read-only regardless of the mode the caller asks for: this exists to hand a file out,
        // not to let another app write into our cache.
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        File file = resolve(uri);
        if (file == null) {
            return null;
        }
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase() : "";
        return Api.mimeForExtension(ext);
    }

    /** A chooser reads DISPLAY_NAME and SIZE to label the entry. */
    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file = resolve(uri);
        if (file == null) {
            return null;
        }
        String[] columns = projection != null
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                row[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(columns[i])) {
                row[i] = file.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("읽기 전용입니다");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("읽기 전용입니다");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("읽기 전용입니다");
    }
}
