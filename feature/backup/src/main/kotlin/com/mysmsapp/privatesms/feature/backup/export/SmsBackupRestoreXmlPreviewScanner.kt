package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.Xml
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummaryAccumulator
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Pass 1 streaming preview scanner for SyncTech `.xml` exports.
 *
 * Collects bounded per-conversation summaries, archive date bounds, and aggregate SMS/MMS/
 * attachment counts without writing to [SmsRestoreStore], decoding base64 payloads, or
 * retaining full message bodies in RAM.
 */
internal object SmsBackupRestoreXmlPreviewScanner {
    suspend fun scanPreview(inputStream: InputStream): RestoreArchivePreview {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(inputStream, StandardCharsets.UTF_8.name())

        val accumulator = RestoreConversationSummaryAccumulator()
        val counters = ScanCounters()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            currentCoroutineContext().ensureActive()
            if (eventType == XmlPullParser.START_TAG) {
                handleStartTag(parser, accumulator, counters)
            }
            eventType = parser.next()
        }

        return RestoreArchivePreview(
            smsCount = counters.smsCount,
            mmsCount = counters.mmsCount,
            attachmentCount = counters.attachmentCount,
            conversations = accumulator.buildSummaries(),
            earliestTimestampEpochMs = accumulator.earliestTimestampEpochMs,
            latestTimestampEpochMs = accumulator.latestTimestampEpochMs,
        )
    }

    private class ScanCounters {
        var smsCount: Int = 0
        var mmsCount: Int = 0
        var attachmentCount: Int = 0
    }

    private fun handleStartTag(
        parser: XmlPullParser,
        accumulator: RestoreConversationSummaryAccumulator,
        counters: ScanCounters,
    ) {
        when (parser.name.lowercase()) {
            "sms" -> if (scanSmsElement(parser, accumulator)) counters.smsCount++
            "mms" -> {
                val mmsAttachments = scanMmsElement(parser, accumulator)
                if (mmsAttachments >= 0) {
                    counters.mmsCount++
                    counters.attachmentCount += mmsAttachments
                }
            }
        }
    }

    private fun scanSmsElement(
        parser: XmlPullParser,
        accumulator: RestoreConversationSummaryAccumulator,
    ): Boolean {
        val address = parser.getAttributeValue(null, "address")?.trim().orEmpty()
        val timestampMs = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull() ?: return false
        if (address.isEmpty() || timestampMs <= 0L) return false
        val contactName = parser.getAttributeValue(null, "contact_name")
        val body = parser.getAttributeValue(null, "body")
        accumulator.recordMessage(
            conversationKey = RestoreConversationKeyNormalizer.smsKey(address),
            displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(address, contactName),
            timestampEpochMs = timestampMs,
            rawSnippet = body,
        )
        return true
    }

    private class MmsPreviewState {
        val addresses = mutableListOf<Pair<Int, String>>()
        var textSnippet: String? = null
        var hasAnyPart: Boolean = false
        var binaryPartCount: Int = 0
    }

    private fun scanMmsElement(
        parser: XmlPullParser,
        accumulator: RestoreConversationSummaryAccumulator,
    ): Int {
        val rawDate = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull()
        val timestampMs = rawDate?.let { normalizeMmsTimestamp(it) } ?: -1L
        val messageBox =
            parser
                .getAttributeValue(null, "msg_box")
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?: Telephony.Mms.MESSAGE_BOX_INBOX
        val contactName = parser.getAttributeValue(null, "contact_name")
        val subject = parser.getAttributeValue(null, "sub")?.takeIf { it.isNotBlank() && it != "null" }

        val state = MmsPreviewState()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    handleMmsChildTag(parser, state)
                }

                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }

        if (timestampMs <= 0L || (state.addresses.isEmpty() && !state.hasAnyPart)) return -1
        accumulator.recordMessage(
            conversationKey = RestoreConversationKeyNormalizer.mmsKey(messageBox, state.addresses),
            displayLabel = RestoreConversationKeyNormalizer.mmsDisplayLabel(messageBox, state.addresses, contactName),
            timestampEpochMs = timestampMs,
            rawSnippet = state.textSnippet ?: subject,
        )
        return state.binaryPartCount
    }

    private fun handleMmsChildTag(
        parser: XmlPullParser,
        state: MmsPreviewState,
    ) {
        when (parser.name.lowercase()) {
            "addr" -> {
                val addr = parser.getAttributeValue(null, "address")?.trim().orEmpty()
                val addrType = parser.getAttributeValue(null, "type")?.toIntOrNull() ?: MmsAddressRole.TYPE_FROM
                if (addr.isNotEmpty() && !addr.equals("insert-address-token", ignoreCase = true)) {
                    state.addresses += addrType to addr
                }
            }

            "part" -> recordMmsPart(parser, state)
        }
    }

    private fun recordMmsPart(
        parser: XmlPullParser,
        state: MmsPreviewState,
    ) {
        val ct = parser.getAttributeValue(null, "ct")?.trim().orEmpty()
        if (ct.isEmpty() || ct.equals("application/smil", ignoreCase = true)) return
        state.hasAnyPart = true
        val hasData = parser.getAttributeValue(null, "data")?.let { it.isNotBlank() && it != "null" } == true
        if (hasData) {
            state.binaryPartCount++
        } else if (state.textSnippet == null && ct.startsWith("text/plain", ignoreCase = true)) {
            val partText = parser.getAttributeValue(null, "text")?.takeIf { it != "null" }
            if (!partText.isNullOrBlank()) {
                state.textSnippet = RestoreConversationKeyNormalizer.truncateSnippet(partText)
            }
        }
    }

    private fun normalizeMmsTimestamp(rawDate: Long): Long = if (rawDate in 1L..99_999_999_999L) rawDate * 1_000L else rawDate
}
