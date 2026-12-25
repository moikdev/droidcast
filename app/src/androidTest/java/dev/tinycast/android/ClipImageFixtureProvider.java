package dev.tinycast.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Plays another app that shares images: honest ones from assets/clips, and several that misbehave. The type parameter makes it share text. */
public final class ClipImageFixtureProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { String type = uri.getQueryParameter("type"); return type == null ? "image/png" : type; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        MatrixCursor cursor = new MatrixCursor(new String[] {"_display_name"});
        cursor.addRow(new Object[] {uri.getLastPathSegment()});
        return cursor;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name.equals("refused")) throw new SecurityException("Fixture refuses access");
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
            new Thread(() -> {
                try {
                    if (name.equals("silent")) { Thread.sleep(60_000); pipe[1].close(); return; }
                    if (name.equals("broken")) { pipe[1].closeWithError("Fixture stopped sending"); return; }
                    try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                        byte[] buffer = new byte[64 * 1024];
                        if (name.equals("words")) { output.write("Words from another app é".getBytes(java.nio.charset.StandardCharsets.UTF_8)); return; }
                        if (name.equals("endless")) while (true) output.write(buffer);
                        try (InputStream input = getContext().getAssets().open("clips/" + name)) {
                            for (int count; (count = input.read(buffer)) >= 0; ) output.write(buffer, 0, count);
                        }
                    }
                } catch (IOException | InterruptedException ignored) { }
            }).start();
            return pipe[0];
        } catch (IOException failure) { throw new FileNotFoundException(failure.getMessage()); }
    }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
