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

private object RestoreStatusFormatter {
    fun formatBase(
        summary: RestoreSummary,
        resources: Resources?,
    ): String {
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

    fun addOrgPlural(
        parts: MutableList<String>,
        count: Int,
        pluralRes: Int,
        fallbackUnit: String,
        resources: Resources?,
    ) {
        if (count > 0) {
            parts.add(resources?.getQuantityString(pluralRes, count, count) ?: "$count $fallbackUnit")
        }
    }
}

internal fun formatRestoreCompletedStatus(
    summary: RestoreSummary,
    organizationCounts: RestoredOrganizationCounts = RestoredOrganizationCounts(),
    resources: Resources? = null,
): String {
    val parts = mutableListOf(RestoreStatusFormatter.formatBase(summary, resources))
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
    formatOrganizationCountsDetail(organizationCounts, resources)?.let { parts.add(it) }
    if (summary.missingAttachments > 0) {
        parts.add(RestoreStatusFormatter.formatMissingAttachments(summary.missingAttachments, resources))
    }
    if (summary.warnings.isNotEmpty()) {
        parts.add(summary.warnings.joinToString("; "))
    }
    return parts.joinToString(" · ")
}

internal fun formatOrganizationCountsDetail(
    counts: RestoredOrganizationCounts?,
    resources: Resources? = null,
): String? {
    if (counts == null || counts.totalItems <= 0) return null
    val orgParts = mutableListOf<String>()
    val passbookOverrides = counts.passbookTransactionOverridesRestored + counts.passbookCategoryOverridesRestored
    val leadingPlurals =
        listOf(
            Triple(counts.customFoldersRestored, R.plurals.backup_restore_org_folders, "folders"),
            Triple(counts.blockRulesRestored, R.plurals.backup_restore_org_block_rules, "block rules"),
        )
    leadingPlurals.forEach { (count, pluralRes, fallback) ->
        RestoreStatusFormatter.addOrgPlural(orgParts, count, pluralRes, fallback, resources)
    }
    if (counts.starredMessagesRestored > 0) {
        orgParts.add(
            resources?.getString(R.string.backup_restore_org_starred, counts.starredMessagesRestored)
                ?: "${counts.starredMessagesRestored} starred",
        )
    }
    val trailingPlurals =
        listOf(
            Triple(counts.singleMessageOverridesRestored, R.plurals.backup_restore_org_overrides, "overrides"),
            Triple(counts.threadTriageStatesRestored, R.plurals.backup_restore_org_thread_states, "thread states"),
            Triple(counts.settingsRestored, R.plurals.backup_restore_org_settings, "settings"),
            Triple(passbookOverrides, R.plurals.backup_restore_org_passbook_overrides, "passbook overrides"),
            Triple(counts.passbookManualCashExpensesRestored, R.plurals.backup_restore_org_cash_expenses, "cash expenses"),
            Triple(counts.passbookTransactionAnnotationsRestored, R.plurals.backup_restore_org_transaction_notes, "transaction notes"),
            Triple(counts.passbookHiddenAccountsRestored, R.plurals.backup_restore_org_hidden_accounts, "hidden accounts"),
            Triple(counts.passbookAccountNicknamesRestored, R.plurals.backup_restore_org_account_nicknames, "account nicknames"),
        )
    trailingPlurals.forEach { (count, pluralRes, fallback) ->
        RestoreStatusFormatter.addOrgPlural(orgParts, count, pluralRes, fallback, resources)
    }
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
