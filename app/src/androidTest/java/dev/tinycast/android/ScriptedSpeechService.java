package dev.tinycast.android;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * A fake recognizer in the test APK, reached through Android's real SpeechRecognizer. It never opens the
 * microphone: the requested language picks a fixed script, so its text proves delivery, not recognition.
 * Java, because the test APK's own process has no Kotlin runtime.
 */
public class ScriptedSpeechService extends RecognitionService {
    static final String COMPONENT = "dev.tinycast.android.test/dev.tinycast.android.ScriptedSpeechService";
    static final String UNTIL_STOPPED = "en-US";
    static final String PAUSES = "en-GB";
    static final String FAILS = "fr-FR";
    static final String HEARS_NOTHING = "de-DE";
    private static final String WORDS = "book a table for two on friday";
    private static final float[] LEVELS = {1f, 6f, 9f, 4f, 7f, 2f};

    private interface Step { void run() throws RemoteException; }
    private final Handler handler = new Handler(Looper.getMainLooper());

    private void after(long delay, Step step) {
        handler.postDelayed(() -> { try { step.run(); } catch (RemoteException ignored) { } }, delay);
    }

    @Override protected void onStartListening(Intent intent, Callback callback) {
        handler.removeCallbacksAndMessages(null);
        String language = String.valueOf(intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        after(0, () -> callback.readyForSpeech(new Bundle()));
        if (language.equals(HEARS_NOTHING)) { after(500, () -> callback.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)); return; }
        for (int i = 0; i < 600; i++) { float level = LEVELS[i % LEVELS.length]; after(80L * i, () -> callback.rmsChanged(level)); }
        String[] words = WORDS.split(" ");
        for (int i = 1; i <= words.length; i++) {
            String heard = String.join(" ", Arrays.copyOf(words, i));
            after(200L * i, () -> callback.partialResults(results(heard)));
        }
        if (language.equals(PAUSES)) after(2000, () -> { handler.removeCallbacksAndMessages(null); callback.endOfSpeech(); callback.results(results(WORDS)); });
        if (language.equals(FAILS)) after(2000, () -> { handler.removeCallbacksAndMessages(null); callback.error(SpeechRecognizer.ERROR_NETWORK); });
    }

    @Override protected void onStopListening(Callback callback) {
        handler.removeCallbacksAndMessages(null);
        after(0, () -> callback.results(results(WORDS)));
    }

    @Override protected void onCancel(Callback callback) {
        handler.removeCallbacksAndMessages(null);
        after(200, () -> callback.results(results("words after cancel")));
    }

    private static Bundle results(String words) {
        Bundle bundle = new Bundle();
        bundle.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, new ArrayList<>(Arrays.asList(words)));
        return bundle;
    }
}
