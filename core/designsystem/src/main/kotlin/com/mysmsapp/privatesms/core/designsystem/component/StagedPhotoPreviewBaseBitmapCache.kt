package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.InputStream

/**
 * Dialog-scoped, bounded LRU cache of EXIF-oriented base preview bitmaps keyed by attachment URI.
 *
 * Ownership contract:
 * - Cached base bitmaps are owned exclusively by this cache and recycled only on LRU eviction,
 *   attachment removal ([retainAll]), or dialog disposal ([clear]).
 * - For 0-degree rotation, [loadPreviewImage] returns a [PhotoLightboxLoadedImage] whose
 *   [PhotoLightboxLoadedImage.release] is a no-op so page disposal never recycles the cached base.
 * - For 90/180/270-degree rotations, [loadPreviewImage] creates a rotated copy on
 *   [computeDispatcher] without recycling the cached base bitmap; the rotated copy is owned by
 *   the returned [PhotoLightboxLoadedImage] and recycled on [PhotoLightboxLoadedImage.release].
 */
internal class StagedPhotoPreviewBaseBitmapCache(
    private val maxEntries: Int = MAX_CACHED_BASE_PREVIEW_BITMAPS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, Bitmap>(maxEntries.coerceAtLeast(1), LOAD_FACTOR, true)
    private var disposed = false

    fun get(uri: String): Bitmap? =
        synchronized(lock) {
            if (disposed) return null
            val existing = entries[uri] ?: return null
            if (existing.isRecycled) {
                entries.remove(uri)
                return null
            }
            existing
        }

    fun putOrGetExisting(
        uri: String,
        bitmap: Bitmap,
    ): Bitmap? {
        val toRecycle = mutableListOf<Bitmap>()
        val result =
            synchronized(lock) {
                if (disposed) {
                    toRecycle += bitmap
                    null
                } else {
                    val existing = entries[uri]
                    if (existing != null && !existing.isRecycled) {
                        if (existing !== bitmap) {
                            toRecycle += bitmap
                        }
                        existing
                    } else {
                        entries[uri] = bitmap
                        val limit = maxEntries.coerceAtLeast(1)
                        val iterator = entries.entries.iterator()
                        while (entries.size > limit && iterator.hasNext()) {
                            val eldest = iterator.next()
                            iterator.remove()
                            if (eldest.value !== bitmap) {
                                toRecycle += eldest.value
                            }
                        }
                        bitmap
                    }
                }
            }
        toRecycle.forEach { stale ->
            if (!stale.isRecycled) {
                stale.recycle()
            }
        }
        return result
    }

    fun retainAll(activeUris: Set<String>) {
        val evicted = mutableListOf<Bitmap>()
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in activeUris) {
                    evicted += entry.value
                    iterator.remove()
                }
            }
        }
        evicted.forEach { bitmap ->
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    fun clear() {
        val evicted = mutableListOf<Bitmap>()
        synchronized(lock) {
            disposed = true
            evicted.addAll(entries.values)
            entries.clear()
        }
        evicted.forEach { bitmap ->
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    suspend fun loadPreviewImage(
        context: Context,
        uriString: String,
        rotationDegrees: Int,
        maxDimensionPx: Int = MAX_EDITOR_PREVIEW_DIMENSION_PX,
        openInputStream: ((String) -> InputStream?)? = null,
    ): PhotoLightboxLoadedImage? {
        val baseBitmap =
            getOrDecodeBaseBitmap(
                context = context,
                uriString = uriString,
                maxDimensionPx = maxDimensionPx,
                openInputStream = openInputStream,
            ) ?: return null

        val normalizedRotation = normalizeRotationDegrees(rotationDegrees)
        if (normalizedRotation == 0) {
            return if (baseBitmap.isRecycled) {
                null
            } else {
                PhotoLightboxLoadedImage(imageBitmap = baseBitmap.asImageBitmap(), onRelease = {})
            }
        }
        return createRotatedLoadedImage(baseBitmap, normalizedRotation)
    }

    private suspend fun getOrDecodeBaseBitmap(
        context: Context,
        uriString: String,
        maxDimensionPx: Int,
        openInputStream: ((String) -> InputStream?)?,
    ): Bitmap? {
        get(uriString)?.let { return it }
        val rawBytes =
            withContext(ioDispatcher) {
                readPreviewBytes(context, uriString, openInputStream)
            } ?: return null
        return withContext(computeDispatcher) {
            val decoded = decodeBasePreviewBitmap(rawBytes, maxDimensionPx) ?: return@withContext null
            if (!currentCoroutineContext().isActive) {
                if (!decoded.isRecycled) {
                    decoded.recycle()
                }
                return@withContext null
            }
            putOrGetExisting(uriString, decoded)
        }
    }

    private suspend fun createRotatedLoadedImage(
        baseBitmap: Bitmap,
        normalizedRotation: Int,
    ): PhotoLightboxLoadedImage? {
        val rotatedBitmap =
            withContext(computeDispatcher) {
                val rotated = rotatePreviewBitmapWithoutRecyclingSource(baseBitmap, normalizedRotation)
                if (rotated != null && !currentCoroutineContext().isActive) {
                    if (rotated !== baseBitmap && !rotated.isRecycled) {
                        rotated.recycle()
                    }
                    return@withContext null
                }
                rotated
            } ?: return null

        return PhotoLightboxLoadedImage(
            imageBitmap = rotatedBitmap.asImageBitmap(),
            onRelease = {
                if (rotatedBitmap !== baseBitmap && !rotatedBitmap.isRecycled) {
                    rotatedBitmap.recycle()
                }
            },
        )
    }

    companion object {
        internal const val MAX_CACHED_BASE_PREVIEW_BITMAPS = 4
        private const val LOAD_FACTOR = 0.75f
    }
}

internal fun rotatePreviewBitmapWithoutRecyclingSource(
    baseBitmap: Bitmap,
    rotationDegrees: Int,
    createRotatedBitmap: (Bitmap, Matrix) -> Bitmap = { src, matrix ->
        Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    },
): Bitmap? {
    if (baseBitmap.isRecycled) return null
    val normalizedRotation = normalizeRotationDegrees(rotationDegrees)
    if (normalizedRotation == 0) return baseBitmap
    val matrix = Matrix().apply { postRotate(normalizedRotation.toFloat()) }
    return try {
        createRotatedBitmap(baseBitmap, matrix)
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

private fun normalizeRotationDegrees(rotationDegrees: Int): Int = ((rotationDegrees % 360) + 360) % 360
