package dev.tinycast.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.inputmethodservice.InputMethodService;
import android.os.Build;

/** A keyboard that holds words before it commits them, as real ones do. A test says what it types. Each subclass has one language. */
public abstract class ComposingTestIme extends InputMethodService {
    static final String TYPE = "dev.tinycast.android.test.IME_TYPE";
    public static class English extends ComposingTestIme { }
    public static class Japanese extends ComposingTestIme { }

    private final BroadcastReceiver typed = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (getCurrentInputConnection() == null) return;
            if (intent.hasExtra("compose")) getCurrentInputConnection().setComposingText(intent.getStringExtra("compose"), 1);
            else getCurrentInputConnection().commitText(intent.getStringExtra("commit"), 1);
        }
    };
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(typed, new IntentFilter(TYPE), Context.RECEIVER_EXPORTED);
        else registerReceiver(typed, new IntentFilter(TYPE));
    }
    @Override public void onDestroy() { unregisterReceiver(typed); super.onDestroy(); }
    @Override public boolean onEvaluateInputViewShown() { return false; }
    @Override public boolean onEvaluateFullscreenMode() { return false; }
}
