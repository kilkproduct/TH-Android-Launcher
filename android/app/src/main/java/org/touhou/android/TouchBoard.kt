package org.touhou.android

/**
 * The on-screen controls TH06 needs, and the rule for which SDL input each one is.
 *
 * The engine polls input; it is never told about an event. `Controller::GetInput`
 * reads `SDL_GetKeyboardState()` for its keyboard half and, if a game controller
 * were open, the controller's buttons and stick. It has no touch or mouse path at
 * all, so the board turns a finger into a synthetic SDL key press rather than
 * patching the engine's input logic. Keyboard is the channel because the engine's
 * keyboard mapping is a bitmask -- the same key can mean two things at once
 * (`GetInput` sets ENTER from Return and BOMB from X independently), while the
 * controller mapping is one button per action and cannot be both.
 *
 * Two things live here, and they are deliberately separate:
 *
 *  - **The joystick.** A touch that is not on a button steers, anywhere on the
 *    screen, relative to where that finger landed. Relative, because absolute would
 *    mean a thumb near the bottom of the screen always moves down.
 *  - **The buttons.** Four circles for the right thumb (or the left, in left-handed
 *    mode), plus a small pause button in the top corner.
 *
 * This file deliberately imports no Android type: [TouchBoardView] owns the views
 * and calls these pure functions, and the tests run on the JVM.
 */
internal object TouchBoard {

    /** How much of a diagonal counts as diagonal, as a fraction of the other axis. */
    private const val DIAGONAL_RATIO = 0.45f

    /** How far a thumb must travel before it counts as a direction, in dp. */
    internal const val STICK_DEAD_ZONE_DP = 6f

    /**
     * Direction from the stick's origin to the thumb, with an optional dead-zone override.
     * When [deadZoneDp] is null the built-in [STICK_DEAD_ZONE_DP] is used.
     */
    internal fun directionOf(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        screenWidth: Float,
        deadZoneDp: Float? = null,
    ): Direction {
        val dx = x - originX
        val dy = y - originY
        val deadZone = screenWidth * (deadZoneDp ?: STICK_DEAD_ZONE_DP) / 360f
        val absX = kotlin.math.abs(dx)
        val absY = kotlin.math.abs(dy)
        if (absX < deadZone && absY < deadZone) return Direction.NONE

        val horizontal = when {
            dx <= -deadZone -> -1
            dx >= deadZone -> 1
            else -> 0
        }
        val vertical = when {
            dy <= -deadZone -> -1
            dy >= deadZone -> 1
            else -> 0
        }
        if (horizontal == 0 && vertical == 0) return Direction.NONE

        val diagonal = horizontal != 0 && vertical != 0 &&
            minOf(absX, absY) >= maxOf(absX, absY) * DIAGONAL_RATIO
        return when {
            diagonal && vertical < 0 && horizontal < 0 -> Direction.UP_LEFT
            diagonal && vertical < 0 && horizontal > 0 -> Direction.UP_RIGHT
            diagonal && vertical > 0 && horizontal < 0 -> Direction.DOWN_LEFT
            diagonal && vertical > 0 && horizontal > 0 -> Direction.DOWN_RIGHT
            vertical < 0 -> Direction.UP
            vertical > 0 -> Direction.DOWN
            horizontal < 0 -> Direction.LEFT
            else -> Direction.RIGHT
        }
    }

    /**
     * The integrated d-pad's square on this board: left, top, side, centre X, centre Y.
     *
     * It occupies the same corner the four arrow buttons occupy, at the same size, so
     * switching methods does not move the movement control somewhere else on the screen
     * and a player who set the pad's side keeps that side.
     */
    internal fun dpadGeometry(
        width: Float,
        height: Float,
        handedness: Handedness,
        buttonScale: Float = 1f,
        arrowPad: Handedness? = null,
    ): FloatArray {
        val pad = padGeometry(width, height, handedness, buttonScale, arrowPad)
        val side = 3f * pad[2] + 2f * pad[3]
        return floatArrayOf(pad[0], pad[1], side, pad[0] + side / 2f, pad[1] + side / 2f)
    }

    /**
     * Direction of a thumb at ([x], [y]) on a d-pad centred at ([centreX], [centreY]).
     *
     * Eight 45-degree sectors rather than two independent axes: on a pad the thumb sits
     * somewhere on a circle and the sector it sits in *is* the direction, which is how a
     * physical d-pad rolls a diagonal into a corner. Axes with a threshold would call a
     * thumb 20 degrees off vertical "up and right" once it was far enough away, and a
     * fighting game reads that as a jump-in the player did not ask for.
     */
    internal fun dpadDirectionOf(
        centreX: Float,
        centreY: Float,
        x: Float,
        y: Float,
        screenWidth: Float,
        deadZoneDp: Float? = null,
    ): Direction {
        val dx = x - centreX
        val dy = y - centreY
        val deadZone = screenWidth * (deadZoneDp ?: DPAD_DEAD_ZONE_DP) / 360f
        if (dx * dx + dy * dy < deadZone * deadZone) return Direction.NONE

        // Degrees, 0 to the right and increasing anticlockwise, so screen-down is
        // negative: `dy` grows downward, hence the sign flip.
        val degrees = kotlin.math.atan2(-dy, dx) * (180f / Math.PI.toFloat())
        return when {
            degrees >= -22.5f && degrees < 22.5f -> Direction.RIGHT
            degrees >= 22.5f && degrees < 67.5f -> Direction.UP_RIGHT
            degrees >= 67.5f && degrees < 112.5f -> Direction.UP
            degrees >= 112.5f && degrees < 157.5f -> Direction.UP_LEFT
            degrees >= 157.5f || degrees < -157.5f -> Direction.LEFT
            degrees >= -157.5f && degrees < -112.5f -> Direction.DOWN_LEFT
            degrees >= -112.5f && degrees < -67.5f -> Direction.DOWN
            else -> Direction.DOWN_RIGHT
        }
    }

    /** The keys the joystick presses for a direction, with an optional dead-zone override. */
    internal fun directionKeys(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        screenWidth: Float,
        deadZoneDp: Float? = null,
    ): List<SdlKey> =
        directionOf(originX, originY, x, y, screenWidth, deadZoneDp).keys

    /**
     * How far around the buttons a thumb does not steer, in dp.
     *
     * Wide enough for a thumb to rest beside a button without drifting the player
     * into a bullet, narrow enough that the joystick is still the whole screen.
     */
    internal const val DEAD_ZONE_DP = 56f

    /** Which side the buttons are on. The joystick covers the screen either way. */
    internal enum class Handedness {
        RIGHT,
        LEFT;

        /** The other side of the screen. */
        fun opposite(): Handedness = if (this == RIGHT) LEFT else RIGHT
    }

    /** Which board a control belongs to; selects its geometry in [baseRect]. */
    internal enum class Board { STANDARD, TH075 }

    /** Control method values, mirroring TouchPreferences. */
    internal const val CONTROL_METHOD_REGULAR = "regular"
    internal const val CONTROL_METHOD_ARROW_KEYS = "arrow_keys"
    /**
     * One integrated d-pad: a single square the thumb drags around, reporting one of
     * eight directions from where the thumb is.
     *
     * The third movement method, and the one the touch-keyboard apps use, because it
     * is neither of the other two: [CONTROL_METHOD_REGULAR] steers from anywhere on the
     * screen and [CONTROL_METHOD_ARROW_KEYS] is four separate buttons a thumb has to
     * find one at a time. A d-pad is one target that stays under the thumb, which is
     * what a fighting game asks for -- a jump-cancel is a direction and a button on the
     * same frame, and four buttons make that two aims.
     */
    internal const val CONTROL_METHOD_DPAD = "dpad"

