package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SDLActivity

/**
 * The on-screen board for TH07.5 (Issue #22).
 *
 * TH07.5 is built against SDL2, so its keys go through SDL2's Java glue. It does not
 * use the shared board's controls: Shoot/Focus/Bomb/Auto mean nothing in a fighter,
 * so this board always runs the TH075 method -- its own buttons and pad, laid out in
 * [TouchBoard.th075BaseRect] -- whatever the shared movement setting says. Movement
 * is the pad's eight directions as keys; the analog vector is never sent.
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

    override fun hasAutoShootButton(): Boolean = false

    override fun onStick(x: Float, y: Float) {
        // Keyed schemes have no analog stick: the pad and the arrow buttons send
        // DPAD keys via syncKeys instead. Ignore stick vectors in those modes --
        // TH07.5's board is always keyed, so the vector stays at rest there.
        if (controlMethod == TouchBoard.CONTROL_METHOD_ARROW_KEYS ||
            controlMethod == TouchBoard.CONTROL_METHOD_TH075
        ) {
            return
        }
        runCatching { Th075Native.setTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th075Native.isInPauseMenu() }.getOrDefault(false)
}
