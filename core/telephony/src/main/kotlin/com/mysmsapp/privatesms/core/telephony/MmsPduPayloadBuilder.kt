package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.android.messaging.mmslib.ContentType
import com.android.messaging.mmslib.pdu.CharacterSets
import com.android.messaging.mmslib.pdu.EncodedStringValue
import com.android.messaging.mmslib.pdu.PduBody
import com.android.messaging.mmslib.pdu.PduComposer
import com.android.messaging.mmslib.pdu.PduHeaders
import com.android.messaging.mmslib.pdu.PduPart
import com.android.messaging.mmslib.pdu.SendReq
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsAttachmentDraft
import com.mysmsapp.privatesms.core.model.MmsCarrierLimits
import com.mysmsapp.privatesms.core.model.MmsSendRequest
import java.io.ByteArrayOutputStream
import kotlin.math.max

class MmsPayloadTooLargeException(
    val actualBytes: Int,
    val limitBytes: Int,
    message: String = "MMS payload ($actualBytes bytes) exceeds carrier limit ($limitBytes bytes)"
) : Exception(message)

data class ComposedMmsPdu(
    val sendReq: SendReq,
    val pduBytes: ByteArray,
    val partCount: Int
)

/**
 * Compresses image attachments to carrier dimension/byte limits from `SmsManager.getCarrierConfigValues()`,
 * validates audio/video/vCard sizes, generates SMIL (`application/smil`) presentation XML, and
 * composes the binary `M-Send.req` PDU via the adapted Apache-2.0 AOSP `PduComposer`.
 */
