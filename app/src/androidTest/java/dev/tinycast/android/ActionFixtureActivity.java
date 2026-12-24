package dev.tinycast.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.Switch;
import android.widget.TextView;

/** Another app for menu search to read, in the test APK's own process. Broadcasts change it while it is covered. */
public class ActionFixtureActivity extends Activity {
    static final String CHANGE = "dev.tinycast.android.test.CHANGE_ACTIONS";
    private TextView last, invoice;
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            switch (String.valueOf(intent.getStringExtra("to"))) {
                case "swap": invoice.setText("Payroll 99"); break;
                case "recreate":
                    new android.app.AlertDialog.Builder(ActionFixtureActivity.this)
                        .setTitle("Another window").setMessage("Changed").setPositiveButton("OK", null).show();
                    break;
                case "close": finish(); break;
                case "hang": last.post(() -> { try { Thread.sleep(6000); } catch (InterruptedException ignored) { } }); break;
            }
        }
    };

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(changes, new IntentFilter(CHANGE), Context.RECEIVER_EXPORTED);
        else registerReceiver(changes, new IntentFilter(CHANGE));
        if ("empty".equals(getIntent().getStringExtra("screen"))) {
            View canvas = new View(this);
            canvas.setBackgroundColor(0xFF335577);
            setContentView(canvas);
            return;
        }
        if (String.valueOf(getIntent().getStringExtra("screen")).startsWith("huge")) {
            setContentView(new HugeView(this, "huge-button".equals(getIntent().getStringExtra("screen"))));
            return;
        }
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(60, 120, 60, 60);
        last = text(column, "Last: none");
        invoice = text(column, "Invoice 12");
        button(column, "Delete", view -> last.setText("Last: Delete " + invoice.getText()));
        text(column, "Contract 7");
        button(column, "Delete", view -> last.setText("Last: Delete Contract 7"));
        TextView message = text(column, "Message from Ann");
        message.setOnLongClickListener(view -> { last.setText("Last: held message"); return true; });
        message.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(0x7f0b0001, "Mark as done"));
            }
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action != 0x7f0b0001) return super.performAccessibilityAction(host, action, args);
                last.setText("Last: marked as done");
                return true;
            }
        });
        Switch alerts = new Switch(this);
        alerts.setText("Alerts");
        column.addView(alerts);
        field(column, "typed-by-user", InputType.TYPE_CLASS_TEXT);
        field(column, "hunter2-password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        button(column, "More", view -> {
            PopupMenu menu = new PopupMenu(this, view);
            menu.getMenu().add("Share copy");
            menu.setOnMenuItemClickListener(item -> { last.setText("Last: " + item.getTitle()); return true; });
            menu.show();
        });
        setContentView(column);
    }

    /** Reports more elements than can be read in a second. Only the first can be a button. */
    private static final class HugeView extends View {
        private final boolean button;
        HugeView(Context context, boolean button) { super(context); this.button = button; }
        @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() {
            return new AccessibilityNodeProvider() {
                @Override public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
                    AccessibilityNodeInfo info;
                    if (id == HOST_VIEW_ID) {
                        info = AccessibilityNodeInfo.obtain(HugeView.this);
                        onInitializeAccessibilityNodeInfo(info);
                        for (int i = 0; i < 3000; i++) info.addChild(HugeView.this, i);
                        return info;
                    }
                    android.os.SystemClock.sleep(2);
                    info = AccessibilityNodeInfo.obtain(HugeView.this, id);
                    info.setParent(HugeView.this);
                    info.setPackageName(getContext().getPackageName());
                    info.setClassName(View.class.getName());
                    info.setBoundsInScreen(new android.graphics.Rect(0, 200, 200, 400));
                    info.setVisibleToUser(true);
                    info.setEnabled(true);
                    if (button && id == 0) { info.setText("Refresh"); info.setClickable(true); info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK); }
                    return info;
                }
            };
        }
    }

    @Override protected void onDestroy() { unregisterReceiver(changes); super.onDestroy(); }

    private TextView text(LinearLayout parent, String value) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(18);
        parent.addView(view);
        return view;
    }
    private void button(LinearLayout parent, String label, View.OnClickListener click) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setOnClickListener(click);
        parent.addView(view);
    }
    private void field(LinearLayout parent, String value, int type) {
        EditText view = new EditText(this);
        view.setInputType(type);
        view.setText(value);
        parent.addView(view);
    }
}
