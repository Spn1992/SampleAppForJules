package com.mysmsapp.privatesms.feature.backup

/**
 * Restore dataset category bucket for each [NdjsonArchiveRecord] subtype.
 */
enum class RestoreDatasetBucket {
    MESSAGES,
    RULES,
    REMINDERS,
    FINANCE,
    SETTINGS,
    NON_COUNTED_METADATA,
}

/**
 * Partitioned allowlisted header setting counts derived from [NdjsonArchiveRecord.Header.settings].
 */
data class HeaderSettingsBucketCounts(
    val financeCount: Int,
    val settingsCount: Int,
)

/**
 * Compile-time exhaustive classifier for [NdjsonArchiveRecord] subtypes and header settings.
 *
 * Shared by [com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager] Pass 1 preview
 * scanning and [com.mysmsapp.privatesms.feature.backup.viewer.BackupArchiveViewerIndexer] so both
 * surfaces always produce identical category counts.
 *
 * Intentionally omits any `else` branch so adding a new [NdjsonArchiveRecord] subtype causes a
 * compile error until its restore dataset bucket is explicitly declared.
 */
object NdjsonArchiveRecordClassifier {
    fun classify(record: NdjsonArchiveRecord): RestoreDatasetBucket =
        when (record) {
            is NdjsonArchiveRecord.Sms,
            is NdjsonArchiveRecord.Mms,
            is NdjsonArchiveRecord.VaultTrashSms,
            is NdjsonArchiveRecord.VaultTrashMms,
            is NdjsonArchiveRecord.VaultedThread,
            -> RestoreDatasetBucket.MESSAGES

            is NdjsonArchiveRecord.Rule,
            is NdjsonArchiveRecord.BlockRule,
            is NdjsonArchiveRecord.KeywordSortingRule,
            is NdjsonArchiveRecord.CustomFolder,
            is NdjsonArchiveRecord.TrustedSender,
            is NdjsonArchiveRecord.Trai1909Report,
            -> RestoreDatasetBucket.RULES

            is NdjsonArchiveRecord.Reminder -> RestoreDatasetBucket.REMINDERS

            is NdjsonArchiveRecord.Finance,
            is NdjsonArchiveRecord.PassbookTransactionOverride,
            is NdjsonArchiveRecord.PassbookCategoryOverride,
            is NdjsonArchiveRecord.PassbookMonthlyBudget,
            is NdjsonArchiveRecord.PassbookManualCashExpense,
            is NdjsonArchiveRecord.PassbookTransactionAnnotation,
            is NdjsonArchiveRecord.PassbookHiddenAccount,
            is NdjsonArchiveRecord.PassbookAccountNickname,
            is NdjsonArchiveRecord.PassbookRefundLink,
            is NdjsonArchiveRecord.PassbookMergedDuplicateLink,
            is NdjsonArchiveRecord.PassbookDismissedDuplicatePair,
            is NdjsonArchiveRecord.PassbookRecurringCommitment,
            is NdjsonArchiveRecord.PassbookManualRecurringTemplate,
            is NdjsonArchiveRecord.PassbookManualRecurringOccurrence,
            is NdjsonArchiveRecord.PassbookSavingsGoal,
            is NdjsonArchiveRecord.PassbookSavingsGoalContribution,
            is NdjsonArchiveRecord.PassbookIouEntry,
            is NdjsonArchiveRecord.PassbookIouSettlementLink,
            is NdjsonArchiveRecord.PassbookManualAccount,
            is NdjsonArchiveRecord.PassbookNetWorthSnapshot,
            is NdjsonArchiveRecord.PassbookCsvImportBatch,
            is NdjsonArchiveRecord.PassbookCsvImportedTransaction,
            is NdjsonArchiveRecord.PassbookReceiptAttachment,
            is NdjsonArchiveRecord.CustomSmsParserRule,
            is NdjsonArchiveRecord.PassbookSmartReminder,
            -> RestoreDatasetBucket.FINANCE

            is NdjsonArchiveRecord.ThreadCustomization,
            is NdjsonArchiveRecord.ConversationNotificationPreference,
            is NdjsonArchiveRecord.ThreadAutoDeleteTimer,
            -> RestoreDatasetBucket.SETTINGS

            is NdjsonArchiveRecord.Header,
            is NdjsonArchiveRecord.BlobRef,
            is NdjsonArchiveRecord.SuppressionTombstone,
            is NdjsonArchiveRecord.StarredMessage,
            is NdjsonArchiveRecord.PinnedMessage,
            is NdjsonArchiveRecord.SingleMessageOverride,
            is NdjsonArchiveRecord.ThreadTriageState,
            is NdjsonArchiveRecord.SavedOfferBookmark,
            is NdjsonArchiveRecord.PendingScheduledSms,
            -> RestoreDatasetBucket.NON_COUNTED_METADATA
        }

    fun countHeaderSettings(
        settings: Map<String, String>,
        includeProtectedVault: Boolean = true,
    ): HeaderSettingsBucketCounts {
        if (settings.isEmpty()) return HeaderSettingsBucketCounts(financeCount = 0, settingsCount = 0)
        val allowed = BackupSettingsAllowlist.filterAllowed(settings)
        var financeCount = 0
        var settingsCount = 0
        for (key in allowed.keys) {
            when (key) {
                in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS -> financeCount++
                in BackupSettingsAllowlist.VAULT_METADATA_KEYS -> if (includeProtectedVault) settingsCount++
                else -> settingsCount++
            }
        }
        return HeaderSettingsBucketCounts(
            financeCount = financeCount,
            settingsCount = settingsCount,
        )
    }
}