class MmsPduPayloadBuilder(
    private val context: Context,
    private val logger: PrivacySafeLogger = PrivacySafeLogger()
) {

    fun composeSendReq(
        request: MmsSendRequest,
        limits: MmsCarrierLimits,
        epochSeconds: Long = System.currentTimeMillis() / 1000L
    ): ComposedMmsPdu {
        require(request.recipients.isNotEmpty()) { "At least one recipient is required" }
        require(limits.isMmsEnabled) { "MMS is disabled by carrier configuration on this SIM" }
        require(request.recipients.size <= limits.recipientLimit) {
            "Recipient count (${request.recipients.size}) exceeds carrier limit (${limits.recipientLimit})"
        }
        if (request.recipients.size > 1 && !limits.isGroupMmsEnabled) {
            throw IllegalArgumentException("Group MMS is not supported on the selected carrier")
        }

        val sendReq = SendReq()
        sendReq.mmsVersion = PduHeaders.CURRENT_MMS_VERSION
        sendReq.date = epochSeconds
        sendReq.transactionId = "T${request.transferId.take(24)}".toByteArray(Charsets.US_ASCII)
        sendReq.messageClass = PduHeaders.MESSAGE_CLASS_PERSONAL_STR.toByteArray(Charsets.US_ASCII)
        sendReq.expiry = DEFAULT_EXPIRY_SECONDS
        sendReq.priority = PduHeaders.PRIORITY_NORMAL
        sendReq.deliveryReport = if (request.requestDeliveryReport) PduHeaders.VALUE_YES else PduHeaders.VALUE_NO
        sendReq.readReport = if (request.requestReadReport) PduHeaders.VALUE_YES else PduHeaders.VALUE_NO
        sendReq.contentType = ContentType.MMS_MULTIPART_RELATED.toByteArray(Charsets.US_ASCII)
        // Per OMA MMS spec, outbound M-Send.req uses Insert-address-token (handled automatically when FROM is unset or empty)
        sendReq.from = EncodedStringValue("")

        val encodedRecipients = request.recipients
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { EncodedStringValue(CharacterSets.UTF_8, it) }
            .toTypedArray()
        sendReq.to = encodedRecipients

        val trimmedSubject = request.subject?.trim()?.take(limits.maxSubjectLength)
        if (!trimmedSubject.isNullOrEmpty()) {
            sendReq.subject = EncodedStringValue(CharacterSets.UTF_8, trimmedSubject)
        }

        val pduBody = buildCompressedBody(
            bodyText = request.bodyText,
            attachments = request.attachments,
            limits = limits
        )
        sendReq.body = pduBody

        val rawBytes = PduComposer(context, sendReq).make()
            ?: throw IllegalStateException("AOSP PduComposer failed to serialize SendReq")
        sendReq.messageSize = rawBytes.size.toLong()

        if (rawBytes.size > limits.maxMessageSizeBytes) {
            throw MmsPayloadTooLargeException(
                actualBytes = rawBytes.size,
                limitBytes = limits.maxMessageSizeBytes
            )
        }

        logger.d(
            TAG,
            "composed_send_req",
            mapOf(
                "sizeBytes" to rawBytes.size,
                "maxSizeBytes" to limits.maxMessageSizeBytes,
                "partCount" to pduBody.partsNum
            )
        )

        return ComposedMmsPdu(
            sendReq = sendReq,
            pduBytes = rawBytes,
            partCount = pduBody.partsNum
        )
    }

    private fun buildCompressedBody(
        bodyText: String?,
        attachments: List<MmsAttachmentDraft>,
        limits: MmsCarrierLimits
    ): PduBody {
        val body = PduBody()
        val slideRefs = mutableListOf<SmilPartRef>()
        var remainingBudget = limits.attachmentBudgetBytes

        // 1. Add non-image attachments first (vCard, audio, video) so images compress into remaining budget
        val imageDrafts = mutableListOf<Pair<Int, MmsAttachmentDraft>>()
        attachments.forEachIndexed { index, draft ->
            val normalizedMime = normalizeMimeType(draft.mimeType)
            if (isCompressibleRasterImage(normalizedMime)) {
                imageDrafts += index to draft.copy(mimeType = normalizedMime)
            } else {
                val rawBytes = loadAttachmentBytes(draft)
                if (rawBytes.size > remainingBudget) {
                    throw MmsPayloadTooLargeException(
                        actualBytes = rawBytes.size,
                        limitBytes = limits.maxMessageSizeBytes
                    )
                }
                remainingBudget -= rawBytes.size
                val partName = safeSyntheticPartName(index, normalizedMime)
                val part = createBinaryPart(
                    contentId = "part_$index",
                    partName = partName,
                    mimeType = normalizedMime,
                    bytes = rawBytes
                )
                body.addPart(part)
                slideRefs += SmilPartRef(partName = partName, mimeType = normalizedMime)
            }
        }

        // 2. Add UTF-8 text part if present
        if (!bodyText.isNullOrEmpty()) {
            val textBytes = bodyText.toByteArray(Charsets.UTF_8)
            if (textBytes.size > remainingBudget) {
                throw MmsPayloadTooLargeException(
                    actualBytes = textBytes.size,
                    limitBytes = limits.maxMessageSizeBytes
                )
            }
            remainingBudget -= textBytes.size
            val textPartName = "text_0.txt"
            val textPart = PduPart().apply {
                charset = CharacterSets.UTF_8
                contentType = ContentType.TEXT_PLAIN.toByteArray(Charsets.US_ASCII)
                contentId = "<text_0>".toByteArray(Charsets.US_ASCII)
                contentLocation = textPartName.toByteArray(Charsets.US_ASCII)
                name = textPartName.toByteArray(Charsets.US_ASCII)
                data = textBytes
            }
            body.addPart(textPart)
            slideRefs += SmilPartRef(partName = textPartName, mimeType = ContentType.TEXT_PLAIN)
        }

        // 3. Compress raster images iteratively to fit per-image share of remaining carrier budget
        if (imageDrafts.isNotEmpty()) {
            val perImageBudget = (remainingBudget / imageDrafts.size).coerceAtLeast(8_192)
            imageDrafts.forEach { (index, draft) ->
                val rawBytes = loadAttachmentBytes(draft)
                val compressed = compressImageToCarrierLimits(
                    sourceBytes = rawBytes,
                    sourceMime = draft.mimeType,
                    maxWidth = limits.maxImageWidthPx,
                    maxHeight = limits.maxImageHeightPx,
                    maxBytes = perImageBudget
                )
                remainingBudget -= compressed.bytes.size
                val partName = safeSyntheticPartName(index, compressed.mimeType)
                val part = createBinaryPart(
                    contentId = "img_$index",
                    partName = partName,
                    mimeType = compressed.mimeType,
                    bytes = compressed.bytes
                )
                body.addPart(part)
                slideRefs += SmilPartRef(partName = partName, mimeType = compressed.mimeType)
            }
        }

        // 4. Prepend SMIL presentation part as part 0
        val smilXml = SmilBuilder.buildSmilDocument(
            refs = slideRefs,
            maxWidth = limits.maxImageWidthPx,
            maxHeight = limits.maxImageHeightPx
        )
        val smilPart = PduPart().apply {
            contentId = "<smil>".toByteArray(Charsets.US_ASCII)
            contentLocation = "smil.xml".toByteArray(Charsets.US_ASCII)
            name = "smil.xml".toByteArray(Charsets.US_ASCII)
            contentType = ContentType.APP_SMIL.toByteArray(Charsets.US_ASCII)
            charset = CharacterSets.UTF_8
            data = smilXml.toByteArray(Charsets.UTF_8)
        }
        body.addPart(0, smilPart)

        return body
    }

    data class CompressedImageResult(
        val bytes: ByteArray,
        val mimeType: String,
        val width: Int,
        val height: Int
    )

    fun compressImageToCarrierLimits(
        sourceBytes: ByteArray,
        sourceMime: String,
        maxWidth: Int,
        maxHeight: Int,
        maxBytes: Int
    ): CompressedImageResult {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, boundsOpts)

        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) {
            if (sourceBytes.size <= maxBytes) {
                return CompressedImageResult(sourceBytes, ContentType.IMAGE_JPEG, 0, 0)
            }
            throw MmsPayloadTooLargeException(sourceBytes.size, maxBytes, "Invalid or undecodable image exceeds limit")
        }

        if (sourceBytes.size <= maxBytes && srcW <= maxWidth && srcH <= maxHeight && sourceMime == ContentType.IMAGE_JPEG) {
            return CompressedImageResult(sourceBytes, ContentType.IMAGE_JPEG, srcW, srcH)
        }

        var inSampleSize = 1
        while ((srcW / inSampleSize) > maxWidth * 2 || (srcH / inSampleSize) > maxHeight * 2) {
            inSampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            this.inPreferredConfig = Bitmap.Config.RGB_565
        }
        var workingBitmap = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, decodeOpts)
            ?: throw IllegalArgumentException("Unable to decode image attachment")

        if (workingBitmap.width > maxWidth || workingBitmap.height > maxHeight) {
            val scale = minOf(
                maxWidth.toFloat() / workingBitmap.width.toFloat(),
                maxHeight.toFloat() / workingBitmap.height.toFloat()
            )
            val targetW = max(1, (workingBitmap.width * scale).toInt())
            val targetH = max(1, (workingBitmap.height * scale).toInt())
            val scaled = Bitmap.createScaledBitmap(workingBitmap, targetW, targetH, true)
            if (scaled !== workingBitmap) {
                workingBitmap.recycle()
                workingBitmap = scaled
            }
        }

        val qualitySteps = intArrayOf(88, 75, 60, 45, 30, 20)
        repeat(4) { downscalePass ->
            for (quality in qualitySteps) {
                val out = ByteArrayOutputStream()
                workingBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                val encoded = out.toByteArray()
                if (encoded.size <= maxBytes) {
                    val finalW = workingBitmap.width
                    val finalH = workingBitmap.height
                    workingBitmap.recycle()
                    return CompressedImageResult(
                        bytes = encoded,
                        mimeType = ContentType.IMAGE_JPEG,
                        width = finalW,
                        height = finalH
                    )
                }
            }
            if (downscalePass < 3 && workingBitmap.width > 64 && workingBitmap.height > 64) {
                val nextW = max(32, (workingBitmap.width * 0.7f).toInt())
                val nextH = max(32, (workingBitmap.height * 0.7f).toInt())
                val smaller = Bitmap.createScaledBitmap(workingBitmap, nextW, nextH, true)
                if (smaller !== workingBitmap) {
                    workingBitmap.recycle()
                    workingBitmap = smaller
                }
            }
        }

        val lastAttempt = ByteArrayOutputStream().also {
            workingBitmap.compress(Bitmap.CompressFormat.JPEG, 15, it)
        }.toByteArray()
        workingBitmap.recycle()
        if (lastAttempt.size <= maxBytes) {
            return CompressedImageResult(lastAttempt, ContentType.IMAGE_JPEG, 32, 32)
        }
        throw MmsPayloadTooLargeException(lastAttempt.size, maxBytes)
    }

    private fun loadAttachmentBytes(draft: MmsAttachmentDraft): ByteArray {
        draft.rawBytes?.let { return it }
        val uriStr = draft.contentUriString
            ?: throw IllegalArgumentException("Attachment draft requires either rawBytes or contentUriString")
        val uri = Uri.parse(uriStr)
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalArgumentException("Unable to open attachment stream")
    }

    private fun createBinaryPart(
        contentId: String,
        partName: String,
        mimeType: String,
        bytes: ByteArray
    ): PduPart = PduPart().apply {
        this.contentType = mimeType.toByteArray(Charsets.US_ASCII)
        this.contentId = "<$contentId>".toByteArray(Charsets.US_ASCII)
        this.contentLocation = partName.toByteArray(Charsets.US_ASCII)
        this.name = partName.toByteArray(Charsets.US_ASCII)
        this.filename = partName.toByteArray(Charsets.US_ASCII)
        if (mimeType.equals(ContentType.TEXT_VCARD, ignoreCase = true)) {
            this.charset = CharacterSets.UTF_8
        }
        this.data = bytes
    }

    private fun normalizeMimeType(rawMime: String): String {
        val lower = rawMime.trim().lowercase()
        return when {
            lower == "image/jpg" -> ContentType.IMAGE_JPEG
            lower == "text/vcard" || lower == "text/x-vcard" -> ContentType.TEXT_VCARD
            else -> lower
        }
    }

    private fun isCompressibleRasterImage(mime: String): Boolean =
        mime == ContentType.IMAGE_JPEG ||
            mime == ContentType.IMAGE_PNG ||
            mime == "image/webp" ||
            mime == ContentType.IMAGE_X_MS_BMP

    /**
     * Generates a synthetic, PII-free part filename so original local device filenames
     * (which may include personal names or timestamps) are never leaked over the air or in logs.
     */
    private fun safeSyntheticPartName(index: Int, mimeType: String): String {
        val ext = when {
            mimeType == ContentType.IMAGE_JPEG -> "jpg"
            mimeType == ContentType.IMAGE_PNG -> "png"
            mimeType == ContentType.IMAGE_GIF -> "gif"
            mimeType.equals(ContentType.TEXT_VCARD, ignoreCase = true) -> "vcf"
            mimeType.startsWith("audio/amr") -> "amr"
            mimeType.startsWith("audio/aac") -> "aac"
            mimeType.startsWith("audio/mp4") || mimeType.startsWith("audio/m4a") -> "m4a"
            mimeType.startsWith("audio/mpeg") || mimeType.startsWith("audio/mp3") -> "mp3"
            mimeType.startsWith("audio/ogg") || mimeType == ContentType.AUDIO_OGG -> "ogg"
            mimeType.startsWith("video/3gp") -> "3gp"
            mimeType.startsWith("video/") -> "mp4"
            else -> "bin"
        }
        return "attachment_$index.$ext"
    }

    companion object {
        private const val TAG = "MmsPduPayloadBuilder"
        private const val DEFAULT_EXPIRY_SECONDS: Long = 7L * 24L * 60L * 60L // 7 days
    }
}

