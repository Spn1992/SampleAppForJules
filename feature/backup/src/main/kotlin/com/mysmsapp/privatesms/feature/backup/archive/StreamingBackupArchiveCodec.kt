package com.mysmsapp.privatesms.feature.backup.archive

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BackupArchiveManifest(
    val schemaVersion: Int = BackupPayload.CURRENT_SCHEMA_VERSION,
    val format: String = FORMAT_PSMSBK01_ZIP_NDJSON_V1,
    val createdAtEpochMs: Long,
    val appVersion: String = "1.0.0",
) {
    companion object {
        const val FORMAT_PSMSBK01_ZIP_NDJSON_V1 = "PSMSBK01-ZIP-NDJSON-v1"
    }
}

@Serializable
data class BackupSettingRecord(
    val key: String,
    val value: String,
)

/**
 * Lazy, stream-oriented source for backup data so 100,000+ SMS records and 260 MiB+ of MMS
 * binary parts can be serialized directly into the encrypted `PSMSBK01` ZIP container without
 * loading the entire mailbox or attachments into heap memory.
 */
interface BackupContentSource {
    val schemaVersion: Int get() = BackupPayload.CURRENT_SCHEMA_VERSION
    val createdAtEpochMs: Long
    val appVersion: String get() = "1.0.0"

    fun smsRecords(): Sequence<SmsMessageRecord>
    fun mmsRecords(): Sequence<MmsMessageRecord> = emptySequence()
    fun senderRules(): Sequence<SenderRuleRecord> = emptySequence()
    fun reminders(): Sequence<ReminderRecord> = emptySequence()
    fun financeTransactions(): Sequence<FinanceTransactionRecord> = emptySequence()
    fun settings(): Map<String, String> = emptyMap()

    /**
     * Opens a raw binary stream for an MMS part referenced by [partId] (`parts/<partId>`),
     * or returns `null` if the part has no external binary payload (e.g. inline text only).
     */
    fun openMmsPartStream(partId: String): InputStream? = null

    companion object {
        fun fromPayload(
            payload: BackupPayload,
            mmsPartStreamOpener: (partId: String) -> InputStream? = { null },
        ): BackupContentSource = object : BackupContentSource {
            override val schemaVersion: Int = payload.schemaVersion
            override val createdAtEpochMs: Long = payload.createdAtEpochMs
            override val appVersion: String = payload.appVersion
            override fun smsRecords(): Sequence<SmsMessageRecord> = payload.messages.asSequence()
            override fun mmsRecords(): Sequence<MmsMessageRecord> = payload.mmsMessages.asSequence()
            override fun senderRules(): Sequence<SenderRuleRecord> = payload.senderRules.asSequence()
            override fun reminders(): Sequence<ReminderRecord> = payload.reminders.asSequence()
            override fun financeTransactions(): Sequence<FinanceTransactionRecord> =
                payload.financeTransactions.asSequence()
            override fun settings(): Map<String, String> = payload.settings
            override fun openMmsPartStream(partId: String): InputStream? = mmsPartStreamOpener(partId)
        }
    }
}

object StreamingBackupArchiveFormat {
    const val ENTRY_MANIFEST = "manifest.json"
    const val ENTRY_SMS_NDJSON = "sms.ndjson"
    const val ENTRY_MMS_NDJSON = "mms.ndjson"
    const val ENTRY_SENDER_RULES_NDJSON = "sender_rules.ndjson"
    const val ENTRY_REMINDERS_NDJSON = "reminders.ndjson"
    const val ENTRY_FINANCE_NDJSON = "finance_transactions.ndjson"
    const val ENTRY_SETTINGS_NDJSON = "settings.ndjson"
    const val PARTS_PREFIX = "parts/"

    const val DEFAULT_BATCH_SIZE = 1_000
    const val PART_IO_BUFFER_BYTES = 65_536

    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun partEntryPath(partId: String): String {
        val sanitized = sanitizePartId(partId)
        return "$PARTS_PREFIX$sanitized"
    }

