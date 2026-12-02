package org.touhou.android

/**
 * Android key codes the TH06 engine understands, named for what the game does with
 * them.
 *
 * These are `android.view.KeyEvent` constants. They are copied rather than imported
 * so the on-screen board and its tests can reason about them on the JVM, and pinned
 * by test so a typo cannot silently press a key the engine ignores.
 *
 * SDL2 translates every one of them through its own `Android_Keycodes` table, which
 * is what turns them into the `SDL_SCANCODE_*` values `Controller::GetInput` polls.
 */
internal enum class SdlKey(val androidKeyCode: Int) {
    /** A: `SDL_SCANCODE_RETURN` (title screen start) and `SDL_SCANCODE_Z` (shoot). */
    KEYCODE_BUTTON_A(96),
    KEYCODE_BUTTON_B(97),
    KEYCODE_BUTTON_L1(102),
    KEYCODE_DPAD_UP(19),
    KEYCODE_DPAD_DOWN(20),
    KEYCODE_DPAD_LEFT(21),
    KEYCODE_DPAD_RIGHT(22),
    KEYCODE_Z(54),
    KEYCODE_X(52),
    KEYCODE_SHIFT_LEFT(59),
    KEYCODE_ESCAPE(111),
}