    /**
     * How far around the d-pad's centre a thumb does not steer, in dp.
     *
     * Larger than the stick's: a d-pad's centre is a place to rest, and the sectors
     * either side of it are only 45 degrees wide, so a thumb resting on the middle
     * would otherwise report whichever direction it happened to lean.
     */
    internal const val DPAD_DEAD_ZONE_DP = 14f

    /**
     * TH07.5's own board: an integrated pad plus six action buttons, always. A
     * fighter's controls are not a danmaku's movement schemes, so the TH07.5 activity
     * passes this method whatever the shared movement setting says -- see
     * [th075Controls].
     */
    internal const val CONTROL_METHOD_TH075 = "th075"

    /** A direction the joystick can report. Diagonals are their two component bits. */
    internal enum class Direction(val keys: List<SdlKey>) {
        NONE(emptyList()),
        UP(listOf(SdlKey.KEYCODE_DPAD_UP)),
        DOWN(listOf(SdlKey.KEYCODE_DPAD_DOWN)),
        LEFT(listOf(SdlKey.KEYCODE_DPAD_LEFT)),
        RIGHT(listOf(SdlKey.KEYCODE_DPAD_RIGHT)),
        UP_LEFT(listOf(SdlKey.KEYCODE_DPAD_UP, SdlKey.KEYCODE_DPAD_LEFT)),
        UP_RIGHT(listOf(SdlKey.KEYCODE_DPAD_UP, SdlKey.KEYCODE_DPAD_RIGHT)),
        DOWN_LEFT(listOf(SdlKey.KEYCODE_DPAD_DOWN, SdlKey.KEYCODE_DPAD_LEFT)),
        DOWN_RIGHT(listOf(SdlKey.KEYCODE_DPAD_DOWN, SdlKey.KEYCODE_DPAD_RIGHT)),
    }

    /** Which screen edge an edge button sits on, or none for cluster-placed buttons. */
    internal enum class Edge { NONE, TOP, BOTTOM, LEFT, RIGHT }

    /** One on-screen button: a circle, positioned by the layout below. */
    internal class Control(
        val name: String,
        val label: String,
        val keys: List<SdlKey>,
        /** Column and row in the button cluster, 0-based. */
        val column: Int,
        val row: Int,
        /** True for the small pause button, which is positioned on its own. */
        val isCornerButton: Boolean = false,
        /** Which screen edge this button sits on (NONE = in the cluster). */
        val edge: Edge = Edge.NONE,
        /**
         * Diameter as a fraction of the biggest circle in the cluster.
         *
         * Every button ships at 1.0 -- the same size by default, as players asked for:
         * the four cluster buttons read as one set of equals, and a player who wants
         * Shoot bigger can make it so in the layout editor. The diameter is taken from
         * the button's own cell (see [baseRect]), and the cells carry the gap between
         * neighbours, so equal circles cannot overlap at any button-size setting.
         */
        val sizeFactor: Float = 1f,
        /** Which board this control belongs to; selects its geometry in [baseRect]. */
        val board: Board = Board.STANDARD,
        /**
         * True for an integrated pad (TH07.5's, and the shared board's in the dpad
         * scheme). The pad is placed and sized like a button -- so the layout editor
         * can move and resize it -- but it is never pressed as a key-holding button:
         * the view reads the direction a thumb sits in instead.
         */
        val isDpad: Boolean = false,
    )

    /**
     * The biggest circle in the cluster -- Shoot -- as a fraction of the screen's *height*.
     *
     * Sized from the height because that is the smaller dimension in landscape: a
     * layout derived from the width would put buttons the size of a fist on a tall
     * screen and a pea on a wide one. At 0.19 of a 393 dp-tall phone every button in
     * the cluster is 74 dp across, comfortably clear of the 48 dp minimum touch target.
     *
     * The cluster is then a square of four circles, 1.95 big diameters on a side, which
     * is a thumb-sized pad in the corner (0.37 of the height) rather than the band
     * across half the board that three cells and two rows used to make.
     */
    private const val CLUSTER_SIZE_FRACTION = 0.19f

    /** Gap between two neighbouring circles, as a fraction of the big diameter. */
    private const val CLUSTER_GAP_FRACTION = 0.07f

    /** Circles across and down the cluster. */
    private const val COLUMNS = 2
    private const val ROWS = 2

    /** How far the size setting may stretch the layout: 0.5x to 2x. */
    internal const val MIN_BUTTON_SCALE = 0.5f
    internal const val MAX_BUTTON_SCALE = 2f

    /**
     * Where the cluster sits by default.
     *
     * Left, because that is what this app's players asked for: the stick is the open
     * part of the screen and the buttons take the corner the thumb rests in, and on a
     * phone held two-handed the left corner is the one a right thumb cannot reach.
     * The setting still flips it for anyone who wants the other side.
     */
    internal val defaultHandedness: Handedness = Handedness.LEFT

    /** The cluster hugs its side of the screen: this much of the height as a margin. */
    private const val CLUSTER_MARGIN_FRACTION = 0.02f

    /**
     * One arrow of the d-pad's plus, as a fraction of the height.
     *
     * 0.122 of the height is 48 dp on a 393 dp-tall phone, which is the platform's
     * minimum touch target: the pad is a movement control that has to be hit without
     * looking.
     */
    private const val DPAD_SIZE_FRACTION = 0.122f

    /**
     * The gap between two arrows, as a fraction of an arrow.
     *
     * The pad reads as one control, so the arrows nearly touch: screen between the keys
     * of a d-pad is a place a thumb falls through and a direction that never gets
     * pressed. Big enough that the four rings still separate, and no more.
     */
    private const val DPAD_GAP_FRACTION = 0.10f

    /** The pause button: a small square in the top corner, clear of the cluster. */
    private const val PAUSE_SIZE_FRACTION = 0.11f
    private const val PAUSE_MARGIN_FRACTION = 0.02f

    /**
     * TH07.5's action buttons: one diameter for all six, as a fraction of the shorter
     * side. At 0.135 of a 393 dp-tall phone that is 53 dp -- over the 48 dp minimum
     * touch target, with room for the grid and the pad beside it.
     */
    private const val TH075_BUTTON_FRACTION = 0.135f

    /** Gap between two TH07.5 buttons, as a fraction of their diameter. */
    private const val TH075_GAP_FRACTION = 0.12f

    /** TH07.5's ESC/Q corner buttons, sized like the shared board's pause button. */
    private const val TH075_CORNER_FRACTION = 0.11f
    private const val TH075_CORNER_GAP_FRACTION = 0.35f

