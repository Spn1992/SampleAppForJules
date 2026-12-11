package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedSmsBackupRecord
import java.io.InputStream

/**
 * Streaming descriptor for a single MMS part during backup.
 *
 * - For textual parts (`text/<subtype>`, `application/smil`), [inlineText] may be provided directly.
 * - For binary media attachments (`image/jpeg`, `video/mp4`, etc.), [openBinaryStream] returns a
 *   fresh [InputStream] on demand (called once for `PartPayloadHasher` SHA-256 digest computation,
 *   and a second time only if the content-addressed sidecar blob does not yet exist).
 */
data class MmsPartBackupSource(
    val seq: Int = 0,
    val contentType: String,
    val fileName: String = "",
    val inlineText: String? = null,
    val openBinaryStream: (() -> InputStream)? = null,
)

data class MmsMessageBackupSource(
    val timestampEpochMs: Long,
    val messageBox: Int,
    val messageId: String? = null,
    val subject: String? = null,
    val addresses: List<MmsAddressRecord> = emptyList(),
    val parts: List<MmsPartBackupSource> = emptyList(),
    val simSlot: Int = 1,
    val isStarred: Boolean = false,
    val category: String = "Personal",
    val labels: List<String> = emptyList(),
    val providerMessageId: Long? = null,
)

/**
 * Lazy, bounded-memory source of backup records streamed into `PSMSBK01` NDJSON + sidecar blobs.
 */
interface StreamingBackupDataSource {
    val schemaVersion: Int get() = BackupPayload.CURRENT_SCHEMA_VERSION
    val createdAtEpochMs: Long
    val appVersion: String get() = "1.0.0"
    val settings: Map<String, String> get() = emptyMap()

    fun smsMessages(): Sequence<SmsMessageRecord>
    fun mmsMessages(): Sequence<MmsMessageBackupSource> = emptySequence()
    fun senderRules(): Sequence<SenderRuleRecord> = emptySequence()
    fun reminders(): Sequence<ReminderRecord> = emptySequence()
    fun financeTransactions(): Sequence<FinanceTransactionRecord> = emptySequence()
    fun vaultedSmsMessages(): Sequence<VaultedSmsBackupRecord> = emptySequence()
    fun vaultedMmsMessages(): Sequence<VaultedMmsBackupRecord> = emptySequence()

    companion object {
        fun fromPayload(payload: BackupPayload): StreamingBackupDataSource =
            object : StreamingBackupDataSource {
                override val schemaVersion: Int = payload.schemaVersion
                override val createdAtEpochMs: Long = payload.createdAtEpochMs
                override val appVersion: String = payload.appVersion
                override val settings: Map<String, String> = payload.settings

                override fun smsMessages(): Sequence<SmsMessageRecord> = payload.messages.asSequence()
                override fun mmsMessages(): Sequence<MmsMessageBackupSource> =
                    payload.mmsMessages.asSequence().map { mms ->
                        MmsMessageBackupSource(
                            timestampEpochMs = mms.timestampEpochMs,
                            messageBox = mms.messageBox,
                            messageId = mms.messageId,
                            subject = mms.subject,
                            addresses = mms.addresses,
                            parts = mms.parts.map { part ->
                                MmsPartBackupSource(
                                    seq = part.seq,
                                    contentType = part.contentType,
                                    fileName = part.fileName,
                                    inlineText = part.inlineText,
                                    openBinaryStream = null,
                                )
                            },
                            simSlot = mms.simSlot,
                            isStarred = mms.isStarred,
                            category = mms.category,
                            labels = mms.labels,
                            providerMessageId = mms.providerMessageId,
                        )
                    }

                override fun senderRules(): Sequence<SenderRuleRecord> = payload.senderRules.asSequence()
                override fun reminders(): Sequence<ReminderRecord> = payload.reminders.asSequence()
                override fun financeTransactions(): Sequence<FinanceTransactionRecord> =
                    payload.financeTransactions.asSequence()
                override fun vaultedSmsMessages(): Sequence<VaultedSmsBackupRecord> =
                    payload.vaultedSmsMessages.asSequence()
                override fun vaultedMmsMessages(): Sequence<VaultedMmsBackupRecord> =
                    payload.vaultedMmsMessages.asSequence()
            }
    }
}
