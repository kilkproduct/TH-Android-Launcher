package org.touhou.android

import android.content.Context
import org.libsdl.app.SDLActivity

/**
 * Shared on-screen touch controls wired to the native SDL3 TH09 engine (`libth09.so`).
 *
 * Buttons forward synthetic key events through SDL3's `SDLActivity.onNativeKeyDown/Up`,
 * while the floating stick delivers continuous 360-degree analog vectors directly to
 * `th09_android_main.cpp` (`GameSession::motion_input`) and switches to vertical menu
 * scrolling whenever TH09's in-game pause/retry overlay is active.
 */
internal class Th09TouchBoard(
    context: Context,
    handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness,
) : TouchBoardView(context, handedness) {

    override fun keyDown(androidKeyCode: Int) = SDLActivity.onNativeKeyDown(androidKeyCode)

    override fun keyUp(androidKeyCode: Int) = SDLActivity.onNativeKeyUp(androidKeyCode)

    override fun onStick(x: Float, y: Float) {
        runCatching { Th09GameActivity.setNativeTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th09GameActivity.isInPauseMenu() }.getOrDefault(false)

    override fun handlesAutoShootNatively(): Boolean = true

    override fun onAutoShootChanged(engaged: Boolean) {
        runCatching { Th09GameActivity.setNativeAutoShoot(engaged) }
    }

    override fun suppressStickDirectionKeys(): Boolean =
        runCatching { Th09GameActivity.isInGameplay() }.getOrDefault(false)

    override fun onDetachedFromWindow() {
        runCatching { Th09GameActivity.setNativeAutoShoot(false) }
        super.onDetachedFromWindow()
    }
}
