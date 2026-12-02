package org.touhou.android

/**
 * The on-screen controls TH06 needs, and the rule for which SDL input each one is.
 *
 * The engine polls input; it is never told about an event. `Controller::GetInput`
 * reads `SDL_GetKeyboardState()` for its keyboard half and, if a game controller
 * were open, the controller's buttons and stick. It has no touch or mouse path at
 * all, so on a phone the title screen receives no button, the attract demo plays
 * forever, and Play cannot leave the title screen.
 *
 * So the controls are delivered as input the engine already reads: the board turns
 * a finger into a synthetic SDL key press rather than patching the engine's input
 * logic. Keyboard is the channel, for one reason that matters:
 *
 *  - The engine's keyboard mapping is a bitmask -- the same key can mean two things
 *    at once (`GetInput` sets ENTER from Return and BOMB from X independently),
 *    while the controller mapping is one button per action and cannot be both.
 *    On the title screen A must be Enter ("start"), in play it must be Bomb.
 *  - SDL2 applies an injected key to the keyboard state whether or not the window
 *    holds focus (`SDL_SendKeyboardKeyInternal` sets `keystate` unconditionally),
 *    which is exactly what the engine polls.
 *
 * This file deliberately imports no Android type: [TouchBoardView] owns the views
 * and calls these pure functions, and the tests run on the JVM.
 */
internal object TouchBoard {

    /** One on-screen button. */
    internal class Control(
        val name: String,
        val label: String,
        val keys: List<SdlKey>,
        /** Which pad it belongs to; [Pad.cells] positions it inside that pad. */
        val pad: Pad,
        /** Column and row inside the pad's grid, 0-based. */
        val column: Int,
        val row: Int,
        val columnSpan: Int = 1,
        val rowSpan: Int = 1,
    )

    /**
     * A region of the board, in fractions of the whole board.
     *
     * The pads are deliberately separate rather than one full-screen layer with
     * absolute cells: on a 20:9 phone one big grid puts the d-pad and the action
     * buttons on top of each other in the middle of the screen, and the game was
     * unplayable before it was even visible. Two pads that share the board by
     * thirds keep the thumbs apart at any aspect ratio.
     */
    internal enum class Pad(val left: Float, val top: Float, val right: Float, val bottom: Float,
                            val columns: Int, val rows: Int) {
        /** Left thumb: a diamond of four cells. */
        DIRECTIONS(0.02f, 0.42f, 0.30f, 0.98f, 3, 3),

        /** Right thumb: the two big action buttons, stacked. */
        ACTIONS(0.66f, 0.42f, 0.98f, 0.98f, 2, 2),

        /**
         * Upper right: the two controls that are not needed in the middle of a
         * dodging manoeuvre, so they sit above the action cluster where a thumb
         * reaches them without leaving the buttons.
         */
        SYSTEM(0.62f, 0.03f, 0.98f, 0.30f, 2, 1),
    }

    internal val controls: List<Control> = listOf(
        // D-pad. Centre and corners stay empty, which gives the four directions a
        // diamond shape and an unmistakable dead zone in the middle; a diagonal is
        // two adjacent cells held at once, and the engine reads UP_LEFT from that
        // for free because it is a bitmask.
        Control("UP", "▲", listOf(SdlKey.KEYCODE_DPAD_UP), Pad.DIRECTIONS, column = 1, row = 0),
        Control("DOWN", "▼", listOf(SdlKey.KEYCODE_DPAD_DOWN), Pad.DIRECTIONS, column = 1, row = 2),
        Control("LEFT", "◀", listOf(SdlKey.KEYCODE_DPAD_LEFT), Pad.DIRECTIONS, column = 0, row = 1),
        Control("RIGHT", "▶", listOf(SdlKey.KEYCODE_DPAD_RIGHT), Pad.DIRECTIONS, column = 2, row = 1),

        // Title screen: Enter. Play: shoot. The engine reads Return as ENTER and Z as
        // SHOOT, and both are needed because the title screen has nothing else.
        Control("SHOOT", "A", listOf(SdlKey.KEYCODE_BUTTON_A, SdlKey.KEYCODE_Z), Pad.ACTIONS, column = 0, row = 0,
            columnSpan = 2),
        // Play: bomb. Menus: back, because TH_BUTTON_BOMB is half of RETURNMENU.
        Control("BOMB", "B", listOf(SdlKey.KEYCODE_BUTTON_B, SdlKey.KEYCODE_X), Pad.ACTIONS, column = 0, row = 1,
            columnSpan = 2),

        // TH_BUTTON_FOCUS is Shift; TH_BUTTON_MENU is Escape.
        Control("FOCUS", "FOCUS", listOf(SdlKey.KEYCODE_BUTTON_L1, SdlKey.KEYCODE_SHIFT_LEFT), Pad.SYSTEM,
            column = 0, row = 0),
        Control("PAUSE", "❚❚", listOf(SdlKey.KEYCODE_ESCAPE), Pad.SYSTEM, column = 1, row = 0),
    )

    internal fun control(name: String): Control = controls.first { it.name == name }

    /** The key presses one control makes. */
    internal fun keysFor(control: Control): List<SdlKey> = control.keys

    /**
     * The rectangle a control occupies on a board of [width] x [height] pixels.
     *
     * Returned as four floats so the same arithmetic serves the view's layout and
     * the hit test in [Presses]; no Android type is involved.
     */
    internal fun rect(control: Control, width: Float, height: Float): FloatArray {
        val pad = control.pad
        val cellWidth = (pad.right - pad.left) * width / pad.columns
        val cellHeight = (pad.bottom - pad.top) * height / pad.rows
        val left = pad.left * width + control.column * cellWidth
        val top = pad.top * height + control.row * cellHeight
        return floatArrayOf(
            left,
            top,
            left + control.columnSpan * cellWidth,
            top + control.rowSpan * cellHeight,
        )
    }

    /** True when the point is inside the control's rectangle on that board. */
    internal fun hitTest(control: Control, x: Float, y: Float, width: Float, height: Float): Boolean {
        val r = rect(control, width, height)
        return x >= r[0] && x < r[2] && y >= r[1] && y < r[3]
    }

    /**
     * The set of controls under each finger.
     *
     * A board is multi-touch: holding a direction and pressing A at once is the
     * commonest thing a player does, and a single-pointer model would cancel the
     * movement. Each pointer is resolved independently, and a pointer in the gap
     * between the pads simply contributes nothing.
     */
    internal class Presses {
        private val byPointer = LinkedHashMap<Int, List<Control>>()

        /** Records where [pointerId] is now; returns what it is on. */
        fun move(pointerId: Int, x: Float, y: Float, width: Float, height: Float): List<Control> {
            val hits = TouchBoard.controls.filter { TouchBoard.hitTest(it, x, y, width, height) }
            if (hits.isEmpty()) {
                byPointer.remove(pointerId)
            } else {
                byPointer[pointerId] = hits
            }
            return hits
        }

        fun release(pointerId: Int) {
            byPointer.remove(pointerId)
        }

        fun clear() {
            byPointer.clear()
        }

        /** Every control currently held by any finger. */
        fun held(): Set<Control> = byPointer.values.flatten().toSet()
    }
}
