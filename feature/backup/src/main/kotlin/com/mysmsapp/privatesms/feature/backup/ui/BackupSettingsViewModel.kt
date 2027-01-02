package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import android.content.res.Resources
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportResult
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.export.XmlImportReport
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.XmlImportOutcome
import com.mysmsapp.privatesms.feature.backup.restore.XmlPreviewOutcome
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafDeleteArchiveResult
import com.mysmsapp.privatesms.feature.backup.saf.SafStorageErrorMessages
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimator
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.ChoiceFormat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
        internal val financeAuthSessionManager: FinanceAuthSessionManager? = null,
        private val resources: Resources? = null,
        private val preEstimator: BackupPreEstimator? = null,
        internal val vaultAuthSessionManager: VaultAuthSessionManager? = null,
        private val archiveViewerEnvironment: ArchiveViewerEnvironment? = null,
    ) : ViewModel() {
        @Inject
        @Suppress("LongParameterList")
        constructor(
            @ApplicationContext context: Context,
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
            financeAuthSessionManager: FinanceAuthSessionManager,
            preEstimator: BackupPreEstimator,
            vaultAuthSessionManager: VaultAuthSessionManager,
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
                    requireRestorePreview = true,
                    appName = resolveConfiguredAppName(context),
                ),
            safStorage = safStorage,
            driveSyncClient = driveSyncClient,
            financeAuthSessionManager = financeAuthSessionManager,
            resources = context.resources,
            preEstimator = preEstimator,
            vaultAuthSessionManager = vaultAuthSessionManager,
            archiveViewerEnvironment = ArchiveViewerEnvironment.fromContext(context),
        )

        private val onScheduleUpdated get() = options.onScheduleUpdated
        private val clockEpochMs get() = options.clockEpochMs
        private val isDriveSupportedOverride get() = options.isDriveSupportedOverride
        private val effectiveIoDispatcher: CoroutineDispatcher
            get() = options.ioDispatcher ?: dispatcherProvider.io

        private val _uiState =
            MutableStateFlow(
                BackupSettingsUiState(
                    isDriveSupportedInFlavor = isDriveSupportedOverride ?: BuildConfig.ENABLE_DRIVE_SYNC,
                ),
            )
        val uiState: StateFlow<BackupSettingsUiState> = _uiState.asStateFlow()

        @Volatile
        private var isExchangingOAuthCode: Boolean = false

        private val authGate = BackupSensitiveActionAuthGate()
        private val scheduleMutationMutex = Mutex()
        private var activePlaintextExportJob: Job? = null
        private var activePlaintextPreviewCountJob: Job? = null
        private var activePlaintextPrecheckJob: Job? = null
        private var lastValidatedPlaintextPreviewCount: PlaintextPreviewCountCache? = null
        private var plaintextConversationPickerJob: Job? = null
        private var lastPlaintextPickerIncludedVault: Boolean = false
        private var plaintextSelectionMayContainVaultThreads: Boolean = false
        private var lastPlaintextPreviewCriteria: PlaintextPreviewCriteria? = null
        private var preBackupEstimateJob: Job? = null
        private var conversationPickerJob: Job? = null
        private var restoreArchiveMetadataJob: Job? = null
        private var recoveryKeyLoadJob: Job? = null
        private val recoveryKeyLoadGeneration = AtomicLong(0L)
        private var credentialVerifyJob: Job? = null
        private val credentialVerifyGeneration = AtomicLong(0L)
        private val consecutiveCredentialVerifyFailures = AtomicInteger(0)

        @Volatile
        private var activeArchiveViewerSession: ActiveArchiveViewerSession? = null
        private val archiveViewerCleanupScope = CoroutineScope(SupervisorJob())
        private val archiveViewerVaultAccessGeneration = AtomicLong(0L)
        private var archiveViewerSessionJob: Job? = null
        private var archiveViewerQueryScopeJob: Job? = null
        private var archiveViewerJob: Job? = null
        private var archiveViewerSearchJob: Job? = null
        private var archiveViewerVaultRefreshJob: Job? = null
        private var archiveViewerHandoffJob: Job? = null
        private var archiveViewerExportJob: Job? = null
        private var defaultSmsRoleResumeRefreshJob: Job? = null
        private var xmlImportRoleCheckJob: Job? = null

        @Volatile
        private var archiveViewerVaultUnlocked: Boolean = false

        @Volatile
        private var archiveViewerShowVaultUnlockBanner: Boolean = true

        @Volatile
        private var lastFailedArchiveViewerAction: ArchiveViewerRetryAction? = null

        init {
            hydrateInitialStateAsync()
        }

        private fun hydrateInitialStateAsync() {
            viewModelScope.launch {
                try {
                    val hydrated =
                        withContext(effectiveIoDispatcher) {
                            buildInitialBackupSettingsUiState(
                                configRepository = configRepository,
                                nowEpochMs = clockEpochMs(),
                                driveSupported = isDriveSupportedOverride ?: BuildConfig.ENABLE_DRIVE_SYNC,
                                resources = resources,
                            )
                        }
                    _uiState.update { current -> mergeHydratedBackupSettingsUiState(current, hydrated) }
                    schedulePreBackupEstimateRefresh(hydrated.contentSelection, immediate = true)
                    if (loadInitialCredentialRecoveryNotice(configRepository, effectiveIoDispatcher)) {
                        _uiState.update {
                            it.copy(
                                credentialRecoveryNotice =
                                    resources.resolveString(
                                        R.string.backup_credential_recovery_notice,
                                        CREDENTIAL_RECOVERY_NOTICE_TEXT,
                                    ),
                            )
                        }
                    }
                    restorePendingDriveOAuthState()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            credentialRecoveryNotice =
                                resources.resolveString(
                                    R.string.backup_credential_recovery_notice,
                                    CREDENTIAL_RECOVERY_NOTICE_TEXT,
                                ),
                            statusMessage =
                                sanitizeBackupErrorMessage(
                                    e.message,
                                    resources.resolveString(
                                        R.string.backup_credentials_load_error,
                                        "Local backup credentials could not be loaded",
                                    ),
                                ),
                            statusKind = BackupStatusKind.ERROR,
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
            _uiState.update { it.copy(statusMessage = null, statusKind = BackupStatusKind.INFO, failedOperation = null) }
        }

        fun onDismissRestoreSummary() {
            _uiState.update {
                it.copy(
                    lastRestoreSummary = null,
                    lastRestoreOrganizationCounts = null,
                    lastRestoreSimRemappingReport = null,
                )
            }
        }

        fun refreshState() {
            viewModelScope.launch { refreshStateSuspend() }
        }

        private suspend fun refreshStateSuspend() {
            val now = clockEpochMs()
            val driveSupported = _uiState.value.isDriveSupportedInFlavor
            val hydrated =
                withContext(effectiveIoDispatcher) {
                    buildInitialBackupSettingsUiState(
                        configRepository = configRepository,
                        nowEpochMs = now,
                        driveSupported = driveSupported,
                        resources = resources,
                    )
                }
            _uiState.update { current -> mergeHydratedBackupSettingsUiState(current, hydrated) }
        }

        fun onSafTreeUriSelected(persistTreeUri: () -> SafFolderConfig) {
            viewModelScope.launch {
                val persisted =
                    withContext(effectiveIoDispatcher) {
                        val previousTreeUri = configRepository.getSafFolderConfig()?.treeUri
                        val config =
                            runCatching { persistTreeUri() }
                                .onFailure { error ->
                                    if (error is CancellationException) throw error
                                }.getOrNull()
                                ?: return@withContext false
                        configRepository.updateSafFolderConfig(config)
                        if (previousTreeUri != config.treeUri) {
                            configRepository.updateLastSafBackupWatermark(null)
                        }
                        onScheduleUpdated(configRepository.getScheduleConfig())
                        true
                    }
                if (persisted) {
                    refreshStateSuspend()
                }
            }
        }

        fun onTriggerBackupNow() {
            if (_uiState.value.isBackingUp || _uiState.value.isVerifyingBackup) return
            _uiState.update {
                it.copy(
                    isBackingUp = true,
                    backupProgressLabel =
                        resources.resolveString(
                            R.string.backup_progress_creating_encrypted,
                            "Creating encrypted backup…",
                        ),
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
                )
            }
            viewModelScope.launch {
                val outcome = runBackupNowAndFormatOutcome(orchestrator, clockEpochMs(), resources)
                refreshStateSuspend()
                _uiState.update {
                    it.copy(
                        isBackingUp = false,
                        backupProgressLabel = null,
                        statusMessage = outcome.message,
                        statusKind = outcome.statusKind,
                        failedOperation = outcome.failedOperation,
                    )
                }
            }
        }

        @Suppress("TooGenericExceptionCaught")
        fun onVerifyLatestBackup() {
            if (_uiState.value.isVerifyingBackup || _uiState.value.isBackingUp) return
            _uiState.update {
                it.copy(
                    isVerifyingBackup = true,
                    backupProgressLabel =
                        resources.resolveString(
                            R.string.backup_progress_verifying_latest,
                            "Verifying latest backup…",
                        ),
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
                )
            }
            viewModelScope.launch {
                val outcome = runVerifyLatestBackupOutcome()
                refreshStateSuspend()
                _uiState.update {
                    it.copy(
                        isVerifyingBackup = false,
                        backupProgressLabel = null,
                        statusMessage = outcome.message,
                        statusKind = outcome.statusKind,
                        failedOperation = outcome.failedOperation,
                    )
                }
            }
        }

        @Suppress("TooGenericExceptionCaught")
        private suspend fun runVerifyLatestBackupOutcome(): BackupExecutionOutcomeStatus =
            try {
                val verified = orchestrator.verifyLatestBackup(clockEpochMs())
                BackupExecutionOutcomeStatus(
                    message = formatVerifyLatestBackupSuccess(verified, resources = resources),
                    statusKind = BackupStatusKind.SUCCESS,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                BackupExecutionOutcomeStatus(
                    message =
                        sanitizeBackupErrorMessage(
                            e.message,
                            resources.resolveString(
                                R.string.backup_verify_latest_permission_error,
                                "Backup folder access expired. Choose the backup folder again to verify.",
                            ),
                        ),
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.VerifyLatestBackup,
                )
            } catch (e: Exception) {
                BackupExecutionOutcomeStatus(
                    message =
                        sanitizeBackupErrorMessage(
                            e.message,
                            resources.resolveString(
                                R.string.backup_verify_latest_failed,
                                "Latest backup could not be verified. Run a new backup to ensure your messages are protected.",
                            ),
                        ),
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.VerifyLatestBackup,
                )
            }

        fun onToggleDriveSync(enabled: Boolean) {
            if (!_uiState.value.isDriveSupportedInFlavor) return
            if (!enabled) {
                _uiState.update { it.copy(isAuthorizingDrive = false, pendingDriveOAuthUrl = null) }
                viewModelScope.launch {
                    withContext(effectiveIoDispatcher) {
                        configRepository.updateDriveSyncStatus(configRepository.getDriveSyncStatus().copy(enabled = false))
                    }
                    clearPendingDriveOAuthState(configRepository, effectiveIoDispatcher)
                    refreshStateSuspend()
                }
                return
            }

            viewModelScope.launch {
                val currentStatus = withContext(effectiveIoDispatcher) { configRepository.getDriveSyncStatus() }
                if (canReuseExistingDriveAuthorization(
                        configRepository,
                        currentStatus,
                        clockEpochMs(),
                        TOKEN_EXPIRY_SKEW_MS,
                        effectiveIoDispatcher,
                    )
                ) {
                    withContext(effectiveIoDispatcher) {
                        configRepository.updateDriveSyncStatus(currentStatus.copy(enabled = true))
                    }
                    refreshStateSuspend()
                    _uiState.update {
                        it.copy(
                            isAuthorizingDrive = false,
                            pendingDriveOAuthUrl = null,
                            statusMessage =
                                resources.resolveString(
                                    R.string.backup_drive_sync_enabled,
                                    "Google Drive sync enabled",
                                ),
                            statusKind = BackupStatusKind.SUCCESS,
                            failedOperation = null,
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
            viewModelScope.launch {
                val changed = withContext(effectiveIoDispatcher) { applyDriveScopeModeConfig(configRepository, mode) }
                if (!changed) {
                    refreshStateSuspend()
                    return@launch
                }
                resetDriveTokensForScopeChange(configRepository, effectiveIoDispatcher)
                _uiState.update { it.copy(isAuthorizingDrive = false, pendingDriveOAuthUrl = null) }
                refreshStateSuspend()
                startDriveOAuthFlow()
            }
        }

        fun onReconnectDriveOAuth() {
            if (!_uiState.value.isDriveSupportedInFlavor) return
            startDriveOAuthFlow()
        }

        private fun startDriveOAuthFlow() {
            if (_uiState.value.isAuthorizingDrive) return
            _uiState.update {
                it.copy(
                    isAuthorizingDrive = true,
                    pendingDriveOAuthUrl = null,
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
                )
            }
            viewModelScope.launch {
                val scopeMode = withContext(effectiveIoDispatcher) { configRepository.getDriveSyncStatus().scopeMode }
                val request =
                    try {
                        driveOAuthClient.createAuthorizationRequest(scopeMode)
                    } catch (e: Exception) {
                        _uiState.update {
                            it.copy(
                                isAuthorizingDrive = false,
                                pendingDriveOAuthUrl = null,
                                statusMessage =
                                    sanitizeBackupErrorMessage(
                                        e.message,
                                        resources.resolveString(
                                            R.string.backup_drive_signin_start_error,
                                            "Google Drive sign-in could not be started",
                                        ),
                                    ),
                                statusKind = BackupStatusKind.ERROR,
                                failedOperation = BackupRetryOperation.DriveSync,
                            )
                        }
                        return@launch
                    }
                val pendingRequest = request.toPending(createdAtEpochMs = clockEpochMs())
                persistPendingDriveOAuthRequest(configRepository, pendingRequest, effectiveIoDispatcher)
                _uiState.update {
                    it.copy(
                        isAuthorizingDrive = true,
                        pendingDriveOAuthUrl = request.authorizationUrl,
                        statusMessage = null,
                        statusKind = BackupStatusKind.INFO,
                    )
                }
            }
        }

        fun onDriveOAuthBrowserLaunched() {
            _uiState.update { it.copy(pendingDriveOAuthUrl = null) }
        }

        fun onDriveOAuthBrowserLaunchFailed(message: String) {
            viewModelScope.launch { clearPendingDriveOAuthState(configRepository, effectiveIoDispatcher) }
            _uiState.update {
                it.copy(
                    isAuthorizingDrive = false,
                    pendingDriveOAuthUrl = null,
                    statusMessage = message,
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.DriveSync,
                )
            }
        }

        fun onDocumentPickerLaunchFailed(message: String) {
            _uiState.update {
                it.copy(
                    statusMessage = message,
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = null,
                )
            }
        }

        fun onBackupSettingsResumed() {
            refreshDefaultSmsRoleStatusOnResume()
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
                    finishDriveOAuthFlow(
                        DriveOAuthFlowOutcome.Cancelled(
                            resources.resolveString(
                                R.string.backup_drive_signin_cancelled,
                                "Google Drive sign-in cancelled",
                            ),
                        ),
                    )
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
            val outcome =
                processPendingDriveOAuthRedirect(
                    context =
                        DriveOAuthRedirectContext(
                            configRepository = configRepository,
                            driveOAuthClient = driveOAuthClient,
                            clockEpochMs = clockEpochMs,
                            ioDispatcher = effectiveIoDispatcher,
                            onExchangingChanged = { isExchangingOAuthCode = it },
                            resources = resources,
                        ),
                    redirectUriString = redirectUriString,
                    preloadedPending = preloadedPending,
                ) ?: return false
            finishDriveOAuthFlow(outcome)
            return true
        }

        internal fun finishDriveOAuthFlow(outcome: DriveOAuthFlowOutcome) {
            refreshState()
            val isSuccess = outcome is DriveOAuthFlowOutcome.Connected
            _uiState.update {
                it.copy(
                    isAuthorizingDrive = false,
                    pendingDriveOAuthUrl = null,
                    statusMessage = outcome.message,
                    statusKind = if (isSuccess) BackupStatusKind.SUCCESS else BackupStatusKind.ERROR,
                    failedOperation = if (isSuccess) null else BackupRetryOperation.DriveSync,
                )
            }
        }

        @Suppress("LongParameterList")
        private fun applyScheduleUpdate(
            base: BackupScheduleConfig,
            frequency: ScheduleFrequency,
            wifiOnlyForDriveMirror: Boolean,
            chargingOnly: Boolean?,
            hourOfDay: Int?,
            minute: Int?,
            skipScheduledIfUnchanged: Boolean?,
            requiresBatteryNotLow: Boolean?,
            requiresDeviceIdle: Boolean?,
            dayOfWeek: Int?,
        ): BackupScheduleConfig =
            base.copy(
                frequency = frequency,
                wifiOnlyForDriveMirror = wifiOnlyForDriveMirror,
                chargingOnly = chargingOnly ?: base.chargingOnly,
                hourOfDay = hourOfDay ?: base.hourOfDay,
                minute = minute ?: base.minute,
                skipScheduledIfUnchanged = skipScheduledIfUnchanged ?: base.skipScheduledIfUnchanged,
                requiresBatteryNotLow = requiresBatteryNotLow ?: base.requiresBatteryNotLow,
                requiresDeviceIdle = requiresDeviceIdle ?: base.requiresDeviceIdle,
                dayOfWeek = dayOfWeek ?: base.dayOfWeek,
            )

        @Suppress("LongParameterList")
        fun onUpdateSchedule(
            frequency: ScheduleFrequency,
            wifiOnlyForDriveMirror: Boolean,
            chargingOnly: Boolean? = null,
            hourOfDay: Int? = null,
            minute: Int? = null,
            skipScheduledIfUnchanged: Boolean? = null,
            requiresBatteryNotLow: Boolean? = null,
            requiresDeviceIdle: Boolean? = null,
            dayOfWeek: Int? = null,
        ) {
            if (hourOfDay != null) {
                require(hourOfDay in 0..23) { "hourOfDay must be in 0..23, was $hourOfDay" }
            }
            if (minute != null) {
                require(minute in 0..59) { "minute must be in 0..59, was $minute" }
            }
            if (dayOfWeek != null) {
                require(dayOfWeek in BackupScheduleConfig.MIN_DAY_OF_WEEK..BackupScheduleConfig.MAX_DAY_OF_WEEK) {
                    "dayOfWeek must be in 1..7, was $dayOfWeek"
                }
            }
            _uiState.update {
                it.copy(
                    showScheduleDialog = false,
                    scheduleConfig =
                        applyScheduleUpdate(
                            base = it.scheduleConfig,
                            frequency = frequency,
                            wifiOnlyForDriveMirror = wifiOnlyForDriveMirror,
                            chargingOnly = chargingOnly,
                            hourOfDay = hourOfDay,
                            minute = minute,
                            skipScheduledIfUnchanged = skipScheduledIfUnchanged,
                            requiresBatteryNotLow = requiresBatteryNotLow,
                            requiresDeviceIdle = requiresDeviceIdle,
                            dayOfWeek = dayOfWeek,
                        ),
                )
            }
            viewModelScope.launch {
                scheduleMutationMutex.withLock {
                    withContext(effectiveIoDispatcher) {
                        val updated =
                            applyScheduleUpdate(
                                base = configRepository.getScheduleConfig(),
                                frequency = frequency,
                                wifiOnlyForDriveMirror = wifiOnlyForDriveMirror,
                                chargingOnly = chargingOnly,
                                hourOfDay = hourOfDay,
                                minute = minute,
                                skipScheduledIfUnchanged = skipScheduledIfUnchanged,
                                requiresBatteryNotLow = requiresBatteryNotLow,
                                requiresDeviceIdle = requiresDeviceIdle,
                                dayOfWeek = dayOfWeek,
                            )
                        configRepository.updateScheduleConfig(updated)
                        onScheduleUpdated(updated)
                    }
                }
                refreshStateSuspend()
            }
        }

        fun onToggleChargingOnly(chargingOnly: Boolean) {
            _uiState.update {
                it.copy(scheduleConfig = it.scheduleConfig.copy(chargingOnly = chargingOnly))
            }
            viewModelScope.launch {
                scheduleMutationMutex.withLock {
                    withContext(effectiveIoDispatcher) {
                        val updated = configRepository.getScheduleConfig().copy(chargingOnly = chargingOnly)
                        configRepository.updateScheduleConfig(updated)
                        onScheduleUpdated(updated)
                    }
                }
                refreshStateSuspend()
            }
        }

        fun onUpdateContentSelection(selection: BackupContentSelection) {
            val previousSelection = _uiState.value.contentSelection
            val clutterExclusionsChanged =
                previousSelection.excludeOtp != selection.excludeOtp ||
                    previousSelection.excludePromotions != selection.excludePromotions ||
                    previousSelection.excludeSpam != selection.excludeSpam
            val summary = selection.summaryLabel(resources)
            _uiState.update {
                it.copy(
                    contentSelection = selection,
                    statusMessage =
                        resources.resolveString(
                            R.string.backup_content_updated,
                            "Backup content updated: $summary",
                            summary,
                        ),
                    statusKind = BackupStatusKind.CONTENT_UPDATED,
                    failedOperation = null,
                )
            }
            viewModelScope.launch {
                withContext(effectiveIoDispatcher) {
                    configRepository.updateContentSelection(selection)
                }
            }
            schedulePreBackupEstimateRefresh(selection, immediate = clutterExclusionsChanged)
        }

        fun onSelectDateRangePreset(preset: BackupDateRangePreset) {
            if (preset == BackupDateRangePreset.CUSTOM) {
                _uiState.update { it.copy(showCustomDateRangeDialog = true) }
                return
            }
            val updated = _uiState.value.contentSelection.copy(dateRangePreset = preset)
            onUpdateContentSelection(updated)
        }

        fun onDismissCustomDateRangeDialog() {
            _uiState.update { it.copy(showCustomDateRangeDialog = false) }
        }

        fun onApplyCustomDateRange(
            startEpochMs: Long?,
            endEpochMs: Long?,
        ) {
            if (startEpochMs != null && endEpochMs != null && startEpochMs > endEpochMs) {
                return
            }
            val updated =
                if (startEpochMs == null && endEpochMs == null) {
                    _uiState.value.contentSelection.copy(
                        dateRangePreset = BackupDateRangePreset.ALL_TIME,
                        customDateRangeStartEpochMs = null,
                        customDateRangeEndEpochMs = null,
                    )
                } else {
                    _uiState.value.contentSelection.copy(
                        dateRangePreset = BackupDateRangePreset.CUSTOM,
                        customDateRangeStartEpochMs = startEpochMs,
                        customDateRangeEndEpochMs = endEpochMs,
                    )
                }
            _uiState.update { it.copy(showCustomDateRangeDialog = false) }
            onUpdateContentSelection(updated)
        }

        fun onOpenConversationPicker() {
            _uiState.update {
                it.copy(
                    showConversationPickerSheet = true,
                    conversationSearchQuery = "",
                    isLoadingConversations = preEstimator != null,
                    conversationLoadError = null,
                )
            }
            loadAvailableConversations()
        }

        fun onRetryLoadConversations() {
            _uiState.update {
                it.copy(
                    isLoadingConversations = preEstimator != null,
                    conversationLoadError = null,
                )
            }
            loadAvailableConversations()
        }

        fun onVaultAccessStateChanged() {
            if (isVaultSessionBlockedForExport()) {
                authGate.revokeRealVaultForPlaintextExport()
            } else if (!canAccessRealVault() && !authGate.isRealVaultPreservedForPickerStop) {
                authGate.revokeRealVaultForPlaintextExport()
            }
            schedulePreBackupEstimateRefresh(_uiState.value.contentSelection, immediate = true)
            if (_uiState.value.showConversationPickerSheet) {
                _uiState.update {
                    it.copy(
                        isLoadingConversations = preEstimator != null,
                        conversationLoadError = null,
                    )
                }
                loadAvailableConversations()
            } else {
                conversationPickerJob?.cancel()
                _uiState.update {
                    it.copy(
                        availableConversations = emptyList(),
                        conversationLoadError = null,
                    )
                }
            }
            if (!canAccessRealVault()) {
                _uiState.update { state ->
                    val current = state.pendingRestorePreview ?: return@update state
                    val sanitizedSelection =
                        sanitizeRestoreSelectionForVaultLock(
                            preview = current.preview,
                            selection = current.selection,
                        )
                    if (sanitizedSelection == current.selection) return@update state
                    state.copy(pendingRestorePreview = current.copy(selection = sanitizedSelection))
                }
            }
            refreshPlaintextConversationsForVaultAccessChange()
        }

        private fun refreshPlaintextConversationsForVaultAccessChange() {
            val state = _uiState.value
            val canUseVault = authGate.isRealVaultAuthorizedForPlaintextExport && canAccessRealVault()
            if (state.showPlaintextConversationPickerSheet) {
                val effectiveIncludeVault = lastPlaintextPickerIncludedVault && canUseVault
                lastPlaintextPickerIncludedVault = effectiveIncludeVault
                loadPlaintextAvailableConversations(
                    includeVaultAndTrash = effectiveIncludeVault,
                    pruneSelectedWhenVaultExcluded = !effectiveIncludeVault,
                )
            } else if (state.showPlaintextExportDialog) {
                plaintextConversationPickerJob?.cancel()
                _uiState.update {
                    it.copy(
                        plaintextAvailableConversations = emptyList(),
                        plaintextConversationLoadError = null,
                    )
                }
                val criteria = lastPlaintextPreviewCriteria
                if (!canUseVault && (plaintextSelectionMayContainVaultThreads || criteria?.includeVaultAndTrash == true)) {
                    val refreshFormat = criteria?.format ?: PlaintextExportFormat.TXT
                    val refreshDateRange = criteria?.dateRange ?: ExportDateRangeFilter.allMessages()
                    onUpdatePlaintextExportPreview(
                        format = refreshFormat,
                        includeVaultAndTrash = false,
                        dateRange = refreshDateRange,
                        includedThreadIds = state.plaintextExportIncludedThreadIds,
                    )
                }
            } else {
                plaintextConversationPickerJob?.cancel()
                _uiState.update(::resetPlaintextConversationPickerState)
            }
        }

        @Suppress("TooGenericExceptionCaught")
        private fun loadAvailableConversations() {
            val estimator = preEstimator ?: return
            conversationPickerJob?.cancel()
            _uiState.update {
                it.copy(
                    isLoadingConversations = true,
                    conversationLoadError = null,
                )
            }
            conversationPickerJob =
                viewModelScope.launch {
                    try {
                        val conversations =
                            withContext(effectiveIoDispatcher) {
                                estimator.listConversations()
                            }
                        _uiState.update {
                            it.copy(
                                availableConversations = conversations,
                                isLoadingConversations = false,
                                conversationLoadError = null,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        val errorMessage =
                            resources.resolveString(
                                R.string.backup_scope_conversation_load_error,
                                "Couldn't load conversations. Try again.",
                            )
                        _uiState.update {
                            it.copy(
                                isLoadingConversations = false,
                                conversationLoadError = errorMessage,
                            )
                        }
                    }
                }
        }

        fun onDismissConversationPicker() {
            conversationPickerJob?.cancel()
            _uiState.update {
                it.copy(
                    showConversationPickerSheet = false,
                    isLoadingConversations = false,
                    conversationLoadError = null,
                    conversationSearchQuery = "",
                )
            }
        }

        fun onUpdateConversationSearchQuery(query: String) {
            _uiState.update { it.copy(conversationSearchQuery = query) }
        }

        fun onApplySelectedConversations(threadIds: Set<Long>) {
            _uiState.update {
                it.copy(
                    showConversationPickerSheet = false,
                    conversationLoadError = null,
                    conversationSearchQuery = "",
                )
            }
            onUpdateContentSelection(_uiState.value.contentSelection.copy(includedThreadIds = threadIds))
        }

        fun onOpenPlaintextConversationPicker(includeVaultAndTrash: Boolean) {
            val effectiveIncludeVault =
                includeVaultAndTrash && authGate.isRealVaultAuthorizedForPlaintextExport && canAccessRealVault()
            lastPlaintextPickerIncludedVault = effectiveIncludeVault
            _uiState.update {
                it.copy(
                    showPlaintextConversationPickerSheet = true,
                    plaintextConversationSearchQuery = "",
                    isLoadingPlaintextConversations = preEstimator != null,
                    plaintextConversationLoadError = null,
                )
            }
            loadPlaintextAvailableConversations(
                includeVaultAndTrash = effectiveIncludeVault,
                pruneSelectedWhenVaultExcluded = !effectiveIncludeVault && plaintextSelectionMayContainVaultThreads,
            )
        }

        fun onRetryLoadPlaintextConversations() {
            val effectiveIncludeVault =
                lastPlaintextPickerIncludedVault && authGate.isRealVaultAuthorizedForPlaintextExport && canAccessRealVault()
            lastPlaintextPickerIncludedVault = effectiveIncludeVault
            _uiState.update {
                it.copy(
                    isLoadingPlaintextConversations = preEstimator != null,
                    plaintextConversationLoadError = null,
                )
            }
            loadPlaintextAvailableConversations(
                includeVaultAndTrash = effectiveIncludeVault,
                pruneSelectedWhenVaultExcluded = !effectiveIncludeVault && plaintextSelectionMayContainVaultThreads,
            )
        }

        fun onDismissPlaintextConversationPicker() {
            plaintextConversationPickerJob?.cancel()
            _uiState.update {
                it.copy(
                    showPlaintextConversationPickerSheet = false,
                    isLoadingPlaintextConversations = false,
                    plaintextConversationLoadError = null,
                    plaintextConversationSearchQuery = "",
                )
            }
        }

        fun onUpdatePlaintextConversationSearchQuery(query: String) {
            _uiState.update { it.copy(plaintextConversationSearchQuery = query) }
        }

        fun onApplyPlaintextSelectedConversations(threadIds: Set<Long>) {
            plaintextSelectionMayContainVaultThreads = lastPlaintextPickerIncludedVault && threadIds.isNotEmpty()
            _uiState.update {
                it.copy(
                    showPlaintextConversationPickerSheet = false,
                    plaintextConversationLoadError = null,
                    plaintextConversationSearchQuery = "",
                    plaintextExportIncludedThreadIds = threadIds,
                )
            }
        }

        @Suppress("TooGenericExceptionCaught")
        private fun loadPlaintextAvailableConversations(
            includeVaultAndTrash: Boolean,
            pruneSelectedWhenVaultExcluded: Boolean,
        ) {
            val estimator = preEstimator ?: return
            plaintextConversationPickerJob?.cancel()
            _uiState.update {
                it.copy(
                    isLoadingPlaintextConversations = true,
                    plaintextConversationLoadError = null,
                )
            }
            plaintextConversationPickerJob =
                viewModelScope.launch {
                    try {
                        val effectiveIncludeVault =
                            includeVaultAndTrash && authGate.isRealVaultAuthorizedForPlaintextExport && canAccessRealVault()
                        val conversations =
                            withContext(effectiveIoDispatcher) {
                                estimator.listConversations(includeVaultAndTrash = effectiveIncludeVault)
                            }
                        applyLoadedPlaintextConversations(
                            conversations = conversations,
                            effectiveIncludeVault = effectiveIncludeVault,
                            pruneSelectedWhenVaultExcluded = pruneSelectedWhenVaultExcluded,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        val errorMessage =
                            resources.resolveString(
                                R.string.backup_scope_conversation_load_error,
                                "Couldn't load conversations. Try again.",
                            )
                        _uiState.update {
                            it.copy(
                                isLoadingPlaintextConversations = false,
                                plaintextConversationLoadError = errorMessage,
                            )
                        }
                    }
                }
        }

        private fun applyLoadedPlaintextConversations(
            conversations: List<BackupConversationSummary>,
            effectiveIncludeVault: Boolean,
            pruneSelectedWhenVaultExcluded: Boolean,
        ) {
            val shouldPrune = pruneSelectedWhenVaultExcluded || !effectiveIncludeVault
            val allowedIds = conversations.asSequence().map { it.threadId }.toSet()
            var prunedSelection: Set<Long>? = null
            _uiState.update { state ->
                val updatedSelection =
                    if (shouldPrune && state.plaintextExportIncludedThreadIds.isNotEmpty()) {
                        state.plaintextExportIncludedThreadIds.intersect(allowedIds).also {
                            prunedSelection = it
                        }
                    } else {
                        state.plaintextExportIncludedThreadIds
                    }
                state.copy(
                    plaintextAvailableConversations = conversations,
                    isLoadingPlaintextConversations = false,
                    plaintextConversationLoadError = null,
                    plaintextExportIncludedThreadIds = updatedSelection,
                )
            }
            if (!effectiveIncludeVault) {
                plaintextSelectionMayContainVaultThreads = false
                val criteria = lastPlaintextPreviewCriteria
                if (criteria != null && (prunedSelection != null || criteria.includeVaultAndTrash)) {
                    onUpdatePlaintextExportPreview(
                        format = criteria.format,
                        includeVaultAndTrash = false,
                        dateRange = criteria.dateRange,
                        includedThreadIds = prunedSelection ?: _uiState.value.plaintextExportIncludedThreadIds,
                    )
                }
            }
        }

        private fun resetPlaintextConversationPickerState(state: BackupSettingsUiState): BackupSettingsUiState {
            lastPlaintextPickerIncludedVault = false
            plaintextSelectionMayContainVaultThreads = false
            lastPlaintextPreviewCriteria = null
            return state.copy(
                plaintextExportIncludedThreadIds = emptySet(),
                showPlaintextConversationPickerSheet = false,
                isLoadingPlaintextConversations = false,
                plaintextAvailableConversations = emptyList(),
                plaintextConversationLoadError = null,
                plaintextConversationSearchQuery = "",
            )
        }

        @Suppress("TooGenericExceptionCaught")
        private fun schedulePreBackupEstimateRefresh(
            selection: BackupContentSelection,
            immediate: Boolean,
        ) {
            val estimator = preEstimator ?: return
            preBackupEstimateJob?.cancel()
            _uiState.update {
                it.copy(
                    isCalculatingEstimate = true,
                    preBackupEstimateError = false,
                )
            }
            preBackupEstimateJob =
                viewModelScope.launch {
                    try {
                        if (!immediate && options.estimateDebounceMs > 0L) {
                            delay(options.estimateDebounceMs)
                        }
                        val estimate =
                            withContext(effectiveIoDispatcher) {
                                estimator.estimateBackup(selection, clockEpochMs())
                            }
                        _uiState.update {
                            it.copy(
                                preBackupEstimate = estimate,
                                isCalculatingEstimate = false,
                                preBackupEstimateError = false,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        _uiState.update {
                            it.copy(
                                isCalculatingEstimate = false,
                                preBackupEstimateError = true,
                            )
                        }
                    }
                }
        }

        private fun isFinanceLockLocked(): Boolean {
            val finance = financeAuthSessionManager ?: return false
            finance.checkAutoLockOnTimeout()
            return !finance.isAuthStateHydrated.value ||
                finance.hasPinStorageReadError.value ||
                (finance.isFinanceLockEnabled.value && !finance.isFinanceUnlocked.value)
        }

        private fun reportDriveDeleteAuthRequired(archive: DriveRemoteArchive) {
            val authError =
                resources.resolveString(
                    R.string.backup_auth_required_drive_delete_error,
                    AUTH_REQUIRED_DRIVE_DELETE_ERROR,
                )
            _uiState.update {
                it.copy(
                    driveArchivePickerError = authError,
                    statusMessage = authError,
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.DriveDeleteArchive(archive),
                )
            }
        }

        fun onDeleteDriveArchiveAuthenticated(
            archive: DriveRemoteArchive,
            financeVerified: Boolean = false,
        ) {
            if (!_uiState.value.isDriveSupportedInFlavor || _uiState.value.isDeletingDriveBackups) {
                authGate.revokeDriveDelete()
                return
            }
            if (isFinanceLockLocked() && !financeVerified) {
                authGate.revokeDriveDelete()
                reportDriveDeleteAuthRequired(archive)
                return
            }
            authGate.authorizeDriveDelete()
            onDeleteDriveArchive(archive)
        }

        fun onDeleteDriveArchive(archive: DriveRemoteArchive) {
            if (!_uiState.value.isDriveSupportedInFlavor || _uiState.value.isDeletingDriveBackups) return
            if (!authGate.consumeDriveDelete()) {
                reportDriveDeleteAuthRequired(archive)
                return
            }
            _uiState.update {
                it.copy(
                    isDeletingDriveBackups = true,
                    isLoadingDriveArchives = true,
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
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
                        resources = resources,
                    )
                applySingleDriveDeleteResult(archive = archive, result = result)
            }
        }

        private fun applySingleDriveDeleteResult(
            archive: DriveRemoteArchive,
            result: DriveSingleDeleteResult,
        ) {
            when (result) {
                is DriveSingleDeleteResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isDeletingDriveBackups = false,
                            isLoadingDriveArchives = false,
                            driveStatus = result.updatedDriveStatus ?: it.driveStatus,
                            driveRemoteArchives = result.remainingArchives,
                            statusMessage = BackupStatusMessageFormatter.singleDriveDeleteSuccess(result, resources),
                            statusKind = BackupStatusKind.SUCCESS,
                            failedOperation = null,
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
                            statusKind = BackupStatusKind.ERROR,
                            failedOperation = BackupRetryOperation.DriveDeleteArchive(archive),
                        )
                    }
                }
            }
        }

        private fun resolveSafDeleteTreeUri(): String? = _uiState.value.safRestorePickerTreeUri ?: _uiState.value.safFolder?.treeUri

        private fun reportSafDeleteAuthRequired(
            archive: SafArchiveEntry,
            treeUri: String?,
        ) {
            val authError =
                resources.resolveString(
                    R.string.backup_auth_required_saf_delete_error,
                    AUTH_REQUIRED_SAF_DELETE_ERROR,
                )
            _uiState.update {
                it.copy(
                    safArchivePickerError = authError,
                    statusMessage = authError,
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.SafDeleteArchive(archive = archive, treeUri = treeUri),
                )
            }
        }

        fun onDeleteSafArchiveAuthenticated(
            archive: SafArchiveEntry,
            financeVerified: Boolean = false,
        ) {
            if (_uiState.value.isDeletingSafBackups) {
                authGate.revokeSafDelete()
                return
            }
            if (isFinanceLockLocked() && !financeVerified) {
                authGate.revokeSafDelete()
                reportSafDeleteAuthRequired(archive = archive, treeUri = resolveSafDeleteTreeUri())
                return
            }
            authGate.authorizeSafDelete()
            onDeleteSafArchive(archive)
        }

        fun onDeleteSafArchive(archive: SafArchiveEntry) {
            if (_uiState.value.isDeletingSafBackups) return
            val treeUri = resolveSafDeleteTreeUri()
            if (!authGate.consumeSafDelete()) {
                reportSafDeleteAuthRequired(archive = archive, treeUri = treeUri)
                return
            }
            val storage = safStorage
            if (storage == null || treeUri == null) {
                val message =
                    resources.resolveString(
                        R.string.backup_saf_not_configured,
                        "Backup folder storage is not set up",
                    )
                _uiState.update {
                    it.copy(
                        safArchivePickerError = message,
                        statusMessage = message,
                        statusKind = BackupStatusKind.ERROR,
                        failedOperation = BackupRetryOperation.SafDeleteArchive(archive = archive, treeUri = treeUri),
                    )
                }
                return
            }
            _uiState.update {
                it.copy(
                    isDeletingSafBackups = true,
                    isLoadingSafArchives = true,
                    safArchivePickerError = null,
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
                )
            }
            viewModelScope.launch {
                val outcome =
                    executeSingleSafArchiveDelete(
                        storage = storage,
                        treeUri = treeUri,
                        archive = archive,
                    )
                applySingleSafDeleteOutcome(archive = archive, treeUri = treeUri, outcome = outcome)
            }
        }

        @Suppress("TooGenericExceptionCaught")
        private suspend fun executeSingleSafArchiveDelete(
            storage: SafBackupStorage,
            treeUri: String,
            archive: SafArchiveEntry,
        ): SafSingleDeleteOutcome =
            withContext(effectiveIoDispatcher) {
                currentCoroutineContext().ensureActive()
                val passphrase =
                    try {
                        configRepository.getPassphraseChars().takeIf { it.isNotEmpty() }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                val recoveryKey =
                    try {
                        RecoveryKey.parse(configRepository.getPrintableRecoveryKey())
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                try {
                    val result =
                        storage.deleteArchiveWithSafeBlobPruningSuspend(
                            treeUri = treeUri,
                            archive = archive,
                            passphrase = passphrase,
                            recoveryKey = recoveryKey,
                        )
                    SafSingleDeleteOutcome.Success(result)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: SecurityException) {
                    SafSingleDeleteOutcome.Failed(
                        message = BackupStatusMessageFormatter.safDeletePermissionExpired(resources),
                        clearArchives = true,
                    )
                } catch (e: Exception) {
                    val fallback =
                        resources.resolveString(
                            R.string.backup_saf_delete_single_error,
                            "Could not delete ${archive.name} from the backup folder. Please try again.",
                            archive.name,
                        )
                    SafSingleDeleteOutcome.Failed(
                        message = sanitizeBackupErrorMessage(e.message, fallback),
                        clearArchives = false,
                    )
                } finally {
                    passphrase?.let(SecretMemory::zeroize)
                }
            }

        private suspend fun applySingleSafDeleteOutcome(
            archive: SafArchiveEntry,
            treeUri: String,
            outcome: SafSingleDeleteOutcome,
        ) {
            when (outcome) {
                is SafSingleDeleteOutcome.Success -> {
                    val reconciledSafFolder =
                        reconcilePrimarySafFolderAfterDelete(
                            archive = archive,
                            treeUri = treeUri,
                            remainingArchives = outcome.result.remainingArchives,
                        )
                    _uiState.update {
                        it.copy(
                            isDeletingSafBackups = false,
                            isLoadingSafArchives = false,
                            safFolder = reconciledSafFolder ?: it.safFolder,
                            safLocalArchives = outcome.result.remainingArchives,
                            safArchivePickerError = null,
                            statusMessage = BackupStatusMessageFormatter.singleSafDeleteSuccess(outcome.result, resources),
                            statusKind = BackupStatusKind.SUCCESS,
                            failedOperation = null,
                        )
                    }
                }
                is SafSingleDeleteOutcome.Failed -> {
                    _uiState.update {
                        it.copy(
                            isDeletingSafBackups = false,
                            isLoadingSafArchives = false,
                            safLocalArchives = if (outcome.clearArchives) emptyList() else it.safLocalArchives,
                            safArchivePickerError = outcome.message,
                            statusMessage = outcome.message,
                            statusKind = BackupStatusKind.ERROR,
                            failedOperation = BackupRetryOperation.SafDeleteArchive(archive = archive, treeUri = treeUri),
                        )
                    }
                }
            }
        }

        private suspend fun reconcilePrimarySafFolderAfterDelete(
            archive: SafArchiveEntry,
            treeUri: String,
            remainingArchives: List<SafArchiveEntry>,
        ): SafFolderConfig? =
            withContext(effectiveIoDispatcher) {
                val safConfig = configRepository.getSafFolderConfig() ?: return@withContext null
                if (treeUri != safConfig.treeUri) return@withContext safConfig
                val removedLatestTracked =
                    (safConfig.lastArchiveFileName != null && archive.name == safConfig.lastArchiveFileName) ||
                        (
                            safConfig.lastArchiveFileName == null &&
                                remainingArchives.none { it.lastModifiedEpochMs > archive.lastModifiedEpochMs }
                        )
                if (remainingArchives.isEmpty()) {
                    configRepository.updateLastSafBackupWatermark(null)
                    val reconciled =
                        safConfig.copy(
                            lastArchiveFileName = null,
                            lastArchiveSizeBytes = null,
                            lastVerifiedEpochMs = null,
                        )
                    configRepository.updateSafFolderConfig(reconciled)
                    return@withContext reconciled
                }
                if (!removedLatestTracked) {
                    return@withContext safConfig
                }
                configRepository.updateLastSafBackupWatermark(null)
                val newestRemaining =
                    remainingArchives.maxByOrNull { it.lastModifiedEpochMs } ?: remainingArchives.first()
                val reconciled =
                    safConfig.copy(
                        lastArchiveFileName = newestRemaining.name,
                        lastArchiveSizeBytes = newestRemaining.sizeBytes,
                        lastVerifiedEpochMs = newestRemaining.lastModifiedEpochMs.takeIf { it > 0L },
                    )
                configRepository.updateSafFolderConfig(reconciled)
                reconciled
            }

        fun onRequestDeleteAllDriveBackups() {
            if (!_uiState.value.isDriveSupportedInFlavor) return
            _uiState.update { it.copy(showDeleteAllDriveDialog = true) }
        }

        fun onDismissDeleteAllDriveBackups() {
            _uiState.update { it.copy(showDeleteAllDriveDialog = false) }
        }

        fun onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified: Boolean = false) {
            if (!_uiState.value.isDriveSupportedInFlavor || _uiState.value.isDeletingDriveBackups) {
                authGate.revokeDriveDelete()
                return
            }
            if (isFinanceLockLocked() && !financeVerified) {
                authGate.revokeDriveDelete()
                _uiState.update {
                    it.copy(
                        showDeleteAllDriveDialog = false,
                        statusMessage =
                            resources.resolveString(
                                R.string.backup_auth_required_drive_delete_error,
                                AUTH_REQUIRED_DRIVE_DELETE_ERROR,
                            ),
                        statusKind = BackupStatusKind.ERROR,
                        failedOperation = BackupRetryOperation.DriveDeleteAll,
                    )
                }
                return
            }
            authGate.authorizeDriveDelete()
            onConfirmDeleteAllDriveBackups()
        }

        fun onConfirmDeleteAllDriveBackups() {
            if (!_uiState.value.isDriveSupportedInFlavor || _uiState.value.isDeletingDriveBackups) return
            if (!authGate.consumeDriveDelete()) {
                val authError = resources.resolveString(R.string.backup_auth_required_drive_delete_error, AUTH_REQUIRED_DRIVE_DELETE_ERROR)
                _uiState.update {
                    it.copy(
                        showDeleteAllDriveDialog = false,
                        statusMessage = authError,
                        statusKind = BackupStatusKind.ERROR,
                        failedOperation = BackupRetryOperation.DriveDeleteAll,
                    )
                }
                return
            }
            val progressMsg = resources.resolveString(R.string.backup_drive_delete_all_progress, "Deleting all cloud backups…")
            _uiState.update {
                it.copy(
                    showDeleteAllDriveDialog = false,
                    isDeletingDriveBackups = true,
                    statusMessage = progressMsg,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
                )
            }
            viewModelScope.launch {
                val result =
                    deleteAllDriveBackupsForActiveScope(
                        configRepository = configRepository,
                        driveOAuthClient = driveOAuthClient,
                        driveSyncClient = driveSyncClient,
                        nowEpochMs = clockEpochMs(),
                        ioDispatcher = effectiveIoDispatcher,
                        resources = resources,
                    )
                when (result) {
                    is DriveDeleteAllResult.Success ->
                        _uiState.update {
                            it.copy(
                                isDeletingDriveBackups = false,
                                driveStatus = result.updatedDriveStatus ?: it.driveStatus,
                                driveRemoteArchives = emptyList(),
                                statusMessage = BackupStatusMessageFormatter.deleteAllDriveSuccess(result, resources),
                                statusKind = BackupStatusKind.SUCCESS,
                                failedOperation = null,
                            )
                        }
                    is DriveDeleteAllResult.Failed ->
                        _uiState.update {
                            it.copy(
                                isDeletingDriveBackups = false,
                                statusMessage = result.message,
                                statusKind = BackupStatusKind.ERROR,
                                failedOperation = BackupRetryOperation.DriveDeleteAll,
                            )
                        }
                }
            }
        }

        private fun refreshDefaultSmsRoleStatusOnResume() {
            defaultSmsRoleResumeRefreshJob?.cancel()
            if (_uiState.value.failedOperation != BackupRetryOperation.RequestDefaultSmsRole) return
            defaultSmsRoleResumeRefreshJob =
                viewModelScope.launch {
                    val canWriteSms =
                        withContext(effectiveIoDispatcher) {
                            restoreManager.canWriteSmsToDevice()
                        }
                    if (canWriteSms) {
                        _uiState.update { current ->
                            if (current.failedOperation == BackupRetryOperation.RequestDefaultSmsRole) {
                                current.copy(
                                    statusMessage = null,
                                    statusKind = BackupStatusKind.INFO,
                                    failedOperation = null,
                                )
                            } else {
                                current
                            }
                        }
                    }
                }
        }

        fun onRequestXmlImport() {
            if (_uiState.value.isImportingXml ||
                _uiState.value.pendingXmlImportPickerLaunch ||
                xmlImportRoleCheckJob?.isActive == true
            ) {
                return
            }
            xmlImportRoleCheckJob =
                viewModelScope.launch {
                    val canWriteSms =
                        withContext(effectiveIoDispatcher) {
                            restoreManager.canWriteSmsToDevice()
                        }
                    if (!canWriteSms) {
                        _uiState.update {
                            it.copy(
                                pendingXmlImportPickerLaunch = false,
                                xmlImportProgressLabel = null,
                                statusMessage =
                                    resolveRoleRequiredMessage(
                                        resId = R.string.backup_xml_import_role_required,
                                        fallback = XmlImportOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
                                        resources = resources,
                                        appName = options.appName,
                                    ),
                                statusKind = BackupStatusKind.ERROR,
                                failedOperation = BackupRetryOperation.RequestDefaultSmsRole,
                            )
                        }
                        return@launch
                    }
                    _uiState.update { current ->
                        if (current.isImportingXml) {
                            current
                        } else {
                            current.copy(pendingXmlImportPickerLaunch = true)
                        }
                    }
                }
        }

        fun onXmlImportPickerLaunched() {
            _uiState.update { it.copy(pendingXmlImportPickerLaunch = false) }
        }

        private fun launchXmlStreamOperation(
            progressLabel: String,
            block: suspend () -> Unit,
        ) {
            _uiState.update {
                it.copy(
                    isImportingXml = true,
                    xmlImportProgressLabel = progressLabel,
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
                )
            }
            viewModelScope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            isImportingXml = false,
                            xmlImportProgressLabel = null,
                            statusMessage =
                                sanitizeBackupErrorMessage(
                                    e.message,
                                    resources.resolveString(
                                        R.string.backup_xml_import_error,
                                        "XML import could not be completed. Please try again.",
                                    ),
                                ),
                            statusKind = BackupStatusKind.ERROR,
                            failedOperation = BackupRetryOperation.XmlImport,
                        )
                    }
                }
            }
        }

        private fun applyXmlRoleRequiredState() {
            val roleMessage =
                resolveRoleRequiredMessage(
                    resId = R.string.backup_xml_import_role_required,
                    fallback = XmlImportOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
                    resources = resources,
                    appName = options.appName,
                )
            _uiState.update {
                it.copy(
                    isImportingXml = false,
                    xmlImportProgressLabel = null,
                    statusMessage = roleMessage,
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.RequestDefaultSmsRole,
                )
            }
        }

        fun onPreviewXmlStream(
            openInputStream: () -> InputStream?,
            displayName: String? = null,
        ) {
            if (_uiState.value.isImportingXml || _uiState.value.isRestoring) return
            val resolvedName = displayName?.takeIf { it.isNotBlank() } ?: "sms-backup.xml"
            launchXmlStreamOperation(
                progressLabel =
                    resources.resolveString(
                        R.string.backup_xml_preview_scanning,
                        "Scanning XML backup…",
                    ),
            ) {
                val outcome = runXmlPreview(openInputStream)
                applyXmlPreviewOutcome(outcome, openInputStream, resolvedName)
            }
        }

        private suspend fun runXmlPreview(openInputStream: () -> InputStream?): XmlPreviewOutcome =
            withContext(effectiveIoDispatcher) {
                if (!restoreManager.canWriteSmsToDevice()) {
                    return@withContext XmlPreviewOutcome.RoleRequired()
                }
                val stream =
                    openInputStream()
                        ?: throw IOException(
                            resources.resolveString(
                                R.string.backup_xml_open_file_error,
                                "Could not open selected XML file",
                            ),
                        )
                stream.use { input ->
                    restoreManager.previewMessageBackupStream(input)
                }
            }

        private fun applyXmlPreviewOutcome(
            outcome: XmlPreviewOutcome,
            openInputStream: () -> InputStream?,
            displayName: String,
        ) {
            when (outcome) {
                is XmlPreviewOutcome.RoleRequired -> {
                    applyXmlRoleRequiredState()
                }

                is XmlPreviewOutcome.Ready -> {
                    clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
                    _uiState.update {
                        it.copy(
                            isImportingXml = false,
                            xmlImportProgressLabel = null,
                            pendingRestorePreview =
                                PendingRestorePreview(
                                    archiveSource =
                                        RestoreArchiveSource.XmlStream(
                                            openInputStream = openInputStream,
                                            displayName = displayName,
                                        ),
                                    displayName = displayName,
                                    verifiedPayloadSha256 = "",
                                    preview = outcome.preview,
                                    selection = outcome.preview.defaultSelection(),
                                    overwriteExistingConflicts = false,
                                    credential = null,
                                ),
                        )
                    }
                }
            }
        }

        fun onImportXmlStream(
            openInputStream: () -> InputStream?,
            overwriteExisting: Boolean = false,
            contentSelection: RestoreContentSelection = RestoreContentSelection(),
        ) {
            if (_uiState.value.isImportingXml) return
            launchXmlStreamOperation(
                progressLabel =
                    resources.resolveString(
                        R.string.backup_xml_import_reading,
                        "Reading XML backup…",
                    ),
            ) {
                applyXmlImportOutcome(runXmlImport(openInputStream, overwriteExisting, contentSelection))
            }
        }

        private fun applyXmlImportOutcome(outcome: XmlImportOutcome) {
            when (outcome) {
                is XmlImportOutcome.RoleRequired -> {
                    applyXmlRoleRequiredState()
                }

                is XmlImportOutcome.Completed -> {
                    val report = outcome.report
                    val summary = BackupStatusMessageFormatter.xmlImportComplete(report, resources)
                    val hasWarnings =
                        report.missingAttachments > 0 || report.skippedMalformed > 0 || report.warnings.isNotEmpty()
                    val kind = if (hasWarnings) BackupStatusKind.WARNING else BackupStatusKind.SUCCESS
                    _uiState.update {
                        it.copy(
                            isImportingXml = false,
                            xmlImportProgressLabel = summary,
                            statusMessage = summary,
                            statusKind = kind,
                            failedOperation = null,
                        )
                    }
                }
            }
        }

        private suspend fun runXmlImport(
            openInputStream: () -> InputStream?,
            overwriteExisting: Boolean,
            contentSelection: RestoreContentSelection = RestoreContentSelection(),
        ): XmlImportOutcome =
            withContext(effectiveIoDispatcher) {
                if (!restoreManager.canWriteSmsToDevice()) {
                    return@withContext XmlImportOutcome.RoleRequired()
                }
                val stream =
                    openInputStream()
                        ?: throw IOException(
                            resources.resolveString(
                                R.string.backup_xml_open_file_error,
                                "Could not open selected XML file",
                            ),
                        )
                stream.use { input ->
                    restoreManager.importMessageBackupStream(
                        inputStream = input,
                        overwriteExisting = overwriteExisting,
                        stagingDirectory = restoreStagingDirectoryProvider.getStagingDirectory(),
                        onProgress = { progress ->
                            val skippedText =
                                resources?.getQuantityString(
                                    R.plurals.backup_xml_import_duplicates_skipped,
                                    progress.skippedDuplicates,
                                    progress.skippedDuplicates,
                                ) ?: "${progress.skippedDuplicates} " +
                                    ChoiceFormat("0#duplicates|1#duplicate|2#duplicates").format(progress.skippedDuplicates)
                            _uiState.update {
                                it.copy(
                                    xmlImportProgressLabel =
                                        resources.resolveString(
                                            R.string.backup_xml_import_progress,
                                            "Processed ${progress.processedElements} · " +
                                                "Imported ${progress.importedSms} SMS, ${progress.importedMms} MMS · " +
                                                "Skipped $skippedText",
                                            progress.processedElements,
                                            progress.importedSms,
                                            progress.importedMms,
                                            skippedText,
                                        ),
                                )
                            }
                        },
                        contentSelection = contentSelection,
                    )
                }
            }

        private fun reportPlaintextExportAuthRequired() {
            lastValidatedPlaintextPreviewCount = null
            _uiState.update {
                it.copy(
                    showPlaintextExportDialog = false,
                    statusMessage =
                        resources.resolveString(
                            R.string.backup_auth_required_plaintext_export_error,
                            AUTH_REQUIRED_PLAINTEXT_EXPORT_ERROR,
                        ),
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.PlaintextExport,
                )
            }
        }

        fun onPlaintextExportAuthenticated(financeVerified: Boolean = false) {
            if (isFinanceLockLocked() && !financeVerified) {
                authGate.revokePlaintextExport()
                reportPlaintextExportAuthRequired()
                return
            }
            val realVaultAuthorized = canAccessRealVault()
            lastValidatedPlaintextPreviewCount = null
            plaintextConversationPickerJob?.cancel()
            authGate.authorizePlaintextExport(
                financeVerified = financeVerified,
                realVaultAuthorized = realVaultAuthorized,
            )
            _uiState.update {
                resetPlaintextConversationPickerState(it).copy(
                    showPlaintextExportDialog = true,
                    failedOperation = null,
                )
            }
        }

        fun onUpdatePlaintextExportPreview(
            format: PlaintextExportFormat,
            includeVaultAndTrash: Boolean,
            dateRange: ExportDateRangeFilter,
            includedThreadIds: Set<Long> = _uiState.value.plaintextExportIncludedThreadIds,
        ) {
            activePlaintextPreviewCountJob?.cancel()
            lastValidatedPlaintextPreviewCount = null
            val effectiveIncludeVault =
                includeVaultAndTrash && authGate.isRealVaultAuthorizedForPlaintextExport && canAccessRealVault()
            lastPlaintextPreviewCriteria =
                PlaintextPreviewCriteria(
                    format = format,
                    includeVaultAndTrash = effectiveIncludeVault,
                    dateRange = dateRange,
                )
            val normalizedBounds = dateRange.normalizedBounds
            _uiState.update {
                it.copy(
                    isCountingPlaintextExportMatches = true,
                    plaintextExportPreviewCount = null,
                )
            }
            activePlaintextPreviewCountJob =
                viewModelScope.launch {
                    try {
                        val effectiveThreadIds =
                            sanitizePlaintextThreadIdsIfVaultExcluded(
                                effectiveIncludeVault = effectiveIncludeVault,
                                includedThreadIds = includedThreadIds,
                            )
                        val count =
                            countPlaintextExportMatches(
                                format = format,
                                includeVaultAndTrash = effectiveIncludeVault,
                                dateRange = dateRange,
                                includedThreadIds = effectiveThreadIds,
                            )
                        recordPlaintextPreviewCount(
                            PlaintextPreviewCountCache(
                                format = format,
                                effectiveIncludeVault = effectiveIncludeVault,
                                normalizedBounds = normalizedBounds,
                                includedThreadIds = effectiveThreadIds,
                                count = count,
                            ),
                        )
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        clearPlaintextPreviewCountOnError()
                    }
                }
        }

        private fun recordPlaintextPreviewCount(cache: PlaintextPreviewCountCache) {
            lastValidatedPlaintextPreviewCount = cache
            _uiState.update {
                it.copy(
                    isCountingPlaintextExportMatches = false,
                    plaintextExportPreviewCount = cache.count,
                )
            }
        }

        private fun clearPlaintextPreviewCountOnError() {
            lastValidatedPlaintextPreviewCount = null
            _uiState.update {
                it.copy(
                    isCountingPlaintextExportMatches = false,
                    plaintextExportPreviewCount = null,
                )
            }
        }

        private suspend fun sanitizePlaintextThreadIdsIfVaultExcluded(
            effectiveIncludeVault: Boolean,
            includedThreadIds: Set<Long>,
        ): Set<Long> {
            if (effectiveIncludeVault || !plaintextSelectionMayContainVaultThreads || includedThreadIds.isEmpty()) {
                if (!effectiveIncludeVault) {
                    plaintextSelectionMayContainVaultThreads = false
                }
                return includedThreadIds
            }
            val allowedIds =
                preEstimator?.let { estimator ->
                    withContext(effectiveIoDispatcher) {
                        estimator.listConversations(includeVaultAndTrash = false)
                    }.asSequence().map { it.threadId }.toSet()
                } ?: emptySet()
            val sanitized = includedThreadIds.intersect(allowedIds)
            plaintextSelectionMayContainVaultThreads = false
            if (sanitized != _uiState.value.plaintextExportIncludedThreadIds) {
                _uiState.update { it.copy(plaintextExportIncludedThreadIds = sanitized) }
            }
            return sanitized
        }

        private suspend fun countPlaintextExportMatches(
            format: PlaintextExportFormat,
            includeVaultAndTrash: Boolean,
            dateRange: ExportDateRangeFilter,
            includedThreadIds: Set<Long>,
        ): Int =
            withContext(effectiveIoDispatcher) {
                configRepository.openStreamingBackupSource(clockEpochMs()).use { dataSource ->
                    PlaintextMessageExporter().countMatchingMessages(
                        dataSource = dataSource,
                        format = format,
                        includeVaultAndTrash = includeVaultAndTrash,
                        startEpochMs = dateRange.startEpochMs,
                        endEpochMs = dateRange.endEpochMs,
                        isRealVaultExportAuthorized = { includeVaultAndTrash && canAccessRealVault() },
                        includedThreadIds = includedThreadIds,
                    )
                }
            }

        private fun applyZeroMatchPlaintextExportNotice(
            updatePreviewCount: Boolean,
            hasDateFilter: Boolean = true,
            hasConversationFilter: Boolean = false,
        ) {
            val noMatchesMsg =
                when {
                    hasConversationFilter && hasDateFilter ->
                        resources.resolveString(
                            R.string.backup_plaintext_export_no_matches_conversations_and_date,
                            "No messages match the selected conversations and date range. Nothing was exported.",
                        )
                    hasConversationFilter ->
                        resources.resolveString(
                            R.string.backup_plaintext_export_no_matches_conversations,
                            "No messages match the selected conversations. Nothing was exported.",
                        )
                    else ->
                        resources.resolveString(
                            R.string.backup_plaintext_export_no_matches,
                            "No messages match the selected date range. Nothing was exported.",
                        )
                }
            _uiState.update { state ->
                state.copy(
                    isExportingPlaintext = false,
                    plaintextExportProgressLabel = null,
                    isCountingPlaintextExportMatches = false,
                    plaintextExportPreviewCount =
                        if (updatePreviewCount) 0 else state.plaintextExportPreviewCount,
                    statusMessage = noMatchesMsg,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
                )
            }
        }

        private fun updatePlaintextExportProgress(
            exportedCount: Int,
            formatUpper: String,
        ) {
            val progressLabel =
                resources?.getQuantityString(
                    R.plurals.backup_plaintext_export_progress,
                    exportedCount,
                    exportedCount,
                    formatUpper,
                ) ?: "Exported $exportedCount " +
                    "${ChoiceFormat("0#messages|1#message|2#messages").format(exportedCount)} " +
                    "to $formatUpper…"
            _uiState.update { it.copy(plaintextExportProgressLabel = progressLabel) }
        }

        private fun applyPlaintextExportOutcome(
            result: com.mysmsapp.privatesms.feature.backup.export.PlaintextExportResult,
            formatUpper: String,
            hasDateFilter: Boolean = true,
            hasConversationFilter: Boolean = false,
        ) {
            if (result.abortedNoMatches || result.exportedCount == 0) {
                applyZeroMatchPlaintextExportNotice(
                    updatePreviewCount = false,
                    hasDateFilter = hasDateFilter,
                    hasConversationFilter = hasConversationFilter,
                )
                return
            }
            val doneMsg = formatPlaintextExportCompleteMessage(result = result, formatUpper = formatUpper)
            val outcomeKind = if (result.omittedMediaCount > 0) BackupStatusKind.WARNING else BackupStatusKind.SUCCESS
            _uiState.update {
                it.copy(
                    isExportingPlaintext = false,
                    plaintextExportProgressLabel = doneMsg,
                    statusMessage = doneMsg,
                    statusKind = outcomeKind,
                    failedOperation = null,
                )
            }
        }

        private fun formatPlaintextExportCompleteMessage(
            result: com.mysmsapp.privatesms.feature.backup.export.PlaintextExportResult,
            formatUpper: String,
        ): String {
            val msgWord = ChoiceFormat("0#messages|1#message|2#messages").format(result.exportedCount)
            val mediaText =
                result.exportedMediaCount.takeIf { it > 0 }?.let { count ->
                    resources?.getQuantityString(R.plurals.backup_plaintext_export_media_exported, count, count)
                        ?: "$count ${ChoiceFormat("0#media attachments|1#media attachment|2#media attachments").format(count)}"
                }
            val omittedText =
                result.omittedMediaCount.takeIf { it > 0 }?.let { count ->
                    resources?.getQuantityString(R.plurals.backup_plaintext_export_media_omitted, count, count)
                        ?: "$count ${
                            ChoiceFormat(
                                "0#unreadable attachments omitted|1#unreadable attachment omitted|2#unreadable attachments omitted",
                            )
                                .format(count)
                        }"
                }
            val n = result.exportedCount
            return when {
                mediaText != null && omittedText != null ->
                    resources?.getQuantityString(
                        R.plurals.backup_plaintext_export_complete_with_media_and_omitted,
                        n,
                        n,
                        mediaText,
                        formatUpper,
                        omittedText,
                    ) ?: "Exported $n $msgWord and $mediaText to unencrypted $formatUpper (OTPs redacted); $omittedText."
                omittedText != null ->
                    resources?.getQuantityString(
                        R.plurals.backup_plaintext_export_complete_with_omitted_media,
                        n,
                        n,
                        formatUpper,
                        omittedText,
                    ) ?: "Exported $n $msgWord to unencrypted $formatUpper (OTPs redacted); $omittedText."
                mediaText != null ->
                    resources?.getQuantityString(
                        R.plurals.backup_plaintext_export_complete_with_media,
                        n,
                        n,
                        mediaText,
                        formatUpper,
                    ) ?: "Exported $n $msgWord and $mediaText to unencrypted $formatUpper (OTPs redacted)."
                else ->
                    resources?.getQuantityString(R.plurals.backup_plaintext_export_complete, n, n, formatUpper)
                        ?: "Exported $n $msgWord to unencrypted $formatUpper (OTPs redacted)."
            }
        }

        fun onConfirmPlaintextExportWithPrecheck(
            format: PlaintextExportFormat,
            includeVaultAndTrash: Boolean,
            dateRange: ExportDateRangeFilter,
            onReadyToLaunchPicker: () -> Unit,
            includedThreadIds: Set<Long> = _uiState.value.plaintextExportIncludedThreadIds,
        ) {
            if (includeVaultAndTrash && (!authGate.isRealVaultAuthorizedForPlaintextExport || !canAccessRealVault())) {
                rejectPlaintextVaultExport()
                return
            }
            val hasDateFilter = !dateRange.isUnfiltered
            val hasConversationFilter = includedThreadIds.isNotEmpty()
            val cachedCount =
                findReusablePlaintextPreviewCount(
                    format = format,
                    includeVaultAndTrash = includeVaultAndTrash,
                    dateRange = dateRange,
                    includedThreadIds = includedThreadIds,
                )
            if (cachedCount != null) {
                activePlaintextPreviewCountJob?.cancel()
                activePlaintextPrecheckJob?.cancel()
                if (cachedCount == 0) {
                    applyZeroMatchPlaintextExportNotice(
                        updatePreviewCount = true,
                        hasDateFilter = hasDateFilter,
                        hasConversationFilter = hasConversationFilter,
                    )
                } else if (onConfirmPlaintextExportForPicker(includeVaultAndTrash)) {
                    onReadyToLaunchPicker()
                }
                return
            }
            activePlaintextPreviewCountJob?.cancel()
            activePlaintextPrecheckJob?.cancel()
            _uiState.update { it.copy(isCountingPlaintextExportMatches = true) }
            activePlaintextPrecheckJob =
                viewModelScope.launch {
                    try {
                        val count =
                            countPlaintextExportMatches(
                                format = format,
                                includeVaultAndTrash = includeVaultAndTrash,
                                dateRange = dateRange,
                                includedThreadIds = includedThreadIds,
                            )
                        completePlaintextPrecheck(
                            count = count,
                            includeVaultAndTrash = includeVaultAndTrash,
                            hasDateFilter = hasDateFilter,
                            hasConversationFilter = hasConversationFilter,
                            onReadyToLaunchPicker = onReadyToLaunchPicker,
                        )
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        _uiState.update { it.copy(isCountingPlaintextExportMatches = false) }
                        if (onConfirmPlaintextExportForPicker(includeVaultAndTrash)) {
                            onReadyToLaunchPicker()
                        }
                    }
                }
        }

        private fun completePlaintextPrecheck(
            count: Int,
            includeVaultAndTrash: Boolean,
            hasDateFilter: Boolean,
            hasConversationFilter: Boolean,
            onReadyToLaunchPicker: () -> Unit,
        ) {
            if (count == 0) {
                applyZeroMatchPlaintextExportNotice(
                    updatePreviewCount = true,
                    hasDateFilter = hasDateFilter,
                    hasConversationFilter = hasConversationFilter,
                )
            } else if (onConfirmPlaintextExportForPicker(includeVaultAndTrash)) {
                _uiState.update {
                    it.copy(
                        isCountingPlaintextExportMatches = false,
                        plaintextExportPreviewCount = count,
                    )
                }
                onReadyToLaunchPicker()
            } else {
                _uiState.update { it.copy(isCountingPlaintextExportMatches = false) }
            }
        }

        private fun findReusablePlaintextPreviewCount(
            format: PlaintextExportFormat,
            includeVaultAndTrash: Boolean,
            dateRange: ExportDateRangeFilter,
            includedThreadIds: Set<Long>,
        ): Int? {
            val cached = lastValidatedPlaintextPreviewCount ?: return null
            val currentState = _uiState.value
            if (currentState.isCountingPlaintextExportMatches || currentState.plaintextExportPreviewCount == null) {
                return null
            }
            val matchesCriteria =
                cached.format == format &&
                    cached.effectiveIncludeVault == includeVaultAndTrash &&
                    cached.normalizedBounds == dateRange.normalizedBounds &&
                    cached.includedThreadIds == includedThreadIds
            return if (matchesCriteria) cached.count else null
        }

        fun onConfirmPlaintextExportForPicker(includeVaultAndTrash: Boolean): Boolean {
            if (includeVaultAndTrash && (!authGate.isRealVaultAuthorizedForPlaintextExport || !canAccessRealVault())) {
                rejectPlaintextVaultExport()
                return false
            }
            activePlaintextPreviewCountJob?.cancel()
            plaintextConversationPickerJob?.cancel()
            lastValidatedPlaintextPreviewCount = null
            _uiState.update {
                resetPlaintextConversationPickerState(it).copy(
                    showPlaintextExportDialog = false,
                    isCountingPlaintextExportMatches = false,
                )
            }
            return true
        }

        fun onCancelPlaintextExportAuth() {
            activePlaintextPreviewCountJob?.cancel()
            activePlaintextPrecheckJob?.cancel()
            plaintextConversationPickerJob?.cancel()
            lastValidatedPlaintextPreviewCount = null
            authGate.revokePlaintextExport()
            _uiState.update {
                resetPlaintextConversationPickerState(it).copy(
                    showPlaintextExportDialog = false,
                    isCountingPlaintextExportMatches = false,
                    plaintextExportPreviewCount = null,
                )
            }
        }

        fun onPlaintextExportOrphanedDestination(onDeleteEmptyDestination: (() -> Unit)? = null) {
            deleteEmptyPlaintextDestinationAsync(onDeleteEmptyDestination)
            activePlaintextPreviewCountJob?.cancel()
            activePlaintextPrecheckJob?.cancel()
            plaintextConversationPickerJob?.cancel()
            lastValidatedPlaintextPreviewCount = null
            authGate.revokePlaintextExport()
            _uiState.update {
                resetPlaintextConversationPickerState(it).copy(
                    showPlaintextExportDialog = false,
                    isCountingPlaintextExportMatches = false,
                    plaintextExportPreviewCount = null,
                    statusMessage =
                        resources.resolveString(
                            R.string.backup_plaintext_export_interrupted_error,
                            "Unencrypted export could not be resumed. Please try again.",
                        ),
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.PlaintextExport,
                )
            }
        }

        fun onOpenPlaintextExportDialog(show: Boolean) {
            if (!show) {
                activePlaintextPreviewCountJob?.cancel()
                activePlaintextPrecheckJob?.cancel()
                plaintextConversationPickerJob?.cancel()
                lastValidatedPlaintextPreviewCount = null
                _uiState.update {
                    resetPlaintextConversationPickerState(it).copy(
                        showPlaintextExportDialog = false,
                        isCountingPlaintextExportMatches = false,
                        plaintextExportPreviewCount = null,
                    )
                }
                return
            }
            if (!authGate.isPlaintextExportAuthorized || isFinanceLockBlockingPlaintextExport()) {
                reportPlaintextExportAuthRequired()
                return
            }
            _uiState.update { it.copy(showPlaintextExportDialog = true) }
        }

        private fun isFinanceLockBlockingPlaintextExport(): Boolean = isFinanceLockLocked() && !authGate.isFinanceVerifiedForPlaintextExport

        private fun isVaultSessionBlockedForExport(): Boolean {
            val vault = vaultAuthSessionManager ?: return false
            if (!vault.isAuthStateHydrated.value || vault.hasPinStorageReadError.value) {
                return true
            }
            vault.checkVaultAutoLockOnTimeout()
            return vault.vaultSessionMode.value == VaultSessionMode.UNLOCKED_DECOY
        }

        private fun canAccessRealVault(): Boolean {
            val vault = vaultAuthSessionManager ?: return true
            if (isVaultSessionBlockedForExport()) {
                return false
            }
            return !vault.isPinConfigured.value || vault.vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL
        }

        private fun isRealVaultExportAuthorizedForStream(): Boolean {
            if (!authGate.isRealVaultAuthorizedForPlaintextExport) return false
            if (isVaultSessionBlockedForExport()) return false
            if (canAccessRealVault()) return true
            val isLockedAfterPickerStop =
                authGate.isRealVaultPreservedForPickerStop &&
                    vaultAuthSessionManager?.vaultSessionMode?.value == VaultSessionMode.LOCKED
            return isLockedAfterPickerStop
        }

        private fun realVaultExportPredicate(
            includeVaultAndTrash: Boolean,
            preservedAcrossPicker: Boolean,
        ): () -> Boolean =
            when {
                !includeVaultAndTrash -> { -> false }
                preservedAcrossPicker -> { -> !isVaultSessionBlockedForExport() }
                else -> { -> canAccessRealVault() }
            }

        private fun rejectPlaintextVaultExport() {
            plaintextConversationPickerJob?.cancel()
            lastValidatedPlaintextPreviewCount = null
            authGate.revokePlaintextExport()
            _uiState.update {
                resetPlaintextConversationPickerState(it).copy(
                    showPlaintextExportDialog = false,
                    statusMessage =
                        resources.resolveString(
                            R.string.backup_auth_required_plaintext_vault_export_error,
                            AUTH_REQUIRED_PLAINTEXT_VAULT_EXPORT_ERROR,
                        ),
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.PlaintextExport,
                )
            }
        }

        private fun deleteEmptyPlaintextDestinationIfNeeded(
            result: com.mysmsapp.privatesms.feature.backup.export.PlaintextExportResult,
            onDeleteEmptyDestination: (() -> Unit)?,
        ) {
            if (result.abortedNoMatches || result.exportedCount == 0) {
                runCatching { onDeleteEmptyDestination?.invoke() }
            }
        }

        private fun deleteEmptyPlaintextDestinationAsync(onDeleteEmptyDestination: (() -> Unit)?) {
            if (onDeleteEmptyDestination == null) return
            viewModelScope.launch(effectiveIoDispatcher) {
                runCatching { onDeleteEmptyDestination.invoke() }
            }
        }

        private fun rejectPlaintextExportAuthRequired() {
            plaintextConversationPickerJob?.cancel()
            authGate.revokePlaintextExport()
            _uiState.update {
                resetPlaintextConversationPickerState(it).copy(
                    showPlaintextExportDialog = false,
                    statusMessage =
                        resources.resolveString(
                            R.string.backup_auth_required_plaintext_export_error,
                            AUTH_REQUIRED_PLAINTEXT_EXPORT_ERROR,
                        ),
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.PlaintextExport,
                )
            }
        }

        @Suppress("LongMethod", "LongParameterList")
        fun onExportPlaintextToStream(
            format: PlaintextExportFormat,
            includeVaultAndTrash: Boolean,
            openOutputStream: () -> OutputStream?,
            startEpochMs: Long? = null,
            endEpochMs: Long? = null,
            onDeleteEmptyDestination: (() -> Unit)? = null,
            includeMmsMedia: Boolean = true,
            includedThreadIds: Set<Long> = emptySet(),
        ) {
            if (_uiState.value.isExportingPlaintext) {
                deleteEmptyPlaintextDestinationAsync(onDeleteEmptyDestination)
                return
            }
            activePlaintextPreviewCountJob?.cancel()
            activePlaintextPrecheckJob?.cancel()
            if (isFinanceLockBlockingPlaintextExport() || !authGate.isPlaintextExportAuthorized) {
                deleteEmptyPlaintextDestinationAsync(onDeleteEmptyDestination)
                rejectPlaintextExportAuthRequired()
                return
            }
            if (includeVaultAndTrash && !isRealVaultExportAuthorizedForStream()) {
                deleteEmptyPlaintextDestinationAsync(onDeleteEmptyDestination)
                rejectPlaintextVaultExport()
                return
            }
            val preservedAcrossPicker = authGate.isRealVaultPreservedForPickerStop
            if (!authGate.consumePlaintextExport()) {
                deleteEmptyPlaintextDestinationAsync(onDeleteEmptyDestination)
                rejectPlaintextExportAuthRequired()
                return
            }
            val realVaultAuthorizedPredicate =
                realVaultExportPredicate(
                    includeVaultAndTrash = includeVaultAndTrash,
                    preservedAcrossPicker = preservedAcrossPicker,
                )
            val formatDisplayName = resources.resolveString(format.displayNameRes, format.displayName)
            val formatUpper = format.extension.uppercase(java.util.Locale.ROOT)
            _uiState.update {
                it.copy(
                    showPlaintextExportDialog = false,
                    isExportingPlaintext = true,
                    plaintextExportProgressLabel =
                        resources.resolveString(
                            R.string.backup_plaintext_export_starting,
                            "Exporting $formatDisplayName (OTPs redacted)…",
                            formatDisplayName,
                        ),
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
                )
            }
            activePlaintextExportJob =
                viewModelScope.launch {
                    try {
                        val result =
                            withContext(effectiveIoDispatcher) {
                                val output =
                                    openOutputStream()
                                        ?: throw IOException(
                                            resources.resolveString(
                                                R.string.backup_plaintext_open_destination_error,
                                                "Could not open destination file",
                                            ),
                                        )
                                configRepository
                                    .openStreamingBackupSource(clockEpochMs())
                                    .use { dataSource ->
                                        output.use { out ->
                                            PlaintextMessageExporter().exportStream(
                                                dataSource = dataSource,
                                                format = format,
                                                outputStream = out,
                                                includeVaultAndTrash = includeVaultAndTrash,
                                                startEpochMs = startEpochMs,
                                                endEpochMs = endEpochMs,
                                                isRealVaultExportAuthorized = realVaultAuthorizedPredicate,
                                                onProgress = { progress ->
                                                    updatePlaintextExportProgress(progress.exportedCount, formatUpper)
                                                },
                                                includeMmsMedia = includeMmsMedia,
                                                includedThreadIds = includedThreadIds,
                                            )
                                        }
                                    }.also { exportResult ->
                                        deleteEmptyPlaintextDestinationIfNeeded(exportResult, onDeleteEmptyDestination)
                                    }
                            }
                        applyPlaintextExportOutcome(
                            result = result,
                            formatUpper = formatUpper,
                            hasDateFilter = startEpochMs != null || endEpochMs != null,
                            hasConversationFilter = includedThreadIds.isNotEmpty(),
                        )
                    } catch (_: CancellationException) {
                        val cancelledMsg =
                            resources.resolveString(
                                R.string.backup_plaintext_export_cancelled,
                                "Unencrypted export cancelled.",
                            )
                        _uiState.update {
                            it.copy(
                                isExportingPlaintext = false,
                                plaintextExportProgressLabel = cancelledMsg,
                                statusMessage = cancelledMsg,
                                statusKind = BackupStatusKind.ERROR,
                                failedOperation = BackupRetryOperation.PlaintextExport,
                            )
                        }
                    } catch (e: Exception) {
                        _uiState.update {
                            it.copy(
                                isExportingPlaintext = false,
                                plaintextExportProgressLabel = null,
                                statusMessage =
                                    sanitizeBackupErrorMessage(
                                        e.message,
                                        resources.resolveString(
                                            R.string.backup_plaintext_export_error,
                                            "Unencrypted export could not be completed. Please try again.",
                                        ),
                                    ),
                                statusKind = BackupStatusKind.ERROR,
                                failedOperation = BackupRetryOperation.PlaintextExport,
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
            onUpdateRetentionPolicy(BackupRetentionMode.COUNT, keepLastN)
        }

        fun onUpdateRetentionPolicy(
            mode: BackupRetentionMode,
            value: Int,
        ) {
            fun BackupScheduleConfig.withUpdatedRetention(): BackupScheduleConfig =
                when (mode) {
                    BackupRetentionMode.COUNT ->
                        copy(
                            retentionMode = BackupRetentionMode.COUNT,
                            keepLastN = value.coerceAtLeast(BackupRetentionPolicy.MIN_RETAINED_ARCHIVES),
                        )
                    BackupRetentionMode.DAYS ->
                        copy(
                            retentionMode = BackupRetentionMode.DAYS,
                            maxAgeDays = value.coerceAtLeast(1),
                        )
                }

            _uiState.update {
                it.copy(
                    showRetentionDialog = false,
                    scheduleConfig = it.scheduleConfig.withUpdatedRetention(),
                )
            }
            viewModelScope.launch {
                scheduleMutationMutex.withLock {
                    withContext(effectiveIoDispatcher) {
                        val updated = configRepository.getScheduleConfig().withUpdatedRetention()
                        configRepository.updateScheduleConfig(updated)
                    }
                }
                refreshStateSuspend()
            }
        }

        fun onOpenScheduleDialog(show: Boolean) {
            _uiState.update { it.copy(showScheduleDialog = show) }
        }

        fun onOpenRetentionDialog(show: Boolean) {
            _uiState.update { it.copy(showRetentionDialog = show) }
        }

        fun onPassphraseChangeAuthenticated() {
            authGate.setPassphraseChangeAuthorized(true)
            _uiState.update { it.copy(showPassphraseDialog = true, passphraseError = null) }
        }

        fun onOpenPassphraseDialog(show: Boolean) {
            if (!show) authGate.setPassphraseChangeAuthorized(false)
            _uiState.update { it.applyPassphraseDialogToggle(show, authGate.isPassphraseChangeAuthorized, resources) }
        }

        fun onSaveBackupPassphrase(passphrase: CharArray) {
            val isAuthorized = authGate.isPassphraseChangeAuthorized
            val validationError = validatePassphraseSaveRequest(isAuthorized, passphrase.size, resources)
            if (validationError != null) {
                SecretMemory.zeroize(passphrase)
                _uiState.update { it.applyPassphraseValidationError(validationError, isAuthError = !isAuthorized) }
                return
            }
            viewModelScope.launch {
                val saveError = persistBackupPassphrase(configRepository, effectiveIoDispatcher, passphrase, resources)
                if (saveError == null) authGate.setPassphraseChangeAuthorized(false)
                _uiState.update {
                    if (saveError == null) it.applyPassphraseSaved(resources) else it.copy(passphraseError = saveError)
                }
            }
        }

        fun onRevokeBackupAuthState(
            preservePendingPlaintextExport: Boolean = false,
            preserveArchiveViewerForExport: Boolean = false,
        ) {
            cancelRecoveryKeyLoad()
            cancelCredentialVerification()
            if (!preservePendingPlaintextExport) {
                activePlaintextPreviewCountJob?.cancel()
                activePlaintextPrecheckJob?.cancel()
            }
            authGate.revokeAll(preservePlaintextExport = preservePendingPlaintextExport)
            if (!preserveArchiveViewerForExport) {
                closeActiveArchiveViewerSession(preserveHandoff = false)
            }
            var revokedConfirmation: PendingRestoreConfirmation? = null
            var revokedPreview: PendingRestorePreview? = null
            _uiState.update { state ->
                revokedConfirmation = state.pendingRestoreConfirmation
                revokedPreview = state.pendingRestorePreview
                state.clearSensitiveDialogs(
                    preservePendingPlaintextExport = preservePendingPlaintextExport,
                    preserveArchiveViewer = preserveArchiveViewerForExport,
                )
            }
            clearPendingRestoreConfirmation(revokedConfirmation)
            clearPendingRestorePreview(revokedPreview)
        }

        fun onRecoveryKeyAuthenticated() {
            val requestGeneration = recoveryKeyLoadGeneration.incrementAndGet()
            recoveryKeyLoadJob?.cancel()
            recoveryKeyLoadJob =
                viewModelScope.launch {
                    try {
                        val key =
                            withContext(effectiveIoDispatcher) {
                                configRepository.getPrintableRecoveryKey()
                            }
                        currentCoroutineContext().ensureActive()
                        if (requestGeneration != recoveryKeyLoadGeneration.get()) return@launch
                        _uiState.update { it.copy(printableRecoveryKey = key, showRecoveryKeyDialog = true) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (requestGeneration != recoveryKeyLoadGeneration.get()) return@launch
                        _uiState.update {
                            it.copy(
                                showRecoveryKeyDialog = false,
                                printableRecoveryKey = "",
                                statusMessage =
                                    sanitizeBackupErrorMessage(
                                        e.message,
                                        resources.resolveString(
                                            R.string.backup_credentials_load_error,
                                            "Local backup credentials could not be loaded",
                                        ),
                                    ),
                                statusKind = BackupStatusKind.ERROR,
                            )
                        }
                    } finally {
                        if (requestGeneration == recoveryKeyLoadGeneration.get()) {
                            recoveryKeyLoadJob = null
                        }
                    }
                }
        }

        fun onDismissRecoveryKeyDialog() {
            cancelRecoveryKeyLoad()
            _uiState.update { it.copy(showRecoveryKeyDialog = false, printableRecoveryKey = "") }
        }

        private fun cancelRecoveryKeyLoad() {
            recoveryKeyLoadGeneration.incrementAndGet()
            recoveryKeyLoadJob?.cancel()
            recoveryKeyLoadJob = null
        }

        fun onOpenCredentialVerifyDialog(initialMode: RestoreUnlockMode = RestoreUnlockMode.PASSPHRASE) {
            cancelCredentialVerification()
            if (initialMode == RestoreUnlockMode.RECOVERY_KEY) {
                cancelRecoveryKeyLoad()
            }
            _uiState.update { state ->
                state.copy(
                    showRecoveryKeyDialog =
                        if (initialMode == RestoreUnlockMode.RECOVERY_KEY) {
                            false
                        } else {
                            state.showRecoveryKeyDialog
                        },
                    printableRecoveryKey =
                        if (initialMode == RestoreUnlockMode.RECOVERY_KEY) {
                            ""
                        } else {
                            state.printableRecoveryKey
                        },
                    showCredentialVerifyDialog = true,
                    credentialVerifyInitialMode = initialMode,
                    isVerifyingCredential = false,
                    credentialVerifyError = null,
                    credentialVerifyStatus = CredentialVerificationStatus.IDLE,
                )
            }
        }

        fun onDismissCredentialVerifyDialog() {
            cancelCredentialVerification()
            _uiState.update {
                it.copy(
                    showCredentialVerifyDialog = false,
                    isVerifyingCredential = false,
                    credentialVerifyError = null,
                    credentialVerifyStatus = CredentialVerificationStatus.IDLE,
                )
            }
        }

        fun onClearCredentialVerifyFeedback() {
            _uiState.update {
                if (it.credentialVerifyError == null && it.credentialVerifyStatus == CredentialVerificationStatus.IDLE) {
                    it
                } else {
                    it.copy(
                        credentialVerifyError = null,
                        credentialVerifyStatus = CredentialVerificationStatus.IDLE,
                    )
                }
            }
        }

        fun onVerifyBackupCredential(credential: BackupUnlockCredential) {
            val current = _uiState.value
            if (!current.showCredentialVerifyDialog || current.isVerifyingCredential) {
                zeroizeBackupCredential(credential)
                return
            }
            if (isBackupCredentialEmpty(credential)) {
                zeroizeBackupCredential(credential)
                _uiState.update {
                    it.copy(
                        credentialVerifyError =
                            resources.resolveString(
                                R.string.backup_verify_credential_required,
                                "Enter a passphrase or recovery key to verify.",
                            ),
                        credentialVerifyStatus = CredentialVerificationStatus.IDLE,
                    )
                }
                return
            }

            val requestGeneration = credentialVerifyGeneration.incrementAndGet()
            credentialVerifyJob?.cancel()
            _uiState.update {
                it.copy(
                    isVerifyingCredential = true,
                    credentialVerifyError = null,
                    credentialVerifyStatus = CredentialVerificationStatus.IDLE,
                )
            }
            credentialVerifyJob =
                viewModelScope.launch {
                    try {
                        val outcome =
                            verifyBackupCredentialAgainstConfig(
                                credential = credential,
                                configRepository = configRepository,
                                ioDispatcher = effectiveIoDispatcher,
                                resources = resources,
                            )
                        throttleCredentialVerificationOutcome(outcome)
                        currentCoroutineContext().ensureActive()
                        if (requestGeneration != credentialVerifyGeneration.get()) return@launch
                        _uiState.update { state -> applyCredentialVerificationOutcome(state, outcome) }
                    } finally {
                        if (requestGeneration == credentialVerifyGeneration.get()) {
                            credentialVerifyJob = null
                        }
                    }
                }
        }

        private suspend fun throttleCredentialVerificationOutcome(outcome: CredentialVerificationOutcome) {
            when (outcome) {
                is CredentialVerificationOutcome.Mismatched -> {
                    val failures = consecutiveCredentialVerifyFailures.incrementAndGet()
                    if (failures >= CREDENTIAL_VERIFY_THROTTLE_THRESHOLD) {
                        val delayMs =
                            minOf(
                                CREDENTIAL_VERIFY_MAX_THROTTLE_MS,
                                CREDENTIAL_VERIFY_BASE_THROTTLE_MS *
                                    (failures - CREDENTIAL_VERIFY_THROTTLE_THRESHOLD + 1),
                            )
                        delay(delayMs)
                    }
                }

                is CredentialVerificationOutcome.Matched -> consecutiveCredentialVerifyFailures.set(0)
                is CredentialVerificationOutcome.Error -> Unit
            }
        }

        private fun applyCredentialVerificationOutcome(
            state: BackupSettingsUiState,
            outcome: CredentialVerificationOutcome,
        ): BackupSettingsUiState {
            if (!state.showCredentialVerifyDialog) return state
            return when (outcome) {
                is CredentialVerificationOutcome.Matched ->
                    state.copy(
                        isVerifyingCredential = false,
                        credentialVerifyError = null,
                        credentialVerifyStatus = CredentialVerificationStatus.MATCHED,
                    )

                is CredentialVerificationOutcome.Mismatched ->
                    state.copy(
                        isVerifyingCredential = false,
                        credentialVerifyError = null,
                        credentialVerifyStatus = CredentialVerificationStatus.MISMATCHED,
                    )

                is CredentialVerificationOutcome.Error ->
                    state.copy(
                        isVerifyingCredential = false,
                        credentialVerifyError = outcome.message,
                        credentialVerifyStatus = CredentialVerificationStatus.IDLE,
                    )
            }
        }

        private fun cancelCredentialVerification() {
            credentialVerifyGeneration.incrementAndGet()
            credentialVerifyJob?.cancel()
            credentialVerifyJob = null
        }

        internal fun onRestoreArchiveDocumentSelected(
            uriString: String,
            fallbackDisplayName: String? = null,
            resolveMetadata: () -> BackupArchiveDocumentMetadata,
        ) {
            restoreArchiveMetadataJob?.cancel()
            restoreArchiveMetadataJob =
                viewModelScope.launch {
                    val metadata =
                        withContext(effectiveIoDispatcher) {
                            runCatching { resolveMetadata() }
                                .onFailure { error ->
                                    if (error is CancellationException) throw error
                                }.getOrElse {
                                    BackupArchiveDocumentMetadata(
                                        displayName = fallbackDisplayName,
                                        sizeBytes = null,
                                    )
                                }
                        }
                    onRestoreArchiveUriSelected(
                        uriString = uriString,
                        displayName = metadata.displayName ?: fallbackDisplayName,
                        sizeBytes = metadata.sizeBytes,
                    )
                }
        }

        fun onRestoreArchiveUriSelected(
            uriString: String,
            displayName: String? = null,
            sizeBytes: Long? = null,
            blobTreeUri: String? = null,
        ) {
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
            _uiState.update { it.withSelectedArchiveUri(uriString, displayName, sizeBytes, blobTreeUri) }
        }

        fun onRestoreFromSafFolderSelected(treeUri: String) {
            loadSafFolderArchivesForRestore(treeUri = treeUri, alwaysShowPicker = false)
        }

        fun onOpenSafRestorePicker(treeUri: String) {
            loadSafFolderArchivesForRestore(treeUri = treeUri, alwaysShowPicker = true)
        }

        fun onDismissSafRestorePicker() {
            _uiState.update {
                it.copy(
                    showSafRestorePickerSheet = false,
                    isLoadingSafArchives = false,
                )
            }
        }

        fun onRetrySafRestorePicker() {
            val treeUri = _uiState.value.safRestorePickerTreeUri ?: _uiState.value.safFolder?.treeUri ?: return
            loadSafFolderArchivesForRestore(treeUri = treeUri, alwaysShowPicker = true)
        }

        fun onSafArchiveSelected(entry: SafArchiveEntry) {
            val treeUri = _uiState.value.safRestorePickerTreeUri ?: _uiState.value.safFolder?.treeUri
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
            if (treeUri != null) {
                _uiState.update { it.withSelectedSafArchive(entry = entry, treeUri = treeUri) }
            } else {
                onRestoreArchiveUriSelected(entry.uriString, entry.name, entry.sizeBytes, blobTreeUri = null)
            }
        }

        private fun loadSafFolderArchivesForRestore(
            treeUri: String,
            alwaysShowPicker: Boolean,
        ) {
            val storage =
                safStorage ?: return _uiState.update {
                    it.copy(
                        statusMessage =
                            resources.resolveString(
                                R.string.backup_saf_not_configured,
                                "Backup folder storage is not set up",
                            ),
                        statusKind = BackupStatusKind.ERROR,
                        failedOperation = BackupRetryOperation.SafRestore(treeUri = treeUri),
                    )
                }
            if (alwaysShowPicker) {
                _uiState.update {
                    it.copy(
                        showSafRestorePickerSheet = true,
                        isLoadingSafArchives = true,
                        safRestorePickerTreeUri = treeUri,
                        safArchivePickerError = null,
                        statusMessage = null,
                        statusKind = BackupStatusKind.INFO,
                        failedOperation = null,
                    )
                }
            }
            viewModelScope.launch {
                loadSafFolderArchives(storage, treeUri, effectiveIoDispatcher)
                    .onSuccess { entries -> applySafFolderArchivesLoaded(treeUri, entries, alwaysShowPicker) }
                    .onFailure { error ->
                        val message =
                            sanitizeBackupErrorMessage(
                                error.message,
                                resources.resolveString(
                                    R.string.backup_saf_unable_to_read,
                                    "Unable to read selected backup folder",
                                ),
                            )
                        _uiState.update {
                            it.copy(
                                showSafRestorePickerSheet = alwaysShowPicker,
                                isLoadingSafArchives = false,
                                safRestorePickerTreeUri = treeUri,
                                safArchivePickerError = message,
                                statusMessage = message,
                                statusKind = BackupStatusKind.ERROR,
                                failedOperation = BackupRetryOperation.SafRestore(treeUri = treeUri),
                            )
                        }
                    }
            }
        }

        private fun applySafFolderArchivesLoaded(
            treeUri: String,
            entries: List<SafArchiveEntry>,
            alwaysShowPicker: Boolean,
        ) {
            when {
                entries.isEmpty() ->
                    _uiState.update {
                        it.copy(
                            showSafRestorePickerSheet = alwaysShowPicker,
                            isLoadingSafArchives = false,
                            safRestorePickerTreeUri = treeUri,
                            safLocalArchives = emptyList(),
                            safArchivePickerError = null,
                            statusMessage =
                                resources.resolveString(
                                    R.string.backup_saf_no_encrypted_backups,
                                    "No encrypted backups found in the selected folder",
                                ),
                            statusKind = BackupStatusKind.ERROR,
                            failedOperation = BackupRetryOperation.SafRestore(treeUri = treeUri),
                        )
                    }
                entries.size == 1 && !alwaysShowPicker -> {
                    val latest = entries.first()
                    onRestoreArchiveUriSelected(latest.uriString, latest.name, latest.sizeBytes, blobTreeUri = treeUri)
                }
                else ->
                    _uiState.update {
                        it.copy(
                            showSafRestorePickerSheet = true,
                            isLoadingSafArchives = false,
                            safRestorePickerTreeUri = treeUri,
                            safLocalArchives = entries,
                            safArchivePickerError = null,
                            statusMessage = null,
                            statusKind = BackupStatusKind.INFO,
                            failedOperation = null,
                        )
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
                    statusKind = BackupStatusKind.INFO,
                    failedOperation = null,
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
                        resources,
                    )
                if (result is DriveArchivePickerLoadResult.Failed) refreshState()
                _uiState.update {
                    it.applyDrivePickerLoadResult(result).copy(
                        failedOperation =
                            if (result is DriveArchivePickerLoadResult.Failed) {
                                BackupRetryOperation.DriveRestorePicker
                            } else {
                                null
                            },
                    )
                }
            }
        }

        fun onDismissDriveRestorePicker() {
            _uiState.update { it.copy(showDriveRestorePickerSheet = false, isLoadingDriveArchives = false) }
        }

        fun onDriveArchiveSelected(archive: DriveRemoteArchive) {
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
            _uiState.update { it.withSelectedDriveArchive(archive) }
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
                _uiState.update {
                    it.applySavedDeviceKeyAuthError(
                        resources.resolveString(
                            R.string.backup_auth_required_saved_key_error,
                            AUTH_REQUIRED_SAVED_KEY_ERROR,
                        ),
                    )
                }
                return
            }
            val activeSource = resolveActiveRestoreSource(pendingUnlock)
            _uiState.update {
                it.copy(
                    isRestoring = true,
                    activeRestoreSource = activeSource,
                    restoreProgressLabel = formatRestoreProgressLabel(activeSource, isApplyingRestore = false, resources = resources),
                    pendingRestoreUnlock = pendingUnlock.copy(errorMessage = null),
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                )
            }
            viewModelScope.launch {
                val savedCredential =
                    try {
                        loadSavedDeviceUnlockCredential(configRepository, effectiveIoDispatcher)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val message =
                            sanitizeBackupErrorMessage(
                                e.message,
                                resources.resolveString(
                                    R.string.backup_saved_key_load_error,
                                    "Saved device backup key could not be loaded",
                                ),
                            )
                        _uiState.update {
                            it.copy(
                                isRestoring = false,
                                restoreProgressLabel = null,
                                activeRestoreSource = null,
                                pendingRestoreUnlock = pendingUnlock.copy(errorMessage = message),
                                statusMessage = message,
                                statusKind = BackupStatusKind.ERROR,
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
                                errorMessage =
                                    resources.resolveString(
                                        R.string.backup_unlock_credential_required,
                                        "Enter a passphrase or recovery key to unlock this archive",
                                    ),
                            ),
                    )
                }
                return
            }

            if (pendingUnlock.openInViewerAfterUnlock) {
                launchOpenArchiveViewer(pendingUnlock, credential)
                return
            }

            val activeSource = resolveActiveRestoreSource(pendingUnlock)
            _uiState.update {
                it.copy(
                    isRestoring = true,
                    activeRestoreSource = activeSource,
                    restoreProgressLabel = formatRestoreProgressLabel(activeSource, isApplyingRestore = false, resources = resources),
                    pendingRestoreUnlock = pendingUnlock.copy(errorMessage = null),
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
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
            if (pendingUnlock.openInViewerAfterUnlock) {
                launchOpenArchiveViewer(pendingUnlock, credential)
                return
            }
            runStreamingRestore(
                request =
                    StreamingRestoreRequest(
                        archiveSource = pendingUnlock.toArchiveSource(),
                        credential = credential,
                        policy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                        clearUnlockPrompt = true,
                        blobTreeUri = pendingUnlock.blobTreeUri,
                        requirePreview = options.requireRestorePreview,
                        includeProtectedVaultInPreview = canAccessRealVault(),
                        displayName = pendingUnlock.displayName,
                    ),
                onFailure = { error ->
                    val message =
                        sanitizeBackupErrorMessage(
                            error.message,
                            resources.resolveString(
                                R.string.backup_verification_failed,
                                "Backup verification failed",
                            ),
                        )
                    val retryOp = restoreRetryOperationFor(pendingUnlock.toArchiveSource(), pendingUnlock.blobTreeUri)
                    _uiState.update {
                        it.copy(
                            isRestoring = false,
                            restoreProgressLabel = null,
                            activeRestoreSource = null,
                            pendingRestoreUnlock = pendingUnlock.copy(errorMessage = message),
                            statusMessage = message,
                            statusKind = BackupStatusKind.ERROR,
                            failedOperation = retryOp,
                        )
                    }
                },
            )
        }

        fun onResolveRestoreConflict(overwriteExisting: Boolean) {
            val pending = _uiState.value.pendingRestoreConfirmation ?: return
            if (_uiState.value.isRestoring) return
            val policy =
                if (overwriteExisting) ConflictResolutionPolicy.OVERWRITE_CONFIRMED else ConflictResolutionPolicy.KEEP_EXISTING
            val activeSource = resolveActiveRestoreSource(pending.archiveSource, pending.blobTreeUri)
            _uiState.update {
                it.copy(
                    pendingRestoreConfirmation = null,
                    isRestoring = true,
                    activeRestoreSource = activeSource,
                    restoreProgressLabel = formatRestoreProgressLabel(activeSource, isApplyingRestore = true, resources = resources),
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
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
                            resources = resources,
                        )
                    _uiState.update { current -> result.applyTo(current, resources, options.appName) }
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
                            applyRestoreConflictFailure(pending, error)
                        },
                    )
                }
            }
        }

        private fun applyRestoreConflictFailure(
            pending: PendingRestoreConfirmation,
            error: Exception,
        ) {
            val message =
                sanitizeBackupErrorMessage(
                    error.message,
                    resources.resolveString(R.string.backup_restore_failed, "Restore failed"),
                )
            val retryOp = restoreRetryOperationFor(pending.archiveSource, pending.blobTreeUri)
            _uiState.update {
                it.copy(
                    isRestoring = false,
                    restoreProgressLabel = null,
                    activeRestoreSource = null,
                    statusMessage = message,
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = retryOp,
                )
            }
        }

        private suspend fun runStreamingRestore(
            request: StreamingRestoreRequest,
            onFailure: (Exception) -> Unit,
        ) {
            val configuredSafTreeUri = withContext(effectiveIoDispatcher) { configRepository.getSafFolderConfig()?.treeUri }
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
                                resources = resources,
                                displayName = request.displayName,
                                appName = options.appName,
                            )
                        keep = shouldKeep
                        updated
                    }
                    keep
                },
                onFailure = onFailure,
                safStorage = safStorage,
                configuredSafTreeUri = configuredSafTreeUri,
                driveSyncClient = driveSyncClient,
                driveOAuthClient = driveOAuthClient,
                configRepository = configRepository,
                clockEpochMs = clockEpochMs,
                resources = resources,
            )
        }

        fun onUpdateRestorePreviewSelection(selection: RestoreContentSelection) {
            _uiState.update { state ->
                val current = state.pendingRestorePreview ?: return@update state
                val normalized =
                    if (!selection.includeSms && selection.includeMmsAttachments) {
                        selection.copy(includeMmsAttachments = false)
                    } else {
                        selection
                    }
                state.copy(pendingRestorePreview = current.copy(selection = normalized))
            }
        }

        fun onUpdateRestorePreviewConflictPolicy(overwriteExisting: Boolean) {
            _uiState.update { state ->
                val current = state.pendingRestorePreview ?: return@update state
                state.copy(pendingRestorePreview = current.copy(overwriteExistingConflicts = overwriteExisting))
            }
        }

        fun onRefreshRestorePreviewSimRemapping() {
            val current = _uiState.value.pendingRestorePreview ?: return
            val sourceSims = current.preview.simSubscriptions
            if (sourceSims.isEmpty()) return
            viewModelScope.launch {
                val refreshedReport =
                    withContext(effectiveIoDispatcher) {
                        restoreManager.evaluateSimRemappingPreview(sourceSims)
                    }
                _uiState.update { state ->
                    val latest = state.pendingRestorePreview ?: return@update state
                    if (latest.verifiedPayloadSha256 != current.verifiedPayloadSha256) return@update state
                    state.copy(
                        pendingRestorePreview =
                            latest.copy(
                                preview = latest.preview.copy(simRemappingReport = refreshedReport),
                            ),
                    )
                }
            }
        }

        fun onConfirmRestorePreview() {
            val pending = _uiState.value.pendingRestorePreview ?: return
            if (_uiState.value.isRestoring || _uiState.value.isImportingXml) return
            val effectiveSelection =
                if (canAccessRealVault()) {
                    pending.selection
                } else {
                    sanitizeRestoreSelectionForVaultLock(pending.preview, pending.selection)
                }
            if (!effectiveSelection.hasAnySelection) {
                if (effectiveSelection != pending.selection) {
                    _uiState.update { state ->
                        val current = state.pendingRestorePreview
                        if (current === pending) {
                            state.copy(pendingRestorePreview = current.copy(selection = effectiveSelection))
                        } else {
                            state
                        }
                    }
                }
                return
            }
            val effectivePending = pending.copy(selection = effectiveSelection)
            val xmlSource = effectivePending.archiveSource as? RestoreArchiveSource.XmlStream
            if (xmlSource != null) {
                _uiState.update { it.copy(pendingRestorePreview = null) }
                onImportXmlStream(
                    openInputStream = xmlSource.openInputStream,
                    overwriteExisting = effectivePending.overwriteExistingConflicts,
                    contentSelection = effectivePending.selection,
                )
                return
            }
            val policy =
                if (effectivePending.overwriteExistingConflicts) {
                    ConflictResolutionPolicy.OVERWRITE_CONFIRMED
                } else {
                    ConflictResolutionPolicy.KEEP_EXISTING
                }
            val activeSource = resolveActiveRestoreSource(effectivePending.archiveSource, effectivePending.blobTreeUri)
            _uiState.update {
                it.copy(
                    pendingRestorePreview = null,
                    isRestoring = true,
                    activeRestoreSource = activeSource,
                    restoreProgressLabel = formatRestoreProgressLabel(activeSource, isApplyingRestore = true, resources = resources),
                    statusMessage = null,
                    statusKind = BackupStatusKind.INFO,
                )
            }
            launchConfirmedArchiveRestore(effectivePending, policy)
        }

        private fun launchConfirmedArchiveRestore(
            pending: PendingRestorePreview,
            policy: ConflictResolutionPolicy,
        ) {
            viewModelScope.launch {
                val activeSession = pending.restoreSession
                if (activeSession != null) {
                    val result =
                        executePendingStreamingRestore(
                            pending = pending.toPendingRestoreConfirmation(),
                            activeSession = activeSession,
                            policy = policy,
                            restoreManager = restoreManager,
                            ioDispatcher = effectiveIoDispatcher,
                            contentSelection = pending.selection,
                            resources = resources,
                        )
                    _uiState.update { current -> result.applyTo(current, resources, options.appName) }
                } else {
                    val credential = pending.credential ?: BackupUnlockCredential.RecoveryKey("")
                    runStreamingRestore(
                        request =
                            StreamingRestoreRequest(
                                archiveSource = pending.archiveSource,
                                credential = credential,
                                policy = policy,
                                expectedPlaintextSha256Hex = pending.verifiedPayloadSha256,
                                clearUnlockPrompt = false,
                                blobTreeUri = pending.blobTreeUri,
                                requirePreview = false,
                                contentSelection = pending.selection,
                                displayName = pending.displayName,
                            ),
                        onFailure = { error ->
                            applyRestorePreviewFailure(
                                error = error,
                                failedOperation = restoreRetryOperationFor(pending.archiveSource, pending.blobTreeUri),
                            )
                        },
                    )
                }
            }
        }

        private fun applyRestorePreviewFailure(
            error: Exception,
            failedOperation: BackupRetryOperation,
        ) {
            val message =
                sanitizeBackupErrorMessage(
                    error.message,
                    resources.resolveString(R.string.backup_restore_failed, "Restore failed"),
                )
            _uiState.update {
                it.copy(
                    isRestoring = false,
                    restoreProgressLabel = null,
                    activeRestoreSource = null,
                    statusMessage = message,
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = failedOperation,
                )
            }
        }

        fun onCancelRestorePreview() {
            clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
            _uiState.update { it.copy(pendingRestorePreview = null) }
        }

        fun onCancelPendingRestore() {
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
            _uiState.update { it.copy(pendingRestoreConfirmation = null, pendingRestorePreview = null) }
        }

        fun onViewSafArchive(entry: SafArchiveEntry) {
            val treeUri = _uiState.value.safRestorePickerTreeUri ?: _uiState.value.safFolder?.treeUri
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
            if (treeUri != null) {
                _uiState.update { state ->
                    val updated = state.withSelectedSafArchive(entry = entry, treeUri = treeUri)
                    updated.copy(
                        pendingRestoreUnlock = updated.pendingRestoreUnlock?.copy(openInViewerAfterUnlock = true),
                    )
                }
            } else {
                _uiState.update { state ->
                    val updated =
                        state.withSelectedArchiveUri(
                            uriString = entry.uriString,
                            displayName = entry.name,
                            sizeBytes = entry.sizeBytes,
                            blobTreeUri = null,
                        )
                    updated.copy(
                        showSafRestorePickerSheet = false,
                        pendingRestoreUnlock = updated.pendingRestoreUnlock?.copy(openInViewerAfterUnlock = true),
                    )
                }
            }
        }

        fun onViewDriveArchive(archive: DriveRemoteArchive) {
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
            _uiState.update { state ->
                val updated = state.withSelectedDriveArchive(archive)
                updated.copy(
                    pendingRestoreUnlock = updated.pendingRestoreUnlock?.copy(openInViewerAfterUnlock = true),
                )
            }
        }

        fun onViewPendingRestorePreview() {
            val pending = _uiState.value.pendingRestorePreview ?: return
            val cleanPending = pending.copy(viewerErrorMessage = null)
            val environment = archiveViewerEnvironment ?: return reportArchiveViewerMissingEnvironment()
            beginArchiveViewerIndexing(displayName = cleanPending.displayName, clearPendingPreview = true)
            archiveViewerJob =
                viewModelScope.launch {
                    try {
                        val configuredSafTreeUri =
                            withContext(effectiveIoDispatcher) { configRepository.getSafFolderConfig()?.treeUri }
                        val session =
                            indexArchiveForViewerFromPreview(
                                environment = environment,
                                pendingPreview = cleanPending,
                                archiveStreamOpener = archiveStreamOpener,
                                restoreStagingDirectoryProvider = restoreStagingDirectoryProvider,
                                ioDispatcher = effectiveIoDispatcher,
                                safStorage = safStorage,
                                configuredSafTreeUri = configuredSafTreeUri,
                                driveSyncClient = driveSyncClient,
                                driveOAuthClient = driveOAuthClient,
                                configRepository = configRepository,
                                clockEpochMs = clockEpochMs,
                                resources = resources,
                                includeProtectedVaultInPreview = effectiveArchiveViewerVaultUnlocked(),
                            )
                        activateArchiveViewerSession(session)
                    } catch (e: CancellationException) {
                        clearPendingRestorePreview(cleanPending)
                        throw e
                    } catch (e: Exception) {
                        val fallback =
                            resources.resolveString(
                                R.string.backup_viewer_load_error,
                                "Could not open this backup archive for viewing.",
                            )
                        val message = sanitizeBackupErrorMessage(e.message, fallback)
                        _uiState.update {
                            it.copy(
                                pendingRestorePreview = cleanPending.copy(viewerErrorMessage = message),
                                archiveViewer = null,
                            )
                        }
                    }
                }
        }

        private fun launchOpenArchiveViewer(
            pendingUnlock: PendingRestoreUnlock,
            credential: BackupUnlockCredential,
        ) {
            val environment = archiveViewerEnvironment
            if (environment == null) {
                zeroizeBackupCredential(credential)
                val message =
                    resources.resolveString(
                        R.string.backup_viewer_load_error,
                        "Could not open this backup archive for viewing.",
                    )
                updateArchiveViewerUnlockError(pendingUnlock, message)
                return
            }
            beginArchiveViewerIndexing(displayName = pendingUnlock.displayName, clearPendingPreview = false)
            val credentialClaimed = AtomicBoolean(false)
            val job =
                viewModelScope.launch {
                    executeOpenArchiveViewer(environment, pendingUnlock, credential, credentialClaimed)
                }
            job.invokeOnCompletion {
                if (!credentialClaimed.get()) {
                    zeroizeBackupCredential(credential)
                }
            }
            archiveViewerJob = job
        }

        private suspend fun executeOpenArchiveViewer(
            environment: ArchiveViewerEnvironment,
            pendingUnlock: PendingRestoreUnlock,
            credential: BackupUnlockCredential,
            credentialClaimed: AtomicBoolean,
        ) {
            try {
                val configuredSafTreeUri =
                    withContext(effectiveIoDispatcher) { configRepository.getSafFolderConfig()?.treeUri }
                val session =
                    indexArchiveForViewerFromUnlock(
                        environment = environment,
                        pendingUnlock = pendingUnlock,
                        credential = credential,
                        archiveStreamOpener = archiveStreamOpener,
                        restoreStagingDirectoryProvider = restoreStagingDirectoryProvider,
                        ioDispatcher = effectiveIoDispatcher,
                        safStorage = safStorage,
                        configuredSafTreeUri = configuredSafTreeUri,
                        driveSyncClient = driveSyncClient,
                        driveOAuthClient = driveOAuthClient,
                        configRepository = configRepository,
                        clockEpochMs = clockEpochMs,
                        resources = resources,
                        includeProtectedVaultInPreview = effectiveArchiveViewerVaultUnlocked(),
                    )
                credentialClaimed.set(true)
                activateArchiveViewerSession(session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val fallback =
                    resources.resolveString(
                        R.string.backup_verification_failed,
                        "Backup verification failed",
                    )
                updateArchiveViewerUnlockError(pendingUnlock, sanitizeBackupErrorMessage(e.message, fallback))
            } finally {
                if (!credentialClaimed.get()) {
                    zeroizeBackupCredential(credential)
                }
            }
        }

        private fun updateArchiveViewerUnlockError(
            pendingUnlock: PendingRestoreUnlock,
            message: String,
        ) {
            _uiState.update {
                it.copy(
                    isRestoring = false,
                    restoreProgressLabel = null,
                    activeRestoreSource = null,
                    archiveViewer = null,
                    pendingRestoreUnlock = pendingUnlock.copy(errorMessage = message),
                    statusMessage = message,
                    statusKind = BackupStatusKind.ERROR,
                )
            }
        }

        private fun reportArchiveViewerMissingEnvironment() {
            val message =
                resources.resolveString(
                    R.string.backup_viewer_load_error,
                    "Could not open this backup archive for viewing.",
                )
            _uiState.update { state ->
                val pending = state.pendingRestorePreview
                if (pending != null) {
                    state.copy(pendingRestorePreview = pending.copy(viewerErrorMessage = message))
                } else {
                    state.copy(
                        statusMessage = message,
                        statusKind = BackupStatusKind.ERROR,
                    )
                }
            }
        }

        private fun effectiveArchiveViewerVaultUnlocked(): Boolean {
            if (canAccessRealVault()) {
                return archiveViewerVaultUnlocked
            }
            val wasVaultUnlocked = archiveViewerVaultUnlocked
            archiveViewerVaultUnlocked = false
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed }
            val viewer = _uiState.value.archiveViewer
            if (wasVaultUnlocked || viewer?.isVaultUnlocked == true) {
                handleArchiveViewerVaultLockTransition(session, viewer)
            }
            return false
        }

        private fun handleArchiveViewerVaultLockTransition(
            session: ActiveArchiveViewerSession?,
            viewerSnapshot: BackupArchiveViewerUiState?,
        ) {
            session?.onVaultLocked()
            resetArchiveViewerQueryScope()
            val showBanner = archiveViewerShowVaultUnlockBanner
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(archiveViewer = scrubArchiveViewerStateForVaultLock(current, showBanner))
            }
            if (session != null && viewerSnapshot != null && !viewerSnapshot.isIndexing) {
                launchArchiveViewerVaultRefresh(
                    session = session,
                    currentViewer = viewerSnapshot,
                    isVaultUnlocked = false,
                    showUnlockBanner = showBanner,
                )
            }
        }

        private fun scrubArchiveViewerStateForVaultLock(
            viewer: BackupArchiveViewerUiState,
            showUnlockBanner: Boolean,
        ): BackupArchiveViewerUiState {
            val exportAbortedMessage =
                if (viewer.isExportingThread || viewer.showThreadExportDialog) {
                    resources.resolveString(
                        R.string.backup_viewer_export_thread_vault_locked,
                        "Private Vault locked. Unencrypted export was cancelled.",
                    )
                } else {
                    null
                }
            val statusMessage = exportAbortedMessage ?: viewer.threadExportStatusMessage
            val isStatusError = if (exportAbortedMessage != null) true else viewer.isThreadExportStatusError
            return viewer.copy(
                errorMessage = null,
                isVaultUnlocked = false,
                showVaultUnlockBanner = showUnlockBanner,
                hiddenProtectedMessageCount = 0,
                totalConversations = 0,
                totalMessages = 0,
                conversations = emptyList(),
                hasMoreConversations = false,
                isLoadingMoreConversations = false,
                searchHits = emptyList(),
                searchTotalCount = 0,
                hasMoreSearchHits = false,
                isSearching = false,
                selectedConversationKey = null,
                selectedConversationLabel = "",
                threadHighlightQuery = "",
                threadMessages = emptyList(),
                threadTotalMessageCount = 0,
                hasMoreThreadMessages = false,
                isLoadingMoreMessages = false,
                showThreadExportDialog = false,
                isExportingThread = false,
                threadExportProgressCount = 0,
                threadExportFormat = null,
                isThreadExportCancelling = false,
                threadExportStatusMessage = statusMessage,
                isThreadExportStatusError = isStatusError,
            )
        }

        private fun resetArchiveViewerQueryScope(): Long {
            val generation = archiveViewerVaultAccessGeneration.incrementAndGet()
            archiveViewerQueryScopeJob?.cancel()
            archiveViewerSearchJob?.cancel()
            archiveViewerSearchJob = null
            archiveViewerVaultRefreshJob?.cancel()
            archiveViewerVaultRefreshJob = null
            archiveViewerExportJob?.cancel()
            archiveViewerExportJob = null
            archiveViewerQueryScopeJob = archiveViewerSessionJob?.let { SupervisorJob(it) }
            return generation
        }

        private fun canCommitArchiveViewerResult(
            session: ActiveArchiveViewerSession,
            generation: Long,
            includeProtected: Boolean,
        ): Boolean =
            isArchiveViewerSessionActive(session) &&
                generation == archiveViewerVaultAccessGeneration.get() &&
                (!includeProtected || canAccessRealVault())

        private fun ensureArchiveViewerResultOrSyncLock(
            session: ActiveArchiveViewerSession,
            generation: Long,
            includeProtected: Boolean,
        ): Boolean {
            if (canCommitArchiveViewerResult(session, generation, includeProtected)) {
                return true
            }
            if (includeProtected && !canAccessRealVault()) {
                effectiveArchiveViewerVaultUnlocked()
            }
            return false
        }

        private fun beginArchiveViewerIndexing(
            displayName: String,
            clearPendingPreview: Boolean,
        ) {
            closeActiveArchiveViewerSession(preserveHandoff = false)
            val isVaultUnlocked = effectiveArchiveViewerVaultUnlocked()
            _uiState.update {
                it.copy(
                    isRestoring = false,
                    restoreProgressLabel = null,
                    activeRestoreSource = null,
                    pendingRestoreUnlock = null,
                    pendingRestorePreview = if (clearPendingPreview) null else it.pendingRestorePreview,
                    archiveViewer =
                        BackupArchiveViewerUiState(
                            archiveDisplayName = displayName,
                            isIndexing = true,
                            isVaultUnlocked = isVaultUnlocked,
                            showVaultUnlockBanner = archiveViewerShowVaultUnlockBanner,
                        ),
                )
            }
        }

        private suspend fun activateArchiveViewerSession(session: ActiveArchiveViewerSession) {
            var activated = false
            try {
                currentCoroutineContext().ensureActive()
                val overview = buildValidatedArchiveViewerOverview(session)
                currentCoroutineContext().ensureActive()
                val commitGeneration = archiveViewerVaultAccessGeneration.get()
                archiveViewerSessionJob?.cancel()
                val sessionJob = SupervisorJob(viewModelScope.coroutineContext[Job])
                archiveViewerSessionJob = sessionJob
                archiveViewerQueryScopeJob?.cancel()
                archiveViewerQueryScopeJob = SupervisorJob(sessionJob)
                activeArchiveViewerSession = session
                lastFailedArchiveViewerAction = null
                activated = true
                val overviewUnlocked = overview.isVaultUnlocked
                _uiState.update { state ->
                    if (commitGeneration != archiveViewerVaultAccessGeneration.get() ||
                        (overviewUnlocked && !canAccessRealVault())
                    ) {
                        state.copy(
                            archiveViewer =
                                scrubArchiveViewerStateForVaultLock(overview, archiveViewerShowVaultUnlockBanner),
                        )
                    } else {
                        state.copy(archiveViewer = overview)
                    }
                }
                if (overviewUnlocked && !canAccessRealVault()) {
                    session.onVaultLocked()
                    effectiveArchiveViewerVaultUnlocked()
                } else if (overviewUnlocked) {
                    session.onVaultUnlocked()
                } else {
                    session.onVaultLocked()
                }
            } finally {
                if (!activated) {
                    session.invalidate(preserveHandoff = false)
                    withContext(NonCancellable + effectiveIoDispatcher) {
                        session.closeResources(preserveHandoff = false)
                    }
                }
            }
        }

        private suspend fun buildValidatedArchiveViewerOverview(session: ActiveArchiveViewerSession): BackupArchiveViewerUiState {
            val initialGeneration = archiveViewerVaultAccessGeneration.get()
            val initialUnlocked = effectiveArchiveViewerVaultUnlocked()
            val initialBanner = archiveViewerShowVaultUnlockBanner
            var overview =
                withContext(effectiveIoDispatcher) {
                    buildArchiveViewerOverviewState(
                        session = session,
                        isVaultUnlocked = initialUnlocked,
                        showVaultUnlockBanner = initialBanner,
                    )
                }
            currentCoroutineContext().ensureActive()
            val currentUnlocked = effectiveArchiveViewerVaultUnlocked()
            val currentBanner = archiveViewerShowVaultUnlockBanner
            val accessChanged =
                archiveViewerVaultAccessGeneration.get() != initialGeneration ||
                    (initialUnlocked && !currentUnlocked) ||
                    initialBanner != currentBanner
            if (accessChanged) {
                overview =
                    withContext(effectiveIoDispatcher) {
                        buildArchiveViewerOverviewState(
                            session = session,
                            isVaultUnlocked = currentUnlocked,
                            showVaultUnlockBanner = currentBanner,
                        )
                    }
            }
            return overview
        }

        private fun launchArchiveViewerQuery(
            session: ActiveArchiveViewerSession,
            failedAction: ArchiveViewerRetryAction,
            generation: Long = archiveViewerVaultAccessGeneration.get(),
            block: suspend () -> Unit,
        ): Job? {
            val queryScopeJob = archiveViewerQueryScopeJob ?: archiveViewerSessionJob ?: return null
            if (!isArchiveViewerSessionActive(session)) return null
            lastFailedArchiveViewerAction = null
            return viewModelScope.launch(queryScopeJob) {
                if (!isArchiveViewerSessionActive(session) || generation != archiveViewerVaultAccessGeneration.get()) {
                    return@launch
                }
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isArchiveViewerSessionActive(session) || generation != archiveViewerVaultAccessGeneration.get()) {
                        return@launch
                    }
                    handleArchiveViewerQueryFailure(session, failedAction, e)
                }
            }
        }

        private fun <T> launchPagedArchiveViewerQuery(
            session: ActiveArchiveViewerSession,
            failedAction: ArchiveViewerRetryAction,
            query: suspend (includeProtected: Boolean) -> T,
            reduce: (BackupArchiveViewerUiState, T) -> BackupArchiveViewerUiState?,
        ): Job? {
            val wasVaultUnlocked = archiveViewerVaultUnlocked
            val includeProtected = effectiveArchiveViewerVaultUnlocked()
            if (wasVaultUnlocked && !includeProtected) {
                return null
            }
            val generation = archiveViewerVaultAccessGeneration.get()
            return launchArchiveViewerQuery(session, failedAction, generation) {
                val page = withContext(effectiveIoDispatcher) { query(includeProtected) }
                if (!ensureArchiveViewerResultOrSyncLock(session, generation, includeProtected)) {
                    return@launchArchiveViewerQuery
                }
                var committed = false
                _uiState.update { state ->
                    if (!canCommitArchiveViewerResult(session, generation, includeProtected)) {
                        return@update state
                    }
                    val viewer = state.archiveViewer ?: return@update state
                    val updated = reduce(viewer, page) ?: return@update state
                    committed = true
                    state.copy(archiveViewer = updated)
                }
                if (!committed) {
                    ensureArchiveViewerResultOrSyncLock(session, generation, includeProtected)
                }
            }
        }

        private fun handleArchiveViewerQueryFailure(
            session: ActiveArchiveViewerSession,
            failedAction: ArchiveViewerRetryAction,
            error: Exception,
        ) {
            if (!isArchiveViewerSessionActive(session)) return
            lastFailedArchiveViewerAction = failedAction
            val message = sanitizeArchiveViewerQueryError(error)
            _uiState.update { state ->
                if (!isArchiveViewerSessionActive(session)) return@update state
                val viewer = state.archiveViewer ?: return@update state
                state.copy(archiveViewer = viewer.withQueryFailure(message))
            }
        }

        private fun sanitizeArchiveViewerQueryError(error: Exception): String {
            val fallback =
                resources.resolveString(
                    R.string.backup_viewer_load_error,
                    "Could not open this backup archive for viewing.",
                )
            if (error is SQLiteException || error is IOException) {
                return fallback
            }
            val raw = error.message
            if (raw.isNullOrBlank() || containsUnsafeViewerErrorDetails(raw)) {
                return fallback
            }
            return sanitizeBackupErrorMessage(raw, fallback)
        }

        fun onArchiveViewerSearchQueryChange(query: String) {
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed } ?: return
            lastFailedArchiveViewerAction = null
            _uiState.update { state ->
                val viewer = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        viewer.copy(
                            errorMessage = null,
                            searchQuery = query,
                            isSearching = query.isNotBlank(),
                            searchHits = if (query.isBlank()) emptyList() else viewer.searchHits,
                            searchTotalCount = if (query.isBlank()) 0 else viewer.searchTotalCount,
                            hasMoreSearchHits = if (query.isBlank()) false else viewer.hasMoreSearchHits,
                        ),
                )
            }
            archiveViewerSearchJob?.cancel()
            if (query.isBlank()) {
                effectiveArchiveViewerVaultUnlocked()
                return
            }
            archiveViewerSearchJob =
                launchPagedArchiveViewerQuery(
                    session = session,
                    failedAction = ArchiveViewerRetryAction.Search(query),
                    query = { includeProtected ->
                        session.indexed.store.searchMessages(
                            query = query,
                            includeProtected = includeProtected,
                            offset = 0,
                            limit = ARCHIVE_VIEWER_SEARCH_PAGE_SIZE,
                        )
                    },
                    reduce = { viewer, page ->
                        if (viewer.searchQuery != query) {
                            null
                        } else {
                            viewer.copy(
                                errorMessage = null,
                                searchHits = page.items,
                                searchTotalCount = page.totalCount,
                                hasMoreSearchHits = page.hasMore,
                                isSearching = false,
                            )
                        }
                    },
                )
        }

        fun onArchiveViewerLoadMoreConversations() {
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed } ?: return
            val viewer = _uiState.value.archiveViewer ?: return
            if (viewer.isLoadingMoreConversations || !viewer.hasMoreConversations) return
            loadMoreArchiveViewerConversations(session = session, offset = viewer.conversations.size)
        }

        private fun loadMoreArchiveViewerConversations(
            session: ActiveArchiveViewerSession,
            offset: Int,
        ) {
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            errorMessage = null,
                            isLoadingMoreConversations = true,
                        ),
                )
            }
            launchPagedArchiveViewerQuery(
                session = session,
                failedAction = ArchiveViewerRetryAction.LoadMoreConversations(offset),
                query = { includeProtected ->
                    session.indexed.store.getConversationsPage(
                        limit = ARCHIVE_VIEWER_CONVERSATION_PAGE_SIZE,
                        offset = offset,
                        includeProtected = includeProtected,
                    )
                },
                reduce = { current, page ->
                    current.copy(
                        errorMessage = null,
                        conversations = current.conversations + page.items,
                        totalConversations = page.totalCount,
                        hasMoreConversations = page.hasMore,
                        isLoadingMoreConversations = false,
                    )
                },
            )
        }

        fun onArchiveViewerLoadMoreSearchHits() {
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed } ?: return
            val viewer = _uiState.value.archiveViewer ?: return
            if (viewer.isSearching || !viewer.hasMoreSearchHits || viewer.searchQuery.isBlank()) return
            loadMoreArchiveViewerSearchHits(
                session = session,
                query = viewer.searchQuery,
                offset = viewer.searchHits.size,
            )
        }

        private fun loadMoreArchiveViewerSearchHits(
            session: ActiveArchiveViewerSession,
            query: String,
            offset: Int,
        ) {
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            errorMessage = null,
                            isSearching = true,
                        ),
                )
            }
            launchPagedArchiveViewerQuery(
                session = session,
                failedAction = ArchiveViewerRetryAction.LoadMoreSearchHits(query, offset),
                query = { includeProtected ->
                    session.indexed.store.searchMessages(
                        query = query,
                        includeProtected = includeProtected,
                        offset = offset,
                        limit = ARCHIVE_VIEWER_SEARCH_PAGE_SIZE,
                    )
                },
                reduce = { current, page ->
                    if (current.searchQuery != query) {
                        null
                    } else {
                        current.copy(
                            errorMessage = null,
                            searchHits = current.searchHits + page.items,
                            searchTotalCount = page.totalCount,
                            hasMoreSearchHits = page.hasMore,
                            isSearching = false,
                        )
                    }
                },
            )
        }

        fun onArchiveViewerOpenConversation(
            conversationKey: String,
            highlightQuery: String? = null,
        ) {
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed } ?: return
            val currentViewer = _uiState.value.archiveViewer ?: return
            val fallbackLabel =
                currentViewer.conversations.firstOrNull { it.conversationKey == conversationKey }?.displayLabel
                    ?: currentViewer.searchHits.firstOrNull { it.conversationKey == conversationKey }?.senderLabel
                    ?: conversationKey
            _uiState.update { state ->
                val viewer = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        viewer.copy(
                            errorMessage = null,
                            selectedConversationKey = conversationKey,
                            selectedConversationLabel = fallbackLabel,
                            threadHighlightQuery = highlightQuery.orEmpty(),
                            threadMessages = emptyList(),
                            threadTotalMessageCount = 0,
                            hasMoreThreadMessages = false,
                            isLoadingMoreMessages = true,
                        ),
                )
            }
            launchPagedArchiveViewerQuery(
                session = session,
                failedAction = ArchiveViewerRetryAction.OpenConversation(conversationKey, highlightQuery),
                query = { includeProtected ->
                    session.indexed.store.getMessagesPage(
                        conversationKey = conversationKey,
                        includeProtected = includeProtected,
                        offset = 0,
                        limit = ARCHIVE_VIEWER_MESSAGE_PAGE_SIZE,
                    )
                },
                reduce = { viewer, page ->
                    if (viewer.selectedConversationKey != conversationKey) {
                        null
                    } else {
                        viewer.copy(
                            errorMessage = null,
                            threadMessages = page.items,
                            threadTotalMessageCount = page.totalCount,
                            hasMoreThreadMessages = page.hasMore,
                            isLoadingMoreMessages = false,
                        )
                    }
                },
            )
        }

        fun onArchiveViewerLoadMoreMessages() {
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed } ?: return
            val viewer = _uiState.value.archiveViewer ?: return
            val conversationKey = viewer.selectedConversationKey ?: return
            if (viewer.isLoadingMoreMessages || !viewer.hasMoreThreadMessages) return
            loadMoreArchiveViewerMessages(
                session = session,
                conversationKey = conversationKey,
                offset = viewer.threadMessages.size,
            )
        }

        private fun loadMoreArchiveViewerMessages(
            session: ActiveArchiveViewerSession,
            conversationKey: String,
            offset: Int,
        ) {
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            errorMessage = null,
                            isLoadingMoreMessages = true,
                        ),
                )
            }
            launchPagedArchiveViewerQuery(
                session = session,
                failedAction = ArchiveViewerRetryAction.LoadMoreMessages(conversationKey, offset),
                query = { includeProtected ->
                    session.indexed.store.getMessagesPage(
                        conversationKey = conversationKey,
                        includeProtected = includeProtected,
                        offset = offset,
                        limit = ARCHIVE_VIEWER_MESSAGE_PAGE_SIZE,
                    )
                },
                reduce = { current, page ->
                    if (current.selectedConversationKey != conversationKey) {
                        null
                    } else {
                        current.copy(
                            errorMessage = null,
                            threadMessages = current.threadMessages + page.items,
                            threadTotalMessageCount = page.totalCount,
                            hasMoreThreadMessages = page.hasMore,
                            isLoadingMoreMessages = false,
                        )
                    }
                },
            )
        }

        fun onArchiveViewerBackToConversations() {
            archiveViewerExportJob?.cancel()
            archiveViewerExportJob = null
            lastFailedArchiveViewerAction = null
            _uiState.update { state ->
                val viewer = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        viewer
                            .clearingThreadExportState()
                            .copy(
                                errorMessage = null,
                                selectedConversationKey = null,
                                selectedConversationLabel = "",
                                threadHighlightQuery = "",
                                threadMessages = emptyList(),
                                threadTotalMessageCount = 0,
                                hasMoreThreadMessages = false,
                                isLoadingMoreMessages = false,
                            ),
                )
            }
        }

        fun onArchiveViewerVaultAccessChanged(
            isVaultUnlocked: Boolean,
            showUnlockBanner: Boolean,
        ) {
            val wasVaultUnlocked = archiveViewerVaultUnlocked
            val effectiveUnlocked = isVaultUnlocked && canAccessRealVault()
            val changed =
                archiveViewerVaultUnlocked != effectiveUnlocked ||
                    archiveViewerShowVaultUnlockBanner != showUnlockBanner
            archiveViewerVaultUnlocked = effectiveUnlocked
            archiveViewerShowVaultUnlockBanner = showUnlockBanner
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed }
            if (wasVaultUnlocked && !effectiveUnlocked) {
                session?.onVaultLocked()
            } else if (effectiveUnlocked) {
                session?.onVaultUnlocked()
            }
            if (!changed) {
                if (!effectiveUnlocked && _uiState.value.archiveViewer?.isVaultUnlocked == true) {
                    handleArchiveViewerVaultLockTransition(session, _uiState.value.archiveViewer)
                }
                return
            }
            resetArchiveViewerQueryScope()
            if (session == null) return
            val currentViewer = _uiState.value.archiveViewer ?: return
            if (currentViewer.isIndexing) {
                if (!effectiveUnlocked) {
                    _uiState.update { state ->
                        val viewer = state.archiveViewer ?: return@update state
                        state.copy(
                            archiveViewer =
                                viewer.copy(
                                    isVaultUnlocked = false,
                                    showVaultUnlockBanner = showUnlockBanner,
                                ),
                        )
                    }
                }
                return
            }
            launchArchiveViewerVaultRefresh(
                session = session,
                currentViewer = currentViewer,
                isVaultUnlocked = effectiveUnlocked,
                showUnlockBanner = showUnlockBanner,
            )
        }

        private fun launchArchiveViewerVaultRefresh(
            session: ActiveArchiveViewerSession,
            currentViewer: BackupArchiveViewerUiState,
            isVaultUnlocked: Boolean,
            showUnlockBanner: Boolean,
        ) {
            val effectiveUnlocked = isVaultUnlocked && canAccessRealVault()
            if (isVaultUnlocked && !effectiveUnlocked) {
                archiveViewerVaultUnlocked = false
                session.onVaultLocked()
                resetArchiveViewerQueryScope()
            }
            val generation = archiveViewerVaultAccessGeneration.get()
            _uiState.update { state ->
                val viewer = state.archiveViewer ?: return@update state
                val cleared = viewer.clearingError()
                state.copy(
                    archiveViewer =
                        if (!effectiveUnlocked) {
                            scrubArchiveViewerStateForVaultLock(cleared, showUnlockBanner)
                        } else {
                            cleared
                        },
                )
            }
            archiveViewerVaultRefreshJob?.cancel()
            archiveViewerVaultRefreshJob =
                launchArchiveViewerQuery(
                    session = session,
                    failedAction = ArchiveViewerRetryAction.VaultRefresh(effectiveUnlocked, showUnlockBanner),
                    generation = generation,
                ) {
                    refreshArchiveViewerAfterVaultAccessChange(
                        session = session,
                        currentViewer = currentViewer.clearingError(),
                        isVaultUnlocked = effectiveUnlocked,
                        showUnlockBanner = showUnlockBanner,
                        generation = generation,
                    )
                }
        }

        fun onRetryArchiveViewer() {
            _uiState.update { state ->
                val viewer = state.archiveViewer ?: return@update state
                state.copy(archiveViewer = viewer.clearingError())
            }
            val failedAction = lastFailedArchiveViewerAction
            lastFailedArchiveViewerAction = null
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed }
            val currentViewer = _uiState.value.archiveViewer
            if (session == null || currentViewer == null) {
                if (_uiState.value.pendingRestorePreview != null) {
                    onViewPendingRestorePreview()
                }
                return
            }
            replayArchiveViewerAction(session, currentViewer, failedAction)
        }

        private fun replayArchiveViewerAction(
            session: ActiveArchiveViewerSession,
            currentViewer: BackupArchiveViewerUiState,
            failedAction: ArchiveViewerRetryAction?,
        ) {
            when (failedAction) {
                is ArchiveViewerRetryAction.Search -> onArchiveViewerSearchQueryChange(failedAction.query)
                is ArchiveViewerRetryAction.LoadMoreConversations ->
                    loadMoreArchiveViewerConversations(session, failedAction.offset)
                is ArchiveViewerRetryAction.LoadMoreSearchHits ->
                    loadMoreArchiveViewerSearchHits(session, failedAction.query, failedAction.offset)
                is ArchiveViewerRetryAction.OpenConversation ->
                    onArchiveViewerOpenConversation(failedAction.conversationKey, failedAction.highlightQuery)
                is ArchiveViewerRetryAction.LoadMoreMessages ->
                    loadMoreArchiveViewerMessages(session, failedAction.conversationKey, failedAction.offset)
                is ArchiveViewerRetryAction.VaultRefresh -> {
                    val wasVaultUnlocked = archiveViewerVaultUnlocked
                    val effectiveUnlocked = effectiveArchiveViewerVaultUnlocked()
                    if (!(wasVaultUnlocked && !effectiveUnlocked)) {
                        launchArchiveViewerVaultRefresh(
                            session = session,
                            currentViewer = currentViewer,
                            isVaultUnlocked = effectiveUnlocked,
                            showUnlockBanner =
                                if (effectiveUnlocked) {
                                    failedAction.showUnlockBanner
                                } else {
                                    archiveViewerShowVaultUnlockBanner
                                },
                        )
                    }
                }
                null -> replayArchiveViewerFallback(session, currentViewer)
            }
        }

        private fun replayArchiveViewerFallback(
            session: ActiveArchiveViewerSession,
            currentViewer: BackupArchiveViewerUiState,
        ) {
            val selectedKey = currentViewer.selectedConversationKey
            when {
                selectedKey != null ->
                    onArchiveViewerOpenConversation(selectedKey, currentViewer.threadHighlightQuery.ifBlank { null })
                currentViewer.searchQuery.isNotBlank() ->
                    onArchiveViewerSearchQueryChange(currentViewer.searchQuery)
                currentViewer.hasMoreConversations -> onArchiveViewerLoadMoreConversations()
                else -> {
                    val wasVaultUnlocked = archiveViewerVaultUnlocked
                    val effectiveUnlocked = effectiveArchiveViewerVaultUnlocked()
                    if (!(wasVaultUnlocked && !effectiveUnlocked)) {
                        launchArchiveViewerVaultRefresh(
                            session = session,
                            currentViewer = currentViewer,
                            isVaultUnlocked = effectiveUnlocked,
                            showUnlockBanner = archiveViewerShowVaultUnlockBanner,
                        )
                    }
                }
            }
        }

        private suspend fun refreshArchiveViewerAfterVaultAccessChange(
            session: ActiveArchiveViewerSession,
            currentViewer: BackupArchiveViewerUiState,
            isVaultUnlocked: Boolean,
            showUnlockBanner: Boolean,
            generation: Long,
        ) {
            if (!ensureArchiveViewerResultOrSyncLock(session, generation, isVaultUnlocked)) return
            val overview =
                withContext(effectiveIoDispatcher) {
                    buildArchiveViewerOverviewState(
                        session = session,
                        isVaultUnlocked = isVaultUnlocked,
                        showVaultUnlockBanner = showUnlockBanner,
                        existingSearchQuery = currentViewer.searchQuery,
                    )
                }
            if (!ensureArchiveViewerResultOrSyncLock(session, generation, isVaultUnlocked)) return
            val refreshedViewer =
                refreshSelectedThreadForVaultAccess(
                    session = session,
                    currentViewer = currentViewer,
                    overview = overview,
                    isVaultUnlocked = isVaultUnlocked,
                    generation = generation,
                ) ?: return
            if (!ensureArchiveViewerResultOrSyncLock(session, generation, isVaultUnlocked)) return
            var committed = false
            _uiState.update { state ->
                val existingViewer = state.archiveViewer
                if (!canCommitArchiveViewerResult(session, generation, isVaultUnlocked) || existingViewer == null) {
                    return@update state
                }
                committed = true
                state.copy(
                    archiveViewer =
                        refreshedViewer.copy(
                            threadExportStatusMessage =
                                refreshedViewer.threadExportStatusMessage ?: existingViewer.threadExportStatusMessage,
                            isThreadExportStatusError =
                                if (refreshedViewer.threadExportStatusMessage != null) {
                                    refreshedViewer.isThreadExportStatusError
                                } else {
                                    existingViewer.isThreadExportStatusError
                                },
                        ),
                )
            }
            if (!committed) {
                ensureArchiveViewerResultOrSyncLock(session, generation, isVaultUnlocked)
            }
        }

        private suspend fun refreshSelectedThreadForVaultAccess(
            session: ActiveArchiveViewerSession,
            currentViewer: BackupArchiveViewerUiState,
            overview: BackupArchiveViewerUiState,
            isVaultUnlocked: Boolean,
            generation: Long,
        ): BackupArchiveViewerUiState? {
            val selectedKey = currentViewer.selectedConversationKey ?: return overview
            val threadPage =
                withContext(effectiveIoDispatcher) {
                    session.indexed.store.getMessagesPage(
                        conversationKey = selectedKey,
                        includeProtected = isVaultUnlocked,
                        offset = 0,
                        limit = ARCHIVE_VIEWER_MESSAGE_PAGE_SIZE,
                    )
                }
            if (!ensureArchiveViewerResultOrSyncLock(session, generation, isVaultUnlocked)) return null
            if (threadPage.totalCount <= 0) return overview
            return overview.copy(
                selectedConversationKey = selectedKey,
                selectedConversationLabel = currentViewer.selectedConversationLabel,
                threadHighlightQuery = currentViewer.threadHighlightQuery,
                threadMessages = threadPage.items,
                threadTotalMessageCount = threadPage.totalCount,
                hasMoreThreadMessages = threadPage.hasMore,
                isLoadingMoreMessages = false,
            )
        }

        fun onArchiveViewerRestoreConversation(conversationKey: String) {
            val session = activeArchiveViewerSession ?: return
            val template = session.handoffPreviewTemplate ?: return
            if (archiveViewerHandoffJob?.isActive == true) return
            val includeProtectedVault = canAccessRealVault()
            if (!needsUnlockedPreviewHydration(template.preview, conversationKey, includeProtectedVault)) {
                completeArchiveViewerRestoreHandoff(
                    template = template,
                    conversationKey = conversationKey,
                    includeProtectedVault = includeProtectedVault,
                )
                return
            }
            launchHydratedArchiveViewerHandoff(session, template, conversationKey)
        }

        private fun launchHydratedArchiveViewerHandoff(
            session: ActiveArchiveViewerSession,
            template: PendingRestorePreview,
            conversationKey: String,
        ) {
            archiveViewerHandoffJob =
                viewModelScope.launch {
                    val currentJob = coroutineContext[Job]
                    try {
                        if (!isArchiveViewerSessionActive(session)) return@launch
                        val hydratedPreview = hydrateUnlockedPreviewOrNull(session, template.preview)
                        if (!isArchiveViewerSessionActive(session)) return@launch
                        val canAccessVaultNow = canAccessRealVault()
                        val effectiveTemplate =
                            if (canAccessVaultNow && hydratedPreview != null) {
                                template.copy(preview = hydratedPreview)
                            } else {
                                template
                            }
                        clearArchiveViewerHandoffJobIfCurrent(currentJob)
                        completeArchiveViewerRestoreHandoff(
                            template = effectiveTemplate,
                            conversationKey = conversationKey,
                            includeProtectedVault = canAccessVaultNow,
                        )
                    } finally {
                        clearArchiveViewerHandoffJobIfCurrent(currentJob)
                    }
                }
        }

        private fun isArchiveViewerSessionActive(session: ActiveArchiveViewerSession): Boolean =
            activeArchiveViewerSession === session && !session.isClosed && !session.indexed.store.isClosed

        private fun clearArchiveViewerHandoffJobIfCurrent(job: Job?) {
            if (archiveViewerHandoffJob === job) {
                archiveViewerHandoffJob = null
            }
        }

        private suspend fun hydrateUnlockedPreviewOrNull(
            session: ActiveArchiveViewerSession,
            basePreview: RestoreArchivePreview,
        ): RestoreArchivePreview? =
            withContext(effectiveIoDispatcher) {
                if (session.indexed.store.isClosed) {
                    null
                } else {
                    try {
                        session.indexed.store.buildUnlockedRestorePreview(basePreview)
                    } catch (_: IllegalStateException) {
                        null
                    }
                }
            }

        private fun completeArchiveViewerRestoreHandoff(
            template: PendingRestorePreview,
            conversationKey: String,
            includeProtectedVault: Boolean,
        ) {
            val handoffPreview =
                buildSingleConversationRestorePreview(
                    template = template,
                    conversationKey = conversationKey,
                    includeProtectedVault = includeProtectedVault,
                )
            closeActiveArchiveViewerSession(preserveHandoff = true)
            _uiState.update {
                it.copy(
                    archiveViewer = null,
                    pendingRestorePreview = handoffPreview,
                )
            }
        }

        suspend fun loadArchiveViewerPreviewBitmap(mediaKey: String): Bitmap? {
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed } ?: return null
            val includeProtected = effectiveArchiveViewerVaultUnlocked()
            return session.previewCache.loadPreviewBitmap(
                mediaKey = mediaKey,
                includeProtected = includeProtected,
            )
        }

        fun onArchiveViewerOpenThreadExportDialog() {
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed } ?: return
            val viewer = _uiState.value.archiveViewer ?: return
            if (!viewer.canExportThread || viewer.isExportingThread) return
            val wasVaultUnlocked = archiveViewerVaultUnlocked
            val effectiveUnlocked = effectiveArchiveViewerVaultUnlocked()
            if (wasVaultUnlocked && !effectiveUnlocked) {
                return
            }
            if (!isArchiveViewerSessionActive(session)) return
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            showThreadExportDialog = true,
                            threadExportStatusMessage = null,
                            isThreadExportStatusError = false,
                        ),
                )
            }
        }

        fun onDismissArchiveViewerThreadExportDialog() {
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(archiveViewer = current.copy(showThreadExportDialog = false))
            }
        }

        fun onDismissArchiveViewerThreadExportStatus() {
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            threadExportStatusMessage = null,
                            isThreadExportStatusError = false,
                        ),
                )
            }
        }

        fun onConfirmArchiveViewerThreadExport(
            format: PlaintextExportFormat,
            onReadyToLaunchPicker: (PendingArchiveViewerThreadExportRequest) -> Unit,
        ) {
            if (format !in ARCHIVE_VIEWER_THREAD_EXPORT_FORMATS) return
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed } ?: return
            val viewer = _uiState.value.archiveViewer ?: return
            val conversationKey = viewer.selectedConversationKey ?: return
            if (!viewer.canExportThread || viewer.isExportingThread) return

            val wasVaultUnlocked = archiveViewerVaultUnlocked || viewer.isVaultUnlocked
            val effectiveUnlocked = effectiveArchiveViewerVaultUnlocked()
            if (wasVaultUnlocked && !effectiveUnlocked) {
                val lockedMessage =
                    resources.resolveString(
                        R.string.backup_viewer_export_thread_vault_locked,
                        "Private Vault locked. Unencrypted export was cancelled.",
                    )
                _uiState.update { state ->
                    val current = state.archiveViewer ?: return@update state
                    state.copy(
                        archiveViewer =
                            current.copy(
                                showThreadExportDialog = false,
                                threadExportStatusMessage = lockedMessage,
                                isThreadExportStatusError = true,
                            ),
                    )
                }
                return
            }

            if (!isArchiveViewerSessionActive(session)) return
            val generation = archiveViewerVaultAccessGeneration.get()
            val suggestedFileName =
                buildArchiveViewerExportFileName(
                    conversationLabel = viewer.selectedConversationLabel,
                    conversationKey = conversationKey,
                    format = format,
                )
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            showThreadExportDialog = false,
                            threadExportStatusMessage = null,
                            isThreadExportStatusError = false,
                        ),
                )
            }
            onReadyToLaunchPicker(
                PendingArchiveViewerThreadExportRequest(
                    conversationKey = conversationKey,
                    conversationLabel = viewer.selectedConversationLabel,
                    format = format,
                    includeProtected = effectiveUnlocked,
                    generation = generation,
                    suggestedFileName = suggestedFileName,
                ),
            )
        }

        fun onCancelArchiveViewerThreadExportPicker() {
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(archiveViewer = current.copy(showThreadExportDialog = false))
            }
        }

        fun onArchiveViewerThreadExportOrphanedDestination(onDeleteEmptyDestination: (() -> Unit)? = null) {
            deleteAbortedArchiveViewerDestinationAsync(onDeleteEmptyDestination)
            reportArchiveViewerThreadExportInterrupted()
        }

        @Suppress("LongParameterList")
        fun onExportArchiveViewerThreadToStream(
            conversationKey: String,
            format: PlaintextExportFormat,
            includeProtected: Boolean,
            generation: Long,
            openOutputStream: () -> OutputStream?,
            onDeleteEmptyDestination: (() -> Unit)? = null,
        ) {
            val activeSession =
                resolveAuthorizedArchiveViewerExportSession(
                    format = format,
                    includeProtected = includeProtected,
                    generation = generation,
                    onDeleteEmptyDestination = onDeleteEmptyDestination,
                ) ?: return
            markArchiveViewerThreadExportStarted(format)
            archiveViewerExportJob =
                viewModelScope.launch {
                    val currentJob = coroutineContext[Job]
                    try {
                        runArchiveViewerThreadExportJob(
                            activeSession = activeSession,
                            conversationKey = conversationKey,
                            format = format,
                            includeProtected = includeProtected,
                            generation = generation,
                            openOutputStream = openOutputStream,
                            onDeleteEmptyDestination = onDeleteEmptyDestination,
                        )
                    } finally {
                        if (archiveViewerExportJob === currentJob) {
                            archiveViewerExportJob = null
                        }
                    }
                }
        }

        private fun resolveAuthorizedArchiveViewerExportSession(
            format: PlaintextExportFormat,
            includeProtected: Boolean,
            generation: Long,
            onDeleteEmptyDestination: (() -> Unit)?,
        ): ActiveArchiveViewerSession? {
            if (format !in ARCHIVE_VIEWER_THREAD_EXPORT_FORMATS) {
                deleteAbortedArchiveViewerDestinationAsync(onDeleteEmptyDestination)
                return null
            }
            val session = activeArchiveViewerSession?.takeUnless { it.isClosed }
            val isAuthorized =
                session != null &&
                    isArchiveViewerThreadExportAuthorized(
                        session = session,
                        generation = generation,
                        includeProtected = includeProtected,
                    )
            if (!isAuthorized || archiveViewerExportJob?.isActive == true) {
                deleteAbortedArchiveViewerDestinationAsync(onDeleteEmptyDestination)
                when {
                    session == null && archiveViewerExportJob?.isActive != true ->
                        reportArchiveViewerThreadExportInterrupted()
                    includeProtected && (!archiveViewerVaultUnlocked || !canAccessRealVault()) -> {
                        effectiveArchiveViewerVaultUnlocked()
                        updateArchiveViewerThreadExportFailure(
                            message =
                                resources.resolveString(
                                    R.string.backup_viewer_export_thread_vault_locked,
                                    "Private Vault locked. Unencrypted export was cancelled.",
                                ),
                        )
                    }
                }
                return null
            }
            return session
        }

        private fun markArchiveViewerThreadExportStarted(format: PlaintextExportFormat) {
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            showThreadExportDialog = false,
                            isExportingThread = true,
                            threadExportProgressCount = 0,
                            threadExportFormat = format,
                            isThreadExportCancelling = false,
                            threadExportStatusMessage = null,
                            isThreadExportStatusError = false,
                        ),
                )
            }
        }

        @Suppress("LongParameterList")
        private suspend fun runArchiveViewerThreadExportJob(
            activeSession: ActiveArchiveViewerSession,
            conversationKey: String,
            format: PlaintextExportFormat,
            includeProtected: Boolean,
            generation: Long,
            openOutputStream: () -> OutputStream?,
            onDeleteEmptyDestination: (() -> Unit)?,
        ) {
            var exportCompletedCleanly = false
            val exportAuthorizationCheck: () -> Boolean = {
                isArchiveViewerThreadExportAuthorized(
                    session = activeSession,
                    generation = generation,
                    includeProtected = includeProtected,
                )
            }
            try {
                val result =
                    streamArchiveViewerThreadExport(
                        activeSession = activeSession,
                        conversationKey = conversationKey,
                        format = format,
                        includeProtected = includeProtected,
                        generation = generation,
                        openOutputStream = openOutputStream,
                        exportAuthorizationCheck = exportAuthorizationCheck,
                    )
                if (!exportAuthorizationCheck()) {
                    throw ArchiveViewerExportVaultLockedException()
                }
                exportCompletedCleanly =
                    applyArchiveViewerThreadExportOutcome(
                        result = result,
                        format = format,
                        onDeleteEmptyDestination = onDeleteEmptyDestination,
                    )
            } catch (_: ArchiveViewerExportVaultLockedException) {
                handleArchiveViewerThreadExportVaultLocked(onDeleteEmptyDestination)
            } catch (_: CancellationException) {
                handleArchiveViewerThreadExportCancelled(
                    includeProtected = includeProtected,
                    onDeleteEmptyDestination = onDeleteEmptyDestination,
                )
            } catch (e: Exception) {
                handleArchiveViewerThreadExportError(
                    error = e,
                    exportCompletedCleanly = exportCompletedCleanly,
                    onDeleteEmptyDestination = onDeleteEmptyDestination,
                )
            }
        }

        private suspend fun handleArchiveViewerThreadExportVaultLocked(onDeleteEmptyDestination: (() -> Unit)?) {
            val lockedMessage =
                resources.resolveString(
                    R.string.backup_viewer_export_thread_vault_locked,
                    "Private Vault locked. Unencrypted export was cancelled.",
                )
            effectiveArchiveViewerVaultUnlocked()
            updateArchiveViewerThreadExportFailure(message = lockedMessage)
            deleteAbortedArchiveViewerDestination(onDeleteEmptyDestination)
        }

        private suspend fun handleArchiveViewerThreadExportCancelled(
            includeProtected: Boolean,
            onDeleteEmptyDestination: (() -> Unit)?,
        ) {
            val locked = includeProtected && (!archiveViewerVaultUnlocked || !canAccessRealVault())
            val message =
                if (locked) {
                    resources.resolveString(
                        R.string.backup_viewer_export_thread_vault_locked,
                        "Private Vault locked. Unencrypted export was cancelled.",
                    )
                } else {
                    resources.resolveString(
                        R.string.backup_plaintext_export_cancelled,
                        "Unencrypted export cancelled.",
                    )
                }
            updateArchiveViewerThreadExportFailure(message = message)
            deleteAbortedArchiveViewerDestination(onDeleteEmptyDestination)
        }

        private suspend fun handleArchiveViewerThreadExportError(
            error: Exception,
            exportCompletedCleanly: Boolean,
            onDeleteEmptyDestination: (() -> Unit)?,
        ) {
            if (!exportCompletedCleanly) {
                deleteAbortedArchiveViewerDestination(onDeleteEmptyDestination)
            }
            val fallback =
                resources.resolveString(
                    R.string.backup_plaintext_export_error,
                    "Unencrypted export could not be completed. Please try again.",
                )
            updateArchiveViewerThreadExportFailure(
                message = sanitizeBackupErrorMessage(error.message, fallback),
            )
        }

        @Suppress("LongParameterList")
        private suspend fun streamArchiveViewerThreadExport(
            activeSession: ActiveArchiveViewerSession,
            conversationKey: String,
            format: PlaintextExportFormat,
            includeProtected: Boolean,
            generation: Long,
            openOutputStream: () -> OutputStream?,
            exportAuthorizationCheck: () -> Boolean,
        ): PlaintextExportResult =
            withContext(effectiveIoDispatcher) {
                if (!exportAuthorizationCheck()) {
                    throw ArchiveViewerExportVaultLockedException()
                }
                val output =
                    openOutputStream()
                        ?: throw IOException(
                            resources.resolveString(
                                R.string.backup_plaintext_open_destination_error,
                                "Could not open destination file",
                            ),
                        )
                val dataSource =
                    buildArchiveViewerThreadExportDataSource(
                        store = activeSession.indexed.store,
                        conversationKey = conversationKey,
                        includeProtected = includeProtected,
                        createdAtEpochMs = clockEpochMs(),
                        isExportAuthorized = exportAuthorizationCheck,
                    )
                dataSource.use { source ->
                    output.use { out ->
                        PlaintextMessageExporter().exportStream(
                            dataSource = source,
                            format = format,
                            outputStream = out,
                            includeVaultAndTrash = false,
                            onProgress = { progress ->
                                updateArchiveViewerThreadExportProgress(
                                    session = activeSession,
                                    generation = generation,
                                    exportedCount = progress.exportedCount,
                                    format = format,
                                )
                            },
                        )
                    }
                }
            }

        private suspend fun applyArchiveViewerThreadExportOutcome(
            result: PlaintextExportResult,
            format: PlaintextExportFormat,
            onDeleteEmptyDestination: (() -> Unit)?,
        ): Boolean {
            if (result.abortedNoMatches || result.exportedCount == 0) {
                deleteAbortedArchiveViewerDestination(onDeleteEmptyDestination)
                updateArchiveViewerThreadExportFailure(
                    message =
                        resources.resolveString(
                            R.string.backup_viewer_export_thread_no_matches,
                            "No visible messages available to export.",
                        ),
                )
                return false
            }
            val formatUpper = format.extension.uppercase(java.util.Locale.ROOT)
            val successMessage =
                resources?.getQuantityString(
                    R.plurals.backup_plaintext_export_complete,
                    result.exportedCount,
                    result.exportedCount,
                    formatUpper,
                ) ?: "Exported ${result.exportedCount} messages to unencrypted $formatUpper (OTPs redacted)."
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            isExportingThread = false,
                            threadExportProgressCount = result.exportedCount,
                            threadExportFormat = format,
                            isThreadExportCancelling = false,
                            threadExportStatusMessage = successMessage,
                            isThreadExportStatusError = false,
                        ),
                )
            }
            return true
        }

        fun onCancelArchiveViewerThreadExport() {
            val activeJob = archiveViewerExportJob ?: return
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                if (!current.isExportingThread) return@update state
                state.copy(archiveViewer = current.copy(isThreadExportCancelling = true))
            }
            activeJob.cancel()
        }

        private fun isArchiveViewerThreadExportAuthorized(
            session: ActiveArchiveViewerSession,
            generation: Long,
            includeProtected: Boolean,
        ): Boolean =
            isArchiveViewerSessionActive(session) &&
                generation == archiveViewerVaultAccessGeneration.get() &&
                (!includeProtected || (archiveViewerVaultUnlocked && canAccessRealVault()))

        private fun updateArchiveViewerThreadExportProgress(
            session: ActiveArchiveViewerSession,
            generation: Long,
            exportedCount: Int,
            format: PlaintextExportFormat,
        ) {
            if (!isArchiveViewerSessionActive(session) || generation != archiveViewerVaultAccessGeneration.get()) {
                return
            }
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                if (!current.isExportingThread) return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            threadExportProgressCount = exportedCount,
                            threadExportFormat = format,
                        ),
                )
            }
        }

        private fun reportArchiveViewerThreadExportInterrupted() {
            val message =
                resources.resolveString(
                    R.string.backup_viewer_export_thread_interrupted_error,
                    "Archived conversation export could not be resumed. Please open the archive and try again.",
                )
            _uiState.update { state ->
                val current = state.archiveViewer
                if (current != null) {
                    state.copy(
                        archiveViewer =
                            current.copy(
                                showThreadExportDialog = false,
                                isExportingThread = false,
                                isThreadExportCancelling = false,
                                threadExportStatusMessage = message,
                                isThreadExportStatusError = true,
                            ),
                    )
                } else {
                    state.copy(
                        statusMessage = message,
                        statusKind = BackupStatusKind.ERROR,
                        failedOperation = null,
                    )
                }
            }
        }

        private fun updateArchiveViewerThreadExportFailure(message: String) {
            _uiState.update { state ->
                val current = state.archiveViewer ?: return@update state
                state.copy(
                    archiveViewer =
                        current.copy(
                            showThreadExportDialog = false,
                            isExportingThread = false,
                            isThreadExportCancelling = false,
                            threadExportStatusMessage = message,
                            isThreadExportStatusError = true,
                        ),
                )
            }
        }

        private suspend fun deleteAbortedArchiveViewerDestination(onDeleteEmptyDestination: (() -> Unit)?) {
            if (onDeleteEmptyDestination == null) return
            withContext(NonCancellable + effectiveIoDispatcher) {
                runCatching { onDeleteEmptyDestination.invoke() }
            }
        }

        private fun deleteAbortedArchiveViewerDestinationAsync(onDeleteEmptyDestination: (() -> Unit)?) {
            if (onDeleteEmptyDestination == null) return
            archiveViewerCleanupScope.launch(effectiveIoDispatcher) {
                runCatching { onDeleteEmptyDestination.invoke() }
            }
        }

        fun onCloseArchiveViewer() {
            closeActiveArchiveViewerSession(preserveHandoff = false)
            _uiState.update { it.copy(archiveViewer = null) }
        }

        private fun closeActiveArchiveViewerSession(preserveHandoff: Boolean) {
            archiveViewerVaultAccessGeneration.incrementAndGet()
            archiveViewerJob?.cancel()
            archiveViewerJob = null
            archiveViewerQueryScopeJob?.cancel()
            archiveViewerQueryScopeJob = null
            archiveViewerSessionJob?.cancel()
            archiveViewerSessionJob = null
            archiveViewerSearchJob?.cancel()
            archiveViewerSearchJob = null
            archiveViewerVaultRefreshJob?.cancel()
            archiveViewerVaultRefreshJob = null
            archiveViewerHandoffJob?.cancel()
            archiveViewerHandoffJob = null
            archiveViewerExportJob?.cancel()
            archiveViewerExportJob = null
            lastFailedArchiveViewerAction = null
            val sessionToClose = activeArchiveViewerSession
            activeArchiveViewerSession = null
            if (sessionToClose != null) {
                sessionToClose.invalidate(preserveHandoff = preserveHandoff)
                archiveViewerCleanupScope.launch(effectiveIoDispatcher) {
                    sessionToClose.closeResources(preserveHandoff = preserveHandoff)
                }
            }
        }

        override fun onCleared() {
            cancelRecoveryKeyLoad()
            activePlaintextPreviewCountJob?.cancel()
            activePlaintextPrecheckJob?.cancel()
            authGate.revokeAll()
            closeActiveArchiveViewerSession(preserveHandoff = false)
            clearPendingRestoreConfirmation(_uiState.value.pendingRestoreConfirmation)
            clearPendingRestorePreview(_uiState.value.pendingRestorePreview)
            super.onCleared()
        }

        companion object {
            const val MIN_PASSPHRASE_LENGTH = 8
            private const val CREDENTIAL_VERIFY_THROTTLE_THRESHOLD = 3
            private const val CREDENTIAL_VERIFY_BASE_THROTTLE_MS = 350L
            private const val CREDENTIAL_VERIFY_MAX_THROTTLE_MS = 2_000L
            private const val TOKEN_EXPIRY_SKEW_MS = 60_000L
            const val AUTH_REQUIRED_PASSPHRASE_ERROR = "Verify your identity before changing the backup passphrase."
            const val AUTH_REQUIRED_SAVED_KEY_ERROR = "Verify your identity before unlocking with this device's saved backup key."
            const val AUTH_REQUIRED_PLAINTEXT_EXPORT_ERROR =
                "Verify your identity before exporting unencrypted messages."
            const val AUTH_REQUIRED_PLAINTEXT_VAULT_EXPORT_ERROR =
                "Unlock Private Vault before exporting Vault and Recycle Bin messages."
            const val AUTH_REQUIRED_DRIVE_DELETE_ERROR =
                "Verify your identity before deleting cloud backups from Google Drive."
            const val AUTH_REQUIRED_SAF_DELETE_ERROR =
                "Verify your identity before deleting local backups from your backup folder."
            const val CREDENTIAL_RECOVERY_NOTICE_TEXT =
                "Local backup keys were reset after a device security storage error. " +
                    "Save your new printable recovery key and reconnect Google Drive if cloud sync is enabled."
        }
    }

