package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.Xml
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream

data class XmlImportProgress(
    val processedElements: Int = 0,
    val importedSms: Int = 0,
    val importedMms: Int = 0,
    val skippedDuplicates: Int = 0,
)

data class XmlImportReport(
    val importedSms: Int = 0,
    val importedMms: Int = 0,
    val skippedDuplicates: Int = 0,
    val skippedMalformed: Int = 0,
    val attachmentsRestored: Int = 0,
    val missingAttachments: Int = 0,
    val warnings: List<String> = emptyList(),
)

/**
 * Streaming pull-based (`XmlPullParser`) importer for *SMS Backup & Restore* `.xml` files.
 *
 * Parses `<sms>` and `<mms>` elements in bounded memory, decodes base64 binary MMS `<part>`
 * payloads (spilling payloads larger than [spillThresholdBytes] to temporary files in
 * [stagingDirectory] and deleting them immediately after each insert), deduplicates against
 * existing messages using canonical [RestoreFingerprinter] digests, and never overwrites existing
 * messages unless [overwriteExisting] is explicitly confirmed.
 */
class SmsBackupRestoreXmlImporter(
    private val fingerprinter: RestoreFingerprinter = RestoreFingerprinter(),
    private val stagingDirectory: File? = null,
    private val spillThresholdBytes: Int = DEFAULT_SPILL_THRESHOLD_BYTES,
) {
    private val partDecoder =
        BackupBase64PartDecoder(
            stagingDirectory = stagingDirectory,
            spillThresholdBytes = spillThresholdBytes,
            tempFilePrefix = TEMP_PART_PREFIX,
        )

    /**
     * Pass 1 streaming scan for SyncTech `.xml` exports.
     *
     * Collects bounded per-conversation summaries, archive date bounds, and aggregate SMS/MMS/
     * attachment counts without writing to [SmsRestoreStore], decoding base64 payloads, or
     * retaining full message bodies in RAM.
     */
    suspend fun scanPreview(inputStream: InputStream): RestoreArchivePreview = SmsBackupRestoreXmlPreviewScanner.scanPreview(inputStream)

    suspend fun importStream(
        inputStream: InputStream,
        restoreStore: SmsRestoreStore,
        overwriteExisting: Boolean = false,
        onProgress: ((XmlImportProgress) -> Unit)? = null,
        contentSelection: RestoreContentSelection = RestoreContentSelection(),
    ): XmlImportReport {
        if (!contentSelection.includeSms) {
            return XmlImportReport()
        }
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(inputStream, Charsets.UTF_8.name())

        val state =
            BackupImportSession.create(
                fingerprinter = fingerprinter,
                restoreStore = restoreStore,
                overwriteExisting = overwriteExisting,
                contentSelection = contentSelection,
                onProgress = onProgress,
            )

        restoreStore.openSmsRestoreSession().use { smsSession ->
            // Preload existing SMS fingerprints only if in-memory store is small; session handles provider dedup.
            importDocument(parser, smsSession, state)
            state.flushSmsBatch(smsSession)
        }

        state.flushPendingMms()
        state.emitProgress(force = true)
        return state.toReport()
    }

    private suspend fun importDocument(
        parser: XmlPullParser,
        smsSession: SmsRestoreSession,
        state: BackupImportSession,
    ) {
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            currentCoroutineContext().ensureActive()
            if (eventType == XmlPullParser.START_TAG) {
                when (parser.name.lowercase()) {
                    "sms" -> importSmsElement(parser, smsSession, state)
                    "mms" -> importMmsElement(parser, state)
                }
            }
            eventType = parser.next()
        }
    }

    private suspend fun importSmsElement(
        parser: XmlPullParser,
        smsSession: SmsRestoreSession,
        state: BackupImportSession,
    ) {
        state.processed++
        val record = parseSmsElement(parser)
        if (record == null) {
            state.recordMalformed()
        } else {
            state.enqueueSms(record, smsSession)
        }
    }

    private suspend fun importMmsElement(
        parser: XmlPullParser,
        state: BackupImportSession,
    ) {
        state.processed++
        processMmsElement(parser, state)
        state.emitProgress(force = false)
    }

    private suspend fun processMmsElement(
        parser: XmlPullParser,
        state: BackupImportSession,
    ) {
        val contentSelection = state.contentSelection
        val rawDate = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull()
        val mmsTimestampMs = rawDate?.let(::normalizeBackupMmsTimestamp)
        if (mmsTimestampMs == null || mmsTimestampMs <= 0L) {
            skipCurrentXmlSubtree(parser)
            state.recordMalformed()
            return
        }
        if (!contentSelection.matchesTimestamp(mmsTimestampMs)) {
            skipCurrentXmlSubtree(parser)
            return
        }
        val parsedMms =
            parseMmsElement(
                parser = parser,
                includeAttachments = contentSelection.includeMmsAttachments,
            )
        if (parsedMms == null) {
            state.recordMalformed()
            return
        }
        parsedMms.use { staged ->
            if (contentSelection.matchesConversation(RestoreConversationKeyNormalizer.mmsKey(staged.record))) {
                state.persistMms(staged)
            }
        }
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
    private fun parseMmsElement(
        parser: XmlPullParser,
        includeAttachments: Boolean = true,
    ): ParsedBackupMms? {
        val rawDate = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull() ?: return null
        val timestampMs = normalizeBackupMmsTimestamp(rawDate)
        if (timestampMs <= 0L) return null

        val messageBox =
            parser
                .getAttributeValue(null, "msg_box")
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?: Telephony.Mms.MESSAGE_BOX_INBOX
        val messageId = parser.getAttributeValue(null, "m_id")?.takeIf { it.isNotBlank() && it != "null" }
        val subject = parser.getAttributeValue(null, "sub")?.takeIf { it.isNotBlank() && it != "null" }
        val simSlot = parser.getAttributeValue(null, "sub_id")?.toIntOrNull()?.takeIf { it > 0 } ?: 1

        val addresses = mutableListOf<MmsAddressRecord>()
        val parts = mutableListOf<MmsPartRecord>()
        val stagedAttachments = HashMap<String, StagedBackupAttachment>()
        val warnings = mutableListOf<String>()
        var missingAttachments = 0
        var depth = 1
        var seqCounter = 0
        var returned = false

        try {
            while (depth > 0) {
                val next = parser.next()
                when (next) {
                    XmlPullParser.START_TAG -> {
                        depth++
                        when (parser.name.lowercase()) {
                            "addr" -> {
                                val addr = parser.getAttributeValue(null, "address")?.trim().orEmpty()
                                val addrType =
                                    parser
                                        .getAttributeValue(null, "type")
                                        ?.toIntOrNull()
                                        ?: MmsAddressRole.TYPE_FROM
                                if (addr.isNotEmpty() && !addr.equals("insert-address-token", ignoreCase = true)) {
                                    addresses += MmsAddressRecord(type = addrType, address = addr)
                                }
                            }

                            "part" -> {
                                val ct = parser.getAttributeValue(null, "ct")?.trim().orEmpty()
                                val seq = parser.getAttributeValue(null, "seq")?.toIntOrNull() ?: seqCounter
                                val name =
                                    parser.getAttributeValue(null, "name")?.takeIf { it.isNotBlank() && it != "null" }
                                        ?: parser.getAttributeValue(null, "cl")?.takeIf { it.isNotBlank() && it != "null" }
                                val text = parser.getAttributeValue(null, "text")?.takeIf { it != "null" }
                                val data = parser.getAttributeValue(null, "data")?.takeIf { it.isNotBlank() && it != "null" }
                                if (ct.isNotEmpty() && !ct.equals("application/smil", ignoreCase = true)) {
                                    if (data != null && includeAttachments) {
                                        val decoded = partDecoder.decodeOrNull(data)
                                        if (decoded != null) {
                                            val existing = stagedAttachments.putIfAbsent(decoded.sha256Hex, decoded.staged)
                                            if (existing != null) {
                                                decoded.staged.close()
                                            }
                                            parts +=
                                                MmsPartRecord(
                                                    seq = seq,
                                                    contentType = ct,
                                                    fileName = name.orEmpty(),
                                                    inlineText = null,
                                                    blobSha256 = decoded.sha256Hex,
                                                    byteSize = decoded.byteSize,
                                                )
                                        } else {
                                            missingAttachments++
                                            val label = name?.takeIf { it.isNotBlank() } ?: ct
                                            warnings.add(
                                                "Skipped malformed base64 media in MMS part '$label'; restored metadata only.",
                                            )
                                            parts +=
                                                MmsPartRecord(
                                                    seq = seq,
                                                    contentType = ct,
                                                    fileName = name.orEmpty(),
                                                    inlineText = text,
                                                    blobSha256 = null,
                                                    byteSize = 0L,
                                                )
                                        }
                                    } else if (data == null) {
                                        val textBytes = text?.toByteArray(Charsets.UTF_8)?.size?.toLong() ?: 0L
                                        parts +=
                                            MmsPartRecord(
                                                seq = seq,
                                                contentType = ct,
                                                fileName = name.orEmpty(),
                                                inlineText = text,
                                                blobSha256 = null,
                                                byteSize = textBytes,
                                            )
                                    }
                                    seqCounter++
                                }
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> depth--
                    XmlPullParser.END_DOCUMENT -> break
                }
            }

            if (addresses.isEmpty() && parts.isEmpty()) return null

            val record =
                MmsMessageRecord(
                    timestampEpochMs = timestampMs,
                    messageBox = messageBox,
                    messageId = messageId,
                    subject = subject,
                    addresses = addresses,
                    parts = parts,
                    simSlot = simSlot,
                )
            val attachmentSource =
                if (stagedAttachments.isEmpty()) {
                    null
                } else {
                    StagedBackupAttachmentSource(stagedAttachments, formatLabel = FORMAT_LABEL)
                }
            returned = true
            return ParsedBackupMms(
                record = record,
                attachmentSource = attachmentSource,
                missingAttachments = missingAttachments,
                warnings = warnings,
            )
        } finally {
            if (!returned) {
                stagedAttachments.values.forEach { it.close() }
            }
        }
    }

    companion object {
        private const val FORMAT_LABEL = "XML"
        private const val TEMP_PART_PREFIX = "xml-mms-part-"
        const val DEFAULT_SPILL_THRESHOLD_BYTES: Int = 256 * 1024
    }
}

private fun parseSmsElement(parser: XmlPullParser): SmsMessageRecord? {
    val address = parser.getAttributeValue(null, "address")?.trim().orEmpty()
    val dateRaw = parser.getAttributeValue(null, "date")?.trim()
    val timestampMs = dateRaw?.toLongOrNull() ?: return null
    if (address.isEmpty() || timestampMs <= 0L) return null

    val body = parser.getAttributeValue(null, "body").orEmpty()
    val type =
        parser
            .getAttributeValue(null, "type")
            ?.toIntOrNull()
            ?.takeIf { it > 0 }
            ?: Telephony.Sms.MESSAGE_TYPE_INBOX
    val simSlot = parser.getAttributeValue(null, "sub_id")?.toIntOrNull()?.takeIf { it > 0 } ?: 1

    return SmsMessageRecord(
        address = address,
        body = body,
        timestampEpochMs = timestampMs,
        isIncoming = type == Telephony.Sms.MESSAGE_TYPE_INBOX,
        simSlot = simSlot,
        smsType = type,
    )
}

private fun skipCurrentXmlSubtree(parser: XmlPullParser) {
    var depth = 1
    while (depth > 0) {
        when (parser.next()) {
            XmlPullParser.START_TAG -> depth++
            XmlPullParser.END_TAG -> depth--
            XmlPullParser.END_DOCUMENT -> break
        }
    }
}
