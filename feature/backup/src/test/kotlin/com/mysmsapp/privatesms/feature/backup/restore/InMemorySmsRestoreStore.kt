package com.mysmsapp.privatesms.feature.backup.restore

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
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.BlockRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.ConversationNotificationPreferenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.CustomFolderBackupRecord
import com.mysmsapp.privatesms.feature.backup.KeywordSortingRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookAccountNicknameBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookCategoryOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookHiddenAccountBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualCashExpenseBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualRecurringOccurrenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookManualRecurringTemplateBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookMonthlyBudgetBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookRecurringCommitmentBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookSmartReminderBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionAnnotationBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsBackupRecord
import com.mysmsapp.privatesms.feature.backup.PinnedMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.SavedOfferBookmarkBackupRecord
import com.mysmsapp.privatesms.feature.backup.ScopedSenderRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.SingleMessageOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.StarredMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadAutoDeleteTimerBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadCustomizationBackupRecord
import com.mysmsapp.privatesms.feature.backup.ThreadTriageStateBackupRecord
import com.mysmsapp.privatesms.feature.backup.TrustedSenderBackupRecord
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.UUID

@Suppress("TooManyFunctions")
class InMemorySmsRestoreStore(
    initialMessages: List<SmsMessageRecord> = emptyList(),
    initialRules: List<SenderRuleRecord> = emptyList(),
    initialReminders: List<ReminderRecord> = emptyList(),
    initialFinance: List<FinanceTransactionRecord> = emptyList(),
    initialMmsMessages: List<MmsMessageRecord> = emptyList(),
) : SmsRestoreStore {
    private val messages = initialMessages.toMutableList()
    private val mmsMessages = initialMmsMessages.toMutableList()
    private val rules = initialRules.toMutableList()
    private val reminders = initialReminders.toMutableList()
    private val restorableReminders = initialReminders.map { RestorableReminderRecord(it) }.toMutableList()
    private val finance = initialFinance.toMutableList()
    private val attachments = LinkedHashMap<String, ByteArray>()
    private val vaultTrashSms = mutableListOf<VaultTrashSmsRecord>()
    private val vaultTrashMms = mutableListOf<VaultTrashMmsRecord>()
    private val vaultedThreads = mutableListOf<VaultedThreadRecord>()
    private val suppressionTombstones = mutableListOf<SuppressionTombstoneRecord>()
    private val settings = LinkedHashMap<String, String>()
    private val scopedRules = mutableListOf<ScopedSenderRuleBackupRecord>()
    private val blockRules = mutableListOf<BlockRuleBackupRecord>()
    private val keywordSortingRules = mutableListOf<KeywordSortingRuleBackupRecord>()
    private val customFolders = mutableListOf<CustomFolderBackupRecord>()
    private val starredMessages = mutableListOf<StarredMessageBackupRecord>()
    private val pinnedMessages = mutableListOf<PinnedMessageBackupRecord>()
    private val singleMessageOverrides = mutableListOf<SingleMessageOverrideBackupRecord>()
    private val threadTriageStates = mutableListOf<ThreadTriageStateBackupRecord>()
    private val conversationNotificationPreferences = mutableListOf<ConversationNotificationPreferenceBackupRecord>()
    private val threadCustomizations = mutableListOf<ThreadCustomizationBackupRecord>()
    private val threadAutoDeleteTimers = mutableListOf<ThreadAutoDeleteTimerBackupRecord>()
    private val pendingScheduledSms = mutableListOf<PendingScheduledSmsBackupRecord>()
    private val passbookTransactionOverrides = mutableListOf<PassbookTransactionOverrideBackupRecord>()
    private val passbookCategoryOverrides = mutableListOf<PassbookCategoryOverrideBackupRecord>()
    private val trustedSenders = mutableListOf<TrustedSenderBackupRecord>()
    private val passbookMonthlyBudgets = mutableListOf<PassbookMonthlyBudgetBackupRecord>()
    private val passbookManualCashExpenses = mutableListOf<PassbookManualCashExpenseBackupRecord>()
    private val passbookTransactionAnnotations = mutableListOf<PassbookTransactionAnnotationBackupRecord>()
    private val passbookHiddenAccounts = mutableListOf<PassbookHiddenAccountBackupRecord>()
    private val passbookAccountNicknames = mutableListOf<PassbookAccountNicknameBackupRecord>()
    private val passbookRecurringCommitments = mutableListOf<PassbookRecurringCommitmentBackupRecord>()
    private val passbookManualRecurringTemplates = mutableListOf<PassbookManualRecurringTemplateBackupRecord>()
    private val passbookManualRecurringOccurrences = mutableListOf<PassbookManualRecurringOccurrenceBackupRecord>()
    private val passbookSmartReminders = mutableListOf<PassbookSmartReminderBackupRecord>()
    private val savedOfferBookmarks = mutableListOf<SavedOfferBookmarkBackupRecord>()

    override suspend fun currentMessages(): List<SmsMessageRecord> = messages.toList()

    override suspend fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        this.messages.clear()
        this.messages.addAll(messages)
    }

    override suspend fun currentMmsMessages(): List<MmsMessageRecord> = mmsMessages.toList()

    override suspend fun replaceAllMmsMessages(messages: List<MmsMessageRecord>) {
        this.mmsMessages.clear()
        this.mmsMessages.addAll(messages)
    }

    override fun writeRestoredAttachment(
        sha256Hex: String,
        contentType: String,
        fileName: String,
        writer: (OutputStream) -> Long,
    ): Long {
        val out = ByteArrayOutputStream()
        val bytesWritten = writer(out)
        attachments[sha256Hex.lowercase()] = out.toByteArray()
        return bytesWritten
    }

    fun restoredAttachmentBytes(sha256Hex: String): ByteArray? = attachments[sha256Hex.lowercase()]

    override suspend fun currentSenderRules(): List<SenderRuleRecord> = rules.toList()

    override suspend fun replaceSenderRules(rules: List<SenderRuleRecord>) {
        this.rules.clear()
        this.rules.addAll(rules)
    }

    override suspend fun currentReminders(): List<ReminderRecord> = reminders.toList()

    override suspend fun currentRestorableReminders(): List<RestorableReminderRecord> = restorableReminders.toList()

    override suspend fun replaceReminders(reminders: List<ReminderRecord>) {
        this.reminders.clear()
        this.reminders.addAll(reminders)
        this.restorableReminders.clear()
        this.restorableReminders.addAll(reminders.map { RestorableReminderRecord(it) })
    }

    override suspend fun replaceRemindersWithSourceLinks(
        reminders: List<RestorableReminderRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ) {
        this.restorableReminders.clear()
        this.restorableReminders.addAll(reminders)
        this.reminders.clear()
        this.reminders.addAll(reminders.map { it.record })
    }

    override suspend fun restoreThreadCustomizationsBatch(
        customizations: List<ThreadCustomizationBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        threadCustomizations.addAll(customizations)
        return customizations.size
    }

    override suspend fun currentFinanceTransactions(): List<FinanceTransactionRecord> = finance.toList()

    override suspend fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
        this.finance.clear()
        this.finance.addAll(transactions)
    }

    override suspend fun restoreVaultTrashSms(record: VaultTrashSmsRecord): VaultTrashRestoreItemResult {
        vaultTrashSms.add(record)
        return VaultTrashRestoreItemResult(
            inserted = true,
            isVault = record.storageState.equals("VAULT_OWNED", ignoreCase = true),
            isTrash = record.storageState.equals("TRASH_OWNED", ignoreCase = true),
        )
    }

    override suspend fun restoreVaultTrashMms(
        record: VaultTrashMmsRecord,
        blobTable: Map<String, SidecarBlobReference>,
        blobSource: SidecarBlobSource?,
    ): VaultTrashRestoreItemResult {
        vaultTrashMms.add(record)
        var restored = 0
        var missing = 0
        val warnings = mutableListOf<String>()
        for (part in record.parts) {
            val sha =
                part.blobSha256
                    ?.trim()
                    ?.lowercase()
                    ?.takeIf { it.isNotEmpty() } ?: continue
            val blobRef = blobTable[sha]
            if (blobRef != null && blobSource != null && blobSource.blobExistsSuspend(blobRef)) {
                val originUuid = UUID.fromString(blobRef.originBackupId)
                blobSource.openBlobInputStreamSuspend(blobRef).use { encIn ->
                    writeRestoredAttachment(sha, part.contentType, part.fileName.orEmpty()) { out ->
                        SidecarBlobCipher.decryptBlob(encIn, out, blobRef.keyBase64, sha, originUuid)
                    }
                }
                restored++
            } else {
                missing++
                warnings.add(formatMissingAttachmentWarning(part.fileName, sha, blobRef == null))
            }
        }
        return VaultTrashRestoreItemResult(
            inserted = true,
            isVault = record.storageState.equals("VAULT_OWNED", ignoreCase = true),
            isTrash = record.storageState.equals("TRASH_OWNED", ignoreCase = true),
            attachmentsRestored = restored,
            missingAttachments = missing,
            warnings = warnings,
        )
    }

    override suspend fun restoreVaultedThread(
        record: VaultedThreadRecord,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Boolean {
        vaultedThreads.add(record)
        return true
    }

    override suspend fun restoreSuppressionTombstone(
        record: SuppressionTombstoneRecord,
        resolveSmsProviderId: (String) -> Long?,
    ): Boolean {
        suppressionTombstones.add(record)
        return true
    }

    fun restoredVaultTrashSms(): List<VaultTrashSmsRecord> = vaultTrashSms.toList()

    fun restoredVaultTrashMms(): List<VaultTrashMmsRecord> = vaultTrashMms.toList()

    override suspend fun restoreAppSettings(settings: Map<String, String>): Int {
        val allowed = BackupSettingsAllowlist.filterAllowed(settings)
        this.settings.putAll(allowed)
        return allowed.size
    }

    override suspend fun replaceScopedSenderRules(rules: List<ScopedSenderRuleBackupRecord>) {
        scopedRules.clear()
        scopedRules.addAll(rules)
        replaceSenderRules(rules.map { it.toLegacySenderRuleRecord() })
    }

    override suspend fun restoreBlockRulesBatch(rules: List<BlockRuleBackupRecord>): Int {
        blockRules.addAll(rules)
        return rules.size
    }

    override suspend fun restoreKeywordSortingRulesBatch(rules: List<KeywordSortingRuleBackupRecord>): Int {
        keywordSortingRules.addAll(rules)
        return rules.size
    }

    override suspend fun restoreCustomFoldersBatch(folders: List<CustomFolderBackupRecord>): Int {
        customFolders.addAll(folders)
        return folders.size
    }

    override suspend fun restoreStarredMessagesBatch(
        items: List<StarredMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        starredMessages.addAll(items)
        return items.size
    }

    override suspend fun restorePinnedMessagesBatch(
        items: List<PinnedMessageBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        pinnedMessages.addAll(items)
        return items.size
    }

    fun currentPinnedMessages(): List<PinnedMessageBackupRecord> = pinnedMessages.toList()

    override suspend fun restoreSingleMessageOverridesBatch(
        items: List<SingleMessageOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        singleMessageOverrides.addAll(items)
        return items.size
    }

    override suspend fun restoreThreadTriageStatesBatch(
        states: List<ThreadTriageStateBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        threadTriageStates.addAll(states)
        return states.size
    }

    override suspend fun restoreConversationNotificationPreferencesBatch(
        preferences: List<ConversationNotificationPreferenceBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        conversationNotificationPreferences.addAll(preferences)
        return preferences.size
    }

    override suspend fun restoreThreadAutoDeleteTimersBatch(
        timers: List<ThreadAutoDeleteTimerBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        threadAutoDeleteTimers.addAll(timers)
        return timers.size
    }

    override suspend fun restorePendingScheduledSmsBatch(
        records: List<PendingScheduledSmsBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        pendingScheduledSms.addAll(records)
        return records.size
    }

    override suspend fun restorePassbookTransactionOverridesBatch(
        overrides: List<PassbookTransactionOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        passbookTransactionOverrides.addAll(overrides)
        return overrides.size
    }

    override suspend fun restorePassbookCategoryOverridesBatch(
        overrides: List<PassbookCategoryOverrideBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        passbookCategoryOverrides.addAll(overrides)
        return overrides.size
    }

    override suspend fun restoreTrustedSendersBatch(senders: List<TrustedSenderBackupRecord>): Int {
        trustedSenders.addAll(senders)
        return senders.size
    }

    override suspend fun restorePassbookMonthlyBudgetsBatch(budgets: List<PassbookMonthlyBudgetBackupRecord>): Int {
        passbookMonthlyBudgets.addAll(budgets)
        return budgets.size
    }

    override suspend fun restorePassbookManualCashExpensesBatch(expenses: List<PassbookManualCashExpenseBackupRecord>): Int {
        passbookManualCashExpenses.addAll(expenses)
        return expenses.size
    }

    override suspend fun restorePassbookTransactionAnnotationsBatch(
        annotations: List<PassbookTransactionAnnotationBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        passbookTransactionAnnotations.addAll(annotations)
        return annotations.size
    }

    override suspend fun restorePassbookHiddenAccountsBatch(hiddenAccounts: List<PassbookHiddenAccountBackupRecord>): Int {
        passbookHiddenAccounts.addAll(hiddenAccounts)
        return hiddenAccounts.size
    }

    override suspend fun restorePassbookAccountNicknamesBatch(
        nicknames: List<PassbookAccountNicknameBackupRecord>,
        overwriteExisting: Boolean,
    ): Int {
        passbookAccountNicknames.addAll(nicknames)
        return nicknames.size
    }

    override suspend fun restorePassbookRecurringCommitmentsBatch(commitments: List<PassbookRecurringCommitmentBackupRecord>): Int {
        passbookRecurringCommitments.addAll(commitments)
        return commitments.size
    }

    override suspend fun restorePassbookManualRecurringTemplatesBatch(templates: List<PassbookManualRecurringTemplateBackupRecord>): Int {
        passbookManualRecurringTemplates.addAll(templates)
        return templates.size
    }

    override suspend fun restorePassbookManualRecurringOccurrencesBatch(
        occurrences: List<PassbookManualRecurringOccurrenceBackupRecord>,
    ): Int {
        passbookManualRecurringOccurrences.addAll(occurrences)
        return occurrences.size
    }

    override suspend fun restorePassbookSmartRemindersBatch(
        reminders: List<PassbookSmartReminderBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        passbookSmartReminders.addAll(reminders)
        return reminders.size
    }

    override suspend fun restoreSavedOfferBookmarksBatch(
        offers: List<SavedOfferBookmarkBackupRecord>,
        resolveSmsProviderId: (String) -> Long?,
    ): Int {
        savedOfferBookmarks.addAll(offers)
        return offers.size
    }

    fun restoredSettings(): Map<String, String> = settings.toMap()

    fun restoredKeywordSortingRules(): List<KeywordSortingRuleBackupRecord> = keywordSortingRules.toList()

    fun restoredPendingScheduledSms(): List<PendingScheduledSmsBackupRecord> = pendingScheduledSms.toList()
}
