package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SdlKey
import org.libsdl.app.sdl2.SDLActivity

/**
 * The on-screen board for TH09.5 (Shoot the Bullet).
 *
 * Shoot the Bullet reads a keyboard, not a stick: the player moves Aya with the
 * arrow keys, holds Shift to focus, holds Z to charge a photo and releases it to
 * shoot. Buttons go through SDL2's Java glue exactly as TH07.5's do; the analog
 * stick is translated to the eight-way DPAD keys the engine's Controller reads,
 * because the engine has no analog input to receive a vector.
 *
 * Labels follow [labelFor]: Shoot reads "Photo" and Focus reads "Aim" here,
 * matching what those buttons do in a photography game.
 */
internal class Th095TouchBoard(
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
    labelFor = { label ->
        when (label) {
            "SHOOT" -> "Photo"
            "FOCUS" -> "Aim"
            else -> label
        }
    },
) {

    override fun keyDown(androidKeyCode: Int) = SDLActivity.onNativeKeyDown(androidKeyCode)

    override fun keyUp(androidKeyCode: Int) = SDLActivity.onNativeKeyUp(androidKeyCode)

    override fun onTouchStarted() {
        // The engine has no analog state to reset; movement is keys, released by
        // the board itself when the finger leaves the stick.
    }

    /** DPAD keys currently held on the player's behalf by [onStick]. */
    private var stickDirections: Set<Int> = emptySet()

    override fun onStick(x: Float, y: Float) {
        // In arrow-keys mode there is no analog stick; the directional buttons send
        // DPAD keys via syncKeys instead. Ignore stick vectors in that mode.
        if (controlMethod == TouchBoard.CONTROL_METHOD_ARROW_KEYS) return
        val wanted = directionsOf(x, y)
        for (key in stickDirections - wanted) keyUp(key)
        for (key in wanted - stickDirections) keyDown(key)
        stickDirections = wanted
    }

    /**
     * The stick vector reduced to DPAD key codes, split at 45 degrees.
     *
     * The engine's Controller reads the arrow keys as a digital hat, so a vector
     * becomes one direction -- or two on the diagonal -- and the zero vector
     * releases everything. [TouchBoardView] sends the zero vector when the finger
     * lifts or the control method changes, which is what clears the keys.
     */
    private fun directionsOf(x: Float, y: Float): Set<Int> {
        if (x == 0f && y == 0f) return emptySet()
        val horizontal = if (x < 0f) SdlKey.KEYCODE_DPAD_LEFT else SdlKey.KEYCODE_DPAD_RIGHT
        val vertical = if (y < 0f) SdlKey.KEYCODE_DPAD_UP else SdlKey.KEYCODE_DPAD_DOWN
        val ax = kotlin.math.abs(x)
        val ay = kotlin.math.abs(y)
        return when {
            ax > ay -> setOf(horizontal)
            ay > ax -> setOf(vertical)
            else -> setOf(horizontal, vertical)
        }
    }

    override fun isInPauseMenu(): Boolean = false
}
