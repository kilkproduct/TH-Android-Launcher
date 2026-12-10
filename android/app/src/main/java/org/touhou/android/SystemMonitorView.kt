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
import androidx.annotation.RequiresApi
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
    private val memFormat = DecimalFormat("0.00")

    // Metrics state
    private var cpuUsage = 0.0
    private var appRamMB = 0L
    private var totalRamMB = 0L
    private var gpuInfo = "GPU: n/a"
    private var tempC: Float? = null
    internal var fps: Float = 0f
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

    fun updateMetrics(
        cpu: Double,
        appRamMb: Long,
        totalRamMb: Long,
        gpu: String,
        temp: Float?,
        framesPerSecond: Float,
    ) {
        cpuUsage = cpu
        appRamMB = appRamMb
        totalRamMB = totalRamMb
        gpuInfo = gpu
        tempC = temp
        fps = framesPerSecond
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
            fps = frameCount.toFloat() * 1000f / (now - lastFrameTime)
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

        // CPU
        canvas.drawText("CPU:", padding, y, labelPaint)
        canvas.drawText("${format.format(cpuUsage)}%", w - padding - measureRight(valuePaint, "${format.format(cpuUsage)}%"), y, valuePaint)
        y += lineHeight

        // RAM (app)
        canvas.drawText("RAM (app):", padding, y, labelPaint)
        canvas.drawText("${memFormat.format(appRamMB / 1024.0)} MB", w - padding - measureRight(valuePaint, "${memFormat.format(appRamMB / 1024.0)} MB"), y, valuePaint)
        y += lineHeight

        // RAM (total)
        canvas.drawText("RAM (sys):", padding, y, labelPaint)
        canvas.drawText("${memFormat.format(totalRamMB / 1024.0)} MB", w - padding - measureRight(valuePaint, "${memFormat.format(totalRamMB / 1024.0)} MB"), y, valuePaint)
        y += lineHeight

        // GPU
        canvas.drawText("GPU:", padding, y, labelPaint)
        canvas.drawText(gpuInfo.take(18), w - padding - measureRight(valuePaint, gpuInfo.take(18)), y, valuePaint)
        y += lineHeight

        // Temperature (if available)
        tempC?.let { temp ->
            canvas.drawText("Temp:", padding, y, labelPaint)
            canvas.drawText("${format.format(temp)}°C", w - padding - measureRight(valuePaint, "${format.format(temp)}°C"), y, valuePaint)
            y += lineHeight
        }

        // FPS
        canvas.drawText("FPS:", padding, y, labelPaint)
        canvas.drawText("${format.format(fps)}", w - padding - measureRight(valuePaint, "${format.format(fps)}"), y, valuePaint)
    }

    private fun measureRight(paint: Paint, text: String): Float {
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        return bounds.width().toFloat()
    }

    companion object {
        /** Reads /proc/stat to estimate overall CPU usage percentage. */
        fun readCpuUsage(): Double {
            return try {
                val stat1 = readCpuStat()
                Thread.sleep(200)
                val stat2 = readCpuStat()
                val idle1 = stat1[3] + stat1[4]
                val idle2 = stat2[3] + stat2[4]
                val total1 = stat1.sum()
                val total2 = stat2.sum()
                val totalDiff = total2 - total1
                val idleDiff = idle2 - idle1
                if (totalDiff > 0) (1.0 - idleDiff.toDouble() / totalDiff) * 100.0 else 0.0
            } catch (_: Exception) {
                0.0
            }
        }

        private fun readCpuStat(): LongArray {
            val values = LongArray(5)
            RandomAccessFile("/proc/stat", "r").use { file ->
                val line = file.readLine() ?: return values
                val parts = line.split(Regex("\\s+")).drop(1).take(5)
                for ((i, p) in parts.withIndex()) {
                    values[i] = p.toLongOrNull() ?: 0L
                }
            }
            return values
        }

        /** Returns (app RAM in MB, total RAM in MB). */
        fun readRamUsage(context: Context): Pair<Long, Long> {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val totalRamMb = memInfo.totalMem / 1024 / 1024

            // App-specific RAM via process memory info
            val appRamMb = try {
                val pmi = am.getProcessMemoryInfo(intArrayOf(Process.myPid()))
                // dalvikPrivateDirty is in KB; convert to MB.
                pmi[0].dalvikPrivateDirty.toLong() / 1024
            } catch (_: Exception) {
                0L
            }

            return Pair(appRamMb, totalRamMb)
        }

        @RequiresApi(Build.VERSION_CODES.JELLY_BEAN_MR2)
        fun readGpuInfo(context: Context): String {
            return try {
                val props = java.lang.Class.forName("android.os.SystemProperties")
                val get = props.getMethod("get", String::class.java)
                val renderer = get.invoke(null, "ro.hardware.renderer") as? String
                val vendor = get.invoke(null, "ro.board.platform") as? String
                when {
                    renderer != null -> "GPU: $renderer"
                    vendor != null -> "GPU: $vendor"
                    else -> "GPU: n/a"
                }
            } catch (_: Exception) {
                "GPU: n/a"
            }
        }

        fun readTemperatureCelsius(): Float? {
            return try {
                val thermal = java.lang.Class.forName("android.os.SystemProperties")
                val getMethod = thermal.getMethod("get", java.lang.String::class.java)
                val valStr = getMethod.invoke(null, "thermal.sensor.temperature") as? String
                valStr?.toFloatOrNull()?.let { it / 10.0f }
            } catch (_: Exception) {
                null
            }
        }
    }
}
