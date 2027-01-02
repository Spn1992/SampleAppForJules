package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome

internal fun clearPendingRestorePreview(pending: PendingRestorePreview?) {
    clearPendingRestoreResources(pending?.restoreSession, pending?.credential)
}

internal fun PendingRestorePreview.toPendingRestoreConfirmation(): PendingRestoreConfirmation =
    PendingRestoreConfirmation(
        archiveSource = archiveSource,
        verifiedPayloadSha256 = verifiedPayloadSha256,
        conflictingMessageCount = preview.conflictingMessageCount,
        totalArchiveMessages = preview.smsCount,
        credential = credential ?: BackupUnlockCredential.RecoveryKey(""),
        restoreSession = null,
        blobTreeUri = blobTreeUri,
    )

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
        restoreProgressLabel = null,
        activeRestoreSource = null,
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
