package dev.tinycast.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Holds files for tests before Android 10, which has no shared Downloads collection yet, one that never arrives and one that answers late. */
public final class FileFixtureProvider extends ContentProvider {
    private static ParcelFileDescriptor[] stalled;
    private File file(Uri uri) {
        File folder = new File(getContext().getCacheDir(), "file-fixture");
        folder.mkdirs();
        return new File(folder, new File(uri.getLastPathSegment()).getName());
    }
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "application/octet-stream"; }
    @Override public Uri insert(Uri uri, ContentValues values) {
        return uri.buildUpon().appendPath(values.getAsString("_display_name")).build();
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        if (uri.getLastPathSegment().startsWith("slow")) android.os.SystemClock.sleep(1500);
        MatrixCursor cursor = new MatrixCursor(new String[] {"_display_name", "_size"});
        cursor.addRow(new Object[] {uri.getLastPathSegment(), file(uri).length()});
        return cursor;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        // A provider that hands out the file and then never sends a byte.
        if (uri.getLastPathSegment().startsWith("stall")) {
            try { stalled = ParcelFileDescriptor.createPipe(); return stalled[0]; }
            catch (IOException error) { throw new FileNotFoundException(error.getMessage()); }
        }
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode));
    }
    @Override public int delete(Uri uri, String selection, String[] args) { return file(uri).delete() ? 1 : 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