    internal val controls: List<Control> = listOf(
        // Four circles, two columns and two rows, laid out for the left hand: the big
        // Shoot and the small Auto against the outer edge where the thumb rests, Focus
        // and Bomb inboard. Mirroring for the right hand flips the columns, so the pair
        // under the thumb is always Shoot/Auto.
        Control("SHOOT", "Shoot", listOf(SdlKey.KEYCODE_Z, SdlKey.KEYCODE_S),
            column = 0, row = 0),
        Control("FOCUS", "Focus", listOf(SdlKey.KEYCODE_SHIFT_LEFT),
            column = 1, row = 0),
        // X only. This also pressed the Android gamepad button B, which looks right
        // and does nothing: both SDL2's and SDL3's Android key tables map
        // AKEYCODE_BUTTON_B to SDL_SCANCODE_UNKNOWN, so the key never reached the
        // engine. X is TH_BUTTON_BOMB by itself.
        Control("BOMB", "Bomb", listOf(SdlKey.KEYCODE_X),
            column = 1, row = 1),
        // Z and S again: AUTO repeats shoot and nothing else -- see wantedKeys. It only
        // reads the latch, so the button itself never holds a key.
        Control("AUTO", "Auto", listOf(SdlKey.KEYCODE_Z, SdlKey.KEYCODE_S),
            column = 0, row = 1),
        // Sits in the top corner, out of both thumbs' way.
        Control("PAUSE", "II", listOf(SdlKey.KEYCODE_ESCAPE),
            column = 0, row = 0, isCornerButton = true),
        // Arrow-key movement buttons (Issue #22). Shown only when the control method
        // is arrow_keys; each one holds its DPAD key while the finger is down.
        Control("DPAD_UP", "↑", listOf(SdlKey.KEYCODE_DPAD_UP),
            column = 0, row = 0, edge = Edge.TOP),
        Control("DPAD_DOWN", "↓", listOf(SdlKey.KEYCODE_DPAD_DOWN),
            column = 0, row = 0, edge = Edge.BOTTOM),
        Control("DPAD_LEFT", "←", listOf(SdlKey.KEYCODE_DPAD_LEFT),
            column = 0, row = 0, edge = Edge.LEFT),
        Control("DPAD_RIGHT", "→", listOf(SdlKey.KEYCODE_DPAD_RIGHT),
            column = 0, row = 0, edge = Edge.RIGHT),
        // The integrated pad (dpad scheme): placed and sized like a button, so the
        // layout editor can move and resize it -- the view reads the direction a
        // thumb sits in instead of holding a key. Named apart from TH07.5's pad so
        // the two boards keep independent placements in the one stored layout.
        Control("ARROWPAD", "DPAD", emptyList(),
            column = 0, row = 0, isDpad = true),
    )

    /**
     * TH07.5's own board: a fighter's controls, not a danmaku's.
     *
     * The shared board's Shoot/Focus/Bomb/Auto mean nothing in Immaterial and Missing
     * Power, whose engine reads four attack buttons, a pause key and a start key --
     * upstream's `BattleSystemInput`: buttons[0] weak attack (also menu confirm),
     * buttons[1] strong attack (also menu cancel), buttons[2] spell card, buttons[3]
     * dash, plus Escape to pause and Return as the start edge. This board presses
     * exactly those keys, laid out as the reference touch overlays draw it: six equal
     * buttons in two rows of three, ESC and Q small in the top corner, and the
     * integrated pad (the DPAD control) in the corner opposite the buttons.
     *
     * Z, X, C and S are the keys a desktop player presses (upstream's own keyboard
     * map, with S for dash as the shim has always read it). A and D are IaMP's own
     * names for the weak-attack and dash actions, so the two extra buttons are not
     * decoration: they press the same keys as Z and S, the way an arcade stick carries
     * duplicate buttons for the actions a thumb lives on.
     */
    internal val th075Controls: List<Control> = listOf(
        Control("D", "Dash", listOf(SdlKey.KEYCODE_S),
            column = 0, row = 0, board = Board.TH075),
        Control("A", "Weak", listOf(SdlKey.KEYCODE_Z),
            column = 1, row = 0, board = Board.TH075),
        Control("S", "Dash", listOf(SdlKey.KEYCODE_S),
            column = 2, row = 0, board = Board.TH075),
        Control("Z", "Weak", listOf(SdlKey.KEYCODE_Z),
            column = 0, row = 1, board = Board.TH075),
        Control("X", "Strong", listOf(SdlKey.KEYCODE_X),
            column = 1, row = 1, board = Board.TH075),
        Control("C", "Spell", listOf(SdlKey.KEYCODE_C),
            column = 2, row = 1, board = Board.TH075),
        // Pause, labeled II like the shared board's pause button -- and Start,
        // the Return edge character select and name entry read. Buttons are
        // labeled by what they do, not by their key caps; names stay key-derived
        // so stored layouts keep their placements.
        Control("ESC", "II", listOf(SdlKey.KEYCODE_ESCAPE),
            column = 0, row = 0, isCornerButton = true, board = Board.TH075),
        Control("Q", "Start", listOf(SdlKey.KEYCODE_ENTER),
            column = 1, row = 0, isCornerButton = true, board = Board.TH075),
        // The pad: placed and sized like a button (so the editor can move it), but it
        // reports eight directions instead of holding a key -- see the view.
        Control("DPAD", "DPAD", emptyList(),
            column = 0, row = 0, board = Board.TH075, isDpad = true),
    )

    /** Every control on either board, shared first: the names a stored layout may carry. */
    internal val allControls: List<Control> = controls + th075Controls

    internal fun th075Control(name: String): Control = th075Controls.first { it.name == name }

    internal fun control(name: String): Control = controls.first { it.name == name }

    /** Controls shown and hit-tested on a board. In arrow_keys mode the directional
     *  buttons are included; in regular mode they are hidden. */
    internal fun activeControls(
        includeAutoShoot: Boolean = true,
        controlMethod: String = CONTROL_METHOD_REGULAR,
        layout: TouchLayout = TouchLayout.DEFAULT,
    ): List<Control> {
        // TH07.5's board has no auto-shoot to include or exclude and no movement
        // scheme to switch: the pad is always there, and only the layout can hide a
        // button from it.
        if (controlMethod == CONTROL_METHOD_TH075) {
            return th075Controls.filter { layout.isVisible(it.name) }
        }
        val base = if (includeAutoShoot) controls else controls.filter { it.name != "AUTO" }
        val shown = when (controlMethod) {
            // The four arrow buttons, the integrated pad and the joystick are three
            // drawings of movement in the same corner of the board; only one of them
            // is ever on screen.
            CONTROL_METHOD_ARROW_KEYS -> base.filter { it.name != "ARROWPAD" }
            CONTROL_METHOD_DPAD -> base.filter { it.edge == Edge.NONE }
            else -> base.filter { it.edge == Edge.NONE && it.name != "ARROWPAD" }
        }
        // A button the player removed in the layout editor is not drawn, not
        // hit-tested, and not in the dead zone -- the whole point of hiding Focus is
        // to give the space back to the stick.
        return shown.filter { layout.isVisible(it.name) }
    }

    /** The key presses one control makes. */
    internal fun keysFor(control: Control): List<SdlKey> = control.keys

    /**
     * A latched "hold shoot" for the A button.
     *
     * The engine has no auto-fire, and holding a button with a thumb for a whole
     * stage is the main thing a touchscreen makes worse than a keyboard. A tap turns
     * it on, another tap turns it off, and the key is folded into the wanted set on
     * every sync so it survives its own button being released.
     */
    internal class AutoShoot {
        var engaged: Boolean = false
            private set

        /** Flips the latch and reports its new state. */
        fun toggle(): Boolean {
            engaged = !engaged
            return engaged
        }
    }

    /**
     * A latched toggle for the Focus button.
     *
     * Tap Focus once to stay focused (slow movement + visible hitbox) until tapped
     * again to unfocus. Keeping it latched means the player does not have to hold
     * Focus while also steering or pressing Shoot/Bomb.
     */
    internal class FocusLatch {
        var engaged: Boolean = false
            private set

        /** Flips focus on or off and reports its new state. */
        fun toggle(): Boolean {
            engaged = !engaged
            return engaged
        }

        /** Clears latched focus. */
        fun reset() {
            engaged = false
        }
    }

