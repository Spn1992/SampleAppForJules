package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PendingStreamingRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal fun clearPendingRestorePreview(pending: PendingRestorePreview?) {
    pending?.restoreSession?.close()
    zeroizeBackupCredential(pending?.credential)
}

@Suppress("LongParameterList", "TooGenericExceptionCaught")
internal suspend fun executePendingPreviewStreamingRestore(
    pending: PendingRestorePreview,
    activeSession: PendingStreamingRestoreSession,
    policy: ConflictResolutionPolicy,
    restoreManager: BackupRestoreManager,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources? = null,
): PendingRestoreStepResult =
    try {
        val outcome =
            withContext(ioDispatcher) {
                restoreManager.resumePendingRestore(
                    session = activeSession,
                    conflictPolicy = policy,
                    contentSelection = pending.selection,
                )
            }
        PendingRestoreStepResult.Outcome(
            pending =
                PendingRestoreConfirmation(
                    archiveSource = pending.archiveSource,
                    verifiedPayloadSha256 = pending.verifiedPayloadSha256,
                    conflictingMessageCount = pending.preview.conflictingMessageCount,
                    totalArchiveMessages = pending.preview.smsCount,
                    credential = pending.credential ?: BackupUnlockCredential.RecoveryKey(""),
                    restoreSession = null,
                    blobTreeUri = pending.blobTreeUri,
                ),
            outcome = outcome,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        PendingRestoreStepResult.Failure(
            message =
                sanitizeBackupErrorMessage(
                    e.message,
                    resources?.getString(R.string.backup_restore_generic_error)
                        ?: "Backup restore could not be completed. Please try again.",
                ),
            failedOperation = restoreRetryOperationFor(pending.archiveSource, pending.blobTreeUri),
        )
    } finally {
        clearPendingRestorePreview(pending)
    }

@Suppress("LongParameterList")
internal fun buildPendingRestorePreviewState(
    current: BackupSettingsUiState,
    archiveSource: RestoreArchiveSource,
    credential: BackupUnlockCredential,
    outcome: RestoreOutcome.PreviewReady,
    clearUnlockPrompt: Boolean,
    blobTreeUri: String?,
    displayName: String?,
): Pair<BackupSettingsUiState, Boolean> =
    current.copy(
        isRestoring = false,
        pendingRestoreUnlock = if (clearUnlockPrompt) null else current.pendingRestoreUnlock,
        pendingRestoreConfirmation = null,
        pendingRestorePreview =
            PendingRestorePreview(
                archiveSource = archiveSource,
                displayName =
                    displayName?.takeIf { it.isNotBlank() }
                        ?: current.pendingRestoreUnlock?.displayName
                        ?: (archiveSource as? RestoreArchiveSource.DriveFile)?.displayName
                        ?: "archive.psmsbak",
                verifiedPayloadSha256 = outcome.verifiedPayloadSha256,
                preview = outcome.preview,
                selection = outcome.preview.defaultSelection(),
                overwriteExistingConflicts = false,
                credential = credential,
                restoreSession = outcome.pendingSession,
                blobTreeUri = blobTreeUri,
            ),
    ) to (outcome.pendingSession == null)
