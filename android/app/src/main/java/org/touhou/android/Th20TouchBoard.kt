package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SDLActivity

/**
 * Shared on-screen touch controls wired to the native SDL2 TH20 engine (`libth20.so`).
 *
 * Buttons forward synthetic key events through SDL2 while the floating stick feeds
 * TH20's virtual gamepad analog axes directly for smooth 360-degree steering and
 * menu navigation without directional-key chatter.
 */
internal class Th20TouchBoard(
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
        runCatching { Th20GameActivity.setNativeTouchVector(x, y) }
    }
}
