package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.RestoredOrganizationCounts
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.text.ChoiceFormat
import java.util.Locale

private val RESTORED_ATTACHMENTS_FALLBACK_FORMAT =
    ChoiceFormat("0#%d media attachments|1#%d media attachment|1<%d media attachments")
private val MISSING_ATTACHMENTS_FALLBACK_FORMAT =
    ChoiceFormat(
        "0#Warning: %d media attachments missing (make sure the attachments folder is copied alongside the backup file)|" +
            "1#Warning: %d media attachment missing (make sure the attachments folder is copied alongside the backup file)|" +
            "1<Warning: %d media attachments missing (make sure the attachments folder is copied alongside the backup file)",
    )

internal data class RestoredPluralSpec(
    val count: Int,
    val pluralRes: Int,
    val fallbackSingular: String,
    val fallbackPlural: String,
)

internal object RestoreStatusFormatter {
    fun hasMessageRestores(summary: RestoreSummary): Boolean =
        summary.messagesInserted > 0 ||
            summary.mmsMessagesInserted > 0 ||
            summary.attachmentsRestored > 0 ||
            summary.vaultItemsRestored > 0 ||
            summary.trashItemsRestored > 0

    fun totalNonMessageRestoredItems(
        summary: RestoreSummary,
        organizationCounts: RestoredOrganizationCounts?,
    ): Int =
        summary.rulesMerged.coerceAtLeast(0) +
            summary.remindersMerged.coerceAtLeast(0) +
            summary.financeRecordsMerged.coerceAtLeast(0) +
            (organizationCounts?.totalItems ?: 0).coerceAtLeast(0)

    fun formatBase(
        summary: RestoreSummary,
        organizationCounts: RestoredOrganizationCounts?,
        resources: Resources?,
    ): String {
        val nonMessageTotal = totalNonMessageRestoredItems(summary, organizationCounts)
        if (!hasMessageRestores(summary) && nonMessageTotal > 0) {
            return formatAdaptiveNonMessageBase(nonMessageTotal, summary.duplicatesSkipped, resources)
        }
        if (resources == null) {
            return "Restored ${summary.messagesInserted} messages (${summary.duplicatesSkipped} duplicates skipped)"
        }
        val insertedText =
            resources.getQuantityString(
                R.plurals.backup_restore_status_messages_inserted,
                summary.messagesInserted,
                summary.messagesInserted,
            )
        val duplicatesText =
            resources.getQuantityString(
                R.plurals.backup_restore_status_duplicates_skipped,
                summary.duplicatesSkipped,
                summary.duplicatesSkipped,
            )
        return resources.getString(R.string.backup_restore_status_summary_base, insertedText, duplicatesText)
    }

    private fun formatAdaptiveNonMessageBase(
        nonMessageTotal: Int,
        duplicatesSkipped: Int,
        resources: Resources?,
    ): String {
        if (duplicatesSkipped <= 0) {
            return resources?.getQuantityString(
                R.plurals.backup_restore_summary_items,
                nonMessageTotal,
                nonMessageTotal,
            ) ?: if (nonMessageTotal == 1) "Restored 1 item" else "Restored $nonMessageTotal items"
        }
        if (resources == null) {
            val itemUnit = if (nonMessageTotal == 1) "item" else "items"
            val duplicateUnit = if (duplicatesSkipped == 1) "duplicate" else "duplicates"
            return "Restored $nonMessageTotal $itemUnit ($duplicatesSkipped $duplicateUnit skipped)"
        }
        val itemsText =
            resources.getQuantityString(
                R.plurals.backup_restore_status_items_restored,
                nonMessageTotal,
                nonMessageTotal,
            )
        val duplicatesText =
            resources.getQuantityString(
                R.plurals.backup_restore_status_duplicates_skipped,
                duplicatesSkipped,
                duplicatesSkipped,
            )
        return resources.getString(R.string.backup_restore_status_summary_base, itemsText, duplicatesText)
    }

