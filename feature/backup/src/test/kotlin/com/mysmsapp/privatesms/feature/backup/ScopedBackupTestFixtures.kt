@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

internal data class ScopedBackupDatasetFixture(
    val smsMessages: List<SmsMessageRecord>,
    val threadBySmsId: Map<Long, Long>,
    val starredMessages: List<StarredMessageBackupRecord>,
    val pinnedMessages: List<PinnedMessageBackupRecord>,
    val singleMessageOverrides: List<SingleMessageOverrideBackupRecord>,
    val savedOfferBookmarks: List<SavedOfferBookmarkBackupRecord>,
    val threadTriageStates: List<ThreadTriageStateBackupRecord>,
    val notificationPrefs: List<ConversationNotificationPreferenceBackupRecord>,
    val threadCustomizations: List<ThreadCustomizationBackupRecord>,
    val threadAutoDeleteTimers: List<ThreadAutoDeleteTimerBackupRecord>,
    val pendingScheduledSms: List<PendingScheduledSmsBackupRecord>,
    val reminders: List<ReminderRecord>,
    val reminderSourceMessageIds: Map<String, Long>,
    val financeTransactions: List<FinanceTransactionRecord>,
    val passbookTransactionOverrides: List<PassbookTransactionOverrideBackupRecord>,
    val passbookCategoryOverrides: List<PassbookCategoryOverrideBackupRecord>,
    val passbookTransactionAnnotations: List<PassbookTransactionAnnotationBackupRecord>,
    val passbookRefundLinks: List<PassbookRefundLinkBackupRecord>,
    val passbookMergedDuplicateLinks: List<PassbookMergedDuplicateLinkBackupRecord> = emptyList(),
    val passbookDismissedDuplicatePairs: List<PassbookDismissedDuplicatePairBackupRecord> = emptyList(),
    val passbookSmartReminders: List<PassbookSmartReminderBackupRecord>,
    val passbookManualCashExpenses: List<PassbookManualCashExpenseBackupRecord>,
    val passbookMonthlyBudgets: List<PassbookMonthlyBudgetBackupRecord>,
    val passbookRecurringCommitments: List<PassbookRecurringCommitmentBackupRecord>,
    val passbookHiddenAccounts: List<PassbookHiddenAccountBackupRecord>,
    val passbookAccountNicknames: List<PassbookAccountNicknameBackupRecord>,
    val vaultTrashSmsMessages: List<VaultTrashSmsRecord>,
    val vaultedThreads: List<VaultedThreadRecord>,
    val suppressionTombstones: List<SuppressionTombstoneRecord>,
)

internal object ScopedBackupTestFixtures {
    const val NOW_MS = 1_760_000_000_000L
    const val RECENT_MS = NOW_MS - 5L * 24L * 60L * 60L * 1000L
    const val RECENT_REFUND_MS = NOW_MS - 3L * 24L * 60L * 60L * 1000L
    const val OLD_MS = NOW_MS - 120L * 24L * 60L * 60L * 1000L

    val currentYearMonth: String =
        YearMonth.from(Instant.ofEpochMilli(RECENT_MS).atZone(ZoneId.systemDefault())).toString()
    val oldYearMonth: String =
        YearMonth.from(Instant.ofEpochMilli(OLD_MS).atZone(ZoneId.systemDefault())).toString()

