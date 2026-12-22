package org.touhou.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
/**
 * Draws the on-screen controls and turns fingers into the input an engine polls.
 *
 * Both engines read `SDL_GetKeyboardState()`, so a touch becomes `onNativeKeyDown` /
 * `onNativeKeyUp` on SDL's own Java glue: no new JNI for buttons, no engine patch to
 * how a game reads a key. Which glue is a subclass's business, because the two
 * engines are built against different SDL versions ([Th06TouchBoard] and
 * [Th07TouchBoard]); the difference between them is two calls and nothing else.
 *
 * [TouchBoard] holds the geometry and the rules; this class draws them and forwards
 * events.
 *
 * The view is transparent and sits over SDL's surface, and it consumes every touch:
 * the whole screen is the stick. Only the buttons and the dead zone around them do
 * something else, which is what [TouchBoard.steersAt] decides.
 */
@SuppressLint("ViewConstructor") // Only ever built by an activity, with these arguments.
internal abstract class TouchBoardView(
    context: Context,
    var handedness: TouchBoard.Handedness = TouchBoard.defaultHandedness,
    // Issue #20: touch control options
    buttonSize: Float = 1.0f,
    buttonOpacity: Float = 0.85f,
    joystickDeadZone: Float = 0.06f,
    // Issue #22: TH07.5 control method
    controlMethod: String = TouchBoard.CONTROL_METHOD_REGULAR,
    // Which side the arrow-key pad sits on; null = the side opposite the buttons.
    arrowPadSide: TouchBoard.Handedness? = null,
    // Per-title wording for a control: the same button reads "Shoot" in a danmaku
    // game and "Photo" in Shoot the Bullet. The identity default keeps every
    // existing board drawing exactly what it drew before.
    private val labelFor: (String) -> String = { it },
) : View(context) {

    /** Cached opacity-adjusted paints, recreated only when [buttonOpacity] changes. */
    private var cachedOpacity: Float = -1f
    private var cachedFill: Paint? = null
    private var cachedHeldFill: Paint? = null
    private var cachedLatchedFill: Paint? = null
    private var cachedStroke: Paint? = null
    private var cachedLabel: Paint? = null
    // The colours those paints hold at the global opacity setting, so a per-button
    // fade is a multiplication of a fixed base instead of a drift downward each frame.
    private var cachedFillColor: Int = 0
    private var cachedHeldFillColor: Int = 0
    private var cachedLatchedFillColor: Int = 0
    private var cachedStrokeColor: Int = 0
    private var cachedLabelColor: Int = 0

    /**
     * Fades a paint's own colour instead of replacing it.
     *
     * The opacity setting used to rebuild every paint as opaque white, which is why the
     * controls were white blobs laid over the game rather than the dark translucent
     * discs the screenshots in `screenshots/` show: the board is meant to sit on top of
     * a bullet-hell background without hiding it, so its colour is a dim fill and a
     * hairline ring, and the setting only scales how much of that shows.
     */
    private fun faded(base: Int, factor: Float): Int {
        val alpha = (Color.alpha(base) * factor).toInt().coerceIn(0, 0xFF)
        return Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))
    }

    private fun ensurePaints(opacity: Float) {
        if (cachedOpacity == opacity && cachedFill != null) return
        val factor = opacity.coerceIn(0.1f, 1.0f)
        cachedFillColor = faded(fill.color, factor)
        cachedHeldFillColor = faded(heldFill.color, factor)
        cachedLatchedFillColor = faded(latchedFill.color, factor)
        cachedStrokeColor = faded(stroke.color, factor)
        cachedLabelColor = faded(label.color, factor)
        cachedFill = Paint(fill).apply { color = cachedFillColor }
        cachedHeldFill = Paint(heldFill).apply { color = cachedHeldFillColor }
        cachedLatchedFill = Paint(latchedFill).apply { color = cachedLatchedFillColor }
        cachedStroke = Paint(stroke).apply {
            color = cachedStrokeColor
            strokeWidth = 1.4f * resources.displayMetrics.density
        }
        cachedLabel = Paint(label).apply { color = cachedLabelColor }
        cachedOpacity = opacity
    }

    /**
     * Button size as a fraction of the default.
     *
     * The layout is computed at this size rather than the drawing being scaled up: a
     * radius scaled at draw time grew the circles over each other and over touch areas
     * that stayed the old size, which is what made the buttons look broken and
     * mis-sized. Here the size setting moves the geometry, so what is drawn and what is
     * touchable are the same thing.
     */
    var buttonSize: Float = buttonSize.coerceIn(TouchBoard.MIN_BUTTON_SCALE, TouchBoard.MAX_BUTTON_SCALE)
        private set

    /** Button opacity as a fraction; changing rebuilds the paint cache. */
    var buttonOpacity: Float = buttonOpacity.coerceIn(0.1f, 1.0f)
        private set

    /** Joystick dead zone as a fraction of screen height; changing affects steering. */
    var joystickDeadZone: Float = joystickDeadZone.coerceIn(0.02f, 0.15f)
        private set

    /** Which movement scheme the board uses: regular analog stick or arrow-key buttons. */
    var controlMethod: String = controlMethod
        private set

    /**
     * Which side of the screen the arrow-key pad sits on, or null for "the side the
     * buttons are not on".
     *
     * The pad has a side of its own so the player can put the arrows under the thumb
     * that expects them without moving the buttons as well; the settings screen stores
     * the choice.
     */
    var arrowPadSide: TouchBoard.Handedness? = arrowPadSide
        private set

    /** Set touch control options and refresh the board. */
    internal fun setTouchOptions(
        buttonSize: Float,
        buttonOpacity: Float,
        joystickDeadZone: Float,
    ) {
        this.buttonSize = buttonSize.coerceIn(TouchBoard.MIN_BUTTON_SCALE, TouchBoard.MAX_BUTTON_SCALE)
        this.buttonOpacity = buttonOpacity.coerceIn(0.1f, 1.0f)
        this.joystickDeadZone = joystickDeadZone.coerceIn(0.02f, 0.15f)
        cachedOpacity = -1f // force paint cache rebuild
        invalidate()
    }

    /** Set the control method and refresh the board. */
    internal fun setControlMethod(method: String) {
        if (method == controlMethod) return
        controlMethod = method
        // Switching to a keyed scheme stops the analog stick; without this the last
        // vector sent would keep the player walking until the finger moves again.
        if (method == TouchBoard.CONTROL_METHOD_ARROW_KEYS ||
            method == TouchBoard.CONTROL_METHOD_DPAD ||
            method == TouchBoard.CONTROL_METHOD_TH075
        ) {
            onStick(0f, 0f)
        }
        // The pad belongs to the old scheme; a direction held under it must not
        // survive into a board that no longer draws it.
        dpadPointerId = null
        dpadDirection = TouchBoard.Direction.NONE
        invalidate()
    }

    /** Sends one synthetic key press to whichever SDL this engine was built with. */
    abstract fun keyDown(androidKeyCode: Int)

    /** Releases it. */
    abstract fun keyUp(androidKeyCode: Int)

    /**
     * Called on every touch event with the stick's current state.
     *
     * [x], [y] are a vector: x right, y down, length the fraction of full speed, or all
     * zero when nobody is steering. It carries any direction, where the arrow keys the
     * board presses carry only eight; an engine that can use it should, and one that
     * only reads keys gets them from [syncKeys] and ignores this.
     */
    protected open fun onStick(x: Float, y: Float) {}

    /**
     * Called when a finger lands on the board.
     *
     * TH06 uses it to tell its engine the player is here: the title screen starts its
     * twelve-second attract demo when it sees no input, and a player reading the menu
     * produces exactly that. Nothing shared lives here, because only one of the two
     * engines has that behaviour.
     */
    protected open fun onTouchStarted() {}

    /**
     * True while the underlying engine's pause or retry menu is active on screen.
     *
     * When true, non-button touches switch from continuous analog steering to discrete
     * vertical scroll pulses via [TouchBoard.MenuScroller] + [TouchBoard.KeyPulseQueue],
     * and latched auto-shoot is temporarily suspended so tapping Shoot always sends a
     * crisp rising edge to confirm the highlighted option.
     */
    protected open fun isInPauseMenu(): Boolean = false

    /**
     * Whether this game shows the latched AUTO shoot button. TH09 disables it because
     * auto-firing bypasses TH09's hold-to-charge mechanic.
     */
    protected open fun hasAutoShootButton(): Boolean = true

    /**
     * Optional dedicated `C`-key special button (e.g. `"Trance"` for TH13, `"Release"`
     * for TH16, `"EX"` for TH19, `"Hyper"` for TH20). Null omits the button completely.
     */
    protected open fun specialActionLabel(): String? = null

    /**
     * True while the engine consumes the continuous 360-degree stick vector exclusively
     * and synthetic 8-way `DPAD_*` keys should not be emitted alongside it (preventing
     * race-induced 8-way lurches when starting or releasing the touch stick).
     */
    protected open fun suppressStickDirectionKeys(): Boolean = false

    /**
     * Whether the last frame had the pause key down, so only a rising edge suppresses
     * any already-active steering thumb -- the same edge the engine's `WAS_PRESSED`
     * reads to open the pause menu.
     */
    private var pauseHeldLastFrame = false
    private var wasInPauseMenu = false

    private val presses = TouchBoard.Presses()
    private val autoShoot = TouchBoard.AutoShoot()
    private val focusLatch = TouchBoard.FocusLatch()
    private val menuScroller = TouchBoard.MenuScroller()
    private val pulseQueue = TouchBoard.KeyPulseQueue()
    private val minHold = TouchBoard.MinHoldTracker()

    /** Re-runs [syncKeys] when a timed scroll pulse or minimum button hold expires. */
    private val syncTickRunnable = Runnable {
        syncKeys(SystemClock.uptimeMillis())
    }

    /** Keys this view currently holds down, so a release is always matched. */
    private val downKeys = LinkedHashSet<SdlKey>()

    /** Active pointers currently pressing the optional special (`C`) button. */
    private val specialPointers = LinkedHashSet<Int>()

    /**
     * The thumb on the integrated d-pad, and the direction it is holding.
     *
     * One pointer, like the special button: the pad is a single target that stays
     * under a thumb, and a second finger landing on it is either a mistake or a
     * hand-off the release path already covers.
     */
    private var dpadPointerId: Int? = null
    private var dpadDirection: TouchBoard.Direction = TouchBoard.Direction.NONE

    /** The integrated d-pad's square: [left], [top], [side], [centre X], [centre Y]. */
    private fun dpadBox(boardWidth: Float, boardHeight: Float): FloatArray =
        if (controlMethod == TouchBoard.CONTROL_METHOD_TH075) {
            // TH07.5's pad is a layout control, so its square is the DPAD button's
            // rectangle with the player's move and resize applied -- the same square
            // the editor drags.
            val r = TouchBoard.rect(
                TouchBoard.th075Control("DPAD"), boardWidth, boardHeight,
                handedness, buttonSize, arrowPadSide, currentLayout(),
            )
            floatArrayOf(r[0], r[1], r[2] - r[0], (r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f)
        } else {
            TouchBoard.dpadGeometry(boardWidth, boardHeight, handedness, buttonSize, arrowPadSide)
        }

    /** Reusable scratch path for TH07.5's X-shaped pad, rebuilt each frame it draws. */
    private val padScratchPath = Path()

    /**
     * The plus TH07.5's pad is drawn as, upright: four arms pointing the way the
     * directions report -- up, down, left, right -- so the shape on screen is the
     * shape a thumb expects from a d-pad. The held direction is lit on the arm
     * itself (see [drawHeldArms]); nothing on this pad leans or tilts toward the
     * thumb, which is what made the last version read as a joystick.
     */
    private fun buildTh075PadPath(box: FloatArray) {
        val halfArm = 0.32f
        val verts = floatArrayOf(
            -halfArm, -1f, halfArm, -1f, halfArm, -halfArm, 1f, -halfArm,
            1f, halfArm, halfArm, halfArm, halfArm, 1f, -halfArm, 1f,
            -halfArm, halfArm, -1f, halfArm, -1f, -halfArm, -halfArm, -halfArm,
        )
        val scale = box[2] / 2f * 0.98f
        padScratchPath.reset()
        for (i in verts.indices step 2) {
            val px = box[3] + verts[i] * scale
            val py = box[4] + verts[i + 1] * scale
            if (i == 0) padScratchPath.moveTo(px, py) else padScratchPath.lineTo(px, py)
        }
        padScratchPath.close()
    }

    /**
     * Lights the arm of the held direction on TH07.5's upright plus (both arms of
     * a diagonal). The release path resets [dpadDirection] to NONE, which is what
     * un-lights it: the highlight lasts exactly as long as the thumb is down, and
     * the pad itself never moves.
     */
    private fun drawHeldArms(canvas: Canvas, box: FloatArray, paint: Paint) {
        val direction = dpadDirection
        if (direction == TouchBoard.Direction.NONE) return
        val scale = box[2] / 2f * 0.98f
        val arm = 0.32f * scale
        val cx = box[3]
        val cy = box[4]
        if (direction == TouchBoard.Direction.UP ||
            direction == TouchBoard.Direction.UP_LEFT ||
            direction == TouchBoard.Direction.UP_RIGHT
        ) {
            canvas.drawRect(cx - arm, cy - scale, cx + arm, cy, paint)
        }
        if (direction == TouchBoard.Direction.DOWN ||
            direction == TouchBoard.Direction.DOWN_LEFT ||
            direction == TouchBoard.Direction.DOWN_RIGHT
        ) {
            canvas.drawRect(cx - arm, cy, cx + arm, cy + scale, paint)
        }
        if (direction == TouchBoard.Direction.LEFT ||
            direction == TouchBoard.Direction.UP_LEFT ||
            direction == TouchBoard.Direction.DOWN_LEFT
        ) {
            canvas.drawRect(cx - scale, cy - arm, cx, cy + arm, paint)
        }
        if (direction == TouchBoard.Direction.RIGHT ||
            direction == TouchBoard.Direction.UP_RIGHT ||
            direction == TouchBoard.Direction.DOWN_RIGHT
        ) {
            canvas.drawRect(cx, cy - arm, cx + scale, cy + arm, paint)
        }
    }

    /** Scratch path and bounds for the shared pad's held-direction wedge. */
    private val padWedgePath = Path()
    private val padWedgeBounds = RectF()

    /**
     * Lights the sector of the shared d-pad square the thumb is holding. Same
     * contract as [drawHeldArms]: lit while held, dark on release, and the square
     * itself never tilts toward the thumb.
     */
    private fun drawHeldWedge(canvas: Canvas, box: FloatArray, paint: Paint) {
        val angle = when (dpadDirection) {
            TouchBoard.Direction.UP -> -90f
            TouchBoard.Direction.UP_RIGHT -> -45f
            TouchBoard.Direction.RIGHT -> 0f
            TouchBoard.Direction.DOWN_RIGHT -> 45f
            TouchBoard.Direction.DOWN -> 90f
            TouchBoard.Direction.DOWN_LEFT -> 135f
            TouchBoard.Direction.LEFT -> 180f
            TouchBoard.Direction.UP_LEFT -> -135f
            else -> return
        }
        val radius = box[2] * 0.46f
        padWedgeBounds.set(box[3] - radius, box[4] - radius, box[3] + radius, box[4] + radius)
        padWedgePath.reset()
        padWedgePath.moveTo(box[3], box[4])
        padWedgePath.arcTo(padWedgeBounds, angle - 22.5f, 45f, false)
        padWedgePath.close()
        canvas.drawPath(padWedgePath, paint)
    }

    /** Computes [left, top, right, bottom] for the optional special (`C`) button above the cluster. */
    private fun specialButtonRect(boardWidth: Float, boardHeight: Float): FloatArray? {
        if (specialActionLabel() == null) return null
        val box = TouchBoard.cluster(boardWidth, boardHeight, handedness, buttonSize)
        val margin = boardHeight * 0.02f
        // The same diameter as the cluster's buttons: the special button is one of
        // the set by default, and the size setting moves all of them together.
        val diameter = box[4].coerceIn(48f, box[2] * 0.48f)
        val left = if (handedness == TouchBoard.Handedness.RIGHT) {
            box[0] + box[2] - diameter
        } else {
            box[0]
        }
        val top = (box[1] - margin - diameter).coerceAtLeast(boardHeight * 0.16f)
        return floatArrayOf(left, top, left + diameter, top + diameter)
    }

    private fun hitSpecialButton(x: Float, y: Float, boardWidth: Float, boardHeight: Float): Boolean {
        val r = specialButtonRect(boardWidth, boardHeight) ?: return false
        val cx = (r[0] + r[2]) / 2f
        val cy = (r[1] + r[3]) / 2f
        val rad = minOf(r[2] - r[0], r[3] - r[1]) / 2f
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy <= rad * rad
    }

    /** Reusable scratch RectF for corner buttons to avoid per-frame allocations in onDraw. */
    private val roundRect = RectF()

    /** Cached visual bitmask (held buttons + latches) so steering drags skip redundant redraws. */
    private var lastVisualMask: Long = -1L

    private data class CachedControlLayout(
        val control: TouchBoard.Control,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val cx: Float,
        val cy: Float,
        val radius: Float,
        val corner: Float,
        val textSize: Float,
        val baselineOffset: Float,
    )

    private var cachedLayoutWidth: Int = -1
    private var cachedLayoutHeight: Int = -1
    private var cachedLayoutHandedness: TouchBoard.Handedness? = null
    private var cachedLayoutControlMethod: String? = null
    private var cachedLayoutButtonSize: Float = -1f
    private var cachedLayoutArrowPad: TouchBoard.Handedness? = null
    private var cachedLayoutPlacements: TouchLayout? = null
    private var cachedLayout: List<CachedControlLayout> = emptyList()

    /**
     * The player's own adjustments, read once from the settings file.
     *
     * The editor lives in the launcher, and a game activity is a separate process: the
     * board re-reads the value when it is rebuilt, so a layout edited in Settings is
     * what the next launch uses, which is the only moment it could matter.
     */
    private var layout: TouchLayout? = null

    private fun currentLayout(): TouchLayout {
        layout?.let { return it }
        val loaded = TouchPreferences.touchLayout(
            context.getSharedPreferences(TouchPreferences.FILE, Context.MODE_PRIVATE)
        )
        layout = loaded
        return loaded
    }

    /** Replaces the layout in place, for a preview or a test; null goes back to prefs. */
    internal fun setTouchLayout(next: TouchLayout?) {
        layout = next
        invalidate()
    }

    private fun ensureCachedLayout(boardWidth: Int, boardHeight: Int): List<CachedControlLayout> {
        val placements = currentLayout()
        if (boardWidth == cachedLayoutWidth &&
            boardHeight == cachedLayoutHeight &&
            handedness == cachedLayoutHandedness &&
            controlMethod == cachedLayoutControlMethod &&
            buttonSize == cachedLayoutButtonSize &&
            arrowPadSide == cachedLayoutArrowPad &&
            placements == cachedLayoutPlacements &&
            cachedLayout.isNotEmpty()
        ) {
            return cachedLayout
        }
        val w = boardWidth.toFloat()
        val h = boardHeight.toFloat()
        val controls = TouchBoard.activeControls(hasAutoShootButton(), controlMethod, placements)
        val built = ArrayList<CachedControlLayout>(controls.size)
        for (control in controls) {
            val r = TouchBoard.rect(control, w, h, handedness, buttonSize, arrowPadSide, placements)
            val rw = r[2] - r[0]
            val rh = r[3] - r[1]
            val cx = (r[0] + r[2]) / 2f
            val cy = (r[1] + r[3]) / 2f
            val radius = minOf(rw, rh) / 2f
            val corner = minOf(rw, rh) * 0.25f
            val textSize: Float
            val baselineOffset: Float
            if (control.isCornerButton) {
                textSize = (rw * 0.4f).coerceIn(14f, 48f)
                baselineOffset = textSize * 0.36f
            } else {
                val baseSize = (radius * 0.55f).coerceIn(14f, 44f)
                label.textSize = baseSize
                val maxTextWidth = radius * 1.65f
                val measured = label.measureText(labelFor(control.label))
                textSize = if (measured > maxTextWidth && measured > 0f) {
                    (baseSize * (maxTextWidth / measured)).coerceAtLeast(10f)
                } else {
                    baseSize
                }
                label.textSize = textSize
                val fm = label.fontMetrics
                baselineOffset = -(fm.ascent + fm.descent) / 2f
            }
            built += CachedControlLayout(
                control = control,
                left = r[0],
                top = r[1],
                right = r[2],
                bottom = r[3],
                cx = cx,
                cy = cy,
                radius = radius,
                corner = corner,
                textSize = textSize,
                baselineOffset = baselineOffset,
            )
        }
        cachedLayoutWidth = boardWidth
        cachedLayoutHeight = boardHeight
        cachedLayoutHandedness = handedness
        cachedLayoutControlMethod = controlMethod
        cachedLayoutButtonSize = buttonSize
        cachedLayoutArrowPad = arrowPadSide
        cachedLayoutPlacements = placements
        cachedLayout = built
        return built
    }

    private fun computeVisualMask(): Long {
        var mask = 0L
        val held = presses.held()
        val controls = TouchBoard.activeControls(hasAutoShootButton(), controlMethod, currentLayout())
        for (i in controls.indices) {
            if (controls[i] in held) {
                mask = mask or (1L shl i)
            }
        }
        if (focusLatch.engaged) mask = mask or (1L shl 40)
        if (autoShoot.engaged) mask = mask or (1L shl 41)
        if (specialPointers.isNotEmpty()) mask = mask or (1L shl 42)
        return mask
    }

    private fun invalidateIfVisualStateChanged() {
        val next = computeVisualMask()
        if (next != lastVisualMask) {
            lastVisualMask = next
            invalidate()
        }
    }

    /** Tells the engine the screen has been touched, once, so it skips the demo. */

    /** A dim disc: the game is the picture, the controls are furniture on top of it. */
    private val fill = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x5C, 0x07, 0x0A, 0x0F)
        style = Paint.Style.FILL
    }

    /** Held buttons are brighter: with no haptics on most phones, this is the only
     * confirmation the player gets that a press registered. */
    private val heldFill = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0xB4, 0xE8, 0x6A, 0x2C)
        style = Paint.Style.FILL
    }

    /** Auto shoot stays lit while it is on, so the player can see why they are firing. */
    private val latchedFill = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0xA0, 0x36, 0xC2, 0xEE)
        style = Paint.Style.FILL
    }

    private val stroke = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0xB0, 0xFF, 0xFF, 0xFF)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val label = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0xF0, 0xFF, 0xFF, 0xFF)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    init {
        // The board must still receive touches when it is on top of SDL's surface,
        // and it must not take focus from it: SDL's surface owns the keyboard and the
        // window, and stealing focus on a tap would stop the engine's own input.
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val held = presses.held()
        val items = ensureCachedLayout(width, height)
        // Issue #20: the size setting is applied by the layout, not here -- see
        // [buttonSize]. Drawing at exactly the rectangle that is hit-tested is what
        // keeps a resized board usable.
        ensurePaints(buttonOpacity)
        val fillOpaque = cachedFill ?: fill
        val heldFillOpaque = cachedHeldFill ?: heldFill
        val latchedFillOpaque = cachedLatchedFill ?: latchedFill
        val strokeOpaque = cachedStroke ?: stroke
        val labelOpaque = cachedLabel ?: label

        val placements = currentLayout()
        for (item in items) {
            val control = item.control
            // A button the player faded in the editor fades on top of the board's own
            // opacity setting, so the two multiply instead of one winning.
            val buttonFade = placements.placementOf(control.name).opacity
            fillOpaque.color = faded(cachedFillColor, buttonFade)
            heldFillOpaque.color = faded(cachedHeldFillColor, buttonFade)
            latchedFillOpaque.color = faded(cachedLatchedFillColor, buttonFade)
            strokeOpaque.color = faded(cachedStrokeColor, buttonFade)
            labelOpaque.color = faded(cachedLabelColor, buttonFade)
            if (control.isCornerButton) {
                roundRect.set(item.left, item.top, item.right, item.bottom)
                canvas.drawRoundRect(roundRect, item.corner, item.corner, fillOpaque)
                canvas.drawRoundRect(roundRect, item.corner, item.corner, strokeOpaque)
                labelOpaque.textSize = item.textSize
                canvas.drawText(labelFor(control.label), item.cx, item.cy + item.baselineOffset, labelOpaque)
                continue
            }
            // TH07.5's pad is drawn with the integrated pad below, as an X, not as a
            // button: it reports a direction, it does not hold a key.
            if (control.isDpad) continue
            val paint = when {
                control.name == "FOCUS" -> if (focusLatch.engaged) latchedFillOpaque else fillOpaque
                control in held -> heldFillOpaque
                control.name == "AUTO" && autoShoot.engaged -> latchedFillOpaque
                else -> fillOpaque
            }
            // One shape for every button: a rounded rectangle whose corner radius is
            // half its shorter side. A square cell (Focus, Auto, every arrow) is then
            // exactly a circle, and a two-column cell (Shoot, Bomb) is a pill that fits
            // the box the touch test uses -- which is why the two held buttons can be
            // wider without being drawn over their neighbours.
            roundRect.set(item.left, item.top, item.right, item.bottom)
            val corner = minOf(item.right - item.left, item.bottom - item.top) / 2f
            canvas.drawRoundRect(roundRect, corner, corner, paint)
            canvas.drawRoundRect(roundRect, corner, corner, strokeOpaque)
            labelOpaque.textSize = item.textSize
            canvas.drawText(labelFor(control.label), item.cx, item.cy + item.baselineOffset, labelOpaque)
        }

        // The integrated d-pad: one square where the arrows would be. Nothing on
        // it leans toward the thumb -- the held direction lights up on the pad
        // itself and goes dark again on release, and the hub stays dead centre.
        // The shared pad is not a layout control, so it takes the board's own
        // opacity undiluted, like the special button below; TH07.5's pad is one,
        // so its own fade applies.
        if (controlMethod == TouchBoard.CONTROL_METHOD_DPAD ||
            controlMethod == TouchBoard.CONTROL_METHOD_TH075
        ) {
            val box = dpadBox(width.toFloat(), height.toFloat())
            fillOpaque.color = cachedFillColor
            strokeOpaque.color = cachedStrokeColor
            heldFillOpaque.color = cachedHeldFillColor
            if (controlMethod == TouchBoard.CONTROL_METHOD_TH075) {
                val padFade = placements.placementOf("DPAD").opacity
                fillOpaque.color = faded(cachedFillColor, padFade)
                strokeOpaque.color = faded(cachedStrokeColor, padFade)
                heldFillOpaque.color = faded(cachedHeldFillColor, padFade)
                buildTh075PadPath(box)
                canvas.drawPath(padScratchPath, fillOpaque)
                drawHeldArms(canvas, box, heldFillOpaque)
                canvas.drawPath(padScratchPath, strokeOpaque)
            } else {
                roundRect.set(box[0], box[1], box[0] + box[2], box[1] + box[2])
                val padCorner = box[2] * 0.22f
                canvas.drawRoundRect(roundRect, padCorner, padCorner, fillOpaque)
                drawHeldWedge(canvas, box, heldFillOpaque)
                canvas.drawRoundRect(roundRect, padCorner, padCorner, strokeOpaque)
            }
            // The hub: fixed dead centre, whatever is held.
            val hubRadius = box[2] * 0.11f
            canvas.drawCircle(box[3], box[4], hubRadius, fillOpaque)
            canvas.drawCircle(box[3], box[4], hubRadius, strokeOpaque)
        }

        val specialLabel = specialActionLabel()
        val sr = specialButtonRect(width.toFloat(), height.toFloat())
        // The C button is not one the editor knows about, so it uses the board's
        // opacity undiluted.
        fillOpaque.color = cachedFillColor
        heldFillOpaque.color = cachedHeldFillColor
        strokeOpaque.color = cachedStrokeColor
        labelOpaque.color = cachedLabelColor
        if (specialLabel != null && sr != null) {
            val cx = (sr[0] + sr[2]) / 2f
            val cy = (sr[1] + sr[3]) / 2f
            val radius = minOf(sr[2] - sr[0], sr[3] - sr[1]) / 2f
            val specialPaint = if (specialPointers.isNotEmpty()) heldFillOpaque else fillOpaque
            canvas.drawCircle(cx, cy, radius, specialPaint)
            canvas.drawCircle(cx, cy, radius, strokeOpaque)
            val baseSize = (radius * 0.52f).coerceIn(12f, 38f)
            labelOpaque.textSize = baseSize
            val measured = labelOpaque.measureText(specialLabel)
            val maxW = radius * 1.65f
            val ts = if (measured > maxW && measured > 0f) (baseSize * (maxW / measured)).coerceAtLeast(10f) else baseSize
            labelOpaque.textSize = ts
            val fm = labelOpaque.fontMetrics
            canvas.drawText(specialLabel, cx, cy - (fm.ascent + fm.descent) / 2f, labelOpaque)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val boardWidth = width.toFloat()
        val boardHeight = height.toFloat()
        if (boardWidth <= 0f || boardHeight <= 0f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                onTouchStarted()
                latchToggleButtons(event)
                update(event, boardWidth, boardHeight)
            }
            MotionEvent.ACTION_MOVE -> {
                // Every finger is re-resolved, not just the one that moved: a finger
                // slides from one button to another and both must be updated.
                update(event, boardWidth, boardHeight)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                // Cancel releases every pointer: Android sends it when a system
                // gesture takes over, and a key left down would be held forever.
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    presses.clear()
                    menuScroller.clear()
                    specialPointers.clear()
                    dpadPointerId = null
                    dpadDirection = TouchBoard.Direction.NONE
                } else {
                    val pointerId = event.getPointerId(event.actionIndex)
                    presses.release(pointerId)
                    menuScroller.onRelease(pointerId)
                    specialPointers.remove(pointerId)
                    if (pointerId == dpadPointerId) {
                        dpadPointerId = null
                        dpadDirection = TouchBoard.Direction.NONE
                    }
                }
                val nowMs = SystemClock.uptimeMillis()
                syncKeys(nowMs)
                // The stick is a position, not a key, so releasing the finger has to be
                // said out loud: without this the engine keeps walking in whatever
                // direction the finger was last pointing, for the rest of the stage.
                if (wasInPauseMenu || presses.steering() == null) {
                    onStick(0f, 0f)
                } else {
                    syncStick(boardHeight, event)
                }
            }
            else -> return false
        }

        invalidateIfVisualStateChanged()
        return true
    }

    /**
     * Flips toggle buttons (Auto shoot and Focus) when a new press lands on them.
     *
     * Only on the way down, and only on the pointer this event is about: a latch that
     * also ran on ACTION_MOVE would flip on and off while a thumb rested there, and one
     * that ran for every pointer would flip once per finger on the screen.
     */
    private fun latchToggleButtons(event: MotionEvent) {
        // TH07.5's board has no latching buttons: spell and dash are held actions,
        // and the shared AUTO/FOCUS rectangles do not exist on it.
        if (controlMethod == TouchBoard.CONTROL_METHOD_TH075) return
        val index = event.actionIndex.coerceIn(0, event.pointerCount - 1)
        val x = event.getX(index)
        val y = event.getY(index)
        val boardWidth = width.toFloat()
        val boardHeight = height.toFloat()
        val placements = currentLayout()
        if (hasAutoShootButton() &&
            TouchBoard.hitTest(
                TouchBoard.control("AUTO"), x, y, boardWidth, boardHeight, handedness, buttonSize, arrowPadSide, placements
            )
        ) {
            autoShoot.toggle()
        }
        if (TouchBoard.hitTest(
                TouchBoard.control("FOCUS"), x, y, boardWidth, boardHeight, handedness, buttonSize, arrowPadSide, placements
            )
        ) {
            focusLatch.toggle()
        }
    }

    /**
     * Re-resolves every finger on the board.
     *
     * All pointers, not just the one in the action: on ACTION_POINTER_DOWN the new
     * finger arrives while the existing ones stay where they are, and their buttons
     * must stay held.
     */
    private fun update(event: MotionEvent, boardWidth: Float, boardHeight: Float) {
        if (event.pointerCount == 0) return
        val nowMs = SystemClock.uptimeMillis()
        val inPauseMenu = syncPauseMenuTransition()
        val includeAutoShoot = hasAutoShootButton()
        specialPointers.clear()
        for (i in 0 until event.pointerCount) {
            val id = event.getPointerId(i)
            val x = event.getX(i)
            val y = event.getY(i)
            if (hitSpecialButton(x, y, boardWidth, boardHeight)) {
                specialPointers.add(id)
                presses.release(id)
                menuScroller.onRelease(id)
                continue
            }
            // The integrated d-pad claims its thumb the way the special button does:
            // one finger that reports the direction it sits in, and is never a button
            // or the stick. In a pause menu it is not claimed at all -- the swipe
            // scroller owns navigation there, so a resting pad thumb scrolls like
            // any other off-button touch instead of walking the cursor.
            if (!inPauseMenu &&
                (controlMethod == TouchBoard.CONTROL_METHOD_DPAD ||
                    controlMethod == TouchBoard.CONTROL_METHOD_TH075)
            ) {
                val box = dpadBox(boardWidth, boardHeight)
                val inside = x >= box[0] && x <= box[0] + box[2] &&
                    y >= box[1] && y <= box[1] + box[2]
                if (id == dpadPointerId || (dpadPointerId == null && inside)) {
                    dpadPointerId = id
                    val next = TouchBoard.dpadDirectionOf(box[3], box[4], x, y, boardWidth)
                    if (next != dpadDirection) {
                        dpadDirection = next
                        invalidate()
                    }
                    // A thumb that slid from a button onto the pad stops holding the
                    // button; a pad thumb has never held one.
                    presses.release(id)
                    continue
                }
            }
            if (inPauseMenu) {
                presses.moveButtonsOnly(
                    id, x, y, boardWidth, boardHeight, handedness, controlMethod, includeAutoShoot,
                    buttonSize, arrowPadSide, currentLayout()
                )
                val steps = menuScroller.onMove(
                    pointerId = id,
                    x = x,
                    y = y,
                    width = boardWidth,
                    height = boardHeight,
                    handedness = handedness,
                    controlMethod = controlMethod,
                    suppressedPointerId = presses.suppressedPointer(),
                    includeAutoShoot = includeAutoShoot,
                    buttonScale = buttonSize,
                    arrowPad = arrowPadSide,
                    layout = currentLayout(),
                )
                for (step in steps) {
                    pulseQueue.enqueue(step, nowMs)
                }
            } else {
                presses.move(
                    id, x, y, boardWidth, boardHeight, handedness, controlMethod, includeAutoShoot,
                    buttonSize, arrowPadSide, currentLayout()
                )
                // Issue #20: apply the configured joystick dead zone.
                val deadZoneDp = joystickDeadZone * 100f
                presses.direction(id, x, y, boardWidth, deadZoneDp)
            }
        }
        syncKeys(nowMs)
        if (inPauseMenu) {
            onStick(0f, 0f)
        } else {
            syncStick(boardHeight, event)
        }
    }

    /**
     * Keeps menu-scrolling and analog-steering state synchronized with the engine's
     * real pause-menu flag whenever the menu opens or closes.
     */
    private fun syncPauseMenuTransition(): Boolean {
        val inPauseMenu = isInPauseMenu()
        if (inPauseMenu && !wasInPauseMenu) {
            presses.suppressSteering()
            menuScroller.clear()
            onStick(0f, 0f)
        } else if (!inPauseMenu && wasInPauseMenu) {
            menuScroller.clear()
            pulseQueue.clear()
        }
        wasInPauseMenu = inPauseMenu
        return inPauseMenu
    }

    /**
     * Hands the steering finger's position to the engine.
     *
     * The stick is re-sent on every event rather than held in a flag, because it is not
     * a key: it is a position, and a position is only true while the finger is still
     * there. When no finger owns the stick this sends a zero vector, which stops the
     * player -- and that must go out even on the event that released the finger.
     */
    private fun syncStick(boardHeight: Float, event: MotionEvent) {
        // Arrow-key mode steers with the four direction buttons, which send DPAD
        // keys through syncKeys. Sending an analog vector as well would move the
        // player twice, so the stick stays silent in that mode: one guard, every
        // title, instead of each board remembering to check.
        if (controlMethod == TouchBoard.CONTROL_METHOD_ARROW_KEYS) return
        val stick = presses.steering()
        if (stick == null) {
            onStick(0f, 0f)
            return
        }

        val index = (0 until event.pointerCount).firstOrNull { event.getPointerId(it) == stick.pointerId }
        if (index == null) {
            // The finger that owns the stick is not in this event: it lifted on an
            // earlier one. The release path already stopped the player.
            onStick(0f, 0f)
            return
        }
        val vector = TouchBoard.vectorOf(
            stick.originX,
            stick.originY,
            event.getX(index),
            event.getY(index),
            boardHeight
        )
        onStick(vector[0], vector[1])
    }

    /**
     * Makes the SDL keyboard state match what the fingers are holding.
     *
     * Only differences are sent, so a finger that stays on one button does not
     * re-press its key 60 times a second; SDL would treat those repeats as key-down
     * repeats and the engine's menus would scroll.
     */
    private fun syncKeys(nowMs: Long = SystemClock.uptimeMillis()) {
        val inPauseMenu = syncPauseMenuTransition()
        val held = presses.held()

        // On the rising edge of PAUSE, drop whichever thumb was already steering mid-dodge
        // so it cannot immediately move the pause cursor onto Quit; a fresh touch then
        // scrolls through the pause menu options normally.
        val pauseHeld = TouchBoard.control("PAUSE") in held
        if (pauseHeld && !pauseHeldLastFrame) presses.suppressSteering()
        pauseHeldLastFrame = pauseHeld

        // Suspend latched auto-shoot while the pause menu is open so KEYCODE_Z is free to
        // deliver a crisp rising edge when the player taps Shoot to confirm an option;
        // auto-shoot resumes automatically as soon as gameplay continues.
        val effectiveAutoShoot = hasAutoShootButton() && autoShoot.engaged && !inPauseMenu

        val wanted = LinkedHashSet(TouchBoard.wantedKeys(held, effectiveAutoShoot, focusLatch.engaged))
        if (specialPointers.isNotEmpty()) {
            wanted.add(SdlKey.KEYCODE_C)
        }
        wanted.addAll(minHold.activeKeys(nowMs))
        if (inPauseMenu) {
            pulseQueue.activeKey(nowMs)?.let { wanted.add(it) }
        } else if (!suppressStickDirectionKeys()) {
            wanted.addAll(presses.heldDirection().keys)
        }
        // The d-pad holds its direction as DPAD keys, the same keys the four arrow
        // buttons press, so every engine reads it through a path it already has.
        // Menus are excluded above: there the swipe scroller steps the cursor, and a
        // held pad direction would fight it for the same keys.
        if (!inPauseMenu &&
            (controlMethod == TouchBoard.CONTROL_METHOD_DPAD ||
                controlMethod == TouchBoard.CONTROL_METHOD_TH075)
        ) {
            wanted.addAll(dpadDirection.keys)
        }

        // Ordered by the enum rather than by a set, so the order keys are pressed in is
        // deterministic: a diagonal must not sometimes press up-then-left and sometimes
        // left-then-up, because the engine reads both as its own diagonal but the log
        // would be unreadable.
        for (key in SdlKey.entries) {
            if (key in wanted && downKeys.add(key)) {
                keyDown(key.androidKeyCode)
                if (TouchBoard.isActionButtonKey(key) && !(effectiveAutoShoot && key in TouchBoard.control("AUTO").keys)) {
                    minHold.notePressed(key, nowMs)
                }
            }
        }
        // Copy first: sending a key-up can synchronously drop focus and re-enter.
        for (key in downKeys.toList()) {
            if (key !in wanted) {
                downKeys.remove(key)
                keyUp(key.androidKeyCode)
            }
        }

        scheduleNextSync(nowMs)
    }

    private fun scheduleNextSync(nowMs: Long) {
        removeCallbacks(syncTickRunnable)
        val pulseDeadline = pulseQueue.nextDeadlineMs(nowMs)
        val holdDeadline = minHold.nextDeadlineMs(nowMs)
        val next = listOfNotNull(pulseDeadline, holdDeadline).minOrNull() ?: return
        val delayMs = (next - nowMs).coerceAtLeast(1L)
        postDelayed(syncTickRunnable, delayMs)
    }

    /** Releases everything, for when the activity pauses or the board goes away. */
    fun releaseAll() {
        removeCallbacks(syncTickRunnable)
        presses.clear()
        menuScroller.clear()
        pulseQueue.clear()
        minHold.clear()
        specialPointers.clear()
        dpadPointerId = null
        dpadDirection = TouchBoard.Direction.NONE
        wasInPauseMenu = false
        pauseHeldLastFrame = false
        for (key in downKeys.toList()) {
            downKeys.remove(key)
            keyUp(key.androidKeyCode)
        }
        // A finger down when the app went away would otherwise leave the player
        // walking in the direction it was last pointing.
        onStick(0f, 0f)
        lastVisualMask = -1L
        invalidate()
    }

    override fun onDetachedFromWindow() {
        // Leaving the game with a finger down must not leave a key held in SDL.
        releaseAll()
        super.onDetachedFromWindow()
    }
}