    /**
     * Every key that should be down, given the buttons held and the toggle latches
     * ([autoShoot] and [focusLatched]).
     *
     * Focus is driven solely by [focusLatched] (never by a finger resting on the
     * Focus circle) so the tap that turns Focus off releases Shift immediately rather
     * than waiting for the finger to lift.
     */
    internal fun wantedKeys(
        held: Set<Control>,
        autoShoot: Boolean,
        focusLatched: Boolean = false,
    ): Set<SdlKey> {
        val keys = LinkedHashSet<SdlKey>()
        for (control in held) {
            if (control.name == "FOCUS") continue
            keys.addAll(control.keys)
        }
        if (autoShoot) keys.addAll(control("AUTO").keys)
        if (focusLatched) keys.addAll(control("FOCUS").keys)
        return keys
    }

    /**
     * The button cluster's box on this board: left, top, width, height.
     *
     * Sized from the height, because that is the shorter side in landscape, but
     * clamped to the width: the game is landscape, yet the view is laid out during a
     * rotation too, and a portrait board is narrower than the cluster a tall screen
     * would ask for. Clamping here rather than in the view means the hit test, the
     * dead zone and the drawing all agree on where the buttons are.
     */
    internal fun cluster(
        width: Float,
        height: Float,
        handedness: Handedness,
        buttonScale: Float = 1f,
    ): FloatArray {
        // Sized from the *shorter* side: landscape it is the height, portrait the width,
        // so a rotation or a small window gives the same thumb-sized pad instead of one
        // a hand wide.
        val short = minOf(width, height)
        val margin = short * CLUSTER_MARGIN_FRACTION
        val scale = buttonScale.coerceIn(MIN_BUTTON_SCALE, MAX_BUTTON_SCALE)
        var big = short * CLUSTER_SIZE_FRACTION * scale
        // Narrow boards shrink the cluster rather than let it run off the edge.
        val available = width - 2f * margin
        val spanOf = { d: Float -> d * COLUMNS + d * CLUSTER_GAP_FRACTION * (COLUMNS - 1) }
        if (spanOf(big) > available && available > 0f) big *= available / spanOf(big)
        val clusterWidth = spanOf(big)
        val clusterHeight = spanOf(big)
        val clusterLeft = if (handedness == Handedness.RIGHT) width - margin - clusterWidth else margin
        // Bottom of the screen: the thumbs rest low. The pause button owns the top.
        val clusterTop = height - margin - clusterHeight
        // Fifth value: the big diameter, which every circle is a fraction of.
        return floatArrayOf(clusterLeft, clusterTop, clusterWidth, clusterHeight, big)
    }

    /**
     * Where the arrow-key pad goes: `[left, top, size, gap]` for the three-by-three plus.
     *
     * The pad has a side of its own. It defaults to the side opposite the buttons -- two
     * thumbs, one control each -- and the player can move it with [arrowPad], which is
     * what the "arrow keys on the left or right" setting stores.
     *
     * It used to take the top band of the screen, which is a corner no thumb rests in
     * and the one place a movement control is hardest to reach: it now sits in the
     * bottom corner of its side, at the height of the cluster's bottom, so both thumbs
     * work at the bottom of the phone. The only exception is the player asking for the
     * pad on the side the buttons are on: then it stacks directly above the cluster.
     *
     * The size is clamped twice: to the free half-width, so the pad never crosses the
     * middle of the board and meets the pause button coming the other way, and to the
     * space above the cluster, so a very large button size shrinks the pad rather than
     * making it overlap.
     */
    private fun padGeometry(
        width: Float,
        height: Float,
        handedness: Handedness,
        buttonScale: Float,
        arrowPad: Handedness?,
    ): FloatArray {
        val short = minOf(width, height)
        val margin = short * CLUSTER_MARGIN_FRACTION
        val scale = buttonScale.coerceIn(MIN_BUTTON_SCALE, MAX_BUTTON_SCALE)
        val side = arrowPad ?: handedness.opposite()
        val clusterBox = cluster(width, height, handedness, buttonScale)
        val clusterTop = clusterBox[1]
        val clusterWidth = clusterBox[2]

        var size = short * DPAD_SIZE_FRACTION * scale
        // A plus of three cells and the two gaps between them.
        val spanOf = { cell: Float -> 3f * cell + 2f * cell * DPAD_GAP_FRACTION }

        val stacked = side == handedness
        val freeWidth = width - 2f * margin - clusterWidth
        if (stacked || freeWidth <= margin) {
            // They share a column -- either because the player put them on one side, or
            // because the buttons are wide enough on this board to need the whole width.
            // Either way the pad has to fit in the band between the top of the screen and
            // the top of the cluster.
            val aboveCluster = (clusterTop - 2f * margin) / (3f + 2f * DPAD_GAP_FRACTION)
            if (aboveCluster > 0f) size = minOf(size, aboveCluster)
        } else {
            // Opposite sides: they only collide where the two columns meet, so the pad is
            // sized to leave the cluster its own width -- and a margin beyond it, because
            // fitting exactly is touching, and touching reads as overlap in float.
            size = minOf(size, (freeWidth - margin) / (3f + 2f * DPAD_GAP_FRACTION))
        }
        // And never taller than the screen it sits on.
        val byHeight = (height - 2f * margin) / (3f + 2f * DPAD_GAP_FRACTION)
        if (byHeight > 0f) size = minOf(size, byHeight)
        size = size.coerceAtLeast(1f)
        val span = spanOf(size)

        val left = if (side == Handedness.RIGHT) width - margin - span else margin
        val top = if (stacked) clusterTop - margin - span else height - margin - span
        return floatArrayOf(left, top, size, size * DPAD_GAP_FRACTION)
    }

    /**
     * The rectangle a control occupies on a board of [width] x [height] pixels.
     *
     * Returned as four floats so the same arithmetic serves the view's layout and
     * the hit test in [Presses]; no Android type is involved. Buttons are drawn as
     * circles inscribed in these rectangles.
     */
    internal fun rect(
        control: Control,
        width: Float,
        height: Float,
        handedness: Handedness,
        buttonScale: Float = 1f,
        arrowPad: Handedness? = null,
        layout: TouchLayout = TouchLayout.DEFAULT,
    ): FloatArray = TouchLayout.apply(
        baseRect(control, width, height, handedness, buttonScale, arrowPad),
        layout.placementOf(control.name),
        width,
        height,
    )