    fun buildFullDataset(): ScopedBackupDatasetFixture =
        ScopedBackupDatasetFixture(
            smsMessages = buildSmsMessages(),
            threadBySmsId = mapOf(101L to 10L, 102L to 10L, 103L to 30L, 104L to 20L),
            starredMessages = buildStarredMessages(),
            pinnedMessages = buildPinnedMessages(),
            singleMessageOverrides = buildSingleMessageOverrides(),
            savedOfferBookmarks = buildSavedOffers(),
            threadTriageStates = buildThreadTriageStates(),
            notificationPrefs = buildNotificationPrefs(),
            threadCustomizations = buildThreadCustomizations(),
            threadAutoDeleteTimers = buildAutoDeleteTimers(),
            pendingScheduledSms = buildPendingScheduledSms(),
            reminders = buildReminders(),
            reminderSourceMessageIds = mapOf("rem-msg-recent" to 101L, "rem-msg-old" to 103L),
            financeTransactions = buildFinanceTransactions(),
            passbookTransactionOverrides = buildTransactionOverrides(),
            passbookCategoryOverrides = buildCategoryOverrides(),
            passbookTransactionAnnotations = buildTransactionAnnotations(),
            passbookRefundLinks = buildRefundLinks(),
            passbookSmartReminders = buildSmartReminders(),
            passbookManualCashExpenses = buildManualCashExpenses(),
            passbookMonthlyBudgets = buildMonthlyBudgets(),
            passbookRecurringCommitments = buildRecurringCommitments(),
            passbookHiddenAccounts = listOf(PassbookHiddenAccountBackupRecord(accountId = "hdfc_1234")),
            passbookAccountNicknames = listOf(PassbookAccountNicknameBackupRecord(accountId = "hdfc_1234", nickname = "Salary")),
            vaultTrashSmsMessages = buildVaultTrashSms(),
            vaultedThreads = buildVaultedThreads(),
            suppressionTombstones = buildSuppressionTombstones(),
        )

    private fun buildStarredMessages(): List<StarredMessageBackupRecord> =
        listOf(
            StarredMessageBackupRecord(messageId = "sms:101", starredAtEpochMillis = RECENT_MS),
            StarredMessageBackupRecord(messageId = "sms:103", starredAtEpochMillis = OLD_MS),
        )

    private fun buildSingleMessageOverrides(): List<SingleMessageOverrideBackupRecord> =
        listOf(
            SingleMessageOverrideBackupRecord("sms:101", "Finance", updatedAtEpochMs = RECENT_MS),
            SingleMessageOverrideBackupRecord("sms:103", "Finance", updatedAtEpochMs = OLD_MS),
        )

    private fun buildThreadTriageStates(): List<ThreadTriageStateBackupRecord> =
        listOf(
            ThreadTriageStateBackupRecord(threadKey = "thread:10", isPinned = true, updatedAtMillis = RECENT_MS),
            ThreadTriageStateBackupRecord(threadKey = "thread:30", isPinned = true, updatedAtMillis = OLD_MS),
        )

    private fun buildNotificationPrefs(): List<ConversationNotificationPreferenceBackupRecord> =
        listOf(
            ConversationNotificationPreferenceBackupRecord("thread:10", isMuted = true, updatedAtEpochMillis = RECENT_MS),
            ConversationNotificationPreferenceBackupRecord("thread:30", isMuted = true, updatedAtEpochMillis = OLD_MS),
        )

    private fun buildThreadCustomizations(): List<ThreadCustomizationBackupRecord> =
        listOf(
            ThreadCustomizationBackupRecord("thread:10", chatThemeColor = "#112233", updatedAtEpochMillis = RECENT_MS),
            ThreadCustomizationBackupRecord("thread:30", chatThemeColor = "#445566", updatedAtEpochMillis = OLD_MS),
        )

    private fun buildAutoDeleteTimers(): List<ThreadAutoDeleteTimerBackupRecord> =
        listOf(
            ThreadAutoDeleteTimerBackupRecord("thread:10", retentionDays = 30, updatedAtEpochMillis = RECENT_MS),
            ThreadAutoDeleteTimerBackupRecord("thread:30", retentionDays = 7, updatedAtEpochMillis = OLD_MS),
        )

    private fun buildReminders(): List<ReminderRecord> =
        listOf(
            ReminderRecord(id = "rem-msg-recent", title = "Pay Swiggy", dueEpochMs = RECENT_MS),
            ReminderRecord(id = "rem-msg-old", title = "Pay Amazon", dueEpochMs = OLD_MS),
            ReminderRecord(id = "rem-standalone-recent", title = "Rent", dueEpochMs = RECENT_MS),
            ReminderRecord(id = "rem-standalone-old", title = "Old Tax", dueEpochMs = OLD_MS),
        )

