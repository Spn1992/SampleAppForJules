package com.mysmsapp.privatesms.feature.backup.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.mysmsapp.privatesms.core.common.ExifOrientationHelper
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Strict pixel and byte limits enforced when decoding and downscaling archived MMS images into
 * the ephemeral encrypted SQLCipher viewer store.
 */
data class ArchiveMediaPreviewBudget(
    val maxPreviewDimensionPx: Int = DEFAULT_MAX_PREVIEW_DIMENSION_PX,
    val maxSourceBytesPerImage: Long = DEFAULT_MAX_SOURCE_BYTES_PER_IMAGE,
    val maxCompressedBytesPerImage: Int = DEFAULT_MAX_COMPRESSED_BYTES_PER_IMAGE,
    val maxSessionTotalBytes: Long = DEFAULT_MAX_SESSION_TOTAL_BYTES,
    val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
) {
    companion object {
        const val DEFAULT_MAX_PREVIEW_DIMENSION_PX: Int = 720
        const val DEFAULT_MAX_SOURCE_BYTES_PER_IMAGE: Long = 10L * 1024L * 1024L
        const val DEFAULT_MAX_COMPRESSED_BYTES_PER_IMAGE: Int = 256 * 1024
        const val DEFAULT_MAX_SESSION_TOTAL_BYTES: Long = 24L * 1024L * 1024L
        const val DEFAULT_JPEG_QUALITY: Int = 80
    }
}

internal data class TranscodedArchivePreview(
    val contentType: String,
    val bytes: ByteArray,
)

/**
 * Tracks per-session preview byte budget and deduplication state during single-pass indexing.
 */
internal class ArchiveMediaPreviewSessionBudget(
    val config: ArchiveMediaPreviewBudget = ArchiveMediaPreviewBudget(),
) {
    private var usedBytes: Long = 0L
    private val cachedKeys = HashSet<String>()
    private val failedKeys = HashSet<String>()

    val remainingBytes: Long
        get() = (config.maxSessionTotalBytes - usedBytes).coerceAtLeast(0L)

    fun isCached(mediaKey: String): Boolean = mediaKey in cachedKeys

    fun isFailed(mediaKey: String): Boolean = mediaKey in failedKeys

    fun markFailed(mediaKey: String) {
        failedKeys += mediaKey
    }

    fun tryStore(
        store: EphemeralArchiveViewerStore,
        mediaKey: String,
        preview: TranscodedArchivePreview,
    ): Boolean {
        val size = preview.bytes.size.toLong()
        if (size <= 0L || size > config.maxCompressedBytesPerImage || size > remainingBytes) {
            failedKeys += mediaKey
            return false
        }
        store.putMediaPreviewBlob(
            mediaKey = mediaKey,
            contentType = preview.contentType,
            previewBytes = preview.bytes,
        )
        usedBytes += size
        cachedKeys += mediaKey
        return true
    }
}

/**
 * In-memory output stream that aborts with [BoundedByteLimitExceededException] if more than
 * [maxBytes] are written, preventing unbounded RAM allocation while decrypting sidecar blobs.
 */
internal class BoundedByteArrayOutputStream(
    private val maxBytes: Long,
) : OutputStream() {
    private val buffer = ByteArrayOutputStream()
    private var writtenBytes: Long = 0L

    override fun write(b: Int) {
        if (writtenBytes + 1L > maxBytes) {
            throw BoundedByteLimitExceededException(maxBytes)
        }
        buffer.write(b)
        writtenBytes += 1L
    }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        if (len <= 0) return
        if (writtenBytes + len.toLong() > maxBytes) {
            throw BoundedByteLimitExceededException(maxBytes)
        }
        buffer.write(b, off, len)
        writtenBytes += len.toLong()
    }

    fun toByteArray(): ByteArray = buffer.toByteArray()
}

internal class BoundedByteLimitExceededException(
    maxBytes: Long,
) : IOException("Media payload exceeded preview source byte limit ($maxBytes bytes)")

/**
 * Safe in-memory image decoder and downscaler for archived MMS attachments.
 *
 * Uses two-pass [BitmapFactory.Options.inJustDecodeBounds] + power-of-two `inSampleSize` decoding
 * and compresses previews to bounded JPEG bytes strictly in memory (zero temp files on disk).
 */
