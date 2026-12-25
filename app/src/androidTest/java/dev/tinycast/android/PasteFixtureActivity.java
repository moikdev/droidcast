package dev.tinycast.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Another app with text fields to paste into, in the test APK's own process. The "focus" extra says which field has the cursor. */
public class PasteFixtureActivity extends Activity {
    static final String CHANGE = "dev.tinycast.android.test.CHANGE_PASTE";
    private static final String PAGE = "<meta name=viewport content='width=device-width'><body style='font:18px sans-serif'>"
        + "<p>Web page</p><p><input id=web aria-label='Web field' style='font:inherit;width:90%'></p>"
        + "<p><input id=webpassword type=password aria-label='Web password' style='font:inherit;width:90%'></p>"
        + "<p><div id=webrich contenteditable role=textbox aria-label='Web editor' style='border:1px solid gray;min-height:1.5em;width:90%'></div></p>";
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            switch (String.valueOf(intent.getStringExtra("to"))) {
                case "close": finish(); break;
                // As Android's selection menu does it, which opens the palette inside this app's task.
                case "process": startActivityForResult(new Intent(Intent.ACTION_PROCESS_TEXT).setClassName("dev.tinycast.android", "dev.tinycast.android.MainActivity")
                    .setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, "Hello"), 1); break;
                // The app stops answering for longer than Droidcast waits.
                case "stall": getWindow().getDecorView().postDelayed(() -> SystemClock.sleep(4000), 300); break;
                case "dialog":
                    EditText other = new EditText(PasteFixtureActivity.this);
                    other.setHint("Dialog field");
                    new AlertDialog.Builder(PasteFixtureActivity.this).setTitle("Another window").setView(other).show();
                    other.requestFocus();
                    break;
            }
        }
    };

    @SuppressLint({"UnspecifiedRegisterReceiverFlag", "SetJavaScriptEnabled"})
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(changes, new IntentFilter(CHANGE), Context.RECEIVER_EXPORTED);
        else registerReceiver(changes, new IntentFilter(CHANGE));
        String focus = String.valueOf(getIntent().getStringExtra("focus"));
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(60, 120, 60, 60);
        // Holds focus when no field should.
        column.setFocusableInTouchMode(true);
        TextView title = new TextView(this);
        title.setText("Paste fixture");
        title.setTextSize(22);
        column.addView(title);
        EditText plain = field(column, "Message", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        EditText password = field(column, "Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText shown = field(column, "Shown password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        shown.setTransformationMethod(null);
        String text = getIntent().getStringExtra("text");
        if (text != null) {
            plain.setText(text);
            plain.setSelection(getIntent().getIntExtra("from", text.length()), getIntent().getIntExtra("until", text.length()));
        }
        boolean browser = getIntent().getBooleanExtra("browser", false);
        WebView web = new WebView(this) {
            // Chrome's page view gives this class instead of WebView.
            @Override public CharSequence getAccessibilityClassName() { return browser ? "android.widget.FrameLayout" : super.getAccessibilityClassName(); }
        };
        web.setBackgroundColor(Color.WHITE);
        web.getSettings().setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                if (!focus.startsWith("web")) return;
                view.requestFocus();
                view.evaluateJavascript("document.getElementById('" + ("webselect".equals(focus) ? "web" : focus) + "').focus();"
                    + ("webselect".equals(focus) ? "web.value='Hello world';web.setSelectionRange(0,5)" : ""), null);
            }
        });
        web.loadDataWithBaseURL("https://fixture.invalid/", PAGE, "text/html", "utf-8", null);
        column.addView(web, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 700));
        setContentView(column);
        View target = "plain".equals(focus) ? plain : "password".equals(focus) ? password : "shown".equals(focus) ? shown : column;
        if (!focus.startsWith("web")) {
            // On Android 8 the page sometimes takes the focus from the field above while it loads.
            web.setFocusable(false);
            target.requestFocus();
        }
    }

    @Override protected void onDestroy() { unregisterReceiver(changes); super.onDestroy(); }

    private EditText field(LinearLayout parent, String hint, int type) {
        EditText view = new EditText(this);
        view.setInputType(type);
        view.setHint(hint);
        parent.addView(view);
        return view;
    }
}
