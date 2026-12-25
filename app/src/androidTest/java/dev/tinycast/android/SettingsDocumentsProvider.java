package dev.tinycast.android;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Editable documents for the settings-file tests. It runs in the test package's own process, so the app reaches it
 * only through URI grants, as it would a real storage app. Framework classes only: Kotlin's library is in the app APK.
 */
public final class SettingsDocumentsProvider extends DocumentsProvider {
    private static volatile long slowMillis;
    private static volatile long slowWriteMillis;
    private static volatile int cutAfter = -1;
    private static volatile boolean refuseWrites;
    private static volatile boolean loseAfterWrite;
    private static volatile boolean lost;
    private static volatile int writes;

    private static File folder(Context context) { File dir = new File(context.getFilesDir(), "settings-documents"); dir.mkdirs(); return dir; }
    private static File body(Context context, String id) { return new File(folder(context), id + ".body"); }
    private static File name(Context context, String id) { return new File(folder(context), id + ".name"); }
    private static String text(File file) throws IOException { return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8); }
    private static void store(File file, String text) throws IOException { Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8)); }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor queryRoots(String[] projection) {
        return new MatrixCursor(projection != null ? projection : new String[]{Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_ICON});
    }
    @Override public Cursor queryChildDocuments(String id, String[] projection, String order) throws FileNotFoundException { throw new FileNotFoundException("No folders"); }
    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        if (!body(getContext(), id).isFile()) throw new FileNotFoundException("Missing document");
        String[] columns = projection != null ? projection : new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE};
        MatrixCursor cursor = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = cursor.newRow();
        try { row.add(Document.COLUMN_DISPLAY_NAME, text(name(getContext(), id))); } catch (IOException e) { throw new FileNotFoundException("Missing name"); }
        row.add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_MIME_TYPE, "application/json").add(Document.COLUMN_FLAGS, id.startsWith("readonly") ? 0 : Document.FLAG_SUPPORTS_WRITE);
        return cursor;
    }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        long until = System.currentTimeMillis() + (mode.contains("w") ? Math.max(slowMillis, slowWriteMillis) : slowMillis);
        while (System.currentTimeMillis() < until) try { Thread.sleep(20); } catch (InterruptedException ignored) { /* Model an app that ignores cancellation. */ }
        File file = body(getContext(), id);
        if (!file.isFile()) throw new FileNotFoundException("Missing document");
        if (!mode.contains("w") && lost) throw new FileNotFoundException("Storage is offline");
        if (!mode.contains("w")) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        if (refuseWrites) throw new FileNotFoundException("Storage is offline");
        writes++; lost = loseAfterWrite;
        if (cutAfter >= 0) return cutShort(file, cutAfter);
        HandlerThread thread = new HandlerThread("settings-document-close"); thread.start();
        Uri uri = DocumentsContract.buildDocumentUri(getContext().getPackageName() + ".settingsdocuments", id);
        try {
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode), new Handler(thread.getLooper()), error -> {
                getContext().getContentResolver().notifyChange(uri, null); thread.quitSafely();
            });
        } catch (IOException e) { throw new FileNotFoundException("Cannot open for writing"); }
    }
    /** Keeps only the first bytes, as when storage goes away during a write. */
    private static ParcelFileDescriptor cutShort(File file, int length) throws FileNotFoundException {
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            new Thread(() -> {
                try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipe[0]); FileOutputStream out = new FileOutputStream(file)) {
                    for (int i = 0; i < length; i++) { int next = in.read(); if (next < 0) break; out.write(next); }
                } catch (IOException ignored) { /* The app sees the closed pipe. */ }
            }).start();
            return pipe[1];
        } catch (IOException e) { throw new FileNotFoundException("No pipe"); }
    }

    /** What another app, or the person at another device, does to the documents. */
    public static final class Control extends ContentProvider {
        private static final int ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        @Override public boolean onCreate() { return true; }
        @Override public Bundle call(String method, String id, Bundle extras) {
            Context context = getContext();
            Uri uri = id == null ? null : DocumentsContract.buildDocumentUri(context.getPackageName() + ".settingsdocuments", id);
            Bundle result = new Bundle();
            try {
                switch (method) {
                    case "put": store(body(context, id), extras.getString("text")); break;
                    case "name": store(name(context, id), extras.getString("text")); break;
                    case "get": result.putString("text", text(body(context, id))); break;
                    case "delete": body(context, id).delete(); break;
                    case "notify": context.getContentResolver().notifyChange(uri, null); break;
                    case "grant": context.grantUriPermission(extras.getString("package"), uri, ACCESS | (extras.getBoolean("lasting") ? Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION : 0)); break;
                    case "revoke": context.revokeUriPermission(uri, ACCESS); break;
                    case "slow": slowMillis = extras.getLong("millis"); break;
                    case "slowWrites": slowWriteMillis = extras.getLong("millis"); break;
                    case "refuseWrites": refuseWrites = extras.getBoolean("on"); break;
                    // A write arrives, but nothing can be read from then on, as when the connection drops right after it.
                    case "loseAfterWrite": loseAfterWrite = extras.getBoolean("on"); lost = false; break;
                    case "cut": cutAfter = extras.getInt("bytes"); break;
                    case "writes": result.putInt("count", writes); break;
                    case "clear": slowMillis = 0; slowWriteMillis = 0; cutAfter = -1; refuseWrites = false; loseAfterWrite = false; lost = false; File[] files = folder(context).listFiles(); if (files != null) for (File file : files) file.delete(); break;
                    default: throw new IllegalArgumentException(method);
                }
            } catch (IOException e) { throw new IllegalStateException(e); }
            return result;
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
    }
}
