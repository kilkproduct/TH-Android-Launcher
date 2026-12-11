package org.touhou.android

import android.content.Context
import org.libsdl.app.SDLActivity

/**
 * The board for the engine built against SDL3.
 *
 * TH07 is that engine, and it is the reason this class is small: unlike TH06 it already
 * reads a finger position through `Touch::GetPlayerDelta`, so the stick only has to
 * keep sending arrow keys. SDL3 turns those into the same scancodes SDL2 does, and
 * `th07/main.cpp` feeds every finger to `Touch`, which turns them into sub-pixel deltas
 * -- any direction, at any speed, with no engine patch at all.
 *
 * So the difference from [Th06TouchBoard] is one channel: the keys go to SDL3's glue
 * rather than SDL2's. There is nothing to tell JNI, because there is no JNI involved.
 */
internal class Th07TouchBoard(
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

    /**
     * The stick, which the arrow keys alone cannot express.
     *
     * The keys are still pressed, and still do the work: they are what the engine's menus
     * read, and what a build without this hook would fall back to. The vector is extra,
     * and it is what makes the movement continuous rather than eight-way.
     */
    override fun onStick(x: Float, y: Float) {
        runCatching { Th07GameActivity.setNativeTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th07GameActivity.isInPauseMenu() }.getOrDefault(false)
}
