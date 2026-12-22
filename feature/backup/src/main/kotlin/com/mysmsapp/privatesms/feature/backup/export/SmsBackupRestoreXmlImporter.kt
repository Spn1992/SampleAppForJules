package com.mysmsapp.privatesms.feature.backup.export

import android.provider.Telephony
import android.util.Xml
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsFingerprintInput
import com.mysmsapp.privatesms.feature.backup.MmsPartDigest
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.restore.PlaintextAttachmentSource
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Base64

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
) {
    val totalImported: Int
        get() = importedSms + importedMms
}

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
    /**
     * Pass 1 streaming scan for SyncTech `.xml` exports.
     *
     * Collects bounded per-conversation summaries, archive date bounds, and aggregate SMS/MMS/
     * attachment counts without writing to [SmsRestoreStore], decoding base64 payloads, or
     * retaining full message bodies in RAM.
     */
    suspend fun scanPreview(inputStream: InputStream): RestoreArchivePreview = SmsBackupRestoreXmlPreviewScanner.scanPreview(inputStream)

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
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
        parser.setInput(inputStream, StandardCharsets.UTF_8.name())

        val conflictPolicy =
            if (overwriteExisting) {
                ConflictResolutionPolicy.OVERWRITE_CONFIRMED
            } else {
                ConflictResolutionPolicy.KEEP_EXISTING
            }

        val seenSmsFingerprints = HashSet<String>()
        val useStreamingMms = restoreStore.supportsStreamingMmsPersistence()
        val existingMmsRecords = if (useStreamingMms) emptyList() else restoreStore.currentMmsMessages()
        val seenMmsFingerprints = HashSet<String>(existingMmsRecords.size)
        existingMmsRecords.forEach { seenMmsFingerprints.add(fingerprintMmsRecord(it)) }
        val newMmsRecords = mutableListOf<MmsMessageRecord>()
        val smsBatch = ArrayList<SmsMessageRecord>(SMS_BATCH_SIZE)

        var importedSms = 0
        var importedMms = 0
        var skippedDuplicates = 0
        var skippedMalformed = 0
        var attachmentsRestored = 0
        var missingAttachments = 0
        val warnings = LinkedHashSet<String>()
        var processed = 0

        restoreStore.openSmsRestoreSession().use { smsSession ->
            // Preload existing SMS fingerprints only if in-memory store is small; session handles provider dedup.
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                currentCoroutineContext().ensureActive()
                if (eventType == XmlPullParser.START_TAG) {
                    when (parser.name.lowercase()) {
                        "sms" -> {
                            processed++
                            val record = parseSmsElement(parser)
                            if (record == null) {
                                skippedMalformed++
                            } else if (
                                contentSelection.matchesMessage(
                                    conversationKey = RestoreConversationKeyNormalizer.smsKey(record.address),
                                    timestampEpochMs = record.timestampEpochMs,
                                )
                            ) {
                                val fp =
                                    fingerprinter
                                        .fingerprintSms(
                                            address = record.address,
                                            timestamp = EpochMillis(record.timestampEpochMs),
                                            body = record.body,
                                            messageType = record.smsType ?: if (record.isIncoming) 1 else 2,
                                        ).value
                                if (!seenSmsFingerprints.add(fp)) {
                                    skippedDuplicates++
                                } else {
                                    smsBatch.add(record)
                                    if (smsBatch.size >= SMS_BATCH_SIZE) {
                                        val stats = smsSession.mergeSmsBatch(smsBatch, conflictPolicy)
                                        importedSms += stats.inserted + stats.conflictsOverwritten
                                        skippedDuplicates += stats.duplicatesSkipped + stats.conflictsPreserved
                                        smsBatch.clear()
                                        onProgress?.invoke(
                                            XmlImportProgress(
                                                processedElements = processed,
                                                importedSms = importedSms,
                                                importedMms = importedMms,
                                                skippedDuplicates = skippedDuplicates,
                                            ),
                                        )
                                    }
                                }
                            }
                        }

                        "mms" -> {
                            processed++
                            val rawDate = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull()
                            val mmsTimestampMs = rawDate?.let { normalizeXmlMmsTimestamp(it) }
                            if (mmsTimestampMs == null || mmsTimestampMs <= 0L) {
                                skipCurrentXmlSubtree(parser)
                                skippedMalformed++
                            } else if (!contentSelection.matchesTimestamp(mmsTimestampMs)) {
                                skipCurrentXmlSubtree(parser)
                            } else {
                                val parsedMms =
                                    parseMmsElement(
                                        parser = parser,
                                        includeAttachments = contentSelection.includeMmsAttachments,
                                    )
                                if (parsedMms == null) {
                                    skippedMalformed++
                                } else {
                                    parsedMms.use { staged ->
                                        val mmsRecord = staged.record
                                        if (
                                            !contentSelection.matchesConversation(
                                                RestoreConversationKeyNormalizer.mmsKey(mmsRecord),
                                            )
                                        ) {
                                            return@use
                                        }
                                        val fp = fingerprintMmsRecord(mmsRecord)
                                        if (!seenMmsFingerprints.add(fp)) {
                                            skippedDuplicates++
                                        } else if (useStreamingMms) {
                                            val result =
                                                restoreStore.insertRestoredMms(
                                                    record = mmsRecord,
                                                    blobTable = emptyMap(),
                                                    blobSource = null,
                                                    plaintextAttachmentSource = staged.attachmentSource,
                                                )
                                            if (result.inserted) {
                                                importedMms++
                                                attachmentsRestored += result.attachmentsRestored
                                                missingAttachments += staged.missingAttachments + result.missingAttachments
                                                warnings.addAll(staged.warnings)
                                                warnings.addAll(result.warnings)
                                            } else if (result.duplicateSkipped) {
                                                skippedDuplicates++
                                            } else {
                                                missingAttachments += staged.missingAttachments + result.missingAttachments
                                                warnings.addAll(staged.warnings)
                                                warnings.addAll(result.warnings)
                                            }
                                        } else {
                                            newMmsRecords += mmsRecord
                                            importedMms++
                                            missingAttachments += staged.missingAttachments
                                            warnings.addAll(staged.warnings)
                                        }
                                    }
                                }
                            }
                            if (processed % PROGRESS_INTERVAL == 0) {
                                onProgress?.invoke(
                                    XmlImportProgress(
                                        processedElements = processed,
                                        importedSms = importedSms,
                                        importedMms = importedMms,
                                        skippedDuplicates = skippedDuplicates,
                                    ),
                                )
                            }
                        }
                    }
                }
                eventType = parser.next()
            }

            if (smsBatch.isNotEmpty()) {
                val stats = smsSession.mergeSmsBatch(smsBatch, conflictPolicy)
                importedSms += stats.inserted + stats.conflictsOverwritten
                skippedDuplicates += stats.duplicatesSkipped + stats.conflictsPreserved
                smsBatch.clear()
            }
        }

        if (!useStreamingMms && newMmsRecords.isNotEmpty()) {
            restoreStore.replaceAllMmsMessages(existingMmsRecords + newMmsRecords)
        }

        onProgress?.invoke(
            XmlImportProgress(
                processedElements = processed,
                importedSms = importedSms,
                importedMms = importedMms,
                skippedDuplicates = skippedDuplicates,
            ),
        )

        return XmlImportReport(
            importedSms = importedSms,
            importedMms = importedMms,
            skippedDuplicates = skippedDuplicates,
            skippedMalformed = skippedMalformed,
            attachmentsRestored = attachmentsRestored,
            missingAttachments = missingAttachments,
            warnings = warnings.toList(),
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
    private fun parseMmsElement(
        parser: XmlPullParser,
        includeAttachments: Boolean = true,
    ): ParsedXmlMms? {
        val rawDate = parser.getAttributeValue(null, "date")?.trim()?.toLongOrNull() ?: return null
        val timestampMs = normalizeXmlMmsTimestamp(rawDate)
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
        val stagedAttachments = HashMap<String, StagedXmlAttachment>()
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
                                        val decoded = decodeBase64PartOrNull(data)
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
                                        val textBytes = text?.toByteArray(StandardCharsets.UTF_8)?.size?.toLong() ?: 0L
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
                    StagedPlaintextAttachmentSource(stagedAttachments)
                }
            returned = true
            return ParsedXmlMms(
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

    private fun decodeBase64PartOrNull(base64Data: String): DecodedXmlPart? =
        try {
            decodeBase64Part(base64Data)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun decodeBase64Part(base64Data: String): DecodedXmlPart {
        var tempFile: File? = null
        var fileOut: FileOutputStream? = null
        var memoryOut: ByteArrayOutputStream? = ByteArrayOutputStream()
        var totalBytes = 0L
        var succeeded = false
        try {
            val decoderStream = Base64.getDecoder().wrap(WhitespaceStrippingAsciiInputStream(base64Data))
            val buffer = ByteArray(PartPayloadHasher.BUFFER_SIZE_BYTES)
            while (true) {
                val read = decoderStream.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                if (fileOut == null && totalBytes + read > spillThresholdBytes) {
                    val (spilled, out) = spillMemoryBufferToTempFile(memoryOut)
                    tempFile = spilled
                    fileOut = out
                    memoryOut = null
                }
                writeDecodedChunk(fileOut, memoryOut, buffer, read)
                totalBytes += read
            }
            fileOut?.close()
            fileOut = null
            val decoded = finalizeDecodedXmlPart(tempFile, memoryOut)
            succeeded = true
            return decoded
        } finally {
            runCatching { fileOut?.close() }
            if (!succeeded) {
                runCatching { tempFile?.delete() }
            }
        }
    }

    private fun spillMemoryBufferToTempFile(memoryOut: ByteArrayOutputStream?): Pair<File, FileOutputStream> {
        val spilled = File.createTempFile(TEMP_PART_PREFIX, TEMP_PART_SUFFIX, resolveStagingDirectory())
        val out = FileOutputStream(spilled)
        val buffered = memoryOut?.toByteArray()
        if (buffered != null && buffered.isNotEmpty()) {
            out.write(buffered)
        }
        return spilled to out
    }

    private fun writeDecodedChunk(
        fileOut: FileOutputStream?,
        memoryOut: ByteArrayOutputStream?,
        buffer: ByteArray,
        length: Int,
    ) {
        if (fileOut != null) {
            fileOut.write(buffer, 0, length)
        } else {
            memoryOut?.write(buffer, 0, length)
        }
    }

    private fun finalizeDecodedXmlPart(
        spilledFile: File?,
        memoryOut: ByteArrayOutputStream?,
    ): DecodedXmlPart =
        if (spilledFile != null) {
            val digest = spilledFile.inputStream().use { PartPayloadHasher.hashStream(it) }
            DecodedXmlPart(
                sha256Hex = digest.sha256Hex,
                byteSize = digest.byteSize,
                staged = StagedXmlAttachment.TempFile(spilledFile),
            )
        } else {
            val bytes = memoryOut?.toByteArray() ?: ByteArray(0)
            val digest = PartPayloadHasher.hashBytes(bytes)
            DecodedXmlPart(
                sha256Hex = digest.sha256Hex,
                byteSize = digest.byteSize,
                staged = StagedXmlAttachment.InMemory(bytes),
            )
        }

    private fun resolveStagingDirectory(): File? =
        stagingDirectory?.apply {
            if (!exists()) mkdirs()
        }

    private fun fingerprintMmsRecord(record: MmsMessageRecord): String {
        val partDigests =
            record.parts.map { part ->
                val binarySha =
                    part.blobSha256
                        ?.trim()
                        ?.lowercase()
                        ?.takeIf { it.length == SHA256_HEX_LENGTH }
                if (binarySha != null) {
                    MmsPartDigest(
                        contentType = part.contentType,
                        payloadSha256Hex = binarySha,
                        fileName = part.fileName,
                        byteSize = part.byteSize.coerceAtLeast(0L),
                    )
                } else {
                    val hashed = PartPayloadHasher.hashTextNfc(part.inlineText.orEmpty())
                    MmsPartDigest(
                        contentType = part.contentType,
                        payloadSha256Hex = hashed.sha256Hex,
                        fileName = part.fileName,
                        byteSize = hashed.byteSize,
                    )
                }
            }
        return fingerprinter
            .fingerprintMms(
                MmsFingerprintInput(
                    messageId = record.messageId,
                    transactionId = null,
                    timestamp = EpochMillis(record.timestampEpochMs),
                    messageBox = record.messageBox,
                    subject = record.subject,
                    addresses = record.addresses.map { MmsAddressRole(type = it.type, address = it.address) },
                    parts = partDigests,
                ),
            ).value
    }

    private sealed interface StagedXmlAttachment : Closeable {
        fun openInputStream(): InputStream

        class InMemory(
            private val bytes: ByteArray,
        ) : StagedXmlAttachment {
            override fun openInputStream(): InputStream = ByteArrayInputStream(bytes)

            override fun close() = Unit
        }

        class TempFile(
            private val file: File,
        ) : StagedXmlAttachment {
            override fun openInputStream(): InputStream = FileInputStream(file)

            override fun close() {
                runCatching { file.delete() }
            }
        }
    }

    private class StagedPlaintextAttachmentSource(
        private val attachments: Map<String, StagedXmlAttachment>,
    ) : PlaintextAttachmentSource,
        Closeable {
        override fun attachmentExists(sha256Hex: String): Boolean = attachments.containsKey(sha256Hex.lowercase())

        override fun openAttachmentInputStream(sha256Hex: String): InputStream {
            val staged =
                attachments[sha256Hex.lowercase()]
                    ?: throw IOException("Missing staged XML attachment for digest $sha256Hex")
            return staged.openInputStream()
        }

        override fun close() {
            attachments.values.forEach { it.close() }
        }
    }

    private data class DecodedXmlPart(
        val sha256Hex: String,
        val byteSize: Long,
        val staged: StagedXmlAttachment,
    )

    private class ParsedXmlMms(
        val record: MmsMessageRecord,
        val attachmentSource: StagedPlaintextAttachmentSource?,
        val missingAttachments: Int,
        val warnings: List<String>,
    ) : Closeable {
        override fun close() {
            attachmentSource?.close()
        }
    }

    private class WhitespaceStrippingAsciiInputStream(
        private val source: String,
    ) : InputStream() {
        private var index = 0

        override fun read(): Int {
            while (index < source.length) {
                val ch = source[index++]
                if (ch in BASE64_WHITESPACE) continue
                val code = ch.code
                return if (code in 0..ASCII_MAX) code else INVALID_BASE64_BYTE
            }
            return -1
        }
    }

    companion object {
        private const val SMS_BATCH_SIZE = 200
        private const val PROGRESS_INTERVAL = 50
        private const val SHA256_HEX_LENGTH = 64
        private const val ASCII_MAX = 0x7F
        private const val INVALID_BASE64_BYTE = 0xFF
        private const val BASE64_WHITESPACE = " \n\r\t"
        private const val TEMP_PART_PREFIX = "xml-mms-part-"
        private const val TEMP_PART_SUFFIX = ".bin"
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

private fun normalizeXmlMmsTimestamp(rawDate: Long): Long = if (rawDate in 1L..99_999_999_999L) rawDate * 1000L else rawDate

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
