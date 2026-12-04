package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SDLActivity

/**
 * Shared on-screen touch controls wired to the native SDL2 TH15 engine (`libth15.so`).
 */
internal class Th15TouchBoard(
    context: Context,
    handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness,
) : TouchBoardView(context, handedness) {

    override fun keyDown(androidKeyCode: Int) = SDLActivity.onNativeKeyDown(androidKeyCode)

    override fun keyUp(androidKeyCode: Int) = SDLActivity.onNativeKeyUp(androidKeyCode)

    override fun onStick(x: Float, y: Float) {
        runCatching { Th15GameActivity.setNativeTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th15GameActivity.isInPauseMenu() }.getOrDefault(false)

    override fun suppressStickDirectionKeys(): Boolean =
        runCatching { Th15GameActivity.isInGameplay() }.getOrDefault(false)
}