    fun formatMissingAttachments(
        missingAttachments: Int,
        resources: Resources?,
    ): String =
        resources?.getQuantityString(
            R.plurals.backup_restore_status_missing_attachments,
            missingAttachments,
            missingAttachments,
        ) ?: String.format(
            Locale.ROOT,
            MISSING_ATTACHMENTS_FALLBACK_FORMAT.format(missingAttachments.toDouble()),
            missingAttachments,
        )

    fun addPlurals(
        parts: MutableList<String>,
        specs: List<RestoredPluralSpec>,
        resources: Resources?,
    ) {
        specs.forEach { spec ->
            if (spec.count > 0) {
                val fallbackUnit = if (spec.count == 1) spec.fallbackSingular else spec.fallbackPlural
                parts.add(
                    resources?.getQuantityString(spec.pluralRes, spec.count, spec.count)
                        ?: "${spec.count} $fallbackUnit",
                )
            }
        }
    }

    fun coreOrganizationSpecs(counts: RestoredOrganizationCounts): List<RestoredPluralSpec> {
        val passbookOverrides = counts.passbookTransactionOverridesRestored + counts.passbookCategoryOverridesRestored
        return listOf(
            RestoredPluralSpec(counts.singleMessageOverridesRestored, R.plurals.backup_restore_org_overrides, "override", "overrides"),
            RestoredPluralSpec(
                counts.threadTriageStatesRestored,
                R.plurals.backup_restore_org_thread_states,
                "thread state",
                "thread states",
            ),
            RestoredPluralSpec(counts.settingsRestored, R.plurals.backup_restore_org_settings, "setting", "settings"),
            RestoredPluralSpec(
                passbookOverrides,
                R.plurals.backup_restore_org_passbook_overrides,
                "passbook override",
                "passbook overrides",
            ),
            RestoredPluralSpec(
                counts.passbookManualCashExpensesRestored,
                R.plurals.backup_restore_org_cash_expenses,
                "cash expense",
                "cash expenses",
            ),
            RestoredPluralSpec(
                counts.passbookTransactionAnnotationsRestored,
                R.plurals.backup_restore_org_transaction_notes,
                "transaction note",
                "transaction notes",
            ),
            RestoredPluralSpec(
                counts.passbookHiddenAccountsRestored,
                R.plurals.backup_restore_org_hidden_accounts,
                "hidden account",
                "hidden accounts",
            ),
            RestoredPluralSpec(
                counts.passbookAccountNicknamesRestored,
                R.plurals.backup_restore_org_account_nicknames,
                "account nickname",
                "account nicknames",
            ),
        )
    }

    fun extendedMessagingSpecs(counts: RestoredOrganizationCounts): List<RestoredPluralSpec> =
        listOf(
            RestoredPluralSpec(
                counts.keywordSortingRulesRestored,
                R.plurals.backup_restore_org_keyword_rules,
                "keyword rule",
                "keyword rules",
            ),
            RestoredPluralSpec(
                counts.pinnedMessagesRestored,
                R.plurals.backup_restore_org_pinned_messages,
                "pinned message",
                "pinned messages",
            ),
            RestoredPluralSpec(
                counts.conversationNotificationPreferencesRestored,
                R.plurals.backup_restore_org_notification_prefs,
                "notification preference",
                "notification preferences",
            ),
            RestoredPluralSpec(
                counts.pendingScheduledSmsRestored,
                R.plurals.backup_restore_org_scheduled_messages,
                "scheduled message",
                "scheduled messages",
            ),
            RestoredPluralSpec(
                counts.trustedSendersRestored,
                R.plurals.backup_restore_org_trusted_senders,
                "trusted sender",
                "trusted senders",
            ),
            RestoredPluralSpec(
                counts.threadCustomizationsRestored,
                R.plurals.backup_restore_org_thread_customizations,
                "thread customization",
                "thread customizations",
            ),
            RestoredPluralSpec(
                counts.trai1909ReportsRestored,
                R.plurals.backup_restore_org_trai_1909_reports,
                "1909 report",
                "1909 reports",
            ),
        )

