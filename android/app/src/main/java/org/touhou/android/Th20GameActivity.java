package org.touhou.android;

import android.content.pm.ActivityInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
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
 * Isolated SDL2 host Activity for Touhou 20: Fossilized Wonders (`:th20`).
 */
public final class Th20GameActivity extends SDLActivity {
    private static final String TAG = "Th20GameActivity";
    private Th20TouchBoard touchBoard;
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private final AudioManager.OnAudioFocusChangeListener audioFocusListener =
            focusChange -> {
                boolean focused =
                        focusChange == AudioManager.AUDIOFOCUS_GAIN
                                || focusChange == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                                || focusChange == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK;
                try {
                    nativeSetAudioFocus(focused);
                } catch (UnsatisfiedLinkError e) {
                    Log.e(TAG, "nativeSetAudioFocus failed", e);
                }
            };

    private static native void nativeSetPaths(String dataDir, String saveDir, String overlayDir);
    private static native void nativeSetAudioFocus(boolean focused);
    private static native void nativeSetTouchVector(float x, float y);
    /** Issue #23: GPU-aware render density (1x or 2x). */
    private static native void nativeSetRenderDensity(int density);

    static void setNativeTouchVector(float x, float y) {
        nativeSetTouchVector(x, y);
    }

    /** Issue #23: Apply render density from GPU mode. */
    static void setNativeRenderDensity(int density) {
        try {
            nativeSetRenderDensity(density);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeSetRenderDensity failed", e);
        }
    }

    @Override
    protected String[] getLibraries() {
        return new String[] {"SDL2", "th20"};
    }

    @Override
    protected String getMainSharedObject() {
        return getContext().getApplicationInfo().nativeLibraryDir + "/libth20.so";
    }

    @Override
    protected void onCreate(Bundle state) {
        File dataDir = new File(getFilesDir(), Th20LaunchConfig.DATA_RELATIVE_DIR);
        File saveDir = GameStorage.saveDirPath(this, "th20");
        File overlayDir = GameStorage.languageDirPath(this, "th20");

        FontStore.INSTANCE.installInto("th20", getFilesDir());
        BundledFont.INSTANCE.installInto("th20", BundledFont.TH20_NAME, getAssets(), getFilesDir());
        if (!saveDir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            saveDir.mkdirs();
        }

        try {
            System.loadLibrary("SDL2");
            System.loadLibrary("th20");
            nativeSetPaths(dataDir.getAbsolutePath(), saveDir.getAbsolutePath(), overlayDir.getAbsolutePath());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Failed to load TH20 native libraries", e);
        }
        // Issue #23: default installs must render at 1x - Mali-G615 stuttered
        // at 2x, which starved the game-thread audio pump. 2x is opt-in: only
        // an explicit Performance choice (gpu_mode pref present) applies it.
        android.content.SharedPreferences prefs =
                getSharedPreferences(TouchPreferences.FILE, android.content.Context.MODE_PRIVATE);
        boolean explicitPerformance =
                prefs.contains(TouchPreferences.GPU_MODE) && gpuMode() == 0;
        int density = explicitPerformance ? 2 : 1;
        Log.i(TAG, "render density=" + density + " (explicitPerformance=" + explicitPerformance + ")");
        setNativeRenderDensity(density);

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
        applyImmersiveFullscreen();

        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        requestAudioFocus();
        attachTouchBoard();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveFullscreen();
        requestAudioFocus();
    }

    @Override
    protected void onPause() {
        if (touchBoard != null) {
            touchBoard.releaseAll();
        }
        abandonAudioFocus();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveFullscreen();
        } else if (touchBoard != null) {
            touchBoard.releaseAll();
        }
    }

    @Override
    protected void onDestroy() {
        abandonAudioFocus();
        super.onDestroy();
    }

    private void attachTouchBoard() {
        ViewGroup root = SDLActivity.mLayout;
        if (root == null) return;
        android.content.SharedPreferences prefs =
                getSharedPreferences(TouchPreferences.FILE, android.content.Context.MODE_PRIVATE);
        touchBoard = new Th20TouchBoard(this, readHandedness(),
                TouchPreferences.buttonSize(prefs),
                TouchPreferences.buttonOpacity(prefs),
                TouchPreferences.joystickDeadZone(prefs),
                TouchPreferences.controlMethod(prefs),
                TouchPreferences.arrowPadSide(prefs));
        touchBoard.setId(View.generateViewId());
        root.addView(
                touchBoard,
                new RelativeLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private TouchBoard.Handedness readHandedness() {
        String stored =
                getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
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

    private void requestAudioFocus() {
        if (audioManager == null) return;
        int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (audioFocusRequest == null) {
                AudioAttributes attrs =
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_GAME)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build();
                audioFocusRequest =
                        new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                                .setAudioAttributes(attrs)
                                .setOnAudioFocusChangeListener(audioFocusListener)
                                .build();
            }
            result = audioManager.requestAudioFocus(audioFocusRequest);
        } else {
            result =
                    audioManager.requestAudioFocus(
                            audioFocusListener,
                            AudioManager.STREAM_MUSIC,
                            AudioManager.AUDIOFOCUS_GAIN);
        }
        try {
            nativeSetAudioFocus(result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeSetAudioFocus failed", e);
        }
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (audioFocusRequest != null) {
                audioManager.abandonAudioFocusRequest(audioFocusRequest);
            }
        } else {
            audioManager.abandonAudioFocus(audioFocusListener);
        }
        try {
            nativeSetAudioFocus(false);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "nativeSetAudioFocus failed", e);
        }
    }

    @SuppressWarnings("deprecation")
    private void applyImmersiveFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(
                        WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }
}