    internal fun sanitizePartId(partId: String): String {
        require(partId.isNotBlank()) { "MMS partId must not be blank" }
        require(!partId.contains('/') && !partId.contains('\\') && !partId.contains("..")) {
            "Invalid MMS partId: $partId"
        }
        return partId
    }

    internal fun validateEntryName(name: String) {
        if (name.startsWith("/") || name.startsWith("\\") || name.contains("..")) {
            throw IOException("Unsafe ZIP entry path rejected: $name")
        }
    }
}

data class WrittenArchiveStats(
    val smsCount: Int = 0,
    val mmsCount: Int = 0,
    val senderRuleCount: Int = 0,
    val reminderCount: Int = 0,
    val financeRecordCount: Int = 0,
    val mmsPartCount: Int = 0,
)

/**
 * Single-pass streaming ZIP + NDJSON + binary MMS parts writer.
 *
 * Writes `manifest.json`, line-delimited NDJSON streams for SMS, MMS metadata, sender rules,
 * reminders, finance transactions, and settings, plus raw binary `parts/<partId>` entries directly
 * to [outputStream] without closing the caller's stream.
 */
object StreamingBackupArchiveWriter {

    @Throws(IOException::class)
    fun writeTo(
        outputStream: OutputStream,
        source: BackupContentSource,
    ): WrittenArchiveStats {
        var smsCount = 0
        var mmsCount = 0
        var senderRuleCount = 0
        var reminderCount = 0
        var financeRecordCount = 0
        var mmsPartCount = 0
        val zos = ZipOutputStream(NonClosingZipSink(outputStream), StandardCharsets.UTF_8)
        zos.use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)

            // 1. manifest.json
            val manifest = BackupArchiveManifest(
                schemaVersion = source.schemaVersion,
                createdAtEpochMs = source.createdAtEpochMs,
                appVersion = source.appVersion,
            )
            zip.putNextEntry(ZipEntry(StreamingBackupArchiveFormat.ENTRY_MANIFEST))
            val manifestBytes = StreamingBackupArchiveFormat.json
                .encodeToString(manifest)
                .toByteArray(StandardCharsets.UTF_8)
            zip.write(manifestBytes)
            zip.closeEntry()

            // 2. sms.ndjson
            smsCount = writeNdjsonEntry(zip, StreamingBackupArchiveFormat.ENTRY_SMS_NDJSON, source.smsRecords()) { record ->
                StreamingBackupArchiveFormat.json.encodeToString(record)
            }

            // 3. mms.ndjson (collect unique partIds that need binary entries while streaming)
            val binaryPartIds = LinkedHashSet<String>()
            mmsCount = writeNdjsonEntry(zip, StreamingBackupArchiveFormat.ENTRY_MMS_NDJSON, source.mmsRecords()) { record ->
                val normalizedParts = record.parts.map { part ->
                    val hasBinaryEntry = part.archiveEntryPath != null || part.inlineText == null
                    if (hasBinaryEntry) {
                        val safeId = StreamingBackupArchiveFormat.sanitizePartId(part.partId)
                        binaryPartIds.add(safeId)
                        part.copy(archiveEntryPath = StreamingBackupArchiveFormat.partEntryPath(safeId))
                    } else {
                        part
                    }
                }
                StreamingBackupArchiveFormat.json.encodeToString(record.copy(parts = normalizedParts))
            }

            // 4. sender_rules.ndjson
            senderRuleCount = writeNdjsonEntry(
                zip,
                StreamingBackupArchiveFormat.ENTRY_SENDER_RULES_NDJSON,
                source.senderRules(),
            ) { record ->
                StreamingBackupArchiveFormat.json.encodeToString(record)
            }

            // 5. reminders.ndjson
            reminderCount = writeNdjsonEntry(
                zip,
                StreamingBackupArchiveFormat.ENTRY_REMINDERS_NDJSON,
                source.reminders(),
            ) { record ->
                StreamingBackupArchiveFormat.json.encodeToString(record)
            }

            // 6. finance_transactions.ndjson
            financeRecordCount = writeNdjsonEntry(
                zip,
                StreamingBackupArchiveFormat.ENTRY_FINANCE_NDJSON,
                source.financeTransactions(),
            ) { record ->
                StreamingBackupArchiveFormat.json.encodeToString(record)
            }

