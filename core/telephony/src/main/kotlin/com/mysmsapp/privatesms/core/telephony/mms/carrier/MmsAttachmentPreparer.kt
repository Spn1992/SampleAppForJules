package com.mysmsapp.privatesms.core.telephony.mms.carrier

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Compresses raster image attachments (`image/jpeg`, `image/png`, `image/webp`) to fit within
 * the per-SIM carrier [MmsCarrierConfig] image dimensions and remaining byte budget while leaving
 * non-raster attachments (`text/x-vcard`, audio, video) intact.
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
            val withinDimensions = srcWidth <= maxWidth && srcHeight <= maxHeight
            if (withinDimensions && attachment.bytes.size <= targetByteCap) {
                return attachment
            }

            val decodeOpts =
                BitmapFactory.Options().apply {
                    inSampleSize = computePowerOfTwoSampleSize(srcWidth, srcHeight, maxWidth, maxHeight)
                }
            val decoded =
                BitmapFactory.decodeByteArray(attachment.bytes, 0, attachment.bytes.size, decodeOpts)
                    ?: return attachment

            val working = scaleDownToFit(decoded, maxWidth, maxHeight)
            if (working !== decoded) {
                decoded.recycle()
            }

            try {
                var bestBytes: ByteArray? = null
                for (quality in JPEG_QUALITY_STEPS) {
                    val out = ByteArrayOutputStream(min(targetByteCap, 65_536))
                    working.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    val candidate = out.toByteArray()
                    bestBytes = candidate
                    if (candidate.size <= targetByteCap) {
                        break
                    }
                }
                val finalBytes = bestBytes ?: attachment.bytes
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
                working.recycle()
            }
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

        private fun isCompressibleRasterImage(mimeType: String): Boolean =
            when (mimeType.lowercase(Locale.ROOT)) {
                "image/jpeg", "image/jpg", "image/png", "image/webp" -> true
                else -> false
            }

        companion object {
            const val DEFAULT_RESERVED_ENVELOPE_BYTES: Int = 8 * 1024
            private const val MIN_ATTACHMENT_BUDGET_BYTES: Int = 16 * 1024
            private const val MIN_SINGLE_IMAGE_BUDGET_BYTES: Int = 12 * 1024
            private val JPEG_QUALITY_STEPS = intArrayOf(85, 70, 55, 40, 25)
        }
    }