    fun extendedPassbookAndOfferSpecs(counts: RestoredOrganizationCounts): List<RestoredPluralSpec> =
        listOf(
            RestoredPluralSpec(
                counts.passbookMonthlyBudgetsRestored,
                R.plurals.backup_restore_org_monthly_budgets,
                "monthly budget",
                "monthly budgets",
            ),
            RestoredPluralSpec(
                counts.savedOfferBookmarksRestored,
                R.plurals.backup_restore_org_saved_offers,
                "saved offer",
                "saved offers",
            ),
            RestoredPluralSpec(
                counts.passbookRefundLinksRestored,
                R.plurals.backup_restore_org_refund_links,
                "refund link",
                "refund links",
            ),
            RestoredPluralSpec(
                counts.passbookRecurringCommitmentsRestored,
                R.plurals.backup_restore_org_recurring_commitments,
                "recurring commitment",
                "recurring commitments",
            ),
            RestoredPluralSpec(
                counts.passbookSmartRemindersRestored,
                R.plurals.backup_restore_org_smart_reminders,
                "smart reminder",
                "smart reminders",
            ),
            RestoredPluralSpec(
                counts.passbookSavingsGoalsRestored,
                R.plurals.backup_restore_org_savings_goals,
                "savings goal",
                "savings goals",
            ),
            RestoredPluralSpec(
                counts.passbookSavingsGoalContributionsRestored,
                R.plurals.backup_restore_org_savings_goal_contributions,
                "goal contribution",
                "goal contributions",
            ),
            RestoredPluralSpec(
                counts.passbookIouEntriesRestored,
                R.plurals.backup_restore_org_iou_entries,
                "IOU entry",
                "IOU entries",
            ),
            RestoredPluralSpec(
                counts.passbookIouSettlementLinksRestored,
                R.plurals.backup_restore_org_iou_settlements,
                "IOU settlement",
                "IOU settlements",
            ),
        ) + passbookDuplicateSpecs(counts) + passbookNetWorthAndCsvSpecs(counts)

    private fun passbookNetWorthAndCsvSpecs(counts: RestoredOrganizationCounts): List<RestoredPluralSpec> =
        listOf(
            RestoredPluralSpec(
                counts.passbookManualRecurringTemplatesRestored,
                R.plurals.backup_restore_org_manual_recurring_templates,
                "recurring template",
                "recurring templates",
            ),
            RestoredPluralSpec(
                counts.passbookManualRecurringOccurrencesRestored,
                R.plurals.backup_restore_org_manual_recurring_occurrences,
                "recurring occurrence",
                "recurring occurrences",
            ),
            RestoredPluralSpec(
                counts.passbookManualAccountsRestored,
                R.plurals.backup_restore_org_manual_accounts,
                "manual account",
                "manual accounts",
            ),
            RestoredPluralSpec(
                counts.passbookNetWorthSnapshotsRestored,
                R.plurals.backup_restore_org_net_worth_snapshots,
                "net worth snapshot",
                "net worth snapshots",
            ),
            RestoredPluralSpec(
                counts.passbookCsvImportBatchesRestored,
                R.plurals.backup_restore_org_csv_import_batches,
                "CSV import batch",
                "CSV import batches",
            ),
            RestoredPluralSpec(
                counts.passbookCsvImportedTransactionsRestored,
                R.plurals.backup_restore_org_csv_imported_transactions,
                "CSV transaction",
                "CSV transactions",
            ),
            RestoredPluralSpec(
                counts.passbookReceiptAttachmentsRestored,
                R.plurals.backup_restore_org_receipt_attachments,
                "receipt",
                "receipts",
            ),
            RestoredPluralSpec(
                counts.customSmsParserRulesRestored,
                R.plurals.backup_restore_org_custom_sms_parser_rules,
                "custom SMS rule",
                "custom SMS rules",
            ),
        )
}

