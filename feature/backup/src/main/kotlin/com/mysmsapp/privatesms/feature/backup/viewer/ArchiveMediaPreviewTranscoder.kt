package com.mysmsapp.privatesms.feature.backup.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.mysmsapp.privatesms.core.common.ExifOrientationHelper
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.restore.DEFAULT_MAX_CONCURRENT_BLOB_DOWNLOADS
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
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
 * Tracks per-session preview byte budget and deduplication state during indexing and background
 * sidecar preview caching. All state transitions are thread-safe so concurrent download workers
 * can atomically reserve budget up to [ArchiveMediaPreviewBudget.maxSessionTotalBytes].
 */
internal class ArchiveMediaPreviewSessionBudget(
    val config: ArchiveMediaPreviewBudget = ArchiveMediaPreviewBudget(),
) {
    private val lock = Any()
    private var usedBytes: Long = 0L
    private val reservedBytesByKey = HashMap<String, Long>()
    private val failedKeys = HashSet<String>()

    val remainingBytes: Long
        get() = synchronized(lock) { (config.maxSessionTotalBytes - usedBytes).coerceAtLeast(0L) }

    fun isCached(mediaKey: String): Boolean = synchronized(lock) { mediaKey in reservedBytesByKey }

    fun isFailed(mediaKey: String): Boolean = synchronized(lock) { mediaKey in failedKeys }

    fun markFailed(mediaKey: String) {
        synchronized(lock) {
            failedKeys += mediaKey
        }
    }

    fun tryReserve(
        mediaKey: String,
        byteSize: Long,
    ): Boolean =
        synchronized(lock) {
            if (mediaKey in reservedBytesByKey) return true
            val remaining = (config.maxSessionTotalBytes - usedBytes).coerceAtLeast(0L)
            if (byteSize <= 0L || byteSize > config.maxCompressedBytesPerImage || byteSize > remaining) {
                failedKeys += mediaKey
                return false
            }
            usedBytes += byteSize
            reservedBytesByKey[mediaKey] = byteSize
            failedKeys -= mediaKey
            true
        }

    fun release(mediaKey: String) {
        synchronized(lock) {
            val reserved = reservedBytesByKey.remove(mediaKey) ?: return
            usedBytes = (usedBytes - reserved).coerceAtLeast(0L)
        }
    }

    fun releaseAll(mediaKeys: Collection<String>) {
        if (mediaKeys.isEmpty()) return
        synchronized(lock) {
            for (mediaKey in mediaKeys) {
                val reserved = reservedBytesByKey.remove(mediaKey) ?: continue
                usedBytes = (usedBytes - reserved).coerceAtLeast(0L)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun tryStore(
        store: EphemeralArchiveViewerStore,
        mediaKey: String,
        preview: TranscodedArchivePreview,
    ): Boolean {
        if (!tryReserve(mediaKey, preview.bytes.size.toLong())) {
            return false
        }
        return try {
            store.putMediaPreviewBlob(
                mediaKey = mediaKey,
                contentType = preview.contentType,
                previewBytes = preview.bytes,
            )
            true
        } catch (e: Exception) {
            release(mediaKey)
            throw e
        }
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
            val normalizedBase64 = stripAsciiWhitespace(rawBase64)
            if (normalizedBase64.isEmpty()) return null
            val decoded = Base64.getDecoder().decode(normalizedBase64)
            if (decoded.isEmpty() || decoded.size.toLong() > maxDecodedBytes) null else decoded
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun stripAsciiWhitespace(input: String): String {
        val hasWhitespace = input.any { isAsciiWhitespace(it) }
        if (!hasWhitespace) return input
        return buildString(input.length) {
            for (ch in input) {
                if (!isAsciiWhitespace(ch)) {
                    append(ch)
                }
            }
        }
    }

    private fun isAsciiWhitespace(ch: Char): Boolean = ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C'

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

internal const val DEFAULT_MEDIA_PREVIEW_WRITE_BATCH_SIZE: Int = 8

internal class SidecarPreviewWriteBuffer(
    private val batchSize: Int = DEFAULT_MEDIA_PREVIEW_WRITE_BATCH_SIZE,
) {
    private val lock = Any()
    private val pending = ArrayList<ArchiveMediaBlob>(batchSize.coerceAtLeast(1))

    fun enqueueAndDrainIfReady(
        blob: ArchiveMediaBlob,
        forceFlush: Boolean,
    ): List<ArchiveMediaBlob> =
        synchronized(lock) {
            pending += blob
            if (forceFlush || pending.size >= batchSize.coerceAtLeast(1)) {
                val drained = ArrayList(pending)
                pending.clear()
                drained
            } else {
                emptyList()
            }
        }

    fun drainAll(): List<ArchiveMediaBlob> =
        synchronized(lock) {
            if (pending.isEmpty()) {
                emptyList()
            } else {
                val drained = ArrayList(pending)
                pending.clear()
                drained
            }
        }
}

internal data class SidecarPreviewCachingOptions(
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val maxConcurrentDownloads: Int = DEFAULT_MAX_CONCURRENT_BLOB_DOWNLOADS,
    val writeBatchSize: Int = DEFAULT_MEDIA_PREVIEW_WRITE_BATCH_SIZE,
    val writeBuffer: SidecarPreviewWriteBuffer? = null,
    val onKeysReady: (Collection<String>) -> Unit = {},
    val onKeyFailed: (String) -> Unit = {},
    val hasActiveWaiter: (String) -> Boolean = { false },
    val shouldContinue: () -> Boolean = { true },
)

internal data class SidecarPreviewWorkRequest(
    val pendingBlobImages: Map<String, String>,
    val blobTable: Map<String, SidecarBlobReference>,
    val blobSource: SidecarBlobSource,
)

internal suspend fun cachePendingSidecarImagePreviewsForViewer(
    store: EphemeralArchiveViewerStore,
    request: SidecarPreviewWorkRequest,
    budget: ArchiveMediaPreviewSessionBudget,
    options: SidecarPreviewCachingOptions = SidecarPreviewCachingOptions(),
) {
    if (request.pendingBlobImages.isEmpty() || store.isClosed || !options.shouldContinue()) return
    val pendingShas = request.pendingBlobImages.keys.toList()
    val writeBuffer = options.writeBuffer ?: SidecarPreviewWriteBuffer(options.writeBatchSize)
    val context =
        SidecarPreviewCachingContext(
            store = store,
            request = request,
            budget = budget,
            writeBuffer = writeBuffer,
            options = options,
        )
    val workerCount = resolvePreviewWorkerCount(request.blobSource, options.maxConcurrentDownloads, pendingShas.size)

    var interrupted = false
    try {
        if (workerCount <= 1) {
            runSequentialSidecarPreviewLoop(pendingShas, context)
        } else {
            runConcurrentSidecarPreviewWorkers(pendingShas, workerCount, context)
        }
    } catch (e: CancellationException) {
        interrupted = true
        throw e
    } finally {
        val remaining = writeBuffer.drainAll()
        if (remaining.isNotEmpty()) {
            if (!interrupted && options.shouldContinue()) {
                flushBufferedPreviewBatch(
                    store = store,
                    batch = remaining,
                    budget = budget,
                    onKeysReady = options.onKeysReady,
                    shouldFlush = options.shouldContinue,
                )
            } else {
                budget.releaseAll(remaining.map { it.mediaKey })
            }
        }
    }
    stripUncachedPreviewKeysBestEffort(store, context.uncachedKeys)
}

private fun resolvePreviewWorkerCount(
    blobSource: SidecarBlobSource,
    maxConcurrentDownloads: Int,
    pendingCount: Int,
): Int =
    if (blobSource.supportsConcurrentDownloads) {
        minOf(maxConcurrentDownloads.coerceAtLeast(1), pendingCount)
    } else {
        1
    }

private suspend fun runSequentialSidecarPreviewLoop(
    pendingShas: List<String>,
    context: SidecarPreviewCachingContext,
) {
    for (sha in pendingShas) {
        currentCoroutineContext().ensureActive()
        if (context.store.isClosed || !context.options.shouldContinue()) break
        processSingleSidecarPreview(sha, context)
    }
}

private suspend fun runConcurrentSidecarPreviewWorkers(
    pendingShas: List<String>,
    workerCount: Int,
    context: SidecarPreviewCachingContext,
) {
    val nextIndex = AtomicInteger(0)
    coroutineScope {
        repeat(workerCount) {
            launch(context.options.ioDispatcher) {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (context.store.isClosed || !context.options.shouldContinue()) break
                    val index = nextIndex.getAndIncrement()
                    if (index >= pendingShas.size) break
                    processSingleSidecarPreview(pendingShas[index], context)
                }
            }
        }
    }
}

private fun stripUncachedPreviewKeysBestEffort(
    store: EphemeralArchiveViewerStore,
    uncachedKeys: Set<String>,
) {
    if (uncachedKeys.isEmpty() || store.isClosed) return
    try {
        store.stripUncachedPreviewMediaKeys(uncachedKeys)
    } catch (_: IllegalStateException) {
        // Store was closed concurrently while background preview caching was finishing.
    }
}

private class SidecarPreviewCachingContext(
    val store: EphemeralArchiveViewerStore,
    val request: SidecarPreviewWorkRequest,
    val budget: ArchiveMediaPreviewSessionBudget,
    val writeBuffer: SidecarPreviewWriteBuffer,
    val options: SidecarPreviewCachingOptions,
) {
    val uncachedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
}

private sealed interface SidecarPreviewFetchOutcome {
    data class Success(
        val preview: TranscodedArchivePreview,
    ) : SidecarPreviewFetchOutcome

    data object RetriableFailure : SidecarPreviewFetchOutcome

    data object PermanentFailure : SidecarPreviewFetchOutcome
}

private suspend fun processSingleSidecarPreview(
    sha256Hex: String,
    context: SidecarPreviewCachingContext,
) {
    if (context.budget.isCached(sha256Hex)) {
        context.options.onKeysReady(listOf(sha256Hex))
        return
    }
    val outcome =
        downloadAndTranscodeSidecarBlobPreview(
            sha256Hex = sha256Hex,
            blobRef = context.request.blobTable[sha256Hex],
            blobSource = context.request.blobSource,
            budget = context.budget,
        )
    currentCoroutineContext().ensureActive()
    if (context.store.isClosed || !context.options.shouldContinue()) return
    val transcoded =
        when (outcome) {
            is SidecarPreviewFetchOutcome.Success -> outcome.preview
            SidecarPreviewFetchOutcome.RetriableFailure -> {
                // Preserve previewMediaKey so the user can retry this transient failure on demand.
                context.options.onKeyFailed(sha256Hex)
                return
            }
            SidecarPreviewFetchOutcome.PermanentFailure -> {
                context.uncachedKeys += sha256Hex
                context.options.onKeyFailed(sha256Hex)
                return
            }
        }
    if (!context.budget.tryReserve(sha256Hex, transcoded.bytes.size.toLong())) {
        context.uncachedKeys += sha256Hex
        context.options.onKeyFailed(sha256Hex)
        return
    }
    val batchToFlush =
        context.writeBuffer.enqueueAndDrainIfReady(
            blob =
                ArchiveMediaBlob(
                    mediaKey = sha256Hex,
                    contentType = transcoded.contentType,
                    previewBytes = transcoded.bytes,
                ),
            forceFlush = context.options.hasActiveWaiter(sha256Hex),
        )
    if (batchToFlush.isNotEmpty()) {
        flushBufferedPreviewBatch(
            store = context.store,
            batch = batchToFlush,
            budget = context.budget,
            onKeysReady = context.options.onKeysReady,
            shouldFlush = context.options.shouldContinue,
        )
    }
}

internal suspend fun retrySingleSidecarImagePreviewForViewer(
    store: EphemeralArchiveViewerStore,
    sha256Hex: String,
    request: SidecarPreviewWorkRequest,
    budget: ArchiveMediaPreviewSessionBudget,
    shouldContinue: () -> Boolean = { true },
): Boolean {
    if (sha256Hex.isBlank() || store.isClosed || !shouldContinue()) return false
    if (budget.isCached(sha256Hex)) return true
    val outcome =
        downloadAndTranscodeSidecarBlobPreview(
            sha256Hex = sha256Hex,
            blobRef = request.blobTable[sha256Hex],
            blobSource = request.blobSource,
            budget = budget,
        )
    currentCoroutineContext().ensureActive()
    if (store.isClosed || !shouldContinue()) return false
    val transcoded =
        when (outcome) {
            is SidecarPreviewFetchOutcome.Success -> outcome.preview
            SidecarPreviewFetchOutcome.RetriableFailure -> return false
            SidecarPreviewFetchOutcome.PermanentFailure -> {
                stripUncachedPreviewKeysBestEffort(store, setOf(sha256Hex))
                return false
            }
        }
    if (!budget.tryReserve(sha256Hex, transcoded.bytes.size.toLong())) {
        stripUncachedPreviewKeysBestEffort(store, setOf(sha256Hex))
        return false
    }
    return flushBufferedPreviewBatch(
        store = store,
        batch =
            listOf(
                ArchiveMediaBlob(
                    mediaKey = sha256Hex,
                    contentType = transcoded.contentType,
                    previewBytes = transcoded.bytes,
                ),
            ),
        budget = budget,
        onKeysReady = {},
        shouldFlush = shouldContinue,
    )
}

internal fun flushBufferedPreviewBatch(
    store: EphemeralArchiveViewerStore,
    batch: List<ArchiveMediaBlob>,
    budget: ArchiveMediaPreviewSessionBudget,
    onKeysReady: (Collection<String>) -> Unit,
    shouldFlush: () -> Boolean = { true },
): Boolean {
    if (batch.isEmpty()) return false
    if (store.isClosed || !shouldFlush()) {
        budget.releaseAll(batch.map { it.mediaKey })
        return false
    }
    return try {
        store.putMediaPreviewBlobBatch(batch)
        onKeysReady(batch.map { it.mediaKey })
        true
    } catch (_: IllegalStateException) {
        budget.releaseAll(batch.map { it.mediaKey })
        false
    }
}

@Suppress("TooGenericExceptionCaught")
private suspend fun downloadAndTranscodeSidecarBlobPreview(
    sha256Hex: String,
    blobRef: SidecarBlobReference?,
    blobSource: SidecarBlobSource,
    budget: ArchiveMediaPreviewSessionBudget,
): SidecarPreviewFetchOutcome {
    if (blobRef == null || budget.remainingBytes <= 0L) {
        budget.markFailed(sha256Hex)
        return SidecarPreviewFetchOutcome.PermanentFailure
    }
    if (blobRef.plaintextSizeBytes > 0L && blobRef.plaintextSizeBytes > budget.config.maxSourceBytesPerImage) {
        budget.markFailed(sha256Hex)
        return SidecarPreviewFetchOutcome.PermanentFailure
    }
    return try {
        val resolvedBlobId = blobSource.resolveBlobIdSuspend(blobRef)
        if (resolvedBlobId == null) {
            budget.markFailed(sha256Hex)
            return SidecarPreviewFetchOutcome.RetriableFailure
        }
        val originUuid = UUID.fromString(blobRef.originBackupId)
        val boundedOut = BoundedByteArrayOutputStream(budget.config.maxSourceBytesPerImage)
        blobSource.openBlobInputStreamSuspend(resolvedBlobId).use { encryptedIn ->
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
            SidecarPreviewFetchOutcome.PermanentFailure
        } else {
            SidecarPreviewFetchOutcome.Success(transcoded)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: BoundedByteLimitExceededException) {
        budget.markFailed(sha256Hex)
        SidecarPreviewFetchOutcome.PermanentFailure
    } catch (_: IllegalArgumentException) {
        budget.markFailed(sha256Hex)
        SidecarPreviewFetchOutcome.PermanentFailure
    } catch (_: OutOfMemoryError) {
        budget.markFailed(sha256Hex)
        SidecarPreviewFetchOutcome.RetriableFailure
    } catch (_: Exception) {
        budget.markFailed(sha256Hex)
        SidecarPreviewFetchOutcome.RetriableFailure
    }
}
