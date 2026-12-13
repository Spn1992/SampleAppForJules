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
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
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

fun interface BackupArchiveStreamOpener {
    fun openInputStream(uriString: String): InputStream
}

@HiltViewModel
class BackupSettingsViewModel(
    private val configRepository: BackupConfigRepository,
    private val orchestrator: BackupOrchestrator,
    private val restoreManager: BackupRestoreManager,
    private val driveOAuthClient: DriveOAuthClient = NoOpDriveOAuthClient,
    private val archiveStreamOpener: BackupArchiveStreamOpener = BackupArchiveStreamOpener {
        throw IOException("Backup archive stream opener is not configured")
    },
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
        driveOAuthClient: DriveOAuthClient,
        archiveStreamOpener: BackupArchiveStreamOpener,
        scheduleApplier: BackupScheduleApplier,
    ) : this(
        configRepository = configRepository,
        orchestrator = orchestrator,
        restoreManager = restoreManager,
        driveOAuthClient = driveOAuthClient,
        archiveStreamOpener = archiveStreamOpener,
        onScheduleUpdated = { schedule: BackupScheduleConfig -> scheduleApplier.apply(schedule) },
        clockEpochMs = { System.currentTimeMillis() },
        isDriveSupportedOverride = null,
        ioDispatcher = Dispatchers.IO,
    )

    private val _uiState = MutableStateFlow(buildInitialState())
    val uiState: StateFlow<BackupSettingsUiState> = _uiState.asStateFlow()

    private var pendingOAuthRequest: DriveOAuthRequest? = null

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
                val wasRecovered = withContext(ioDispatcher) {
                    // Trigger lazy credential store initialization/recovery on IO without
                    // exposing the printable recovery key in UI state prior to authentication.
                    configRepository.getPrintableRecoveryKey()
                    configRepository.consumeCredentialRecoveryNotice()
                }
                if (wasRecovered) {
                    _uiState.update { current ->
                        current.copy(
                            credentialRecoveryNotice = CREDENTIAL_RECOVERY_NOTICE_TEXT,
                        )
                    }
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
                val baseMessage = "Encrypted .psmsbak backup verified ($msgLabel)"
                val statusText = when {
                    report.driveMirrored -> "$baseMessage · Mirrored to Google Drive"
                    report.driveError == DriveOAuthErrorType.INVALID_GRANT ->
                        "$baseMessage · Google Drive needs reconnection (token expired or revoked)"
                    report.driveError == DriveOAuthErrorType.CLIENT_USER_MISMATCH ->
                        "$baseMessage · Google Drive OAuth client mismatch — reconnect required"
                    report.driveError == DriveOAuthErrorType.NETWORK_UNAVAILABLE ->
                        "$baseMessage · Google Drive mirror deferred (network unavailable)"
                    else -> baseMessage
                }
                _uiState.update {
                    it.copy(
                        isBackingUp = false,
                        statusMessage = statusText,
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
        if (!enabled) {
            val current = configRepository.getDriveSyncStatus()
            configRepository.updateDriveSyncStatus(current.copy(enabled = false))
            pendingOAuthRequest = null
            _uiState.update {
                it.copy(
                    isAuthorizingDrive = false,
                    pendingDriveOAuthUrl = null,
                )
            }
            refreshState()
            return
        }

        viewModelScope.launch {
            val currentStatus = configRepository.getDriveSyncStatus()
            val hasUsableToken = withContext(ioDispatcher) {
                val accessToken = configRepository.getDriveAccessToken()
                val refreshToken = configRepository.getDriveRefreshToken()
                val expiresAt = configRepository.getDriveAccessTokenExpiresAtEpochMs()
                val now = clockEpochMs()
                val accessValid = !accessToken.isNullOrBlank() &&
                    (expiresAt == null || expiresAt > now + TOKEN_EXPIRY_SKEW_MS)
                accessValid || !refreshToken.isNullOrBlank()
            }
            val hasBlockingAuthError = currentStatus.lastErrorType == DriveOAuthErrorType.INVALID_GRANT ||
                currentStatus.lastErrorType == DriveOAuthErrorType.CLIENT_USER_MISMATCH

            if (hasUsableToken && !hasBlockingAuthError) {
                configRepository.updateDriveSyncStatus(currentStatus.copy(enabled = true))
                refreshState()
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = false,
                        pendingDriveOAuthUrl = null,
                        statusMessage = "Google Drive sync enabled",
                    )
                }
            } else {
                startDriveOAuthFlow()
            }
        }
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
        val request = try {
            driveOAuthClient.createAuthorizationRequest(scopeMode)
        } catch (e: Exception) {
            pendingOAuthRequest = null
            _uiState.update {
                it.copy(
                    isAuthorizingDrive = false,
                    pendingDriveOAuthUrl = null,
                    statusMessage = e.message ?: "Google Drive sign-in could not be started",
                )
            }
            return
        }
        pendingOAuthRequest = request
        _uiState.update {
            it.copy(
                isAuthorizingDrive = true,
                pendingDriveOAuthUrl = request.authorizationUrl,
                statusMessage = null,
            )
        }
    }

    fun onDriveOAuthBrowserLaunched() {
        _uiState.update { it.copy(pendingDriveOAuthUrl = null) }
    }

    fun onDriveOAuthBrowserLaunchFailed(message: String) {
        pendingOAuthRequest = null
        _uiState.update {
            it.copy(
                isAuthorizingDrive = false,
                pendingDriveOAuthUrl = null,
                statusMessage = message,
            )
        }
    }

    fun onDriveOAuthRedirectUri(redirectUriString: String) {
        val pending = pendingOAuthRequest ?: return
        pendingOAuthRequest = null
        when (val parsed = driveOAuthClient.parseRedirectUri(redirectUriString, expectedState = pending.state)) {
            is DriveOAuthRedirectResult.AuthorizationCode -> {
                viewModelScope.launch {
                    val result = try {
                        withContext(ioDispatcher) {
                            driveOAuthClient.exchangeAuthorizationCode(
                                code = parsed.code,
                                codeVerifier = pending.codeVerifier,
                                redirectUri = pending.redirectUri,
                            )
                        }
                    } catch (e: Exception) {
                        DriveOAuthResult.Failed(
                            errorType = DriveOAuthErrorType.INVALID_GRANT,
                            message = e.message ?: "Google Drive sign-in failed",
                        )
                    }
                    handleDriveOAuthResult(result)
                }
            }
            is DriveOAuthRedirectResult.Cancelled -> {
                refreshState()
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = false,
                        pendingDriveOAuthUrl = null,
                        statusMessage = parsed.reason,
                    )
                }
            }
            is DriveOAuthRedirectResult.Failed -> {
                val current = configRepository.getDriveSyncStatus()
                if (current.enabled) {
                    configRepository.updateDriveSyncStatus(
                        current.copy(lastErrorType = parsed.errorType),
                    )
                }
                refreshState()
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = false,
                        pendingDriveOAuthUrl = null,
                        statusMessage = parsed.message,
                    )
                }
            }
        }
    }

    private suspend fun handleDriveOAuthResult(result: DriveOAuthResult) {
        when (result) {
            is DriveOAuthResult.Authorized -> {
                val now = clockEpochMs()
                withContext(ioDispatcher) {
                    val existingRefreshToken = configRepository.getDriveRefreshToken()
                    configRepository.updateDriveOAuthTokens(
                        accessToken = result.token.accessToken,
                        refreshToken = result.token.refreshToken ?: existingRefreshToken,
                        expiresAtEpochMs = result.token.expiresAtEpochMs,
                    )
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
                        pendingDriveOAuthUrl = null,
                        statusMessage = "Google Drive connected",
                    )
                }
            }
            is DriveOAuthResult.Cancelled -> {
                refreshState()
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = false,
                        pendingDriveOAuthUrl = null,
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
                        pendingDriveOAuthUrl = null,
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

    fun onOpenPassphraseDialog(show: Boolean) {
        _uiState.update {
            it.copy(
                showPassphraseDialog = show,
                passphraseError = null,
            )
        }
    }

    fun onSaveBackupPassphrase(passphrase: CharArray) {
        if (passphrase.size < MIN_PASSPHRASE_LENGTH) {
            SecretMemory.zeroize(passphrase)
            _uiState.update {
                it.copy(
                    passphraseError = "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters",
                )
            }
            return
        }
        viewModelScope.launch {
            try {
                withContext(ioDispatcher) {
                    configRepository.updatePassphraseChars(passphrase)
                }
                _uiState.update {
                    it.copy(
                        showPassphraseDialog = false,
                        passphraseError = null,
                        statusMessage = "Backup passphrase updated for future encrypted archives",
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        passphraseError = e.message ?: "Failed to save backup passphrase",
                    )
                }
            } finally {
                SecretMemory.zeroize(passphrase)
            }
        }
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
        sizeBytes: Long? = null,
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
                    archiveSizeBytes = sizeBytes,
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
                    archiveSizeBytes = archiveBytes.size.toLong(),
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

    fun onUnlockWithSavedDeviceKey() {
        val pendingUnlock = _uiState.value.pendingRestoreUnlock ?: return
        if (_uiState.value.isRestoring) return

        _uiState.update {
            it.copy(
                isRestoring = true,
                pendingRestoreUnlock = pendingUnlock.copy(errorMessage = null),
                statusMessage = null,
            )
        }

        viewModelScope.launch {
            val savedCredential = try {
                withContext(ioDispatcher) {
                    val savedPassphrase = configRepository.getPassphraseChars()
                    if (savedPassphrase.isNotEmpty()) {
                        BackupUnlockCredential.Passphrase(savedPassphrase)
                    } else {
                        val savedRecoveryKey = configRepository.getPrintableRecoveryKey()
                        BackupUnlockCredential.RecoveryKey(savedRecoveryKey)
                    }
                }
            } catch (e: Exception) {
                val message = e.message ?: "Saved device backup key could not be loaded"
                _uiState.update {
                    it.copy(
                        isRestoring = false,
                        pendingRestoreUnlock = pendingUnlock.copy(errorMessage = message),
                        statusMessage = message,
                    )
                }
                return@launch
            }
            executeRestoreStreaming(pendingUnlock, savedCredential)
        }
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

        viewModelScope.launch {
            executeRestoreStreaming(pendingUnlock, credential)
        }
    }

    private suspend fun executeRestoreStreaming(
        pendingUnlock: PendingRestoreUnlock,
        credential: BackupUnlockCredential,
    ) {
        var keepCredentialForConflict = false
        try {
            val openStream: () -> InputStream = when {
                pendingUnlock.archiveBytes != null -> {
                    val bytes = pendingUnlock.archiveBytes
                    { ByteArrayInputStream(bytes) }
                }
                pendingUnlock.archiveUriString != null -> {
                    val uri = pendingUnlock.archiveUriString
                    { archiveStreamOpener.openInputStream(uri) }
                }
                else -> throw IOException("No archive source available")
            }

            val outcome = withContext(ioDispatcher) {
                restoreManager.restoreFromStream(
                    openArchiveStream = openStream,
                    credential = credential,
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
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
                                archiveUriString = pendingUnlock.archiveUriString,
                                archiveBytes = pendingUnlock.archiveBytes,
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
                val openStream: () -> InputStream = when {
                    pending.archiveBytes != null -> {
                        val bytes = pending.archiveBytes
                        { ByteArrayInputStream(bytes) }
                    }
                    pending.archiveUriString != null -> {
                        val uri = pending.archiveUriString
                        { archiveStreamOpener.openInputStream(uri) }
                    }
                    else -> throw IOException("No archive source available")
                }

                val outcome = withContext(ioDispatcher) {
                    restoreManager.restoreFromStream(
                        openArchiveStream = openStream,
                        credential = pending.credential,
                        conflictPolicy = policy,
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
                                    archiveUriString = pending.archiveUriString,
                                    archiveBytes = pending.archiveBytes,
                                    conflictingMessageCount = outcome.conflictingMessageCount,
                                    totalArchiveMessages = outcome.totalArchiveMessages,
                                    credential = pending.credential,
                                ),
                            )
                        }
                    }
                }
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

    fun onCancelPendingRestore() {
        val pending = _uiState.value.pendingRestoreConfirmation
        zeroizeCredential(pending?.credential)
        _uiState.update { it.copy(pendingRestoreConfirmation = null) }
    }

    override fun onCleared() {
        pendingOAuthRequest = null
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
        const val MIN_PASSPHRASE_LENGTH = 8
        private const val TOKEN_EXPIRY_SKEW_MS = 60_000L

        const val CREDENTIAL_RECOVERY_NOTICE_TEXT =
            "Local encryption credentials were reset after a Keystore or storage error. " +
                "Save your new printable recovery key and reconnect Google Drive if cloud mirroring is enabled."
    }
}
