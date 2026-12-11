package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SDLActivity

/**
 * Shared on-screen touch controls wired to the native SDL2 TH12 engine (`libth12.so`).
 *
 * Buttons forward synthetic key events through SDL2's `org.libsdl.app.sdl2.SDLActivity`,
 * while the floating stick delivers continuous 360-degree analog vectors directly to
 * `th12_android_main.cpp` during live gameplay and switches to 2D menu scrolling
 * whenever TH12's title, pause, retry, or score/replay name-entry screen is active.
 */
internal class Th12TouchBoard(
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
        runCatching { Th12GameActivity.setNativeTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th12GameActivity.isInPauseMenu() }.getOrDefault(false)

    override fun suppressStickDirectionKeys(): Boolean =
        runCatching { Th12GameActivity.isInGameplay() }.getOrDefault(false)
}
