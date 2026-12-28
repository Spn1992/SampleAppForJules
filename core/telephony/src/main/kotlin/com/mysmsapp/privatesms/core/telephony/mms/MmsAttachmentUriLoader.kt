package com.mysmsapp.privatesms.core.telephony.mms

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.telephony.SubscriptionManager
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * UI-friendly draft attachment selected by the user from the local device media/document picker.
 */
data class DraftMmsAttachment(
    val uri: String,
    val contentType: String,
    val displayName: String,
    val sizeBytes: Long = 0L,
) {
    private val normalizedMime: String
        get() = contentType.lowercase(Locale.ROOT)

    val isImage: Boolean
        get() = normalizedMime.startsWith("image/")

    val isVideo: Boolean
        get() = normalizedMime.startsWith("video/")

    val isAudio: Boolean
        get() = normalizedMime.startsWith("audio/")

    val isVCard: Boolean
        get() = normalizedMime.contains("vcard")
}

/**
 * Live carrier MMS payload budget derived from [MmsCarrierConfig.maxMessageSizeBytes] and
 * [MmsAttachmentPreparer.prepareAttachments].
 */
data class MmsDraftBudgetState(
    val estimatedAttachmentsBytes: Int,
    val estimatedTotalBytes: Int,
    val maxMessageSizeBytes: Int = MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES,
) {
    val isOverBudget: Boolean
        get() = estimatedTotalBytes > maxMessageSizeBytes

    fun withTextBody(textBody: String): MmsDraftBudgetState {
        val textBytes = textBody.toByteArray(Charsets.UTF_8).size
        return copy(estimatedTotalBytes = estimatedAttachmentsBytes + textBytes)
    }

    fun formatBudgetLabel(): String = "${formatKiB(estimatedTotalBytes)} / ${formatKiB(maxMessageSizeBytes)} · MMS"

    companion object {
        fun fromFallbackSizes(
            attachments: List<DraftMmsAttachment>,
            textBody: String = "",
            maxMessageSizeBytes: Int = MmsCarrierConfig.DEFAULT_MAX_MESSAGE_SIZE_BYTES,
        ): MmsDraftBudgetState {
            val attachmentBytes =
                attachments
                    .sumOf { it.sizeBytes.coerceAtLeast(0L) }
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
            val textBytes = textBody.toByteArray(Charsets.UTF_8).size
            return MmsDraftBudgetState(
                estimatedAttachmentsBytes = attachmentBytes,
                estimatedTotalBytes = attachmentBytes + textBytes,
                maxMessageSizeBytes = max(1, maxMessageSizeBytes),
            )
        }

        fun formatKiB(bytes: Int): String {
            if (bytes <= 0) return "0 KB"
            val kib = ((bytes + 1023) / 1024).coerceAtLeast(1)
            return "$kib KB"
        }
    }
}

/**
 * Estimates post-compression MMS draft size against the active SIM's [MmsCarrierConfig] by
 * running [MmsAttachmentPreparer.prepareAttachments]. Must be called off the main thread.
 */
@Singleton
class MmsDraftBudgetEstimator
    @Inject
    constructor(
        private val attachmentPreparer: MmsAttachmentPreparer,
        private val carrierConfigResolver: MmsCarrierConfigResolver,
        private val attachmentUriLoader: MmsAttachmentUriLoader,
    ) {
        fun estimateBudget(
            attachments: List<DraftMmsAttachment>,
            textBody: String,
            subscriptionId: Int,
        ): MmsDraftBudgetState {
            val carrierConfig = resolveCarrierConfig(subscriptionId)
            val textBytes = textBody.toByteArray(Charsets.UTF_8).size
            if (attachments.isEmpty()) {
                return MmsDraftBudgetState(
                    estimatedAttachmentsBytes = 0,
                    estimatedTotalBytes = textBytes,
                    maxMessageSizeBytes = carrierConfig.maxMessageSizeBytes,
                )
            }
            val totalAttachmentBytes = estimateAttachmentsBytes(attachments, carrierConfig)
            return MmsDraftBudgetState(
                estimatedAttachmentsBytes = totalAttachmentBytes,
                estimatedTotalBytes = totalAttachmentBytes + textBytes,
                maxMessageSizeBytes = carrierConfig.maxMessageSizeBytes,
            )
        }

        private fun resolveCarrierConfig(subscriptionId: Int): MmsCarrierConfig {
            val effectiveSubId =
                if (subscriptionId >= 0) {
                    subscriptionId
                } else {
                    SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
                }
            return runCatching {
                carrierConfigResolver.resolveForSubscription(effectiveSubId)
            }.getOrElse {
                MmsCarrierConfig(subscriptionId = effectiveSubId)
            }
        }

        private fun estimateAttachmentsBytes(
            attachments: List<DraftMmsAttachment>,
            carrierConfig: MmsCarrierConfig,
        ): Int {
            val loadedInputs = ArrayList<MmsAttachmentInput>(attachments.size)
            var nonRasterMetadataBytes = 0L
            var fallbackUnreadableBytes = 0L
            for (draft in attachments) {
                if (!isCompressibleRasterImage(draft.contentType) && draft.sizeBytes > 0L) {
                    nonRasterMetadataBytes += draft.sizeBytes
                    continue
                }
                val uri = runCatching { draft.uri.toUri() }.getOrNull()
                val input = uri?.let { runCatching { attachmentUriLoader.readAttachmentInput(it) }.getOrNull() }
                if (input != null) {
                    loadedInputs += input
                } else {
                    fallbackUnreadableBytes += draft.sizeBytes.coerceAtLeast(0L)
                }
            }
            val preparedBytes =
                if (loadedInputs.isNotEmpty()) {
                    val reservedOverheadBytes =
                        computeReservedOverheadBytes(
                            nonRasterMetadataBytes = nonRasterMetadataBytes,
                            maxMessageSizeBytes = carrierConfig.maxMessageSizeBytes,
                        )
                    attachmentPreparer
                        .prepareAttachments(
                            attachments = loadedInputs,
                            carrierConfig = carrierConfig,
                            reservedEnvelopeOverheadBytes = reservedOverheadBytes,
                        ).sumOf { it.bytes.size.toLong() }
                } else {
                    0L
                }
            return (preparedBytes + nonRasterMetadataBytes + fallbackUnreadableBytes)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        }

        private fun computeReservedOverheadBytes(
            nonRasterMetadataBytes: Long,
            maxMessageSizeBytes: Int,
        ): Int {
            val cappedMetadataBytes =
                nonRasterMetadataBytes
                    .coerceAtLeast(0L)
                    .coerceAtMost(maxMessageSizeBytes.toLong().coerceAtLeast(0L))
            return (MmsAttachmentPreparer.DEFAULT_RESERVED_ENVELOPE_BYTES.toLong() + cappedMetadataBytes)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        }

        private fun isCompressibleRasterImage(mimeType: String): Boolean =
            when (mimeType.trim().lowercase(Locale.ROOT)) {
                "image/jpeg", "image/jpg", "image/png", "image/webp" -> true
                else -> false
            }
    }

