package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SDLActivity

/**
 * The orignal board, for the engine built against SDL2.
 *
 * TH06 is that engine. Its keys go through SDL2's Java glue, and the movement vector
 * goes to the patched `Player::HandlePlayerInputs` through [Th06Native] -- the engine
 * cannot express anything but eight directions through keys, so the stick needs its
 * own channel.
 */
internal class Th06TouchBoard(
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

    /**
     * Tells TH06 the player has touched the screen, so it skips its attract demo.
     *
     * A missing library is tolerated rather than crashing the board: the demo is not
     * worth a broken game.
     */
    override fun onTouchStarted() {
        runCatching { Th06Native.noteTouch() }
    }

    override fun onStick(x: Float, y: Float) {
        // Only the vector is sent. A target API existed here briefly, so the ship could
        // chase the finger, and it was the wrong shape for this game: absolute following
        // makes the ship's own speed stop mattering, and TH06 is a game about how fast
        // the ship moves. A direction at a fraction of speed keeps that, and still frees
        // the player from eight 45-degree sectors.
        runCatching { Th06Native.setTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th06Native.isInPauseMenu() }.getOrDefault(false)
}
