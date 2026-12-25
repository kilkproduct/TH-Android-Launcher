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
 * Isolated SDL3 game host for Touhou 14: Double Dealing Character (v1.00b) (`libth14.so`).
 *
 * Runs in `:th14` so SDL3/SDL3_ttf static state and native engine state never collide
 * with `:th09`, `:th13`, `:th16`, or the SDL2 games (`:th06`–`:th12`).
 */
public class Th14GameActivity extends SDLActivity {
    private Th14TouchBoard touchBoard;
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

    private static native void nativeSetPaths(String dataDir, String saveDir, String overlayDir);
    private static native void nativeSetAudioFocus(boolean focused);
    private static native void nativeSetTouchVector(float x, float y);
    private static native boolean nativeIsInPauseMenu();
    private static native boolean nativeIsInGameplay();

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
        return new String[] {"SDL3", "SDL3_ttf", "th14"};
    }

    @Override
    protected String getMainSharedObject() {
        return getContext().getApplicationInfo().nativeLibraryDir + "/libth14.so";
    }

    @Override
    protected String getMainFunction() {
        return "SDL_main";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        File dataDir = new File(getFilesDir(), Th14LaunchConfig.DATA_RELATIVE_DIR);
        File saveDir = GameStorage.saveDirPath(this, "th14");
        File overlayDir = GameStorage.languageDirPath(this, "th14");
        FontStore.INSTANCE.installInto("th14", getFilesDir());
        BundledFont.INSTANCE.installInto("th14", BundledFont.TH14_NAME, getAssets(), getFilesDir());
        Th09Cp932Table.INSTANCE.ensureGenerated(dataDir);
        if (!saveDir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            saveDir.mkdirs();
        }
        try {
            System.loadLibrary("SDL3");
            System.loadLibrary("SDL3_ttf");
            System.loadLibrary("th14");
            nativeSetPaths(dataDir.getAbsolutePath(), saveDir.getAbsolutePath(), overlayDir.getAbsolutePath());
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

    /**
     * SDLActivity finishes this activity when the engine's main() returns, which is what
     * quitting from the title now does. The process that hosted the run still holds the
     * engine's static state, and SDLActivity will not start a second run in such a process:
     * it ends the next activity that tries. So end the process together with the run that
     * ended, and let the next launch start clean.
     */
    @Override
    public void finish() {
        super.finish();
        if (!mSDLMainFinished) {
            return;
        }
        new android.os.Handler(getMainLooper())
                .postDelayed(
                        () -> android.os.Process.killProcess(android.os.Process.myPid()), 300);
    }

    private void attachTouchBoard() {
        ViewGroup root = SDLActivity.mLayout;
        if (root == null) return;
        android.content.SharedPreferences prefs =
                getSharedPreferences(TouchPreferences.FILE, android.content.Context.MODE_PRIVATE);
        touchBoard = new Th14TouchBoard(this, readHandedness(),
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
