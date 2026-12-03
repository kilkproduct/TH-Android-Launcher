package org.touhou.android

import android.app.NativeActivity
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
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
 * Before `super.onCreate` enters native `android_main`, this Activity ensures
 * TH08's private save directory and dialogue font exist and writes the one-shot
 * `saves/th08/launch.cfg` synchronizing the launcher's left/right handedness
 * preference (`touch_side`) and font path (`font`) with the engine's native
 * touch overlay and renderer.
 */
class Th08GameActivity : NativeActivity() {

    private var backCallback: OnBackInvokedCallback? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null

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
    }

    override fun onPause() {
        abandonAudioFocus()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enterImmersiveMode()
        }
    }

    override fun onDestroy() {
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
        val leftHanded = if (intent?.hasExtra(EXTRA_LEFT_HANDED) == true) {
            intent.getBooleanExtra(EXTRA_LEFT_HANDED, false)
        } else {
            val stored = getSharedPreferences(TouchPreferences.FILE, MODE_PRIVATE)
                .getString(TouchPreferences.HANDEDNESS, null)
            TouchPreferences.isLeftHanded(stored)
        }
        val fontFile = File(dataDir, Th08ImportRules.FONT_FILE).takeIf { it.isFile && it.length() > 0L }
        Th08LaunchConfig.write(saveDir, leftHanded = leftHanded, fontFile = fontFile)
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
