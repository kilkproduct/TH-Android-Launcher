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
 *
 * The declaration order is the order keys are pressed in, which matters only for the
 * log: a diagonal presses two keys and the engine reads them as one direction
 * whichever order they arrive.
 */
internal enum class SdlKey(val androidKeyCode: Int) {
    KEYCODE_DPAD_UP(19),
    KEYCODE_DPAD_DOWN(20),
    KEYCODE_DPAD_LEFT(21),
    KEYCODE_DPAD_RIGHT(22),

    /** `SDL_SCANCODE_C`, special mechanic key (TH13 Trance, TH16 Season Release, TH19 EX, TH20 Hyper). */
    KEYCODE_C(31),

    /** `SDL_SCANCODE_S`, TH_BUTTON_SHOOT. Held for as long as auto shoot is on. */
    KEYCODE_S(47),

    /**
     * `SDL_SCANCODE_X`, TH_BUTTON_BOMB, and half of TH_BUTTON_RETURNMENU.
     *
     * RETURNMENU is MENU|BOMB, so X confirms on every screen that offers a menu
     * button. On the title screen that is exactly what starts a game, which makes it
     * the "select" key the on-screen controls need.
     */
    KEYCODE_X(52),

    /** `SDL_SCANCODE_Z`, TH_BUTTON_SHOOT, and half of TH_BUTTON_SELECTMENU. */
    KEYCODE_Z(54),

    /**
     * Left Shift: `SDL_SCANCODE_LSHIFT`, which the engine reads as TH_BUTTON_FOCUS.
     * Also leaves the game's own pause menu, because that menu no longer reads Escape
     * -- see [KEYCODE_ESCAPE].
     */
    KEYCODE_SHIFT_LEFT(59),

    /** `SDL_SCANCODE_ESCAPE`, TH_BUTTON_MENU: "open the pause menu". */
    KEYCODE_ESCAPE(111),

    /**
     * `SDL_SCANCODE_RETURN`: TH07.5's start edge, which character select and name
     * entry read as an advance separate from the confirm button. The TH07.5 board's
     * Q button presses it.
     */
    KEYCODE_ENTER(66),

    // Gamepad equivalents the engine also reads. Not pressed by the board today; kept
    // because they are pinned by test and a controller path would need them.
    KEYCODE_BUTTON_A(96),
    KEYCODE_BUTTON_B(97),
    KEYCODE_BUTTON_C(98),
    KEYCODE_BUTTON_X(99),
    KEYCODE_BUTTON_Y(100),
    KEYCODE_BUTTON_Z(101),
    KEYCODE_BUTTON_L1(102),
    KEYCODE_BUTTON_R1(103),
    KEYCODE_BUTTON_L2(104),
    KEYCODE_BUTTON_R2(105),
    KEYCODE_BUTTON_THUMBL(106),
    KEYCODE_BUTTON_THUMBR(107),
    KEYCODE_BUTTON_START(108),
    KEYCODE_BUTTON_SELECT(109),
    KEYCODE_BUTTON_MODE(110),
}
