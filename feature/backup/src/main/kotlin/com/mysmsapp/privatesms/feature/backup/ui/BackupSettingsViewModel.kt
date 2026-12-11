package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthAuthenticator
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthAuthenticator
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun interface BackupScheduleApplier {
    fun apply(schedule: BackupScheduleConfig)
}

fun interface BackupArchiveReader {
    fun readBytes(uriString: String): ByteArray
}

fun interface BackupArchiveStreamOpener {
    fun openInputStream(uriString: String): InputStream
}

fun interface RestoreStagingDirectoryProvider {
    fun getStagingDirectory(): File?
}

@HiltViewModel
class BackupSettingsViewModel(
    private val configRepository: BackupConfigRepository,
    private val orchestrator: BackupOrchestrator,
    private val restoreManager: BackupRestoreManager,
    private val driveOAuthAuthenticator: DriveOAuthAuthenticator = NoOpDriveOAuthAuthenticator,
    private val archiveReader: BackupArchiveReader? = null,
    private val onScheduleUpdated: (BackupScheduleConfig) -> Unit = {},
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val isDriveSupportedOverride: Boolean? = null,
    private val ioDispatcher: CoroutineDispatcher? = null,
    private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    private val archiveStreamOpener: BackupArchiveStreamOpener? = null,
    private val restoreStagingDirectoryProvider: RestoreStagingDirectoryProvider = RestoreStagingDirectoryProvider { null },
) : ViewModel() {

    @Inject
    constructor(
        configRepository: BackupConfigRepository,
        orchestrator: BackupOrchestrator,
        restoreManager: BackupRestoreManager,
        driveOAuthAuthenticator: DriveOAuthAuthenticator,
        archiveStreamOpener: BackupArchiveStreamOpener,
        restoreStagingDirectoryProvider: RestoreStagingDirectoryProvider,
        scheduleApplier: BackupScheduleApplier,
        dispatcherProvider: DispatcherProvider,
    ) : this(
        configRepository = configRepository,
        orchestrator = orchestrator,
        restoreManager = restoreManager,
        driveOAuthAuthenticator = driveOAuthAuthenticator,
        archiveReader = null,
        onScheduleUpdated = { schedule: BackupScheduleConfig -> scheduleApplier.apply(schedule) },
        clockEpochMs = { System.currentTimeMillis() },
        isDriveSupportedOverride = null,
        ioDispatcher = null,
        dispatcherProvider = dispatcherProvider,
        archiveStreamOpener = archiveStreamOpener,
        restoreStagingDirectoryProvider = restoreStagingDirectoryProvider,
    )

    private val effectiveIoDispatcher: CoroutineDispatcher
        get() = ioDispatcher ?: dispatcherProvider.io

    private val _uiState = MutableStateFlow(buildInitialState())
    val uiState: StateFlow<BackupSettingsUiState> = _uiState.asStateFlow()

    init {
        loadCredentialsAsync()
    }

    private fun buildInitialState(): BackupSettingsUiState {
        val now = clockEpochMs()
        val saf = configRepository.getSafFolderConfig()
        val drive = configRepository.getDriveSyncStatus()
        val schedule = configRepository.getScheduleConfig()
        val driveSupported = isDriveSupportedOverride ?: BuildConfig.ENABLE_DRIVE_SYNC
        return BackupSettingsUiState(
            safFolder = saf,
            lastVerifiedLabel = formatSafMetadata(saf),
            isDriveSupportedInFlavor = driveSupported,
            driveStatus = if (driveSupported) drive else drive.copy(enabled = false),
            driveBannerAlert = if (driveSupported) {
                DriveOAuthTokenTracker.evaluateAlert(drive, now)
            } else {
                null
            },
            printableRecoveryKey = "",
            scheduleConfig = schedule,
        )
    }

    private fun loadCredentialsAsync() {
        viewModelScope.launch {
            try {
                val (recoveryKey, wasRecovered) = withContext(effectiveIoDispatcher) {
                    val key = configRepository.getPrintableRecoveryKey()
                    val recovered = configRepository.consumeCredentialRecoveryNotice()
                    key to recovered
                }
                _uiState.update { current ->
                    current.copy(
                        printableRecoveryKey = if (wasRecovered) recoveryKey else current.printableRecoveryKey,
                        credentialRecoveryNotice = if (wasRecovered) {
                            CREDENTIAL_RECOVERY_NOTICE_TEXT
                        } else {
                            current.credentialRecoveryNotice
                        },
                    )
                }
            } catch (e: Exception) {
                _uiState.update { current ->
                    current.copy(
                        credentialRecoveryNotice = CREDENTIAL_RECOVERY_NOTICE_TEXT,
                        statusMessage = e.message ?: "Local backup credentials could not be loaded",
                    )
                }
            }
        }
    }

    fun onDismissCredentialRecoveryNotice() {
        _uiState.update { it.copy(credentialRecoveryNotice = null) }
    }

    fun refreshState() {
        val now = clockEpochMs()
        val saf = configRepository.getSafFolderConfig()
        val drive = configRepository.getDriveSyncStatus()
        val schedule = configRepository.getScheduleConfig()
        _uiState.update { current ->
            current.copy(
                safFolder = saf,
                lastVerifiedLabel = formatSafMetadata(saf),
                driveStatus = if (current.isDriveSupportedInFlavor) drive else drive.copy(enabled = false),
                driveBannerAlert = if (current.isDriveSupportedInFlavor) {
                    DriveOAuthTokenTracker.evaluateAlert(drive, now)
                } else {
                    null
                },
                scheduleConfig = schedule,
            )
        }
    }

    fun onSafFolderPersisted(config: SafFolderConfig) {
        configRepository.updateSafFolderConfig(config)
        onScheduleUpdated(configRepository.getScheduleConfig())
        refreshState()
    }

    fun onTriggerBackupNow() {
        if (_uiState.value.isBackingUp) return
        _uiState.update { it.copy(isBackingUp = true, statusMessage = null) }
        viewModelScope.launch {
            try {
                val report = orchestrator.runBackupNow(clockEpochMs())
                refreshState()
                val msgLabel = if (report.messageCount == 1) {
                    "1 message"
                } else {
                    "${report.messageCount} messages"
                }
                _uiState.update {
                    it.copy(
                        isBackingUp = false,
                        statusMessage = "Encrypted .psmsbak backup verified ($msgLabel)",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                refreshState()
                _uiState.update {
                    it.copy(
                        isBackingUp = false,
                        statusMessage = e.message
                            ?: "SMS read permission (READ_SMS) is required to back up messages",
                    )
                }
            } catch (e: Exception) {
                refreshState()
                _uiState.update {
                    it.copy(
                        isBackingUp = false,
                        statusMessage = e.message ?: "Primary SAF backup failed",
                    )
                }
            }
        }
    }

    fun onToggleDriveSync(enabled: Boolean) {
        if (!_uiState.value.isDriveSupportedInFlavor) return
        if (!enabled) {
            val current = configRepository.getDriveSyncStatus()
            configRepository.updateDriveSyncStatus(current.copy(enabled = false))
            _uiState.update {
                it.copy(
                    isAuthorizingDrive = false,
                    pendingDriveOAuthIntentSender = null,
                )
            }
            refreshState()
            return
        }
        startDriveOAuthFlow()
    }

    /**
     * Requirement 4: Selecting `drive.appdata` displays a keystore lock-in warning dialog
     * and requires explicit confirmation before activation.
     */
    fun onRequestDriveScopeMode(requestedMode: DriveSyncScopeMode) {
        if (!_uiState.value.isDriveSupportedInFlavor) return
        if (requestedMode == DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN &&
            _uiState.value.driveStatus.scopeMode != DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN
        ) {
            _uiState.update { it.copy(showAppDataKeystoreWarningDialog = true) }
            return
        }
        applyDriveScopeMode(requestedMode)
    }

    fun onConfirmAppDataKeystoreLockIn() {
        _uiState.update { it.copy(showAppDataKeystoreWarningDialog = false) }
        applyDriveScopeMode(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN)
    }

    fun onDismissAppDataKeystoreWarning() {
        _uiState.update { it.copy(showAppDataKeystoreWarningDialog = false) }
    }

    private fun applyDriveScopeMode(mode: DriveSyncScopeMode) {
        val updated = configRepository.getDriveSyncStatus().copy(scopeMode = mode)
        configRepository.updateDriveSyncStatus(updated)
        refreshState()
    }

    fun onReconnectDriveOAuth() {
        if (!_uiState.value.isDriveSupportedInFlavor) return
        startDriveOAuthFlow()
    }

    private fun startDriveOAuthFlow() {
        if (_uiState.value.isAuthorizingDrive) return
        val scopeMode = configRepository.getDriveSyncStatus().scopeMode
        _uiState.update {
            it.copy(
                isAuthorizingDrive = true,
                pendingDriveOAuthIntentSender = null,
                statusMessage = null,
            )
        }
        viewModelScope.launch {
            val result = try {
                driveOAuthAuthenticator.authorize(scopeMode)
            } catch (e: Exception) {
                DriveOAuthResult.Failed(
                    errorType = DriveOAuthErrorType.INVALID_GRANT,
                    message = e.message ?: "Google Drive sign-in failed",
                )
            }
            handleDriveOAuthResult(result)
        }
    }

    fun onDriveOAuthResolutionLaunched() {
        _uiState.update { it.copy(pendingDriveOAuthIntentSender = null) }
    }

    fun onDriveOAuthResolutionResult(resultCode: Int, data: Intent?) {
        viewModelScope.launch {
            val result = try {
                driveOAuthAuthenticator.handleResolutionResult(resultCode, data)
            } catch (e: Exception) {
                DriveOAuthResult.Failed(
                    errorType = DriveOAuthErrorType.INVALID_GRANT,
                    message = e.message ?: "Google Drive sign-in failed",
                )
            }
            handleDriveOAuthResult(result)
        }
    }

    private suspend fun handleDriveOAuthResult(result: DriveOAuthResult) {
        when (result) {
            is DriveOAuthResult.Authorized -> {
                val now = clockEpochMs()
                withContext(effectiveIoDispatcher) {
                    configRepository.updateDriveAccessToken(result.accessToken)
                }
                val current = configRepository.getDriveSyncStatus()
                val updated = current.copy(
                    enabled = true,
                    tokenIssuedAtEpochMs = now,
                    lastErrorType = DriveOAuthErrorType.NONE,
                )
                configRepository.updateDriveSyncStatus(updated)
                refreshState()
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = false,
                        pendingDriveOAuthIntentSender = null,
                        statusMessage = "Google Drive connected",
                    )
                }
            }
            is DriveOAuthResult.ResolutionRequired -> {
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = true,
                        pendingDriveOAuthIntentSender = result.intentSender,
                    )
                }
            }
            is DriveOAuthResult.Cancelled -> {
                refreshState()
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = false,
                        pendingDriveOAuthIntentSender = null,
                        statusMessage = result.reason,
                    )
                }
            }
            is DriveOAuthResult.Failed -> {
                val current = configRepository.getDriveSyncStatus()
                if (current.enabled) {
                    configRepository.updateDriveSyncStatus(
                        current.copy(lastErrorType = result.errorType),
                    )
                }
                refreshState()
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = false,
                        pendingDriveOAuthIntentSender = null,
                        statusMessage = result.message,
                    )
                }
            }
        }
    }

    fun onUpdateSchedule(
        frequency: ScheduleFrequency,
        wifiOnlyForDriveMirror: Boolean,
    ) {
        val updated = configRepository.getScheduleConfig().copy(
            frequency = frequency,
            wifiOnlyForDriveMirror = wifiOnlyForDriveMirror,
        )
        configRepository.updateScheduleConfig(updated)
        onScheduleUpdated(updated)
        _uiState.update { it.copy(showScheduleDialog = false) }
        refreshState()
    }

    fun onUpdateRetention(keepLastN: Int) {
        val updated = configRepository.getScheduleConfig().copy(keepLastN = keepLastN)
        configRepository.updateScheduleConfig(updated)
        _uiState.update { it.copy(showRetentionDialog = false) }
        refreshState()
    }

    fun onOpenScheduleDialog(show: Boolean) {
        _uiState.update { it.copy(showScheduleDialog = show) }
    }

    fun onOpenRetentionDialog(show: Boolean) {
        _uiState.update { it.copy(showRetentionDialog = show) }
    }

    fun onRecoveryKeyAuthenticated() {
        val key = configRepository.getPrintableRecoveryKey()
        _uiState.update {
            it.copy(
                printableRecoveryKey = key,
                showRecoveryKeyDialog = true,
            )
        }
    }

    fun onDismissRecoveryKeyDialog() {
        _uiState.update {
            it.copy(
                showRecoveryKeyDialog = false,
                printableRecoveryKey = "",
            )
        }
    }

    fun onRestoreArchiveUriSelected(
        uriString: String,
        displayName: String? = null,
    ) {
        val resolvedName = displayName?.takeIf { it.isNotBlank() }
            ?: uriString.substringAfterLast('/').substringAfterLast("%2F").takeIf { it.isNotBlank() }
            ?: "archive.psmsbak"
        _uiState.update {
            it.copy(
                pendingRestoreUnlock = PendingRestoreUnlock(
                    archiveUriString = uriString,
                    archiveBytes = null,
                    displayName = resolvedName,
                    errorMessage = null,
                ),
                statusMessage = null,
            )
        }
    }

    fun onRestoreArchiveBytesSelected(
        archiveBytes: ByteArray,
        displayName: String = "archive.psmsbak",
    ) {
        _uiState.update {
            it.copy(
                pendingRestoreUnlock = PendingRestoreUnlock(
                    archiveUriString = null,
                    archiveBytes = archiveBytes,
                    displayName = displayName,
                    errorMessage = null,
                ),
                statusMessage = null,
            )
        }
    }

    fun onDismissRestoreUnlockDialog() {
        if (_uiState.value.isRestoring) return
        _uiState.update { it.copy(pendingRestoreUnlock = null) }
    }

    fun onUnlockAndRestore(credential: BackupUnlockCredential) {
        val pendingUnlock = _uiState.value.pendingRestoreUnlock
        if (pendingUnlock == null || _uiState.value.isRestoring) {
            zeroizeCredential(credential)
            return
        }

        val isEmpty = when (credential) {
            is BackupUnlockCredential.Passphrase -> credential.value.isEmpty()
            is BackupUnlockCredential.RecoveryKey -> credential.formattedKey.isBlank()
        }
        if (isEmpty) {
            zeroizeCredential(credential)
            _uiState.update {
                it.copy(
                    pendingRestoreUnlock = pendingUnlock.copy(
                        errorMessage = "Enter a passphrase or recovery key to unlock this archive",
                    ),
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                isRestoring = true,
                pendingRestoreUnlock = pendingUnlock.copy(errorMessage = null),
                statusMessage = null,
            )
        }

        val archiveSource = when {
            pendingUnlock.archiveUriString != null -> RestoreArchiveSource.DocumentUri(pendingUnlock.archiveUriString)
            pendingUnlock.archiveBytes != null -> RestoreArchiveSource.InMemoryBytes(pendingUnlock.archiveBytes)
            else -> null
        }

        viewModelScope.launch {
            var keepCredentialForConflict = false
            try {
                val resolvedSource = archiveSource ?: throw IOException("No archive source available")
                val outcome = withContext(effectiveIoDispatcher) {
                    restoreManager.restoreFromArchiveStream(
                        openArchiveStream = { openArchiveStream(resolvedSource) },
                        credential = credential,
                        conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                        stagingDirectory = restoreStagingDirectoryProvider.getStagingDirectory(),
                    )
                }

                when (outcome) {
                    is RestoreOutcome.Completed -> {
                        _uiState.update {
                            it.copy(
                                isRestoring = false,
                                pendingRestoreUnlock = null,
                                pendingRestoreConfirmation = null,
                                lastRestoreSummary = outcome.summary,
                                statusMessage = "Restored ${outcome.summary.messagesInserted} messages (${outcome.summary.duplicatesSkipped} duplicates skipped)",
                            )
                        }
                    }
                    is RestoreOutcome.ConfirmationRequired -> {
                        keepCredentialForConflict = true
                        _uiState.update {
                            it.copy(
                                isRestoring = false,
                                pendingRestoreUnlock = null,
                                pendingRestoreConfirmation = PendingRestoreConfirmation(
                                    archiveSource = resolvedSource,
                                    verifiedPayloadSha256 = outcome.verifiedPayloadSha256,
                                    conflictingMessageCount = outcome.conflictingMessageCount,
                                    totalArchiveMessages = outcome.totalArchiveMessages,
                                    credential = credential,
                                ),
                            )
                        }
                    }
                    is RestoreOutcome.RoleRequired -> {
                        _uiState.update {
                            it.copy(
                                isRestoring = false,
                                pendingRestoreUnlock = null,
                                pendingRestoreConfirmation = null,
                                statusMessage = outcome.reason,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "Archive verification failed"
                _uiState.update {
                    it.copy(
                        isRestoring = false,
                        pendingRestoreUnlock = pendingUnlock.copy(errorMessage = message),
                        statusMessage = message,
                    )
                }
            } finally {
                if (!keepCredentialForConflict) {
                    zeroizeCredential(credential)
                }
            }
        }
    }

    fun onResolveRestoreConflict(overwriteExisting: Boolean) {
        val pending = _uiState.value.pendingRestoreConfirmation ?: return
        if (_uiState.value.isRestoring) return
        val policy = if (overwriteExisting) {
            ConflictResolutionPolicy.OVERWRITE_CONFIRMED
        } else {
            ConflictResolutionPolicy.KEEP_EXISTING
        }
        _uiState.update {
            it.copy(
                pendingRestoreConfirmation = null,
                isRestoring = true,
                statusMessage = null,
            )
        }

        viewModelScope.launch {
            var keepCredentialForConflict = false
            try {
                val outcome = withContext(effectiveIoDispatcher) {
                    restoreManager.restoreFromArchiveStream(
                        openArchiveStream = { openArchiveStream(pending.archiveSource) },
                        credential = pending.credential,
                        conflictPolicy = policy,
                        stagingDirectory = restoreStagingDirectoryProvider.getStagingDirectory(),
                        expectedPlaintextSha256Hex = pending.verifiedPayloadSha256,
                    )
                }
                when (outcome) {
                    is RestoreOutcome.Completed -> {
                        _uiState.update {
                            it.copy(
                                isRestoring = false,
                                pendingRestoreConfirmation = null,
                                lastRestoreSummary = outcome.summary,
                                statusMessage = "Restored ${outcome.summary.messagesInserted} messages (${outcome.summary.duplicatesSkipped} duplicates skipped)",
                            )
                        }
                    }
                    is RestoreOutcome.RoleRequired -> {
                        _uiState.update {
                            it.copy(
                                isRestoring = false,
                                pendingRestoreConfirmation = null,
                                statusMessage = outcome.reason,
                            )
                        }
                    }
                    is RestoreOutcome.ConfirmationRequired -> {
                        keepCredentialForConflict = true
                        _uiState.update {
                            it.copy(
                                isRestoring = false,
                                pendingRestoreConfirmation = PendingRestoreConfirmation(
                                    archiveSource = pending.archiveSource,
                                    verifiedPayloadSha256 = outcome.verifiedPayloadSha256,
                                    conflictingMessageCount = outcome.conflictingMessageCount,
                                    totalArchiveMessages = outcome.totalArchiveMessages,
                                    credential = pending.credential,
                                ),
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isRestoring = false,
                        statusMessage = e.message ?: "Restore failed",
                    )
                }
            } finally {
                if (!keepCredentialForConflict) {
                    zeroizeCredential(pending.credential)
                }
            }
        }
    }

    private fun openArchiveStream(source: RestoreArchiveSource): InputStream = when (source) {
        is RestoreArchiveSource.DocumentUri -> {
            archiveStreamOpener?.openInputStream(source.uriString)
                ?: archiveReader?.let { ByteArrayInputStream(it.readBytes(source.uriString)) }
                ?: throw IOException("Backup archive stream opener is not configured")
        }
        is RestoreArchiveSource.InMemoryBytes -> ByteArrayInputStream(source.bytes)
    }

    fun onCancelPendingRestore() {
        val pending = _uiState.value.pendingRestoreConfirmation
        zeroizeCredential(pending?.credential)
        _uiState.update { it.copy(pendingRestoreConfirmation = null) }
    }

    override fun onCleared() {
        zeroizeCredential(_uiState.value.pendingRestoreConfirmation?.credential)
        super.onCleared()
    }

    private fun zeroizeCredential(credential: BackupUnlockCredential?) {
        if (credential is BackupUnlockCredential.Passphrase) {
            SecretMemory.zeroize(credential.value)
        }
    }

    private fun formatSafMetadata(saf: SafFolderConfig?): String {
        if (saf == null) {
            return "Select a folder via SAF (Local, Syncthing, Nextcloud, or Drive)"
        }
        if (!saf.hasPersistedReadWritePermission) {
            return "Folder access expired · Tap Change folder to re-authorize"
        }
        val sizeBytes = saf.lastArchiveSizeBytes
        if (saf.lastVerifiedEpochMs == null || sizeBytes == null) {
            return "Ready · Encrypted .psmsbak archives rotate automatically"
        }
        val sizeMb = sizeBytes.toDouble() / (1024.0 * 1024.0)
        val formattedSize = if (sizeMb >= 0.1) {
            String.format(Locale.US, "%.1f MB", sizeMb)
        } else {
            String.format(Locale.US, "%.1f KB", sizeBytes.toDouble() / 1024.0)
        }
        return "Last verified · $formattedSize (.psmsbak)"
    }

    companion object {
        const val CREDENTIAL_RECOVERY_NOTICE_TEXT =
            "Local encryption credentials were reset after a Keystore or storage error. " +
                "Save your new printable recovery key and reconnect Google Drive if cloud mirroring is enabled."
    }
}
