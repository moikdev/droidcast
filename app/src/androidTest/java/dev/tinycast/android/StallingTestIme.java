package dev.tinycast.android;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;

/**
 * A plain keyboard that, once told to, ignores the next request to appear. It never edits, reads or commits text.
 * Java, because it runs in the test APK's own process, where the app's Kotlin and AndroidX classes are missing.
 */
public class StallingTestIme extends InputMethodService {
    static final String STALL = "dev.tinycast.android.test.STALL_NEXT_KEYBOARD";
    static final int ARMED = 7;
    private boolean stallNext;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { stallNext = true; setResultCode(ARMED); }
    };
    @SuppressLint("UnspecifiedRegisterReceiverFlag") // The flag does not exist before Android 13.
    @Override public void onCreate() {
        super.onCreate();
        IntentFilter filter = new IntentFilter(STALL);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        else registerReceiver(receiver, filter);
    }
    @Override public void onDestroy() { unregisterReceiver(receiver); super.onDestroy(); }
    @Override public boolean onEvaluateInputViewShown() { return true; }
    @Override public boolean onEvaluateFullscreenMode() { return false; }
    @Override public View onCreateInputView() {
        TextView view = new TextView(this);
        view.setText("Test keyboard");
        view.setTextSize(24);
        view.setTextColor(Color.BLACK);
        view.setGravity(Gravity.CENTER);
        view.setBackgroundColor(Color.LTGRAY);
        view.setHeight((int) (240 * getResources().getDisplayMetrics().density));
        return view;
    }
    @Override public boolean onShowInputRequested(int flags, boolean configChange) {
        if (!stallNext) return true;
        stallNext = false;
        return false;
    }
}
