package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import android.net.Uri
import android.provider.DocumentsContract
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

internal fun formatRestoreCompletedStatus(
    summary: RestoreSummary,
    organizationCounts: RestoredOrganizationCounts = RestoredOrganizationCounts(),
    resources: Resources? = null,
): String {
    val parts = mutableListOf("Restored ${summary.messagesInserted} messages (${summary.duplicatesSkipped} duplicates skipped)")
    if (summary.mmsMessagesInserted > 0) parts.add("${summary.mmsMessagesInserted} MMS")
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
    if (summary.vaultItemsRestored > 0) parts.add("${summary.vaultItemsRestored} Vault")
    if (summary.trashItemsRestored > 0) parts.add("${summary.trashItemsRestored} Trash")
    formatOrganizationCountsDetail(organizationCounts)?.let { parts.add(it) }
    if (summary.missingAttachments > 0) {
        parts.add(
            "Warning: ${summary.missingAttachments} media attachment(s) missing " +
                "(make sure the attachments folder is copied alongside the backup file)",
        )
    }
    if (summary.warnings.isNotEmpty()) {
        parts.add(summary.warnings.joinToString("; "))
    }
    return parts.joinToString(" · ")
}

internal fun formatOrganizationCountsDetail(counts: RestoredOrganizationCounts?): String? {
    if (counts == null || counts.totalItems <= 0) return null
    val orgParts = mutableListOf<String>()
    if (counts.customFoldersRestored > 0) orgParts.add("${counts.customFoldersRestored} folders")
    if (counts.blockRulesRestored > 0) orgParts.add("${counts.blockRulesRestored} block rules")
    if (counts.starredMessagesRestored > 0) orgParts.add("${counts.starredMessagesRestored} starred")
    if (counts.singleMessageOverridesRestored > 0) orgParts.add("${counts.singleMessageOverridesRestored} overrides")
    if (counts.threadTriageStatesRestored > 0) orgParts.add("${counts.threadTriageStatesRestored} thread states")
    if (counts.settingsRestored > 0) orgParts.add("${counts.settingsRestored} settings")
    val passbookOverrides = counts.passbookTransactionOverridesRestored + counts.passbookCategoryOverridesRestored
    if (passbookOverrides > 0) orgParts.add("$passbookOverrides passbook overrides")
    if (counts.passbookManualCashExpensesRestored > 0) {
        orgParts.add("${counts.passbookManualCashExpensesRestored} cash expenses")
    }
    if (counts.passbookTransactionAnnotationsRestored > 0) {
        orgParts.add("${counts.passbookTransactionAnnotationsRestored} transaction notes")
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
        val entryUri = Uri.parse(entryUriString)
        val selectedUri = Uri.parse(selectedUriString)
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

internal fun BackupSettingsUiState.withSelectedArchiveBytes(
    archiveBytes: ByteArray,
    displayName: String,
): BackupSettingsUiState =
    copy(
        pendingRestoreConfirmation = null,
        pendingRestorePreview = null,
        pendingRestoreUnlock =
            PendingRestoreUnlock(
                archiveUriString = null,
                archiveBytes = archiveBytes,
                displayName = displayName,
                archiveSizeBytes = archiveBytes.size.toLong(),
                errorMessage = null,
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