private sealed interface ArchiveViewerRetryAction {
    data class Search(
        val query: String,
    ) : ArchiveViewerRetryAction

    data class LoadMoreConversations(
        val offset: Int,
    ) : ArchiveViewerRetryAction

    data class LoadMoreSearchHits(
        val query: String,
        val offset: Int,
    ) : ArchiveViewerRetryAction

    data class OpenConversation(
        val conversationKey: String,
        val highlightQuery: String?,
    ) : ArchiveViewerRetryAction

    data class LoadMoreMessages(
        val conversationKey: String,
        val offset: Int,
    ) : ArchiveViewerRetryAction

    data class VaultRefresh(
        val isVaultUnlocked: Boolean,
        val showUnlockBanner: Boolean,
    ) : ArchiveViewerRetryAction
}

private val UNSAFE_ARCHIVE_VIEWER_ERROR_TOKENS =
    listOf("\n", "\r", "/", "\\", ".db", "fts5", "no such table", "sql")

private fun containsUnsafeViewerErrorDetails(raw: String): Boolean =
    UNSAFE_ARCHIVE_VIEWER_ERROR_TOKENS.any { token -> raw.contains(token, ignoreCase = true) }

@Suppress("TooManyFunctions")
private class BackupSensitiveActionAuthGate {
    @Volatile
    var isPassphraseChangeAuthorized: Boolean = false
        private set