    private fun buildTransactionOverrides(): List<PassbookTransactionOverrideBackupRecord> =
        listOf(
            PassbookTransactionOverrideBackupRecord("txn_101", overriddenMerchantName = "Swiggy Food", updatedAtEpochMillis = RECENT_MS),
            PassbookTransactionOverrideBackupRecord("txn_103", overriddenMerchantName = "Amazon IN", updatedAtEpochMillis = OLD_MS),
        )

    private fun buildCategoryOverrides(): List<PassbookCategoryOverrideBackupRecord> =
        listOf(
            PassbookCategoryOverrideBackupRecord("txn_101", categoryName = "Dining", updatedAtEpochMillis = RECENT_MS),
            PassbookCategoryOverrideBackupRecord("txn_103", categoryName = "Shopping", updatedAtEpochMillis = OLD_MS),
        )

    private fun buildTransactionAnnotations(): List<PassbookTransactionAnnotationBackupRecord> =
        listOf(
            PassbookTransactionAnnotationBackupRecord("txn_101", note = "Lunch", updatedAtEpochMillis = RECENT_MS),
            PassbookTransactionAnnotationBackupRecord("txn_103", note = "Headphones", updatedAtEpochMillis = OLD_MS),
        )

    private fun buildRecurringCommitments(): List<PassbookRecurringCommitmentBackupRecord> =
        listOf(
            PassbookRecurringCommitmentBackupRecord("netflix", lifecycleState = "ACTIVE", updatedAtEpochMillis = RECENT_MS),
            PassbookRecurringCommitmentBackupRecord("oldgym", lifecycleState = "ACTIVE", updatedAtEpochMillis = OLD_MS),
        )

    private fun buildVaultedThreads(): List<VaultedThreadRecord> =
        listOf(
            VaultedThreadRecord(threadId = 10L, normalizedAddressKey = "vm-hdfcbk", lockedAtMillis = RECENT_MS),
            VaultedThreadRecord(threadId = 30L, normalizedAddressKey = "vm-icicib", lockedAtMillis = OLD_MS),
        )

    private fun buildSmsMessages(): List<SmsMessageRecord> =
        listOf(
            SmsMessageRecord("VM-HDFCBK", RECENT_MS, "Rs 500 debited from A/c 1234 at Swiggy", smsType = 1, providerMessageId = 101L),
            SmsMessageRecord(
                "VM-HDFCBK",
                RECENT_REFUND_MS,
                "Rs 500 refunded to A/c 1234 from Swiggy",
                smsType = 1,
                providerMessageId = 102L,
            ),
            SmsMessageRecord("VM-ICICIB", OLD_MS, "Rs 1200 debited from A/c 5678 at Amazon", smsType = 1, providerMessageId = 103L),
            SmsMessageRecord("VM-SBIBNK", RECENT_MS, "Rs 300 debited from A/c 9999 at Uber", smsType = 1, providerMessageId = 104L),
        )

    private fun buildPinnedMessages(): List<PinnedMessageBackupRecord> =
        listOf(
            PinnedMessageBackupRecord(10L, "sms:101", "Swiggy", RECENT_MS, RECENT_MS),
            PinnedMessageBackupRecord(30L, "sms:103", "Amazon", OLD_MS, OLD_MS),
        )

    private fun buildSavedOffers(): List<SavedOfferBookmarkBackupRecord> =
        listOf(
            SavedOfferBookmarkBackupRecord(
                offerId = "offer-recent",
                sourceSmsId = "sms:101",
                senderAddress = "VM-HDFCBK",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                discountSummary = "20% off",
                confidence = 0.9f,
                status = "ACTIVE",
                sourceBodyPreview = "20% off",
                receivedAtEpochMillis = RECENT_MS,
                createdAtEpochMillis = RECENT_MS,
                updatedAtEpochMillis = RECENT_MS,
            ),
            SavedOfferBookmarkBackupRecord(
                offerId = "offer-old",
                sourceSmsId = "sms:103",
                senderAddress = "VM-ICICIB",
                merchantNormalized = "amazon",
                merchantDisplayName = "Amazon",
                discountSummary = "10% off",
                confidence = 0.9f,
                status = "ACTIVE",
                sourceBodyPreview = "10% off",
                receivedAtEpochMillis = OLD_MS,
                createdAtEpochMillis = OLD_MS,
                updatedAtEpochMillis = OLD_MS,
            ),
        )