            // 7. settings.ndjson
            writeNdjsonEntry(
                zip,
                StreamingBackupArchiveFormat.ENTRY_SETTINGS_NDJSON,
                source.settings().entries.asSequence().map { BackupSettingRecord(it.key, it.value) },
            ) { record ->
                StreamingBackupArchiveFormat.json.encodeToString(record)
            }

            // 8. parts/<partId> raw binary entries (DEFLATED level 0 = stored-block single-pass streaming)
            if (binaryPartIds.isNotEmpty()) {
                zip.setLevel(Deflater.NO_COMPRESSION)
                val ioBuffer = ByteArray(StreamingBackupArchiveFormat.PART_IO_BUFFER_BYTES)
                for (partId in binaryPartIds) {
                    val partStream = source.openMmsPartStream(partId) ?: continue
                    partStream.use { input ->
                        zip.putNextEntry(ZipEntry(StreamingBackupArchiveFormat.partEntryPath(partId)))
                        while (true) {
                            val read = input.read(ioBuffer)
                            if (read < 0) break
                            if (read > 0) {
                                zip.write(ioBuffer, 0, read)
                            }
                        }
                        zip.closeEntry()
                        mmsPartCount++
                    }
                }
            }

            zip.finish()
        }
        return WrittenArchiveStats(
            smsCount = smsCount,
            mmsCount = mmsCount,
            senderRuleCount = senderRuleCount,
            reminderCount = reminderCount,
            financeRecordCount = financeRecordCount,
            mmsPartCount = mmsPartCount,
        )
    }

    private fun <T> writeNdjsonEntry(
        zip: ZipOutputStream,
        entryName: String,
        records: Sequence<T>,
        encode: (T) -> String,
    ): Int {
        zip.putNextEntry(ZipEntry(entryName))
        val writer = BufferedWriter(OutputStreamWriter(zip, StandardCharsets.UTF_8), 16_384)
        var count = 0
        for (record in records) {
            writer.write(encode(record))
            writer.write('\n'.code)
            count++
        }
        writer.flush()
        zip.closeEntry()
        return count
    }

    private class NonClosingZipSink(private val delegate: OutputStream) : OutputStream() {
        override fun write(b: Int) = delegate.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = delegate.write(b, off, len)
        override fun flush() = delegate.flush()
        override fun close() = delegate.flush()
    }
}

interface StreamingArchiveVisitor {
    fun onManifest(manifest: BackupArchiveManifest) {}
    fun onSmsBatch(batch: List<SmsMessageRecord>) {}
    fun onMmsBatch(batch: List<MmsMessageRecord>) {}
    fun onSenderRulesBatch(batch: List<SenderRuleRecord>) {}
    fun onRemindersBatch(batch: List<ReminderRecord>) {}
    fun onFinanceBatch(batch: List<FinanceTransactionRecord>) {}
    fun onSettingsBatch(batch: List<BackupSettingRecord>) {}
    fun onMmsPart(partId: String, contentStream: InputStream) {}
}

/**
 * Bounded-memory streaming reader for `PSMSBK01` ZIP + NDJSON + binary MMS parts archives.
 */
object StreamingBackupArchiveReader {

    @Throws(IOException::class)
    fun readStagedZip(
        stagedZipFile: File,
        batchSize: Int = StreamingBackupArchiveFormat.DEFAULT_BATCH_SIZE,
        visitor: StreamingArchiveVisitor,
    ) {
        FileInputStream(stagedZipFile).use { fis ->
            readStream(fis, batchSize, visitor)
        }
    }

