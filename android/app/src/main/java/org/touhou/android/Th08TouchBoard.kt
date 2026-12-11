package org.touhou.android

import android.content.Context

/**
 * On-screen controls for TH08 — the exact same shared [TouchBoardView] layout,
 * handedness, buttons, and floating analog stick used by TH06 and TH07.
 *
 * TH08 was the one board that ignored every control setting: it took only the
 * handedness, so button size, opacity, dead zone and control method were all
 * silently dropped for this title.
 *
 * Events route straight into `libth08.so` through [Th08BoardNative] while
 * `th08-rs`'s own reference touch overlay is turned off (`touch_mode = off`).
 */
internal class Th08TouchBoard(
    context: Context,
    handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness,
    buttonSize: Float = 1.0f,
    buttonOpacity: Float = 0.85f,
    joystickDeadZone: Float = 0.06f,
    controlMethod: String = TouchBoard.CONTROL_METHOD_REGULAR,
    arrowPadSide: TouchBoard.Handedness? = null,
) : TouchBoardView(context, handedness, buttonSize, buttonOpacity, joystickDeadZone, controlMethod, arrowPadSide) {

    override fun keyDown(androidKeyCode: Int) {
        Th08BoardNative.key(androidKeyCode, down = true)
    }

    override fun keyUp(androidKeyCode: Int) {
        Th08BoardNative.key(androidKeyCode, down = false)
    }

    override fun onStick(x: Float, y: Float) {
        Th08BoardNative.stick(x, y)
    }

    override fun isInPauseMenu(): Boolean = Th08BoardNative.isInPauseMenu()
}
