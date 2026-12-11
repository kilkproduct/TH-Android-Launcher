package org.touhou.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.ContextCompat

/**
 * Manages a floating system monitor overlay window using WindowManager.
 *
 * The overlay shows CPU, RAM, GPU, temperature and FPS. It requires the
 * SYSTEM_ALERT_WINDOW permission, which is requested at runtime.
 *
 * Metrics are collected on a background handler thread and pushed to the view
 * on the main thread at ~1 Hz.
 */
class SystemMonitorManager private constructor(
    private val context: Context,
    private val windowManager: WindowManager,
    private val monitorView: SystemMonitorView,
) {

    private val preferences: SharedPreferences =
        context.getSharedPreferences(TouchPreferences.FILE, Context.MODE_PRIVATE)

    private val params = WindowManager.LayoutParams().apply {
        type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
        format = PixelFormat.TRANSLUCENT
        // FLAG_NOT_FOCUSABLE keeps the game's keyboard focus; the window is still
        // touchable, which is what makes dragging and pinching possible at all.
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.START
        x = TouchPreferences.developerMonitorX(preferences)
        y = TouchPreferences.developerMonitorY(preferences)
        width = WindowManager.LayoutParams.WRAP_CONTENT
        height = WindowManager.LayoutParams.WRAP_CONTENT
    }

    private val metricsThread = HandlerThread("SystemMonitorMetrics").apply { start() }
    private val metricsHandler = Handler(metricsThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Written by the gestures on the main thread, read by the metrics thread. */
    @Volatile private var running = false

    /**
     * Bumped every time the overlay is shown or hidden.
     *
     * The loop sleeps for a second between samples, so a monitor switched off and
     * straight back on would leave the old loop asleep, wake it into a world where
     * `running` is true again, and end up with two loops posting metrics. The loop
     * now belongs to the session that started it.
     */
    @Volatile private var session = 0
    private var updateIntervalMs = 1000L

    /**
     * The previous CPU sample, so each tick can report the interval that just passed
     * rather than a rate invented from a two-hundred-millisecond sleep.
     */
    private var previousCpu: SystemMonitorMetrics.CpuTimes? = null

    private val metricsRunnable = Runnable {
        val mine = session
        previousCpu = null
        while (running && mine == session) {
            try {
                // CPU first: the delta is against the sample the last tick took.
                val cpuNow = SystemMonitorView.readCpuTimes()
                val cpuPercent = cpuNow?.let { SystemMonitorMetrics.cpuUsagePercent(previousCpu, it) }
                previousCpu = cpuNow

                val (usedRam, totalRam) = SystemMonitorView.readSystemRam(context) ?: (null to null)
                val (batteryPercent, batteryTemp) = SystemMonitorView.readBattery(context)

                val snapshot = SystemMonitorView.SystemMetrics(
                    cpuPercent = cpuPercent,
                    appRamMb = SystemMonitorView.readAppPssMb(context),
                    usedRamMb = usedRam,
                    totalRamMb = totalRam,
                    glEsVersion = SystemMonitorView.readGlEsVersion(context),
                    batteryPercent = batteryPercent,
                    batteryTempC = batteryTemp,
                    thermalStatus = SystemMonitorView.readThermalStatus(context),
                )

                mainHandler.post { monitorView.updateMetrics(snapshot) }

                Thread.sleep(updateIntervalMs)
            } catch (_: InterruptedException) {
                running = false
            } catch (_: Exception) {
                // Swallow transient errors; keep the monitor alive.
                Thread.sleep(updateIntervalMs)
            }
        }
    }

    fun show() {
        if (running) return
        try {
            applyStoredLayout()
            wireGestures()
            windowManager.addView(monitorView, params)
            running = true
            session++
            metricsHandler.removeCallbacks(metricsRunnable)
            metricsHandler.post(metricsRunnable)
        } catch (e: Exception) {
            // Overlay not permitted yet; caller should request SYSTEM_ALERT_WINDOW.
        }
    }

    fun hide() {
        running = false
        session++
        metricsHandler.removeCallbacks(metricsRunnable)
        try {
            windowManager.removeView(monitorView)
        } catch (_: Exception) {
            // Already removed.
        }
    }

    fun isRunning(): Boolean = running

    fun setPosition(x: Int, y: Int) {
        params.x = x
        params.y = y
        try {
            windowManager.updateViewLayout(monitorView, params)
        } catch (_: IllegalArgumentException) {
            // The view is not attached yet; the next layout uses params as they are.
        }
    }

    /** Resizes the overlay and keeps the window in step with it. */
    fun setScale(scale: Float) {
        monitorView.setScale(scale)
        try {
            windowManager.updateViewLayout(monitorView, params)
        } catch (_: IllegalArgumentException) {
            // Not attached yet.
        }
    }

    /** Restores the size and corner the player left the overlay in. */
    private fun applyStoredLayout() {
        params.x = TouchPreferences.developerMonitorX(preferences)
        params.y = TouchPreferences.developerMonitorY(preferences)
        monitorView.setScale(TouchPreferences.developerMonitorScale(preferences))
    }

    private fun wireGestures() {
        monitorView.onDrag = { dx, dy ->
            val (x, y) = SystemMonitorLayout.draggedTo(params.x, params.y, dx, dy)
            setPosition(x, y)
        }
        monitorView.onScaleChanged = { scale -> setScale(scale) }
        monitorView.onGestureFinished = {
            // Stored on release rather than on every move: a drag is dozens of
            // events and none of the intermediate ones are worth keeping.
            preferences.edit()
                .putInt(TouchPreferences.DEVELOPER_MONITOR_X, params.x)
                .putInt(TouchPreferences.DEVELOPER_MONITOR_Y, params.y)
                .putFloat(TouchPreferences.DEVELOPER_MONITOR_SCALE, monitorView.currentScale())
                .apply()
        }
    }

    companion object {
        private var instance: SystemMonitorManager? = null

        fun init(activity: Activity): SystemMonitorManager {
            return synchronized(this) {
                instance ?: run {
                    val context = activity.applicationContext
                    val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                    val view = SystemMonitorView(context)
                    instance = SystemMonitorManager(context, wm, view)
                    instance!!
                }
            }
        }

        fun getInstance(): SystemMonitorManager? = instance

        fun hasOverlayPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                android.provider.Settings.canDrawOverlays(context)
            } else {
                ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.SYSTEM_ALERT_WINDOW
                ) == PackageManager.PERMISSION_GRANTED
            }
        }

        fun requestOverlayPermission(activity: Activity, launcher: ActivityResultLauncher<Intent>) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (!android.provider.Settings.canDrawOverlays(activity)) {
                    val intent = Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:${activity.packageName}"))
                    launcher.launch(intent)
                }
            }
        }
    }
}
