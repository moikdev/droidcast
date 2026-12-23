package dev.tinycast.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;

/** Files made on request for the attachment tests, in another app as real ones are. The last path part is the name. */
public final class AiFilesFixtureProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
        MatrixCursor cursor = new MatrixCursor(new String[] { OpenableColumns.DISPLAY_NAME });
        cursor.addRow(new Object[] { uri.getLastPathSegment() });
        return cursor;
    }
    @Override public String getType(Uri uri) { return uri.getLastPathSegment().endsWith(".png") ? "image/png" : "application/octet-stream"; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        byte[] bytes = bytes(uri.getLastPathSegment());
        return openPipeHelper(uri, "application/octet-stream", null, bytes, (output, target, type, options, value) -> {
            try (ParcelFileDescriptor.AutoCloseOutputStream stream = new ParcelFileDescriptor.AutoCloseOutputStream(output)) { stream.write(value); }
            catch (java.io.IOException closed) { /* The reader stopped at its limit. */ }
        });
    }
    private static byte[] bytes(String name) throws FileNotFoundException {
        if (name.equals("missing.txt")) throw new FileNotFoundException(name);
        if (name.equals("large.txt")) return new byte[64 * 1024];
        if (name.equals("broken.png")) return "not an image".getBytes(StandardCharsets.UTF_8);
        if (!name.endsWith(".png")) return "Milk\nBread\n".getBytes(StandardCharsets.UTF_8);
        // Larger than what is sent, half clear and half red.
        Bitmap bitmap = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888);
        android.graphics.Paint paint = new android.graphics.Paint(); paint.setColor(Color.RED);
        new Canvas(bitmap).drawRect(1000, 0, 2000, 1000, paint);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
        return output.toByteArray();
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
