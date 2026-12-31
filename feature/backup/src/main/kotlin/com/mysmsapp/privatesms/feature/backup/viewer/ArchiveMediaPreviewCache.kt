package com.mysmsapp.privatesms.feature.backup.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Bounded in-memory [LruCache] backed by [EphemeralArchiveViewerStore] that loads and decodes
 * encrypted archive media previews asynchronously off the main thread.
 *
 * All decoded bitmaps remain strictly in RAM and are evicted cleanly when [clear] is called on
 * Vault lock or viewer session close.
 */
internal class ArchiveMediaPreviewCache(
    private val store: EphemeralArchiveViewerStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxCacheKiB: Int = DEFAULT_MAX_CACHE_KIB,
    private val awaitPendingMediaKey: (suspend (String) -> Unit)? = null,
    private val retryFailedMediaKey: (suspend (String) -> Boolean)? = null,
    private val onCacheCleared: (() -> Unit)? = null,
) {
    private data class CachedPreviewEntry(
        val bitmap: Bitmap,
        val isProtectedOnly: Boolean,
    )

    private val safeMaxCacheKiB = max(MIN_CACHE_KIB, maxCacheKiB)
    private val cacheGeneration = AtomicLong(0L)
    private val bitmapCache =
        object : LruCache<String, CachedPreviewEntry>(safeMaxCacheKiB) {
            override fun sizeOf(
                key: String,
                value: CachedPreviewEntry,
            ): Int = max(1, value.bitmap.allocationByteCount / BYTES_PER_KIB)
        }

    suspend fun loadPreviewBitmap(
        mediaKey: String,
        includeProtected: Boolean = false,
    ): Bitmap? {
        if (mediaKey.isBlank() || store.isClosed) return null
        when (val cached = lookupCachedEntry(mediaKey, includeProtected)) {
            is CacheLookupResult.Hit -> return cached.bitmap
            CacheLookupResult.Denied -> return null
            CacheLookupResult.Miss -> Unit
        }
        val requestGeneration = cacheGeneration.get()
        return withContext(ioDispatcher) {
            loadAndCacheFromStore(mediaKey, includeProtected, requestGeneration)
        }
    }

    private suspend fun loadAndCacheFromStore(
        mediaKey: String,
        includeProtected: Boolean,
        requestGeneration: Long,
    ): Bitmap? {
        if (store.isClosed) return null
        when (val cached = lookupCachedEntry(mediaKey, includeProtected)) {
            is CacheLookupResult.Hit -> return cached.bitmap
            CacheLookupResult.Denied -> return null
            CacheLookupResult.Miss -> Unit
        }
        val decoded = decodeOrAwaitFromStore(mediaKey, includeProtected, requestGeneration) ?: return null
        val revokedDuringDecode =
            store.isClosed || (decoded.isProtectedOnly && cacheGeneration.get() != requestGeneration)
        if (revokedDuringDecode) {
            if (!decoded.bitmap.isRecycled) decoded.bitmap.recycle()
            return null
        }
        bitmapCache.put(mediaKey, decoded)
        return decoded.bitmap
    }

    private sealed interface CacheLookupResult {
        data class Hit(
            val bitmap: Bitmap,
        ) : CacheLookupResult

        data object Denied : CacheLookupResult

        data object Miss : CacheLookupResult
    }

    private fun lookupCachedEntry(
        mediaKey: String,
        includeProtected: Boolean,
    ): CacheLookupResult {
        val entry = bitmapCache.get(mediaKey) ?: return CacheLookupResult.Miss
        if (entry.bitmap.isRecycled) return CacheLookupResult.Miss
        return if (!includeProtected && entry.isProtectedOnly) {
            CacheLookupResult.Denied
        } else {
            CacheLookupResult.Hit(entry.bitmap)
        }
    }

    private suspend fun decodeOrAwaitFromStore(
        mediaKey: String,
        includeProtected: Boolean,
        requestGeneration: Long,
    ): CachedPreviewEntry? {
        val initial = decodeFromStore(mediaKey, includeProtected)
        if (initial != null) return initial
        if (!includeProtected && store.isMediaKeyProtectedOnly(mediaKey)) return null
        if (awaitPendingMediaKey != null) {
            if (isRequestInvalidated(requestGeneration)) return null
            awaitPendingMediaKey.invoke(mediaKey)
            if (isRequestInvalidated(requestGeneration)) return null
            decodeFromStore(mediaKey, includeProtected)?.let { return it }
        }
        if (retryFailedMediaKey == null || isRequestInvalidated(requestGeneration)) return null
        if (!includeProtected && store.isMediaKeyProtectedOnly(mediaKey)) return null
        if (!retryFailedMediaKey.invoke(mediaKey) || isRequestInvalidated(requestGeneration)) return null
        return decodeFromStore(mediaKey, includeProtected)
    }

    private fun isRequestInvalidated(requestGeneration: Long): Boolean = store.isClosed || cacheGeneration.get() != requestGeneration

    @Suppress("TooGenericExceptionCaught")
    private fun decodeFromStore(
        mediaKey: String,
        includeProtected: Boolean,
    ): CachedPreviewEntry? {
        val blob =
            try {
                store.getMediaPreviewBlob(mediaKey, includeProtected = includeProtected)
            } catch (_: IllegalStateException) {
                null
            } ?: return null
        val bitmap =
            try {
                BitmapFactory.decodeByteArray(blob.previewBytes, 0, blob.previewBytes.size)
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: RuntimeException) {
                null
            } ?: return null
        return CachedPreviewEntry(
            bitmap = bitmap,
            isProtectedOnly = blob.isProtectedOnly,
        )
    }

    fun getCachedForTesting(mediaKey: String): Bitmap? = bitmapCache.get(mediaKey)?.bitmap

    fun clear() {
        cacheGeneration.incrementAndGet()
        bitmapCache.evictAll()
        onCacheCleared?.invoke()
    }

    companion object {
        const val DEFAULT_MAX_CACHE_KIB: Int = 8 * 1024
        private const val MIN_CACHE_KIB: Int = 64
        private const val BYTES_PER_KIB: Int = 1024
    }
}
