package com.mysmsapp.privatesms.core.telephony.mms

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.common.ExifOrientationHelper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Normalized crop rectangle in `[0f, 1f]` relative to the rotated image dimensions.
 */
data class DraftMmsPhotoCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    fun clamped(): DraftMmsPhotoCropRect {
        val clampedLeft = left.coerceIn(0f, 1f - MIN_CROP_SPAN)
        val clampedTop = top.coerceIn(0f, 1f - MIN_CROP_SPAN)
        val clampedRight = right.coerceIn(clampedLeft + MIN_CROP_SPAN, 1f)
        val clampedBottom = bottom.coerceIn(clampedTop + MIN_CROP_SPAN, 1f)
        return DraftMmsPhotoCropRect(
            left = clampedLeft,
            top = clampedTop,
            right = clampedRight,
            bottom = clampedBottom,
        )
    }

    companion object {
        private const val MIN_CROP_SPAN = 0.01f
        val FULL = DraftMmsPhotoCropRect(0f, 0f, 1f, 1f)
    }
}

/**
 * Output image encoding format for [DraftMmsPhotoEditor].
 */
enum class DraftMmsPhotoOutputFormat {
    /** Preserves PNG for `image/png` inputs and encodes JPEG for all other raster image formats. */
    AUTO,
    JPEG,
    PNG,
}

/**
 * Offline transform specification applied to a staged MMS photo before encrypted re-staging.
 */
data class DraftMmsPhotoEditRequest(
    val rotationDegrees: Int = 0,
    val cropRect: DraftMmsPhotoCropRect = DraftMmsPhotoCropRect.FULL,
    val outputFormat: DraftMmsPhotoOutputFormat = DraftMmsPhotoOutputFormat.AUTO,
    val maxDimensionPx: Int = DEFAULT_MAX_EDIT_DIMENSION_PX,
    val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
) {
    val normalizedRotationDegrees: Int
        get() {
            val mod = ((rotationDegrees % 360) + 360) % 360
            return when {
                mod < 45 || mod >= 315 -> 0
                mod < 135 -> 90
                mod < 225 -> 180
                else -> 270
            }
        }

    companion object {
        const val DEFAULT_MAX_EDIT_DIMENSION_PX = 2048
        const val DEFAULT_JPEG_QUALITY = 90
    }
}

/**
 * Offline bitmap transform and encrypted re-staging helper backed by Android [Bitmap], [Matrix],
 * [ExifOrientationHelper], and [DraftMmsAttachmentStore.stageAttachmentInput].
 *
 * Security & reliability invariants:
 * - Runs decoding, orientation normalization, rotation, cropping, and encoding on
 *   [Dispatchers.Default] with OOM-safe power-of-two downsampling.
 * - Encodes output as fresh JPEG or PNG bytes from pixel buffers, stripping all EXIF metadata
 *   (GPS, camera model, timestamps, thumbnails).
 * - Encrypts output into `filesDir/draft_mms_attachments/draft_<uuid>.tink` via
 *   [DraftMmsAttachmentStore.stageAttachmentInput], enforcing per-attachment and total staging
 *   byte caps.
 * - Never overwrites or mutates the user's original gallery file.
 */
object DraftMmsPhotoEditor {
    @Suppress("LongParameterList")
    suspend fun transformAndRestagePhoto(
        sourceUri: String,
        request: DraftMmsPhotoEditRequest,
        draftMmsAttachmentStore: DraftMmsAttachmentStore,
        attachmentUriLoader: MmsAttachmentUriLoader? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): DraftMmsAttachment? {
        val sourceInput =
            withContext(ioDispatcher) {
                readSourceInput(
                    sourceUri = sourceUri,
                    draftMmsAttachmentStore = draftMmsAttachmentStore,
                    attachmentUriLoader = attachmentUriLoader,
                )
            } ?: return null

        val transformedInput =
            withContext(computeDispatcher) {
                transformImageInput(
                    source = sourceInput,
                    request = request,
                )
            } ?: return null

        return withContext(ioDispatcher) {
            draftMmsAttachmentStore.stageAttachmentInput(transformedInput)
        }
    }

    fun transformImageInput(
        source: MmsAttachmentInput,
        request: DraftMmsPhotoEditRequest,
    ): MmsAttachmentInput? {
        val decoded = decodeSampledBitmap(source.bytes, request.maxDimensionPx) ?: return null
        val bitmapsToRecycle = mutableListOf<Bitmap>(decoded)
        return try {
            val exifOrientation = ExifOrientationHelper.readExifOrientation(source.bytes)
            val oriented = ExifOrientationHelper.applyExifOrientation(decoded, exifOrientation)
            bitmapsToRecycle += oriented
            val transformed = applyRotationAndCrop(oriented, request, bitmapsToRecycle)
            encodeBitmapToInput(transformed, source, request)
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            bitmapsToRecycle
                .distinct()
                .filterNot(Bitmap::isRecycled)
                .forEach(Bitmap::recycle)
        }
    }