    @Volatile
    private var savedDeviceKeyRestoreAuthorized: Boolean = false

    @Volatile
    var isPlaintextExportAuthorized: Boolean = false
        private set

    @Volatile
    var isFinanceVerifiedForPlaintextExport: Boolean = false
        private set

    @Volatile
    var isRealVaultAuthorizedForPlaintextExport: Boolean = false
        private set

    @Volatile
    var isRealVaultPreservedForPickerStop: Boolean = false
        private set

    @Volatile
    private var driveDeleteAuthorized: Boolean = false

    @Volatile
    private var safDeleteAuthorized: Boolean = false

    fun setPassphraseChangeAuthorized(authorized: Boolean) {
        isPassphraseChangeAuthorized = authorized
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

    fun authorizePlaintextExport(
        financeVerified: Boolean = false,
        realVaultAuthorized: Boolean = false,
    ) {
        isPlaintextExportAuthorized = true
        isFinanceVerifiedForPlaintextExport = financeVerified
        isRealVaultAuthorizedForPlaintextExport = realVaultAuthorized
        isRealVaultPreservedForPickerStop = false
    }

    fun revokeRealVaultForPlaintextExport() {
        isRealVaultAuthorizedForPlaintextExport = false
        isRealVaultPreservedForPickerStop = false
    }

    fun consumePlaintextExport(): Boolean {
        if (!isPlaintextExportAuthorized) return false
        isPlaintextExportAuthorized = false
        isFinanceVerifiedForPlaintextExport = false
        isRealVaultAuthorizedForPlaintextExport = false
        isRealVaultPreservedForPickerStop = false
        return true
    }

    fun revokePlaintextExport() {
        isPlaintextExportAuthorized = false
        isFinanceVerifiedForPlaintextExport = false
        isRealVaultAuthorizedForPlaintextExport = false
        isRealVaultPreservedForPickerStop = false
    }

    fun authorizeDriveDelete() {
        driveDeleteAuthorized = true
    }

    fun consumeDriveDelete(): Boolean {
        if (!driveDeleteAuthorized) return false
        driveDeleteAuthorized = false
        return true
    }

    fun revokeDriveDelete() {
        driveDeleteAuthorized = false
    }

    fun authorizeSafDelete() {
        safDeleteAuthorized = true
    }

    fun consumeSafDelete(): Boolean {
        if (!safDeleteAuthorized) return false
        safDeleteAuthorized = false
        return true
    }

    fun revokeSafDelete() {
        safDeleteAuthorized = false
    }

    fun revokeAll(preservePlaintextExport: Boolean = false) {
        isPassphraseChangeAuthorized = false
        savedDeviceKeyRestoreAuthorized = false
        driveDeleteAuthorized = false
        safDeleteAuthorized = false
        if (!preservePlaintextExport) {
            isPlaintextExportAuthorized = false
            isFinanceVerifiedForPlaintextExport = false
            isRealVaultAuthorizedForPlaintextExport = false
            isRealVaultPreservedForPickerStop = false
        } else if (isRealVaultAuthorizedForPlaintextExport) {
            isRealVaultPreservedForPickerStop = true
        }
    }
}

private fun Resources?.resolveString(
    @StringRes resId: Int,
    fallback: String,
    vararg args: Any,
): String =
    this?.let { res ->
        if (args.isEmpty()) res.getString(resId) else res.getString(resId, *args)
    } ?: fallback

private sealed interface SafSingleDeleteOutcome {
    data class Success(
        val result: SafDeleteArchiveResult,
    ) : SafSingleDeleteOutcome

