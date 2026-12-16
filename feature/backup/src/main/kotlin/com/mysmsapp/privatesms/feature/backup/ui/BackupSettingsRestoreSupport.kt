package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PendingStreamingRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream

internal data class StreamingRestoreRequest(
    val archiveSource: RestoreArchiveSource?,
    val credential: BackupUnlockCredential,
    val policy: ConflictResolutionPolicy,
    val expectedPlaintextSha256Hex: String? = null,
    val clearUnlockPrompt: Boolean = true,
)

internal fun zeroizeBackupCredential(credential: BackupUnlockCredential?) {
    if (credential is BackupUnlockCredential.Passphrase) {
        SecretMemory.zeroize(credential.value)
    }
}

internal fun resolveArchiveDisplayName(
    uriString: String,
    displayName: String?,
): String =
    displayName?.takeIf { it.isNotBlank() }
        ?: uriString.substringAfterLast('/').substringAfterLast("%2F").takeIf { it.isNotBlank() }
        ?: "archive.psmsbak"

internal fun isBackupCredentialEmpty(credential: BackupUnlockCredential): Boolean =
    when (credential) {
        is BackupUnlockCredential.Passphrase -> credential.value.isEmpty()
        is BackupUnlockCredential.RecoveryKey -> credential.formattedKey.isBlank()
    }

internal fun PendingRestoreUnlock.toArchiveSource(): RestoreArchiveSource? =
    when {
        archiveUriString != null -> RestoreArchiveSource.DocumentUri(archiveUriString)
        archiveBytes != null -> RestoreArchiveSource.InMemoryBytes(archiveBytes)
        else -> null
    }

internal suspend fun loadSavedDeviceUnlockCredential(
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
): BackupUnlockCredential =
    withContext(ioDispatcher) {
        val savedPassphrase = configRepository.getPassphraseChars()
        if (savedPassphrase.isNotEmpty()) {
            BackupUnlockCredential.Passphrase(savedPassphrase)
        } else {
            BackupUnlockCredential.RecoveryKey(configRepository.getPrintableRecoveryKey())
        }
    }

internal fun buildArchiveStreamOpener(
    archiveSource: RestoreArchiveSource,
    streamOpener: BackupArchiveStreamOpener,
): () -> InputStream =
    when (archiveSource) {
        is RestoreArchiveSource.InMemoryBytes -> {
            { ByteArrayInputStream(archiveSource.bytes) }
        }
        is RestoreArchiveSource.DocumentUri -> {
            { streamOpener.openInputStream(archiveSource.uriString) }
        }
    }

internal fun clearPendingRestoreConfirmation(pending: PendingRestoreConfirmation?) {
    pending?.restoreSession?.close()
    zeroizeBackupCredential(pending?.credential)
}

internal sealed interface PendingRestoreStepResult {
    fun applyTo(current: BackupSettingsUiState): BackupSettingsUiState

    data class Outcome(
        val pending: PendingRestoreConfirmation,
        val outcome: RestoreOutcome,
    ) : PendingRestoreStepResult {
        override fun applyTo(current: BackupSettingsUiState): BackupSettingsUiState =
            applyRestoreOutcomeState(
                current = current,
                archiveSource = pending.archiveSource,
                credential = pending.credential,
                outcome = outcome,
                clearUnlockPrompt = false,
            ).first
    }

    data class Failure(
        val message: String,
    ) : PendingRestoreStepResult {
        override fun applyTo(current: BackupSettingsUiState): BackupSettingsUiState =
            current.copy(isRestoring = false, statusMessage = message)
    }
}

@Suppress("TooGenericExceptionCaught")
internal suspend fun executePendingStreamingRestore(
    pending: PendingRestoreConfirmation,
    activeSession: PendingStreamingRestoreSession,
    policy: ConflictResolutionPolicy,
    restoreManager: BackupRestoreManager,
    ioDispatcher: CoroutineDispatcher,
): PendingRestoreStepResult =
    try {
        val outcome =
            withContext(ioDispatcher) {
                restoreManager.resumePendingRestore(
                    session = activeSession,
                    conflictPolicy = policy,
                )
            }
        PendingRestoreStepResult.Outcome(pending, outcome)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        PendingRestoreStepResult.Failure(e.message ?: "Restore failed")
    } finally {
        clearPendingRestoreConfirmation(pending)
    }

@Suppress("LongParameterList", "TooGenericExceptionCaught")
internal suspend fun executeStreamingRestore(
    request: StreamingRestoreRequest,
    archiveStreamOpener: BackupArchiveStreamOpener,
    restoreManager: BackupRestoreManager,
    restoreStagingDirectoryProvider: RestoreStagingDirectoryProvider,
    ioDispatcher: CoroutineDispatcher,
    onApplyOutcome: (RestoreArchiveSource, RestoreOutcome) -> Boolean,
    onFailure: (Exception) -> Unit,
) {
    var keepCredentialForConflict = false
    try {
        val resolvedSource = request.archiveSource ?: throw java.io.IOException("No archive source available")
        val openStream = buildArchiveStreamOpener(resolvedSource, archiveStreamOpener)
        val outcome =
            withContext(ioDispatcher) {
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = openStream,
                    credential = request.credential,
                    conflictPolicy = request.policy,
                    stagingDirectory = restoreStagingDirectoryProvider.getStagingDirectory(),
                    expectedPlaintextSha256Hex = request.expectedPlaintextSha256Hex,
                )
            }
        keepCredentialForConflict = onApplyOutcome(resolvedSource, outcome)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onFailure(e)
    } finally {
        if (!keepCredentialForConflict) {
            zeroizeBackupCredential(request.credential)
        }
    }
}

internal fun applyRestoreOutcomeState(
    current: BackupSettingsUiState,
    archiveSource: RestoreArchiveSource,
    credential: BackupUnlockCredential,
    outcome: RestoreOutcome,
    clearUnlockPrompt: Boolean = true,
): Pair<BackupSettingsUiState, Boolean> =
    when (outcome) {
        is RestoreOutcome.Completed ->
            current.copy(
                isRestoring = false,
                pendingRestoreUnlock = if (clearUnlockPrompt) null else current.pendingRestoreUnlock,
                pendingRestoreConfirmation = null,
                lastRestoreSummary = outcome.summary,
                statusMessage =
                    "Restored ${outcome.summary.messagesInserted} messages " +
                        "(${outcome.summary.duplicatesSkipped} duplicates skipped)",
            ) to false

        is RestoreOutcome.ConfirmationRequired ->
            current.copy(
                isRestoring = false,
                pendingRestoreUnlock = if (clearUnlockPrompt) null else current.pendingRestoreUnlock,
                pendingRestoreConfirmation =
                    PendingRestoreConfirmation(
                        archiveSource = archiveSource,
                        verifiedPayloadSha256 = outcome.verifiedPayloadSha256,
                        conflictingMessageCount = outcome.conflictingMessageCount,
                        totalArchiveMessages = outcome.totalArchiveMessages,
                        credential = credential,
                        restoreSession = outcome.pendingSession,
                    ),
            ) to (outcome.pendingSession == null)

        is RestoreOutcome.RoleRequired ->
            current.copy(
                isRestoring = false,
                pendingRestoreUnlock = if (clearUnlockPrompt) null else current.pendingRestoreUnlock,
                pendingRestoreConfirmation = null,
                statusMessage = outcome.reason,
            ) to false
    }
