package com.mysmsapp.privatesms.feature.backup.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.HybridBackupKeyCodec
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import com.mysmsapp.privatesms.feature.backup.di.BackupScheduleApplier
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class BackupSettingsViewModel(
    private val configRepository: BackupConfigRepository,
    private val orchestrator: BackupOrchestrator,
    private val restoreManager: BackupRestoreManager,
    private val safStorage: SafBackupStorage? = null,
    private val onScheduleUpdated: (BackupScheduleConfig) -> Unit = {},
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val isDriveSupportedOverride: Boolean? = null,
    private val kdfSpec: KdfSpec = KdfSpec(),
) : ViewModel() {

    @Inject
    constructor(
        configRepository: BackupConfigRepository,
        orchestrator: BackupOrchestrator,
        restoreManager: BackupRestoreManager,
        safStorage: SafBackupStorage,
        scheduleApplier: BackupScheduleApplier,
    ) : this(
        configRepository = configRepository,
        orchestrator = orchestrator,
        restoreManager = restoreManager,
        safStorage = safStorage,
        onScheduleUpdated = scheduleApplier::apply,
    )

    // Held transiently in memory only while awaiting conflict-resolution confirmation; zeroized immediately after.
    private var pendingConflictPassphraseChars: CharArray? = null
    private var pendingConflictRecoveryKey: String? = null

    private val _uiState = MutableStateFlow(buildInitialState())
    val uiState: StateFlow<BackupSettingsUiState> = _uiState.asStateFlow()

    private fun buildInitialState(): BackupSettingsUiState {
        val now = clockEpochMs()
        val saf = configRepository.getSafFolderConfig()
        val drive = configRepository.getDriveSyncStatus()
        val schedule = configRepository.getScheduleConfig()
        val driveSupported = isDriveSupportedOverride ?: BuildConfig.ENABLE_DRIVE_SYNC
        return BackupSettingsUiState(
            safFolder = saf,
            isEncryptionConfigured = configRepository.isHybridEncryptionConfigured(),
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

    fun refreshState() {
        val now = clockEpochMs()
        val saf = configRepository.getSafFolderConfig()
        val drive = configRepository.getDriveSyncStatus()
        val schedule = configRepository.getScheduleConfig()
        _uiState.update { current ->
            current.copy(
                safFolder = saf,
                isEncryptionConfigured = configRepository.isHybridEncryptionConfigured(),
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

    fun onOpenPassphraseSetupDialog(show: Boolean) {
        _uiState.update { it.copy(showPassphraseSetupDialog = show) }
    }

    /**
     * Generates a Tink hybrid public/private key pair, stores only the public keyset and
     * passphrase/recovery-wrapped private key bundle in `noBackupFilesDir`, zeroizes
     * [passphrase] immediately via [SecretMemory.zeroize], and surfaces the printable recovery
     * key once for the user to record.
     */
    fun onConfigureBackupPassphrase(passphrase: CharArray) {
        try {
            if (passphrase.isEmpty()) {
                _uiState.update { it.copy(statusMessage = "Backup passphrase must not be empty") }
                return
            }
            val setupResult = HybridBackupKeyCodec.generateAndWrapKeyPair(
                passphrase = passphrase,
                kdfSpec = kdfSpec,
                zeroizePassphrase = true,
            )
            configRepository.saveHybridBackupKeys(
                publicKeysetBytes = setupResult.publicKeysetBytes,
                wrappedBundle = setupResult.wrappedPrivateKeyBundle,
            )
            _uiState.update {
                it.copy(
                    isEncryptionConfigured = true,
                    showPassphraseSetupDialog = false,
                    showRecoveryKeyDialog = true,
                    printableRecoveryKey = setupResult.printableRecoveryKey,
                    statusMessage = "Hybrid backup encryption configured. Save your printable recovery key now.",
                )
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(statusMessage = e.message ?: "Failed to configure backup encryption")
            }
        } finally {
            SecretMemory.zeroize(passphrase)
        }
    }

    fun onTriggerBackupNow() {
        if (_uiState.value.isBackingUp) return
        if (!configRepository.isHybridEncryptionConfigured()) {
            _uiState.update {
                it.copy(
                    showPassphraseSetupDialog = true,
                    statusMessage = "Set a backup passphrase before creating encrypted backups",
                )
            }
            return
        }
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
                        statusMessage = "Encrypted .psmsbak v2 backup verified ($msgLabel, SHA-256 & structure)",
                    )
                }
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
        val current = configRepository.getDriveSyncStatus()
        val now = clockEpochMs()
        val updated = current.copy(
            enabled = enabled,
            tokenIssuedAtEpochMs = current.tokenIssuedAtEpochMs ?: if (enabled) now else null,
        )
        configRepository.updateDriveSyncStatus(updated)
        refreshState()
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
        val now = clockEpochMs()
        val updated = configRepository.getDriveSyncStatus().copy(
            tokenIssuedAtEpochMs = now,
            lastErrorType = DriveOAuthErrorType.NONE,
        )
        configRepository.updateDriveSyncStatus(updated)
        refreshState()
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

    fun onOpenRecoveryKeyDialog(show: Boolean) {
        _uiState.update { current ->
            current.copy(
                showRecoveryKeyDialog = show,
                // Clear one-time recovery key from UI state as soon as the user closes the dialog.
                printableRecoveryKey = if (show) current.printableRecoveryKey else "",
            )
        }
    }

    /**
     * Initiates interactive restore for [archiveBytes]. If [credential] is null (the normal UI
     * flow), opens the passphrase/recovery-key prompt so no decryption secret is ever read from disk.
     */
    fun onRestoreArchiveSelected(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential? = null,
    ) {
        if (credential == null) {
            _uiState.update {
                it.copy(
                    pendingUnlockAction = PendingUnlockAction.Restore(archiveBytes),
                    statusMessage = null,
                )
            }
            return
        }
        executeRestoreWithCredential(archiveBytes, credential)
    }

    /**
     * Initiates interactive manual decrypt-verification of the latest SAF archive (or caller-supplied
     * [archiveBytes]) by prompting the user for their passphrase or recovery key.
     */
    fun onRequestManualDecryptVerification(archiveBytes: ByteArray? = null) {
        val bytes = archiveBytes ?: run {
            val saf = configRepository.getSafFolderConfig()
            val storage = safStorage
            if (saf == null || storage == null) {
                _uiState.update { it.copy(statusMessage = "No SAF backup folder configured to verify") }
                return
            }
            val latest = storage.listBackups(saf.treeUri).firstOrNull()
            if (latest == null) {
                _uiState.update { it.copy(statusMessage = "No .psmsbak archive found in SAF folder") }
                return
            }
            runCatching { storage.readBackup(saf.treeUri, latest.uriString) }.getOrNull()
        }
        if (bytes == null) {
            _uiState.update { it.copy(statusMessage = "Unable to read latest .psmsbak archive") }
            return
        }
        _uiState.update {
            it.copy(
                pendingUnlockAction = PendingUnlockAction.VerifyArchive(bytes),
                statusMessage = null,
            )
        }
    }

    fun onDismissUnlockDialog() {
        _uiState.update { it.copy(pendingUnlockAction = null) }
    }

    /**
     * Processes interactive passphrase or printable recovery key entry for archive restore or
     * manual decrypt-verification, zeroizing [secretChars] immediately after key derivation.
     */
    fun onSubmitUnlockCredential(
        useRecoveryKey: Boolean,
        secretChars: CharArray,
    ) {
        val action = _uiState.value.pendingUnlockAction
        if (action == null) {
            SecretMemory.zeroize(secretChars)
            return
        }
        try {
            if (secretChars.isEmpty()) {
                _uiState.update {
                    it.copy(statusMessage = "Enter your backup passphrase or recovery key")
                }
                return
            }
            val credential: BackupUnlockCredential = if (useRecoveryKey) {
                BackupUnlockCredential.RecoveryKey(String(secretChars))
            } else {
                BackupUnlockCredential.Passphrase(secretChars)
            }
            _uiState.update { it.copy(pendingUnlockAction = null) }
            when (action) {
                is PendingUnlockAction.Restore -> {
                    executeRestoreWithCredential(action.archiveBytes, credential)
                }
                is PendingUnlockAction.VerifyArchive -> {
                    val verified = PsmsbakArchiveCodec.decryptAndVerify(
                        archiveBytes = action.archiveBytes,
                        credential = credential,
                    )
                    _uiState.update {
                        it.copy(
                            statusMessage = "Decrypt-verified ${verified.payload.messages.size} messages " +
                                "(v${verified.header.formatVersion}, SHA-256 OK)",
                        )
                    }
                }
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    pendingUnlockAction = null,
                    statusMessage = e.message ?: "Archive decryption or verification failed",
                )
            }
        } finally {
            SecretMemory.zeroize(secretChars)
        }
    }

    private fun executeRestoreWithCredential(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential,
    ) {
        try {
            when (
                val outcome = restoreManager.restoreFromArchiveBytes(
                    archiveBytes = archiveBytes,
                    credential = credential,
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                )
            ) {
                is RestoreOutcome.Completed -> {
                    clearPendingConflictCredential()
                    _uiState.update {
                        it.copy(
                            lastRestoreSummary = outcome.summary,
                            pendingRestoreConfirmation = null,
                            statusMessage = "Restored ${outcome.summary.messagesInserted} messages (${outcome.summary.duplicatesSkipped} duplicates skipped)",
                        )
                    }
                }
                is RestoreOutcome.ConfirmationRequired -> {
                    savePendingConflictCredential(credential)
                    _uiState.update {
                        it.copy(
                            pendingRestoreConfirmation = PendingRestoreConfirmation(
                                archiveBytes = archiveBytes,
                                conflictingMessageCount = outcome.conflictingMessageCount,
                                totalArchiveMessages = outcome.totalArchiveMessages,
                            ),
                        )
                    }
                }
                is RestoreOutcome.RoleRequired -> {
                    clearPendingConflictCredential()
                    _uiState.update {
                        it.copy(
                            pendingRestoreConfirmation = null,
                            statusMessage = outcome.reason,
                        )
                    }
                }
            }
        } catch (e: Exception) {
            clearPendingConflictCredential()
            _uiState.update {
                it.copy(statusMessage = e.message ?: "Archive verification failed")
            }
        }
    }

    fun onResolveRestoreConflict(overwriteExisting: Boolean) {
        val pending = _uiState.value.pendingRestoreConfirmation ?: return
        val credential = buildPendingConflictCredential() ?: run {
            _uiState.update {
                it.copy(
                    pendingRestoreConfirmation = null,
                    pendingUnlockAction = PendingUnlockAction.Restore(pending.archiveBytes),
                    statusMessage = "Re-enter your passphrase or recovery key to finish restore",
                )
            }
            return
        }
        val policy = if (overwriteExisting) {
            ConflictResolutionPolicy.OVERWRITE_CONFIRMED
        } else {
            ConflictResolutionPolicy.KEEP_EXISTING
        }
        try {
            when (
                val outcome = restoreManager.restoreFromArchiveBytes(
                    archiveBytes = pending.archiveBytes,
                    credential = credential,
                    conflictPolicy = policy,
                )
            ) {
                is RestoreOutcome.Completed -> {
                    _uiState.update {
                        it.copy(
                            pendingRestoreConfirmation = null,
                            lastRestoreSummary = outcome.summary,
                            statusMessage = "Restored ${outcome.summary.messagesInserted} messages (${outcome.summary.duplicatesSkipped} duplicates skipped)",
                        )
                    }
                }
                is RestoreOutcome.RoleRequired -> {
                    _uiState.update {
                        it.copy(
                            pendingRestoreConfirmation = null,
                            statusMessage = outcome.reason,
                        )
                    }
                }
                is RestoreOutcome.ConfirmationRequired -> {
                    _uiState.update {
                        it.copy(
                            pendingRestoreConfirmation = PendingRestoreConfirmation(
                                archiveBytes = pending.archiveBytes,
                                conflictingMessageCount = outcome.conflictingMessageCount,
                                totalArchiveMessages = outcome.totalArchiveMessages,
                            ),
                        )
                    }
                }
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    pendingRestoreConfirmation = null,
                    statusMessage = e.message ?: "Archive restore failed",
                )
            }
        } finally {
            clearPendingConflictCredential()
        }
    }

    fun onCancelPendingRestore() {
        clearPendingConflictCredential()
        _uiState.update { it.copy(pendingRestoreConfirmation = null) }
    }

    override fun onCleared() {
        clearPendingConflictCredential()
        super.onCleared()
    }

    private fun savePendingConflictCredential(credential: BackupUnlockCredential) {
        clearPendingConflictCredential()
        when (credential) {
            is BackupUnlockCredential.Passphrase -> {
                pendingConflictPassphraseChars = credential.value.copyOf()
            }
            is BackupUnlockCredential.RecoveryKey -> {
                pendingConflictRecoveryKey = credential.formattedKey
            }
        }
    }

    private fun buildPendingConflictCredential(): BackupUnlockCredential? {
        pendingConflictPassphraseChars?.let { return BackupUnlockCredential.Passphrase(it) }
        pendingConflictRecoveryKey?.let { return BackupUnlockCredential.RecoveryKey(it) }
        return null
    }

    private fun clearPendingConflictCredential() {
        SecretMemory.zeroize(pendingConflictPassphraseChars)
        pendingConflictPassphraseChars = null
        pendingConflictRecoveryKey = null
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
}
