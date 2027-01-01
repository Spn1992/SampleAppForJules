package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

@Serializable
data class BackupArchiveScopeSummary(
    val dateRangePreset: String = "ALL_TIME",
    val startEpochMs: Long? = null,
    val endEpochMs: Long? = null,
    val selectedConversationCount: Int? = null,
    val includeMmsAttachments: Boolean = true,
    val excludeOtp: Boolean = false,
    val excludePromotions: Boolean = false,
    val excludeSpam: Boolean = false,
)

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
        val simSubscriptions: List<SimSubscriptionBackupRecord> = emptyList(),
        val scopeSummary: BackupArchiveScopeSummary? = null,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("sms")
    data class Sms(
        val record: SmsMessageRecord,
        val customFolderName: String? = null,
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
        val ruleId: String? = null,
        val displaySender: String? = null,
        val scope: String? = null,
        val customFolderName: String? = null,
        val normalizedTemplateHash: String? = null,
        val scopedCompositeKey: String? = null,
        val intentLabelsCsv: String? = null,
        val createdAtEpochMs: Long? = null,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("reminder")
    data class Reminder(
        val record: ReminderRecord,
        val sourceMessageId: Long? = null,
        val sourceMessageFingerprint: String? = null,
        val protocol: String? = null,
        val userModifiedAtEpochMillis: Long? = null,
        val createdAtEpochMillis: Long? = null,
        val updatedAtEpochMillis: Long? = null,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("finance")
    data class Finance(
        val record: FinanceTransactionRecord,
        val sourceMessageFingerprint: String? = null,
        val protocol: String? = null,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("blob")
    data class BlobRef(
        val record: SidecarBlobReference,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("vault_trash_sms")
    data class VaultTrashSms(
        val record: VaultTrashSmsRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("vault_trash_mms")
    data class VaultTrashMms(
        val record: VaultTrashMmsRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("vaulted_thread")
    data class VaultedThread(
        val record: VaultedThreadRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("suppression_tombstone")
    data class SuppressionTombstone(
        val record: SuppressionTombstoneRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("block_rule")
    data class BlockRule(
        val record: BlockRuleBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("keyword_sorting_rule")
    data class KeywordSortingRule(
        val record: KeywordSortingRuleBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("custom_folder")
    data class CustomFolder(
        val record: CustomFolderBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("starred_message")
    data class StarredMessage(
        val record: StarredMessageBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("pinned_message")
    data class PinnedMessage(
        val record: PinnedMessageBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("single_message_override")
    data class SingleMessageOverride(
        val record: SingleMessageOverrideBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("thread_triage_state")
    data class ThreadTriageState(
        val record: ThreadTriageStateBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_transaction_override")
    data class PassbookTransactionOverride(
        val record: PassbookTransactionOverrideBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_category_override")
    data class PassbookCategoryOverride(
        val record: PassbookCategoryOverrideBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("trusted_sender")
    data class TrustedSender(
        val record: TrustedSenderBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_monthly_budget")
    data class PassbookMonthlyBudget(
        val record: PassbookMonthlyBudgetBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_manual_cash_expense")
    data class PassbookManualCashExpense(
        val record: PassbookManualCashExpenseBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_transaction_annotation")
    data class PassbookTransactionAnnotation(
        val record: PassbookTransactionAnnotationBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_hidden_account")
    data class PassbookHiddenAccount(
        val record: PassbookHiddenAccountBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_account_nickname")
    data class PassbookAccountNickname(
        val record: PassbookAccountNicknameBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_refund_link")
    data class PassbookRefundLink(
        val record: PassbookRefundLinkBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_merged_duplicate_link")
    data class PassbookMergedDuplicateLink(
        val record: PassbookMergedDuplicateLinkBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_dismissed_duplicate_pair")
    data class PassbookDismissedDuplicatePair(
        val record: PassbookDismissedDuplicatePairBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_recurring_commitment")
    data class PassbookRecurringCommitment(
        val record: PassbookRecurringCommitmentBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_manual_recurring_template")
    data class PassbookManualRecurringTemplate(
        val record: PassbookManualRecurringTemplateBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_manual_recurring_occurrence")
    data class PassbookManualRecurringOccurrence(
        val record: PassbookManualRecurringOccurrenceBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_savings_goal")
    data class PassbookSavingsGoal(
        val record: PassbookSavingsGoalBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_savings_goal_contribution")
    data class PassbookSavingsGoalContribution(
        val record: PassbookSavingsGoalContributionBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_iou_entry")
    data class PassbookIouEntry(
        val record: PassbookIouEntryBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_iou_settlement_link")
    data class PassbookIouSettlementLink(
        val record: PassbookIouSettlementLinkBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_manual_account")
    data class PassbookManualAccount(
        val record: PassbookManualAccountBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_net_worth_snapshot")
    data class PassbookNetWorthSnapshot(
        val record: PassbookNetWorthSnapshotBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_csv_import_batch")
    data class PassbookCsvImportBatch(
        val record: PassbookCsvImportBatchBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_csv_imported_transaction")
    data class PassbookCsvImportedTransaction(
        val record: PassbookCsvImportedTransactionBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_receipt_attachment")
    data class PassbookReceiptAttachment(
        val record: PassbookReceiptAttachmentBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("custom_sms_parser_rule")
    data class CustomSmsParserRule(
        val record: CustomSmsParserRuleBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("passbook_smart_reminder")
    data class PassbookSmartReminder(
        val record: PassbookSmartReminderBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("saved_offer_bookmark")
    data class SavedOfferBookmark(
        val record: SavedOfferBookmarkBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("conversation_notification_preference")
    data class ConversationNotificationPreference(
        val record: ConversationNotificationPreferenceBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("pending_scheduled_sms")
    data class PendingScheduledSms(
        val record: PendingScheduledSmsBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("thread_customization")
    data class ThreadCustomization(
        val record: ThreadCustomizationBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("thread_auto_delete_timer")
    data class ThreadAutoDeleteTimer(
        val record: ThreadAutoDeleteTimerBackupRecord,
    ) : NdjsonArchiveRecord

    @Serializable
    @SerialName("trai_1909_report")
    data class Trai1909Report(
        val record: Trai1909ReportBackupRecord,
    ) : NdjsonArchiveRecord
}

data class ExtractedManifestBlobs(
    val referencedBlobShas: Set<String>,
    val blobReferencesBySha: Map<String, SidecarBlobReference>,
    val referencedBlobStorageIds: Set<String> = referencedBlobShas,
)

/**
 * Streaming newline-delimited JSON (NDJSON) codec for `PSMSBK01` metadata archives.
 *
 * Writes and parses one compact JSON line per record so 100,000+ SMS/MMS metadata records
 * stream in O(1) memory under `-Xmx256m`.
 */
object BackupArchiveNdjsonCodec {
    /**
     * Maximum byte length permitted for a single NDJSON line (excluding `\n` / `\r\n` terminator).
     *
     * Large enough for legitimate long MMS metadata records with many parts while preventing
     * malformed or adversarial unterminated lines from exhausting JVM heap memory.
     */
    const val DEFAULT_MAX_LINE_BYTES: Int = 2 * 1024 * 1024

    private const val STREAM_BUFFER_SIZE_BYTES: Int = 32 * 1024
    private const val INITIAL_LINE_BUFFER_BYTES: Int = 1024
    private const val CR_BYTE: Byte = '\r'.code.toByte()
    private const val LF_BYTE: Byte = '\n'.code.toByte()

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            classDiscriminator = "type"
        }

    fun openWriter(outputStream: OutputStream): NdjsonRecordWriter =
        NdjsonRecordWriter(
            outputStream.writer(Charsets.UTF_8).buffered(STREAM_BUFFER_SIZE_BYTES),
        )

    fun forEachRecord(
        inputStream: InputStream,
        onRecord: (NdjsonArchiveRecord) -> Unit,
    ) = forEachRecord(inputStream, DEFAULT_MAX_LINE_BYTES, onRecord)

    fun forEachRecord(
        inputStream: InputStream,
        maxLineBytes: Int,
        onRecord: (NdjsonArchiveRecord) -> Unit,
    ) {
        val reader = BoundedUtf8LineReader(inputStream, maxLineBytes)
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
    ) = forEachRecordSuspend(inputStream, DEFAULT_MAX_LINE_BYTES, onRecord)

    suspend fun forEachRecordSuspend(
        inputStream: InputStream,
        maxLineBytes: Int,
        onRecord: suspend (NdjsonArchiveRecord) -> Unit,
    ) {
        val reader = BoundedUtf8LineReader(inputStream, maxLineBytes)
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
    @JvmOverloads
    fun extractManifestBlobs(
        inputStream: InputStream,
        maxLineBytes: Int = DEFAULT_MAX_LINE_BYTES,
    ): ExtractedManifestBlobs {
        val referencedShas = LinkedHashSet<String>()
        val referencedStorageIds = LinkedHashSet<String>()
        val blobRefs = LinkedHashMap<String, SidecarBlobReference>()
        forEachRecord(inputStream, maxLineBytes) { record ->
            when (record) {
                is NdjsonArchiveRecord.BlobRef -> {
                    val normalizedSha = record.record.sha256Hex.lowercase()
                    val normalizedRef = record.record.copy(sha256Hex = normalizedSha)
                    referencedShas.add(normalizedSha)
                    referencedStorageIds.add(normalizedSha)
                    normalizedRef.storageIdOrNull()?.let { referencedStorageIds.add(it) }
                    blobRefs[normalizedSha] = normalizedRef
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
                            referencedStorageIds.add(sha)
                        }
                    }
                }
                is NdjsonArchiveRecord.VaultTrashMms -> {
                    for (part in record.record.parts) {
                        val sha =
                            part.blobSha256
                                ?.trim()
                                ?.lowercase()
                                ?.takeIf { it.isNotEmpty() }
                        if (sha != null) {
                            referencedShas.add(sha)
                            referencedStorageIds.add(sha)
                        }
                    }
                }
                else -> Unit
            }
        }
        return ExtractedManifestBlobs(
            referencedBlobShas = referencedShas,
            blobReferencesBySha = blobRefs,
            referencedBlobStorageIds = referencedStorageIds,
        )
    }

    private class BoundedUtf8LineReader(
        private val input: InputStream,
        private val maxLineBytes: Int,
    ) {
        init {
            require(maxLineBytes > 0) { "maxLineBytes must be positive, got $maxLineBytes" }
        }

        private val readBuffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        private var pos = 0
        private var limit = 0
        private val lineBuffer = ExposedByteArrayOutputStream(minOf(INITIAL_LINE_BUFFER_BYTES, maxLineBytes))

        fun readLine(): String? {
            lineBuffer.reset()
            var sawAnyBytes = false

            while (true) {
                if (pos >= limit && !refillBuffer()) {
                    if (!sawAnyBytes) return null
                    if (lineBuffer.size() > maxLineBytes) throw lineTooLongException()
                    return lineBuffer.toUtf8String()
                }

                sawAnyBytes = true
                val newlineIdx = findNewline(readBuffer, pos, limit)
                if (newlineIdx >= 0) {
                    appendLineEndingChunk(newlineIdx)
                    pos = newlineIdx + 1
                    return lineBuffer.toUtf8String()
                }
                appendNonTerminatedChunk()
                pos = limit
            }
        }

        private fun refillBuffer(): Boolean {
            while (true) {
                val bytesRead = input.read(readBuffer)
                if (bytesRead < 0) return false
                if (bytesRead > 0) {
                    pos = 0
                    limit = bytesRead
                    return true
                }
            }
        }

        private fun appendLineEndingChunk(newlineIdx: Int) {
            val chunkLen = newlineIdx - pos
            val effectiveChunkLen =
                if (chunkLen > 0 && readBuffer[newlineIdx - 1] == CR_BYTE) {
                    chunkLen - 1
                } else {
                    if (chunkLen == 0 && lineBuffer.size() > 0 && lineBuffer.lastByte() == CR_BYTE) {
                        lineBuffer.trimLastByte()
                    }
                    chunkLen
                }

            if (lineBuffer.size() + effectiveChunkLen > maxLineBytes) {
                throw lineTooLongException()
            }
            if (effectiveChunkLen > 0) {
                lineBuffer.write(readBuffer, pos, effectiveChunkLen)
            }
        }

        private fun appendNonTerminatedChunk() {
            val chunkLen = limit - pos
            val projectedSize = lineBuffer.size() + chunkLen
            val isSplitCrlfBoundary = projectedSize == maxLineBytes + 1 && readBuffer[limit - 1] == CR_BYTE
            if (projectedSize > maxLineBytes && !isSplitCrlfBoundary) {
                throw lineTooLongException()
            }
            lineBuffer.write(readBuffer, pos, chunkLen)
        }

        private fun findNewline(
            buffer: ByteArray,
            start: Int,
            end: Int,
        ): Int {
            for (index in start until end) {
                if (buffer[index] == LF_BYTE) {
                    return index
                }
            }
            return -1
        }

        private fun lineTooLongException(): IOException =
            IOException("NDJSON archive line exceeds maximum allowed length of $maxLineBytes bytes")
    }

    private class ExposedByteArrayOutputStream(
        initialCapacity: Int,
    ) : ByteArrayOutputStream(initialCapacity) {
        fun lastByte(): Byte = buf[count - 1]

        fun trimLastByte() {
            if (count > 0) {
                count -= 1
            }
        }

        fun toUtf8String(): String =
            if (count == 0) {
                ""
            } else {
                String(buf, 0, count, Charsets.UTF_8)
            }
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
