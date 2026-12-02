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
import org.libsdl.app.sdl2.SDLActivity

/**
 * Draws TH06's on-screen controls and turns fingers into the SDL input the engine
 * polls.
 *
 * The engine reads `SDL_GetKeyboardState()`, so a touch becomes `onNativeKeyDown` /
 * `onNativeKeyUp` on SDL's own Java glue: no new JNI, no engine patch, and no change
 * to how the game reads input. The alternative -- synthesising a game controller --
 * was rejected because the engine's controller mapping allows one action per
 * button, and the title screen and gameplay need the same button to mean different
 * things ([TouchBoard] explains the detail).
 *
 * The view is transparent and sits over SDL's surface. It only consumes touches
 * that land on a control, so the rest of the screen still reaches the engine (and a
 * future menu that wants a tap is not blocked by an invisible layer).
 */
@SuppressLint("ViewConstructor") // Only ever built by Th06GameActivity, with these arguments.
internal class TouchBoardView(context: Context) : View(context) {

    private val presses = TouchBoard.Presses()

    /** Keys this view currently holds down, so a release is always matched. */
    private val downKeys = LinkedHashSet<SdlKey>()

    private val fill = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x40, 0xFF, 0xFF, 0xFF)
        style = Paint.Style.FILL
    }

    /** Held controls are brighter: with no haptics on most phones, this is the only
     * confirmation the player gets that a press registered. */
    private val heldFill = Paint().apply {
        isAntiAlias = true
        color = Color.argb(0x80, 0xFF, 0xD0, 0x60)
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
        val rect = RectF()
        for (control in TouchBoard.controls) {
            val r = TouchBoard.rect(control, boardWidth, boardHeight)
            rect.set(r[0], r[1], r[2], r[3])
            // Inset slightly so neighbouring cells read as separate buttons while
            // the touch area stays contiguous: a finger between two cells still
            // lands on one of them rather than in a dead gap. Proportional, so a
            // small board cannot inset a cell into nothing.
            val inset = minOf(4f, rect.width() / 8f, rect.height() / 8f)
            rect.inset(inset, inset)
            canvas.drawRoundRect(rect, 18f, 18f, if (control in held) heldFill else fill)
            canvas.drawRoundRect(rect, 18f, 18f, stroke)

            label.textSize = (rect.height() * 0.34f).coerceIn(20f, 64f)
            canvas.drawText(control.label, rect.centerX(), rect.centerY() + label.textSize * 0.36f, label)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val boardWidth = width.toFloat()
        val boardHeight = height.toFloat()
        if (boardWidth <= 0f || boardHeight <= 0f) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                // Only a touch that starts on a control is the board's gesture. The
                // rest of the screen belongs to SDL, and claiming it would break any
                // future menu that wants a tap.
                if (!press(
                        event.getPointerId(index),
                        event.getX(index),
                        event.getY(index),
                        boardWidth,
                        boardHeight
                    )
                ) {
                    return false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                // Each finger is re-resolved, not just the one that moved: a finger
                // slides from one cell to another and both must be updated.
                //
                // Only once the board is already handling this gesture, though. A
                // MOVE arriving for a gesture that started elsewhere, or one that
                // returned false above and was then dispatched again, must not press
                // a key: the player would see a button light up from a drag that was
                // never theirs.
                if (presses.held().isEmpty()) return false
                for (index in 0 until event.pointerCount) {
                    press(
                        event.getPointerId(index),
                        event.getX(index),
                        event.getY(index),
                        boardWidth,
                        boardHeight
                    )
                }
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
            }
            else -> return false
        }

        invalidate()
        return true
    }

    private fun press(pointerId: Int, x: Float, y: Float, boardWidth: Float, boardHeight: Float): Boolean {
        val hits = presses.move(pointerId, x, y, boardWidth, boardHeight)
        syncKeys()
        return hits.isNotEmpty()
    }

    /**
     * Makes the SDL keyboard state match what the fingers are holding.
     *
     * Only differences are sent, so a finger that stays on one cell does not
     * re-press its key 60 times a second; SDL would treat those repeats as key-down
     * repeats and the engine's menus would scroll.
     */
    private fun syncKeys() {
        val wanted = presses.held().flatMap { TouchBoard.keysFor(it) }.toSet()

        for (key in wanted) {
            if (downKeys.add(key)) {
                SDLActivity.onNativeKeyDown(key.androidKeyCode)
            }
        }
        // Copy first: sending a key-up can synchronously drop focus and re-enter.
        for (key in downKeys.toList()) {
            if (key !in wanted) {
                downKeys.remove(key)
                SDLActivity.onNativeKeyUp(key.androidKeyCode)
            }
        }
    }

    /** Releases everything, for when the activity pauses or the board goes away. */
    fun releaseAll() {
        presses.clear()
        syncKeys()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        // Leaving the game with a finger down must not leave a key held in SDL.
        releaseAll()
        super.onDetachedFromWindow()
    }
}
