package org.touhou.android;

import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Bundle;
import org.libsdl.app.SDLActivity;

/** SDL3 activity delegates the render/event loop to native code and brokers Android audio focus. */
public final class Th07GameActivity extends SDLActivity {
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private boolean hasAudioFocus;

    private final AudioManager.OnAudioFocusChangeListener audioFocusListener = change -> {
        boolean focused = change == AudioManager.AUDIOFOCUS_GAIN;
        hasAudioFocus = focused;
        nativeSetAudioFocus(focused);
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (audioManager != null && audioFocusRequest != null) {
            hasAudioFocus = audioManager.requestAudioFocus(audioFocusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            nativeSetAudioFocus(hasAudioFocus);
        }
    }

    @Override
    protected void onPause() {
        hasAudioFocus = false;
        nativeSetAudioFocus(false);
        if (audioManager != null && audioFocusRequest != null) audioManager.abandonAudioFocusRequest(audioFocusRequest);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (hasAudioFocus && audioManager != null && audioFocusRequest != null) {
            audioManager.abandonAudioFocusRequest(audioFocusRequest);
        }
        hasAudioFocus = false;
        super.onDestroy();
    }

    private static native void nativeSetAudioFocus(boolean focused);
}