    data class Failed(
        val message: String,
        val clearArchives: Boolean,
    ) : SafSingleDeleteOutcome
}

private object BackupStatusMessageFormatter {
    fun singleSafDeleteSuccess(
        result: SafDeleteArchiveResult,
        resources: Resources?,
    ): String =
        when {
            result.prunedBlobCount > 0 -> {
                val prunedDetail =
                    resources?.getQuantityString(
                        R.plurals.backup_saf_delete_pruned_blobs,
                        result.prunedBlobCount,
                        result.prunedBlobCount,
                    ) ?: " · Removed ${result.prunedBlobCount} unused media " +
                        ChoiceFormat("0#attachments|1#attachment|2#attachments").format(result.prunedBlobCount)
                resources.resolveString(
                    R.string.backup_saf_delete_single_success_with_detail,
                    "Deleted ${result.deletedArchive.name} from backup folder$prunedDetail",
                    result.deletedArchive.name,
                    prunedDetail,
                )
            }
            result.skippedBlobPruningReason != null -> {
                val skippedDetail = " · ${result.skippedBlobPruningReason}"
                resources.resolveString(
                    R.string.backup_saf_delete_single_success_with_detail,
                    "Deleted ${result.deletedArchive.name} from backup folder$skippedDetail",
                    result.deletedArchive.name,
                    skippedDetail,
                )
            }
            else ->
                resources.resolveString(
                    R.string.backup_saf_delete_single_success,
                    "Deleted ${result.deletedArchive.name} from backup folder",
                    result.deletedArchive.name,
                )
        }

