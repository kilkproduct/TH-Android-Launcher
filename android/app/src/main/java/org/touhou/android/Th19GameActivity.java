package org.touhou.android;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.RelativeLayout;
import java.io.File;
import org.libsdl.app.SDLActivity;

/**
 * Isolated SDL3 game host for Touhou 19: Unfinished Dream of All Living Ghost (`libth19.so`).
 *
 * Runs in `:th19` so SDL3 and native engine state never collide with other titles.
 */
public class Th19GameActivity extends SDLActivity {
    private Th19TouchBoard touchBoard;
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private final AudioManager.OnAudioFocusChangeListener audioFocusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int focusChange) {
                    boolean focused =
                            focusChange == AudioManager.AUDIOFOCUS_GAIN
                                    || focusChange == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                                    || focusChange == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK;
                    try {
                        nativeSetAudioFocus(focused);
                    } catch (UnsatisfiedLinkError ignored) {
                    }
                }
            };

    private static native void nativeSetPaths(String dataDir, String saveDir);
    private static native void nativeSetAudioFocus(boolean focused);
    private static native void nativeSetTouchVector(float x, float y);
    private static native boolean nativeIsInPauseMenu();
    private static native boolean nativeIsInGameplay();
    /** Issue #17/#18: apply GPU / power mode to the native engine. */
    private static native void nativeSetGpuMode(int mode);
    /** Issue #18: request a fixed render resolution compatible with Mali GPUs. */
    private static native void nativeSetRenderResolution(int width, int height);

    /** Extra key for GPU mode passed from the launcher. */
    static final String EXTRA_GPU_MODE = "gpu_mode";

    static void setNativeTouchVector(float x, float y) {
        nativeSetTouchVector(x, y);
    }

    static boolean isInPauseMenu() {
        return nativeIsInPauseMenu();
    }

    static boolean isInGameplay() {
        return nativeIsInGameplay();
    }

    @Override
    protected String[] getLibraries() {
        return new String[] {"SDL3", "th19"};
    }

    @Override
    protected String getMainSharedObject() {
        return getContext().getApplicationInfo().nativeLibraryDir + "/libth19.so";
    }

    @Override
    protected String getMainFunction() {
        return "SDL_main";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        File dataDir = new File(getFilesDir(), Th19LaunchConfig.DATA_RELATIVE_DIR);
        File saveDir = new File(getFilesDir(), Th19LaunchConfig.SAVE_RELATIVE_DIR);
        FontStore.INSTANCE.installInto("th19", getFilesDir());
        BundledFont.INSTANCE.installInto("th19", BundledFont.TH19_NAME, getAssets(), getFilesDir());
        if (!saveDir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            saveDir.mkdirs();
        }
        try {
            System.loadLibrary("SDL3");
            System.loadLibrary("th19");
            nativeSetPaths(dataDir.getAbsolutePath(), saveDir.getAbsolutePath());
            // Issue #17/#18: apply GPU mode and a Mali-friendly render resolution.
            String gpuModeStr = getIntent().getStringExtra(EXTRA_GPU_MODE);
            int gpuMode;
            if (TouchPreferences.GPU_MODE_POWER_SAVER.equals(gpuModeStr)) {
                gpuMode = 2;
            } else if (TouchPreferences.GPU_MODE_BALANCED.equals(gpuModeStr)) {
                gpuMode = 1;
            } else {
                gpuMode = 0;
            }
            nativeSetGpuMode(gpuMode);
            // Mali G615 MC2 renders reliably at 960x720 (4:3, matching the games' native aspect ratio).
            nativeSetRenderResolution(960, 720);
        } catch (UnsatisfiedLinkError ignored) {
        }

        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        applyImmersiveFullscreen();

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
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
        float buttonSize = Float.parseFloat(
                prefs.getString(TouchPreferences.BUTTON_SIZE, TouchPreferences.BUTTON_SIZE_DEFAULT));
        float buttonOpacity = Float.parseFloat(
                prefs.getString(TouchPreferences.BUTTON_OPACITY, TouchPreferences.BUTTON_OPACITY_DEFAULT));
        float joystickDeadZone = Float.parseFloat(
                prefs.getString(TouchPreferences.JOYSTICK_DEAD_ZONE, TouchPreferences.JOYSTICK_DEAD_ZONE_DEFAULT));
        touchBoard = new Th19TouchBoard(this, readHandedness(), buttonSize, buttonOpacity, joystickDeadZone);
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

    private void requestAudioFocus() {
        if (audioManager == null) return;
        int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (audioFocusRequest == null) {
                AudioAttributes attrs =
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_GAME)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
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
        } catch (UnsatisfiedLinkError ignored) {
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
        } catch (UnsatisfiedLinkError ignored) {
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
