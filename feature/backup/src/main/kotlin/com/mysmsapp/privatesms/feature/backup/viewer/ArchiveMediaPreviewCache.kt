package com.mysmsapp.privatesms.feature.backup.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Bounded in-memory [LruCache] backed by [EphemeralArchiveViewerStore] that loads and decodes
 * encrypted archive media previews asynchronously off the main thread.
 *
 * All decoded bitmaps remain strictly in RAM and are evicted cleanly when [clear] is called on
 * viewer session close.
 */
internal class ArchiveMediaPreviewCache(
    private val store: EphemeralArchiveViewerStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxCacheKiB: Int = DEFAULT_MAX_CACHE_KIB,
    private val awaitPendingMediaKey: (suspend (String) -> Unit)? = null,
) {
    private val safeMaxCacheKiB = max(MIN_CACHE_KIB, maxCacheKiB)
    private val bitmapCache =
        object : LruCache<String, Bitmap>(safeMaxCacheKiB) {
            override fun sizeOf(
                key: String,
                value: Bitmap,
            ): Int = max(1, value.allocationByteCount / BYTES_PER_KIB)
        }

    suspend fun loadPreviewBitmap(mediaKey: String): Bitmap? {
        if (mediaKey.isBlank() || store.isClosed) return null
        getUsableCached(mediaKey)?.let { return it }
        return withContext(ioDispatcher) {
            if (store.isClosed) return@withContext null
            getUsableCached(mediaKey)?.let { return@withContext it }
            val initial = decodeFromStore(mediaKey)
            val decoded =
                if (initial != null) {
                    initial
                } else if (awaitPendingMediaKey != null) {
                    awaitPendingMediaKey.invoke(mediaKey)
                    if (store.isClosed) return@withContext null
                    decodeFromStore(mediaKey)
                } else {
                    null
                } ?: return@withContext null
            if (store.isClosed) {
                if (!decoded.isRecycled) decoded.recycle()
                return@withContext null
            }
            bitmapCache.put(mediaKey, decoded)
            decoded
        }
    }

    private fun getUsableCached(mediaKey: String): Bitmap? = bitmapCache.get(mediaKey)?.takeUnless { it.isRecycled }

    @Suppress("TooGenericExceptionCaught")
    private fun decodeFromStore(mediaKey: String): Bitmap? {
        val blob =
            try {
                store.getMediaPreviewBlob(mediaKey)
            } catch (_: IllegalStateException) {
                null
            } ?: return null
        return try {
            BitmapFactory.decodeByteArray(blob.previewBytes, 0, blob.previewBytes.size)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    fun getCachedForTesting(mediaKey: String): Bitmap? = bitmapCache.get(mediaKey)

    fun clear() {
        bitmapCache.evictAll()
    }

    companion object {
        const val DEFAULT_MAX_CACHE_KIB: Int = 8 * 1024
        private const val MIN_CACHE_KIB: Int = 64
        private const val BYTES_PER_KIB: Int = 1024
    }
}
