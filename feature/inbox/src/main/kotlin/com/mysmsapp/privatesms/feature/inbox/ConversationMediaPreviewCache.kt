package com.mysmsapp.privatesms.feature.inbox

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.roundToInt

internal const val VIDEO_POSTER_MAX_DIMENSION_PX = 640
internal const val CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX = 128

private const val BYTES_PER_KIB = 1024
private const val FALLBACK_BYTES_PER_PIXEL = 4
private const val MIN_VIDEO_POSTER_CACHE_KIB = 4 * 1024
private const val MAX_VIDEO_POSTER_CACHE_KIB = 16 * 1024
private const val HEAP_MEMORY_FRACTION_DIVISOR = 16L
private const val MAX_SINGLE_ENTRY_BUDGET_DIVISOR = 4
private const val DEFAULT_METADATA_ENTRY_LIMIT = 256

internal data class VideoPosterMeta(
    val thumbnail: ImageBitmap? = null,
    val durationLabel: String? = null,
)

/**
 * Wraps nullable preview metadata so attachments without a duration or vCard `FN:` entry are
 * still cached as hits and do not repeat disk or codec reads on every scroll pass.
 */
internal data class CachedPreviewValue<T>(
    val value: T?,
)

internal class ConversationMediaPreviewMemoryCache(
    val maxVideoPosterKiB: Int = defaultVideoPosterBudgetKiB(),
    val maxMetadataEntries: Int = DEFAULT_METADATA_ENTRY_LIMIT,
) {
    private val safeMaxVideoPosterKiB = max(1, maxVideoPosterKiB)
    private val safeMaxMetadataEntries = max(1, maxMetadataEntries)

    private val videoPosterCache =
        object : LruCache<String, VideoPosterMeta>(safeMaxVideoPosterKiB) {
            override fun sizeOf(
                key: String,
                value: VideoPosterMeta,
            ): Int = estimateVideoPosterKiB(value)
        }

    private val audioDurationCache =
        LruCache<String, CachedPreviewValue<String>>(safeMaxMetadataEntries)

    private val vCardNameCache =
        LruCache<String, CachedPreviewValue<String>>(safeMaxMetadataEntries)

    val videoPosterSizeKiB: Int
        get() = videoPosterCache.size()

    val audioDurationSize: Int
        get() = audioDurationCache.size()

    val vCardNameSize: Int
        get() = vCardNameCache.size()

    fun getVideoPoster(uriKey: String): VideoPosterMeta? = videoPosterCache.get(uriKey)

    fun putVideoPoster(
        uriKey: String,
        meta: VideoPosterMeta,
    ): Boolean {
        val entryKiB = estimateVideoPosterKiB(meta)
        val maxEntryKiB = max(1, safeMaxVideoPosterKiB / MAX_SINGLE_ENTRY_BUDGET_DIVISOR)
        if (meta.thumbnail != null && entryKiB > maxEntryKiB) return false
        videoPosterCache.put(uriKey, meta)
        return true
    }

    fun getAudioDuration(uriKey: String): CachedPreviewValue<String>? = audioDurationCache.get(uriKey)

    fun putAudioDuration(
        uriKey: String,
        durationLabel: String?,
    ) {
        audioDurationCache.put(uriKey, CachedPreviewValue(durationLabel))
    }

    fun getVCardName(uriKey: String): CachedPreviewValue<String>? = vCardNameCache.get(uriKey)

    fun putVCardName(
        uriKey: String,
        formattedName: String?,
    ) {
        vCardNameCache.put(uriKey, CachedPreviewValue(formattedName))
    }

    fun trimToHalf() {
        videoPosterCache.trimToSize(safeMaxVideoPosterKiB / 2)
    }

    fun evictAll() {
        videoPosterCache.evictAll()
        audioDurationCache.evictAll()
        vCardNameCache.evictAll()
    }

    fun handleTrimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> evictAll()
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> trimToHalf()
        }
    }

    companion object {
        internal fun estimateVideoPosterKiB(meta: VideoPosterMeta): Int {
            val bitmap = meta.thumbnail ?: return 1
            val bytes =
                runCatching { bitmap.asAndroidBitmap().allocationByteCount }
                    .getOrElse { bitmap.width * bitmap.height * FALLBACK_BYTES_PER_PIXEL }
            return max(1, bytes / BYTES_PER_KIB)
        }

        internal fun defaultVideoPosterBudgetKiB(): Int {
            val heapFractionKiB =
                (Runtime.getRuntime().maxMemory() / BYTES_PER_KIB.toLong() / HEAP_MEMORY_FRACTION_DIVISOR)
                    .toInt()
            return heapFractionKiB.coerceIn(MIN_VIDEO_POSTER_CACHE_KIB, MAX_VIDEO_POSTER_CACHE_KIB)
        }
    }
}