internal fun formatRestoreCompletedStatus(
    summary: RestoreSummary,
    organizationCounts: RestoredOrganizationCounts = RestoredOrganizationCounts(),
    resources: Resources? = null,
): String {
    val parts = mutableListOf(RestoreStatusFormatter.formatBase(summary, organizationCounts, resources))
    if (summary.mmsMessagesInserted > 0) {
        parts.add(
            resources?.getString(R.string.backup_restore_status_mms_count, summary.mmsMessagesInserted)
                ?: "${summary.mmsMessagesInserted} MMS",
        )
    }
    if (summary.attachmentsRestored > 0) {
        val label =
            resources?.getQuantityString(
                R.plurals.backup_restore_summary_media_attachments,
                summary.attachmentsRestored,
                summary.attachmentsRestored,
            ) ?: String.format(
                Locale.ROOT,
                RESTORED_ATTACHMENTS_FALLBACK_FORMAT.format(summary.attachmentsRestored.toDouble()),
                summary.attachmentsRestored,
            )
        parts.add(label)
    }
    if (summary.vaultItemsRestored > 0) {
        parts.add(
            resources?.getString(R.string.backup_restore_status_vault_count, summary.vaultItemsRestored)
                ?: "${summary.vaultItemsRestored} Vault",
        )
    }
    if (summary.trashItemsRestored > 0) {
        parts.add(
            resources?.getString(R.string.backup_restore_status_trash_count, summary.trashItemsRestored)
                ?: "${summary.trashItemsRestored} Trash",
        )
    }
    formatRestoredDatasetDetails(summary, organizationCounts, resources)?.let { parts.add(it) }
    if (summary.missingAttachments > 0) {
        parts.add(RestoreStatusFormatter.formatMissingAttachments(summary.missingAttachments, resources))
    }
    if (summary.warnings.isNotEmpty()) {
        parts.add(summary.warnings.joinToString("; "))
    }
    return parts.joinToString(" · ")
}

