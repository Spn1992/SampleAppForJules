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
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

fun interface BackupScheduleApplier {
    fun apply(schedule: BackupScheduleConfig)
}

@HiltViewModel
class BackupSettingsViewModel(
    private val configRepository: BackupConfigRepository,
    private val orchestrator: BackupOrchestrator,
    private val restoreManager: BackupRestoreManager,
    private val onScheduleUpdated: (BackupScheduleConfig) -> Unit = {},
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val isDriveSupportedOverride: Boolean? = null,
) : ViewModel() {

    @Inject
    constructor(
        configRepository: BackupConfigRepository,
        orchestrator: BackupOrchestrator,
        restoreManager: BackupRestoreManager,
        scheduleApplier: BackupScheduleApplier,
    ) : this(
        configRepository = configRepository,
        orchestrator = orchestrator,
        restoreManager = restoreManager,
        onScheduleUpdated = { schedule: BackupScheduleConfig -> scheduleApplier.apply(schedule) },
        clockEpochMs = { System.currentTimeMillis() },
        isDriveSupportedOverride = null,
    )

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
            lastVerifiedLabel = formatSafMetadata(saf),
            isDriveSupportedInFlavor = driveSupported,
            driveStatus = if (driveSupported) drive else drive.copy(enabled = false),
            driveBannerAlert = if (driveSupported) {
                DriveOAuthTokenTracker.evaluateAlert(drive, now)
            } else {
                null
            },
            printableRecoveryKey = configRepository.getPrintableRecoveryKey(),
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
        _uiState.update { it.copy(showRecoveryKeyDialog = show) }
    }

    fun onRestoreArchiveSelected(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential = BackupUnlockCredential.Passphrase(configRepository.getPassphraseChars()),
    ) {
        try {
            when (
                val outcome = restoreManager.restoreFromStore(
                    sourceStore = sourceStore,
                    credential = credential,
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                )
            ) {
                is RestoreOutcome.Completed -> {
                    _uiState.update {
                        it.copy(
                            lastRestoreSummary = outcome.summary,
                            pendingRestoreConfirmation = null,
                            statusMessage = "Restored ${outcome.summary.messagesInserted} messages (${outcome.summary.duplicatesSkipped} duplicates skipped)",
                        )
                    }
                }
                is RestoreOutcome.ConfirmationRequired -> {
                    _uiState.update {
                        it.copy(
                            pendingRestoreConfirmation = PendingRestoreConfirmation(
                                sourceStore = sourceStore,
                                credential = credential,
                                conflictingMessageCount = outcome.conflictingMessageCount,
                                totalArchiveMessages = outcome.totalArchiveMessages,
                            ),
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
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(statusMessage = e.message ?: "Archive verification failed")
            }
        }
    }

    fun onRestoreArchiveSelected(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential = BackupUnlockCredential.Passphrase(configRepository.getPassphraseChars()),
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
                    _uiState.update {
                        it.copy(
                            lastRestoreSummary = outcome.summary,
                            pendingRestoreConfirmation = null,
                            statusMessage = "Restored ${outcome.summary.messagesInserted} messages (${outcome.summary.duplicatesSkipped} duplicates skipped)",
                        )
                    }
                }
                is RestoreOutcome.ConfirmationRequired -> {
                    _uiState.update {
                        it.copy(
                            pendingRestoreConfirmation = PendingRestoreConfirmation(
                                archiveBytes = archiveBytes,
                                credential = credential,
                                conflictingMessageCount = outcome.conflictingMessageCount,
                                totalArchiveMessages = outcome.totalArchiveMessages,
                            ),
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
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(statusMessage = e.message ?: "Archive verification failed")
            }
        }
    }

    fun onResolveRestoreConflict(overwriteExisting: Boolean) {
        val pending = _uiState.value.pendingRestoreConfirmation ?: return
        val policy = if (overwriteExisting) {
            ConflictResolutionPolicy.OVERWRITE_CONFIRMED
        } else {
            ConflictResolutionPolicy.KEEP_EXISTING
        }
        val credential = pending.credential
            ?: BackupUnlockCredential.Passphrase(configRepository.getPassphraseChars())
        val outcome = when {
            pending.sourceStore != null -> restoreManager.restoreFromStore(
                sourceStore = pending.sourceStore,
                credential = credential,
                conflictPolicy = policy,
            )
            pending.archiveBytes != null -> restoreManager.restoreFromArchiveBytes(
                archiveBytes = pending.archiveBytes,
                credential = credential,
                conflictPolicy = policy,
            )
            else -> return
        }
        when (outcome) {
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
                            sourceStore = pending.sourceStore,
                            credential = credential,
                            conflictingMessageCount = outcome.conflictingMessageCount,
                            totalArchiveMessages = outcome.totalArchiveMessages,
                        ),
                    )
                }
            }
        }
    }

    fun onCancelPendingRestore() {
        _uiState.update { it.copy(pendingRestoreConfirmation = null) }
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
