package org.touhou.android;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import org.libsdl.app.SDLActivity;

/**
 * Isolated SDL3 host Activity for Touhou 9: Phantasmagoria of Flower View (`:th09`).
 *
 * Runs in its own Android process so `libth09.so` links directly against the shared
 * `libSDL3.so` and `libSDL3_ttf.so` libraries without symbol or global-state conflicts
 * with TH07 (`libmain.so`).
 */
public final class Th09GameActivity extends SDLActivity {
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private boolean hasAudioFocus;
    private Th09NetplayClient netplayClient;

    private final AudioManager.OnAudioFocusChangeListener audioFocusListener = change -> {
        boolean focused = change == AudioManager.AUDIOFOCUS_GAIN;
        hasAudioFocus = focused;
        setNativeAudioFocus(focused);
    };

    @Override
    protected String[] getLibraries() {
        return new String[]{"SDL3", "SDL3_ttf", "th09"};
    }

    @Override
    protected String getMainSharedObject() {
        return getContext().getApplicationInfo().nativeLibraryDir + "/libth09.so";
    }

    @Override
    protected void onCreate(Bundle state) {
        File dataDir = new File(getFilesDir(), Th09LaunchConfig.DATA_RELATIVE_DIR);
        File saveDir = GameStorage.saveDirPath(this, "th09");
        File overlayDir = GameStorage.languageDirPath(this, "th09");
        // Ensure font and deterministic CP932 table exist before SDL_main boots.
        FontStore.INSTANCE.installInto("th09", getFilesDir());
        BundledFont.INSTANCE.installInto("th09", BundledFont.TH09_NAME, getAssets(), getFilesDir());
        Th09Cp932Table.INSTANCE.ensureGenerated(dataDir);
        if (!saveDir.isDirectory()) {
            //noinspection ResultOfMethodCallIgnored
            saveDir.mkdirs();
        }

        // Load libth09.so early so nativeSetPaths registers paths and JNI callbacks
        // before SDLActivity spawns the SDLMain thread.
        try {
            System.loadLibrary("SDL3");
            System.loadLibrary("SDL3_ttf");
            System.loadLibrary("th09");
            nativeSetPaths(dataDir.getAbsolutePath(), saveDir.getAbsolutePath(), overlayDir.getAbsolutePath());
        } catch (UnsatisfiedLinkError ignored) {
            // SDLActivity will report the library failure cleanly.
        }

        netplayClient = new Th09NetplayClient(new Th09NetplayClient.Listener() {
            @Override
            public void onStatus(String status) {
                runOnUiThread(() -> Toast.makeText(Th09GameActivity.this, status, Toast.LENGTH_LONG).show());
            }

            @Override
            public void onRoomAssigned(String code, int side) {
                runOnUiThread(() -> {
                    String role = side == 0 ? "1P Left" : "2P Right";
                    new AlertDialog.Builder(Th09GameActivity.this)
                            .setTitle("TH09 Netplay Room Ready")
                            .setMessage("Room code: " + code + "\nRole: " + role
                                    + "\n\nShare this 12-character code with your opponent on the same relay server.")
                            .setPositiveButton("Wait for Opponent", null)
                            .setNegativeButton("Cancel Room", (d, w) -> {
                                if (netplayClient != null) netplayClient.disconnect(true);
                                setNativePausedForNetplay(false);
                            })
                            .show();
                });
            }

            @Override
            public void onPrepare(int seed, int side, int unlocked, int difficulty, int focus) {
                try {
                    nativeNetworkBegin(seed, side, unlocked, difficulty, focus);
                } catch (UnsatisfiedLinkError ignored) {
                }
            }

            @Override
            public void onStart(int side) {
                setNativePausedForNetplay(false);
            }

            @Override
            public void onRemoteInput(int frame, int keys, int moving, float x, float y) {
                try {
                    nativeNetworkReceive(frame, keys, moving, x, y);
                } catch (UnsatisfiedLinkError ignored) {
                }
            }

            @Override
            public void onClosed() {
                try {
                    nativeNetworkEnd();
                } catch (UnsatisfiedLinkError ignored) {
                }
                setNativePausedForNetplay(false);
            }
        });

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
        // Always stay in sensor landscape regardless of SDL window flags/hints.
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
        Th09TouchBoard board = new Th09TouchBoard(this, handedness(),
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
            hasAudioFocus = audioManager.requestAudioFocus(audioFocusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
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
        hasAudioFocus = false;
        setNativeAudioFocus(false);
        if (audioManager != null && audioFocusRequest != null) {
            audioManager.abandonAudioFocusRequest(audioFocusRequest);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (netplayClient != null) {
            netplayClient.shutdown();
            netplayClient = null;
        }
        if (hasAudioFocus && audioManager != null && audioFocusRequest != null) {
            audioManager.abandonAudioFocusRequest(audioFocusRequest);
        }
        hasAudioFocus = false;
        super.onDestroy();
    }

    /** Called by `libth09.so` when the player selects Netplay inside TH09's Versus menu. */
    @SuppressWarnings("unused")
    public void onNativeNetworkRequest() {
        runOnUiThread(this::showNetplayDialog);
    }

    /** Called by `libth09.so` on every lockstep input frame while a netplay session is active. */
    @SuppressWarnings("unused")
    public void onNativeNetworkSend(int frame, int keys, int moving, float x, float y) {
        if (netplayClient != null) {
            netplayClient.sendInput(frame, keys, moving, x, y);
        }
    }

    /** Called by `libth09.so` when a netplay match concludes cleanly. */
    @SuppressWarnings("unused")
    public void onNativeNetworkResult() {
        if (netplayClient != null) {
            netplayClient.sendResult();
        }
    }

    /** Called by `libth09.so` every 120 lockstep frames with an FNV-1a simulation state hash. */
    @SuppressWarnings("unused")
    public void onNativeNetworkHash(int frame, long hashUnsigned) {
        if (netplayClient != null) {
            netplayClient.sendHash(frame, hashUnsigned);
        }
    }

    private void showNetplayDialog() {
        SharedPreferences prefs = getSharedPreferences(Th09LaunchConfig.NETPLAY_PREFS_FILE, MODE_PRIVATE);
        String savedUrl = prefs.getString(Th09LaunchConfig.KEY_RELAY_URL, "");
        String savedBuild = prefs.getString(Th09LaunchConfig.KEY_BUILD_ID, Th09LaunchConfig.DEFAULT_BUILD_ID);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, pad, pad, pad / 2);

        TextView hint = new TextView(this);
        hint.setText("Connect to a Ritosa2333/th09 /netplay WebSocket relay server. Leave Room Code empty to create a new room.");
        container.addView(hint);

        EditText urlInput = new EditText(this);
        urlInput.setHint("Relay URL (e.g. wss://example.com/netplay)");
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setText(savedUrl);
        container.addView(urlInput);

        EditText codeInput = new EditText(this);
        codeInput.setHint("Room code to join (12 hex chars, optional)");
        codeInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        container.addView(codeInput);

        setNativePausedForNetplay(true);
        new AlertDialog.Builder(this)
                .setTitle("TH09 Online Versus (Relay Netplay)")
                .setView(container)
                .setPositiveButton("Connect", (dialog, which) -> {
                    String relayUrl = urlInput.getText().toString().trim();
                    String code = codeInput.getText().toString().trim();
                    prefs.edit().putString(Th09LaunchConfig.KEY_RELAY_URL, relayUrl).apply();
                    int[] info = safeNetworkInfo();
                    if (netplayClient != null) {
                        netplayClient.connect(relayUrl, code, savedBuild, info[0], info[1], info[2]);
                    }
                })
                .setNegativeButton("Cancel", (dialog, which) -> setNativePausedForNetplay(false))
                .setOnCancelListener(dialog -> setNativePausedForNetplay(false))
                .show();
    }

    private int[] safeNetworkInfo() {
        try {
            int[] info = nativeNetworkInfo();
            if (info != null && info.length >= 6) return info;
        } catch (UnsatisfiedLinkError ignored) {
        }
        return new int[]{31, 1, 0, 0, 0, 0};
    }

    static void setNativeTouchVector(float x, float y) {
        if (!nativeAvailable) return;
        try {
            nativeSetTouchVector(x, y);
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            nativeAvailable = false;
        }
    }

    static boolean isInPauseMenu() {
        if (!nativeAvailable) return false;
        try {
            return nativeIsInPauseMenu();
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            nativeAvailable = false;
            return false;
        }
    }

    static boolean isInGameplay() {
        if (!nativeAvailable) return false;
        try {
            return nativeIsInGameplay();
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            nativeAvailable = false;
            return false;
        }
    }

    private static void setNativeAudioFocus(boolean focused) {
        if (!nativeAvailable) return;
        try {
            nativeSetAudioFocus(focused);
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            nativeAvailable = false;
        }
    }

    private static void setNativePausedForNetplay(boolean paused) {
        if (!nativeAvailable) return;
        try {
            nativeSetPausedForNetplay(paused);
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            nativeAvailable = false;
        }
    }

    private static boolean nativeAvailable = true;

    private native void nativeSetPaths(String dataDir, String saveDir, String overlayDir);
    private static native void nativeSetAudioFocus(boolean focused);
    private static native void nativeSetTouchVector(float x, float y);
    private static native boolean nativeIsInPauseMenu();
    private static native boolean nativeIsInGameplay();
    private static native void nativeSetPausedForNetplay(boolean paused);
    private static native void nativeNetworkBegin(int seed, int side, int unlocked, int difficulty, int focus);
    private static native void nativeNetworkReceive(int frame, int keys, int moving, float x, float y);
    private static native void nativeNetworkEnd();
    private static native int[] nativeNetworkInfo();
}
