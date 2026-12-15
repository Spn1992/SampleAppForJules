package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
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
                    ),
            ) to true

        is RestoreOutcome.RoleRequired ->
            current.copy(
                isRestoring = false,
                pendingRestoreUnlock = if (clearUnlockPrompt) null else current.pendingRestoreUnlock,
                pendingRestoreConfirmation = null,
                statusMessage = outcome.reason,
            ) to false
    }