data class SmilPartRef(
    val partName: String,
    val mimeType: String
)

object SmilBuilder {
    fun buildSmilDocument(
        refs: List<SmilPartRef>,
        maxWidth: Int,
        maxHeight: Int
    ): String {
        val sb = StringBuilder()
        sb.append("<smil><head><layout>")
        sb.append("<root-layout width=\"").append(maxWidth).append("px\" height=\"").append(maxHeight).append("px\"/>")
        sb.append("<region id=\"Image\" left=\"0\" top=\"0\" width=\"100%\" height=\"80%\" fit=\"meet\"/>")
        sb.append("<region id=\"Text\" left=\"0\" top=\"80%\" width=\"100%\" height=\"20%\" fit=\"scroll\"/>")
        sb.append("</layout></head><body><par dur=\"5000ms\">")
        refs.forEach { ref ->
            val escaped = escapeXmlAttr(ref.partName)
            when {
                ref.mimeType.startsWith("image/") ->
                    sb.append("<img src=\"").append(escaped).append("\" region=\"Image\"/>")
                ref.mimeType == ContentType.TEXT_PLAIN ->
                    sb.append("<text src=\"").append(escaped).append("\" region=\"Text\"/>")
                ref.mimeType.startsWith("audio/") || ref.mimeType == ContentType.AUDIO_OGG ->
                    sb.append("<audio src=\"").append(escaped).append("\"/>")
                ref.mimeType.startsWith("video/") ->
                    sb.append("<video src=\"").append(escaped).append("\" region=\"Image\"/>")
                else ->
                    sb.append("<ref src=\"").append(escaped).append("\"/>")
            }
        }
        sb.append("</par></body></smil>")
        return sb.toString()
    }

    private fun escapeXmlAttr(value: String): String =
        value.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
}
