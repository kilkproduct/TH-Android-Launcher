package org.touhou.android

import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.os.Process
import android.util.AttributeSet
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import java.io.RandomAccessFile
import java.text.DecimalFormat

/**
 * A compact overlay view that displays live system metrics: CPU usage, RAM usage
 * used by this app, GPU/render info, and device temperature when available.
 *
 * Designed to be small and translucent so it can float over the launcher or a
 * game without obstructing gameplay. Metrics are refreshed by the host via
 * [updateMetrics] on a timer.
 */
class SystemMonitorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f
        color = Color.WHITE
        typeface = android.graphics.Typeface.MONOSPACE
    }

    private val bgPaint = Paint().apply {
        color = Color.argb(150, 20, 20, 20)
        style = android.graphics.Paint.Style.FILL
    }

    private val borderPaint = Paint().apply {
        color = Color.argb(255, 100, 100, 100)
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 1f
    }

    private val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 16f
        color = Color.argb(255, 100, 200, 255)
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f
        color = Color.argb(220, 180, 180, 180)
        typeface = android.graphics.Typeface.MONOSPACE
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15f
        color = Color.WHITE
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
    }

    private val format = DecimalFormat("0.0")

    /**
     * One measured snapshot of the device, as the overlay draws it.
     *
     * Every field is nullable where the platform cannot answer, and the view prints a
     * row only when it has something to print: a row that is always there with a
     * placeholder in it is how the old monitor looked authoritative while saying
     * nothing.
     */
    internal data class SystemMetrics(
        val cpuPercent: Double? = null,
        val appRamMb: Long? = null,
        val usedRamMb: Long? = null,
        val totalRamMb: Long? = null,
        val glEsVersion: String? = null,
        val batteryPercent: Int? = null,
        val batteryTempC: Float? = null,
        val thermalStatus: String? = null,
    )

    private var metrics = SystemMetrics()

    /** Frames per second the overlay's own window is being drawn at. */
    private var refreshHz: Float? = null
    private var frameCount = 0
    private var lastFrameTime = System.currentTimeMillis()

    /** Text sizes before scaling, so a pinch can resize without re-creating paints. */
    private val baseHeaderSize = headerPaint.textSize
    private val baseLabelSize = labelPaint.textSize
    private val baseValueSize = valuePaint.textSize

    /** 0.7×–2.0×. Changing it re-measures, so the window grows with the text. */
    private var scale = SystemMonitorLayout.DEFAULT_SCALE

    /** Called while the user drags the overlay, with the movement since the last call. */
    var onDrag: ((dx: Float, dy: Float) -> Unit)? = null

    /** Called when a drag or a pinch finishes, so the host can store the result. */
    var onGestureFinished: (() -> Unit)? = null

    /** Called while the user pinches, with the size that should be applied. */
    var onScaleChanged: ((Float) -> Unit)? = null

    private var dragging = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var pinchStartSpan = 0f
    private var pinchStartScale = SystemMonitorLayout.DEFAULT_SCALE

    private val choreographer: Choreographer? =
        if (isInEditMode) null else runCatching { Choreographer.getInstance() }.getOrNull()
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isAttachedToWindow) return
            tickFrame()
            choreographer?.postFrameCallback(this)
        }
    }

    /** Replaces the numbers on screen with a freshly measured snapshot. */
    internal fun updateMetrics(next: SystemMetrics) {
        metrics = next
        postInvalidate()
    }

    /** Resizes the overlay; the host keeps the window in step via [onScaleChanged]. */
    fun setScale(newScale: Float) {
        val clamped = SystemMonitorLayout.clampScale(newScale)
        if (clamped == scale) return
        scale = clamped
        headerPaint.textSize = baseHeaderSize * clamped
        labelPaint.textSize = baseLabelSize * clamped
        valuePaint.textSize = baseValueSize * clamped
        requestLayout()
        invalidate()
    }

    fun currentScale(): Float = scale

    fun tickFrame() {
        val now = System.currentTimeMillis()
        frameCount++
        if (now - lastFrameTime >= 1000) {
            refreshHz = frameCount.toFloat() * 1000f / (now - lastFrameTime)
            frameCount = 0
            lastFrameTime = now
            postInvalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The size follows the scale, so a pinch actually changes how much room the
        // overlay takes instead of only enlarging the text inside a fixed box.
        val density = resources.displayMetrics.density
        val desiredWidth = (SystemMonitorLayout.scaledWidthDp(scale) * density).toInt()
        val desiredHeight = (SystemMonitorLayout.scaledHeightDp(scale) * density).toInt()
        setMeasuredDimension(
            View.MeasureSpec.makeMeasureSpec(desiredWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(desiredHeight, View.MeasureSpec.EXACTLY),
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Nothing was counting frames, so the FPS row sat at 0.0 forever and the
        // overlay looked frozen even while the numbers beside it moved.
        lastFrameTime = System.currentTimeMillis()
        frameCount = 0
        choreographer?.postFrameCallback(frameCallback)
    }

    override fun onDetachedFromWindow() {
        choreographer?.removeFrameCallback(frameCallback)
        super.onDetachedFromWindow()
    }

    /**
     * Drag with one finger, resize with two.
     *
     * The window itself is moved by the host (it owns the WindowManager), so this
     * only reports the gesture. Returning true keeps the events here; the overlay is
     * a separate window, so the game underneath never sees these touches.
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                lastTouchX = event.rawX
                lastTouchY = event.rawY
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    dragging = false
                    pinchStartSpan = spanOf(event)
                    pinchStartScale = scale
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val next = SystemMonitorLayout.pinchedScale(
                        pinchStartScale,
                        pinchStartSpan,
                        spanOf(event),
                    )
                    if (next != scale) {
                        setScale(next)
                        onScaleChanged?.invoke(next)
                    }
                } else if (dragging) {
                    val dx = event.rawX - lastTouchX
                    val dy = event.rawY - lastTouchY
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    if (dx != 0f || dy != 0f) onDrag?.invoke(dx, dy)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                onGestureFinished?.invoke()
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount <= 2) onGestureFinished?.invoke()
            }
        }
        return true
    }

    private fun spanOf(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        val dx = event.getX(0) - event.getX(1)
        val dy = event.getY(0) - event.getY(1)
        return kotlin.math.hypot(dx, dy)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()

        // Background
        canvas.drawRoundRect(0f, 0f, w, h, 8f, 8f, bgPaint)
        canvas.drawRoundRect(0f, 0f, w, h, 8f, 8f, borderPaint)

        val padding = 10f * scale
        val lineHeight = 20f * scale
        var y = padding + headerPaint.textSize

        // Header
        canvas.drawText("Dev Monitor", padding, y, headerPaint)
        y += lineHeight + 4f

        // Every row is a measurement. A row with nothing behind it is not drawn at all,
        // which is why the monitor can be shorter on one device than another -- and why
        // nothing on it is ever a placeholder.
        val rows = buildList {
            metrics.cpuPercent?.let { add("CPU" to "${format.format(it)}%") }
            metrics.appRamMb?.let { add("App RAM" to "${it} MB") }
            metrics.usedRamMb?.let { used ->
                val total = metrics.totalRamMb
                add(
                    "Sys RAM" to if (total != null && total > 0L) {
                        "${format.format(used / 1024.0)}/${format.format(total / 1024.0)} GB"
                    } else {
                        "$used MB"
                    },
                )
            }
            metrics.glEsVersion?.let { add("GL ES" to it) }
            metrics.batteryPercent?.let { percent ->
                val temp = metrics.batteryTempC
                add(
                    "Battery" to if (temp != null) {
                        "$percent% ${format.format(temp)}°C"
                    } else {
                        "$percent%"
                    },
                )
            }
            metrics.thermalStatus?.let { add("Thermal" to it) }
            // Not "FPS": this is the overlay's own frame rate, and a separate window
            // cannot see the game's. Labelling it FPS was the false claim that made the
            // whole monitor look untrustworthy.
            SystemMonitorMetrics.refreshLabel(refreshHz)?.let { add("Refresh" to it) }
        }

        for ((label, value) in rows) {
            canvas.drawText(label, padding, y, labelPaint)
            val shown = value.take(20)
            canvas.drawText(shown, w - padding - measureRight(valuePaint, shown), y, valuePaint)
            y += lineHeight
        }
    }

    private fun measureRight(paint: Paint, text: String): Float {
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        return bounds.width().toFloat()
    }

    // Internal because it hands out [SystemMonitorMetrics], which is this module's own
    // arithmetic: a public member cannot expose an internal type.
    internal companion object {
        /**
         * One `/proc/stat` sample of the whole CPU.
         *
         * Read at the top of every tick and compared with the previous one, so the
         * percentage covers the second that just passed. The old reader slept 200 ms in
         * the middle of the loop to make its two samples, which blocked the metrics
         * thread for a fifth of every second and still reported a rate that was not the
         * interval it claimed to describe.
         */
        fun readCpuTimes(): SystemMonitorMetrics.CpuTimes? = try {
            RandomAccessFile("/proc/stat", "r").use { file ->
                SystemMonitorMetrics.parseCpuTimes(file.readLine())
            }
        } catch (_: Exception) {
            null
        }

        /**
         * This process's memory in MB: total PSS, which counts the native allocations
         * the game actually makes.
         *
         * `dalvikPrivateDirty` -- what this used to report -- is the Java heap, and on
         * this app it is a rounding error next to the engine's textures and assets.
         */
        fun readAppPssMb(context: Context): Long? = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = am.getProcessMemoryInfo(intArrayOf(Process.myPid()))
            if (info.isEmpty()) null else info[0].totalPss.toLong() / 1024L
        } catch (_: Exception) {
            null
        }

        /** Device memory: (used MB, total MB), from the platform's own accounting. */
        fun readSystemRam(context: Context): Pair<Long?, Long?>? = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val total = SystemMonitorMetrics.toMb(info.totalMem)
            val used = SystemMonitorMetrics.usedRamMb(info.totalMem, info.availMem)
            if (total <= 0L) null else used to total
        } catch (_: Exception) {
            null
        }

        /** The device's advertised OpenGL ES version, e.g. "3.2". */
        fun readGlEsVersion(context: Context): String? = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            SystemMonitorMetrics.glEsVersionLabel(am.deviceConfigurationInfo.glEsVersion)
        } catch (_: Exception) {
            null
        }

        /**
         * Battery charge and temperature from the sticky battery broadcast.
         *
         * Registered with a null receiver on purpose: the system keeps the last
         * broadcast, and reading it costs nothing and needs no unregister. These are
         * the only temperature readings Android offers every app -- the battery sensor --
         * which is why the row says "Battery" and not "SoC".
         */
        @Suppress("UnspecifiedRegisterReceiverFlag")
        fun readBattery(context: Context): Pair<Int?, Float?> = try {
            val filter = android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(null, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(null, filter)
            }
            if (intent == null) {
                null to null
            } else {
                val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
                val percent = when {
                    level < 0 || scale <= 0 -> null
                    else -> (level * 100f / scale).toInt().coerceIn(0, 100)
                }
                val temp = SystemMonitorMetrics.batteryTemperatureCelsius(
                    intent.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1),
                )
                percent to temp
            }
        } catch (_: Exception) {
            null to null
        }

        /**
         * The platform's thermal throttling state (API 29+), or null where it is not
         * available.
         *
         * This is the number that explains a game dropping frames on a phone, and it is
         * a real measurement rather than the missing `thermal.sensor.temperature`
         * property the old row looked for.
         */
        fun readThermalStatus(context: Context): String? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            return try {
                val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                @Suppress("DEPRECATION")
                SystemMonitorMetrics.thermalStatusName(power.currentThermalStatus)
            } catch (_: Exception) {
                null
            }
        }
    }
}
