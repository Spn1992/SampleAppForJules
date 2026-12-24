package com.mysmsapp.privatesms.core.telephony.mms.carrier

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Compresses raster image attachments (`image/jpeg`, `image/png`, `image/webp`) to fit within
 * the per-SIM carrier [MmsCarrierConfig] image dimensions and remaining byte budget while
 * normalizing EXIF orientation into pixel data and leaving non-raster attachments
 * (`text/x-vcard`, audio, video, GIF) intact.
 */
@Singleton
class MmsAttachmentPreparer
    @Inject
    constructor() {
        fun prepareAttachments(
            attachments: List<MmsAttachmentInput>,
            carrierConfig: MmsCarrierConfig,
            reservedEnvelopeOverheadBytes: Int = DEFAULT_RESERVED_ENVELOPE_BYTES,
        ): List<MmsAttachmentInput> {
            if (attachments.isEmpty()) return emptyList()
            val totalBudget =
                (carrierConfig.maxMessageSizeBytes - reservedEnvelopeOverheadBytes)
                    .coerceAtLeast(MIN_ATTACHMENT_BUDGET_BYTES)

            val fixedBytes =
                attachments
                    .filterNot { isCompressibleRasterImage(it.contentType) }
                    .sumOf { it.bytes.size }
            val compressibleCount = attachments.count { isCompressibleRasterImage(it.contentType) }
            val perImageBudget =
                if (compressibleCount > 0) {
                    ((totalBudget - fixedBytes).coerceAtLeast(MIN_SINGLE_IMAGE_BUDGET_BYTES)) / compressibleCount
                } else {
                    totalBudget
                }

            return attachments.map { attachment ->
                if (!isCompressibleRasterImage(attachment.contentType)) {
                    attachment
                } else {
                    compressRasterImageIfNeeded(
                        attachment = attachment,
                        targetByteCap = perImageBudget,
                        maxWidth = carrierConfig.maxImageWidth,
                        maxHeight = carrierConfig.maxImageHeight,
                    )
                }
            }
        }

        private fun compressRasterImageIfNeeded(
            attachment: MmsAttachmentInput,
            targetByteCap: Int,
            maxWidth: Int,
            maxHeight: Int,
        ): MmsAttachmentInput {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(attachment.bytes, 0, attachment.bytes.size, boundsOpts)
            val srcWidth = boundsOpts.outWidth
            val srcHeight = boundsOpts.outHeight
            if (srcWidth <= 0 || srcHeight <= 0) {
                // Undecodable or synthetic test bytes without bitmap header: preserve as-is for size-cap check
                return attachment
            }

            val orientation = readExifOrientation(attachment.bytes)
            val (orientedWidth, orientedHeight) =
                if (orientation in SWAPPED_DIMENSION_ORIENTATIONS) {
                    srcHeight to srcWidth
                } else {
                    srcWidth to srcHeight
                }
            val withinDimensions = orientedWidth <= maxWidth && orientedHeight <= maxHeight
            if (withinDimensions && attachment.bytes.size <= targetByteCap && orientation == ExifInterface.ORIENTATION_NORMAL) {
                return attachment
            }

            val decodeOpts =
                BitmapFactory.Options().apply {
                    inSampleSize = computePowerOfTwoSampleSize(orientedWidth, orientedHeight, maxWidth, maxHeight)
                }
            val decoded =
                BitmapFactory.decodeByteArray(attachment.bytes, 0, attachment.bytes.size, decodeOpts)
                    ?: return attachment

            var oriented: Bitmap? = null
            var working: Bitmap? = null
            try {
                oriented = applyExifOrientation(decoded, orientation)
                if (oriented !== decoded) {
                    decoded.recycle()
                }
                working = scaleDownToFit(oriented, maxWidth, maxHeight)
                if (working !== oriented) {
                    oriented.recycle()
                }
                val finalBytes = compressToTargetCap(working, targetByteCap)
                val jpegFilename =
                    attachment.filename
                        .substringBeforeLast('.', attachment.filename)
                        .ifBlank { "image" } + ".jpg"
                return attachment.copy(
                    contentType = "image/jpeg",
                    bytes = finalBytes,
                    filename = jpegFilename,
                )
            } finally {
                listOfNotNull(working, oriented, decoded)
                    .distinct()
                    .filterNot(Bitmap::isRecycled)
                    .forEach(Bitmap::recycle)
            }
        }

        private fun readExifOrientation(bytes: ByteArray): Int =
            try {
                val rawOrientation =
                    ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                if (rawOrientation in TRANSFORMABLE_ORIENTATIONS) {
                    rawOrientation
                } else {
                    ExifInterface.ORIENTATION_NORMAL
                }
            } catch (_: IOException) {
                ExifInterface.ORIENTATION_NORMAL
            } catch (_: IllegalArgumentException) {
                ExifInterface.ORIENTATION_NORMAL
            }

        private fun applyExifOrientation(
            bitmap: Bitmap,
            orientation: Int,
        ): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.setRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.setRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
                else -> return bitmap
            }
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }

        private fun compressToTargetCap(
            initialBitmap: Bitmap,
            targetByteCap: Int,
        ): ByteArray {
            var bestBytes = compressAtQualitySteps(initialBitmap, targetByteCap)
            if (bestBytes.size <= targetByteCap) {
                return bestBytes
            }
            var currentBitmap = initialBitmap
            try {
                var round = 0
                while (round < MAX_DOWNSCALE_ROUNDS) {
                    round++
                    val nextBitmap = stepDownBitmap(currentBitmap)
                    if (nextBitmap === currentBitmap) {
                        break
                    }
                    if (currentBitmap !== initialBitmap && !currentBitmap.isRecycled) {
                        currentBitmap.recycle()
                    }
                    currentBitmap = nextBitmap
                    val candidateBytes = compressAtQualitySteps(currentBitmap, targetByteCap)
                    if (candidateBytes.size < bestBytes.size) {
                        bestBytes = candidateBytes
                    }
                    if (bestBytes.size <= targetByteCap) {
                        break
                    }
                }
            } finally {
                if (currentBitmap !== initialBitmap && !currentBitmap.isRecycled) {
                    currentBitmap.recycle()
                }
            }
            return bestBytes
        }

        private fun compressAtQualitySteps(
            bitmap: Bitmap,
            targetByteCap: Int,
        ): ByteArray {
            var bestBytes = ByteArray(0)
            for (quality in JPEG_QUALITY_STEPS) {
                val out = ByteArrayOutputStream(min(targetByteCap, 65_536))
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                val candidate = out.toByteArray()
                bestBytes = candidate
                if (candidate.size <= targetByteCap) {
                    break
                }
            }
            return bestBytes
        }

        private fun computePowerOfTwoSampleSize(
            srcWidth: Int,
            srcHeight: Int,
            maxWidth: Int,
            maxHeight: Int,
        ): Int {
            var sampleSize = 1
            while ((srcWidth / (sampleSize * 2)) >= maxWidth && (srcHeight / (sampleSize * 2)) >= maxHeight) {
                sampleSize *= 2
            }
            return max(1, sampleSize)
        }

        private fun scaleDownToFit(
            bitmap: Bitmap,
            maxWidth: Int,
            maxHeight: Int,
        ): Bitmap {
            if (bitmap.width <= maxWidth && bitmap.height <= maxHeight) return bitmap
            val ratio =
                min(
                    maxWidth.toFloat() / bitmap.width.toFloat(),
                    maxHeight.toFloat() / bitmap.height.toFloat(),
                )
            val targetW = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
            val targetH = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        }

        private fun stepDownBitmap(bitmap: Bitmap): Bitmap {
            val longestEdge = max(bitmap.width, bitmap.height)
            if (longestEdge <= MIN_DOWNSCALE_LONGEST_EDGE_PX) return bitmap
            val targetLongestEdge =
                (longestEdge * DOWNSCALE_FACTOR)
                    .roundToInt()
                    .coerceAtLeast(MIN_DOWNSCALE_LONGEST_EDGE_PX)
            if (targetLongestEdge >= longestEdge) return bitmap
            val scale = targetLongestEdge.toFloat() / longestEdge.toFloat()
            val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
            if (targetW == bitmap.width && targetH == bitmap.height) return bitmap
            return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        }

        private fun isCompressibleRasterImage(mimeType: String): Boolean =
            when (mimeType.lowercase(Locale.ROOT)) {
                "image/jpeg", "image/jpg", "image/png", "image/webp" -> true
                else -> false
            }

        companion object {
            const val DEFAULT_RESERVED_ENVELOPE_BYTES: Int = 8 * 1024
            private const val MIN_ATTACHMENT_BUDGET_BYTES: Int = 16 * 1024
            private const val MIN_SINGLE_IMAGE_BUDGET_BYTES: Int = 12 * 1024
            private const val MAX_DOWNSCALE_ROUNDS: Int = 4
            private const val DOWNSCALE_FACTOR: Float = 0.75f
            private const val MIN_DOWNSCALE_LONGEST_EDGE_PX: Int = 320
            private val JPEG_QUALITY_STEPS = intArrayOf(85, 70, 55, 40, 25)
            private val SWAPPED_DIMENSION_ORIENTATIONS =
                intArrayOf(
                    ExifInterface.ORIENTATION_ROTATE_90,
                    ExifInterface.ORIENTATION_ROTATE_270,
                    ExifInterface.ORIENTATION_TRANSPOSE,
                    ExifInterface.ORIENTATION_TRANSVERSE,
                )
            private val TRANSFORMABLE_ORIENTATIONS =
                intArrayOf(
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                    ExifInterface.ORIENTATION_ROTATE_180,
                    ExifInterface.ORIENTATION_FLIP_VERTICAL,
                    ExifInterface.ORIENTATION_TRANSPOSE,
                    ExifInterface.ORIENTATION_ROTATE_90,
                    ExifInterface.ORIENTATION_TRANSVERSE,
                    ExifInterface.ORIENTATION_ROTATE_270,
                )
        }
    }