    @Throws(IOException::class)
    fun readStream(
        inputStream: InputStream,
        batchSize: Int = StreamingBackupArchiveFormat.DEFAULT_BATCH_SIZE,
        visitor: StreamingArchiveVisitor,
    ) {
        require(batchSize >= 1) { "batchSize must be >= 1" }
        ZipInputStream(inputStream, StandardCharsets.UTF_8).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                StreamingBackupArchiveFormat.validateEntryName(name)
                if (!entry.isDirectory) {
                    when {
                        name == StreamingBackupArchiveFormat.ENTRY_MANIFEST -> {
                            val manifestText = readSmallUtf8Entry(zis, MAX_MANIFEST_BYTES)
                            val manifest = StreamingBackupArchiveFormat.json
                                .decodeFromString<BackupArchiveManifest>(manifestText)
                            visitor.onManifest(manifest)
                        }
                        name == StreamingBackupArchiveFormat.ENTRY_SMS_NDJSON -> {
                            readNdjsonBatches(zis, batchSize, { line ->
                                StreamingBackupArchiveFormat.json.decodeFromString<SmsMessageRecord>(line)
                            }, visitor::onSmsBatch)
                        }
                        name == StreamingBackupArchiveFormat.ENTRY_MMS_NDJSON -> {
                            readNdjsonBatches(zis, batchSize, { line ->
                                StreamingBackupArchiveFormat.json.decodeFromString<MmsMessageRecord>(line)
                            }, visitor::onMmsBatch)
                        }
                        name == StreamingBackupArchiveFormat.ENTRY_SENDER_RULES_NDJSON -> {
                            readNdjsonBatches(zis, batchSize, { line ->
                                StreamingBackupArchiveFormat.json.decodeFromString<SenderRuleRecord>(line)
                            }, visitor::onSenderRulesBatch)
                        }
                        name == StreamingBackupArchiveFormat.ENTRY_REMINDERS_NDJSON -> {
                            readNdjsonBatches(zis, batchSize, { line ->
                                StreamingBackupArchiveFormat.json.decodeFromString<ReminderRecord>(line)
                            }, visitor::onRemindersBatch)
                        }
                        name == StreamingBackupArchiveFormat.ENTRY_FINANCE_NDJSON -> {
                            readNdjsonBatches(zis, batchSize, { line ->
                                StreamingBackupArchiveFormat.json.decodeFromString<FinanceTransactionRecord>(line)
                            }, visitor::onFinanceBatch)
                        }
                        name == StreamingBackupArchiveFormat.ENTRY_SETTINGS_NDJSON -> {
                            readNdjsonBatches(zis, batchSize, { line ->
                                StreamingBackupArchiveFormat.json.decodeFromString<BackupSettingRecord>(line)
                            }, visitor::onSettingsBatch)
                        }
                        name.startsWith(StreamingBackupArchiveFormat.PARTS_PREFIX) -> {
                            val partId = name.removePrefix(StreamingBackupArchiveFormat.PARTS_PREFIX)
                            if (partId.isNotEmpty()) {
                                StreamingBackupArchiveFormat.sanitizePartId(partId)
                                visitor.onMmsPart(partId, NonClosingZipEntryInputStream(zis))
                            }
                        }
                    }
                }
                zis.closeEntry()
            }
        }
    }

    private fun <T> readNdjsonBatches(
        zis: ZipInputStream,
        batchSize: Int,
        decode: (String) -> T,
        onBatch: (List<T>) -> Unit,
    ) {
        val reader = BufferedReader(
            InputStreamReader(NonClosingZipEntryInputStream(zis), StandardCharsets.UTF_8),
            16_384,
        )
        val batch = ArrayList<T>(minOf(batchSize, 1_024))
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            batch.add(decode(line))
            if (batch.size >= batchSize) {
                onBatch(batch.toList())
                batch.clear()
            }
        }
        if (batch.isNotEmpty()) {
            onBatch(batch.toList())
            batch.clear()
        }
    }

    private fun readSmallUtf8Entry(zis: ZipInputStream, maxBytes: Int): String {
        val buffer = ByteArray(4_096)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = zis.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Archive manifest exceeds maximum allowed size ($maxBytes bytes)")
            }
            out.write(buffer, 0, read)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private class NonClosingZipEntryInputStream(
        private val zis: ZipInputStream,
    ) : InputStream() {
        override fun read(): Int = zis.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = zis.read(b, off, len)
        override fun close() {
            // Do not close the underlying ZipInputStream; caller closes the entry.
        }
    }

    private const val MAX_MANIFEST_BYTES = 64 * 1024
}