internal object ConversationMediaPreviewCache {
    private val store = ConversationMediaPreviewMemoryCache()

    private val registeredTrimCallbackContexts =
        Collections.newSetFromMap(WeakHashMap<Context, Boolean>())

    private val memoryCallbacks =
        object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                store.handleTrimMemory(level)
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {
                store.evictAll()
            }
        }

    fun registerMemoryTrimCallbackIfNeeded(context: Context) {
        ThreadGalleryImageCacheErasureHook.ensureRegistered()
        val appContext = context.applicationContext ?: return
        val shouldRegister =
            synchronized(registeredTrimCallbackContexts) {
                registeredTrimCallbackContexts.add(appContext)
            }
        if (shouldRegister) {
            runCatching {
                appContext.registerComponentCallbacks(memoryCallbacks)
            }
        }
    }

    fun getVideoPoster(uriKey: String): VideoPosterMeta? = store.getVideoPoster(uriKey)

    fun putVideoPoster(
        uriKey: String,
        meta: VideoPosterMeta,
    ): Boolean = store.putVideoPoster(uriKey, meta)

    fun getAudioDuration(uriKey: String): CachedPreviewValue<String>? = store.getAudioDuration(uriKey)

    fun putAudioDuration(
        uriKey: String,
        durationLabel: String?,
    ) {
        store.putAudioDuration(uriKey, durationLabel)
    }

    fun getVCardName(uriKey: String): CachedPreviewValue<String>? = store.getVCardName(uriKey)

    fun putVCardName(
        uriKey: String,
        formattedName: String?,
    ) {
        store.putVCardName(uriKey, formattedName)
    }

    fun onTrimMemory(level: Int) {
        store.handleTrimMemory(level)
    }

    fun evictAll() {
        store.evictAll()
    }
}

@Composable
internal fun rememberCachedAudioDuration(partUri: Uri): String? {
    val context = LocalContext.current
    val partUriKey = partUri.toString()
    val cachedDuration =
        remember(partUriKey) {
            ConversationMediaPreviewCache.getAudioDuration(partUriKey)
        }
    val durationLabel by produceState<String?>(
        initialValue = cachedDuration?.value,
        key1 = partUriKey,
    ) {
        if (cachedDuration != null) {
            value = cachedDuration.value
            return@produceState
        }
        value =
            withContext(Dispatchers.IO) {
                extractMediaDurationLabel(context, partUri)
            }
    }
    return durationLabel
}

@Composable
internal fun rememberCachedVCardName(partUri: Uri): String? {
    val context = LocalContext.current
    val partUriKey = partUri.toString()
    val cachedContactName =
        remember(partUriKey) {
            ConversationMediaPreviewCache.getVCardName(partUriKey)
        }
    val contactDisplayName by produceState<String?>(
        initialValue = cachedContactName?.value,
        key1 = partUriKey,
    ) {
        if (cachedContactName != null) {
            value = cachedContactName.value
            return@produceState
        }
        value =
            withContext(Dispatchers.IO) {
                extractVCardFormattedName(context, partUri)
            }
    }
    return contactDisplayName
}

internal fun downscaleBitmapPreservingAspectRatio(
    source: Bitmap,
    maxDimensionPx: Int,
): Bitmap {
    val safeMax = max(1, maxDimensionPx)
    val width = source.width
    val height = source.height
    if (width <= 0 || height <= 0) return source
    if (width <= safeMax && height <= safeMax) return source
    val scale = minOf(safeMax.toFloat() / width.toFloat(), safeMax.toFloat() / height.toFloat())
    val targetWidth = max(1, (width * scale).roundToInt())
    val targetHeight = max(1, (height * scale).roundToInt())
    val scaled = source.scale(targetWidth, targetHeight)
    if (scaled !== source) {
        source.recycle()
    }
    return scaled
}

internal fun decodeBoundedVideoFrame(
    retriever: MediaMetadataRetriever,
    maxDimensionPx: Int = VIDEO_POSTER_MAX_DIMENSION_PX,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Bitmap? {
    val safeMax = maxDimensionPx.coerceIn(1, VIDEO_POSTER_MAX_DIMENSION_PX)
    val rawFrame =
        if (sdkInt >= Build.VERSION_CODES.O_MR1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                0L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                safeMax,
                safeMax,
            )
        } else {
            retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } ?: return null
    return downscaleBitmapPreservingAspectRatio(rawFrame, safeMax)
}
