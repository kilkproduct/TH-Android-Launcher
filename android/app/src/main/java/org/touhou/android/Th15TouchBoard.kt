package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SDLActivity

/**
 * Shared on-screen touch controls wired to the native SDL2 TH15 engine (`libth15.so`).
 */
internal class Th15TouchBoard(
    context: Context,
    handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness,
    buttonSize: Float = 1.0f,
    buttonOpacity: Float = 0.85f,
    joystickDeadZone: Float = 0.06f,
    controlMethod: String = TouchBoard.CONTROL_METHOD_REGULAR,
    arrowPadSide: TouchBoard.Handedness? = null,
) : TouchBoardView(context, handedness, buttonSize, buttonOpacity, joystickDeadZone, controlMethod, arrowPadSide) {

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