    private fun buildPendingScheduledSms(): List<PendingScheduledSmsBackupRecord> =
        listOf(
            PendingScheduledSmsBackupRecord(
                scheduleUuid = "sched-recent",
                conversationId = 10L,
                recipientAddress = "+14155550101",
                recipientDisplayName = "Alice",
                bodyText = "See you soon",
                scheduledForEpochMillis = NOW_MS + 3_600_000L,
                createdAtEpochMillis = RECENT_MS,
                updatedAtEpochMillis = RECENT_MS,
            ),
            PendingScheduledSmsBackupRecord(
                scheduleUuid = "sched-old",
                conversationId = 30L,
                recipientAddress = "+14155550303",
                recipientDisplayName = "Bob",
                bodyText = "Old schedule",
                scheduledForEpochMillis = OLD_MS,
                createdAtEpochMillis = OLD_MS,
                updatedAtEpochMillis = OLD_MS,
            ),
        )

    private fun buildFinanceTransactions(): List<FinanceTransactionRecord> =
        listOf(
            FinanceTransactionRecord(
                id = "txn_101",
                institution = "HDFC Bank",
                isCredit = false,
                amountMinorUnits = 50_000L,
                maskedAccountLast4 = "1234",
                timestampEpochMs = RECENT_MS,
                sourceMessageFingerprint = "sms:101",
                merchantOrPayee = "Swiggy",
            ),
            FinanceTransactionRecord(
                id = "txn_102",
                institution = "HDFC Bank",
                isCredit = true,
                amountMinorUnits = 50_000L,
                maskedAccountLast4 = "1234",
                timestampEpochMs = RECENT_REFUND_MS,
                sourceMessageFingerprint = "sms:102",
                merchantOrPayee = "Swiggy",
            ),
            FinanceTransactionRecord(
                id = "txn_103",
                institution = "ICICI Bank",
                isCredit = false,
                amountMinorUnits = 120_000L,
                maskedAccountLast4 = "5678",
                timestampEpochMs = OLD_MS,
                sourceMessageFingerprint = "sms:103",
                merchantOrPayee = "Amazon",
            ),
            FinanceTransactionRecord(
                id = "txn_104",
                institution = "SBI",
                isCredit = false,
                amountMinorUnits = 30_000L,
                maskedAccountLast4 = "9999",
                timestampEpochMs = RECENT_MS,
                sourceMessageFingerprint = "sms:104",
                merchantOrPayee = "Uber",
            ),
        )

    private fun buildRefundLinks(): List<PassbookRefundLinkBackupRecord> =
        listOf(
            PassbookRefundLinkBackupRecord("txn_102", "txn_101", appliedAmountPaise = 50_000L, updatedAtEpochMillis = RECENT_REFUND_MS),
            PassbookRefundLinkBackupRecord("txn_102", "txn_103", appliedAmountPaise = 10_000L, updatedAtEpochMillis = RECENT_REFUND_MS),
        )

    private fun buildSmartReminders(): List<PassbookSmartReminderBackupRecord> =
        listOf(
            PassbookSmartReminderBackupRecord(
                reminderId = "smart-recent",
                sourceSmsId = "sms:101",
                linkedTransactionId = "txn_101",
                title = "Swiggy autopay",
                provider = "HDFC Bank",
                amountPaise = 50_000L,
                dueAtEpochMillis = RECENT_MS,
                accountLast4 = "1234",
                state = "PENDING",
                createdAt = RECENT_MS,
                updatedAt = RECENT_MS,
            ),
            PassbookSmartReminderBackupRecord(
                reminderId = "smart-old",
                sourceSmsId = "sms:103",
                linkedTransactionId = "txn_103",
                title = "Amazon autopay",
                provider = "ICICI Bank",
                amountPaise = 120_000L,
                dueAtEpochMillis = OLD_MS,
                accountLast4 = "5678",
                state = "PENDING",
                createdAt = OLD_MS,
                updatedAt = OLD_MS,
            ),
        )