    fun safDeletePermissionExpired(resources: Resources?): String = SafStorageErrorMessages.folderAccessExpired(resources)

    fun singleDriveDeleteSuccess(
        result: DriveSingleDeleteResult.Success,
        resources: Resources?,
    ): String =
        when {
            result.prunedBlobCount > 0 -> {
                val prunedDetail =
                    resources?.getQuantityString(
                        R.plurals.backup_drive_delete_pruned_blobs,
                        result.prunedBlobCount,
                        result.prunedBlobCount,
                    ) ?: " · Removed ${result.prunedBlobCount} unused media " +
                        ChoiceFormat("0#attachments|1#attachment|2#attachments").format(result.prunedBlobCount)
                resources.resolveString(
                    R.string.backup_drive_delete_single_success_with_detail,
                    "Deleted ${result.deletedArchive.name} from Google Drive$prunedDetail",
                    result.deletedArchive.name,
                    prunedDetail,
                )
            }
            result.skippedBlobPruningReason != null -> {
                val skippedDetail = " · ${result.skippedBlobPruningReason}"
                resources.resolveString(
                    R.string.backup_drive_delete_single_success_with_detail,
                    "Deleted ${result.deletedArchive.name} from Google Drive$skippedDetail",
                    result.deletedArchive.name,
                    skippedDetail,
                )
            }
            else ->
                resources.resolveString(
                    R.string.backup_drive_delete_single_success,
                    "Deleted ${result.deletedArchive.name} from Google Drive",
                    result.deletedArchive.name,
                )
        }

