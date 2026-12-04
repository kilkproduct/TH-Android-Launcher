package org.touhou.android

import android.content.Context
import org.libsdl.app.SDLActivity

/**
 * Full-screen touch overlay for Touhou 16: Hidden Star in Four Seasons (SDL3).
 *
 * Exposes the 360-degree analog thumbstick (routed directly into TH16's native
 * `PlayerTouch` movement during gameplay and 8-way arrow keys in menus), plus
 * Shot (`Z`), Bomb (`X`), Season Release (`C`), Focus (`Shift`), Pause (`Esc`),
 * and dialogue skip (`Ctrl`).
 */
internal class Th16TouchBoard(
    context: Context,
    handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness
) : TouchBoardView(
    context = context,
    handedness = handedness,
    sink = object : TouchBoardView.KeySink {
        override fun down(keyCode: Int) {
            SDLActivity.onNativeKeyDown(keyCode)
        }

        override fun up(keyCode: Int) {
            SDLActivity.onNativeKeyUp(keyCode)
        }
    }
) {
    override fun specialActionLabel(): String = "Season"

    override fun hasAnalogTouchSupport(): Boolean = true

    override fun isInGameplay(): Boolean =
        try {
            Th16GameActivity.isInGameplay()
        } catch (_: UnsatisfiedLinkError) {
            false
        }

    override fun isInPauseMenu(): Boolean =
        try {
            Th16GameActivity.isInPauseMenu()
        } catch (_: UnsatisfiedLinkError) {
            false
        }

    override fun onAnalogVectorChanged(x: Float, y: Float) {
        try {
            Th16GameActivity.setNativeTouchVector(x, y)
        } catch (_: UnsatisfiedLinkError) {
        }
    }
}