/**
 * Reads local `content://` attachment metadata and bytes using Android's `ContentResolver`
 * without any network access.
 */
interface MmsAttachmentUriLoader {
    fun inspectUri(uri: Uri): DraftMmsAttachment?

    fun readAttachmentInput(uri: Uri): MmsAttachmentInput?

    fun isAttachmentReadable(uri: Uri): Boolean = readAttachmentInput(uri) != null
}

@Singleton
class AndroidMmsAttachmentUriLoader : MmsAttachmentUriLoader {
    private val context: Context
    private val draftMmsAttachmentStore: DraftMmsAttachmentStore?

    @Inject
    constructor(
        @ApplicationContext context: Context,
        draftMmsAttachmentStore: DraftMmsAttachmentStore,
    ) {
        this.context = context
        this.draftMmsAttachmentStore = draftMmsAttachmentStore
    }

    constructor(context: Context) {
        this.context = context
        this.draftMmsAttachmentStore = null
    }

    override fun inspectUri(uri: Uri): DraftMmsAttachment? {
        val rawUri = uri.toString()
        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(rawUri)) {
            return draftMmsAttachmentStore?.inspectStagedToken(rawUri)
        }
        if (!MmsDraftAttachmentCodec.isAllowedAttachmentUri(rawUri, context.packageName)) {
            return null
        }
        val resolver = context.contentResolver
        val rawMime = runCatching { resolver.getType(uri) }.getOrNull()
        var displayName: String? = null
        var sizeBytes = 0L

        runCatching {
            resolver
                .query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)?.trim()
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                        }
                    }
                }
        }

        val resolvedName =
            displayName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "attachment"
        val resolvedMime = normalizeMimeType(rawMime, resolvedName)

        return DraftMmsAttachment(
            uri = rawUri,
            contentType = resolvedMime,
            displayName = resolvedName,
            sizeBytes = sizeBytes,
        )
    }

    override fun isAttachmentReadable(uri: Uri): Boolean {
        val rawUri = uri.toString()
        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(rawUri)) {
            return draftMmsAttachmentStore?.isStagedTokenReadable(rawUri) == true
        }
        if (!MmsDraftAttachmentCodec.isAllowedAttachmentUri(rawUri, context.packageName)) {
            return false
        }
        val resolver = context.contentResolver
        val afdReadable =
            runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { true }
            }.getOrNull()
        if (afdReadable == true) {
            return true
        }
        return runCatching {
            resolver.openInputStream(uri)?.use { true } ?: false
        }.getOrDefault(false)
    }

    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
        val rawUri = uri.toString()
        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(rawUri)) {
            return draftMmsAttachmentStore?.readStagedAttachmentInput(rawUri)
        }
        if (!MmsDraftAttachmentCodec.isAllowedAttachmentUri(rawUri, context.packageName)) {
            return null
        }
        val draft = inspectUri(uri) ?: return null
        val bytes =
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(BUFFER_SIZE)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_READ_BYTES) {
                            return@use null
                        }
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
            }.getOrNull() ?: return null

        return MmsAttachmentInput(
            contentType = draft.contentType,
            bytes = bytes,
            filename = draft.displayName,
        )
    }

    companion object {
        private const val BUFFER_SIZE = 8 * 1024
        private const val MAX_READ_BYTES = 25 * 1024 * 1024

        internal fun normalizeMimeType(
            rawMime: String?,
            filename: String,
        ): String {
            val cleaned = rawMime?.trim()?.lowercase(Locale.ROOT)
            if (!cleaned.isNullOrBlank() && cleaned != "application/octet-stream") {
                return cleaned
            }
            val ext = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when (ext) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "mp4", "m4v" -> "video/mp4"
                "3gp" -> "video/3gpp"
                "mp3" -> "audio/mpeg"
                "m4a", "aac" -> "audio/mp4"
                "ogg" -> "audio/ogg"
                "amr" -> "audio/amr"
                "vcf" -> "text/x-vcard"
                "pdf" -> "application/pdf"
                else -> cleaned?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            }
        }
    }
}
