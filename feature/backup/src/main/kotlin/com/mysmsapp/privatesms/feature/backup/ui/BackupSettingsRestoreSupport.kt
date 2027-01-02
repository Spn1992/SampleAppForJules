@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PendingStreamingRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

internal data class StreamingRestoreRequest(
    val archiveSource: RestoreArchiveSource?,
    val credential: BackupUnlockCredential,
    val policy: ConflictResolutionPolicy,
    val expectedPlaintextSha256Hex: String? = null,
    val clearUnlockPrompt: Boolean = true,
    val blobTreeUri: String? = null,
    val requirePreview: Boolean = false,
    val contentSelection: RestoreContentSelection = RestoreContentSelection(),
    val includeProtectedVaultInPreview: Boolean = false,
    val displayName: String? = null,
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
        driveFileId != null && driveScopeMode != null ->
            RestoreArchiveSource.DriveFile(
                fileId = driveFileId,
                scopeMode = driveScopeMode,
                displayName = displayName,
                sizeBytes = archiveSizeBytes,
            )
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

@Suppress("LongParameterList")
internal fun buildArchiveStreamOpener(
    archiveSource: RestoreArchiveSource,
    streamOpener: BackupArchiveStreamOpener,
    safStorage: SafBackupStorage? = null,
    blobTreeUri: String? = null,
    driveSyncClient: DriveSyncClient = NoOpDriveSyncClient,
    driveAccessToken: String? = null,
    resources: Resources? = null,
): suspend () -> InputStream =
    when (archiveSource) {
        is RestoreArchiveSource.InMemoryBytes -> {
            { ByteArrayInputStream(archiveSource.bytes) }
        }
        is RestoreArchiveSource.DocumentUri -> {
            if (safStorage != null && !blobTreeUri.isNullOrBlank()) {
                { safStorage.openBackupStream(blobTreeUri, archiveSource.uriString) }
            } else {
                { streamOpener.openInputStream(archiveSource.uriString) }
            }
        }
        is RestoreArchiveSource.DriveFile -> {
            val token =
                driveAccessToken?.takeIf { it.isNotBlank() }
                    ?: throw IOException(
                        resources?.getString(R.string.backup_restore_drive_auth_required)
                            ?: "Google Drive authorization is required to restore this backup",
                    )
            val opener: suspend () -> InputStream = {
                driveSyncClient.openRemoteArchiveInputStream(
                    accessToken = token,
                    scopeMode = archiveSource.scopeMode,
                    fileId = archiveSource.fileId,
                )
            }
            opener
        }
        is RestoreArchiveSource.XmlStream -> {
            {
                archiveSource.openInputStream()
                    ?: throw IOException(
                        resources?.getString(R.string.backup_xml_open_file_error)
                            ?: "Could not open selected XML file",
                    )
            }
        }
    }

internal fun restoreRetryOperationFor(
    archiveSource: RestoreArchiveSource?,
    blobTreeUri: String?,
): BackupRetryOperation =
    when {
        archiveSource is RestoreArchiveSource.XmlStream -> BackupRetryOperation.XmlImport
        archiveSource is RestoreArchiveSource.DriveFile -> BackupRetryOperation.DriveRestore
        !blobTreeUri.isNullOrBlank() -> BackupRetryOperation.SafRestore(treeUri = blobTreeUri)
        else -> BackupRetryOperation.Restore
    }

internal fun clearPendingRestoreResources(
    restoreSession: PendingStreamingRestoreSession?,
    credential: BackupUnlockCredential?,
) {
    try {
        restoreSession?.close()
    } finally {
        zeroizeBackupCredential(credential)
    }
}

internal fun clearPendingRestoreConfirmation(pending: PendingRestoreConfirmation?) {
    clearPendingRestoreResources(pending?.restoreSession, pending?.credential)
}

internal sealed interface PendingRestoreStepResult {
    fun applyTo(
        current: BackupSettingsUiState,
        resources: Resources? = null,
        appName: String? = null,
    ): BackupSettingsUiState

    data class Outcome(
        val pending: PendingRestoreConfirmation,
        val outcome: RestoreOutcome,
    ) : PendingRestoreStepResult {
        override fun applyTo(
            current: BackupSettingsUiState,
            resources: Resources?,
            appName: String?,
        ): BackupSettingsUiState =
            applyRestoreOutcomeState(
                current = current,
                archiveSource = pending.archiveSource,
                credential = pending.credential,
                outcome = outcome,
                clearUnlockPrompt = false,
                blobTreeUri = pending.blobTreeUri,
                resources = resources,
                appName = appName,
            ).first
    }

    data class Failure(
        val message: String,
        val failedOperation: BackupRetryOperation = BackupRetryOperation.Restore,
    ) : PendingRestoreStepResult {
        override fun applyTo(
            current: BackupSettingsUiState,
            resources: Resources?,
            appName: String?,
        ): BackupSettingsUiState =
            current.copy(
                isRestoring = false,
                restoreProgressLabel = null,
                activeRestoreSource = null,
                statusMessage = message,
                statusKind = BackupStatusKind.ERROR,
                failedOperation = failedOperation,
            )
    }
}

@Suppress("LongParameterList", "TooGenericExceptionCaught")
internal suspend fun executePendingStreamingRestore(
    pending: PendingRestoreConfirmation,
    activeSession: PendingStreamingRestoreSession,
    policy: ConflictResolutionPolicy,
    restoreManager: BackupRestoreManager,
    ioDispatcher: CoroutineDispatcher,
    contentSelection: RestoreContentSelection = RestoreContentSelection(),
    resources: Resources? = null,
): PendingRestoreStepResult =
    try {
        val outcome =
            withContext(ioDispatcher) {
                restoreManager.resumePendingRestore(
                    session = activeSession,
                    conflictPolicy = policy,
                    contentSelection = contentSelection,
                )
            }
        PendingRestoreStepResult.Outcome(pending, outcome)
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
        clearPendingRestoreResources(pending.restoreSession ?: activeSession, pending.credential)
    }

internal fun resolveRestoreBlobSource(
    resolvedSource: RestoreArchiveSource,
    driveSyncClient: DriveSyncClient,
    driveAccessToken: String?,
    safStorage: SafBackupStorage?,
    resolvedBlobTreeUri: String?,
): SidecarBlobSource? =
    when {
        resolvedSource is RestoreArchiveSource.DriveFile && !driveAccessToken.isNullOrBlank() ->
            DriveSidecarBlobSource(driveSyncClient, driveAccessToken, resolvedSource.scopeMode)
        safStorage != null && !resolvedBlobTreeUri.isNullOrBlank() ->
            SafSidecarBlobSource(safStorage = safStorage, treeUri = resolvedBlobTreeUri)
        else -> null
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
    safStorage: SafBackupStorage? = null,
    configuredSafTreeUri: String? = null,
    driveSyncClient: DriveSyncClient = NoOpDriveSyncClient,
    driveOAuthClient: DriveOAuthClient = NoOpDriveOAuthClient,
    configRepository: BackupConfigRepository? = null,
    clockEpochMs: () -> Long = { System.currentTimeMillis() },
    resources: Resources? = null,
) {
    var keepCredentialForConflict = false
    try {
        val resolvedSource =
            request.archiveSource
                ?: throw IOException(
                    resources?.getString(R.string.backup_restore_no_archive_source) ?: "No archive source available",
                )
        val driveAccessToken =
            (resolvedSource as? RestoreArchiveSource.DriveFile)?.let {
                resolveDriveAccessTokenForRestore(configRepository, driveOAuthClient, it.scopeMode, clockEpochMs, ioDispatcher, resources)
            }
        val resolvedBlobTreeUri =
            resolveEffectiveBlobTreeUri(request.blobTreeUri, resolvedSource, safStorage, configuredSafTreeUri, ioDispatcher)
        val openStream =
            buildArchiveStreamOpener(
                resolvedSource,
                archiveStreamOpener,
                safStorage,
                resolvedBlobTreeUri,
                driveSyncClient,
                driveAccessToken,
                resources,
            )
        val blobSource =
            resolveRestoreBlobSource(resolvedSource, driveSyncClient, driveAccessToken, safStorage, resolvedBlobTreeUri)
        val storageKind =
            if (resolvedSource is RestoreArchiveSource.DriveFile) BackupStorageKind.GOOGLE_DRIVE_APPDATA else BackupStorageKind.LOCAL_SAF
        val outcome =
            withContext(ioDispatcher) {
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = openStream,
                    credential = request.credential,
                    conflictPolicy = request.policy,
                    blobSource = blobSource,
                    stagingDirectory = restoreStagingDirectoryProvider.getStagingDirectory(),
                    expectedPlaintextSha256Hex = request.expectedPlaintextSha256Hex,
                    storageKind = storageKind,
                    requirePreview = request.requirePreview,
                    contentSelection = request.contentSelection,
                    includeProtectedVaultInPreview = request.includeProtectedVaultInPreview,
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

private fun BackupSettingsUiState.withoutActiveRestore(clearUnlockPrompt: Boolean): BackupSettingsUiState =
    copy(
        isRestoring = false,
        restoreProgressLabel = null,
        activeRestoreSource = null,
        pendingRestoreUnlock = if (clearUnlockPrompt) null else pendingRestoreUnlock,
    )

@Suppress("LongParameterList")
internal fun applyRestoreOutcomeState(
    current: BackupSettingsUiState,
    archiveSource: RestoreArchiveSource,
    credential: BackupUnlockCredential,
    outcome: RestoreOutcome,
    clearUnlockPrompt: Boolean = true,
    blobTreeUri: String? = null,
    resources: Resources? = null,
    displayName: String? = null,
    appName: String? = null,
): Pair<BackupSettingsUiState, Boolean> =
    when (outcome) {
        is RestoreOutcome.Completed ->
            current.withoutActiveRestore(clearUnlockPrompt).copy(
                pendingRestoreConfirmation = null,
                pendingRestorePreview = null,
                lastRestoreSummary = outcome.summary,
                lastRestoreOrganizationCounts = outcome.organizationCounts.takeIf { it.totalItems > 0 },
                lastRestoreSimRemappingReport = outcome.simRemappingReport.takeIf { it.isRelevant },
                statusMessage = formatRestoreCompletedStatus(outcome.summary, outcome.organizationCounts, resources),
                statusKind = BackupStatusKind.SUCCESS,
                failedOperation = null,
            ) to false

        is RestoreOutcome.ConfirmationRequired ->
            current.withoutActiveRestore(clearUnlockPrompt).copy(
                pendingRestorePreview = null,
                pendingRestoreConfirmation =
                    PendingRestoreConfirmation(
                        archiveSource = archiveSource,
                        verifiedPayloadSha256 = outcome.verifiedPayloadSha256,
                        conflictingMessageCount = outcome.conflictingMessageCount,
                        totalArchiveMessages = outcome.totalArchiveMessages,
                        credential = credential,
                        restoreSession = outcome.pendingSession,
                        blobTreeUri = blobTreeUri,
                    ),
            ) to (outcome.pendingSession == null)

        is RestoreOutcome.PreviewReady ->
            buildPendingRestorePreviewState(
                current = current,
                archiveSource = archiveSource,
                credential = credential,
                outcome = outcome,
                clearUnlockPrompt = clearUnlockPrompt,
                blobTreeUri = blobTreeUri,
                displayName = displayName,
            )

        is RestoreOutcome.RoleRequired ->
            current.withoutActiveRestore(clearUnlockPrompt).copy(
                pendingRestoreConfirmation = null,
                pendingRestorePreview = null,
                statusMessage =
                    resolveRoleRequiredMessage(
                        resId = R.string.backup_restore_role_required,
                        fallback = RestoreOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
                        resources = resources,
                        appName = appName,
                    ),
                statusKind = BackupStatusKind.ERROR,
                failedOperation = BackupRetryOperation.RequestDefaultSmsRole,
            ) to false
    }
