package org.touhou.android;

import android.content.Intent;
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
        setNativeAudioFocus(focused);
    };

    @Override
    protected void onCreate(Bundle state) {
        // The engine opens msgothic.ttc from its own game directory and has no
        // fallback name, so it cannot start without one. The app's copy is a font
        // the player installed and wins; otherwise the font shipped in the APK is
        // used, so a game never fails for want of a file the app already contains.
        FontStore.INSTANCE.installInto("th07", getFilesDir());
        BundledFont.INSTANCE.installInto("th07", BundledFont.TH07_NAME, getAssets(), getFilesDir());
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
            setNativeAudioFocus(hasAudioFocus);
        }
    }

    @Override
    protected void onPause() {
        hasAudioFocus = false;
        setNativeAudioFocus(false);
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
        reportLaunchFailure();
    }

    /**
     * The engine returns from SDL_AppInit when it cannot start — no th07.dat, no
     * version file, no usable font or GL context — and SDLActivity then finishes
     * this activity. To the player that is "Play just closes", so hand the reason
     * back to the launcher instead of leaving them guessing.
     *
     * Only the engine's fatal path is recorded; music and sound warnings are
     * optional and must never be reported as a failure to start.
     */
    private void reportLaunchFailure() {
        String failure;
        try {
            failure = nativeLastLaunchFailure();
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            return;
        }
        if (failure == null || failure.isEmpty()) return;

        Intent intent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_TITLE, "TH07")
                .putExtra(MainActivity.EXTRA_LAUNCH_FAILURE_REASON,
                        "The engine could not start. It reported: " + failure);
        startActivity(intent);
    }

    /** Implemented in libmain.so; see th07_android_failure.cpp. */
    private static native String nativeLastLaunchFailure();

    /**
     * Audio focus is a courtesy, never a launch requirement: when the native
     * libraries fail to load this must not throw UnsatisfiedLinkError and
     * mask SDLActivity's own failure reporting.
     */
    private static void setNativeAudioFocus(boolean focused) {
        if (!nativeAudioAvailable) return;
        try {
            nativeSetAudioFocus(focused);
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            nativeAudioAvailable = false;
        }
    }

    private static boolean nativeAudioAvailable = true;

    private static native void nativeSetAudioFocus(boolean focused);
}
