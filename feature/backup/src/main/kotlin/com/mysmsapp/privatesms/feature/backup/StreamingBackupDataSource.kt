package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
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

data class VaultTrashMmsPartBackupSource(
    val seqOrder: Int,
    val seq: Int = 0,
    val contentType: String,
    val name: String? = null,
    val charset: Int? = null,
    val contentDisposition: String? = null,
    val fileName: String? = null,
    val contentId: String? = null,
    val contentLocation: String? = null,
    val contentTransferEncoding: String? = null,
    val textContent: String? = null,
    val originalPartId: Long? = null,
    val expectedPlaintextSha256: String? = null,
    val expectedPlaintextByteSize: Long? = null,
    val associatedData: String? = null,
    val openBinaryStream: (() -> InputStream)? = null,
)

data class VaultTrashMmsBackupSource(
    val originalMessageMetaId: Long,
    val threadId: Long,
    val address: String,
    val storageState: String,
    val originBeforeTrash: String? = null,
    val timestampMillis: Long,
    val isRead: Boolean = true,
    val displayTitle: String = "",
    val previewSummary: String = "",
    val attachmentCount: Int = 0,
    val mmsPhotoCount: Int = 0,
    val trashedAtMillis: Long? = null,
    val purgeEligibleAtMillis: Long? = null,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val subscriptionId: Int? = null,
    val simSlot: Int? = null,
    val pdu: ArchivedMmsPduRecord,
    val addresses: List<ArchivedMmsAddrRecord> = emptyList(),
    val parts: List<VaultTrashMmsPartBackupSource> = emptyList(),
)

/**
 * Lazy, bounded-memory source of backup records streamed into `PSMSBK01` NDJSON + sidecar blobs.
 */
@Suppress("TooManyFunctions")
interface StreamingBackupDataSource : AutoCloseable {
    val schemaVersion: Int get() = BackupPayload.CURRENT_SCHEMA_VERSION
    val createdAtEpochMs: Long
    val appVersion: String get() = "1.0.0"
    val settings: Map<String, String> get() = emptyMap()

    fun smsMessages(): Sequence<SmsMessageRecord>

    fun mmsMessages(): Sequence<MmsMessageBackupSource> = emptySequence()

    fun senderRules(): Sequence<SenderRuleRecord> = emptySequence()

    fun scopedSenderRules(): Sequence<ScopedSenderRuleBackupRecord> = emptySequence()

    fun smsCustomFolderName(providerMessageId: Long): String? = null

    fun smsThreadId(providerMessageId: Long): Long? = null

    fun blockRules(): Sequence<BlockRuleBackupRecord> = emptySequence()

    fun keywordSortingRules(): Sequence<KeywordSortingRuleBackupRecord> = emptySequence()

    fun customFolders(): Sequence<CustomFolderBackupRecord> = emptySequence()

    fun starredMessages(): Sequence<StarredMessageBackupRecord> = emptySequence()

    fun singleMessageOverrides(): Sequence<SingleMessageOverrideBackupRecord> = emptySequence()

    fun threadTriageStates(): Sequence<ThreadTriageStateBackupRecord> = emptySequence()

    fun conversationNotificationPreferences(): Sequence<ConversationNotificationPreferenceBackupRecord> = emptySequence()

    fun pendingScheduledSms(): Sequence<PendingScheduledSmsBackupRecord> = emptySequence()

    fun reminders(): Sequence<ReminderRecord> = emptySequence()

    fun reminderSourceMessageId(reminderId: String): Long? = null

    fun financeTransactions(): Sequence<FinanceTransactionRecord> = emptySequence()

    fun passbookTransactionOverrides(): Sequence<PassbookTransactionOverrideBackupRecord> = emptySequence()

    fun passbookCategoryOverrides(): Sequence<PassbookCategoryOverrideBackupRecord> = emptySequence()

    fun trustedSenders(): Sequence<TrustedSenderBackupRecord> = emptySequence()

    fun passbookMonthlyBudgets(): Sequence<PassbookMonthlyBudgetBackupRecord> = emptySequence()

    fun passbookManualCashExpenses(): Sequence<PassbookManualCashExpenseBackupRecord> = emptySequence()

    fun passbookTransactionAnnotations(): Sequence<PassbookTransactionAnnotationBackupRecord> = emptySequence()

    fun savedOfferBookmarks(): Sequence<SavedOfferBookmarkBackupRecord> = emptySequence()

    fun vaultTrashSmsMessages(): Sequence<VaultTrashSmsRecord> = emptySequence()

    fun vaultTrashMmsMessages(): Sequence<VaultTrashMmsBackupSource> = emptySequence()

    fun vaultedThreads(): Sequence<VaultedThreadRecord> = emptySequence()

    fun suppressionTombstones(): Sequence<SuppressionTombstoneRecord> = emptySequence()

    override fun close() = Unit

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
                            parts =
                                mms.parts.map { part ->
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

                override fun financeTransactions(): Sequence<FinanceTransactionRecord> = payload.financeTransactions.asSequence()

                override fun vaultTrashSmsMessages(): Sequence<VaultTrashSmsRecord> = payload.vaultTrashSmsMessages.asSequence()

                override fun vaultTrashMmsMessages(): Sequence<VaultTrashMmsBackupSource> =
                    payload.vaultTrashMmsMessages.asSequence().map { mms ->
                        VaultTrashMmsBackupSource(
                            originalMessageMetaId = mms.originalMessageMetaId,
                            threadId = mms.threadId,
                            address = mms.address,
                            storageState = mms.storageState,
                            originBeforeTrash = mms.originBeforeTrash,
                            timestampMillis = mms.timestampMillis,
                            isRead = mms.isRead,
                            displayTitle = mms.displayTitle,
                            previewSummary = mms.previewSummary,
                            attachmentCount = mms.attachmentCount,
                            mmsPhotoCount = mms.mmsPhotoCount,
                            trashedAtMillis = mms.trashedAtMillis,
                            purgeEligibleAtMillis = mms.purgeEligibleAtMillis,
                            createdAtMillis = mms.createdAtMillis,
                            updatedAtMillis = mms.updatedAtMillis,
                            subscriptionId = mms.subscriptionId,
                            simSlot = mms.simSlot,
                            pdu = mms.pdu,
                            addresses = mms.addresses,
                            parts =
                                mms.parts.map { part ->
                                    VaultTrashMmsPartBackupSource(
                                        seqOrder = part.seqOrder,
                                        seq = part.seq,
                                        contentType = part.contentType,
                                        name = part.name,
                                        charset = part.charset,
                                        contentDisposition = part.contentDisposition,
                                        fileName = part.fileName,
                                        contentId = part.contentId,
                                        contentLocation = part.contentLocation,
                                        contentTransferEncoding = part.contentTransferEncoding,
                                        textContent = part.textContent,
                                        originalPartId = part.originalPartId,
                                        expectedPlaintextSha256 = part.blobSha256,
                                        expectedPlaintextByteSize = part.plaintextByteSize,
                                        associatedData = part.associatedData,
                                        openBinaryStream = null,
                                    )
                                },
                        )
                    }

                override fun vaultedThreads(): Sequence<VaultedThreadRecord> = payload.vaultedThreads.asSequence()

                override fun suppressionTombstones(): Sequence<SuppressionTombstoneRecord> = payload.suppressionTombstones.asSequence()
            }
    }
}
