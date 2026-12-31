package com.mysmsapp.privatesms.feature.backup.export

import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummaryAccumulator
import com.mysmsapp.privatesms.feature.backup.restore.SmsPreviewMatchStatus

private const val SMIL_CONTENT_TYPE = "application/smil"
private const val TEXT_PLAIN_CONTENT_TYPE_PREFIX = "text/plain"

/**
 * Shared Pass 1 preview counter and [RestoreArchivePreview] builder used by both JSON and XML
 * backup preview scanners.
 */
internal class BackupPreviewScanBuilder {
    private val accumulator = RestoreConversationSummaryAccumulator()
    var smsCount: Int = 0
        private set
    var mmsCount: Int = 0
        private set
    var attachmentCount: Int = 0
        private set
    var newMessageCount: Int = 0
        private set
    var duplicateMessageCount: Int = 0
        private set
    var conflictingMessageCount: Int = 0
        private set

    fun recordSms(
        conversationKey: String,
        displayLabel: String,
        timestampEpochMs: Long,
        rawSnippet: String?,
        matchStatus: SmsPreviewMatchStatus? = null,
    ) {
        accumulator.recordMessage(
            conversationKey = conversationKey,
            displayLabel = displayLabel,
            timestampEpochMs = timestampEpochMs,
            rawSnippet = rawSnippet,
            matchStatus = matchStatus,
        )
        smsCount++
        when (matchStatus) {
            SmsPreviewMatchStatus.NEW -> newMessageCount++
            SmsPreviewMatchStatus.EXACT_DUPLICATE -> duplicateMessageCount++
            SmsPreviewMatchStatus.SLOT_CONFLICT -> conflictingMessageCount++
            null -> Unit
        }
    }

    fun recordMms(
        conversationKey: String,
        displayLabel: String,
        timestampEpochMs: Long,
        rawSnippet: String?,
        binaryPartCount: Int,
    ) {
        accumulator.recordMessage(
            conversationKey = conversationKey,
            displayLabel = displayLabel,
            timestampEpochMs = timestampEpochMs,
            rawSnippet = rawSnippet,
        )
        mmsCount++
        attachmentCount += binaryPartCount
    }

    fun build(): RestoreArchivePreview =
        RestoreArchivePreview(
            smsCount = smsCount,
            mmsCount = mmsCount,
            attachmentCount = attachmentCount,
            conflictingMessageCount = conflictingMessageCount,
            newMessageCount = newMessageCount,
            duplicateMessageCount = duplicateMessageCount,
            conversations = accumulator.buildSummaries(),
            earliestTimestampEpochMs = accumulator.earliestTimestampEpochMs,
            latestTimestampEpochMs = accumulator.latestTimestampEpochMs,
        )
}

/**
 * Shared Pass 1 MMS part accumulator aligned with Pass 2 importer semantics:
 * - Ignores empty content types and `application/smil` layout parts.
 * - Counts any part carrying binary `data` as an attachment rather than inline text.
 * - Captures the first non-blank inline `text/plain` snippet via
 *   [RestoreConversationKeyNormalizer.truncateSnippet].
 */
internal class BackupPreviewMmsPartAccumulator {
    var textSnippet: String? = null
        private set
    var hasAnyPart: Boolean = false
        private set
    var binaryPartCount: Int = 0
        private set

    fun recordPart(
        contentType: String,
        text: String?,
        hasBinaryData: Boolean,
    ) {
        val normalizedContentType = contentType.trim()
        if (normalizedContentType.isEmpty() || normalizedContentType.equals(SMIL_CONTENT_TYPE, ignoreCase = true)) {
            return
        }
        hasAnyPart = true
        if (hasBinaryData) {
            binaryPartCount++
        } else if (
            textSnippet == null &&
            normalizedContentType.startsWith(TEXT_PLAIN_CONTENT_TYPE_PREFIX, ignoreCase = true) &&
            !text.isNullOrBlank()
        ) {
            textSnippet = RestoreConversationKeyNormalizer.truncateSnippet(text)
        }
    }
}
