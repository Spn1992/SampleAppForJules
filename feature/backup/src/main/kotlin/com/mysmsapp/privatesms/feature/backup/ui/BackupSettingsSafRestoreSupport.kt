package com.mysmsapp.privatesms.feature.backup.ui

import android.net.Uri
import android.provider.DocumentsContract
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal fun formatRestoreCompletedStatus(summary: RestoreSummary): String {
    val parts = mutableListOf("Restored ${summary.messagesInserted} messages (${summary.duplicatesSkipped} duplicates skipped)")
    if (summary.mmsMessagesInserted > 0) parts.add("${summary.mmsMessagesInserted} MMS")
    if (summary.vaultItemsRestored > 0) parts.add("${summary.vaultItemsRestored} Vault")
    if (summary.trashItemsRestored > 0) parts.add("${summary.trashItemsRestored} Trash")
    if (summary.missingAttachments > 0) {
        parts.add("Warning: ${summary.missingAttachments} media attachment(s) missing (copy blobs/ folder alongside .psmsbak)")
    }
    return parts.joinToString(" · ")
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
internal suspend fun loadLatestSafFolderArchive(
    safStorage: SafBackupStorage,
    treeUri: String,
    ioDispatcher: CoroutineDispatcher,
): Result<SafArchiveEntry?> =
    try {
        Result.success(withContext(ioDispatcher) { safStorage.listBackups(treeUri).firstOrNull() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

internal fun BackupSettingsUiState.withSelectedArchiveUri(
    uriString: String,
    displayName: String?,
    sizeBytes: Long?,
    blobTreeUri: String?,
): BackupSettingsUiState =
    copy(
        pendingRestoreConfirmation = null,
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
    )

internal fun BackupSettingsUiState.withSelectedArchiveBytes(
    archiveBytes: ByteArray,
    displayName: String,
): BackupSettingsUiState =
    copy(
        pendingRestoreConfirmation = null,
        pendingRestoreUnlock =
            PendingRestoreUnlock(
                archiveUriString = null,
                archiveBytes = archiveBytes,
                displayName = displayName,
                archiveSizeBytes = archiveBytes.size.toLong(),
                errorMessage = null,
            ),
        statusMessage = null,
    )