    /**
     * Where TH07.5's controls sit before the player's adjustments: the pad in one
     * bottom corner, six equal buttons in two rows of three in the other, ESC and Q
     * small in the top corner above the buttons. Which corner the pad takes is the
     * handedness setting's job, exactly as on the shared board -- the buttons go to
     * the hand the player picked, the pad to the other thumb, and a pinned pad side
     * ([arrowPad]) wins over both. The editor can still move any of it; the setting
     * chooses the starting corners. Everything shrinks together on a narrow board
     * so the pad and the grid never meet.
     */
    private fun th075BaseRect(
        control: Control,
        width: Float,
        height: Float,
        handedness: Handedness,
        arrowPad: Handedness?,
        buttonScale: Float,
    ): FloatArray {
        val short = minOf(width, height)
        val margin = short * CLUSTER_MARGIN_FRACTION
        val scale = buttonScale.coerceIn(MIN_BUTTON_SCALE, MAX_BUTTON_SCALE)

        // The pad takes the side opposite the buttons (or its pinned side); the two
        // corner keys sit above the buttons, at the far edge, clear of both thumbs'
        // resting places -- Q outermost, ESC beside it.
        val padSide = arrowPad ?: handedness.opposite()
        if (control.isCornerButton) {
            val size = minOf(height * TH075_CORNER_FRACTION, width * 0.18f)
            val gap = size * TH075_CORNER_GAP_FRACTION
            val left = if (padSide == Handedness.LEFT) {
                val right = width - margin
                if (control.name == "Q") right - size else right - size - gap - size
            } else {
                if (control.name == "Q") margin else margin + size + gap
            }
            return floatArrayOf(left, margin, left + size, margin + size)
        }

        // One diameter for the grid and the pad's height, shrunk until grid, pad and
        // margins fit the width with a margin to spare between pad and grid -- fitting
        // exactly is touching, and touching reads as overlap in float:
        // pad (2d+g) + margin + margin + grid (3d+2g) + margin <= width.
        var diameter = short * TH075_BUTTON_FRACTION * scale
        val fitAcross = (width - 3f * margin) / (5f + 3f * TH075_GAP_FRACTION)
        if (fitAcross > 0f) diameter = minOf(diameter, fitAcross)
        val byHeight = (height * 0.62f) / (2f + TH075_GAP_FRACTION)
        if (byHeight > 0f) diameter = minOf(diameter, byHeight)
        diameter = diameter.coerceAtLeast(1f)
        val gap = diameter * TH075_GAP_FRACTION
        val gridWidth = 3f * diameter + 2f * gap
        val gridHeight = 2f * diameter + gap

        if (control.isDpad) {
            // The pad is as tall as the grid is, so the two controls read as one row
            // of furniture along the bottom of the screen.
            val top = height - margin - gridHeight
            val left = if (padSide == Handedness.LEFT) margin else width - margin - gridHeight
            return floatArrayOf(left, top, left + gridHeight, height - margin)
        }

        val gridLeft = if (padSide == Handedness.LEFT) {
            width - margin - gridWidth
        } else {
            margin
        }
        val gridTop = height - margin - gridHeight
        val cell = diameter + gap
        val left = gridLeft + control.column * cell
        val top = gridTop + control.row * cell
        return floatArrayOf(left, top, left + diameter, top + diameter)
    }

    /**
     * The rectangle a control occupies before the player's own adjustments.
     *
     * [rect] moves, resizes and clamps this; nothing else should call it, because a
     * drawing or hit-test path that used the raw rectangle would disagree with the one
     * that did not.
     */
    private fun baseRect(
        control: Control,
        width: Float,
        height: Float,
        handedness: Handedness,
        buttonScale: Float = 1f,
        arrowPad: Handedness? = null,
    ): FloatArray {
        // TH07.5's board has its own geometry entirely; see th075BaseRect.
        if (control.board == Board.TH075) {
            return th075BaseRect(control, width, height, handedness, arrowPad, buttonScale)
        }
        if (control.isCornerButton) {
            // The pause button takes a top corner, on the side the arrow pad is *not*
            // on: two round controls competing for one corner is how the pause button
            // became awkward to press. With no pad setting that is the buttons' side,
            // which is where it has always been.
            val padSide = arrowPad ?: handedness.opposite()
            val pauseSide = padSide.opposite()
            // Same clamp as the cluster: on a board narrower than the pause button
            // would be, keep it on the board rather than off the edge.
            val size = minOf(height * PAUSE_SIZE_FRACTION, width * 0.25f)
            val margin = height * PAUSE_MARGIN_FRACTION
            val left = if (pauseSide == Handedness.RIGHT) width - margin - size else margin
            // Top of the screen, in the coordinate space the view uses (y down).
            return floatArrayOf(left, margin, left + size, margin + size)
        }
        if (control.isDpad) {
            // The integrated pad: one square where the arrow buttons would be, sized
            // and placed like a button so the layout editor can move and resize it.
            val pad = padGeometry(width, height, handedness, buttonScale, arrowPad)
            val span = 3f * pad[2] + 2f * pad[3]
            return floatArrayOf(pad[0], pad[1], pad[0] + span, pad[1] + span)
        }
        if (control.edge != Edge.NONE) {
            // The arrow-key d-pad: a plus in the bottom corner of its side.
            //
            // Its arrows never change places. The pad used to be mirrored arrow by
            // arrow to follow handedness, which put the left-pointing arrow on the
            // right of the pad -- a d-pad that points the wrong way is unusable
            // however neatly it is placed. Only the pad's own corner moves now.
            val pad = padGeometry(width, height, handedness, buttonScale, arrowPad)
            val padLeft = pad[0]
            val padTop = pad[1]
            val size = pad[2]
            val gap = pad[3]
            val span = 3f * size + 2f * gap
            val centre = padLeft + span / 2f
            val middleY = padTop + size + gap
            return when (control.edge) {
                // ↑ on top, ↓ on the bottom, ← and → either side of the middle row:
                // the shape a thumb expects from a d-pad.
                Edge.TOP -> floatArrayOf(centre - size / 2f, padTop, centre + size / 2f, padTop + size)
                Edge.BOTTOM -> floatArrayOf(centre - size / 2f, padTop + span - size, centre + size / 2f, padTop + span)
                Edge.LEFT -> floatArrayOf(padLeft, middleY, padLeft + size, middleY + size)
                Edge.RIGHT -> floatArrayOf(padLeft + span - size, middleY, padLeft + span, middleY + size)
                Edge.NONE -> floatArrayOf() // unreachable
            }
        }

        val box = cluster(width, height, handedness, buttonScale)
        val big = box[4]
        val gap = big * CLUSTER_GAP_FRACTION
        // Column and row widths come from the biggest circle in each, so a small circle
        // is centred in the space its row and column own rather than filling it.
        // Every cell is one big diameter across: the circles differ in size, not their
        // seats, so mirroring the cluster moves buttons without resizing them.
        val columnWidths = floatArrayOf(big, big)
        val rowHeights = floatArrayOf(big, big)
        // Mirrored, not slid: the cluster is laid out for the left thumb, where the
        // outer edge is the left edge and the nearest column is the first, so a
        // right-handed cluster flips the columns to keep SHOOT -- the one button held
        // for a whole stage -- under the thumb rather than at arm's length.
        val column = if (handedness == Handedness.RIGHT) {
            COLUMNS - control.column - 1
        } else {
            control.column
        }
        val row = control.row
        val cellLeft = box[0] + (if (column == 0) 0f else columnWidths[0] + gap)
        val cellTop = box[1] + (if (row == 0) 0f else rowHeights[0] + gap)
        val cellWidth = columnWidths[column]
        val cellHeight = rowHeights[row]
        val diameter = minOf(cellWidth, cellHeight, big * control.sizeFactor)
        val left = cellLeft + (cellWidth - diameter) / 2f
        val top = cellTop + (cellHeight - diameter) / 2f
        return floatArrayOf(left, top, left + diameter, top + diameter)
    }

    /** True when the point is inside the control's rectangle on that board. */
    internal fun hitTest(
        control: Control,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Handedness,
        buttonScale: Float = 1f,
        arrowPad: Handedness? = null,
        layout: TouchLayout = TouchLayout.DEFAULT,
    ): Boolean {
        val r = rect(control, width, height, handedness, buttonScale, arrowPad, layout)
        return x >= r[0] && x < r[2] && y >= r[1] && y < r[3]
    }

    /**
     * How far a thumb has to travel to reach full speed, as a fraction of the height.
     *
     * Tight enough (~22 dp on a 1080p landscape phone) that normal dodging reaches full
     * speed quickly and reversing via continuous [reanchor] feels immediate, while still
     * preserving smooth proportional speed and unrestricted 360-degree micro-dodging.
     */
    internal const val FULL_THROW_FRACTION = 0.06f

    /** Below this much travel the stick is treated as centred, in dp. */
    internal const val CENTRE_DEAD_ZONE_DP = 2.5f

