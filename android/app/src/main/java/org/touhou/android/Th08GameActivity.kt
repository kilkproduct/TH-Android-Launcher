package org.touhou.android

import android.app.NativeActivity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.PopupWindow
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File

/**
 * NativeActivity hosting the isolated TH08 Rust engine (`libth08.so`) in
 * `android:process=":th08"`.
 *
 * Runs in its own process so `winit`/`android_main` starts cleanly on every
 * launch and `libc::_exit(0)` on quit returns smoothly to [MainActivity]
 * without affecting TH06, TH07, or the launcher process.
 *
 * On-screen controls are the exact shared [TouchBoardView] ([Th08TouchBoard])
 * used by TH06 and TH07, hosted inside a fullscreen transparent non-focusable
 * [PopupWindow] so `NativeActivity`'s native `AInputQueue` does not intercept
 * touch dispatch while hardware keyboards, gamepads, and Back remain routed to
 * the Activity. `th08-rs`'s own reference touch overlay is turned off via
 * `saves/th08/launch.cfg` (`touch_mode = off`).
 */
class Th08GameActivity : NativeActivity() {

    private var backCallback: OnBackInvokedCallback? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var touchBoardPopup: PopupWindow? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        prepareLaunchEnvironment()
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        enterImmersiveMode()
        window.decorView.post { ensureTouchBoardShown() }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = OnBackInvokedCallback { Th08BackBridge.invokeSafely() }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback
            )
        }
    }

    override fun onResume() {
        super.onResume()
        enterImmersiveMode()
        requestAudioFocus()
        window.decorView.post { ensureTouchBoardShown() }
    }

    override fun onPause() {
        Th08BoardNative.clear()
        abandonAudioFocus()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enterImmersiveMode()
            ensureTouchBoardShown()
        }
    }

    override fun onDestroy() {
        Th08BoardNative.clear()
        dismissTouchBoard()
        abandonAudioFocus()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
        super.onDestroy()
    }

    private fun prepareLaunchEnvironment() {
        val dataDir = File(filesDir, Th08LaunchConfig.DATA_RELATIVE_DIR)
        val saveDir = File(filesDir, Th08LaunchConfig.SAVE_RELATIVE_DIR)
        runCatching {
            if (!saveDir.isDirectory) saveDir.mkdirs()
            // Ensure player-installed or bundled font is available in games/th08.
            FontStore.installInto("th08", filesDir)
            BundledFont.installIntoGames(assets, filesDir)
        }
        val fontFile = File(dataDir, Th08ImportRules.FONT_FILE).takeIf { it.isFile && it.length() > 0L }
        Th08LaunchConfig.write(saveDir, fontFile = fontFile)
    }

    private fun handedness(): TouchBoard.Handedness {
        if (intent?.hasExtra(EXTRA_LEFT_HANDED) == true) {
            return if (intent.getBooleanExtra(EXTRA_LEFT_HANDED, false)) {
                TouchBoard.Handedness.LEFT
            } else {
                TouchBoard.Handedness.RIGHT
            }
        }
        val stored = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
            .getString(TouchPreferences.HANDEDNESS, null)
        return TouchPreferences.handedness(stored)
    }

    private fun ensureTouchBoardShown() {
        if (isFinishing || isDestroyed) return
        if (touchBoardPopup?.isShowing == true) return
        val decor = window?.decorView ?: return
        if (!decor.isAttachedToWindow) return

        val board = Th08TouchBoard(this, handedness())
        val popup = PopupWindow(
            board,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            false
        ).apply {
            isFocusable = false
            isTouchable = true
            isOutsideTouchable = false
            isClippingEnabled = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 0f
        }
        runCatching {
            popup.showAtLocation(decor, Gravity.NO_GRAVITY, 0, 0)
            touchBoardPopup = popup
        }
    }

    private fun dismissTouchBoard() {
        val popup = touchBoardPopup ?: return
        touchBoardPopup = null
        runCatching {
            if (popup.isShowing) popup.dismiss()
        }
    }

    private fun enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    private fun requestAudioFocus() {
        val manager = audioManager ?: (getSystemService(AUDIO_SERVICE) as? AudioManager)
            ?.also { audioManager = it }
            ?: return
        val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setOnAudioFocusChangeListener { /* libth08.so manages focus/suspend audio hold */ }
            .build()
            .also { audioFocusRequest = it }
        manager.requestAudioFocus(request)
    }

    private fun abandonAudioFocus() {
        val manager = audioManager ?: return
        val request = audioFocusRequest ?: return
        manager.abandonAudioFocusRequest(request)
    }

    companion object {
        const val EXTRA_LEFT_HANDED = "th08_left_handed"
    }
}
