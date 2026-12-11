package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SDLActivity

/**
 * The on-screen board for TH07.5 (Issue #22).
 *
 * TH07.5 is built against SDL2, so its keys go through SDL2's Java glue and the
 * movement vector goes to [Th075Native]. Buttons for shoot / bomb / focus /
 * spellcard map to SDL scancodes the engine reads on its own event pump.
 */
internal class Th075TouchBoard(
    context: Context,
    handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness,
    buttonSize: Float = 1.0f,
    buttonOpacity: Float = 0.85f,
    joystickDeadZone: Float = 0.06f,
    controlMethod: String = TouchBoard.CONTROL_METHOD_REGULAR,
    arrowPadSide: TouchBoard.Handedness? = null,
) : TouchBoardView(
    context,
    handedness,
    buttonSize,
    buttonOpacity,
    joystickDeadZone,
    controlMethod,
    arrowPadSide,
) {

    override fun keyDown(androidKeyCode: Int) = SDLActivity.onNativeKeyDown(androidKeyCode)

    override fun keyUp(androidKeyCode: Int) = SDLActivity.onNativeKeyUp(androidKeyCode)

    override fun onTouchStarted() {
        runCatching { Th075Native.setTouchVector(0.0f, 0.0f) }
    }

    override fun onStick(x: Float, y: Float) {
        // In arrow-keys mode there is no analog stick; the directional buttons send
        // DPAD keys via syncKeys instead. Ignore stick vectors in that mode.
        if (controlMethod == TouchBoard.CONTROL_METHOD_ARROW_KEYS) return
        runCatching { Th075Native.setTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th075Native.isInPauseMenu() }.getOrDefault(false)
}
