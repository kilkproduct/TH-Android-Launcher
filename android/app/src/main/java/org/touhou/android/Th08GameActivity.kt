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
import java.io.File

/**
 * NativeActivity hosting the isolated TH08 Rust engine (`libth08.so`) in
 * `android:process=":th08"`.
 *
 * Uses only the pre-existing shared launcher infrastructure:
 * - [FontStore] / [BundledFont] for `games/th08/msgothic.ttc`
 * - [Th08TouchBoard] (shared [TouchBoardView] controls) hosted in a fullscreen
 *   transparent non-focusable [PopupWindow] so `NativeActivity`'s `AInputQueue`
 *   does not intercept touch dispatch
 * - [TouchPreferences] for left/right handedness
 */
class Th08GameActivity : NativeActivity() {

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var touchBoard: Th08TouchBoard? = null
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
    }

    override fun onResume() {
        super.onResume()
        enterImmersiveMode()
        requestAudioFocus()
        window.decorView.post { ensureTouchBoardShown() }
    }

    override fun onPause() {
        touchBoard?.releaseAll()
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
        touchBoard?.releaseAll()
        Th08BoardNative.clear()
        dismissTouchBoard()
        abandonAudioFocus()
        super.onDestroy()
    }

    private fun prepareLaunchEnvironment() {
        val saveDir = File(filesDir, Th08LaunchConfig.SAVE_RELATIVE_DIR)
        runCatching {
            if (!saveDir.isDirectory) saveDir.mkdirs()
            FontStore.installInto("th08", filesDir)
            BundledFont.installIntoGames(assets, filesDir)
        }
    }

    private fun handedness(): TouchBoard.Handedness {
        val leftHanded = if (intent?.hasExtra(EXTRA_LEFT_HANDED) == true) {
            intent.getBooleanExtra(EXTRA_LEFT_HANDED, true)
        } else {
            val stored = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
                .getString(TouchPreferences.HANDEDNESS, null)
            TouchPreferences.isLeftHanded(stored)
        }
        return if (leftHanded) TouchBoard.Handedness.LEFT else TouchBoard.Handedness.RIGHT
    }

    /** Issue #17: read GPU mode from the launcher intent. */
    private fun gpuMode(): Int {
        return when (intent?.getStringExtra(EXTRA_GPU_MODE)) {
            TouchPreferences.GPU_MODE_POWER_SAVER -> 2
            TouchPreferences.GPU_MODE_BALANCED -> 1
            else -> 0
        }
    }

    private fun ensureTouchBoardShown() {
        if (isFinishing || isDestroyed) return
        if (touchBoardPopup?.isShowing == true) return
        val decor = window?.decorView ?: return
        if (!decor.isAttachedToWindow) return

        val prefs = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
        val board = Th08TouchBoard(
            this,
            handedness(),
            buttonSize = TouchPreferences.buttonSize(prefs),
            buttonOpacity = TouchPreferences.buttonOpacity(prefs),
            joystickDeadZone = TouchPreferences.joystickDeadZone(prefs),
        )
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
            touchBoard = board
            touchBoardPopup = popup
        }
    }

    private fun dismissTouchBoard() {
        touchBoard = null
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
        /** Issue #17: extra key for GPU mode passed from the launcher. */
        const val EXTRA_GPU_MODE = "gpu_mode"
    }
}