    private fun buildManualCashExpenses(): List<PassbookManualCashExpenseBackupRecord> =
        listOf(
            PassbookManualCashExpenseBackupRecord("cash-recent", "Bakery", 15_000L, occurredAtEpochMillis = RECENT_MS),
            PassbookManualCashExpenseBackupRecord("cash-old", "Bookstore", 40_000L, occurredAtEpochMillis = OLD_MS),
        )

    private fun buildMonthlyBudgets(): List<PassbookMonthlyBudgetBackupRecord> =
        listOf(
            PassbookMonthlyBudgetBackupRecord("OVERALL", currentYearMonth, 2_000_000L, updatedAtEpochMillis = RECENT_MS),
            PassbookMonthlyBudgetBackupRecord("OVERALL", oldYearMonth, 1_500_000L, updatedAtEpochMillis = OLD_MS),
        )

    private fun buildVaultTrashSms(): List<VaultTrashSmsRecord> =
        listOf(
            VaultTrashSmsRecord(
                originalMessageMetaId = 501L,
                threadId = 10L,
                originalThreadId = 10L,
                address = "VM-HDFCBK",
                storageState = "VAULT_OWNED",
                timestampMillis = RECENT_MS,
                createdAtMillis = RECENT_MS,
                updatedAtMillis = RECENT_MS,
                body = "Recent vault SMS",
            ),
            VaultTrashSmsRecord(
                originalMessageMetaId = 502L,
                threadId = 30L,
                originalThreadId = 30L,
                address = "VM-ICICIB",
                storageState = "VAULT_OWNED",
                timestampMillis = OLD_MS,
                createdAtMillis = OLD_MS,
                updatedAtMillis = OLD_MS,
                body = "Old vault SMS",
            ),
        )

    private fun buildSuppressionTombstones(): List<SuppressionTombstoneRecord> =
        listOf(
            SuppressionTombstoneRecord(
                originalMessageMetaId = 501L,
                protocol = "SMS",
                suppressedProviderId = 101L,
                suppressedProviderUri = "content://sms/101",
                envelopeFingerprint = "fp-501",
                ownershipState = "VAULT_OWNED",
                createdAtMillis = RECENT_MS,
            ),
            SuppressionTombstoneRecord(
                originalMessageMetaId = 502L,
                protocol = "SMS",
                suppressedProviderId = 103L,
                suppressedProviderUri = "content://sms/103",
                envelopeFingerprint = "fp-502",
                ownershipState = "VAULT_OWNED",
                createdAtMillis = OLD_MS,
            ),
        )
}

