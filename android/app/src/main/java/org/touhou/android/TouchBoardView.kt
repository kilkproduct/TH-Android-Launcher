package org.touhou.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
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
) : View(context) {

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
     * True from the pause key being pressed until it is pressed again.
     *
     * That is the stretch in which a pause menu is open or opening, and the stretch in
     * which the stick must not press arrow keys -- see [TouchBoard.stickPressesArrows].
     * Tracked from the pause key rather than read from an engine, because the board cannot
     * see into either engine, and this follows the key that opens and closes the menu.
     */
    private var inMenuSession = false

    /**
     * Whether the last frame had the pause key down, so only a rising edge toggles the
     * session -- the same edge the engine's own `WAS_PRESSED` looks for.
     */
    private var pauseHeldLastFrame = false

    private val presses = TouchBoard.Presses()
    private val autoShoot = TouchBoard.AutoShoot()

    /** Keys this view currently holds down, so a release is always matched. */
    private val downKeys = LinkedHashSet<SdlKey>()

    /** Tells the engine the screen has been touched, once, so it skips the demo. */

    private val fill = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x33, 0xFF, 0xFF, 0xFF)
        style = Paint.Style.FILL
    }

    /** Held buttons are brighter: with no haptics on most phones, this is the only
     * confirmation the player gets that a press registered. */
    private val heldFill = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x80, 0xFF, 0xD0, 0x60)
        style = Paint.Style.FILL
    }

    /** Auto shoot stays lit while it is on, so the player can see why they are firing. */
    private val latchedFill = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x90, 0x80, 0xD0, 0xFF)
        style = Paint.Style.FILL
    }

    private val stroke = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x70, 0xFF, 0xFF, 0xFF)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val label = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0xC0, 0xFF, 0xFF, 0xFF)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    /** The joystick's own feedback: where the thumb landed, and how far it has moved. */
    private val stickRing = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x40, 0xFF, 0xFF, 0xFF)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val stickKnob = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x60, 0xFF, 0xFF, 0xFF)
        style = Paint.Style.FILL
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
        val boardWidth = width.toFloat()
        val boardHeight = height.toFloat()
        if (boardWidth <= 0f || boardHeight <= 0f) return

        val held = presses.held()
        drawStick(canvas, boardHeight)

        val round = RectF()
        for (control in TouchBoard.controls) {
            val r = TouchBoard.rect(control, boardWidth, boardHeight, handedness)
            if (control.isCornerButton) {
                // Square with rounded corners: it is a system key, not a game button,
                // and it has to read as different from the circles at a glance.
                round.set(r[0], r[1], r[2], r[3])
                val corner = minOf(r[2] - r[0], r[3] - r[1]) * 0.25f
                canvas.drawRoundRect(round, corner, corner, fill)
                canvas.drawRoundRect(round, corner, corner, stroke)
                label.textSize = ((r[2] - r[0]) * 0.4f).coerceIn(14f, 48f)
                canvas.drawText(
                    control.label,
                    (r[0] + r[2]) / 2f,
                    (r[1] + r[3]) / 2f + label.textSize * 0.36f,
                    label
                )
                continue
            }
            // Inscribed circle, matching [TouchBoard.rect]: a tall cell gives a big
            // circle, but never one that spills into its neighbour.
            val radius = minOf(r[2] - r[0], r[3] - r[1]) / 2f
            val cx = (r[0] + r[2]) / 2f
            val cy = (r[1] + r[3]) / 2f
            val paint = when {
                control in held -> heldFill
                control.name == "AUTO" && autoShoot.engaged -> latchedFill
                else -> fill
            }
            canvas.drawCircle(cx, cy, radius, paint)
            canvas.drawCircle(cx, cy, radius, stroke)
            label.textSize = (radius * 0.9f).coerceIn(18f, 64f)
            canvas.drawText(control.label, cx, cy + label.textSize * 0.36f, label)
        }
    }

    private fun drawStick(canvas: Canvas, boardHeight: Float) {
        val stick = presses.steering() ?: return
        // Scaled off the height like everything else, so the ring is the same size in
        // fingers on every screen.
        val reach = boardHeight * 0.10f
        canvas.drawCircle(stick.originX, stick.originY, reach, stickRing)
        canvas.drawCircle(stick.originX, stick.originY, reach * 0.28f, stickKnob)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val boardWidth = width.toFloat()
        val boardHeight = height.toFloat()
        if (boardWidth <= 0f || boardHeight <= 0f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                onTouchStarted()
                latchAutoShoot(event)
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
                } else {
                    presses.release(event.getPointerId(event.actionIndex))
                }
                syncKeys()
                // The stick is a position, not a key, so releasing the finger has to be
                // said out loud: without this the engine keeps walking in whatever
                // direction the finger was last pointing, for the rest of the stage.
                if (presses.steering() == null || inMenuSession) {
                    onStick(0f, 0f)
                } else {
                    syncStick(boardHeight, event)
                }
            }
            else -> return false
        }

        invalidate()
        return true
    }

    /**
     * Turns auto shoot over when a press lands on A.
     *
     * Only on the way down, and only on the pointer this event is about: a latch that
     * also ran on ACTION_MOVE would flip on and off while a thumb rested there, and one
     * that ran for every pointer would flip once per finger on the screen.
     */
    private fun latchAutoShoot(event: MotionEvent) {
        val index = event.actionIndex.coerceIn(0, event.pointerCount - 1)
        if (TouchBoard.hitTest(
                TouchBoard.control("AUTO"),
                event.getX(index),
                event.getY(index),
                width.toFloat(),
                height.toFloat(),
                handedness
            )
        ) {
            autoShoot.toggle()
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
        for (i in 0 until event.pointerCount) {
            val id = event.getPointerId(i)
            val x = event.getX(i)
            val y = event.getY(i)
            presses.move(id, x, y, boardWidth, boardHeight, handedness)
            presses.direction(id, x, y, boardWidth)
        }
        syncKeys()
        syncStick(boardHeight, event)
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
        val stick = presses.steering()
        if (stick == null) {
            onStick(0f, 0f)
            return
        }

        // Inside a pause menu the stick keeps its position but must not move the player:
        // the engine is showing two menu items, and anything still walking would carry on
        // behind the menu -- a stage does not stop for it.
        if (inMenuSession) {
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
    private fun syncKeys() {
        val held = presses.held()

        // A pause toggles the menu session on its rising edge, which is the same edge the
        // engine reads to open or close the menu.
        val pauseHeld = TouchBoard.control("PAUSE") in held
        if (pauseHeld && !pauseHeldLastFrame) inMenuSession = !inMenuSession
        pauseHeldLastFrame = pauseHeld

        val wanted = LinkedHashSet(TouchBoard.wantedKeys(held, autoShoot.engaged))
        if (TouchBoard.stickPressesArrows(inMenuSession)) {
            wanted.addAll(presses.heldDirection().keys)
        }

        // Ordered by the enum rather than by a set, so the order keys are pressed in is
        // deterministic: a diagonal must not sometimes press up-then-left and sometimes
        // left-then-up, because the engine reads both as its own diagonal but the log
        // would be unreadable.
        for (key in SdlKey.entries) {
            if (key in wanted && downKeys.add(key)) {
                keyDown(key.androidKeyCode)
            }
        }
        // Copy first: sending a key-up can synchronously drop focus and re-enter.
        for (key in downKeys.toList()) {
            if (key !in wanted) {
                downKeys.remove(key)
                keyUp(key.androidKeyCode)
            }
        }
    }

    /** Releases everything, for when the activity pauses or the board goes away. */
    fun releaseAll() {
        presses.clear()
        syncKeys()
        // A finger down when the app went away would otherwise leave the player
        // walking in the direction it was last pointing.
        onStick(0f, 0f)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        // Leaving the game with a finger down must not leave a key held in SDL.
        releaseAll()
        super.onDetachedFromWindow()
    }
}