internal object ArchiveMediaPreviewTranscoder {
    private const val PREVIEW_OUTPUT_MIME = "image/jpeg"
    private const val FALLBACK_JPEG_QUALITY = 55
    private const val MIN_JPEG_QUALITY = 35
    private const val BASE64_NUMERATOR = 3L
    private const val BASE64_DENOMINATOR = 4L

    fun isSupportedPreviewImageMimeType(contentType: String): Boolean {
        val normalized = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        return normalized.startsWith("image/") && !normalized.contains("svg")
    }

    @Suppress("TooGenericExceptionCaught")
    fun decodeBase64Bounded(
        rawBase64: String,
        maxDecodedBytes: Long,
    ): ByteArray? {
        if (rawBase64.isBlank() || maxDecodedBytes <= 0L) return null
        val estimatedBytes = (rawBase64.length.toLong() * BASE64_NUMERATOR) / BASE64_DENOMINATOR
        // Allow small base64 whitespace/padding overhead while still rejecting oversized payloads early.
        val upperBoundWithWhitespace = maxDecodedBytes + (maxDecodedBytes / 8L).coerceAtLeast(1024L)
        if (estimatedBytes > upperBoundWithWhitespace) {
            return null
        }
        return try {
            val decoded = Base64.decode(rawBase64, Base64.DEFAULT)
            if (decoded.isEmpty() || decoded.size.toLong() > maxDecodedBytes) null else decoded
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun transcodeToPreviewBytes(
        rawImageBytes: ByteArray,
        budget: ArchiveMediaPreviewBudget = ArchiveMediaPreviewBudget(),
    ): TranscodedArchivePreview? {
        if (rawImageBytes.isEmpty() || rawImageBytes.size.toLong() > budget.maxSourceBytesPerImage) {
            return null
        }
        val safeMaxDim = max(1, budget.maxPreviewDimensionPx)
        var decodedBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        var orientedBitmap: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawImageBytes, 0, rawImageBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null
            }

            val sampleSize =
                computePowerOfTwoSampleSize(
                    rawWidth = bounds.outWidth,
                    rawHeight = bounds.outHeight,
                    maxDimensionPx = safeMaxDim,
                )
            val decodeOptions =
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                }
            decodedBitmap = BitmapFactory.decodeByteArray(rawImageBytes, 0, rawImageBytes.size, decodeOptions)
                ?: return null

            scaledBitmap = downscaleIfNeeded(decodedBitmap, safeMaxDim)
            orientedBitmap = applyBestEffortExif(scaledBitmap, rawImageBytes)

            val compressed =
                compressWithinByteBudget(
                    bitmap = orientedBitmap,
                    initialQuality = budget.jpegQuality.coerceIn(MIN_JPEG_QUALITY, 95),
                    maxBytes = budget.maxCompressedBytesPerImage,
                ) ?: return null

            TranscodedArchivePreview(
                contentType = PREVIEW_OUTPUT_MIME,
                bytes = compressed,
            )
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            recycleDistinct(orientedBitmap, scaledBitmap, decodedBitmap)
        }
    }

    internal fun computePowerOfTwoSampleSize(
        rawWidth: Int,
        rawHeight: Int,
        maxDimensionPx: Int,
    ): Int {
        val safeMax = max(1, maxDimensionPx)
        var sampleSize = 1
        while ((rawWidth / sampleSize > safeMax || rawHeight / sampleSize > safeMax) &&
            sampleSize <= Int.MAX_VALUE / 2
        ) {
            sampleSize *= 2
        }
        return max(1, sampleSize)
    }

    private fun downscaleIfNeeded(
        source: Bitmap,
        maxDimensionPx: Int,
    ): Bitmap {
        val width = source.width
        val height = source.height
        val longestSide = max(width, height)
        if (longestSide <= maxDimensionPx || width <= 0 || height <= 0) {
            return source
        }
        val scale = maxDimensionPx.toFloat() / longestSide.toFloat()
        val targetWidth = max(1, (width * scale).roundToInt())
        val targetHeight = max(1, (height * scale).roundToInt())
        return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun applyBestEffortExif(
        bitmap: Bitmap,
        rawImageBytes: ByteArray,
    ): Bitmap {
        val orientation =
            try {
                ExifOrientationHelper.readExifOrientation(rawImageBytes)
            } catch (_: Exception) {
                return bitmap
            }
        return try {
            ExifOrientationHelper.applyExifOrientation(bitmap, orientation)
        } catch (_: OutOfMemoryError) {
            bitmap
        } catch (_: RuntimeException) {
            bitmap
        }
    }

    private fun compressWithinByteBudget(
        bitmap: Bitmap,
        initialQuality: Int,
        maxBytes: Int,
    ): ByteArray? {
        if (maxBytes <= 0) return null
        val qualities = listOf(initialQuality, FALLBACK_JPEG_QUALITY, MIN_JPEG_QUALITY).distinct()
        for (quality in qualities) {
            val out = ByteArrayOutputStream()
            val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (ok) {
                val bytes = out.toByteArray()
                if (bytes.isNotEmpty() && bytes.size <= maxBytes) {
                    return bytes
                }
            }
        }
        return null
    }

    private fun recycleDistinct(vararg bitmaps: Bitmap?) {
        val seen = HashSet<Bitmap>()
        for (bitmap in bitmaps) {
            if (bitmap != null && seen.add(bitmap) && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}

internal fun cacheXmlImagePreviewForViewer(
    contentType: String,
    rawBase64: String,
    mediaKey: String,
    budget: ArchiveMediaPreviewSessionBudget,
    store: EphemeralArchiveViewerStore,
): String? {
    if (!ArchiveMediaPreviewTranscoder.isSupportedPreviewImageMimeType(contentType)) return null
    if (budget.remainingBytes <= 0L) return null
    val decodedBytes =
        ArchiveMediaPreviewTranscoder.decodeBase64Bounded(
            rawBase64 = rawBase64,
            maxDecodedBytes = budget.config.maxSourceBytesPerImage,
        ) ?: return null
    val transcoded =
        ArchiveMediaPreviewTranscoder.transcodeToPreviewBytes(
            rawImageBytes = decodedBytes,
            budget = budget.config,
        ) ?: return null
    return if (budget.tryStore(store, mediaKey, transcoded)) mediaKey else null
}

internal suspend fun cachePendingSidecarImagePreviewsForViewer(
    store: EphemeralArchiveViewerStore,
    pendingBlobImages: Map<String, String>,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource,
    budget: ArchiveMediaPreviewSessionBudget,
) {
    val uncachedKeys = LinkedHashSet<String>()
    for ((sha, _) in pendingBlobImages) {
        currentCoroutineContext().ensureActive()
        val cached =
            tryCacheSidecarBlobPreviewForViewer(
                store = store,
                sha256Hex = sha,
                blobRef = blobTable[sha],
                blobSource = blobSource,
                budget = budget,
            )
        if (!cached) {
            uncachedKeys += sha
        }
    }
    if (uncachedKeys.isNotEmpty()) {
        store.stripUncachedPreviewMediaKeys(uncachedKeys)
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun tryCacheSidecarBlobPreviewForViewer(
    store: EphemeralArchiveViewerStore,
    sha256Hex: String,
    blobRef: SidecarBlobReference?,
    blobSource: SidecarBlobSource,
    budget: ArchiveMediaPreviewSessionBudget,
): Boolean {
    if (budget.isCached(sha256Hex)) return true
    if (blobRef == null || budget.remainingBytes <= 0L) {
        budget.markFailed(sha256Hex)
        return false
    }
    if (blobRef.plaintextSizeBytes > 0L && blobRef.plaintextSizeBytes > budget.config.maxSourceBytesPerImage) {
        budget.markFailed(sha256Hex)
        return false
    }
    return try {
        if (!blobSource.blobExistsSuspend(blobRef)) {
            budget.markFailed(sha256Hex)
            return false
        }
        val originUuid = UUID.fromString(blobRef.originBackupId)
        val boundedOut = BoundedByteArrayOutputStream(budget.config.maxSourceBytesPerImage)
        blobSource.openBlobInputStreamSuspend(blobRef).use { encryptedIn ->
            SidecarBlobCipher.decryptBlob(
                ciphertextInput = encryptedIn,
                plaintextOutput = boundedOut,
                keyBase64 = blobRef.keyBase64,
                expectedSha256Hex = sha256Hex,
                originBackupId = originUuid,
            )
        }
        val transcoded =
            ArchiveMediaPreviewTranscoder.transcodeToPreviewBytes(
                rawImageBytes = boundedOut.toByteArray(),
                budget = budget.config,
            )
        if (transcoded == null) {
            budget.markFailed(sha256Hex)
            false
        } else {
            budget.tryStore(store, sha256Hex, transcoded)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: OutOfMemoryError) {
        budget.markFailed(sha256Hex)
        false
    } catch (_: Exception) {
        budget.markFailed(sha256Hex)
        false
    }
}
