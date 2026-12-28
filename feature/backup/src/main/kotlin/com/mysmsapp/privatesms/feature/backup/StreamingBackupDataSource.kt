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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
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
    val threadId: Long? = null,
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

data class ReminderLifecycleMetadata(
    val userModifiedAtEpochMillis: Long? = null,
    val createdAtEpochMillis: Long? = null,
    val updatedAtEpochMillis: Long? = null,
)

/**
 * Lazy, bounded-memory source of backup records streamed into `PSMSBK01` NDJSON + sidecar blobs.
 */
@Suppress("TooManyFunctions")
interface StreamingBackupDataSource : AutoCloseable {
    val schemaVersion: Int get() = BackupPayload.CURRENT_SCHEMA_VERSION
    val createdAtEpochMs: Long
    val appVersion: String get() = "1.0.0"

    suspend fun loadSettings(): Map<String, String> = emptyMap()

    suspend fun loadSimSubscriptions(): List<SimSubscriptionBackupRecord> = emptyList()

    fun smsMessages(): Flow<SmsMessageRecord>

    fun mmsMessages(): Flow<MmsMessageBackupSource> = emptyFlow()

    fun senderRules(): Flow<SenderRuleRecord> = emptyFlow()

    fun scopedSenderRules(): Flow<ScopedSenderRuleBackupRecord> = emptyFlow()

    fun smsCustomFolderName(providerMessageId: Long): String? = null

    fun smsThreadId(providerMessageId: Long): Long? = null

    fun blockRules(): Flow<BlockRuleBackupRecord> = emptyFlow()

    fun keywordSortingRules(): Flow<KeywordSortingRuleBackupRecord> = emptyFlow()

    fun customFolders(): Flow<CustomFolderBackupRecord> = emptyFlow()

    fun starredMessages(): Flow<StarredMessageBackupRecord> = emptyFlow()

    fun pinnedMessages(): Flow<PinnedMessageBackupRecord> = emptyFlow()

    fun resolveThreadNormalizedAddressKey(threadId: Long): String? = null

    fun singleMessageOverrides(): Flow<SingleMessageOverrideBackupRecord> = emptyFlow()

    fun threadTriageStates(): Flow<ThreadTriageStateBackupRecord> = emptyFlow()

    fun conversationNotificationPreferences(): Flow<ConversationNotificationPreferenceBackupRecord> = emptyFlow()

    fun threadCustomizations(): Flow<ThreadCustomizationBackupRecord> = emptyFlow()

    fun threadAutoDeleteTimers(): Flow<ThreadAutoDeleteTimerBackupRecord> = emptyFlow()

    fun pendingScheduledSms(): Flow<PendingScheduledSmsBackupRecord> = emptyFlow()

    fun reminders(): Flow<ReminderRecord> = emptyFlow()

    fun reminderSourceMessageId(reminderId: String): Long? = null

    fun reminderLifecycleMetadata(reminderId: String): ReminderLifecycleMetadata? = null

    fun financeTransactions(): Flow<FinanceTransactionRecord> = emptyFlow()

    fun passbookTransactionOverrides(): Flow<PassbookTransactionOverrideBackupRecord> = emptyFlow()

    fun passbookCategoryOverrides(): Flow<PassbookCategoryOverrideBackupRecord> = emptyFlow()

    fun trustedSenders(): Flow<TrustedSenderBackupRecord> = emptyFlow()

    fun trai1909Reports(): Flow<Trai1909ReportBackupRecord> = emptyFlow()

    fun passbookMonthlyBudgets(): Flow<PassbookMonthlyBudgetBackupRecord> = emptyFlow()

    fun passbookManualCashExpenses(): Flow<PassbookManualCashExpenseBackupRecord> = emptyFlow()

    fun passbookTransactionAnnotations(): Flow<PassbookTransactionAnnotationBackupRecord> = emptyFlow()

    fun passbookHiddenAccounts(): Flow<PassbookHiddenAccountBackupRecord> = emptyFlow()

    fun passbookAccountNicknames(): Flow<PassbookAccountNicknameBackupRecord> = emptyFlow()

    fun passbookRecurringCommitments(): Flow<PassbookRecurringCommitmentBackupRecord> = emptyFlow()

    fun passbookManualRecurringTemplates(): Flow<PassbookManualRecurringTemplateBackupRecord> = emptyFlow()

    fun passbookManualRecurringOccurrences(): Flow<PassbookManualRecurringOccurrenceBackupRecord> = emptyFlow()

    fun passbookSavingsGoals(): Flow<PassbookSavingsGoalBackupRecord> = emptyFlow()

    fun passbookSavingsGoalContributions(): Flow<PassbookSavingsGoalContributionBackupRecord> = emptyFlow()

    fun passbookIouEntries(): Flow<PassbookIouEntryBackupRecord> = emptyFlow()

    fun passbookIouSettlementLinks(): Flow<PassbookIouSettlementLinkBackupRecord> = emptyFlow()

    fun passbookManualAccounts(): Flow<PassbookManualAccountBackupRecord> = emptyFlow()

    fun passbookNetWorthSnapshots(): Flow<PassbookNetWorthSnapshotBackupRecord> = emptyFlow()

    fun passbookCsvImportBatches(): Flow<PassbookCsvImportBatchBackupRecord> = emptyFlow()

    fun passbookCsvImportedTransactions(): Flow<PassbookCsvImportedTransactionBackupRecord> = emptyFlow()

    fun passbookReceiptAttachments(): Flow<PassbookReceiptAttachmentBackupRecord> = emptyFlow()

    fun passbookSmartReminders(): Flow<PassbookSmartReminderBackupRecord> = emptyFlow()

    fun savedOfferBookmarks(): Flow<SavedOfferBookmarkBackupRecord> = emptyFlow()

    fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = emptyFlow()

    fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> = emptyFlow()

    fun vaultedThreads(): Flow<VaultedThreadRecord> = emptyFlow()

    fun suppressionTombstones(): Flow<SuppressionTombstoneRecord> = emptyFlow()

    override fun close() = Unit

    companion object {
        fun fromPayload(payload: BackupPayload): StreamingBackupDataSource =
            object : StreamingBackupDataSource {
                override val schemaVersion: Int = payload.schemaVersion
                override val createdAtEpochMs: Long = payload.createdAtEpochMs
                override val appVersion: String = payload.appVersion

                override suspend fun loadSettings(): Map<String, String> = payload.settings

                override fun smsMessages(): Flow<SmsMessageRecord> = payload.messages.asFlow()

                override fun mmsMessages(): Flow<MmsMessageBackupSource> =
                    payload.mmsMessages.asFlow().map { mms ->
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

                override fun senderRules(): Flow<SenderRuleRecord> = payload.senderRules.asFlow()

                override fun reminders(): Flow<ReminderRecord> = payload.reminders.asFlow()

                override fun financeTransactions(): Flow<FinanceTransactionRecord> = payload.financeTransactions.asFlow()

                override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = payload.vaultTrashSmsMessages.asFlow()

                override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> =
                    payload.vaultTrashMmsMessages.asFlow().map { mms ->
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

                override fun vaultedThreads(): Flow<VaultedThreadRecord> = payload.vaultedThreads.asFlow()

                override fun suppressionTombstones(): Flow<SuppressionTombstoneRecord> = payload.suppressionTombstones.asFlow()
            }
    }
}
