package org.touhou.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pure JVM-testable sampling math for cover art decoding.
 */
internal object PosterDecodeMath {
    /**
     * Computes the largest power-of-two [BitmapFactory.Options.inSampleSize] that
     * keeps both decoded dimensions at least as large as [reqWidth] and [reqHeight].
     */
    fun computeSampleSize(srcWidth: Int, srcHeight: Int, reqWidth: Int, reqHeight: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || reqWidth <= 0 || reqHeight <= 0) {
            return 1
        }
        var sample = 1
        val halfWidth = srcWidth / 2
        val halfHeight = srcHeight / 2
        while (halfWidth / sample >= reqWidth && halfHeight / sample >= reqHeight) {
            sample *= 2
        }
        return sample
    }
}

/**
 * Off-main-thread LRU cache for TH06-TH20 cover artwork.
 *
 * Decoding full-resolution ARGB_8888 drawables synchronously inside Compose
 * HorizontalPager and LazyRow stalls the UI thread on every swipe. Instead:
 * - Cover art is opaque, so RGB_565 cuts texture memory and upload bandwidth in half.
 * - Bottom-strip thumbnails decode downsampled to ~128px (~32 KB each).
 * - Full-screen stage covers keep a small 6-entry LRU and prewarm adjacent pages.
 */
internal object PosterBitmapCache {
    private const val STAGE_MAX_EDGE_PX = 640
    private const val THUMB_MAX_EDGE_PX = 128

    private val stageCache = LruCache<Int, ImageBitmap>(6)
    private val thumbCache = LruCache<Int, ImageBitmap>(20)

    fun getCached(@DrawableRes resId: Int, thumbnail: Boolean): ImageBitmap? {
        val cache = if (thumbnail) thumbCache else stageCache
        return synchronized(cache) { cache.get(resId) }
    }

    suspend fun load(
        context: Context,
        @DrawableRes resId: Int,
        thumbnail: Boolean,
    ): ImageBitmap? {
        getCached(resId, thumbnail)?.let { return it }
        val appContext = context.applicationContext
        val decoded = withContext(Dispatchers.IO) {
            decodeResourceBitmap(
                context = appContext,
                resId = resId,
                targetEdgePx = if (thumbnail) THUMB_MAX_EDGE_PX else STAGE_MAX_EDGE_PX,
            )
        } ?: return null

        val cache = if (thumbnail) thumbCache else stageCache
        synchronized(cache) {
            cache.put(resId, decoded)
        }
        return decoded
    }

    suspend fun prewarm(
        context: Context,
        @DrawableRes resIds: List<Int>,
        thumbnail: Boolean,
    ) {
        val appContext = context.applicationContext
        for (resId in resIds) {
            if (getCached(resId, thumbnail) == null) {
                load(appContext, resId, thumbnail)
            }
        }
    }

    private fun decodeResourceBitmap(
        context: Context,
        @DrawableRes resId: Int,
        targetEdgePx: Int,
    ): ImageBitmap? {
        val resources = context.resources
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inScaled = false
        }
        BitmapFactory.decodeResource(resources, resId, bounds)
        val sampleSize = PosterDecodeMath.computeSampleSize(
            srcWidth = bounds.outWidth,
            srcHeight = bounds.outHeight,
            reqWidth = targetEdgePx,
            reqHeight = targetEdgePx,
        )
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
            inScaled = false
        }
        return BitmapFactory.decodeResource(resources, resId, opts)?.asImageBitmap()
    }
}

@Composable
internal fun rememberPosterBitmap(
    @DrawableRes resId: Int,
    thumbnail: Boolean,
): ImageBitmap? {
    val context = LocalContext.current
    val initial = remember(resId, thumbnail) { PosterBitmapCache.getCached(resId, thumbnail) }
    val bitmap by produceState(initialValue = initial, key1 = resId, key2 = thumbnail) {
        if (value == null) {
            value = PosterBitmapCache.load(context, resId, thumbnail)
        }
    }
    return bitmap
}