    /**
     * How far past full throw the thumb must be before the stick follows, as a fraction.
     *
     * Sub-pixel at any realistic board, so it only absorbs rounding — see [reanchor].
     */
    internal const val REANCHOR_TOLERANCE = 1f / 1000f

    /**
     * The direction to walk in, as a vector scaled by how far the thumb is out.
     *
     * Returns `[x, y, magnitude]`: x to the right, y down, magnitude the fraction of
     * full speed from 0 to 1. A centred thumb is all zeroes, which the caller sends as
     * "no direction" so the player stands still rather than walking at speed zero.
     *
     * This is what replaced the eight-way enum. The engine's button model can only say
     * 45 degrees apart; a vector can say any direction, and a magnitude below 1 walks
     * proportionally slower, so a small nudge is a small movement.
     */
    internal fun vectorOf(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        height: Float,
    ): FloatArray {
        val dx = x - originX
        val dy = y - originY
        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
        // Two floors, for two different mistakes. The dp one is for a thumb that has
        // not really moved; the fraction one is for a board so short that a full throw
        // would be a few pixels, where every touch would be full tilt.
        val centre = minOf(height * CENTRE_DEAD_ZONE_DP / 360f, height * FULL_THROW_FRACTION * 0.5f)
        if (distance <= centre) return floatArrayOf(0f, 0f, 0f)

        val fullThrow = fullThrowOf(height)
        val magnitude = minOf(distance / fullThrow, 1f)
        return floatArrayOf(dx / distance * magnitude, dy / distance * magnitude, magnitude)
    }

    /** The button under the point, if any. */
    internal fun buttonAt(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Handedness,
        controlMethod: String = CONTROL_METHOD_REGULAR,
        includeAutoShoot: Boolean = true,
        buttonScale: Float = 1f,
        arrowPad: Handedness? = null,
        layout: TouchLayout = TouchLayout.DEFAULT,
    ): Control? =
        // The TH07.5 pad is a control only so the editor can move it; a thumb on it
        // steers, and is never a button press.
        activeControls(includeAutoShoot, controlMethod, layout).firstOrNull {
            !it.isDpad && hitTest(it, x, y, width, height, handedness, buttonScale, arrowPad, layout)
        }

    /**
     * True when a touch at this point should steer the player.
     *
     * Not on a button, and not within the dead zone around the cluster. [alreadySteering]
     * is the finger that already owns the joystick: it keeps steering even over a
     * button, so a thumb that dodges along the edge of the pad does not start shooting.
     * In arrow_keys mode there is no stick, so nothing steers.
     */
    internal fun steersAt(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Handedness,
        held: Set<Control>,
        controlMethod: String = CONTROL_METHOD_REGULAR,
        alreadySteering: Boolean = false,
        includeAutoShoot: Boolean = true,
        buttonScale: Float = 1f,
        arrowPad: Handedness? = null,
        layout: TouchLayout = TouchLayout.DEFAULT,
    ): Boolean {
        // Neither keyed scheme steers: the arrow keys press their own buttons and the
        // d-pad reports eight directions as keys, so an analog vector on top would
        // move the player twice.
        if (controlMethod == CONTROL_METHOD_ARROW_KEYS) return false
        if (controlMethod == CONTROL_METHOD_DPAD) return false
        // TH07.5 steers from its pad alone: an off-pad touch is a button or nothing,
        // and an analog vector under a fighter's directions would walk the wrong way.
        if (controlMethod == CONTROL_METHOD_TH075) return false
        if (alreadySteering) return true
        if (buttonAt(x, y, width, height, handedness, controlMethod, includeAutoShoot, buttonScale, arrowPad, layout) != null) {
            return false
        }
        return !inDeadZone(x, y, width, height, handedness, buttonScale, arrowPad, layout)
    }

    /** The area around the buttons where a resting thumb does not steer. */
    internal fun inDeadZone(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Handedness,
        buttonScale: Float = 1f,
        arrowPad: Handedness? = null,
        layout: TouchLayout = TouchLayout.DEFAULT,
    ): Boolean {
        // The dead zone is measured in fingers, not pixels: a fraction of the height,
        // like the layout itself, so it is the same size on every screen.
        val zone = height * DEAD_ZONE_DP / 360f

        // The same box the buttons are drawn in, so a thumb resting beside a button is
        // outside the dead zone in exactly the places the button is there. This comes
        // first because the pause corner lies inside the cluster's band: the joystick is
        // meant to be the whole screen, and only the square the pause ring draws around
        // the button is carved out of it.
        val box = cluster(width, height, handedness, buttonScale)
        if (x >= box[0] - zone && x <= box[0] + box[2] + zone && y >= box[1] - zone) return true

        if (!layout.isVisible("PAUSE")) {
            return x >= box[0] - zone && x <= box[0] + box[2] + zone && y >= box[1] - zone
        }
        val pause = rect(control("PAUSE"), width, height, handedness, buttonScale, arrowPad, layout)
        val nearPause = if (pause[0] > width / 2f) {
            x >= pause[0] - zone
        } else {
            x <= pause[0] + (pause[2] - pause[0]) + zone
        }
        return nearPause && y <= pause[3] + zone
    }

    /**
     * The direction from the stick's origin to the thumb.
     *
     * The origin is where the finger touched down, not the centre of the screen, so
     * the thumb steers from wherever it is comfortable. A press exactly on the
     * origin is [Direction.NONE].
     */
    /** The finger steering and the floating centre its 360-degree vector is measured from. */
    internal class Stick(
        val pointerId: Int,
        val originX: Float,
        val originY: Float,
    )

    /**
     * Where the stick should be measured from, given where the thumb is now.
     *
     * A stick pinned to where the thumb landed has a hard limit on how far it can throw,
     * and on a phone that limit is reached constantly: a thumb dragged to the edge of the
     * screen is still only half a screen from where it started, so it never reaches full
     * speed, and reversing means dragging all the way back across the point it started
     * on before the ship turns around.
     *
     * So when the thumb runs past full throw, the stick moves to the point exactly at full
     * throw towards it. The direction is unchanged and the speed stays at maximum -- the
     * new distance is exactly one full throw -- but the thumb is no longer pinned: pulling
     * back towards the old centre now reverses at once, and a thumb near the screen edge
     * has room to keep going.
     *
     * Returns null when the stick should stay put, which is the common case: the thumb has
     * to be *beyond* full throw, not merely at it. That is also what makes the move
     * idempotent -- afterwards the thumb is one full throw from the new centre, so asking
     * again with the thumb where it is changes nothing, and a stick that is not moving
     * cannot ratchet across the screen.
     *
     * "Beyond" carries a small tolerance, and it is not cosmetic. Computing the new centre
     * and then measuring back to the thumb rounds to within a fraction of a pixel of full
     * throw, and in single precision that fraction can land either side of it. Without the
     * tolerance a resting thumb came out one part in ten million past the line and the
     * stick "moved" on every touch event forever. A thousandth of a full throw is well
     * under a pixel on any phone, so it costs nothing and it is what actually settles.
     */
    internal fun reanchor(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        height: Float,
    ): FloatArray? {
        val dx = x - originX
        val dy = y - originY
        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
        val fullThrow = fullThrowOf(height)
        // A thousandth of a full throw: below any movement a thumb can express, and far
        // above the rounding error of computing the result and measuring back to it.
        if (distance <= fullThrow * (1f + REANCHOR_TOLERANCE)) return null
        return floatArrayOf(
            x - dx / distance * fullThrow,
            y - dy / distance * fullThrow,
        )
    }

