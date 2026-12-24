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
        if (name.endsWith(".pdf")) return pdf(name);
        if (!name.endsWith(".png")) return "Milk\nBread\n".getBytes(StandardCharsets.UTF_8);
        // Larger than what is sent, half clear and half red.
        Bitmap bitmap = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888);
        android.graphics.Paint paint = new android.graphics.Paint(); paint.setColor(Color.RED);
        new Canvas(bitmap).drawRect(1000, 0, 2000, 1000, paint);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
        return output.toByteArray();
    }
    /** "12-pages.pdf" has twelve pages. */
    private static byte[] pdf(String name) {
        if (name.equals("broken.pdf")) return "%PDF-1.7 and then nothing".getBytes(StandardCharsets.US_ASCII);
        if (name.equals("text.pdf")) return "Not a PDF".getBytes(StandardCharsets.US_ASCII);
        if (name.equals("large.pdf")) return new byte[11 * 1024 * 1024];
        if (name.equals("locked.pdf")) return locked();
        android.graphics.pdf.PdfDocument document = new android.graphics.pdf.PdfDocument();
        android.graphics.Paint ink = new android.graphics.Paint();
        int pages = Integer.parseInt(name.substring(0, name.indexOf('-')));
        for (int page = 1; page <= pages; page++) {
            android.graphics.pdf.PdfDocument.Page sheet = document.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(200, 200, page).create());
            sheet.getCanvas().drawText("Page " + page, 20, 40, ink);
            document.finishPage(sheet);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try { document.writeTo(output); } catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
        document.close();
        return output.toByteArray();
    }
    /** Its password check can't succeed, so every reader asks for one. */
    private static byte[] locked() {
        String secret = "<" + new String(new char[32]).replace("\0", "5a") + ">";
        String[] objects = { "<</Type/Catalog/Pages 2 0 R>>", "<</Type/Pages/Kids[3 0 R]/Count 1>>", "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]>>",
            "<</Filter/Standard/V 1/R 2/P -4/O " + secret + "/U " + secret + ">>" };
        StringBuilder file = new StringBuilder("%PDF-1.4\n"), table = new StringBuilder("xref\n0 5\n0000000000 65535 f \n");
        for (int index = 0; index < objects.length; index++) {
            table.append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", file.length()));
            file.append(index + 1).append(" 0 obj\n").append(objects[index]).append("\nendobj\n");
        }
        int start = file.length();
        file.append(table).append("trailer\n<</Size 5/Root 1 0 R/Encrypt 4 0 R/ID[<01><01>]>>\nstartxref\n").append(start).append("\n%%EOF\n");
        return file.toString().getBytes(StandardCharsets.US_ASCII);
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
