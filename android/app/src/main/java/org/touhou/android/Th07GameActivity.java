package org.touhou.android;

import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;
import java.io.File;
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
        // SDLActivity has now loaded the engine library. Point it at the
        // shared saves/languages layout before SDL_main starts using paths.
        try {
            nativeSetPaths(
                    new File(getFilesDir(), "games/th07").getAbsolutePath(),
                    GameStorage.saveDirPath(this, "th07").getAbsolutePath(),
                    GameStorage.languageDirPath(this, "th07").getAbsolutePath());
        } catch (UnsatisfiedLinkError ignored) {
            // SDLActivity reports the library failure cleanly.
        }
        goFullscreen();
        attachTouchBoard();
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

    /**
     * Gives the game the whole screen, and with it the whole screen to put the
     * controls on.
     *
     * TH06 has always done this and TH07 never did, which made the two boards sit in
     * different places: with the system bars showing, the board was laid out inside the
     * area they left, so the same fractions of the height put the buttons higher on
     * TH06 than on TH07. The engine wants the pixels for its letterboxed 4:3 picture too.
     *
     * Sent through SDL's own window-style message rather than by setting window flags
     * directly, so SDL's bookkeeping stays right and it keeps re-hiding the bars when the
     * system shows them again.
     */
    private void goFullscreen() {
        try {
            SDLActivity.setWindowStyle(true);
        } catch (RuntimeException ignored) {
            // Cosmetic: the board still works with the bars showing, just lower down.
        }
    }

    /**
     * Puts the on-screen controls over SDL's surface.
     *
     * TH07 has no keyboard on a phone either, so without this it can be reached but not
     * played: its own touch handling exists, but it is invisible -- a finger anywhere
     * drags the player, and nothing on screen says so. TH06 has had the visible board
     * since the port started; this is the same board, so the two games feel alike.
     *
     * SDL3's `SDLActivity` builds a `RelativeLayout` in {@code mLayout} and puts the
     * surface in it, so adding the board to that same layout layers it over the game
     * without taking the surface away.
     */
    private void attachTouchBoard() {
        ViewGroup root = SDLActivity.mLayout;
        if (root == null) return;
        android.content.SharedPreferences prefs =
                getSharedPreferences(TouchPreferences.FILE, android.content.Context.MODE_PRIVATE);
        Th07TouchBoard board = new Th07TouchBoard(this, handedness(),
                TouchPreferences.buttonSize(prefs),
                TouchPreferences.buttonOpacity(prefs),
                TouchPreferences.joystickDeadZone(prefs),
                TouchPreferences.controlMethod(prefs),
                TouchPreferences.arrowPadSide(prefs));
        board.setId(View.generateViewId());
        root.addView(board, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** Which side the buttons go on, from the launcher's settings. Left if unset. */
    private TouchBoard.Handedness handedness() {
        String stored = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
                .getString(TouchPreferences.HANDEDNESS, null);
        return TouchPreferences.INSTANCE.isLeftHanded(stored)
                ? TouchBoard.Handedness.LEFT
                : TouchBoard.Handedness.RIGHT;
    }

    /** Issue #17: GPU / power mode from launcher settings. 0=performance, 1=balanced, 2=power saver. */
    private int gpuMode() {
        android.content.SharedPreferences prefs =
                getSharedPreferences(TouchPreferences.FILE, android.content.Context.MODE_PRIVATE);
        String mode = TouchPreferences.gpuMode(prefs);
        if (TouchPreferences.GPU_MODE_POWER_SAVER.equals(mode)) return 2;
        if (TouchPreferences.GPU_MODE_BALANCED.equals(mode)) return 1;
        return 0;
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
        // A key held when the app goes away would still be held when it comes back:
        // SDL keeps its own keyboard state and never sees the finger lift.
        ViewGroup root = SDLActivity.mLayout;
        if (root != null) {
            for (int i = 0; i < root.getChildCount(); i++) {
                if (root.getChildAt(i) instanceof TouchBoardView) {
                    ((TouchBoardView) root.getChildAt(i)).releaseAll();
                }
            }
        }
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

    /** Implemented in libmain.so; see th07_android_filesystem.cpp. */
    private static native void nativeSetPaths(String dataDir, String saveDir, String overlayDir);

    /**
     * The direction the on-screen stick is asking the player to walk in.
     *
     * TH07's own touch handling would give free movement, but the board has to consume
     * every finger to have buttons at all, so `Touch::FingerDown` never sees one. This
     * carries the stick's direction into `Touch::GetPlayerDelta` instead. Guarded like
     * the audio hook above: a missing library must not break the board, because the
     * arrow keys the board also presses still work.
     */
    static void setNativeTouchVector(float x, float y) {
        if (!nativeInputAvailable) return;
        try {
            nativeSetTouchVector(x, y);
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            nativeInputAvailable = false;
        }
    }

    /** True while TH07's in-game pause or retry menu is active on screen. */
    static boolean isInPauseMenu() {
        if (!nativeInputAvailable) return false;
        try {
            return nativeIsInPauseMenu();
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            nativeInputAvailable = false;
            return false;
        }
    }

    private static boolean nativeInputAvailable = true;

    private static native void nativeSetTouchVector(float x, float y);

    private static native boolean nativeIsInPauseMenu();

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
