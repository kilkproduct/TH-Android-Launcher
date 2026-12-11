package org.touhou.android

import android.content.Context
import org.libsdl.app.SDLActivity

/**
 * Shared on-screen touch controls wired to the clean-room native SDL3 TH18 engine (`libth18.so`).
 *
 * Buttons forward synthetic key events through SDL3's `SDLActivity.onNativeKeyDown/Up`
 * (including a dedicated **Card** Active Ability Card button bound to `C`), while the
 * floating stick delivers continuous 360-degree analog vectors directly to `th18_android_main.cpp`.
 */
internal class Th18TouchBoard(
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
        runCatching { Th18GameActivity.setNativeTouchVector(x, y) }
    }

    override fun isInPauseMenu(): Boolean =
        runCatching { Th18GameActivity.isInPauseMenu() }.getOrDefault(false)

    override fun suppressStickDirectionKeys(): Boolean =
        runCatching { Th18GameActivity.isInGameplay() }.getOrDefault(false)

    override fun specialActionLabel(): String = "Card"
}
