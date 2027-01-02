package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException

private fun Resources?.resolveVerificationString(
    @StringRes resId: Int,
    fallback: String,
): String = this?.getString(resId) ?: fallback

internal sealed interface CredentialVerificationOutcome {
    data class Matched(
        val mode: RestoreUnlockMode,
    ) : CredentialVerificationOutcome

    data class Mismatched(
        val mode: RestoreUnlockMode,
    ) : CredentialVerificationOutcome

    data class Error(
        val message: String,
    ) : CredentialVerificationOutcome
}

@Suppress("TooGenericExceptionCaught")
internal suspend fun verifyBackupCredentialAgainstConfig(
    credential: BackupUnlockCredential,
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources?,
): CredentialVerificationOutcome =
    try {
        when (credential) {
            is BackupUnlockCredential.Passphrase ->
                verifyPassphraseAgainstConfig(
                    inputChars = credential.value,
                    configRepository = configRepository,
                    ioDispatcher = ioDispatcher,
                )

            is BackupUnlockCredential.RecoveryKey ->
                verifyRecoveryKeyAgainstConfig(
                    rawInput = credential.formattedKey,
                    configRepository = configRepository,
                    ioDispatcher = ioDispatcher,
                    resources = resources,
                )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        CredentialVerificationOutcome.Error(
            resources.resolveVerificationString(
                R.string.backup_verify_credential_load_error,
                "Saved backup credentials could not be checked right now. Please try again.",
            ),
        )
    } finally {
        zeroizeBackupCredential(credential)
    }

private suspend fun verifyPassphraseAgainstConfig(
    inputChars: CharArray,
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
): CredentialVerificationOutcome =
    withContext(ioDispatcher) {
        var storedChars: CharArray? = null
        var inputBytes: ByteArray? = null
        var storedBytes: ByteArray? = null
        try {
            storedChars = configRepository.getPassphraseChars()
            inputBytes = SecretMemory.charArrayToUtf8Bytes(inputChars)
            storedBytes = SecretMemory.charArrayToUtf8Bytes(storedChars)
            if (SecretMemory.constantTimeEquals(inputBytes, storedBytes)) {
                CredentialVerificationOutcome.Matched(RestoreUnlockMode.PASSPHRASE)
            } else {
                CredentialVerificationOutcome.Mismatched(RestoreUnlockMode.PASSPHRASE)
            }
        } finally {
            SecretMemory.zeroize(inputChars)
            SecretMemory.zeroize(storedChars)
            SecretMemory.zeroize(inputBytes)
            SecretMemory.zeroize(storedBytes)
        }
    }

private suspend fun verifyRecoveryKeyAgainstConfig(
    rawInput: String,
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources?,
): CredentialVerificationOutcome {
    val parsedInput =
        try {
            RecoveryKey.parse(rawInput)
        } catch (_: GeneralSecurityException) {
            return CredentialVerificationOutcome.Error(
                resources.resolveVerificationString(
                    R.string.backup_verify_credential_invalid_recovery_key_format,
                    "Invalid recovery key format. Enter all 52 Crockford Base32 characters (13 groups of 4).",
                ),
            )
        }
    val storedKey =
        withContext(ioDispatcher) {
            RecoveryKey.parse(configRepository.getPrintableRecoveryKey())
        }
    val matched =
        parsedInput.withRawBytes { inputRaw ->
            storedKey.withRawBytes { storedRaw ->
                SecretMemory.constantTimeEquals(inputRaw, storedRaw)
            }
        }
    return if (matched) {
        CredentialVerificationOutcome.Matched(RestoreUnlockMode.RECOVERY_KEY)
    } else {
        CredentialVerificationOutcome.Mismatched(RestoreUnlockMode.RECOVERY_KEY)
    }
}

internal fun resolveActiveRestoreSource(
    archiveSource: RestoreArchiveSource?,
    blobTreeUri: String?,
): ActiveRestoreSource =
    when {
        archiveSource is RestoreArchiveSource.DriveFile -> ActiveRestoreSource.GOOGLE_DRIVE
        !blobTreeUri.isNullOrBlank() -> ActiveRestoreSource.SAF_FOLDER
        else -> ActiveRestoreSource.FILE
    }

internal fun resolveActiveRestoreSource(pendingUnlock: PendingRestoreUnlock): ActiveRestoreSource =
    when {
        !pendingUnlock.driveFileId.isNullOrBlank() -> ActiveRestoreSource.GOOGLE_DRIVE
        !pendingUnlock.blobTreeUri.isNullOrBlank() -> ActiveRestoreSource.SAF_FOLDER
        else -> ActiveRestoreSource.FILE
    }

internal fun formatRestoreProgressLabel(
    source: ActiveRestoreSource,
    isApplyingRestore: Boolean,
    resources: Resources?,
): String =
    when (source) {
        ActiveRestoreSource.FILE ->
            if (isApplyingRestore) {
                resources.resolveVerificationString(
                    R.string.backup_restore_stage_restoring_file,
                    "Restoring from backup file…",
                )
            } else {
                resources.resolveVerificationString(
                    R.string.backup_restore_stage_unlocking_file,
                    "Unlocking backup file…",
                )
            }

        ActiveRestoreSource.SAF_FOLDER ->
            if (isApplyingRestore) {
                resources.resolveVerificationString(
                    R.string.backup_restore_stage_restoring_folder,
                    "Restoring from backup folder…",
                )
            } else {
                resources.resolveVerificationString(
                    R.string.backup_restore_stage_unlocking_folder,
                    "Unlocking folder backup…",
                )
            }

        ActiveRestoreSource.GOOGLE_DRIVE ->
            if (isApplyingRestore) {
                resources.resolveVerificationString(
                    R.string.backup_restore_stage_restoring_drive,
                    "Restoring from Google Drive…",
                )
            } else {
                resources.resolveVerificationString(
                    R.string.backup_restore_stage_unlocking_drive,
                    "Downloading & unlocking Google Drive backup…",
                )
            }
    }