    fun deleteAllDriveSuccess(
        result: DriveDeleteAllResult.Success,
        resources: Resources?,
    ): String {
        val archivesText =
            resources?.getQuantityString(
                R.plurals.backup_drive_delete_all_archives_count,
                result.deletedArchiveCount,
                result.deletedArchiveCount,
            ) ?: "${result.deletedArchiveCount} cloud " +
                ChoiceFormat("0#backups|1#backup|2#backups").format(result.deletedArchiveCount)
        val blobsText =
            resources?.getQuantityString(
                R.plurals.backup_drive_delete_all_blobs_count,
                result.deletedBlobCount,
                result.deletedBlobCount,
            ) ?: "${result.deletedBlobCount} media " +
                ChoiceFormat("0#attachments|1#attachment|2#attachments").format(result.deletedBlobCount)
        return resources.resolveString(
            R.string.backup_drive_delete_all_success,
            "Deleted $archivesText and $blobsText from Google Drive.",
            archivesText,
            blobsText,
        )
    }

    fun xmlImportComplete(
        report: XmlImportReport,
        resources: Resources?,
    ): String {
        val duplicatesText =
            formatQuantity(resources, R.plurals.backup_xml_import_duplicates_skipped, report.skippedDuplicates, "duplicate", "duplicates")
        val restoredText =
            formatQuantity(
                resources,
                R.plurals.backup_xml_import_attachments_restored,
                report.attachmentsRestored,
                "attachment",
                "attachments",
            )
        if (report.missingAttachments > 0 || report.skippedMalformed > 0 || report.warnings.isNotEmpty()) {
            return xmlImportCompleteWithWarnings(report, resources, duplicatesText, restoredText)
        }
        return if (report.attachmentsRestored > 0) {
            resources.resolveString(
                R.string.backup_xml_import_complete_with_attachments,
                "Import complete: ${report.importedSms} SMS, ${report.importedMms} MMS, " +
                    "and $restoredText imported, $duplicatesText skipped.",
                report.importedSms,
                report.importedMms,
                restoredText,
                duplicatesText,
            )
        } else {
            resources.resolveString(
                R.string.backup_xml_import_complete,
                "Import complete: ${report.importedSms} SMS and ${report.importedMms} MMS imported, $duplicatesText skipped.",
                report.importedSms,
                report.importedMms,
                duplicatesText,
            )
        }
    }

