package dev.tinycast.android;

import android.app.Activity;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.widget.TextView;

/** Another app that plays quietly, in the test APK's own process. Its session says which media keys really reached it. */
public class AudioFixtureActivity extends Activity {
    private static final int RATE = 16000;
    private TextView text;
    private MediaSession session;
    private AudioTrack player;
    private int track = 1;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        text = new TextView(this);
        text.setTextSize(24);
        text.setPadding(60, 160, 60, 60);
        setContentView(text);
        play();
    }

    private void play() {
        short[] tone = new short[RATE];
        for (int i = 0; i < tone.length; i++) tone[i] = (short) (300 * Math.sin(i * 2 * Math.PI * 220 / RATE));
        player = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(tone.length * 2).build();
        player.write(tone, 0, tone.length);
        player.setLoopPoints(0, tone.length, -1);
        session = new MediaSession(this, "Audio fixture");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { playing(true); }
            @Override public void onPause() { playing(false); }
            @Override public void onSkipToNext() { track++; playing(true); }
            @Override public void onSkipToPrevious() { track--; playing(true); }
        });
        session.setActive(true);
        playing(true);
    }

    private void playing(boolean on) {
        if (on) player.play(); else player.pause();
        session.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(on ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, 0, 1).build());
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Track " + track).build());
        text.setText("Track " + track + (on ? " playing" : " paused"));
    }

    @Override protected void onDestroy() {
        session.release();
        player.release();
        super.onDestroy();
    }
}
