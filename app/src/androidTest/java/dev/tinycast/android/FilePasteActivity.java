package dev.tinycast.android;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** Pastes a copied file as another app would: from the test APK's own UID, with only the clipboard's grant. */
public final class FilePasteActivity extends Activity {
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) return;
        String result;
        try {
            ClipData.Item item = getSystemService(ClipboardManager.class).getPrimaryClip().getItemAt(0);
            try (InputStream input = getContentResolver().openInputStream(item.getUri())) {
                byte[] bytes = new byte[4096];
                result = "read " + new String(bytes, 0, Math.max(0, input.read(bytes)), "UTF-8");
            }
        } catch (Exception failure) { result = "failed " + failure; }
        try (FileOutputStream output = new FileOutputStream(new File(getFilesDir(), "pasted-file.txt"))) { output.write(result.getBytes("UTF-8")); }
        catch (Exception failure) { throw new IllegalStateException(failure); }
        TextView view = new TextView(this);
        view.setText(result);
        setContentView(view);
    }
}