    private fun xmlImportCompleteWithWarnings(
        report: XmlImportReport,
        resources: Resources?,
        duplicatesText: String,
        restoredText: String,
    ): String {
        val warningParts = mutableListOf<String>()
        if (report.missingAttachments > 0) {
            warningParts +=
                formatQuantity(
                    resources,
                    R.plurals.backup_xml_import_attachments_missing,
                    report.missingAttachments,
                    "attachment could not be restored",
                    "attachments could not be restored",
                )
        }
        if (report.skippedMalformed > 0) {
            warningParts +=
                formatQuantity(
                    resources,
                    R.plurals.backup_import_malformed_skipped,
                    report.skippedMalformed,
                    "malformed entry skipped",
                    "malformed entries skipped",
                )
        }
        val warningSummary =
            if (warningParts.isNotEmpty()) {
                warningParts.joinToString("; ")
            } else {
                report.warnings.firstOrNull().orEmpty()
            }
        return if (report.attachmentsRestored > 0) {
            resources.resolveString(
                R.string.backup_xml_import_complete_with_attachments_and_warnings,
                "Import complete with warnings: ${report.importedSms} SMS, ${report.importedMms} MMS, " +
                    "and $restoredText imported; $warningSummary; $duplicatesText skipped.",
                report.importedSms,
                report.importedMms,
                restoredText,
                warningSummary,
                duplicatesText,
            )
        } else {
            resources.resolveString(
                R.string.backup_xml_import_complete_with_warnings,
                "Import complete with warnings: ${report.importedSms} SMS and ${report.importedMms} MMS imported; " +
                    "$warningSummary; $duplicatesText skipped.",
                report.importedSms,
                report.importedMms,
                warningSummary,
                duplicatesText,
            )
        }
    }