    private fun decodeSampledBitmap(
        bytes: ByteArray,
        maxDimensionPx: Int,
    ): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val safeMaxDim = max(1, maxDimensionPx)
        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, safeMaxDim)
            }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun applyRotationAndCrop(
        oriented: Bitmap,
        request: DraftMmsPhotoEditRequest,
        bitmapsToRecycle: MutableList<Bitmap>,
    ): Bitmap {
        val rotation = request.normalizedRotationDegrees
        val rotated =
            if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(oriented, 0, 0, oriented.width, oriented.height, matrix, true)
            } else {
                oriented
            }
        bitmapsToRecycle += rotated

        val clampedCrop = request.cropRect.clamped()
        val cropX = (clampedCrop.left * rotated.width).roundToInt().coerceIn(0, rotated.width - 1)
        val cropY = (clampedCrop.top * rotated.height).roundToInt().coerceIn(0, rotated.height - 1)
        val cropRight = (clampedCrop.right * rotated.width).roundToInt().coerceIn(cropX + 1, rotated.width)
        val cropBottom = (clampedCrop.bottom * rotated.height).roundToInt().coerceIn(cropY + 1, rotated.height)
        val cropW = (cropRight - cropX).coerceAtLeast(1)
        val cropH = (cropBottom - cropY).coerceAtLeast(1)

        val isFullFrame = cropX == 0 && cropY == 0 && cropW == rotated.width
        val isFullHeight = cropH == rotated.height
        val cropped =
            if (isFullFrame && isFullHeight) {
                rotated
            } else {
                Bitmap.createBitmap(rotated, cropX, cropY, cropW, cropH)
            }
        bitmapsToRecycle += cropped
        return cropped
    }

    private fun encodeBitmapToInput(
        bitmap: Bitmap,
        source: MmsAttachmentInput,
        request: DraftMmsPhotoEditRequest,
    ): MmsAttachmentInput? {
        val encodeAsPng = shouldEncodeAsPng(source.contentType, request.outputFormat)
        val outputStream = ByteArrayOutputStream()
        val compressed =
            if (encodeAsPng) {
                bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, outputStream)
            } else {
                bitmap.compress(
                    Bitmap.CompressFormat.JPEG,
                    request.jpegQuality.coerceIn(MIN_JPEG_QUALITY, MAX_JPEG_QUALITY),
                    outputStream,
                )
            }
        val encodedBytes = outputStream.toByteArray()
        if (!compressed || encodedBytes.isEmpty()) return null

        val outputMime = if (encodeAsPng) MIME_PNG else MIME_JPEG
        val outputExt = if (encodeAsPng) ".png" else ".jpg"
        val baseName =
            source.filename
                .substringBeforeLast('.', source.filename)
                .ifBlank { DEFAULT_PHOTO_NAME }
        return MmsAttachmentInput(
            contentType = outputMime,
            bytes = encodedBytes,
            filename = "$baseName$outputExt",
        )
    }

    private fun readSourceInput(
        sourceUri: String,
        draftMmsAttachmentStore: DraftMmsAttachmentStore,
        attachmentUriLoader: MmsAttachmentUriLoader?,
    ): MmsAttachmentInput? {
        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(sourceUri)) {
            return draftMmsAttachmentStore.readStagedAttachmentInput(sourceUri)
        }
        val parsedUri = runCatching { sourceUri.toUri() }.getOrNull() ?: return null
        return runCatching { attachmentUriLoader?.readAttachmentInput(parsedUri) }.getOrNull()
    }

    private fun shouldEncodeAsPng(
        sourceContentType: String,
        outputFormat: DraftMmsPhotoOutputFormat,
    ): Boolean =
        when (outputFormat) {
            DraftMmsPhotoOutputFormat.PNG -> true
            DraftMmsPhotoOutputFormat.JPEG -> false
            DraftMmsPhotoOutputFormat.AUTO -> sourceContentType.lowercase(Locale.ROOT) == MIME_PNG
        }

    internal fun computeSampleSize(
        outWidth: Int,
        outHeight: Int,
        maxDimensionPx: Int,
    ): Int {
        val safeMax = max(1, maxDimensionPx)
        var sampleSize = 1
        while ((outWidth / sampleSize > safeMax || outHeight / sampleSize > safeMax) &&
            sampleSize <= Int.MAX_VALUE / 2
        ) {
            sampleSize *= 2
        }
        return max(1, sampleSize)
    }

    private const val MIME_JPEG = "image/jpeg"
    private const val MIME_PNG = "image/png"
    private const val DEFAULT_PHOTO_NAME = "photo"
    private const val PNG_QUALITY = 100
    private const val MIN_JPEG_QUALITY = 50
    private const val MAX_JPEG_QUALITY = 100
}
