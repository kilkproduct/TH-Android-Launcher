package org.touhou.android;

import android.content.pm.ActivityInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.RelativeLayout;
import java.io.File;
import org.libsdl.app.sdl2.SDLActivity;

/**
 * Isolated SDL2 host Activity for Touhou 10: Mountain of Faith (`:th10`).
 *
 * Runs in its own Android process so `libth10.so` links directly against the shared
 * `libSDL2.so` (`org.libsdl.app.sdl2`) without symbol or global-state conflicts with
 * TH06 (`libth06main.so`), TH07, TH08, or TH09, and prevents duplicate engine instances.
 */
public final class Th10GameActivity extends SDLActivity {
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private boolean hasAudioFocus;

    private final AudioManager.OnAudioFocusChangeListener audioFocusListener = change -> {
        boolean focused = change == AudioManager.AUDIOFOCUS_GAIN;
        hasAudioFocus = focused;
        setNativeAudioFocus(focused);
    };

    @Override
    protected String[] getLibraries() {
        return new String[]{"SDL2", "th10"};
    }

    @Override
    protected String getMainSharedObject() {
        return getContext().getApplicationInfo().nativeLibraryDir + "/libth10.so";
    }

    @Override
    protected void onCreate(Bundle state) {
        File dataDir = new File(getFilesDir(), Th10LaunchConfig.DATA_RELATIVE_DIR);
        File saveDir = GameStorage.saveDirPath(this, "th10");
        File overlayDir = GameStorage.languageDirPath(this, "th10");

        // User-supplied msgothic.ttc takes priority; otherwise install bundled M PLUS 1p.
        FontStore.INSTANCE.installInto("th10", getFilesDir());
        BundledFont.INSTANCE.installInto("th10", BundledFont.TH10_NAME, getAssets(), getFilesDir());
        if (!saveDir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            saveDir.mkdirs();
        }

        // Load libth10.so early so nativeSetPaths configures private data/save roots
        // before SDLActivity spawns the SDLMain thread.
        try {
            System.loadLibrary("SDL2");
            System.loadLibrary("th10");
            nativeSetPaths(dataDir.getAbsolutePath(), saveDir.getAbsolutePath(), overlayDir.getAbsolutePath());
        } catch (UnsatisfiedLinkError ignored) {
            // SDLActivity reports missing native libraries cleanly.
        }

        super.onCreate(state);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        Window window = getWindow();
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(lp);
            }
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

    @Override
    public void setOrientationBis(int w, int h, boolean resizable, String hint) {
        // Keep sensor landscape regardless of SDL window flags/hints.
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    private void goFullscreen() {
        try {
            SDLActivity.setWindowStyle(true);
        } catch (RuntimeException ignored) {
        }
        Window window = getWindow();
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            @SuppressWarnings("deprecation")
            int flags = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN;
            //noinspection deprecation
            window.getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void attachTouchBoard() {
        ViewGroup root = SDLActivity.mLayout;
        if (root == null) return;
        android.content.SharedPreferences prefs =
                getSharedPreferences(TouchPreferences.FILE, android.content.Context.MODE_PRIVATE);
        Th10TouchBoard board = new Th10TouchBoard(this, handedness(),
                TouchPreferences.buttonSize(prefs),
                TouchPreferences.buttonOpacity(prefs),
                TouchPreferences.joystickDeadZone(prefs),
                TouchPreferences.controlMethod(prefs),
                TouchPreferences.arrowPadSide(prefs));
        board.setId(View.generateViewId());
        root.addView(board, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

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
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        goFullscreen();
        if (audioManager != null && audioFocusRequest != null) {
            hasAudioFocus = audioManager.requestAudioFocus(audioFocusRequest)
                    == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            setNativeAudioFocus(hasAudioFocus);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            goFullscreen();
        }
    }

    @Override
    protected void onPause() {
        ViewGroup root = SDLActivity.mLayout;
        if (root != null) {
            for (int i = 0; i < root.getChildCount(); i++) {
                if (root.getChildAt(i) instanceof TouchBoardView) {
                    ((TouchBoardView) root.getChildAt(i)).releaseAll();
                }
            }
        }
        setNativeTouchVector(0f, 0f);
        hasAudioFocus = false;
        setNativeAudioFocus(false);
        if (audioManager != null && audioFocusRequest != null) {
            audioManager.abandonAudioFocusRequest(audioFocusRequest);
        }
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

    static void setNativeAudioFocus(boolean focused) {
        try {
            nativeSetAudioFocus(focused);
        } catch (UnsatisfiedLinkError ignored) {
        }
    }

    static void setNativeTouchVector(float x, float y) {
        try {
            nativeSetTouchVector(x, y);
        } catch (UnsatisfiedLinkError ignored) {
        }
    }

    static boolean isInPauseMenu() {
        try {
            return nativeIsInPauseMenu();
        } catch (UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    static boolean isInGameplay() {
        try {
            return nativeIsInGameplay();
        } catch (UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    private static native void nativeSetPaths(String dataDir, String saveDir, String overlayDir);
    private static native void nativeSetAudioFocus(boolean focused);
    private static native void nativeSetTouchVector(float x, float y);
    private static native boolean nativeIsInPauseMenu();
    private static native boolean nativeIsInGameplay();
}
