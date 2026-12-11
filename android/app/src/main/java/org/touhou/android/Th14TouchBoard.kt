package org.touhou.android

import android.content.Context
import org.libsdl.app.SDLActivity

/**
 * Shared on-screen touch controls wired to the native SDL3 TH14 engine (`libth14.so`).
 *
 * Buttons forward synthetic key events through SDL3's `SDLActivity.onNativeKeyDown/Up`,
 * while the floating stick delivers continuous 360-degree analog vectors directly to
 * `th14_android_main.cpp` (`th11_touch_stick`) during live gameplay and switches to
 * 2D menu scrolling whenever TH14's pause/retry overlay is active.
 */
internal class Th14TouchBoard(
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
        runCatching { Th14GameActivity.setNativeTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th14GameActivity.isInPauseMenu() }.getOrDefault(false)

    override fun suppressStickDirectionKeys(): Boolean =
        runCatching { Th14GameActivity.isInGameplay() }.getOrDefault(false)
}
