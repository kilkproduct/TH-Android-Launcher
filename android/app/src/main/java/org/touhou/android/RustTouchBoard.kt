package org.touhou.android

import android.content.Context
import org.libsdl.app.sdl2.SDLActivity

/**
 * The on-screen board for the launcher's Rust engines.
 *
 * The engines read their input from SDL, so the board speaks SDL: every button sends
 * the Android key code SDL maps to the scancode the engine binds by default, and the
 * stick is turned into the same four direction keys a keyboard would send. That keeps
 * one input path for keyboard, controller and touch, which is what the engine's key
 * map and the pause menu expect.
 *
 * The layout — which buttons exist and what they are called — comes from [TouchBoard]
 * and the per-title button labels, so the three engines keep their own controls rather
 * than sharing one generic pad: a fighting game needs A/B/C/D, a versus shooter needs
 * shot, charge, ability and bomb, and TH20 needs shot, spell, focus and stone.
 */
internal class RustTouchBoard(
    context: Context,
    private val engine: RustEngine,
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
     * The engine has no JNI hook for an analog vector: the base class already converts
     * the stick into direction keys (see [suppressStickDirectionKeys]), and those go
     * through the same key state SDL reports, so nothing else is needed here.
     */
    override fun onStick(x: Float, y: Float) {}

    /** The engines own their pause menus, inside the simulation. */
    override fun isInPauseMenu(): Boolean = false

    /**
     * Direction keys from the stick must reach the engine, so the base class keeps
     * synthesising them. Only a title whose engine read the analog vector directly
     * would suppress this.
     */
    override fun suppressStickDirectionKeys(): Boolean = false

    override fun specialActionLabel(): String = when (engine) {
        RustEngine.TH075 -> "Spell"
        RustEngine.TH19 -> "Ability"
        RustEngine.TH20 -> "Stone"
    }
}