internal class FixtureBackupConfigRepository(
    private val fixture: ScopedBackupDatasetFixture,
    private var safConfig: SafFolderConfig?,
    initialSelection: BackupContentSelection,
) : BackupConfigRepository {
    private var selection: BackupContentSelection = initialSelection
    private var driveStatus: DriveSyncStatus = DriveSyncStatus()
    private var schedule: BackupScheduleConfig = BackupScheduleConfig(keepLastN = 5)
    private val recoveryKey = RecoveryKey.generate().printableCode

    override fun getSafFolderConfig(): SafFolderConfig? = safConfig

    override fun updateSafFolderConfig(config: SafFolderConfig?) {
        safConfig = config
    }

    override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        driveStatus = status
    }

    override fun getScheduleConfig(): BackupScheduleConfig = schedule

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        schedule = config
    }

    override fun getContentSelection(): BackupContentSelection = selection

    override fun updateContentSelection(selection: BackupContentSelection) {
        this.selection = selection
    }

    override fun getPassphraseChars(): CharArray = "ScopedFinanceTestPass#2026".toCharArray()

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveAccessToken(): String? = null

    override fun updateDriveAccessToken(token: String?) = Unit

    override fun isUnmeteredWifiConnected(): Boolean = false

    override fun isNetworkAvailable(): Boolean = false

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        BackupPayload(createdAtEpochMs = nowEpochMs, messages = fixture.smsMessages)

    override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource =
        object : StreamingBackupDataSource, PassbookRefundLinkBackupDataSource {
            override val createdAtEpochMs: Long = nowEpochMs

            override fun smsMessages(): Flow<SmsMessageRecord> = fixture.smsMessages.asFlow()

            override fun smsThreadId(providerMessageId: Long): Long? = fixture.threadBySmsId[providerMessageId]

            override fun starredMessages(): Flow<StarredMessageBackupRecord> = fixture.starredMessages.asFlow()

            override fun pinnedMessages(): Flow<PinnedMessageBackupRecord> = fixture.pinnedMessages.asFlow()

            override fun singleMessageOverrides(): Flow<SingleMessageOverrideBackupRecord> = fixture.singleMessageOverrides.asFlow()

            override fun savedOfferBookmarks(): Flow<SavedOfferBookmarkBackupRecord> = fixture.savedOfferBookmarks.asFlow()

            override fun threadTriageStates(): Flow<ThreadTriageStateBackupRecord> = fixture.threadTriageStates.asFlow()

            override fun conversationNotificationPreferences(): Flow<ConversationNotificationPreferenceBackupRecord> =
                fixture.notificationPrefs.asFlow()

            override fun threadCustomizations(): Flow<ThreadCustomizationBackupRecord> = fixture.threadCustomizations.asFlow()

            override fun threadAutoDeleteTimers(): Flow<ThreadAutoDeleteTimerBackupRecord> = fixture.threadAutoDeleteTimers.asFlow()

            override fun pendingScheduledSms(): Flow<PendingScheduledSmsBackupRecord> = fixture.pendingScheduledSms.asFlow()

            override fun reminders(): Flow<ReminderRecord> = fixture.reminders.asFlow()

            override fun reminderSourceMessageId(reminderId: String): Long? = fixture.reminderSourceMessageIds[reminderId]

            override fun financeTransactions(): Flow<FinanceTransactionRecord> = fixture.financeTransactions.asFlow()

            override fun passbookTransactionOverrides(): Flow<PassbookTransactionOverrideBackupRecord> =
                fixture.passbookTransactionOverrides.asFlow()

            override fun passbookCategoryOverrides(): Flow<PassbookCategoryOverrideBackupRecord> =
                fixture.passbookCategoryOverrides.asFlow()

            override fun passbookTransactionAnnotations(): Flow<PassbookTransactionAnnotationBackupRecord> =
                fixture.passbookTransactionAnnotations.asFlow()

            override fun passbookRefundLinks(): Flow<PassbookRefundLinkBackupRecord> = fixture.passbookRefundLinks.asFlow()

            override fun passbookMergedDuplicateLinks(): Flow<PassbookMergedDuplicateLinkBackupRecord> =
                fixture.passbookMergedDuplicateLinks.asFlow()

            override fun passbookDismissedDuplicatePairs(): Flow<PassbookDismissedDuplicatePairBackupRecord> =
                fixture.passbookDismissedDuplicatePairs.asFlow()

            override fun passbookSmartReminders(): Flow<PassbookSmartReminderBackupRecord> = fixture.passbookSmartReminders.asFlow()

            override fun passbookManualCashExpenses(): Flow<PassbookManualCashExpenseBackupRecord> =
                fixture.passbookManualCashExpenses.asFlow()

            override fun passbookMonthlyBudgets(): Flow<PassbookMonthlyBudgetBackupRecord> = fixture.passbookMonthlyBudgets.asFlow()

            override fun passbookRecurringCommitments(): Flow<PassbookRecurringCommitmentBackupRecord> =
                fixture.passbookRecurringCommitments.asFlow()

            override fun passbookHiddenAccounts(): Flow<PassbookHiddenAccountBackupRecord> = fixture.passbookHiddenAccounts.asFlow()

            override fun passbookAccountNicknames(): Flow<PassbookAccountNicknameBackupRecord> = fixture.passbookAccountNicknames.asFlow()

            override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = fixture.vaultTrashSmsMessages.asFlow()

            override fun vaultedThreads(): Flow<VaultedThreadRecord> = fixture.vaultedThreads.asFlow()

            override fun suppressionTombstones(): Flow<SuppressionTombstoneRecord> = fixture.suppressionTombstones.asFlow()
        }
}
