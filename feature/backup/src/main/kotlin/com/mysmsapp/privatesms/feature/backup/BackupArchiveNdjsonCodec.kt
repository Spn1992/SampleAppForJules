package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

@Serializable
sealed interface NdjsonArchiveRecord {
    @Serializable
    @SerialName("header")
    data class Header(
        val schemaVersion: Int = BackupPayload.CURRENT_SCHEMA_VERSION,
        val backupId: String,
        val createdAtEpochMs: Long,
        val appVersion: String = "1.0.0",
        val settings: Map<String, String> = emptyMap(),
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("sms")
    data class Sms(
        val record: SmsMessageRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("mms")
    data class Mms(
        val record: MmsMessageRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("rule")
    data class Rule(
        val record: SenderRuleRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("reminder")
    data class Reminder(
        val record: ReminderRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("finance")
    data class Finance(
        val record: FinanceTransactionRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("blob")
    data class BlobRef(
        val record: SidecarBlobReference,
    ) : NdjsonArchiveRecord
}

data class ExtractedManifestBlobs(
    val referencedBlobShas: Set<String>,
    val blobReferencesBySha: Map<String, SidecarBlobReference>,
)

/**
 * Streaming newline-delimited JSON (NDJSON) codec for `PSMSBK01` metadata archives.
 *
 * Writes and parses one compact JSON line per record so 100,000+ SMS/MMS metadata records
 * stream in O(1) memory under `-Xmx256m`.
 */
object BackupArchiveNdjsonCodec {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            classDiscriminator = "type"
        }

    fun openWriter(outputStream: OutputStream): NdjsonRecordWriter =
        NdjsonRecordWriter(
            BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8), 32 * 1024),
        )

    fun forEachRecord(
        inputStream: InputStream,
        onRecord: (NdjsonArchiveRecord) -> Unit,
    ) {
        val reader = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8), 32 * 1024)
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val record = json.decodeFromString<NdjsonArchiveRecord>(line)
            onRecord(record)
        }
    }

    suspend fun forEachRecordSuspend(
        inputStream: InputStream,
        onRecord: suspend (NdjsonArchiveRecord) -> Unit,
    ) {
        val reader = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8), 32 * 1024)
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val record = json.decodeFromString<NdjsonArchiveRecord>(line)
            onRecord(record)
        }
    }

    /**
     * Streams an authenticated NDJSON metadata stream and extracts all referenced sidecar blob
     * SHA-256 digests and per-blob key records without retaining SMS/MMS message lists in memory.
     */
    fun extractManifestBlobs(inputStream: InputStream): ExtractedManifestBlobs {
        val referencedShas = LinkedHashSet<String>()
        val blobRefs = LinkedHashMap<String, SidecarBlobReference>()
        forEachRecord(inputStream) { record ->
            when (record) {
                is NdjsonArchiveRecord.BlobRef -> {
                    val normalizedSha = record.record.sha256Hex.lowercase()
                    referencedShas.add(normalizedSha)
                    blobRefs[normalizedSha] = record.record.copy(sha256Hex = normalizedSha)
                }
                is NdjsonArchiveRecord.Mms -> {
                    for (part in record.record.parts) {
                        val sha =
                            part.blobSha256
                                ?.trim()
                                ?.lowercase()
                                ?.takeIf { it.isNotEmpty() }
                        if (sha != null) {
                            referencedShas.add(sha)
                        }
                    }
                }
                else -> Unit
            }
        }
        return ExtractedManifestBlobs(
            referencedBlobShas = referencedShas,
            blobReferencesBySha = blobRefs,
        )
    }

    class NdjsonRecordWriter internal constructor(
        private val writer: BufferedWriter,
    ) {
        fun writeRecord(record: NdjsonArchiveRecord) {
            writer.write(json.encodeToString<NdjsonArchiveRecord>(record))
            writer.write('\n'.code)
        }

        fun flush() {
            writer.flush()
        }
    }
}
