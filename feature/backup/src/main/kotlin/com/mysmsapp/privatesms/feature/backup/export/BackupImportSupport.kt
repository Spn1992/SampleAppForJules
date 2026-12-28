package com.mysmsapp.privatesms.feature.backup.export

import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.MmsFingerprintInput
import com.mysmsapp.privatesms.feature.backup.MmsPartDigest
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.restore.PlaintextAttachmentSource
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64

private const val MMS_SECONDS_UPPER_BOUND = 99_999_999_999L
private const val MILLIS_PER_SECOND = 1_000L
private const val SHA256_HEX_LENGTH = 64
private const val ASCII_MAX = 0x7F
private const val INVALID_BASE64_BYTE = 0xFF
private const val BASE64_WHITESPACE = " \n\r\t"
private const val TEMP_PART_SUFFIX = ".bin"

internal fun normalizeBackupMmsTimestamp(rawDate: Long): Long =
    if (rawDate in 1L..MMS_SECONDS_UPPER_BOUND) rawDate * MILLIS_PER_SECOND else rawDate

internal fun fingerprintBackupMmsRecord(
    fingerprinter: RestoreFingerprinter,
    record: MmsMessageRecord,
): String {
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

internal sealed interface StagedBackupAttachment : Closeable {
    fun openInputStream(): InputStream

    class InMemory(
        private val bytes: ByteArray,
    ) : StagedBackupAttachment {
        override fun openInputStream(): InputStream = ByteArrayInputStream(bytes)

        override fun close() = Unit
    }

    class TempFile(
        private val file: File,
    ) : StagedBackupAttachment {
        override fun openInputStream(): InputStream = file.inputStream()

        override fun close() {
            runCatching { file.delete() }
        }
    }
}

internal class StagedBackupAttachmentSource(
    private val attachments: Map<String, StagedBackupAttachment>,
    private val formatLabel: String,
) : PlaintextAttachmentSource,
    Closeable {
    override fun attachmentExists(sha256Hex: String): Boolean = attachments.containsKey(sha256Hex.lowercase())

    override fun openAttachmentInputStream(sha256Hex: String): InputStream {
        val staged =
            attachments[sha256Hex.lowercase()]
                ?: throw IOException("Missing staged $formatLabel attachment for digest $sha256Hex")
        return staged.openInputStream()
    }

    override fun close() {
        attachments.values.forEach { it.close() }
    }
}

internal data class DecodedBackupPart(
    val sha256Hex: String,
    val byteSize: Long,
    val staged: StagedBackupAttachment,
)

internal class ParsedBackupMms(
    val record: MmsMessageRecord,
    val attachmentSource: StagedBackupAttachmentSource?,
    val missingAttachments: Int,
    val warnings: List<String>,
) : Closeable {
    override fun close() {
        attachmentSource?.close()
    }
}

internal class BackupBase64PartDecoder(
    private val stagingDirectory: File?,
    private val spillThresholdBytes: Int,
    private val tempFilePrefix: String,
) {
    fun decodeOrNull(base64Data: String): DecodedBackupPart? =
        try {
            decode(base64Data)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun decode(base64Data: String): DecodedBackupPart {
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
            val decoded = finalizeDecodedPart(tempFile, memoryOut)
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
        val dir =
            stagingDirectory?.apply {
                if (!exists()) mkdirs()
            }
        val spilled = File.createTempFile(tempFilePrefix, TEMP_PART_SUFFIX, dir)
        val out = spilled.outputStream()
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

    private fun finalizeDecodedPart(
        spilledFile: File?,
        memoryOut: ByteArrayOutputStream?,
    ): DecodedBackupPart =
        if (spilledFile != null) {
            val digest = spilledFile.inputStream().use { PartPayloadHasher.hashStream(it) }
            DecodedBackupPart(
                sha256Hex = digest.sha256Hex,
                byteSize = digest.byteSize,
                staged = StagedBackupAttachment.TempFile(spilledFile),
            )
        } else {
            val bytes = memoryOut?.toByteArray() ?: ByteArray(0)
            val digest = PartPayloadHasher.hashBytes(bytes)
            DecodedBackupPart(
                sha256Hex = digest.sha256Hex,
                byteSize = digest.byteSize,
                staged = StagedBackupAttachment.InMemory(bytes),
            )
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
}

internal class BackupImportSession private constructor(
    private val fingerprinter: RestoreFingerprinter,
    private val restoreStore: SmsRestoreStore,
    private val conflictPolicy: ConflictResolutionPolicy,
    val contentSelection: RestoreContentSelection,
    private val existingMmsRecords: List<MmsMessageRecord>?,
    private val onProgress: ((XmlImportProgress) -> Unit)?,
) {
    private val useStreamingMms: Boolean = existingMmsRecords == null
    private val seenSmsFingerprints = HashSet<String>()
    private val seenMmsFingerprints =
        HashSet<String>(existingMmsRecords?.size ?: 0).apply {
            existingMmsRecords?.forEach { add(fingerprintBackupMmsRecord(fingerprinter, it)) }
        }
    private val newMmsRecords = mutableListOf<MmsMessageRecord>()
    private val smsBatch = ArrayList<SmsMessageRecord>(SMS_BATCH_SIZE)

    var processed: Int = 0
    private var importedSms: Int = 0
    private var importedMms: Int = 0
    private var skippedDuplicates: Int = 0
    private var skippedMalformed: Int = 0
    private var attachmentsRestored: Int = 0
    private var missingAttachments: Int = 0
    private val warnings = LinkedHashSet<String>()

    fun recordMalformed(warning: String? = null) {
        skippedMalformed++
        if (warning != null && warnings.size < MAX_WARNINGS) {
            warnings.add(warning)
        }
    }

    suspend fun enqueueSms(
        record: SmsMessageRecord,
        smsSession: SmsRestoreSession,
    ) {
        if (
            !contentSelection.matchesMessage(
                conversationKey = RestoreConversationKeyNormalizer.smsKey(record.address),
                timestampEpochMs = record.timestampEpochMs,
            )
        ) {
            return
        }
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
            return
        }
        smsBatch.add(record)
        if (smsBatch.size >= SMS_BATCH_SIZE) {
            flushSmsBatch(smsSession)
            emitProgress(force = true)
        }
    }

    suspend fun flushSmsBatch(smsSession: SmsRestoreSession) {
        if (smsBatch.isEmpty()) return
        val stats = smsSession.mergeSmsBatch(smsBatch, conflictPolicy)
        importedSms += stats.inserted + stats.conflictsOverwritten
        skippedDuplicates += stats.duplicatesSkipped + stats.conflictsPreserved
        smsBatch.clear()
    }

    suspend fun persistMms(staged: ParsedBackupMms) {
        val mmsRecord = staged.record
        val fp = fingerprintBackupMmsRecord(fingerprinter, mmsRecord)
        if (!seenMmsFingerprints.add(fp)) {
            skippedDuplicates++
            return
        }
        if (useStreamingMms) {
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

    suspend fun flushPendingMms() {
        if (existingMmsRecords != null && newMmsRecords.isNotEmpty()) {
            restoreStore.replaceAllMmsMessages(existingMmsRecords + newMmsRecords)
        }
    }

    fun emitProgress(force: Boolean) {
        if (force || (processed > 0 && processed % PROGRESS_INTERVAL == 0)) {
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

    fun toReport(): XmlImportReport =
        XmlImportReport(
            importedSms = importedSms,
            importedMms = importedMms,
            skippedDuplicates = skippedDuplicates,
            skippedMalformed = skippedMalformed,
            attachmentsRestored = attachmentsRestored,
            missingAttachments = missingAttachments,
            warnings = warnings.toList(),
        )

    companion object {
        private const val SMS_BATCH_SIZE = 200
        private const val PROGRESS_INTERVAL = 50
        private const val MAX_WARNINGS = 32

        suspend fun create(
            fingerprinter: RestoreFingerprinter,
            restoreStore: SmsRestoreStore,
            overwriteExisting: Boolean,
            contentSelection: RestoreContentSelection,
            onProgress: ((XmlImportProgress) -> Unit)?,
        ): BackupImportSession {
            val conflictPolicy =
                if (overwriteExisting) {
                    ConflictResolutionPolicy.OVERWRITE_CONFIRMED
                } else {
                    ConflictResolutionPolicy.KEEP_EXISTING
                }
            val existingMmsRecords =
                if (restoreStore.supportsStreamingMmsPersistence()) null else restoreStore.currentMmsMessages()
            return BackupImportSession(
                fingerprinter = fingerprinter,
                restoreStore = restoreStore,
                conflictPolicy = conflictPolicy,
                contentSelection = contentSelection,
                existingMmsRecords = existingMmsRecords,
                onProgress = onProgress,
            )
        }
    }
}
