package com.mysmsapp.privatesms

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier

internal const val DEFAULT_AVATAR_TARGET_PX = 144
private const val AVATAR_CACHE_MAX_ENTRIES = 64

/**
 * Bounded in-memory LRU cache and downsampling decoder for inbox contact avatar thumbnails.
 * Prevents repeated `ContentResolver` I/O and full-resolution bitmap allocations during LazyColumn scrolling.
 */
internal object InboxAvatarBitmapCache {
    private val cache = LruCache<String, ImageBitmap>(AVATAR_CACHE_MAX_ENTRIES)

    init {
        DatabaseDataErasureNotifier.registerListener {
            clear()
        }
    }

    fun get(
        uriString: String,
        targetSizePx: Int = DEFAULT_AVATAR_TARGET_PX,
    ): ImageBitmap? = cache.get(cacheKey(uriString, targetSizePx))

    fun put(
        uriString: String,
        bitmap: ImageBitmap,
        targetSizePx: Int = DEFAULT_AVATAR_TARGET_PX,
    ) {
        cache.put(cacheKey(uriString, targetSizePx), bitmap)
    }

    fun clear() {
        cache.evictAll()
    }

    fun decodeAndCache(
        context: Context,
        uriString: String,
        targetSizePx: Int = DEFAULT_AVATAR_TARGET_PX,
    ): ImageBitmap? {
        val safeTarget = targetSizePx.coerceAtLeast(1)
        get(uriString, safeTarget)?.let { return it }
        val decoded = decodeDownsampledBitmap(context, uriString, safeTarget) ?: return null
        put(uriString, decoded, safeTarget)
        return decoded
    }

    private fun cacheKey(
        uriString: String,
        targetSizePx: Int,
    ): String = "$uriString@$targetSizePx"
}

internal fun calculateAvatarSampleSize(
    sourceWidth: Int,
    sourceHeight: Int,
    reqWidth: Int,
    reqHeight: Int,
): Int {
    val hasValidSource = sourceWidth > 0 && sourceHeight > 0
    val hasValidTarget = reqWidth > 0 && reqHeight > 0
    if (!hasValidSource || !hasValidTarget) {
        return 1
    }
    var inSampleSize = 1
    val halfWidth = sourceWidth / 2
    val halfHeight = sourceHeight / 2
    while (halfWidth / inSampleSize >= reqWidth && halfHeight / inSampleSize >= reqHeight) {
        inSampleSize *= 2
    }
    return inSampleSize
}

private fun decodeDownsampledBitmap(
    context: Context,
    uriString: String,
    targetSizePx: Int,
): ImageBitmap? {
    val uri = runCatching { uriString.toUri() }.getOrNull() ?: return null
    val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOptions)
        }
    }
    val sampleSize =
        calculateAvatarSampleSize(
            sourceWidth = boundsOptions.outWidth,
            sourceHeight = boundsOptions.outHeight,
            reqWidth = targetSizePx,
            reqHeight = targetSizePx,
        )
    val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)?.asImageBitmap()
        }
    }.getOrNull()
}