internal fun formatRestoredDatasetDetails(
    summary: RestoreSummary,
    organizationCounts: RestoredOrganizationCounts?,
    resources: Resources? = null,
): String? {
    val parts = mutableListOf<String>()
    RestoreStatusFormatter.addPlurals(
        parts = parts,
        specs =
            listOf(
                RestoredPluralSpec(
                    summary.rulesMerged,
                    R.plurals.backup_restore_summary_sorting_rules,
                    "sorting rule",
                    "sorting rules",
                ),
                RestoredPluralSpec(
                    summary.remindersMerged,
                    R.plurals.backup_restore_summary_reminders,
                    "reminder",
                    "reminders",
                ),
                RestoredPluralSpec(
                    summary.financeRecordsMerged,
                    R.plurals.backup_restore_summary_finance_records,
                    "finance record",
                    "finance records",
                ),
            ),
        resources = resources,
    )
    formatOrganizationCountsDetail(organizationCounts, resources)?.let { parts.add(it) }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

internal fun formatOrganizationCountsDetail(
    counts: RestoredOrganizationCounts?,
    resources: Resources? = null,
): String? {
    if (counts == null || counts.totalItems <= 0) return null
    val orgParts = mutableListOf<String>()
    RestoreStatusFormatter.addPlurals(
        parts = orgParts,
        specs =
            listOf(
                RestoredPluralSpec(counts.customFoldersRestored, R.plurals.backup_restore_org_folders, "folder", "folders"),
                RestoredPluralSpec(counts.blockRulesRestored, R.plurals.backup_restore_org_block_rules, "block rule", "block rules"),
            ),
        resources = resources,
    )
    if (counts.starredMessagesRestored > 0) {
        orgParts.add(
            resources?.getString(R.string.backup_restore_org_starred, counts.starredMessagesRestored)
                ?: "${counts.starredMessagesRestored} starred",
        )
    }
    RestoreStatusFormatter.addPlurals(orgParts, RestoreStatusFormatter.coreOrganizationSpecs(counts), resources)
    RestoreStatusFormatter.addPlurals(orgParts, RestoreStatusFormatter.extendedMessagingSpecs(counts), resources)
    RestoreStatusFormatter.addPlurals(orgParts, RestoreStatusFormatter.extendedPassbookAndOfferSpecs(counts), resources)
    return orgParts.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

internal suspend fun resolveEffectiveBlobTreeUri(
    explicitTreeUri: String?,
    archiveSource: RestoreArchiveSource,
    safStorage: SafBackupStorage?,
    configuredSafTreeUri: String?,
    ioDispatcher: CoroutineDispatcher,
): String? {
    if (!explicitTreeUri.isNullOrBlank()) return explicitTreeUri
    if (safStorage == null || configuredSafTreeUri.isNullOrBlank()) return null
    val uriString = (archiveSource as? RestoreArchiveSource.DocumentUri)?.uriString ?: return null
    return withContext(ioDispatcher) {
        runCatching {
            val matchesConfigured =
                safStorage.listBackups(configuredSafTreeUri).any { entry ->
                    matchesSafArchiveUri(entry.uriString, uriString)
                }
            if (matchesConfigured) configuredSafTreeUri else null
        }.getOrNull()
    }
}

internal fun matchesSafArchiveUri(
    entryUriString: String,
    selectedUriString: String,
): Boolean {
    if (entryUriString == selectedUriString) return true
    return runCatching {
        val entryUri = entryUriString.toUri()
        val selectedUri = selectedUriString.toUri()
        val entryAuthority = entryUri.authority
        val selectedAuthority = selectedUri.authority
        entryAuthority != null &&
            entryAuthority == selectedAuthority &&
            DocumentsContract.getDocumentId(entryUri) == DocumentsContract.getDocumentId(selectedUri)
    }.getOrDefault(false)
}

@Suppress("TooGenericExceptionCaught")
internal suspend fun loadSafFolderArchives(
    safStorage: SafBackupStorage,
    treeUri: String,
    ioDispatcher: CoroutineDispatcher,
): Result<List<SafArchiveEntry>> =
    try {
        Result.success(withContext(ioDispatcher) { safStorage.listBackups(treeUri) })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

internal fun BackupSettingsUiState.withSelectedSafArchive(
    entry: SafArchiveEntry,
    treeUri: String,
): BackupSettingsUiState =
    copy(
        showSafRestorePickerSheet = false,
        isLoadingSafArchives = false,
        safArchivePickerError = null,
    ).withSelectedArchiveUri(
        uriString = entry.uriString,
        displayName = entry.name,
        sizeBytes = entry.sizeBytes,
        blobTreeUri = treeUri,
    )

internal fun BackupSettingsUiState.withSelectedArchiveUri(
    uriString: String,
    displayName: String?,
    sizeBytes: Long?,
    blobTreeUri: String?,
): BackupSettingsUiState =
    copy(
        pendingRestoreConfirmation = null,
        pendingRestorePreview = null,
        pendingRestoreUnlock =
            PendingRestoreUnlock(
                archiveUriString = uriString,
                archiveBytes = null,
                displayName = resolveArchiveDisplayName(uriString, displayName),
                archiveSizeBytes = sizeBytes,
                errorMessage = null,
                blobTreeUri = blobTreeUri,
            ),
        statusMessage = null,
        statusKind = BackupStatusKind.INFO,
    )

internal fun BackupSettingsUiState.withSelectedDriveArchive(archive: DriveRemoteArchive): BackupSettingsUiState =
    copy(
        showDriveRestorePickerSheet = false,
        isLoadingDriveArchives = false,
        driveArchivePickerError = null,
        pendingRestoreConfirmation = null,
        pendingRestorePreview = null,
        pendingRestoreUnlock =
            PendingRestoreUnlock(
                driveFileId = archive.fileId,
                driveScopeMode = archive.scopeMode,
                displayName = archive.name,
                archiveSizeBytes = archive.sizeBytes,
                errorMessage = null,
            ),
        statusMessage = null,
        statusKind = BackupStatusKind.INFO,
    )

private fun passbookDuplicateSpecs(counts: RestoredOrganizationCounts): List<RestoredPluralSpec> =
    listOf(
        RestoredPluralSpec(
            counts.passbookMergedDuplicateLinksRestored,
            R.plurals.backup_restore_org_merged_duplicate_links,
            "merged duplicate",
            "merged duplicates",
        ),
        RestoredPluralSpec(
            counts.passbookDismissedDuplicatePairsRestored,
            R.plurals.backup_restore_org_dismissed_duplicate_pairs,
            "dismissed duplicate",
            "dismissed duplicates",
        ),
    )
