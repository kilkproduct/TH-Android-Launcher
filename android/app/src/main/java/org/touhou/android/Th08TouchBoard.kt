package org.touhou.android

import android.content.Context

/**
 * On-screen controls for TH08 — the exact same shared [TouchBoardView] layout,
 * handedness, buttons, and floating analog stick used by TH06 and TH07.
 *
 * Events route straight into `libth08.so` through [Th08BoardNative] while
 * `th08-rs`'s own reference touch overlay is turned off (`touch_mode = off`).
 */
internal class Th08TouchBoard(
    context: Context,
    handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness
) : TouchBoardView(context, handedness) {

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
