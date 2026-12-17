package com.mysmsapp.privatesms.feature.backup.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentTextButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSwitch
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SelectableRadioRow
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.findHostActivity
import com.mysmsapp.privatesms.core.security.rememberVaultAuthOrchestrator
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import java.util.Locale

private enum class PendingBackupAuthAction(
    val promptTitle: String,
    val promptSubtitle: String,
    val actionDescription: String,
) {
    VIEW_RECOVERY_KEY(
        promptTitle = "View recovery key",
        promptSubtitle = "Authenticate to view your 256-bit backup recovery key",
        actionDescription = "view the recovery key",
    ),
    CHANGE_PASSPHRASE(
        promptTitle = "Change backup passphrase",
        promptSubtitle = "Authenticate to set or change your encrypted backup passphrase",
        actionDescription = "change the backup passphrase",
    ),
    UNLOCK_WITH_SAVED_KEY(
        promptTitle = "Restore with saved key",
        promptSubtitle = "Authenticate to unlock this archive with your saved device backup key",
        actionDescription = "unlock with the saved backup key",
    ),
}

@Suppress("CyclomaticComplexMethod")
@Composable
fun BackupSettingsRoute(
    viewModel: BackupSettingsViewModel,
    onNavigateBack: () -> Unit = {},
    authSessionManager: VaultAuthSessionManager = remember { VaultAuthSessionManager() },
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
    hasExistingProtectedVaultItems: Boolean = false,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context: Context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val authOrchestrator =
        rememberVaultAuthOrchestrator(
            authSessionManager = authSessionManager,
            biometricAuthenticator = biometricAuthenticator,
        )

    var pendingAuthAction by remember { mutableStateOf<PendingBackupAuthAction?>(null) }
    var showRecoveryPinSheet by remember { mutableStateOf(false) }
    var isCreatingPinForRecovery by remember { mutableStateOf(false) }
    var offerPinSetupInBanner by remember { mutableStateOf(false) }
    var recoveryAuthError by remember { mutableStateOf<String?>(null) }
    val isAuthStateHydrated by authSessionManager.isAuthStateHydrated.collectAsStateWithLifecycle()
    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val hasPinStorageReadError by authSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val isBiometricAvailable = authOrchestrator.isBiometricAvailable(allowDeviceCredentialFallback = true)
    val canBootstrapInitialPin =
        isAuthStateHydrated &&
            !isAppLockEnabled &&
            !isPinConfigured &&
            !hasPinStorageReadError &&
            authSessionManager.canBootstrapInitialPin(hasExistingProtectedVaultItems)

    // Clear any pending auth action, displayed recovery key, or passphrase dialog immediately
    // when backgrounding or leaving the screen, and check for completed or cancelled OAuth on resume.
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> {
                        pendingAuthAction = null
                        showRecoveryPinSheet = false
                        isCreatingPinForRecovery = false
                        offerPinSetupInBanner = false
                        recoveryAuthError = null
                        viewModel.onRevokeBackupAuthState()
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        viewModel.onBackupSettingsResumed()
                    }
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onRevokeBackupAuthState()
        }
    }

    fun completeAuthenticatedAction(action: PendingBackupAuthAction) {
        pendingAuthAction = null
        showRecoveryPinSheet = false
        isCreatingPinForRecovery = false
        offerPinSetupInBanner = false
        recoveryAuthError = null
        when (action) {
            PendingBackupAuthAction.VIEW_RECOVERY_KEY -> viewModel.onRecoveryKeyAuthenticated()
            PendingBackupAuthAction.CHANGE_PASSPHRASE -> viewModel.onPassphraseChangeAuthenticated()
            PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY -> viewModel.onSavedDeviceKeyRestoreAuthenticated()
        }
    }

    fun reportAuthUnavailableWithoutPin(
        action: PendingBackupAuthAction,
        message: String,
    ) {
        offerPinSetupInBanner = canBootstrapInitialPin
        recoveryAuthError = message
        if (!canBootstrapInitialPin) {
            pendingAuthAction = null
        }
        if (action == PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY) {
            viewModel.onSavedDeviceKeyAuthRejected(message)
        }
    }

    fun launchBackupAuth(action: PendingBackupAuthAction) {
        pendingAuthAction = action
        authOrchestrator.authenticateWithBiometrics(
            request =
                VaultBiometricPromptRequest(
                    title = action.promptTitle,
                    subtitle = action.promptSubtitle,
                    negativeButtonText = "Use Vault PIN",
                    allowDeviceCredentialFallback = true,
                ),
            onActivityUnavailable = {
                if (isPinConfigured) {
                    isCreatingPinForRecovery = false
                    offerPinSetupInBanner = false
                    recoveryAuthError = "Biometrics unavailable on this device. Use your Vault PIN."
                    showRecoveryPinSheet = true
                } else {
                    val message =
                        if (canBootstrapInitialPin) {
                            "Biometric or device screen lock is unavailable. Set up a Vault PIN to ${action.actionDescription}."
                        } else {
                            "Biometric or device credential verification is required to ${action.actionDescription}."
                        }
                    reportAuthUnavailableWithoutPin(action, message)
                }
            },
            onResult = { result ->
                if (pendingAuthAction != action) return@authenticateWithBiometrics
                when (result) {
                    VaultBiometricAuthResult.Succeeded -> {
                        authSessionManager.recordBiometricVerificationForAction()
                        completeAuthenticatedAction(action)
                    }

                    VaultBiometricAuthResult.Unavailable -> {
                        if (isPinConfigured) {
                            isCreatingPinForRecovery = false
                            offerPinSetupInBanner = false
                            recoveryAuthError = "Biometrics unavailable. Enter your Vault PIN to continue."
                            showRecoveryPinSheet = true
                        } else {
                            val message =
                                if (canBootstrapInitialPin) {
                                    "Biometric or device lock verification is unavailable. " +
                                        "Set up a Vault PIN to ${action.actionDescription}."
                                } else {
                                    "Biometric or device lock verification is unavailable."
                                }
                            reportAuthUnavailableWithoutPin(action, message)
                        }
                    }

                    VaultBiometricAuthResult.Cancelled -> {
                        offerPinSetupInBanner = false
                        if (isPinConfigured) {
                            isCreatingPinForRecovery = false
                            recoveryAuthError = "Biometric verification cancelled. Enter your Vault PIN to continue."
                            showRecoveryPinSheet = true
                        } else {
                            pendingAuthAction = null
                            val message = "Biometric verification cancelled. Verify your identity to ${action.actionDescription}."
                            recoveryAuthError = message
                            if (action == PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY) {
                                viewModel.onSavedDeviceKeyAuthRejected(message)
                            }
                        }
                    }

                    is VaultBiometricAuthResult.Failed -> {
                        offerPinSetupInBanner = false
                        if (isPinConfigured) {
                            isCreatingPinForRecovery = false
                            recoveryAuthError = "Biometric verification failed. Enter your Vault PIN to continue."
                            showRecoveryPinSheet = true
                        } else {
                            pendingAuthAction = null
                            val message = "Biometric verification failed. Verify your identity to ${action.actionDescription}."
                            recoveryAuthError = message
                            if (action == PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY) {
                                viewModel.onSavedDeviceKeyAuthRejected(message)
                            }
                        }
                    }
                }
            },
        )
    }

    val openDocumentTreeLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { selectedTreeUri: Uri? ->
            if (selectedTreeUri != null) {
                val persistedConfig =
                    SafBackupFolderManager.persistSelectedTreeUri(
                        contentResolver = context.contentResolver,
                        treeUri = selectedTreeUri,
                    )
                viewModel.onSafFolderPersisted(persistedConfig)
            }
        }

    val openRestoreFolderLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { selectedTreeUri: Uri? ->
            if (selectedTreeUri != null) {
                viewModel.onRestoreFromSafFolderSelected(selectedTreeUri.toString())
            }
        }

    val openBackupDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { selectedFileUri: Uri? ->
            if (selectedFileUri != null) {
                var displayName: String? = null
                var sizeBytes: Long? = null
                runCatching {
                    context.contentResolver
                        .query(
                            selectedFileUri,
                            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                            null,
                            null,
                            null,
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                                    displayName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }
                                }
                                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                    sizeBytes = cursor.getLong(sizeIdx).takeIf { it >= 0L }
                                }
                            }
                        }
                }
                if (displayName == null) {
                    displayName =
                        selectedFileUri.lastPathSegment
                            ?.substringAfterLast('/')
                            ?.substringAfterLast(':')
                            ?.takeIf { it.isNotBlank() }
                }
                viewModel.onRestoreArchiveUriSelected(
                    uriString = selectedFileUri.toString(),
                    displayName = displayName,
                    sizeBytes = sizeBytes,
                )
            }
        }

    LaunchedEffect(viewModel) {
        DriveOAuthRedirectBridge.redirectUris.collect { redirectUri ->
            viewModel.onDriveOAuthRedirectUri(redirectUri)
        }
    }

    val pendingOAuthUrl = state.pendingDriveOAuthUrl
    LaunchedEffect(pendingOAuthUrl) {
        if (pendingOAuthUrl != null) {
            viewModel.onDriveOAuthBrowserLaunched()
            val intent =
                Intent(Intent.ACTION_VIEW, Uri.parse(pendingOAuthUrl)).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    if (context.findHostActivity() == null) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                viewModel.onDriveOAuthBrowserLaunchFailed(
                    "No web browser found to complete Google Drive sign-in",
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BackupSettingsScreen(
            state = state,
            onNavigateBack = onNavigateBack,
            onBackUpNow = viewModel::onTriggerBackupNow,
            onChangeSafFolder = {
                val initialUri = state.safFolder?.treeUri?.let(Uri::parse)
                openDocumentTreeLauncher.launch(initialUri)
            },
            onToggleDriveSync = viewModel::onToggleDriveSync,
            onSelectDriveScope = viewModel::onRequestDriveScopeMode,
            onConfirmAppDataKeystoreWarning = viewModel::onConfirmAppDataKeystoreLockIn,
            onDismissAppDataKeystoreWarning = viewModel::onDismissAppDataKeystoreWarning,
            onReconnectDriveOAuth = viewModel::onReconnectDriveOAuth,
            onDismissCredentialRecoveryNotice = viewModel::onDismissCredentialRecoveryNotice,
            onClickSchedule = { viewModel.onOpenScheduleDialog(true) },
            onDismissScheduleDialog = { viewModel.onOpenScheduleDialog(false) },
            onUpdateSchedule = viewModel::onUpdateSchedule,
            onToggleWifiOnlyForDriveMirror = viewModel::onToggleWifiOnlyForDriveMirror,
            onClickRetention = { viewModel.onOpenRetentionDialog(true) },
            onDismissRetentionDialog = { viewModel.onOpenRetentionDialog(false) },
            onUpdateRetention = viewModel::onUpdateRetention,
            onClickSetPassphrase = { launchBackupAuth(PendingBackupAuthAction.CHANGE_PASSPHRASE) },
            onDismissPassphraseDialog = { viewModel.onOpenPassphraseDialog(false) },
            onSavePassphrase = viewModel::onSaveBackupPassphrase,
            onClickRecoveryKey = { launchBackupAuth(PendingBackupAuthAction.VIEW_RECOVERY_KEY) },
            onDismissRecoveryKeyDialog = viewModel::onDismissRecoveryKeyDialog,
            recoveryAuthError = if (showRecoveryPinSheet) null else recoveryAuthError,
            onSetupVaultPinForRecovery =
                if (offerPinSetupInBanner && canBootstrapInitialPin) {
                    {
                        isCreatingPinForRecovery = true
                        offerPinSetupInBanner = false
                        recoveryAuthError = null
                        showRecoveryPinSheet = true
                    }
                } else {
                    null
                },
            onClickRestoreFile = {
                openBackupDocumentLauncher.launch(arrayOf("application/octet-stream", "*/*"))
            },
            onClickRestoreFolder = {
                val initialUri = state.safFolder?.treeUri?.let(Uri::parse)
                openRestoreFolderLauncher.launch(initialUri)
            },
            onClickRestoreDrive = viewModel::onOpenDriveRestorePicker,
            onDismissDriveRestorePicker = viewModel::onDismissDriveRestorePicker,
            onSelectDriveArchive = viewModel::onDriveArchiveSelected,
            onRetryDriveRestorePicker = viewModel::onOpenDriveRestorePicker,
            onUnlockAndRestore = viewModel::onUnlockAndRestore,
            onUnlockWithSavedDeviceKey = { launchBackupAuth(PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY) },
            onDismissRestoreUnlock = {
                if (pendingAuthAction == PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY) {
                    pendingAuthAction = null
                }
                viewModel.onDismissRestoreUnlockDialog()
            },
            onConfirmRestoreConflict = viewModel::onResolveRestoreConflict,
            onCancelRestoreConflict = viewModel::onCancelPendingRestore,
        )

        if (showRecoveryPinSheet) {
            FlagSecureScreenEffect(enabled = true)
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }.testTag("recovery_key_pin_gate_overlay"),
                contentAlignment = Alignment.BottomCenter,
            ) {
                SharedVaultPinSheet(
                    isPinConfigured = !isCreatingPinForRecovery,
                    remainingThrottleSeconds = if (isCreatingPinForRecovery) 0L else authOrchestrator.remainingThrottleSeconds,
                    errorMessage = recoveryAuthError,
                    isBusy = authOrchestrator.isBusy,
                    isBiometricAvailable = isBiometricAvailable,
                    onClose = {
                        pendingAuthAction = null
                        showRecoveryPinSheet = false
                        isCreatingPinForRecovery = false
                        recoveryAuthError = null
                    },
                    onRequestBiometricUnlock = {
                        pendingAuthAction?.let(::launchBackupAuth)
                    },
                    onRequestDeviceLockRecovery = {
                        pendingAuthAction?.let(::launchBackupAuth)
                    },
                    onSubmitPinForUnlock = { pin ->
                        val targetAction = pendingAuthAction
                        authOrchestrator.submitPin(
                            pin = pin,
                            verify = authSessionManager::verifyPinForAction,
                            onSuccess = {
                                if (targetAction != null && pendingAuthAction == targetAction) {
                                    completeAuthenticatedAction(targetAction)
                                } else {
                                    showRecoveryPinSheet = false
                                    recoveryAuthError = null
                                }
                            },
                            onFailure = {
                                recoveryAuthError = "Incorrect Vault PIN. Try again."
                            },
                        )
                    },
                    onConfigureNewPin = { pin ->
                        val targetAction = pendingAuthAction
                        authOrchestrator.configurePin(
                            pin = pin,
                            hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                            canConfigure = isCreatingPinForRecovery,
                            onSuccess = {
                                authSessionManager.lockVaultSession()
                                if (targetAction != null && pendingAuthAction == targetAction) {
                                    completeAuthenticatedAction(targetAction)
                                } else {
                                    showRecoveryPinSheet = false
                                    isCreatingPinForRecovery = false
                                    offerPinSetupInBanner = false
                                    recoveryAuthError = null
                                }
                            },
                            onFailure = {
                                recoveryAuthError =
                                    "Verify with biometrics or device lock before setting a Vault PIN."
                            },
                        )
                    },
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

@Suppress("CyclomaticComplexMethod")
@Composable
fun BackupSettingsScreen(
    state: BackupSettingsUiState,
    onNavigateBack: () -> Unit = {},
    onBackUpNow: () -> Unit = {},
    onChangeSafFolder: () -> Unit = {},
    onToggleDriveSync: (Boolean) -> Unit = {},
    onSelectDriveScope: (DriveSyncScopeMode) -> Unit = {},
    onConfirmAppDataKeystoreWarning: () -> Unit = {},
    onDismissAppDataKeystoreWarning: () -> Unit = {},
    onReconnectDriveOAuth: () -> Unit = {},
    onDismissCredentialRecoveryNotice: () -> Unit = {},
    onClickSchedule: () -> Unit = {},
    onDismissScheduleDialog: () -> Unit = {},
    onUpdateSchedule: (ScheduleFrequency, Boolean) -> Unit = { _, _ -> },
    onToggleWifiOnlyForDriveMirror: (Boolean) -> Unit = {},
    onClickRetention: () -> Unit = {},
    onDismissRetentionDialog: () -> Unit = {},
    onUpdateRetention: (Int) -> Unit = {},
    onClickSetPassphrase: () -> Unit = {},
    onDismissPassphraseDialog: () -> Unit = {},
    onSavePassphrase: (CharArray) -> Unit = {},
    onClickRecoveryKey: () -> Unit = {},
    onDismissRecoveryKeyDialog: () -> Unit = {},
    recoveryAuthError: String? = null,
    onSetupVaultPinForRecovery: (() -> Unit)? = null,
    onClickRestoreFile: () -> Unit = {},
    onClickRestoreFolder: () -> Unit = {},
    onClickRestoreDrive: () -> Unit = {},
    onDismissDriveRestorePicker: () -> Unit = {},
    onSelectDriveArchive: (DriveRemoteArchive) -> Unit = {},
    onRetryDriveRestorePicker: () -> Unit = {},
    onUnlockAndRestore: (BackupUnlockCredential) -> Unit = {},
    onUnlockWithSavedDeviceKey: () -> Unit = {},
    onDismissRestoreUnlock: () -> Unit = {},
    onConfirmRestoreConflict: (Boolean) -> Unit = {},
    onCancelRestoreConflict: () -> Unit = {},
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                BackupTopBar(onNavigateBack = onNavigateBack)
            },
        ) { innerPadding ->
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val recoveryNotice = state.credentialRecoveryNotice
                if (recoveryNotice != null) {
                    CredentialRecoveryNoticeBanner(
                        message = recoveryNotice,
                        onViewRecoveryKey = onClickRecoveryKey,
                        onDismiss = onDismissCredentialRecoveryNotice,
                    )
                }

                if (!recoveryAuthError.isNullOrBlank()) {
                    RecoveryAuthErrorBanner(
                        recoveryAuthError = recoveryAuthError,
                        onSetupVaultPinForRecovery = onSetupVaultPinForRecovery,
                    )
                }

                if (state.statusMessage != null) {
                    val isErrorStatus = isBackupStatusErrorMessage(state.statusMessage, state)
                    AccessibleStatusBanner(
                        message = state.statusMessage,
                        severity =
                            if (isErrorStatus) {
                                AccessibleStatusBannerSeverity.Warning
                            } else {
                                AccessibleStatusBannerSeverity.Info
                            },
                        leadingIcon = if (isErrorStatus) Icons.Filled.Warning else null,
                        modifier =
                            Modifier
                                .padding(horizontal = 4.dp)
                                .testTag("status_feedback_text"),
                    )
                }

                PrimarySafBackupCard(
                    state = state,
                    onBackUpNow = onBackUpNow,
                    onChangeSafFolder = onChangeSafFolder,
                )

                if (state.isDriveSupportedInFlavor) {
                    OptionalDriveSyncCard(
                        state = state,
                        onToggleDriveSync = onToggleDriveSync,
                        onSelectDriveScope = onSelectDriveScope,
                        onReconnectDriveOAuth = onReconnectDriveOAuth,
                    )
                }

                ScheduleAndEncryptionSection(
                    state = state,
                    onClickSchedule = onClickSchedule,
                    onClickRetention = onClickRetention,
                    onClickSetPassphrase = onClickSetPassphrase,
                    onClickRecoveryKey = onClickRecoveryKey,
                    onClickRestoreFile = onClickRestoreFile,
                    onClickRestoreFolder = onClickRestoreFolder,
                    onClickRestoreDrive = onClickRestoreDrive,
                )

                val restoreSummary = state.lastRestoreSummary
                if (restoreSummary != null) {
                    RestoreSummaryCard(summary = restoreSummary)
                }
            }
        }

        if (state.showDriveRestorePickerSheet && state.isDriveSupportedInFlavor) {
            DriveRestorePickerBottomSheet(
                archives = state.driveRemoteArchives,
                isLoading = state.isLoadingDriveArchives,
                errorMessage = state.driveArchivePickerError,
                onDismiss = onDismissDriveRestorePicker,
                onContinueWithArchive = onSelectDriveArchive,
                onRetry = onRetryDriveRestorePicker,
                onRestoreLocalInstead = {
                    onDismissDriveRestorePicker()
                    onClickRestoreFile()
                },
            )
        }

        val pendingUnlock = state.pendingRestoreUnlock
        if (pendingUnlock != null) {
            RestoreUnlockBottomSheet(
                pendingUnlock = pendingUnlock,
                isRestoring = state.isRestoring,
                onDismiss = onDismissRestoreUnlock,
                onConfirmUnlock = onUnlockAndRestore,
                onUseSavedDeviceKey = onUnlockWithSavedDeviceKey,
            )
        }
    }

    if (state.showAppDataKeystoreWarningDialog) {
        AlertDialog(
            onDismissRequest = onDismissAppDataKeystoreWarning,
            icon = {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            },
            title = {
                Text("Signing-key lock-in warning")
            },
            text = {
                Text(
                    "Hidden appDataFolder binds your cloud backups to this exact APK signing key (SHA-1) " +
                        "and Google Cloud OAuth client. If you rebuild the sideloaded APK with a new keystore " +
                        "or lose access to your Cloud project, hidden backups become inaccessible and cannot " +
                        "be downloaded in a browser.\n\n" +
                        "Visible Drive folder (drive.file) keeps encrypted .psmsbak archives downloadable in any browser.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmAppDataKeystoreWarning,
                    modifier = Modifier.testTag("confirm_appdata_lockin_btn"),
                ) {
                    Text("Use appDataFolder anyway")
                }
            },
            dismissButton = {
                PrivateSmsPrimaryButton(
                    onClick = onDismissAppDataKeystoreWarning,
                    modifier = Modifier.testTag("keep_visible_drive_file_btn"),
                ) {
                    Text("Keep visible drive.file")
                }
            },
        )
    }

    if (state.showPassphraseDialog) {
        SetBackupPassphraseDialog(
            errorMessage = state.passphraseError,
            onDismiss = onDismissPassphraseDialog,
            onSave = onSavePassphrase,
        )
    }

    if (state.showRecoveryKeyDialog && state.printableRecoveryKey.isNotEmpty()) {
        FlagSecureScreenEffect(enabled = true)
        AlertDialog(
            onDismissRequest = onDismissRecoveryKeyDialog,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Printable recovery key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Write down or print this 256-bit recovery key and store it separately from your backups. " +
                            "Either your passphrase or this key can decrypt .psmsbak archives on a new phone.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = state.printableRecoveryKey,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                                    .testTag("recovery_key_value"),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissRecoveryKeyDialog) {
                    Text("Done")
                }
            },
        )
    }

    if (state.showScheduleDialog) {
        AlertDialog(
            onDismissRequest = onDismissScheduleDialog,
            title = { Text("Backup schedule") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        ScheduleFrequency.entries.forEach { freq ->
                            val isSelected = state.scheduleConfig.frequency == freq
                            TextButton(
                                onClick = {
                                    onUpdateSchedule(freq, state.scheduleConfig.wifiOnlyForDriveMirror)
                                },
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .testTag("schedule_freq_${freq.name.lowercase(Locale.US)}"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = freq.label,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (state.isDriveSupportedInFlavor) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = "Wi-Fi only for Drive mirror",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Defer cloud mirroring on metered mobile data",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            PrivateSmsSwitch(
                                checked = state.scheduleConfig.wifiOnlyForDriveMirror,
                                onCheckedChange = onToggleWifiOnlyForDriveMirror,
                                modifier = Modifier.testTag("schedule_wifi_only_switch"),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissScheduleDialog) {
                    Text("Close")
                }
            },
        )
    }

    if (state.showRetentionDialog) {
        AlertDialog(
            onDismissRequest = onDismissRetentionDialog,
            title = { Text("Archive rotation") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(5, 10, 20).forEach { count ->
                        TextButton(
                            onClick = { onUpdateRetention(count) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Keep last $count encrypted archives")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissRetentionDialog) {
                    Text("Close")
                }
            },
        )
    }

    val pendingRestore = state.pendingRestoreConfirmation
    if (pendingRestore != null) {
        AlertDialog(
            onDismissRequest = onCancelRestoreConflict,
            title = { Text("Existing messages found") },
            text = {
                Text(
                    "${pendingRestore.conflictingMessageCount} of ${pendingRestore.totalArchiveMessages} " +
                        "messages in this verified .psmsbak archive differ from existing messages on this phone. " +
                        "Existing SMS messages are never overwritten unless you confirm.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onConfirmRestoreConflict(true) },
                    modifier = Modifier.testTag("confirm_overwrite_restore_btn"),
                ) {
                    Text("Overwrite conflicts")
                }
            },
            dismissButton = {
                PrivateSmsPrimaryButton(
                    onClick = { onConfirmRestoreConflict(false) },
                    modifier = Modifier.testTag("merge_keep_existing_btn"),
                ) {
                    Text("Merge & keep existing")
                }
            },
        )
    }
}

@Composable
private fun BackupTopBar(onNavigateBack: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        ScreenTopBar(
            title = "Backup & restore",
            titleStyle = MaterialTheme.typography.titleLarge,
            titleColor = MaterialTheme.colorScheme.onSurface,
            onNavigateBack = onNavigateBack,
            backContentDescription = "Back",
            leadingSpacing = 4.dp,
            subtitleContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "AES-256-GCM Encrypted",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            },
            modifier =
                Modifier
                    .statusBarsPadding()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun PrimarySafBackupCard(
    state: BackupSettingsUiState,
    onBackUpNow: () -> Unit,
    onChangeSafFolder: () -> Unit,
) {
    val saf = state.safFolder
    val isSafActive = saf != null && saf.hasPersistedReadWritePermission

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("primary_saf_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = "Primary Backup Folder · SAF",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            // Status Pill Badge
            if (isSafActive) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = CircleShape,
                    modifier = Modifier.testTag("saf_active_badge"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Active · No Google Auth Needed",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            } else {
                Surface(
                    color =
                        if (saf == null) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
                    shape = CircleShape,
                    modifier = Modifier.testTag("saf_inactive_badge"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint =
                                if (saf == null) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onErrorContainer
                                },
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text =
                                if (saf == null) {
                                    "Not configured · No Google Auth Needed"
                                } else {
                                    "Permission lost · Re-select SAF folder"
                                },
                            style = MaterialTheme.typography.labelMedium,
                            color =
                                if (saf == null) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onErrorContainer
                                },
                        )
                    }
                }
            }

            // Folder Path Box
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = saf?.formattedFolderLabel ?: "No folder selected",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("saf_folder_path_text"),
                    )
                }
            }

            Text(
                text = state.lastVerifiedLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("saf_metadata_text"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsPrimaryButton(
                    onClick = onBackUpNow,
                    enabled = isSafActive && !state.isBackingUp,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("backup_now_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Backup,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (state.isBackingUp) "Backing up..." else "Back up now",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                OutlinedButton(
                    onClick = onChangeSafFolder,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("change_saf_folder_btn"),
                ) {
                    Text(
                        text = if (saf == null) "Choose folder" else "Change folder",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun OptionalDriveSyncCard(
    state: BackupSettingsUiState,
    onToggleDriveSync: (Boolean) -> Unit,
    onSelectDriveScope: (DriveSyncScopeMode) -> Unit,
    onReconnectDriveOAuth: () -> Unit,
) {
    val driveEnabled = state.driveStatus.enabled && state.isDriveSupportedInFlavor

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("optional_drive_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    SectionHeader(
                        title = "Optional Google Drive Sync",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            if (state.isDriveSupportedInFlavor) {
                                "Encrypted mirror of local archives"
                            } else {
                                "Disabled in offline flavor (no INTERNET permission)"
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                PrivateSmsSwitch(
                    checked = driveEnabled,
                    onCheckedChange = onToggleDriveSync,
                    enabled = state.isDriveSupportedInFlavor,
                    thumbContent =
                        if (driveEnabled) {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = LocalPrivateSmsExtendedColors.current.primaryAction.container,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        } else {
                            null
                        },
                    modifier = Modifier.testTag("drive_sync_switch"),
                )
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .alpha(if (driveEnabled) 1f else 0.55f)
                        .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                DriveSyncScopeMode.entries.forEach { mode ->
                    val selected = state.driveStatus.scopeMode == mode
                    DriveScopeRadioRow(
                        mode = mode,
                        selected = selected,
                        enabled = driveEnabled,
                        onClick = { onSelectDriveScope(mode) },
                    )
                }
            }

            val alert = state.driveBannerAlert
            if (alert != null) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("drive_oauth_warning_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier =
                                    Modifier
                                        .padding(top = 2.dp)
                                        .size(20.dp),
                            )
                            Text(
                                text = alert.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }

                        TextButton(
                            onClick = onReconnectDriveOAuth,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("drive_reconnect_btn"),
                        ) {
                            Text(
                                text = alert.actionLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DriveScopeRadioRow(
    mode: DriveSyncScopeMode,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val rowTag =
        when (mode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> "radio_drive_file_visible"
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> "radio_drive_appdata_hidden"
        }
    SelectableRadioRow(
        title = mode.title,
        subtitle = mode.subtitle,
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.testTag(rowTag),
    )
}

@Composable
private fun ScheduleAndEncryptionSection(
    state: BackupSettingsUiState,
    onClickSchedule: () -> Unit,
    onClickRetention: () -> Unit,
    onClickSetPassphrase: () -> Unit,
    onClickRecoveryKey: () -> Unit,
    onClickRestoreFile: () -> Unit,
    onClickRestoreFolder: () -> Unit = {},
    onClickRestoreDrive: () -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(
            title = "Schedule & Encryption",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                SettingsActionRow(
                    icon = Icons.Outlined.Schedule,
                    label =
                        formatBackupScheduleSummary(
                            config = state.scheduleConfig,
                            isDriveSupportedInFlavor = state.isDriveSupportedInFlavor,
                        ),
                    onClick = onClickSchedule,
                    testTag = "schedule_row",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                SettingsActionRow(
                    icon = Icons.Outlined.Inventory2,
                    label = "Keep last ${state.scheduleConfig.keepLastN} encrypted archives",
                    onClick = onClickRetention,
                    testTag = "retention_row",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                SettingsActionRow(
                    icon = Icons.Outlined.Lock,
                    label = "Set backup passphrase",
                    onClick = onClickSetPassphrase,
                    testTag = "set_passphrase_row",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                SettingsActionRow(
                    icon = Icons.Outlined.Key,
                    label = "View printable recovery key",
                    onClick = onClickRecoveryKey,
                    testTag = "recovery_key_row",
                )
            }
        }

        Button(
            onClick = onClickRestoreFile,
            enabled = !state.isRestoring,
            shape = RoundedCornerShape(12.dp),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            modifier =
                Modifier
                    .padding(top = 4.dp)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("restore_psmsbak_btn"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Restore,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (state.isRestoring) "Restoring archive..." else "Restore from .psmsbak file",
                style = MaterialTheme.typography.labelLarge,
            )
        }

        OutlinedButton(
            onClick = onClickRestoreFolder,
            enabled = !state.isRestoring,
            shape = RoundedCornerShape(12.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("restore_saf_folder_btn"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Restore from backup folder (with media)",
                style = MaterialTheme.typography.labelLarge,
            )
        }

        if (state.isDriveSupportedInFlavor) {
            OutlinedButton(
                onClick = onClickRestoreDrive,
                enabled = !state.isRestoring,
                shape = RoundedCornerShape(12.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("restore_drive_btn"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CloudDownload,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Restore from Google Drive",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        if (state.isRestoring) {
            LinearProgressIndicator(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("restore_progress_indicator"),
                color = LocalPrivateSmsExtendedColors.current.accentForeground,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }
    }
}

@Composable
private fun CredentialRecoveryNoticeBanner(
    message: String,
    onViewRecoveryKey: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("credential_recovery_notice_banner"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier =
                        Modifier
                            .padding(top = 2.dp)
                            .size(20.dp),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("recovery_notice_dismiss_btn"),
                ) {
                    Text(
                        text = "Dismiss",
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                TextButton(
                    onClick = onViewRecoveryKey,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("recovery_notice_view_key_btn"),
                ) {
                    Text(
                        text = "View recovery key",
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun RestoreUnlockBottomSheet(
    pendingUnlock: PendingRestoreUnlock,
    isRestoring: Boolean,
    onDismiss: () -> Unit,
    onConfirmUnlock: (BackupUnlockCredential) -> Unit,
    onUseSavedDeviceKey: () -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    var mode by remember(pendingUnlock.displayName) { mutableStateOf(RestoreUnlockMode.PASSPHRASE) }
    var secretInput by remember(pendingUnlock.displayName) { mutableStateOf("") }
    var showSecret by remember(pendingUnlock.displayName) { mutableStateOf(false) }
    var useSavedDeviceKey by remember(pendingUnlock.displayName) { mutableStateOf(false) }
    DisposableEffect(pendingUnlock.displayName) {
        onDispose {
            secretInput = ""
        }
    }
    val dismissAndClear = {
        secretInput = ""
        onDismiss()
    }
    BackHandler(enabled = true) {
        if (!isRestoring) {
            dismissAndClear()
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.40f))
                .clickable(
                    enabled = !isRestoring,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = dismissAndClear,
                ).testTag("restore_unlock_modal"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                RestoreUnlockArchiveHeader(pendingUnlock = pendingUnlock)
                RestoreUnlockModeToggle(
                    mode = mode,
                    enabled = !isRestoring && !useSavedDeviceKey,
                    onSelectMode = { mode = it },
                )
                RestoreUnlockCredentialInput(
                    mode = mode,
                    secretInput = secretInput,
                    showSecret = showSecret,
                    enabled = !isRestoring && !useSavedDeviceKey,
                    errorText = pendingUnlock.errorMessage,
                    onSecretChange = { secretInput = it },
                    onToggleShowSecret = { showSecret = !showSecret },
                )
                RestoreUnlockSavedKeyRow(
                    useSavedDeviceKey = useSavedDeviceKey,
                    isRestoring = isRestoring,
                    onCheckedChange = { useSavedDeviceKey = it },
                )
                if (isRestoring) {
                    LinearProgressIndicator(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("unlock_progress_indicator"),
                        color = LocalPrivateSmsExtendedColors.current.accentForeground,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }
                RestoreUnlockActionButtons(
                    isRestoring = isRestoring,
                    useSavedDeviceKey = useSavedDeviceKey,
                    secretInput = secretInput,
                    mode = mode,
                    onUseSavedDeviceKey = onUseSavedDeviceKey,
                    onConfirmUnlock = onConfirmUnlock,
                    onDismiss = dismissAndClear,
                )
            }
        }
    }
}

@Composable
private fun RestoreUnlockArchiveHeader(pendingUnlock: PendingRestoreUnlock) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(
            title = "Unlock .psmsbak archive",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = pendingUnlock.displayName,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val sizeBytes = pendingUnlock.archiveSizeBytes
                if (sizeBytes != null) {
                    Text(
                        text = "· ${formatArchiveSize(sizeBytes)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun RestoreUnlockModeToggle(
    mode: RestoreUnlockMode,
    enabled: Boolean,
    onSelectMode: (RestoreUnlockMode) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = CircleShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(3.dp)
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            UnlockModeSegmentButton(
                label = "Passphrase",
                selected = mode == RestoreUnlockMode.PASSPHRASE,
                enabled = enabled,
                onClick = { onSelectMode(RestoreUnlockMode.PASSPHRASE) },
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag("unlock_mode_passphrase"),
            )
            UnlockModeSegmentButton(
                label = "Recovery key",
                selected = mode == RestoreUnlockMode.RECOVERY_KEY,
                enabled = enabled,
                onClick = { onSelectMode(RestoreUnlockMode.RECOVERY_KEY) },
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag("unlock_mode_recovery_key"),
            )
        }
    }
}

@Composable
private fun RestoreUnlockCredentialInput(
    mode: RestoreUnlockMode,
    secretInput: String,
    showSecret: Boolean,
    enabled: Boolean,
    errorText: String?,
    onSecretChange: (String) -> Unit,
    onToggleShowSecret: () -> Unit,
) {
    val isPassphrase = mode == RestoreUnlockMode.PASSPHRASE
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = secretInput,
            onValueChange = onSecretChange,
            enabled = enabled,
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            label = {
                Text(text = if (isPassphrase) "Backup passphrase" else "Printable recovery key")
            },
            textStyle =
                if (isPassphrase) {
                    MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
                } else {
                    MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                },
            placeholder = {
                Text(
                    text = if (isPassphrase) "Enter backup passphrase" else "K7M9-P4Q2-W8X3-R5T6...",
                    fontFamily = if (isPassphrase) FontFamily.Default else FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingIcon =
                if (isPassphrase) {
                    {
                        PassphraseVisibilityToggleButton(
                            showSecret = showSecret,
                            enabled = enabled,
                            onToggle = onToggleShowSecret,
                            testTag = "unlock_visibility_toggle",
                        )
                    }
                } else {
                    null
                },
            visualTransformation =
                if (isPassphrase && !showSecret) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
            keyboardOptions =
                if (isPassphrase) {
                    KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    )
                } else {
                    KeyboardOptions(
                        autoCorrectEnabled = false,
                    )
                },
            colors =
                OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                ),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("unlock_credential_input"),
        )

        Text(
            text = "Enter the passphrase or 256-bit recovery key from the device that created this archive.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        if (errorText != null) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier =
                    Modifier
                        .padding(horizontal = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("unlock_error_text"),
            )
        }
    }
}

@Composable
private fun PassphraseVisibilityToggleButton(
    showSecret: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    testTag: String? = null,
) {
    val baseModifier = Modifier.size(48.dp)
    val buttonModifier = if (testTag != null) baseModifier.testTag(testTag) else baseModifier
    IconButton(
        onClick = onToggle,
        enabled = enabled,
        modifier = buttonModifier,
    ) {
        Icon(
            imageVector = if (showSecret) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
            contentDescription = if (showSecret) "Hide passphrase" else "Show passphrase",
        )
    }
}

@Composable
private fun RestoreUnlockSavedKeyRow(
    useSavedDeviceKey: Boolean,
    isRestoring: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = !isRestoring) {
                    onCheckedChange(!useSavedDeviceKey)
                },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(
            checked = useSavedDeviceKey,
            onCheckedChange = onCheckedChange,
            enabled = !isRestoring,
            colors =
                CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.primaryContainer,
                    checkmarkColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            modifier = Modifier.testTag("unlock_use_device_key_checkbox"),
        )
        Text(
            text = "Use this device's saved backup key",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun RestoreUnlockActionButtons(
    isRestoring: Boolean,
    useSavedDeviceKey: Boolean,
    secretInput: String,
    mode: RestoreUnlockMode,
    onUseSavedDeviceKey: () -> Unit,
    onConfirmUnlock: (BackupUnlockCredential) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Button(
            onClick = {
                if (useSavedDeviceKey) {
                    onUseSavedDeviceKey()
                } else {
                    val credential =
                        when (mode) {
                            RestoreUnlockMode.PASSPHRASE ->
                                BackupUnlockCredential.Passphrase(secretInput.toCharArray())
                            RestoreUnlockMode.RECOVERY_KEY ->
                                BackupUnlockCredential.RecoveryKey(secretInput.trim())
                        }
                    onConfirmUnlock(credential)
                }
            },
            enabled = (useSavedDeviceKey || secretInput.isNotBlank()) && !isRestoring,
            shape = CircleShape,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("unlock_confirm_btn"),
        ) {
            Text(
                text = if (isRestoring) "Decrypting..." else "Decrypt & restore",
                style = MaterialTheme.typography.labelLarge,
            )
        }

        OutlinedButton(
            onClick = onDismiss,
            enabled = !isRestoring,
            shape = CircleShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            colors =
                ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("unlock_cancel_btn"),
        ) {
            Text(
                text = "Cancel",
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

private fun evaluatePassphraseStrengthLabel(passphrase: String): String =
    when {
        passphrase.isEmpty() -> "Minimum ${BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH} characters"
        passphrase.length < BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH ->
            "Strength: Too short (min ${BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH} chars)"
        passphrase.length < 12 -> "Strength: Fair"
        passphrase.any { it.isDigit() } && passphrase.any { !it.isLetterOrDigit() } ->
            "Strength: Strong"
        else -> "Strength: Good"
    }

private fun validateNewPassphrase(
    passphrase: String,
    confirmPassphrase: String,
): String? =
    when {
        passphrase.length < BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH ->
            "Passphrase must be at least ${BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH} characters"
        passphrase != confirmPassphrase -> "Passphrases do not match"
        else -> null
    }

@Composable
private fun SetBackupPassphraseDialog(
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (CharArray) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    var newPassphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    val strengthLabel = remember(newPassphrase) { evaluatePassphraseStrengthLabel(newPassphrase) }
    val passwordTransformation =
        if (showPassphrase) {
            VisualTransformation.None
        } else {
            PasswordVisualTransformation()
        }
    val clearAndDismiss = {
        newPassphrase = ""
        confirmPassphrase = ""
        onDismiss()
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.40f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = clearAndDismiss,
                ).padding(horizontal = 24.dp)
                .testTag("set_passphrase_dialog"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(28.dp),
            shadowElevation = 12.dp,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Set backup passphrase",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )

                Text(
                    text = "This passphrase encrypts future .psmsbak archives alongside your 256-bit recovery key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = newPassphrase,
                    onValueChange = {
                        newPassphrase = it
                        localError = null
                    },
                    singleLine = true,
                    label = { Text("New passphrase") },
                    visualTransformation = passwordTransformation,
                    trailingIcon = {
                        PassphraseVisibilityToggleButton(
                            showSecret = showPassphrase,
                            enabled = true,
                            onToggle = { showPassphrase = !showPassphrase },
                        )
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("new_passphrase_input"),
                )

                OutlinedTextField(
                    value = confirmPassphrase,
                    onValueChange = {
                        confirmPassphrase = it
                        localError = null
                    },
                    singleLine = true,
                    label = { Text("Confirm passphrase") },
                    visualTransformation = passwordTransformation,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("confirm_passphrase_input"),
                )

                Text(
                    text = strengthLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("passphrase_strength_label"),
                )

                val displayError = localError ?: errorMessage
                if (displayError != null) {
                    Text(
                        text = displayError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("passphrase_error_text"),
                    )
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PrivateSmsAccentTextButton(
                        onClick = clearAndDismiss,
                        modifier = Modifier.testTag("cancel_passphrase_btn"),
                    ) {
                        Text("Cancel")
                    }
                    PrivateSmsPrimaryButton(
                        onClick = {
                            val validationError = validateNewPassphrase(newPassphrase, confirmPassphrase)
                            if (validationError != null) {
                                localError = validationError
                            } else {
                                val chars = newPassphrase.toCharArray()
                                newPassphrase = ""
                                confirmPassphrase = ""
                                onSave(chars)
                            }
                        },
                        modifier = Modifier.testTag("save_passphrase_btn"),
                    ) {
                        Text("Save passphrase")
                    }
                }
            }
        }
    }
}

@Composable
private fun UnlockModeSegmentButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedColors = LocalPrivateSmsExtendedColors.current.primaryAction
    Surface(
        color = if (selected) selectedColors.container else Color.Transparent,
        shape = CircleShape,
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.Tab,
                    onClick = onClick,
                ),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = selectedColors.content,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color =
                    if (selected) {
                        selectedColors.content
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        }
    }
}

private val BACKUP_STATUS_ERROR_TOKENS =
    listOf(
        "failed",
        "error",
        "unable",
        "could not",
        "not configured",
        "mismatch",
        "expired",
        "revoked",
        "no .psmsbak",
        "no web browser",
        "cancelled",
        "rejected",
        "invalid",
        "denied",
        "corrupt",
        "missing",
        "unavailable",
        "authenticate",
        "wrong",
        "incorrect",
        "timeout",
    )

internal fun isBackupStatusErrorMessage(
    message: String,
    state: BackupSettingsUiState,
): Boolean {
    if (message.isBlank()) return false
    val matchesKnownErrorField =
        message == state.passphraseError ||
            message == state.driveArchivePickerError ||
            message == state.pendingRestoreUnlock?.errorMessage ||
            message == state.driveBannerAlert?.message
    if (matchesKnownErrorField) return true
    val lower = message.lowercase(Locale.ROOT)
    return BACKUP_STATUS_ERROR_TOKENS.any { token -> lower.contains(token) }
}

@Composable
private fun RecoveryAuthErrorBanner(
    recoveryAuthError: String,
    onSetupVaultPinForRecovery: (() -> Unit)?,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("recovery_auth_error_banner"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = recoveryAuthError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (onSetupVaultPinForRecovery != null) {
                OutlinedButton(
                    onClick = onSetupVaultPinForRecovery,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("backup_setup_vault_pin_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Set up Vault PIN",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

internal fun formatBackupScheduleSummary(
    config: BackupScheduleConfig,
    isDriveSupportedInFlavor: Boolean,
): String =
    if (isDriveSupportedInFlavor) {
        config.formatSummary()
    } else {
        config.copy(wifiOnlyForDriveMirror = false).formatSummary()
    }

private fun formatArchiveSize(sizeBytes: Long): String {
    val sizeMb = sizeBytes.toDouble() / (1024.0 * 1024.0)
    return if (sizeMb >= 0.1) {
        String.format(Locale.US, "%.1f MB", sizeMb)
    } else {
        String.format(Locale.US, "%.1f KB", sizeBytes.toDouble() / 1024.0)
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    testTag: String,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}
