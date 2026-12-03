package org.touhou.android

import android.app.Activity
import android.graphics.Rect
import android.os.Build

/**
 * JNI callback target invoked by `libth08.so` (`src/platform/gestures.rs`) to
 * register Android system-gesture exclusion rectangles over active on-screen
 * touch controls so edge back swipes do not interrupt gameplay.
 *
 * Signature `set(Landroid/app/Activity;[I)V` must match `src/platform/gestures.rs`.
 */
object Th08GestureExclusion {
    @JvmStatic
    fun set(activity: Activity, flatRects: IntArray) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val rects = ArrayList<Rect>(flatRects.size / 4)
        var i = 0
        while (i + 3 < flatRects.size) {
            rects.add(Rect(flatRects[i], flatRects[i + 1], flatRects[i + 2], flatRects[i + 3]))
            i += 4
        }
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            activity.window?.decorView?.systemGestureExclusionRects = rects
        }
    }
}
