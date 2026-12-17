package com.mysmsapp.privatesms.feature.backup.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

fun interface BackupScheduleApplier {
    fun apply(schedule: BackupScheduleConfig)
}

fun interface BackupArchiveStreamOpener {
    fun openInputStream(uriString: String): InputStream
}

fun interface RestoreStagingDirectoryProvider {
    fun getStagingDirectory(): File?
}

@HiltViewModel
@Suppress("LargeClass")
class BackupSettingsViewModel
    @Suppress("LongParameterList")
    constructor(
        private val configRepository: BackupConfigRepository,
        private val orchestrator: BackupOrchestrator,
        private val restoreManager: BackupRestoreManager,
        private val driveOAuthClient: DriveOAuthClient = NoOpDriveOAuthClient,
        private val archiveStreamOpener: BackupArchiveStreamOpener =
            BackupArchiveStreamOpener {
                throw IOException("Backup archive stream opener is not configured")
            },
        private val restoreStagingDirectoryProvider: RestoreStagingDirectoryProvider = RestoreStagingDirectoryProvider { null },
        private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
        private val options: BackupSettingsViewModelOptions = BackupSettingsViewModelOptions(),
        private val safStorage: SafBackupStorage? = null,
        private val driveSyncClient: DriveSyncClient = NoOpDriveSyncClient,
    ) : ViewModel() {
        @Inject
        @Suppress("LongParameterList")
        constructor(
            configRepository: BackupConfigRepository,
            orchestrator: BackupOrchestrator,
            restoreManager: BackupRestoreManager,
            driveOAuthClient: DriveOAuthClient,
            archiveStreamOpener: BackupArchiveStreamOpener,
            restoreStagingDirectoryProvider: RestoreStagingDirectoryProvider,
            scheduleApplier: BackupScheduleApplier,
            dispatcherProvider: DispatcherProvider,
            safStorage: SafBackupStorage,
            driveSyncClient: DriveSyncClient,
        ) : this(
            configRepository = configRepository,
            orchestrator = orchestrator,
            restoreManager = restoreManager,
            driveOAuthClient = driveOAuthClient,
            archiveStreamOpener = archiveStreamOpener,
            restoreStagingDirectoryProvider = restoreStagingDirectoryProvider,
            dispatcherProvider = dispatcherProvider,
            options =
                BackupSettingsViewModelOptions(
                    onScheduleUpdated = { schedule: BackupScheduleConfig -> scheduleApplier.apply(schedule) },
                ),
            safStorage = safStorage,
            driveSyncClient = driveSyncClient,
        )

        private val onScheduleUpdated get() = options.onScheduleUpdated
        private val clockEpochMs get() = options.clockEpochMs
        private val isDriveSupportedOverride get() = options.isDriveSupportedOverride
        private val effectiveIoDispatcher: CoroutineDispatcher
            get() = options.ioDispatcher ?: dispatcherProvider.io

        private val _uiState = MutableStateFlow(buildInitialState())
        val uiState: StateFlow<BackupSettingsUiState> = _uiState.asStateFlow()

        @Volatile
        private var isExchangingOAuthCode: Boolean = false

        private val authGate = BackupSensitiveActionAuthGate()
        private var activePlaintextExportJob: Job? = null

        init {
            loadCredentialsAsync()
        }

        private fun buildInitialState(): BackupSettingsUiState =
            buildInitialBackupSettingsUiState(
                configRepository = configRepository,
                nowEpochMs = clockEpochMs(),
                driveSupported = isDriveSupportedOverride ?: BuildConfig.ENABLE_DRIVE_SYNC,
            )

        private fun loadCredentialsAsync() {
            viewModelScope.launch {
                try {
                    if (loadInitialCredentialRecoveryNotice(configRepository, effectiveIoDispatcher)) {
                        _uiState.update { it.copy(credentialRecoveryNotice = CREDENTIAL_RECOVERY_NOTICE_TEXT) }
                    }
                    restorePendingDriveOAuthState()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            credentialRecoveryNotice = CREDENTIAL_RECOVERY_NOTICE_TEXT,
                            statusMessage = e.message ?: "Local backup credentials could not be loaded",
                        )
                    }
                }
            }
        }

        private suspend fun restorePendingDriveOAuthState() {
            if (!_uiState.value.isDriveSupportedInFlavor) return
            val restored =
                loadRestoredPendingDriveOAuth(configRepository, clockEpochMs(), effectiveIoDispatcher) ?: return
            _uiState.update { it.copy(isAuthorizingDrive = true) }
            restored.pendingRedirectUri?.let { redirectUri ->
                processDriveOAuthRedirectUri(redirectUri, preloadedPending = restored.pendingRequest)
            }
        }

        fun onDismissCredentialRecoveryNotice() {
            _uiState.update { it.copy(credentialRecoveryNotice = null) }
        }

        fun onDismissStatusMessage() {
            _uiState.update { it.copy(statusMessage = null) }
        }

        fun refreshState() {
            val now = clockEpochMs()
            _uiState.update { current -> refreshBackupSettingsUiState(current, configRepository, now) }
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
                val status = runBackupNowAndFormatStatus(orchestrator, clockEpochMs())
                refreshState()
                _uiState.update { it.copy(isBackingUp = false, statusMessage = status) }
            }
        }

        fun onToggleDriveSync(enabled: Boolean) {
            if (!_uiState.value.isDriveSupportedInFlavor) return
            if (!enabled) {
                configRepository.updateDriveSyncStatus(configRepository.getDriveSyncStatus().copy(enabled = false))
                viewModelScope.launch { clearPendingDriveOAuthState(configRepository, effectiveIoDispatcher) }
                _uiState.update { it.copy(isAuthorizingDrive = false, pendingDriveOAuthUrl = null) }
                refreshState()
                return
            }

            viewModelScope.launch {
                val currentStatus = configRepository.getDriveSyncStatus()
                if (canReuseExistingDriveAuthorization(
                        configRepository,
                        currentStatus,
                        clockEpochMs(),
                        TOKEN_EXPIRY_SKEW_MS,
                        effectiveIoDispatcher,
                    )
                ) {
                    configRepository.updateDriveSyncStatus(currentStatus.copy(enabled = true))
                    refreshState()
                    _uiState.update {
                        it.copy(isAuthorizingDrive = false, pendingDriveOAuthUrl = null, statusMessage = "Google Drive sync enabled")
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
            if (!applyDriveScopeModeConfig(configRepository, mode)) {
                refreshState()
                return
            }
            viewModelScope.launch {
                resetDriveTokensForScopeChange(configRepository, effectiveIoDispatcher)
                _uiState.update { it.copy(isAuthorizingDrive = false, pendingDriveOAuthUrl = null) }
                refreshState()
                startDriveOAuthFlow()
            }
        }

        fun onReconnectDriveOAuth() {
            if (!_uiState.value.isDriveSupportedInFlavor) return
            startDriveOAuthFlow()
        }

        private fun startDriveOAuthFlow() {
            if (_uiState.value.isAuthorizingDrive) return
            val scopeMode = configRepository.getDriveSyncStatus().scopeMode
            val request =
                try {
                    driveOAuthClient.createAuthorizationRequest(scopeMode)
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            isAuthorizingDrive = false,
                            pendingDriveOAuthUrl = null,
                            statusMessage = e.message ?: "Google Drive sign-in could not be started",
                        )
                    }
                    return
                }
            val pendingRequest = request.toPending(createdAtEpochMs = clockEpochMs())
            _uiState.update { it.copy(isAuthorizingDrive = true, pendingDriveOAuthUrl = null, statusMessage = null) }
            viewModelScope.launch {
                persistPendingDriveOAuthRequest(configRepository, pendingRequest, effectiveIoDispatcher)
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = true,
                        pendingDriveOAuthUrl = request.authorizationUrl,
                        statusMessage = null,
                    )
                }
            }
        }

        fun onDriveOAuthBrowserLaunched() {
            _uiState.update { it.copy(pendingDriveOAuthUrl = null) }
        }

        fun onDriveOAuthBrowserLaunchFailed(message: String) {
            viewModelScope.launch { clearPendingDriveOAuthState(configRepository, effectiveIoDispatcher) }
            _uiState.update { it.copy(isAuthorizingDrive = false, pendingDriveOAuthUrl = null, statusMessage = message) }
        }

        fun onBackupSettingsResumed() {
            if (!_uiState.value.isDriveSupportedInFlavor || isExchangingOAuthCode || _uiState.value.pendingDriveOAuthUrl != null) return
            viewModelScope.launch {
                if (isExchangingOAuthCode || _uiState.value.pendingDriveOAuthUrl != null) return@launch
                val pendingRedirect = withContext(effectiveIoDispatcher) { configRepository.consumePendingDriveOAuthRedirectUri() }
                if (pendingRedirect != null) {
                    processDriveOAuthRedirectUri(pendingRedirect)
                    return@launch
                }
                val persistedPending = withContext(effectiveIoDispatcher) { configRepository.getPendingDriveOAuthRequest() }
                if (_uiState.value.isAuthorizingDrive || persistedPending != null) {
                    withContext(effectiveIoDispatcher) { configRepository.setPendingDriveOAuthRequest(null) }
                    finishDriveOAuthFlow("Google Drive sign-in cancelled")
                }
            }
        }

        fun onDriveOAuthRedirectUri(redirectUriString: String) {
            viewModelScope.launch {
                processDriveOAuthRedirectUri(redirectUriString)
            }
        }

        private suspend fun processDriveOAuthRedirectUri(
            redirectUriString: String,
            preloadedPending: PendingDriveOAuthRequest? = null,
        ): Boolean {
            val statusMessage =
                processPendingDriveOAuthRedirect(
                    context =
                        DriveOAuthRedirectContext(
                            configRepository = configRepository,
                            driveOAuthClient = driveOAuthClient,
                            clockEpochMs = clockEpochMs,
                            ioDispatcher = effectiveIoDispatcher,
                            onExchangingChanged = { isExchangingOAuthCode = it },
                        ),
                    redirectUriString = redirectUriString,
                    preloadedPending = preloadedPending,
                ) ?: return false
            finishDriveOAuthFlow(statusMessage)
            return true
        }

        private fun finishDriveOAuthFlow(statusMessage: String) {
            refreshState()
            _uiState.update {
                it.copy(
                    isAuthorizingDrive = false,
                    pendingDriveOAuthUrl = null,
                    statusMessage = statusMessage,
                )
            }
        }

        fun onUpdateSchedule(
            frequency: ScheduleFrequency,
            wifiOnlyForDriveMirror: Boolean,
            chargingOnly: Boolean = configRepository.getScheduleConfig().chargingOnly,
        ) {
            val updated =
                configRepository.getScheduleConfig().copy(
                    frequency = frequency,
                    wifiOnlyForDriveMirror = wifiOnlyForDriveMirror,
                    chargingOnly = chargingOnly,
                )
            configRepository.updateScheduleConfig(updated)
            onScheduleUpdated(updated)
            _uiState.update { it.copy(showScheduleDialog = false) }
            refreshState()
        }

        fun onToggleWifiOnlyForDriveMirror(wifiOnly: Boolean) {
            val updated = configRepository.getScheduleConfig().copy(wifiOnlyForDriveMirror = wifiOnly)
            configRepository.updateScheduleConfig(updated)
            onScheduleUpdated(updated)
            refreshState()
        }

        fun onToggleChargingOnly(chargingOnly: Boolean) {
            val updated = configRepository.getScheduleConfig().copy(chargingOnly = chargingOnly)
            configRepository.updateScheduleConfig(updated)
            onScheduleUpdated(updated)
            refreshState()
        }

        fun onUpdateContentSelection(selection: BackupContentSelection) {
            configRepository.updateContentSelection(selection)
            _uiState.update {
                it.copy(
                    contentSelection = selection,
                    statusMessage = "Backup content updated: ${selection.summaryLabel()}",
                )
            }
        }

        fun onDeleteDriveArchive(archive: DriveRemoteArchive) {
            if (!_uiState.value.isDriveSupportedInFlavor || _uiState.value.isDeletingDriveBackups) return
            _uiState.update {
                it.copy(
                    isDeletingDriveBackups = true,
                    isLoadingDriveArchives = true,
                    statusMessage = null,
                )
            }
            viewModelScope.launch {
                val result =
                    deleteSingleDriveArchiveWithSafeBlobPruning(
                        archive = archive,
                        configRepository = configRepository,
                        driveOAuthClient = driveOAuthClient,
                        driveSyncClient = driveSyncClient,
                        nowEpochMs = clockEpochMs(),
                        ioDispatcher = effectiveIoDispatcher,
                    )
                when (result) {
                    is DriveSingleDeleteResult.Success -> {
                        val pruneSuffix =
                            when {
                                result.prunedBlobCount > 0 ->
                                    " · Pruned ${result.prunedBlobCount} unreferenced attachment blob(s)"
                                result.skippedBlobPruningReason != null ->
                                    " · ${result.skippedBlobPruningReason}"
                                else -> ""
                            }
                        _uiState.update {
                            it.copy(
                                isDeletingDriveBackups = false,
                                isLoadingDriveArchives = false,
                                driveRemoteArchives = result.remainingArchives,
                                statusMessage = "Deleted ${result.deletedArchive.name} from Google Drive$pruneSuffix",
                            )
                        }
                    }

                    is DriveSingleDeleteResult.Failed -> {
                        _uiState.update {
                            it.copy(
                                isDeletingDriveBackups = false,
                                isLoadingDriveArchives = false,
                                driveArchivePickerError = result.message,
                                statusMessage = result.message,
                            )
                        }
                    }
                }
            }
        }

        fun onRequestDeleteAllDriveBackups() {
            if (!_uiState.value.isDriveSupportedInFlavor) return
            _uiState.update { it.copy(showDeleteAllDriveDialog = true) }
        }

        fun onDismissDeleteAllDriveBackups() {
            _uiState.update { it.copy(showDeleteAllDriveDialog = false) }
        }

        fun onConfirmDeleteAllDriveBackups() {
            if (!_uiState.value.isDriveSupportedInFlavor || _uiState.value.isDeletingDriveBackups) return
            _uiState.update {
                it.copy(
                    showDeleteAllDriveDialog = false,
                    isDeletingDriveBackups = true,
                    statusMessage = "Deleting all cloud backups…",
                )
            }
            viewModelScope.launch {
                when (
                    val result =
                        deleteAllDriveBackupsForActiveScope(
                            configRepository = configRepository,
                            driveOAuthClient = driveOAuthClient,
                            driveSyncClient = driveSyncClient,
                            nowEpochMs = clockEpochMs(),
                            ioDispatcher = effectiveIoDispatcher,
                        )
                ) {
                    is DriveDeleteAllResult.Success -> {
                        _uiState.update {
                            it.copy(
                                isDeletingDriveBackups = false,
                                driveRemoteArchives = emptyList(),
                                statusMessage =
                                    "Deleted ${result.deletedArchiveCount} cloud backup archive(s) and " +
                                        "${result.deletedBlobCount} attachment blob(s) from Google Drive.",
                            )
                        }
                    }

                    is DriveDeleteAllResult.Failed -> {
                        _uiState.update {
                            it.copy(
                                isDeletingDriveBackups = false,
                                statusMessage = result.message,
                            )
                        }
                    }
                }
            }
        }

        fun onImportXmlStream(
            openInputStream: () -> InputStream?,
            overwriteExisting: Boolean = false,
        ) {
            if (_uiState.value.isImportingXml) return
            _uiState.update {
                it.copy(
                    isImportingXml = true,
                    xmlImportProgressLabel = "Reading XML backup…",
                    statusMessage = null,
                )
            }
            viewModelScope.launch {
                try {
                    val report =
                        withContext(effectiveIoDispatcher) {
                            val stream = openInputStream() ?: throw IOException("Could not open selected XML file")
                            stream.use { input ->
                                restoreManager.importSmsBackupRestoreXml(
                                    inputStream = input,
                                    overwriteExisting = overwriteExisting,
                                    onProgress = { progress ->
                                        _uiState.update {
                                            it.copy(
                                                xmlImportProgressLabel =
                                                    "Processed ${progress.processedElements} · " +
                                                        "Imported ${progress.importedSms} SMS, ${progress.importedMms} MMS · " +
                                                        "Skipped ${progress.skippedDuplicates} duplicates",
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    val summary =
                        "XML import complete: ${report.importedSms} SMS and ${report.importedMms} MMS imported, " +
                            "${report.skippedDuplicates} duplicate(s) skipped."
                    _uiState.update {
                        it.copy(
                            isImportingXml = false,
                            xmlImportProgressLabel = summary,
                            statusMessage = summary,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            isImportingXml = false,
                            xmlImportProgressLabel = null,
                            statusMessage = e.message ?: "XML import failed",
                        )
                    }
                }
            }
        }

        fun onOpenPlaintextExportDialog(show: Boolean) {
            _uiState.update { it.copy(showPlaintextExportDialog = show) }
        }

        @Suppress("LongMethod")
        fun onExportPlaintextToStream(
            format: PlaintextExportFormat,
            includeVaultAndTrash: Boolean,
            openOutputStream: () -> OutputStream?,
        ) {
            if (_uiState.value.isExportingPlaintext) return
            _uiState.update {
                it.copy(
                    showPlaintextExportDialog = false,
                    isExportingPlaintext = true,
                    plaintextExportProgressLabel = "Exporting ${format.displayName} (OTPs redacted)…",
                    statusMessage = null,
                )
            }
            activePlaintextExportJob =
                viewModelScope.launch {
                    try {
                        val result =
                            withContext(effectiveIoDispatcher) {
                                val output = openOutputStream() ?: throw IOException("Could not open destination file")
                                configRepository.openStreamingBackupSource(clockEpochMs()).use { dataSource ->
                                    output.use { out ->
                                        PlaintextMessageExporter().exportStream(
                                            dataSource = dataSource,
                                            format = format,
                                            outputStream = out,
                                            includeVaultAndTrash = includeVaultAndTrash,
                                            onProgress = { progress ->
                                                _uiState.update {
                                                    it.copy(
                                                        plaintextExportProgressLabel =
                                                            "Exported ${progress.exportedCount} message(s) to ${format.extension.uppercase()}…",
                                                    )
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        val doneMsg =
                            "Exported ${result.exportedCount} message(s) to unencrypted ${format.extension.uppercase()} (OTPs redacted)."
                        _uiState.update {
                            it.copy(
                                isExportingPlaintext = false,
                                plaintextExportProgressLabel = doneMsg,
                                statusMessage = doneMsg,
                            )
                        }
                    } catch (_: CancellationException) {
                        _uiState.update {
                            it.copy(
                                isExportingPlaintext = false,
                                plaintextExportProgressLabel = "Plaintext export cancelled.",
                                statusMessage = "Plaintext export cancelled.",
                            )
                        }
                    } catch (e: Exception) {
                        _uiState.update {
                            it.copy(
                                isExportingPlaintext = false,
                                plaintextExportProgressLabel = null,
                                statusMessage = e.message ?: "Plaintext export failed",
                            )
                        }
                    } finally {
                        activePlaintextExportJob = null
                    }
                }
        }

        fun onCancelPlaintextExport() {
            activePlaintextExportJob?.cancel()
            activePlaintextExportJob = null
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

        fun onPassphraseChangeAuthenticated() {
            authGate.authorizePassphraseChange()
            _uiState.update { it.copy(showPassphraseDialog = true, passphraseError = null) }
        }

        fun onOpenPassphraseDialog(show: Boolean) {
            if (!show) authGate.revokePassphraseChange()
            _uiState.update { it.applyPassphraseDialogToggle(show, authGate.isPassphraseChangeAuthorized) }
        }

        fun onSaveBackupPassphrase(passphrase: CharArray) {
            val validationError = validatePassphraseSaveRequest(authGate.isPassphraseChangeAuthorized, passphrase.size)
            if (validationError != null) {
                SecretMemory.zeroize(passphrase)
                _uiState.update { it.applyPassphraseValidationError(validationError) }
                return
            }
            viewModelScope.launch {
                val saveError = persistBackupPassphrase(configRepository, effectiveIoDispatcher, passphrase)
                if (saveError == null) authGate.revokePassphraseChange()
                _uiState.update { if (saveError == null) it.applyPassphraseSaved() else it.copy(passphraseError = saveError) }
            }
        }

        fun onRevokeBackupAuthState() {
            authGate.revokeAll()
            _uiState.update { it.clearSensitiveDialogs() }
        }

        fun onRecoveryKeyAuthenticated() {
            val key = configRepository.getPrintableRecoveryKey()
            _uiState.update { it.copy(printableRecoveryKey = key, showRecoveryKeyDialog = true) }
        }

        fun onDismissRecoveryKeyDialog() {
            _uiState.update { it.copy(showRecoveryKeyDialog = false, printableRecoveryKey = "") }
        }

        fun onRestoreArchiveUriSelected(
            uriString: String,
            displayName: String? = null,
            sizeBytes: Long? = null,
            blobTreeUri: String? = null,
        ) {
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            _uiState.update { it.withSelectedArchiveUri(uriString, displayName, sizeBytes, blobTreeUri) }
        }

        fun onRestoreFromSafFolderSelected(treeUri: String) {
            val storage =
                safStorage ?: return _uiState.update { it.copy(statusMessage = "SAF backup folder storage is not configured") }
            viewModelScope.launch {
                loadLatestSafFolderArchive(storage, treeUri, effectiveIoDispatcher)
                    .onSuccess { latest ->
                        if (latest == null) {
                            _uiState.update { it.copy(statusMessage = "No .psmsbak archives found in selected backup folder") }
                        } else {
                            onRestoreArchiveUriSelected(latest.uriString, latest.name, latest.sizeBytes, blobTreeUri = treeUri)
                        }
                    }.onFailure { error ->
                        _uiState.update { it.copy(statusMessage = error.message ?: "Unable to read selected backup folder") }
                    }
            }
        }

        fun onOpenDriveRestorePicker() {
            if (!_uiState.value.isDriveSupportedInFlavor) return
            _uiState.update {
                it.copy(
                    showDriveRestorePickerSheet = true,
                    isLoadingDriveArchives = true,
                    driveArchivePickerError = null,
                    statusMessage = null,
                )
            }
            viewModelScope.launch {
                val result =
                    loadRemoteDriveArchivesForPicker(
                        configRepository,
                        driveOAuthClient,
                        driveSyncClient,
                        clockEpochMs(),
                        effectiveIoDispatcher,
                    )
                if (result is DriveArchivePickerLoadResult.Failed) refreshState()
                _uiState.update { it.applyDrivePickerLoadResult(result) }
            }
        }

        fun onDismissDriveRestorePicker() {
            _uiState.update { it.copy(showDriveRestorePickerSheet = false, isLoadingDriveArchives = false) }
        }

        fun onDriveArchiveSelected(archive: DriveRemoteArchive) {
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            _uiState.update { it.withSelectedDriveArchive(archive) }
        }

        fun onRestoreArchiveBytesSelected(
            archiveBytes: ByteArray,
            displayName: String = "archive.psmsbak",
        ) {
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            _uiState.update { it.withSelectedArchiveBytes(archiveBytes, displayName) }
        }

        fun onDismissRestoreUnlockDialog() {
            if (_uiState.value.isRestoring) return
            authGate.revokeSavedDeviceKeyRestore()
            _uiState.update { it.copy(pendingRestoreUnlock = null) }
        }

        fun onSavedDeviceKeyAuthRejected(message: String) {
            authGate.revokeSavedDeviceKeyRestore()
            _uiState.update { it.applySavedDeviceKeyAuthError(message) }
        }

        fun onSavedDeviceKeyRestoreAuthenticated() {
            if (_uiState.value.pendingRestoreUnlock == null || _uiState.value.isRestoring) {
                authGate.revokeSavedDeviceKeyRestore()
                return
            }
            authGate.authorizeSavedDeviceKeyRestore()
            onUnlockWithSavedDeviceKey()
        }

        fun onUnlockWithSavedDeviceKey() {
            val pendingUnlock = _uiState.value.pendingRestoreUnlock ?: return
            if (_uiState.value.isRestoring) return
            if (!authGate.consumeSavedDeviceKeyRestore()) {
                _uiState.update { it.applySavedDeviceKeyAuthError(AUTH_REQUIRED_SAVED_KEY_ERROR) }
                return
            }
            _uiState.update {
                it.copy(isRestoring = true, pendingRestoreUnlock = pendingUnlock.copy(errorMessage = null), statusMessage = null)
            }
            viewModelScope.launch {
                val savedCredential =
                    try {
                        loadSavedDeviceUnlockCredential(configRepository, effectiveIoDispatcher)
                    } catch (e: CancellationException) {
                        throw e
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
                zeroizeBackupCredential(credential)
                return
            }

            if (isBackupCredentialEmpty(credential)) {
                zeroizeBackupCredential(credential)
                _uiState.update {
                    it.copy(
                        pendingRestoreUnlock =
                            pendingUnlock.copy(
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
            runStreamingRestore(
                request =
                    StreamingRestoreRequest(
                        archiveSource = pendingUnlock.toArchiveSource(),
                        credential = credential,
                        policy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                        clearUnlockPrompt = true,
                        blobTreeUri = pendingUnlock.blobTreeUri,
                    ),
                onFailure = { error ->
                    val message = error.message ?: "Archive verification failed"
                    _uiState.update {
                        it.copy(
                            isRestoring = false,
                            pendingRestoreUnlock = pendingUnlock.copy(errorMessage = message),
                            statusMessage = message,
                        )
                    }
                },
            )
        }

        fun onResolveRestoreConflict(overwriteExisting: Boolean) {
            val pending = _uiState.value.pendingRestoreConfirmation ?: return
            if (_uiState.value.isRestoring) return
            val policy =
                if (overwriteExisting) {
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
                val activeSession = pending.restoreSession
                if (activeSession != null) {
                    val result =
                        executePendingStreamingRestore(
                            pending = pending,
                            activeSession = activeSession,
                            policy = policy,
                            restoreManager = restoreManager,
                            ioDispatcher = effectiveIoDispatcher,
                        )
                    _uiState.update { current -> result.applyTo(current) }
                } else {
                    runStreamingRestore(
                        request =
                            StreamingRestoreRequest(
                                archiveSource = pending.archiveSource,
                                credential = pending.credential,
                                policy = policy,
                                expectedPlaintextSha256Hex = pending.verifiedPayloadSha256,
                                clearUnlockPrompt = false,
                                blobTreeUri = pending.blobTreeUri,
                            ),
                        onFailure = { error ->
                            val message = error.message ?: "Restore failed"
                            _uiState.update { it.copy(isRestoring = false, statusMessage = message) }
                        },
                    )
                }
            }
        }

        private suspend fun runStreamingRestore(
            request: StreamingRestoreRequest,
            onFailure: (Exception) -> Unit,
        ) {
            executeStreamingRestore(
                request = request,
                archiveStreamOpener = archiveStreamOpener,
                restoreManager = restoreManager,
                restoreStagingDirectoryProvider = restoreStagingDirectoryProvider,
                ioDispatcher = effectiveIoDispatcher,
                onApplyOutcome = { resolvedSource, outcome ->
                    var keep = false
                    _uiState.update { current ->
                        val (updated, shouldKeep) =
                            applyRestoreOutcomeState(
                                current = current,
                                archiveSource = resolvedSource,
                                credential = request.credential,
                                outcome = outcome,
                                clearUnlockPrompt = request.clearUnlockPrompt,
                                blobTreeUri = request.blobTreeUri,
                            )
                        keep = shouldKeep
                        updated
                    }
                    keep
                },
                onFailure = onFailure,
                safStorage = safStorage,
                configuredSafTreeUri = configRepository.getSafFolderConfig()?.treeUri,
                driveSyncClient = driveSyncClient,
                driveOAuthClient = driveOAuthClient,
                configRepository = configRepository,
                clockEpochMs = clockEpochMs,
            )
        }

        fun onCancelPendingRestore() {
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            _uiState.update { it.copy(pendingRestoreConfirmation = null) }
        }

        override fun onCleared() {
            authGate.revokeAll()
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            super.onCleared()
        }

        companion object {
            const val MIN_PASSPHRASE_LENGTH = 8
            private const val TOKEN_EXPIRY_SKEW_MS = 60_000L
            const val AUTH_REQUIRED_PASSPHRASE_ERROR = "Verify your identity before changing the backup passphrase."
            const val AUTH_REQUIRED_SAVED_KEY_ERROR = "Verify your identity before unlocking with this device's saved backup key."
            const val CREDENTIAL_RECOVERY_NOTICE_TEXT =
                "Local encryption credentials were reset after a Keystore or storage error. " +
                    "Save your new printable recovery key and reconnect Google Drive if cloud mirroring is enabled."
        }
    }

private class BackupSensitiveActionAuthGate {
    @Volatile
    var isPassphraseChangeAuthorized: Boolean = false
        private set

    @Volatile
    private var savedDeviceKeyRestoreAuthorized: Boolean = false

    fun authorizePassphraseChange() {
        isPassphraseChangeAuthorized = true
    }

    fun revokePassphraseChange() {
        isPassphraseChangeAuthorized = false
    }

    fun authorizeSavedDeviceKeyRestore() {
        savedDeviceKeyRestoreAuthorized = true
    }

    fun consumeSavedDeviceKeyRestore(): Boolean {
        if (!savedDeviceKeyRestoreAuthorized) return false
        savedDeviceKeyRestoreAuthorized = false
        return true
    }

    fun revokeSavedDeviceKeyRestore() {
        savedDeviceKeyRestoreAuthorized = false
    }

    fun revokeAll() {
        isPassphraseChangeAuthorized = false
        savedDeviceKeyRestoreAuthorized = false
    }
}

private fun validatePassphraseSaveRequest(
    isAuthorized: Boolean,
    passphraseSize: Int,
): String? =
    when {
        !isAuthorized -> BackupSettingsViewModel.AUTH_REQUIRED_PASSPHRASE_ERROR
        passphraseSize < BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH ->
            "Passphrase must be at least ${BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH} characters"
        else -> null
    }

@Suppress("TooGenericExceptionCaught")
private suspend fun persistBackupPassphrase(
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
    passphrase: CharArray,
): String? =
    try {
        withContext(ioDispatcher) { configRepository.updatePassphraseChars(passphrase) }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.message ?: "Failed to save backup passphrase"
    } finally {
        SecretMemory.zeroize(passphrase)
    }

private fun BackupSettingsUiState.applyPassphraseDialogToggle(
    show: Boolean,
    isAuthorized: Boolean,
): BackupSettingsUiState =
    when {
        !show -> copy(showPassphraseDialog = false, passphraseError = null)
        !isAuthorized ->
            copy(
                showPassphraseDialog = false,
                passphraseError = BackupSettingsViewModel.AUTH_REQUIRED_PASSPHRASE_ERROR,
                statusMessage = BackupSettingsViewModel.AUTH_REQUIRED_PASSPHRASE_ERROR,
            )
        else -> copy(showPassphraseDialog = true, passphraseError = null)
    }

private fun BackupSettingsUiState.applyPassphraseValidationError(error: String): BackupSettingsUiState =
    copy(
        passphraseError = error,
        statusMessage = if (error == BackupSettingsViewModel.AUTH_REQUIRED_PASSPHRASE_ERROR) error else statusMessage,
    )

private fun BackupSettingsUiState.applyPassphraseSaved(): BackupSettingsUiState =
    copy(
        showPassphraseDialog = false,
        passphraseError = null,
        statusMessage = "Backup passphrase updated for future encrypted archives",
    )

private fun BackupSettingsUiState.clearSensitiveDialogs(): BackupSettingsUiState =
    copy(
        showRecoveryKeyDialog = false,
        printableRecoveryKey = "",
        showPassphraseDialog = false,
        passphraseError = null,
    )

private fun BackupSettingsUiState.applySavedDeviceKeyAuthError(message: String): BackupSettingsUiState =
    copy(
        pendingRestoreUnlock = pendingRestoreUnlock?.copy(errorMessage = message),
        statusMessage = message,
    )
