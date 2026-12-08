package org.touhou.android

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.RequiresApi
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

    private val params = WindowManager.LayoutParams().apply {
        type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.START
        x = 20
        y = 100
        width = WindowManager.LayoutParams.WRAP_CONTENT
        height = WindowManager.LayoutParams.WRAP_CONTENT
    }

    private val metricsThread = HandlerThread("SystemMonitorMetrics").apply { start() }
    private val metricsHandler = Handler(metricsThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var running = false
    private var updateIntervalMs = 1000L

    private val metricsRunnable = Runnable {
        while (running) {
            try {
                val cpu = SystemMonitorView.readCpuUsage()
                val (appRam, totalRam) = SystemMonitorView.readRamUsage(context)
                val gpu = SystemMonitorView.readGpuInfo(context)
                val temp = SystemMonitorView.readTemperatureCelsius()
                val fps = monitorView.fps

                mainHandler.post {
                    monitorView.updateMetrics(cpu, appRam, totalRam, gpu, temp, fps)
                }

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
            windowManager.addView(monitorView, params)
            running = true
            metricsHandler.post(metricsRunnable)
        } catch (e: Exception) {
            // Overlay not permitted yet; caller should request SYSTEM_ALERT_WINDOW.
        }
    }

    fun hide() {
        running = false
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
        windowManager.updateViewLayout(monitorView, params)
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