    /**
     * How far the thumb travels to reach full speed.
     *
     * Shared with [vectorOf], because the two have to agree: if this were larger than the
     * distance [vectorOf] treats as full speed, the stick would re-anchor before the player
     * reached top speed and every drag would be slower than the last.
     */
    internal fun fullThrowOf(height: Float): Float {
        val centre = minOf(height * CENTRE_DEAD_ZONE_DP / 360f, height * FULL_THROW_FRACTION * 0.5f)
        return maxOf(height * FULL_THROW_FRACTION, centre * 2f)
    }

    /**
     * Vertical finger travel that steps the pause-menu cursor by one option, as a
     * fraction of the board's height (~27 dp on a 1080p landscape phone).
     */
    internal const val PAUSE_SCROLL_STEP_FRACTION = 0.075f

    /**
     * How long a synthetic menu pulse stays pressed (ms). Three 60 Hz frames guarantees
     * that every engine's polled `WAS_PRESSED` / `WAS_PRESSED_RAW` / `inp.pressed`
     * rising-edge check sees the key down.
     */
    internal const val PULSE_HOLD_MS = 50L

    /**
     * Minimum release window between consecutive queued menu pulses (ms), guaranteeing
     * a falling edge before the next rising edge so multi-option scrolling never merges.
     */
    internal const val PULSE_GAP_MS = 50L

    /** Minimum press duration for action buttons so fast taps are never missed at 60 Hz. */
    internal const val MIN_BUTTON_HOLD_MS = 50L

    /** Caps queued scroll pulses so a single wild touch jump never spins a menu. */
    internal const val MAX_QUEUED_PULSES = 6

    /** True for momentary action buttons whose brief taps benefit from a minimum multi-frame hold. */
    internal fun isActionButtonKey(key: SdlKey): Boolean = when (key) {
        SdlKey.KEYCODE_Z,
        SdlKey.KEYCODE_S,
        SdlKey.KEYCODE_X,
        SdlKey.KEYCODE_C,
        SdlKey.KEYCODE_ESCAPE -> true
        else -> false
    }

    /**
     * Incremental 2D scroll-to-step tracker used while an engine's pause, retry, or
     * leaderboard name-entry menu is open.
     *
     * The engines' pause and name-entry overlays advance their cursor on strict rising
     * edges of UP/DOWN/LEFT/RIGHT, so a continuously held stick direction cannot easily
     * reverse or step across a 2D on-screen keyboard grid (`A..Z`, `BS`, `END`). This
     * tracker advances its X/Y anchors on every step, emits discrete 4-way pulses as
     * the finger drags or flicks anywhere off the buttons, suppresses minor perpendicular
     * thumb wobble so swiping across a keyboard row does not accidentally jump rows, and
     * reverses immediately when the finger changes direction.
     */
    internal class MenuScroller {
        private var activePointerId: Int? = null
        private var anchorX: Float = 0f
        private var anchorY: Float = 0f

        /**
         * The thumb whose gesture began on a control, if any.
         *
         * Such a thumb is playing, not scrolling, and it stays ignored until it lifts:
         * the scroller used to re-examine each move, so a finger that pressed a button
         * and slid off it started scrolling the menu mid-press -- a jump the player
         * never asked for, right where the menu's own buttons are.
         */
        private var blockedPointerId: Int? = null

        fun onMove(
            pointerId: Int,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            handedness: Handedness,
            controlMethod: String = CONTROL_METHOD_REGULAR,
            suppressedPointerId: Int? = null,
            includeAutoShoot: Boolean = true,
            buttonScale: Float = 1f,
            arrowPad: Handedness? = null,
            layout: TouchLayout = TouchLayout.DEFAULT,
        ): List<SdlKey> {
            if (pointerId == suppressedPointerId) return emptyList()
            if (pointerId == blockedPointerId) return emptyList()
            if (activePointerId == null) {
                if (buttonAt(x, y, width, height, handedness, controlMethod, includeAutoShoot, buttonScale, arrowPad, layout) != null) {
                    blockedPointerId = pointerId
                    return emptyList()
                }
                activePointerId = pointerId
                anchorX = x
                anchorY = y
                return emptyList()
            }
            if (activePointerId != pointerId) return emptyList()

            val step = maxOf(height * PAUSE_SCROLL_STEP_FRACTION, 1f)
            val emitted = ArrayList<SdlKey>(2)
            while (emitted.size < MAX_QUEUED_PULSES) {
                val dx = x - anchorX
                val dy = y - anchorY
                val absDx = kotlin.math.abs(dx)
                val absDy = kotlin.math.abs(dy)
                if (absDx < step && absDy < step) break

                if (absDx >= absDy) {
                    if (dx > 0f) {
                        emitted.add(SdlKey.KEYCODE_DPAD_RIGHT)
                        anchorX += step
                    } else {
                        emitted.add(SdlKey.KEYCODE_DPAD_LEFT)
                        anchorX -= step
                    }
                    // Absorb slight vertical thumb arc while swiping horizontally across
                    // a keyboard row, while preserving deliberate diagonal motion.
                    if (absDy < step) anchorY = y
                } else {
                    if (dy > 0f) {
                        emitted.add(SdlKey.KEYCODE_DPAD_DOWN)
                        anchorY += step
                    } else {
                        emitted.add(SdlKey.KEYCODE_DPAD_UP)
                        anchorY -= step
                    }
                    // Absorb slight horizontal thumb wobble during vertical menu scrolling.
                    if (absDx < step) anchorX = x
                }
            }
            if (emitted.size >= MAX_QUEUED_PULSES) {
                anchorX = x
                anchorY = y
            }
            return emitted
        }

        fun onRelease(pointerId: Int) {
            if (activePointerId == pointerId) activePointerId = null
            if (blockedPointerId == pointerId) blockedPointerId = null
        }

        fun clear() {
            activePointerId = null
            blockedPointerId = null
        }
    }

    /**
     * Timed FIFO pulse queue for discrete pause-menu and keyboard navigation steps.
     *
     * Holds each directional key for [PULSE_HOLD_MS] and enforces a [PULSE_GAP_MS]
     * release window between consecutive pulses so 60 Hz polled engines observe a crisp
     * rising edge for every single scroll step, even on quick flicks lifted in <16 ms.
     */
    internal class KeyPulseQueue {
        private val pending = ArrayDeque<SdlKey>()
        private var active: SdlKey? = null
        private var activeUntilMs: Long = 0L
        private var cooldownUntilMs: Long = 0L

        fun enqueue(key: SdlKey, nowMs: Long) {
            advance(nowMs)
            // When the player reverses direction (e.g. overshot a letter on the keyboard),
            // drop stale queued steps going the opposite way so the reversal takes effect next.
            val opposite = oppositeOf(key)
            if (opposite != null && pending.isNotEmpty()) {
                pending.removeAll { it == opposite }
            }
            if (active == null && nowMs >= cooldownUntilMs && pending.isEmpty()) {
                active = key
                activeUntilMs = nowMs + PULSE_HOLD_MS
                return
            }
            if (pending.size < MAX_QUEUED_PULSES) {
                pending.addLast(key)
            }
        }

        private fun oppositeOf(key: SdlKey): SdlKey? = when (key) {
            SdlKey.KEYCODE_DPAD_LEFT -> SdlKey.KEYCODE_DPAD_RIGHT
            SdlKey.KEYCODE_DPAD_RIGHT -> SdlKey.KEYCODE_DPAD_LEFT
            SdlKey.KEYCODE_DPAD_UP -> SdlKey.KEYCODE_DPAD_DOWN
            SdlKey.KEYCODE_DPAD_DOWN -> SdlKey.KEYCODE_DPAD_UP
            else -> null
        }