    private fun formatQuantity(
        resources: Resources?,
        pluralResId: Int,
        count: Int,
        singularFallback: String,
        pluralFallback: String,
    ): String =
        resources?.getQuantityString(pluralResId, count, count)
            ?: "$count ${ChoiceFormat("0#$pluralFallback|1#$singularFallback|2#$pluralFallback").format(count)}"

    fun xmlImportComplete(
        importedSms: Int,
        importedMms: Int,
        skippedDuplicates: Int,
        resources: Resources?,
    ): String =
        xmlImportComplete(
            report =
                XmlImportReport(
                    importedSms = importedSms,
                    importedMms = importedMms,
                    skippedDuplicates = skippedDuplicates,
                ),
            resources = resources,
        )
}

private fun validatePassphraseSaveRequest(
    isAuthorized: Boolean,
    passphraseSize: Int,
    resources: Resources?,
): String? =
    when {
        !isAuthorized ->
            resources.resolveString(
                R.string.backup_auth_required_passphrase_error,
                BackupSettingsViewModel.AUTH_REQUIRED_PASSPHRASE_ERROR,
            )
        passphraseSize < BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH ->
            resources.resolveString(
                R.string.backup_passphrase_error_short,
                "Passphrase must be at least ${BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH} characters",
                BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH,
            )
        else -> null
    }

@Suppress("TooGenericExceptionCaught")
private suspend fun persistBackupPassphrase(
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
    passphrase: CharArray,
    resources: Resources?,
): String? =
    try {
        withContext(ioDispatcher) { configRepository.updatePassphraseChars(passphrase) }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        sanitizeBackupErrorMessage(
            e.message,
            resources.resolveString(
                R.string.backup_passphrase_save_error,
                "Could not save backup passphrase. Please try again.",
            ),
        )
    } finally {
        SecretMemory.zeroize(passphrase)
    }

private fun BackupSettingsUiState.applyPassphraseDialogToggle(
    show: Boolean,
    isAuthorized: Boolean,
    resources: Resources?,
): BackupSettingsUiState =
    when {
        !show -> copy(showPassphraseDialog = false, passphraseError = null)
        !isAuthorized -> {
            val authError =
                resources.resolveString(
                    R.string.backup_auth_required_passphrase_error,
                    BackupSettingsViewModel.AUTH_REQUIRED_PASSPHRASE_ERROR,
                )
            copy(
                showPassphraseDialog = false,
                passphraseError = authError,
                statusMessage = authError,
                statusKind = BackupStatusKind.ERROR,
            )
        }
        else -> copy(showPassphraseDialog = true, passphraseError = null)
    }

private fun BackupSettingsUiState.applyPassphraseValidationError(
    error: String,
    isAuthError: Boolean,
): BackupSettingsUiState =
    copy(
        passphraseError = error,
        statusMessage = if (isAuthError) error else statusMessage,
        statusKind = if (isAuthError) BackupStatusKind.ERROR else statusKind,
    )

private fun BackupSettingsUiState.applyPassphraseSaved(resources: Resources?): BackupSettingsUiState =
    copy(
        showPassphraseDialog = false,
        passphraseError = null,
        statusMessage =
            resources.resolveString(
                R.string.backup_passphrase_updated_status,
                "Backup passphrase updated for future encrypted archives",
            ),
        statusKind = BackupStatusKind.SUCCESS,
        failedOperation = null,
    )

private fun BackupSettingsUiState.clearSensitiveDialogs(
    preservePendingPlaintextExport: Boolean = false,
    preserveArchiveViewer: Boolean = false,
): BackupSettingsUiState =
    copy(
        showRecoveryKeyDialog = false,
        printableRecoveryKey = "",
        showPassphraseDialog = false,
        passphraseError = null,
        showCredentialVerifyDialog = false,
        credentialVerifyInitialMode = RestoreUnlockMode.PASSPHRASE,
        isVerifyingCredential = false,
        credentialVerifyError = null,
        credentialVerifyStatus = CredentialVerificationStatus.IDLE,
        showPlaintextExportDialog = if (preservePendingPlaintextExport) showPlaintextExportDialog else false,
        plaintextExportPreviewCount = if (preservePendingPlaintextExport) plaintextExportPreviewCount else null,
        isCountingPlaintextExportMatches = if (preservePendingPlaintextExport) isCountingPlaintextExportMatches else false,
        showDeleteAllDriveDialog = false,
        pendingRestoreConfirmation = null,
        pendingRestorePreview = null,
        archiveViewer = if (preserveArchiveViewer) archiveViewer else null,
    )

private fun BackupSettingsUiState.applySavedDeviceKeyAuthError(message: String): BackupSettingsUiState =
    copy(
        pendingRestoreUnlock = pendingRestoreUnlock?.copy(errorMessage = message),
        statusMessage = message,
        statusKind = BackupStatusKind.ERROR,
    )

private fun sanitizeRestoreSelectionForVaultLock(
    preview: RestoreArchivePreview,
    selection: RestoreContentSelection,
): RestoreContentSelection {
    val protectedKeys =
        preview.conversations
            .asSequence()
            .filter { it.isProtected }
            .map { it.conversationKey }
            .toSet()
    val hadSelectedConversations = selection.selectedConversationKeys.isNotEmpty()
    val remainingKeys =
        if (protectedKeys.isEmpty()) {
            selection.selectedConversationKeys
        } else {
            selection.selectedConversationKeys - protectedKeys
        }
    val emptiedConversationFilter = hadSelectedConversations && remainingKeys.isEmpty()
    return selection.copy(
        includeSms = if (emptiedConversationFilter) false else selection.includeSms,
        includeMmsAttachments = if (emptiedConversationFilter) false else selection.includeMmsAttachments,
        selectedConversationKeys = remainingKeys,
        includeProtectedVault = false,
    )
}

private data class PlaintextPreviewCriteria(
    val format: PlaintextExportFormat,
    val includeVaultAndTrash: Boolean,
    val dateRange: ExportDateRangeFilter,
)

private data class PlaintextPreviewCountCache(
    val format: PlaintextExportFormat,
    val effectiveIncludeVault: Boolean,
    val normalizedBounds: Pair<Long?, Long?>,
    val includedThreadIds: Set<Long>,
    val count: Int,
)
