package dev.tinycast.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.view.View;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;

/** Another app to type in, in the test APK's own process. "focus" names the field, "text" fills it and "cursor" places the cursor. */
public class TypingFixtureActivity extends Activity {
    private WebView web;

    private static final String STYLE = "style='font:inherit;width:90%'";
    private static final String PAGE = "<meta name=viewport content='width=device-width'><body style='font:18px sans-serif'>"
        + "<p><input id=web aria-label='Web field' " + STYLE + "></p>"
        + "<p><textarea id=webarea aria-label='Web area' " + STYLE + "></textarea></p>"
        + "<p><input id=webshort maxlength=10 aria-label='Short web field' " + STYLE + "></p>"
        + "<p><input id=webpassword type=password aria-label='Web password' " + STYLE + "></p>"
        + "<p><div id=webrich contenteditable role=textbox aria-label='Web editor' style='border:1px solid gray;min-height:1.5em;width:90%;white-space:pre-wrap'></div></p>";

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String focus = String.valueOf(getIntent().getStringExtra("focus"));
        String text = getIntent().getStringExtra("text") == null ? "" : getIntent().getStringExtra("text").replace('_', ' ');
        int cursor = getIntent().getIntExtra("cursor", text.length());
        String ready = "Typing ready " + getIntent().getIntExtra("run", 0);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(60, 100, 60, 60);
        TextView title = new TextView(this);
        title.setText("Typing fixture");
        title.setTextSize(22);
        column.addView(title);
        if (focus.startsWith("web")) {
            web = new WebView(this);
            web.setBackgroundColor(Color.WHITE);
            web.getSettings().setJavaScriptEnabled(true);
            web.setWebViewClient(new WebViewClient() {
                @Override public void onPageFinished(WebView view, String url) {
                    view.requestFocus();
                    String set = focus.equals("webrich")
                        ? "e.innerHTML='<b>Bold</b>" + text + "';e.focus();getSelection().collapse(e.lastChild," + cursor + ")"
                        : "e.value='" + text + "';e.focus();e.setSelectionRange(" + cursor + "," + cursor + ")";
                    view.evaluateJavascript("var e=document.getElementById('" + focus + "');" + set, done -> title.setText(ready));
                }
            });
            web.loadDataWithBaseURL("https://fixture.invalid/", PAGE, "text/html", "utf-8", null);
            TextView value = new TextView(this);
            value.setContentDescription("Web value");
            column.addView(value);
            column.addView(web, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 900));
            showValue(value, focus);
            setContentView(column);
            return;
        }
        int kind = InputType.TYPE_CLASS_TEXT;
        EditText field = new EditText(this);
        field.setHint("Message");
        switch (focus) {
            case "password": field.setInputType(kind | InputType.TYPE_TEXT_VARIATION_PASSWORD); break;
            case "shown": field.setInputType(kind | InputType.TYPE_TEXT_VARIATION_PASSWORD); field.setTransformationMethod(null); break;
            case "raw": field.setInputType(InputType.TYPE_NULL); break;
            case "short": field.setInputType(kind); field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(10)}); break;
            default: field.setInputType(kind | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        }
        SpannableString start = new SpannableString(text);
        if (focus.equals("bold")) start.setSpan(new StyleSpan(Typeface.BOLD), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        field.setText(start);
        field.setSelection(cursor);
        column.addView(field);
        EditText other = new EditText(this);
        other.setHint("Other field");
        column.addView(other);
        setContentView(column);
        View target = field;
        target.requestFocus();
        title.setText(ready);
    }
    /** What the page itself says is in the field. */
    private void showValue(TextView value, String focus) {
        if (isDestroyed()) return;
        web.evaluateJavascript("(function(){var e=document.getElementById('" + focus + "');return e?(e.value===undefined?e.innerText:e.value):null})()", json -> {
            try { value.setText(new JSONArray("[" + json + "]").optString(0)); } catch (JSONException error) { throw new IllegalStateException(error); }
            value.postDelayed(() -> showValue(value, focus), 100);
        });
    }
    @Override protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