        fun activeKey(nowMs: Long): SdlKey? {
            advance(nowMs)
            return active
        }

        fun nextDeadlineMs(nowMs: Long): Long? {
            advance(nowMs)
            return when {
                active != null -> activeUntilMs
                pending.isNotEmpty() -> cooldownUntilMs
                else -> null
            }
        }

        fun clear() {
            pending.clear()
            active = null
            activeUntilMs = 0L
            cooldownUntilMs = 0L
        }

        private fun advance(nowMs: Long) {
            if (active != null && nowMs >= activeUntilMs) {
                active = null
                cooldownUntilMs = nowMs + PULSE_GAP_MS
            }
            if (active == null && pending.isNotEmpty() && nowMs >= cooldownUntilMs) {
                active = pending.removeFirst()
                activeUntilMs = nowMs + PULSE_HOLD_MS
            }
        }
    }

    /**
     * Ensures brief button taps stay held across at least [MIN_BUTTON_HOLD_MS] so a
     * quick tap of Pause or Shoot is never lost between two 60 Hz engine polls.
     */
    internal class MinHoldTracker {
        private val holdUntil = LinkedHashMap<SdlKey, Long>()

        fun notePressed(key: SdlKey, nowMs: Long) {
            holdUntil[key] = nowMs + MIN_BUTTON_HOLD_MS
        }

        fun activeKeys(nowMs: Long): Set<SdlKey> {
            val out = LinkedHashSet<SdlKey>()
            val it = holdUntil.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (nowMs < entry.value) {
                    out.add(entry.key)
                } else {
                    it.remove()
                }
            }
            return out
        }

        fun nextDeadlineMs(nowMs: Long): Long? {
            var earliest: Long? = null
            val it = holdUntil.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (nowMs >= entry.value) {
                    it.remove()
                } else if (earliest == null || entry.value < earliest) {
                    earliest = entry.value
                }
            }
            return earliest
        }

        fun clear() {
            holdUntil.clear()
        }
    }

    /**
     * Which finger is where, for one board.
     *
     * Multi-touch is assumed throughout: holding shoot while steering is the
     * commonest input in the game, so a single-pointer model would drop one of them.
     * Buttons and the joystick are resolved separately, and the first finger that
     * claims the joystick keeps it until it lifts -- two thumbs must never fight over
     * the ship.
     */
    internal class Presses {
        private val byPointer = LinkedHashMap<Int, List<Control>>()
        private var stick: Stick? = null
        private val stickDirections = LinkedHashMap<Int, Direction>()
        private var suppressedPointerId: Int? = null

        /** Records where [pointerId] is now; returns the buttons it is on. */
        fun move(
            pointerId: Int,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            handedness: Handedness,
            controlMethod: String = CONTROL_METHOD_REGULAR,
            includeAutoShoot: Boolean = true,
            buttonScale: Float = 1f,
            arrowPad: Handedness? = null,
            layout: TouchLayout = TouchLayout.DEFAULT,
        ): List<Control> {
            // Only a finger that finds the joystick empty (and wasn't suppressed when
            // pause opened) can claim it.
            if (stick == null &&
                pointerId != suppressedPointerId &&
                steersAt(
                    x, y, width, height, handedness,
                    byPointer[pointerId].orEmpty().toSet(),
                    controlMethod = controlMethod,
                    includeAutoShoot = includeAutoShoot,
                    buttonScale = buttonScale,
                    arrowPad = arrowPad,
                    layout = layout,
                )
            ) {
                stick = Stick(pointerId, x, y)
            } else if (stick?.pointerId == pointerId) {
                val current = stick!!
                val moved = reanchor(current.originX, current.originY, x, y, height)
                if (moved != null) {
                    stick = Stick(pointerId, moved[0], moved[1])
                }
            }

            // A finger that owns the joystick is not on a button, even where one is:
            // dodging along the edge of the pad must not start shooting.
            val hits = if (stick?.pointerId == pointerId) {
                emptyList()
            } else {
                activeControls(includeAutoShoot, controlMethod, layout).filter {
                    !it.isDpad && hitTest(it, x, y, width, height, handedness, buttonScale, arrowPad, layout)
                }
            }
            if (hits.isEmpty()) {
                byPointer.remove(pointerId)
            } else {
                byPointer[pointerId] = hits
            }
            return hits
        }

        /**
         * Resolves only direct button hits for [pointerId], without claiming the
         * analog stick. Used while the game's pause menu is open so non-button touches
         * drive [MenuScroller] instead of continuous steering.
         */
        fun moveButtonsOnly(
            pointerId: Int,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            handedness: Handedness,
            controlMethod: String = CONTROL_METHOD_REGULAR,
            includeAutoShoot: Boolean = true,
            buttonScale: Float = 1f,
            arrowPad: Handedness? = null,
            layout: TouchLayout = TouchLayout.DEFAULT,
        ): List<Control> {
            val hits = activeControls(includeAutoShoot, controlMethod, layout).filter {
                !it.isDpad && hitTest(it, x, y, width, height, handedness, buttonScale, arrowPad, layout)
            }
            if (hits.isEmpty()) {
                byPointer.remove(pointerId)
            } else {
                byPointer[pointerId] = hits
            }
            return hits
        }

        /**
         * Drops whichever finger is currently steering until it lifts.
         *
         * Called when Pause is pressed: a thumb that was still mid-dodge must not
         * immediately carry into the pause menu and flip the cursor onto Quit, while
         * any fresh touch after Pause scrolls through the pause menu options normally.
         */
        fun suppressSteering() {
            val active = stick ?: return
            suppressedPointerId = active.pointerId
            stickDirections.remove(active.pointerId)
            stick = null
        }

        /** The pointer suppressed when Pause opened, until it lifts. */
        fun suppressedPointer(): Int? = suppressedPointerId

        /** The direction the steering finger is holding, or [Direction.NONE]. */
        fun direction(pointerId: Int, x: Float, y: Float, screenWidth: Float, deadZoneDp: Float? = null): Direction {
            val s = stick ?: return Direction.NONE
            if (s.pointerId != pointerId) return Direction.NONE
            val d = directionOf(s.originX, s.originY, x, y, screenWidth, deadZoneDp)
            if (d == Direction.NONE) stickDirections.remove(pointerId) else stickDirections[pointerId] = d
            return d
        }

        /** The direction currently held, whichever finger holds it. */
        fun heldDirection(): Direction = stickDirections.values.firstOrNull() ?: Direction.NONE

        /**
         * The finger steering, or null when none is.
         *
         * Its landing point is the stick's centre, which is why the caller needs it
         * rather than just a yes/no: a vector is measured from where the thumb went
         * down, not from where the board draws its stick graphic.
         */
        fun steering(): Stick? = stick

        /** How many fingers the board is tracking: any on the joystick plus any on buttons. */
        fun count(): Int {
            val fingers = byPointer.keys.toMutableSet()
            stick?.let { fingers.add(it.pointerId) }
            return fingers.size
        }

        fun release(pointerId: Int) {
            byPointer.remove(pointerId)
            stickDirections.remove(pointerId)
            if (stick?.pointerId == pointerId) stick = null
            if (suppressedPointerId == pointerId) suppressedPointerId = null
        }

        fun clear() {
            byPointer.clear()
            stickDirections.clear()
            stick = null
            suppressedPointerId = null
        }

        /** Every button currently held by any finger. */
        fun held(): Set<Control> = byPointer.values.flatten().toSet()
    }
}
