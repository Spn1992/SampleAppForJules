package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.BackupPassphraseRequiredException
import com.mysmsapp.privatesms.core.security.BackupPassphraseSession
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.BiometricUnlockResult
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun interface BackupScheduleApplier {
    fun apply(schedule: BackupScheduleConfig)
}

@HiltViewModel
class BackupSettingsViewModel(
    private val configRepository: BackupConfigRepository,
    private val orchestrator: BackupOrchestrator,
    private val restoreManager: BackupRestoreManager,
    private val passphraseSession: BackupPassphraseSession = BackupPassphraseSession(),
    private val onScheduleUpdated: (BackupScheduleConfig) -> Unit = {},
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val isDriveSupportedOverride: Boolean? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    @Inject
    constructor(
        configRepository: BackupConfigRepository,
        orchestrator: BackupOrchestrator,
        restoreManager: BackupRestoreManager,
        passphraseSession: BackupPassphraseSession,
        scheduleApplier: BackupScheduleApplier,
    ) : this(
        configRepository = configRepository,
        orchestrator = orchestrator,
        restoreManager = restoreManager,
        passphraseSession = passphraseSession,
        onScheduleUpdated = { schedule: BackupScheduleConfig -> scheduleApplier.apply(schedule) },
        clockEpochMs = { System.currentTimeMillis() },
        isDriveSupportedOverride = null,
        ioDispatcher = Dispatchers.IO,
    )

    private var pendingRestorePassphrase: CharArray? = null
    private var pendingRestoreRecoveryKey: String? = null

    private val _uiState = MutableStateFlow(buildInitialState())
    val uiState: StateFlow<BackupSettingsUiState> = _uiState.asStateFlow()

    private fun buildInitialState(): BackupSettingsUiState {
        val now = clockEpochMs()
        val saf = configRepository.getSafFolderConfig()
        val drive = configRepository.getDriveSyncStatus()
        val schedule = configRepository.getScheduleConfig()
        val driveSupported = isDriveSupportedOverride ?: BuildConfig.ENABLE_DRIVE_SYNC
        val sessionSnapshot = passphraseSession.sessionState.value
        val unlocked = passphraseSession.isUnlocked()
        return BackupSettingsUiState(
            safFolder = saf,
            lastVerifiedLabel = formatSafMetadata(saf),
            isSessionUnlocked = unlocked,
            isBiometricSlotEnabled = sessionSnapshot.hasBiometricSlot,
            biometricFallbackNotice = if (sessionSnapshot.biometricInvalidated) {
                BIOMETRIC_INVALIDATED_MESSAGE
            } else {
                null
            },
            isDriveSupportedInFlavor = driveSupported,
            driveStatus = if (driveSupported) drive else drive.copy(enabled = false),
            driveBannerAlert = if (driveSupported) {
                DriveOAuthTokenTracker.evaluateAlert(drive, now)
            } else {
                null
            },
            printableRecoveryKey = configRepository.getPrintableRecoveryKey().orEmpty(),
            scheduleConfig = schedule,
        )
    }

    fun refreshState() {
        val now = clockEpochMs()
        val saf = configRepository.getSafFolderConfig()
        val drive = configRepository.getDriveSyncStatus()
        val schedule = configRepository.getScheduleConfig()
        val sessionSnapshot = passphraseSession.sessionState.value
        val unlocked = passphraseSession.isUnlocked()
        _uiState.update { current ->
            current.copy(
                safFolder = saf,
                lastVerifiedLabel = formatSafMetadata(saf),
                isSessionUnlocked = unlocked,
                isBiometricSlotEnabled = sessionSnapshot.hasBiometricSlot,
                biometricFallbackNotice = if (sessionSnapshot.biometricInvalidated) {
                    BIOMETRIC_INVALIDATED_MESSAGE
                } else {
                    current.biometricFallbackNotice
                },
                driveStatus = if (current.isDriveSupportedInFlavor) drive else drive.copy(enabled = false),
                driveBannerAlert = if (current.isDriveSupportedInFlavor) {
                    DriveOAuthTokenTracker.evaluateAlert(drive, now)
                } else {
                    null
                },
                printableRecoveryKey = configRepository.getPrintableRecoveryKey().orEmpty(),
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
        if (!passphraseSession.isUnlocked()) {
            val sessionSnapshot = passphraseSession.sessionState.value
            _uiState.update {
                it.copy(
                    passphrasePrompt = PassphrasePromptState(
                        purpose = PassphrasePromptPurpose.MANUAL_BACKUP,
                        allowRecoveryKey = false,
                        canUseBiometric = sessionSnapshot.hasBiometricSlot,
                    ),
                    statusMessage = null,
                )
            }
            return
        }
        executeBackupNow()
    }

    fun onSubmitPassphrasePrompt(
        secretChars: CharArray,
        useRecoveryKey: Boolean = false,
        enableBiometricSessionSlot: Boolean = false,
    ) {
        val prompt = _uiState.value.passphrasePrompt ?: run {
            SecretMemory.zeroize(secretChars)
            return
        }
        val trimmed = String(secretChars).trim().toCharArray()
        SecretMemory.zeroize(secretChars)
        if (trimmed.isEmpty()) {
            SecretMemory.zeroize(trimmed)
            _uiState.update {
                it.copy(
                    passphrasePrompt = prompt.copy(
                        errorMessage = if (useRecoveryKey) {
                            "Enter your printable recovery key"
                        } else {
                            "Enter your backup passphrase"
                        },
                    ),
                )
            }
            return
        }

        when (prompt.purpose) {
            PassphrasePromptPurpose.MANUAL_BACKUP,
            PassphrasePromptPurpose.UNLOCK_SESSION,
            -> {
                try {
                    passphraseSession.unlockWithPassphrase(trimmed)
                    if (enableBiometricSessionSlot) {
                        val wrapped = passphraseSession.enableBiometricSlot(trimmed)
                        if (!wrapped) {
                            _uiState.update {
                                it.copy(biometricFallbackNotice = BIOMETRIC_INVALIDATED_MESSAGE)
                            }
                        }
                    }
                    _uiState.update { it.copy(passphrasePrompt = null, biometricFallbackNotice = null) }
                    refreshState()
                    if (prompt.purpose == PassphrasePromptPurpose.MANUAL_BACKUP) {
                        executeBackupNow()
                    }
                } finally {
                    SecretMemory.zeroize(trimmed)
                }
            }

            PassphrasePromptPurpose.RESTORE_ARCHIVE -> {
                val archiveBytes = prompt.pendingArchiveBytes
                if (archiveBytes == null) {
                    SecretMemory.zeroize(trimmed)
                    _uiState.update { it.copy(passphrasePrompt = null) }
                    return
                }
                val credential = if (useRecoveryKey) {
                    val formatted = String(trimmed)
                    SecretMemory.zeroize(trimmed)
                    BackupUnlockCredential.RecoveryKey(formatted)
                } else {
                    BackupUnlockCredential.Passphrase(trimmed)
                }
                executeRestore(archiveBytes = archiveBytes, credential = credential, closePromptOnSuccess = true)
            }
        }
    }

    fun onRequestBiometricUnlock() {
        val prompt = _uiState.value.passphrasePrompt
        when (val result = passphraseSession.unlockWithBiometric()) {
            is BiometricUnlockResult.Unlocked -> {
                _uiState.update {
                    it.copy(
                        passphrasePrompt = null,
                        biometricFallbackNotice = null,
                    )
                }
                refreshState()
                if (prompt?.purpose == PassphrasePromptPurpose.MANUAL_BACKUP) {
                    executeBackupNow()
                }
            }
            BiometricUnlockResult.InvalidatedFallbackRequired -> {
                refreshState()
                _uiState.update { current ->
                    current.copy(
                        biometricFallbackNotice = BIOMETRIC_INVALIDATED_MESSAGE,
                        passphrasePrompt = current.passphrasePrompt?.copy(
                            canUseBiometric = false,
                            errorMessage = BIOMETRIC_INVALIDATED_MESSAGE,
                        ),
                    )
                }
            }
            BiometricUnlockResult.Unavailable -> {
                _uiState.update { current ->
                    current.copy(
                        passphrasePrompt = current.passphrasePrompt?.copy(
                            canUseBiometric = false,
                            errorMessage = "Biometric unlock is unavailable. Enter your backup passphrase.",
                        ),
                    )
                }
            }
            is BiometricUnlockResult.Failed -> {
                _uiState.update { current ->
                    current.copy(
                        passphrasePrompt = current.passphrasePrompt?.copy(
                            errorMessage = result.reason,
                        ),
                    )
                }
            }
        }
    }

    fun onDismissPassphrasePrompt() {
        _uiState.update { it.copy(passphrasePrompt = null) }
    }

    fun onLeaveBackupScreen() {
        clearPendingRestoreCredential()
        passphraseSession.clear()
        _uiState.update {
            it.copy(
                isSessionUnlocked = false,
                passphrasePrompt = null,
                pendingRestoreConfirmation = null,
                printableRecoveryKey = "",
            )
        }
    }

    private fun executeBackupNow() {
        _uiState.update { it.copy(isBackingUp = true, statusMessage = null) }
        viewModelScope.launch {
            try {
                val report = withContext(ioDispatcher) {
                    orchestrator.runBackupNow(clockEpochMs())
                }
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
            } catch (e: SecurityException) {
                refreshState()
                _uiState.update {
                    it.copy(
                        isBackingUp = false,
                        statusMessage = e.message
                            ?: "SMS read permission (READ_SMS) is required to back up messages",
                    )
                }
            } catch (_: BackupPassphraseRequiredException) {
                refreshState()
                val sessionSnapshot = passphraseSession.sessionState.value
                _uiState.update {
                    it.copy(
                        isBackingUp = false,
                        passphrasePrompt = PassphrasePromptState(
                            purpose = PassphrasePromptPurpose.MANUAL_BACKUP,
                            allowRecoveryKey = false,
                            canUseBiometric = sessionSnapshot.hasBiometricSlot,
                        ),
                        statusMessage = "Unlock your backup passphrase to continue",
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
        if (show && !passphraseSession.isUnlocked() && _uiState.value.printableRecoveryKey.isBlank()) {
            val sessionSnapshot = passphraseSession.sessionState.value
            _uiState.update {
                it.copy(
                    passphrasePrompt = PassphrasePromptState(
                        purpose = PassphrasePromptPurpose.UNLOCK_SESSION,
                        allowRecoveryKey = false,
                        canUseBiometric = sessionSnapshot.hasBiometricSlot,
                    ),
                )
            }
            return
        }
        _uiState.update { it.copy(showRecoveryKeyDialog = show) }
    }

    fun onRestoreArchiveSelected(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential? = null,
    ) {
        if (credential == null) {
            _uiState.update {
                it.copy(
                    passphrasePrompt = PassphrasePromptState(
                        purpose = PassphrasePromptPurpose.RESTORE_ARCHIVE,
                        allowRecoveryKey = true,
                        canUseBiometric = false,
                        pendingArchiveBytes = archiveBytes,
                    ),
                )
            }
            return
        }
        executeRestore(archiveBytes = archiveBytes, credential = credential, closePromptOnSuccess = false)
    }

    private fun executeRestore(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential,
        closePromptOnSuccess: Boolean,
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
                    clearPendingRestoreCredential()
                    if (credential is BackupUnlockCredential.Passphrase) {
                        SecretMemory.zeroize(credential.value)
                    }
                    _uiState.update {
                        it.copy(
                            passphrasePrompt = if (closePromptOnSuccess) null else it.passphrasePrompt,
                            lastRestoreSummary = outcome.summary,
                            pendingRestoreConfirmation = null,
                            statusMessage = "Restored ${outcome.summary.messagesInserted} messages (${outcome.summary.duplicatesSkipped} duplicates skipped)",
                        )
                    }
                }
                is RestoreOutcome.ConfirmationRequired -> {
                    storePendingRestoreCredential(credential)
                    if (credential is BackupUnlockCredential.Passphrase) {
                        SecretMemory.zeroize(credential.value)
                    }
                    _uiState.update {
                        it.copy(
                            passphrasePrompt = if (closePromptOnSuccess) null else it.passphrasePrompt,
                            pendingRestoreConfirmation = PendingRestoreConfirmation(
                                archiveBytes = archiveBytes,
                                conflictingMessageCount = outcome.conflictingMessageCount,
                                totalArchiveMessages = outcome.totalArchiveMessages,
                            ),
                        )
                    }
                }
                is RestoreOutcome.RoleRequired -> {
                    clearPendingRestoreCredential()
                    if (credential is BackupUnlockCredential.Passphrase) {
                        SecretMemory.zeroize(credential.value)
                    }
                    _uiState.update {
                        it.copy(
                            passphrasePrompt = if (closePromptOnSuccess) null else it.passphrasePrompt,
                            pendingRestoreConfirmation = null,
                            statusMessage = outcome.reason,
                        )
                    }
                }
            }
        } catch (e: Exception) {
            if (credential is BackupUnlockCredential.Passphrase) {
                SecretMemory.zeroize(credential.value)
            }
            val message = e.message ?: "Archive verification failed"
            _uiState.update { current ->
                current.copy(
                    passphrasePrompt = current.passphrasePrompt?.copy(errorMessage = message),
                    statusMessage = message,
                )
            }
        }
    }

    fun onResolveRestoreConflict(overwriteExisting: Boolean) {
        val pending = _uiState.value.pendingRestoreConfirmation ?: return
        val credential = buildPendingRestoreCredential() ?: run {
            _uiState.update {
                it.copy(
                    pendingRestoreConfirmation = null,
                    passphrasePrompt = PassphrasePromptState(
                        purpose = PassphrasePromptPurpose.RESTORE_ARCHIVE,
                        allowRecoveryKey = true,
                        canUseBiometric = false,
                        pendingArchiveBytes = pending.archiveBytes,
                    ),
                )
            }
            return
        }
        val policy = if (overwriteExisting) {
            ConflictResolutionPolicy.OVERWRITE_CONFIRMED
        } else {
            ConflictResolutionPolicy.KEEP_EXISTING
        }
        var keepPendingCredential = false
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
                    keepPendingCredential = true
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
            if (credential is BackupUnlockCredential.Passphrase) {
                SecretMemory.zeroize(credential.value)
            }
            if (!keepPendingCredential) {
                clearPendingRestoreCredential()
            }
        }
    }

    fun onCancelPendingRestore() {
        clearPendingRestoreCredential()
        _uiState.update { it.copy(pendingRestoreConfirmation = null) }
    }

    override fun onCleared() {
        clearPendingRestoreCredential()
        passphraseSession.clear()
        super.onCleared()
    }

    private fun storePendingRestoreCredential(credential: BackupUnlockCredential) {
        clearPendingRestoreCredential()
        when (credential) {
            is BackupUnlockCredential.Passphrase -> {
                pendingRestorePassphrase = credential.value.copyOf()
            }
            is BackupUnlockCredential.RecoveryKey -> {
                pendingRestoreRecoveryKey = credential.formattedKey
            }
        }
    }

    private fun buildPendingRestoreCredential(): BackupUnlockCredential? {
        pendingRestorePassphrase?.let { return BackupUnlockCredential.Passphrase(it.copyOf()) }
        pendingRestoreRecoveryKey?.let { return BackupUnlockCredential.RecoveryKey(it) }
        configRepository.getPassphraseChars()?.let { return BackupUnlockCredential.Passphrase(it) }
        return null
    }

    private fun clearPendingRestoreCredential() {
        SecretMemory.zeroize(pendingRestorePassphrase)
        pendingRestorePassphrase = null
        pendingRestoreRecoveryKey = null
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
        const val BIOMETRIC_INVALIDATED_MESSAGE =
            "Biometric enrollment changed. Biometric slot cleared — please enter your backup passphrase."
    }
}
