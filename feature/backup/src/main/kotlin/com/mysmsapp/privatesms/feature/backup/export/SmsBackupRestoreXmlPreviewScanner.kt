package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.Xml
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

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
        parser.setInput(inputStream, Charsets.UTF_8.name())

        val previewBuilder = BackupPreviewScanBuilder()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            currentCoroutineContext().ensureActive()
            if (eventType == XmlPullParser.START_TAG) {
                handleStartTag(parser, previewBuilder)
            }
            eventType = parser.next()
        }

        return previewBuilder.build()
    }

    private fun handleStartTag(
        parser: XmlPullParser,
        previewBuilder: BackupPreviewScanBuilder,
    ) {
        when (parser.name.lowercase()) {
            "sms" -> scanSmsElement(parser, previewBuilder)
            "mms" -> scanMmsElement(parser, previewBuilder)
        }
    }

    private fun scanSmsElement(
        parser: XmlPullParser,
        previewBuilder: BackupPreviewScanBuilder,
    ) {
        val address = parser.getAttributeValue(null, "address")?.trim().orEmpty()
        val timestampMs = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull() ?: return
        if (address.isEmpty() || timestampMs <= 0L) return
        val contactName = parser.getAttributeValue(null, "contact_name")
        val body = parser.getAttributeValue(null, "body")
        previewBuilder.recordSms(
            conversationKey = RestoreConversationKeyNormalizer.smsKey(address),
            displayLabel = RestoreConversationKeyNormalizer.smsDisplayLabel(address, contactName),
            timestampEpochMs = timestampMs,
            rawSnippet = body,
        )
    }

    private class MmsPreviewState {
        val addresses = mutableListOf<Pair<Int, String>>()
        val parts = BackupPreviewMmsPartAccumulator()
    }

    private fun scanMmsElement(
        parser: XmlPullParser,
        previewBuilder: BackupPreviewScanBuilder,
    ) {
        val rawDate = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull()
        val timestampMs = rawDate?.let(::normalizeBackupMmsTimestamp) ?: -1L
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

        if (timestampMs <= 0L || (state.addresses.isEmpty() && !state.parts.hasAnyPart)) return
        previewBuilder.recordMms(
            conversationKey = RestoreConversationKeyNormalizer.mmsKey(messageBox, state.addresses),
            displayLabel = RestoreConversationKeyNormalizer.mmsDisplayLabel(messageBox, state.addresses, contactName),
            timestampEpochMs = timestampMs,
            rawSnippet = state.parts.textSnippet ?: subject,
            binaryPartCount = state.parts.binaryPartCount,
        )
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
        val hasData = parser.getAttributeValue(null, "data")?.let { it.isNotBlank() && it != "null" } == true
        val partText = parser.getAttributeValue(null, "text")?.takeIf { it != "null" }
        state.parts.recordPart(contentType = ct, text = partText, hasBinaryData = hasData)
    }
}
