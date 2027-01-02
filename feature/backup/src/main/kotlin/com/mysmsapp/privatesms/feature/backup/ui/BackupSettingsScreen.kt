package com.mysmsapp.privatesms.feature.backup.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.MySmsTimePickerModal
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentTextButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SelectableRadioRow
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialog
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.defaultSharedVaultPinSheetStrings
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.topOnly
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveTokenHealthState
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.VaultAuthOrchestrator
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.security.rememberVaultAuthOrchestrator
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunDestination
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunHistoryEntry
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.ceil
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

private enum class PendingBackupAuthAction(
    @StringRes val promptTitleRes: Int,
    @StringRes val promptSubtitleRes: Int,
    @StringRes val actionDescriptionRes: Int,
) {
    VIEW_RECOVERY_KEY(
        promptTitleRes = R.string.backup_auth_view_recovery_key_title,
        promptSubtitleRes = R.string.backup_auth_view_recovery_key_subtitle,
        actionDescriptionRes = R.string.backup_auth_view_recovery_key_action,
    ),
    CHANGE_PASSPHRASE(
        promptTitleRes = R.string.backup_auth_change_passphrase_title,
        promptSubtitleRes = R.string.backup_auth_change_passphrase_subtitle,
        actionDescriptionRes = R.string.backup_auth_change_passphrase_action,
    ),
    UNLOCK_WITH_SAVED_KEY(
        promptTitleRes = R.string.backup_auth_unlock_saved_key_title,
        promptSubtitleRes = R.string.backup_auth_unlock_saved_key_subtitle,
        actionDescriptionRes = R.string.backup_auth_unlock_saved_key_action,
    ),
    EXPORT_PLAINTEXT(
        promptTitleRes = R.string.backup_auth_export_plaintext_title,
        promptSubtitleRes = R.string.backup_auth_export_plaintext_subtitle,
        actionDescriptionRes = R.string.backup_auth_export_plaintext_action,
    ),
    DELETE_DRIVE_ARCHIVE(
        promptTitleRes = R.string.backup_auth_delete_drive_archive_title,
        promptSubtitleRes = R.string.backup_auth_delete_drive_archive_subtitle,
        actionDescriptionRes = R.string.backup_auth_delete_drive_archive_action,
    ),
    DELETE_SAF_ARCHIVE(
        promptTitleRes = R.string.backup_auth_delete_saf_archive_title,
        promptSubtitleRes = R.string.backup_auth_delete_saf_archive_subtitle,
        actionDescriptionRes = R.string.backup_auth_delete_saf_archive_action,
    ),
    DELETE_ALL_DRIVE_BACKUPS(
        promptTitleRes = R.string.backup_auth_delete_all_drive_title,
        promptSubtitleRes = R.string.backup_auth_delete_all_drive_subtitle,
        actionDescriptionRes = R.string.backup_auth_delete_all_drive_action,
    ),
    UNLOCK_VAULT_FOR_ARCHIVE_VIEWER(
        promptTitleRes = R.string.backup_auth_unlock_vault_viewer_title,
        promptSubtitleRes = R.string.backup_auth_unlock_vault_viewer_subtitle,
        actionDescriptionRes = R.string.backup_auth_unlock_vault_viewer_action,
    ),
    UNLOCK_VAULT_FOR_RESTORE_PREVIEW(
        promptTitleRes = R.string.backup_auth_unlock_vault_restore_preview_title,
        promptSubtitleRes = R.string.backup_auth_unlock_vault_restore_preview_subtitle,
        actionDescriptionRes = R.string.backup_auth_unlock_vault_restore_preview_action,
    ),
}

private fun PendingBackupAuthAction.requiresFinanceLockCheck(): Boolean =
    this == PendingBackupAuthAction.EXPORT_PLAINTEXT ||
        this == PendingBackupAuthAction.DELETE_DRIVE_ARCHIVE ||
        this == PendingBackupAuthAction.DELETE_SAF_ARCHIVE ||
        this == PendingBackupAuthAction.DELETE_ALL_DRIVE_BACKUPS

internal fun isFinanceLockBlockingBackupAction(financeAuthSessionManager: FinanceAuthSessionManager?): Boolean {
    val finance = financeAuthSessionManager ?: return false
    finance.checkAutoLockOnTimeout()
    return isFinanceLockBlockingBackupAction(
        isAuthStateHydrated = finance.isAuthStateHydrated.value,
        hasPinStorageReadError = finance.hasPinStorageReadError.value,
        isFinanceLockEnabled = finance.isFinanceLockEnabled.value,
        isFinanceUnlocked = finance.isFinanceUnlocked.value,
    )
}

internal fun isFinanceLockBlockingBackupAction(
    isAuthStateHydrated: Boolean,
    hasPinStorageReadError: Boolean,
    isFinanceLockEnabled: Boolean,
    isFinanceUnlocked: Boolean,
): Boolean =
    !isAuthStateHydrated ||
        hasPinStorageReadError ||
        (isFinanceLockEnabled && !isFinanceUnlocked)

@Suppress("CyclomaticComplexMethod", "LongMethod")
@Composable
fun BackupSettingsRoute(
    viewModel: BackupSettingsViewModel,
    onNavigateBack: () -> Unit = {},
    authSessionManager: VaultAuthSessionManager = viewModel.vaultAuthSessionManager ?: remember { VaultAuthSessionManager() },
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
    hasExistingProtectedVaultItems: Boolean = false,
    financeAuthSessionManager: FinanceAuthSessionManager? = viewModel.financeAuthSessionManager,
    onRequestDefaultSmsRole: (() -> Unit)? = null,
    otpClipboardAutoClearSeconds: Int = 0,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context: Context = LocalContext.current
    val latestActivity by rememberUpdatedState(LocalActivity.current)
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val authOrchestrator =
        rememberVaultAuthOrchestrator(
            authSessionManager = authSessionManager,
            biometricAuthenticator = biometricAuthenticator,
        )

    var pendingAuthAction by remember { mutableStateOf<PendingBackupAuthAction?>(null) }
    var pendingDeleteDriveArchive by remember { mutableStateOf<DriveRemoteArchive?>(null) }
    var pendingDeleteSafArchive by remember { mutableStateOf<SafArchiveEntry?>(null) }
    var showRecoveryPinSheet by remember { mutableStateOf(false) }
    var isCreatingPinForRecovery by remember { mutableStateOf(false) }
    var awaitingFinancePinForAction by remember { mutableStateOf(false) }
    var offerPinSetupInBanner by remember { mutableStateOf(false) }
    var recoveryAuthError by remember { mutableStateOf<String?>(null) }
    var isLaunchingPlaintextExportPicker by rememberSaveable { mutableStateOf(false) }
    var isLaunchingArchiveViewerExportPicker by rememberSaveable { mutableStateOf(false) }
    val isAuthStateHydrated by authSessionManager.isAuthStateHydrated.collectAsStateWithLifecycle()
    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val vaultSessionMode by authSessionManager.vaultSessionMode.collectAsStateWithLifecycle()
    val isHideVaultEntryPointsEnabled by authSessionManager.isHideVaultEntryPointsEnabled.collectAsStateWithLifecycle()
    val hasPinStorageReadError by authSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val canExportRealVault =
        isAuthStateHydrated &&
            !hasPinStorageReadError &&
            (!isPinConfigured || vaultSessionMode == VaultSessionMode.UNLOCKED_REAL)
    val showVaultPlaintextExportOption =
        vaultSessionMode != VaultSessionMode.UNLOCKED_DECOY && !isHideVaultEntryPointsEnabled
    val isArchiveViewerVaultUnlocked =
        isAuthStateHydrated &&
            !hasPinStorageReadError &&
            vaultSessionMode == VaultSessionMode.UNLOCKED_REAL
    LaunchedEffect(isArchiveViewerVaultUnlocked, showVaultPlaintextExportOption) {
        viewModel.onArchiveViewerVaultAccessChanged(
            isVaultUnlocked = isArchiveViewerVaultUnlocked,
            showUnlockBanner = showVaultPlaintextExportOption,
        )
    }
    var previousVaultAccessKey by remember { mutableStateOf<Pair<Boolean, VaultSessionMode>?>(null) }
    LaunchedEffect(canExportRealVault, vaultSessionMode) {
        val current = canExportRealVault to vaultSessionMode
        val previous = previousVaultAccessKey
        previousVaultAccessKey = current
        if (previous != null && previous != current) {
            viewModel.onVaultAccessStateChanged()
        }
    }
    val isFinanceLockEnabled =
        financeAuthSessionManager?.isFinanceLockEnabled?.collectAsStateWithLifecycle()?.value ?: false
    val isFinanceUnlocked =
        financeAuthSessionManager?.isFinanceUnlocked?.collectAsStateWithLifecycle()?.value ?: false
    val isFinanceAuthStateHydrated =
        financeAuthSessionManager?.isAuthStateHydrated?.collectAsStateWithLifecycle()?.value ?: true
    val hasFinancePinStorageReadError =
        financeAuthSessionManager?.hasPinStorageReadError?.collectAsStateWithLifecycle()?.value ?: false
    val isFinancePinConfigured =
        financeAuthSessionManager?.isPinConfigured?.collectAsStateWithLifecycle()?.value ?: false
    val financeThrottledUntilMillis =
        financeAuthSessionManager?.throttledUntilMillis?.collectAsStateWithLifecycle()?.value ?: 0L
    var financeRemainingThrottleSeconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(financeThrottledUntilMillis, financeAuthSessionManager, awaitingFinancePinForAction) {
        val mgr = financeAuthSessionManager
        if (mgr == null || !awaitingFinancePinForAction) {
            financeRemainingThrottleSeconds = 0L
            return@LaunchedEffect
        }
        while (true) {
            val remainingMs = mgr.remainingThrottleMillis()
            financeRemainingThrottleSeconds =
                if (remainingMs > 0L) {
                    ceil(remainingMs / 1000.0).toLong()
                } else {
                    0L
                }
            if (remainingMs <= 0L) break
            delay(VaultAuthOrchestrator.THROTTLE_POLL_INTERVAL_MILLIS)
        }
    }
    val isBiometricAvailable = authOrchestrator.isCachedBiometricAvailable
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
                        pendingDeleteDriveArchive = null
                        pendingDeleteSafArchive = null
                        showRecoveryPinSheet = false
                        isCreatingPinForRecovery = false
                        awaitingFinancePinForAction = false
                        offerPinSetupInBanner = false
                        recoveryAuthError = null
                        viewModel.onRevokeBackupAuthState(
                            preservePendingPlaintextExport = isLaunchingPlaintextExportPicker,
                            preserveArchiveViewerForExport = isLaunchingArchiveViewerExportPicker,
                        )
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
            val isConfigChange = latestActivity?.isChangingConfigurations == true
            viewModel.onRevokeBackupAuthState(
                preservePendingPlaintextExport = isConfigChange && isLaunchingPlaintextExportPicker,
                preserveArchiveViewerForExport = isConfigChange && isLaunchingArchiveViewerExportPicker,
            )
        }
    }

    fun isFinanceLockBlockingNow(): Boolean {
        val manager = financeAuthSessionManager ?: return false
        return isFinanceLockBlockingBackupAction(manager) ||
            isFinanceLockBlockingBackupAction(
                isAuthStateHydrated = isFinanceAuthStateHydrated,
                hasPinStorageReadError = hasFinancePinStorageReadError,
                isFinanceLockEnabled = isFinanceLockEnabled,
                isFinanceUnlocked = isFinanceUnlocked,
            )
    }

    fun needsFinanceVerification(action: PendingBackupAuthAction): Boolean = action.requiresFinanceLockCheck() && isFinanceLockBlockingNow()

    fun completeAuthenticatedAction(
        action: PendingBackupAuthAction,
        financeVerified: Boolean = !isFinanceLockBlockingNow(),
    ) {
        pendingAuthAction = null
        showRecoveryPinSheet = false
        isCreatingPinForRecovery = false
        awaitingFinancePinForAction = false
        offerPinSetupInBanner = false
        recoveryAuthError = null
        when (action) {
            PendingBackupAuthAction.VIEW_RECOVERY_KEY -> viewModel.onRecoveryKeyAuthenticated()
            PendingBackupAuthAction.CHANGE_PASSPHRASE -> viewModel.onPassphraseChangeAuthenticated()
            PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY -> viewModel.onSavedDeviceKeyRestoreAuthenticated()
            PendingBackupAuthAction.EXPORT_PLAINTEXT -> {
                viewModel.onPlaintextExportAuthenticated(financeVerified = financeVerified)
                viewModel.onOpenPlaintextExportDialog(true)
            }
            PendingBackupAuthAction.DELETE_DRIVE_ARCHIVE -> {
                val archive = pendingDeleteDriveArchive
                pendingDeleteDriveArchive = null
                if (archive != null) {
                    viewModel.onDeleteDriveArchiveAuthenticated(archive, financeVerified = financeVerified)
                }
            }
            PendingBackupAuthAction.DELETE_SAF_ARCHIVE -> {
                val archive = pendingDeleteSafArchive
                pendingDeleteSafArchive = null
                if (archive != null) {
                    viewModel.onDeleteSafArchiveAuthenticated(archive, financeVerified = financeVerified)
                }
            }
            PendingBackupAuthAction.DELETE_ALL_DRIVE_BACKUPS -> {
                viewModel.onConfirmDeleteAllDriveBackupsAuthenticated(financeVerified = financeVerified)
            }
            PendingBackupAuthAction.UNLOCK_VAULT_FOR_ARCHIVE_VIEWER,
            PendingBackupAuthAction.UNLOCK_VAULT_FOR_RESTORE_PREVIEW,
            -> {
                if (vaultSessionMode != VaultSessionMode.UNLOCKED_REAL) {
                    authSessionManager.unlockVaultWithBiometricSuccess()
                }
            }
        }
    }

    fun reportAuthUnavailableWithoutPin(
        action: PendingBackupAuthAction,
        message: String,
    ) {
        val allowPinBootstrap = canBootstrapInitialPin && !needsFinanceVerification(action)
        offerPinSetupInBanner = allowPinBootstrap
        recoveryAuthError = message
        if (!allowPinBootstrap) {
            pendingAuthAction = null
            pendingDeleteDriveArchive = null
            pendingDeleteSafArchive = null
        }
        if (action == PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY) {
            viewModel.onSavedDeviceKeyAuthRejected(message)
        }
    }

    fun fallbackToPinOrReportError(
        action: PendingBackupAuthAction,
        vaultPinPromptMessage: String,
        noPinMessage: String,
        allowPinBootstrapOnMissingPin: Boolean,
    ) {
        when {
            isPinConfigured -> {
                isCreatingPinForRecovery = false
                awaitingFinancePinForAction = false
                offerPinSetupInBanner = false
                recoveryAuthError = vaultPinPromptMessage
                showRecoveryPinSheet = true
            }
            needsFinanceVerification(action) &&
                isFinancePinConfigured &&
                isFinanceAuthStateHydrated &&
                !hasFinancePinStorageReadError &&
                !hasExistingProtectedVaultItems &&
                !isAppLockEnabled &&
                !hasPinStorageReadError -> {
                isCreatingPinForRecovery = false
                awaitingFinancePinForAction = true
                offerPinSetupInBanner = false
                recoveryAuthError = resources.getString(R.string.backup_auth_enter_finance_pin)
                showRecoveryPinSheet = true
            }
            allowPinBootstrapOnMissingPin -> {
                reportAuthUnavailableWithoutPin(action, noPinMessage)
            }
            else -> {
                offerPinSetupInBanner = false
                pendingAuthAction = null
                pendingDeleteDriveArchive = null
                pendingDeleteSafArchive = null
                recoveryAuthError = noPinMessage
                if (action == PendingBackupAuthAction.UNLOCK_WITH_SAVED_KEY) {
                    viewModel.onSavedDeviceKeyAuthRejected(noPinMessage)
                }
            }
        }
    }

    fun launchBackupAuth(action: PendingBackupAuthAction) {
        pendingAuthAction = action
        awaitingFinancePinForAction = false
        val actionDescription = resources.getString(action.actionDescriptionRes)
        authOrchestrator.authenticateWithBiometrics(
            request =
                VaultBiometricPromptRequest(
                    title = resources.getString(action.promptTitleRes),
                    subtitle = resources.getString(action.promptSubtitleRes),
                    negativeButtonText = resources.getString(R.string.backup_auth_use_vault_pin),
                    allowDeviceCredentialFallback = true,
                ),
            onActivityUnavailable = {
                val noPinMessage =
                    if (canBootstrapInitialPin && !needsFinanceVerification(action)) {
                        resources.getString(R.string.backup_auth_unavailable_setup_pin, actionDescription)
                    } else {
                        resources.getString(R.string.backup_auth_verification_required, actionDescription)
                    }
                fallbackToPinOrReportError(
                    action = action,
                    vaultPinPromptMessage = resources.getString(R.string.backup_auth_biometrics_unavailable_use_pin),
                    noPinMessage = noPinMessage,
                    allowPinBootstrapOnMissingPin = true,
                )
            },
            onResult = { result ->
                if (pendingAuthAction != action) return@authenticateWithBiometrics
                when (result) {
                    VaultBiometricAuthResult.Succeeded -> {
                        authSessionManager.recordBiometricVerificationForAction()
                        completeAuthenticatedAction(action = action, financeVerified = true)
                    }

                    VaultBiometricAuthResult.Unavailable -> {
                        val noPinMessage =
                            if (canBootstrapInitialPin && !needsFinanceVerification(action)) {
                                resources.getString(R.string.backup_auth_lock_unavailable_setup_pin, actionDescription)
                            } else {
                                resources.getString(R.string.backup_auth_lock_unavailable)
                            }
                        fallbackToPinOrReportError(
                            action = action,
                            vaultPinPromptMessage = resources.getString(R.string.backup_auth_biometrics_unavailable_enter_pin),
                            noPinMessage = noPinMessage,
                            allowPinBootstrapOnMissingPin = true,
                        )
                    }

                    VaultBiometricAuthResult.Cancelled -> {
                        fallbackToPinOrReportError(
                            action = action,
                            vaultPinPromptMessage = resources.getString(R.string.backup_auth_cancelled_enter_pin),
                            noPinMessage = resources.getString(R.string.backup_auth_cancelled_verify, actionDescription),
                            allowPinBootstrapOnMissingPin = false,
                        )
                    }

                    is VaultBiometricAuthResult.Failed -> {
                        fallbackToPinOrReportError(
                            action = action,
                            vaultPinPromptMessage = resources.getString(R.string.backup_auth_failed_enter_pin),
                            noPinMessage = resources.getString(R.string.backup_auth_failed_verify, actionDescription),
                            allowPinBootstrapOnMissingPin = false,
                        )
                    }
                }
            },
        )
    }

    var pendingPlaintextExport by rememberSaveable(stateSaver = PendingPlaintextExportRequestSaver) {
        mutableStateOf<PendingPlaintextExportRequest?>(null)
    }
    var pendingArchiveViewerExport by rememberSaveable(stateSaver = PendingArchiveViewerThreadExportRequestSaver) {
        mutableStateOf<PendingArchiveViewerThreadExportRequest?>(null)
    }

    val openXmlImportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { selectedUri: Uri? ->
            if (selectedUri != null) {
                viewModel.onPreviewXmlStream(
                    openInputStream = { context.contentResolver.openInputStream(selectedUri) },
                    displayName = resolveArchiveDisplayName(selectedUri.toString(), null),
                )
            }
        }

    val launchXmlImportPicker = {
        viewModel.onRequestXmlImport()
    }

    val createPlaintextExportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("*/*"),
        ) { targetUri: Uri? ->
            isLaunchingPlaintextExportPicker = false
            val request = pendingPlaintextExport
            pendingPlaintextExport = null
            if (targetUri != null && request != null) {
                val appContentResolver = context.contentResolver
                viewModel.onExportPlaintextToStream(
                    format = request.format,
                    includeVaultAndTrash = request.includeVaultAndTrash,
                    startEpochMs = request.dateRange.startEpochMs,
                    endEpochMs = request.dateRange.endEpochMs,
                    openOutputStream = { appContentResolver.openOutputStream(targetUri) },
                    onDeleteEmptyDestination = {
                        DocumentsContract.deleteDocument(appContentResolver, targetUri)
                    },
                    includeMmsMedia = request.includeMmsMedia,
                    includedThreadIds = request.includedThreadIds,
                )
            } else if (targetUri != null) {
                val appContentResolver = context.contentResolver
                viewModel.onPlaintextExportOrphanedDestination(
                    onDeleteEmptyDestination = {
                        DocumentsContract.deleteDocument(appContentResolver, targetUri)
                    },
                )
            } else {
                viewModel.onCancelPlaintextExportAuth()
            }
        }

    val createArchiveViewerExportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("*/*"),
        ) { targetUri: Uri? ->
            isLaunchingArchiveViewerExportPicker = false
            val request = pendingArchiveViewerExport
            pendingArchiveViewerExport = null
            if (targetUri != null && request != null) {
                val appContentResolver = context.contentResolver
                viewModel.onExportArchiveViewerThreadToStream(
                    conversationKey = request.conversationKey,
                    format = request.format,
                    includeProtected = request.includeProtected,
                    generation = request.generation,
                    openOutputStream = { appContentResolver.openOutputStream(targetUri) },
                    onDeleteEmptyDestination = {
                        DocumentsContract.deleteDocument(appContentResolver, targetUri)
                    },
                )
            } else if (targetUri != null) {
                val appContentResolver = context.contentResolver
                viewModel.onArchiveViewerThreadExportOrphanedDestination(
                    onDeleteEmptyDestination = {
                        DocumentsContract.deleteDocument(appContentResolver, targetUri)
                    },
                )
            } else {
                viewModel.onCancelArchiveViewerThreadExportPicker()
            }
        }

    val openDocumentTreeLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { selectedTreeUri: Uri? ->
            if (selectedTreeUri != null) {
                val appContentResolver = context.applicationContext.contentResolver
                viewModel.onSafTreeUriSelected {
                    SafBackupFolderManager.persistSelectedTreeUri(
                        contentResolver = appContentResolver,
                        treeUri = selectedTreeUri,
                    )
                }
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

    val requestPhoneStatePermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { _ ->
            viewModel.onRefreshRestorePreviewSimRemapping()
        }

    val openBackupDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { selectedFileUri: Uri? ->
            if (selectedFileUri != null) {
                val appContentResolver = context.applicationContext.contentResolver
                viewModel.onRestoreArchiveDocumentSelected(
                    uriString = selectedFileUri.toString(),
                    fallbackDisplayName = fallbackArchiveDisplayName(selectedFileUri),
                    resolveMetadata = {
                        queryBackupArchiveDocumentMetadata(
                            contentResolver = appContentResolver,
                            uri = selectedFileUri,
                        )
                    },
                )
            }
        }

    val reportDocumentPickerUnavailable: (ActivityLaunchResult) -> Unit = {
        viewModel.onDocumentPickerLaunchFailed(
            resources.getString(R.string.backup_document_picker_unavailable_error),
        )
    }

    LaunchedEffect(viewModel) {
        DriveOAuthRedirectBridge.redirectUris.collect { redirectUri ->
            viewModel.onDriveOAuthRedirectUri(redirectUri)
        }
    }

    val pendingXmlImportPickerLaunch = state.pendingXmlImportPickerLaunch
    LaunchedEffect(pendingXmlImportPickerLaunch) {
        if (pendingXmlImportPickerLaunch) {
            viewModel.onXmlImportPickerLaunched()
            launchSafPickerWithFallback(
                launch = {
                    openXmlImportLauncher.launch(arrayOf("application/json", "text/xml", "application/xml", "*/*"))
                },
                onFailure = reportDocumentPickerUnavailable,
            )
        }
    }

    val pendingOAuthUrl = state.pendingDriveOAuthUrl
    LaunchedEffect(pendingOAuthUrl) {
        if (pendingOAuthUrl != null) {
            viewModel.onDriveOAuthBrowserLaunched()
            val intent =
                Intent(Intent.ACTION_VIEW, pendingOAuthUrl.toUri()).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    if (latestActivity == null) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                viewModel.onDriveOAuthBrowserLaunchFailed(
                    resources.getString(R.string.backup_drive_no_browser_error),
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BackupSettingsScreen(
            state = state,
            onNavigateBack = onNavigateBack,
            onBackUpNow = viewModel::onTriggerBackupNow,
            onVerifyLatestBackup = viewModel::onVerifyLatestBackup,
            onChangeSafFolder = {
                val initialUri = state.safFolder?.treeUri?.let(Uri::parse)
                launchSafPickerWithFallback(
                    launch = { openDocumentTreeLauncher.launch(initialUri) },
                    onFailure = reportDocumentPickerUnavailable,
                )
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
            onSaveScheduleConfig = { frequency, wifiOnly, chargingOnly, hourOfDay, minute ->
                viewModel.onUpdateSchedule(
                    frequency = frequency,
                    wifiOnlyForDriveMirror = wifiOnly,
                    chargingOnly = chargingOnly,
                    hourOfDay = hourOfDay,
                    minute = minute,
                )
            },
            onSaveScheduleWithSkipUnchanged = { frequency, wifiOnly, chargingOnly, hourOfDay, minute, skipUnchanged ->
                viewModel.onUpdateSchedule(
                    frequency = frequency,
                    wifiOnlyForDriveMirror = wifiOnly,
                    chargingOnly = chargingOnly,
                    hourOfDay = hourOfDay,
                    minute = minute,
                    skipScheduledIfUnchanged = skipUnchanged,
                )
            },
            onSaveScheduleDraft = { draft ->
                viewModel.onUpdateSchedule(
                    frequency = draft.frequency,
                    wifiOnlyForDriveMirror = draft.wifiOnlyForDriveMirror,
                    chargingOnly = draft.chargingOnly,
                    hourOfDay = draft.hourOfDay,
                    minute = draft.minute,
                    skipScheduledIfUnchanged = draft.skipScheduledIfUnchanged,
                    requiresBatteryNotLow = draft.requiresBatteryNotLow,
                    requiresDeviceIdle = draft.requiresDeviceIdle,
                    dayOfWeek = draft.dayOfWeek,
                )
            },
            onToggleChargingOnly = viewModel::onToggleChargingOnly,
            onUpdateContentSelection = viewModel::onUpdateContentSelection,
            onSelectDateRangePreset = viewModel::onSelectDateRangePreset,
            onDismissCustomDateRangeDialog = viewModel::onDismissCustomDateRangeDialog,
            onApplyCustomDateRange = viewModel::onApplyCustomDateRange,
            onOpenConversationPicker = viewModel::onOpenConversationPicker,
            onDismissConversationPicker = viewModel::onDismissConversationPicker,
            onRetryLoadConversations = viewModel::onRetryLoadConversations,
            onUpdateConversationSearchQuery = viewModel::onUpdateConversationSearchQuery,
            onApplySelectedConversations = viewModel::onApplySelectedConversations,
            onDeleteDriveArchive = { archive ->
                pendingDeleteDriveArchive = archive
                launchBackupAuth(PendingBackupAuthAction.DELETE_DRIVE_ARCHIVE)
            },
            onDeleteSafArchive = { archive ->
                pendingDeleteSafArchive = archive
                launchBackupAuth(PendingBackupAuthAction.DELETE_SAF_ARCHIVE)
            },
            onRequestDeleteAllDriveBackups = viewModel::onRequestDeleteAllDriveBackups,
            onDismissDeleteAllDriveBackups = viewModel::onDismissDeleteAllDriveBackups,
            onConfirmDeleteAllDriveBackups = {
                viewModel.onDismissDeleteAllDriveBackups()
                launchBackupAuth(PendingBackupAuthAction.DELETE_ALL_DRIVE_BACKUPS)
            },
            onClickImportXml = launchXmlImportPicker,
            onClickExportPlaintext = { launchBackupAuth(PendingBackupAuthAction.EXPORT_PLAINTEXT) },
            canExportRealVault = canExportRealVault,
            showVaultPlaintextExportOption = showVaultPlaintextExportOption,
            onDismissPlaintextExportDialog = viewModel::onCancelPlaintextExportAuth,
            onOpenPlaintextConversationPicker = viewModel::onOpenPlaintextConversationPicker,
            onDismissPlaintextConversationPicker = viewModel::onDismissPlaintextConversationPicker,
            onRetryLoadPlaintextConversations = viewModel::onRetryLoadPlaintextConversations,
            onUpdatePlaintextConversationSearchQuery = viewModel::onUpdatePlaintextConversationSearchQuery,
            onApplyPlaintextSelectedConversations = viewModel::onApplyPlaintextSelectedConversations,
            onUpdatePlaintextExportPreviewWithConversations = viewModel::onUpdatePlaintextExportPreview,
            onConfirmPlaintextExportWithConversations = { format, includeVaultAndTrash, dateRange, includeMmsMedia, includedThreadIds ->
                val effectiveIncludeVault =
                    includeVaultAndTrash && canExportRealVault && showVaultPlaintextExportOption
                viewModel.onConfirmPlaintextExportWithPrecheck(
                    format = format,
                    includeVaultAndTrash = effectiveIncludeVault,
                    dateRange = dateRange,
                    includedThreadIds = includedThreadIds,
                    onReadyToLaunchPicker = {
                        pendingPlaintextExport =
                            PendingPlaintextExportRequest(
                                format = format,
                                includeVaultAndTrash = effectiveIncludeVault,
                                dateRange = dateRange,
                                includeMmsMedia = includeMmsMedia,
                                includedThreadIds = includedThreadIds,
                            )
                        isLaunchingPlaintextExportPicker = true
                        launchSafPickerWithFallback(
                            launch = {
                                createPlaintextExportLauncher.launch("privatesms-export.${format.extension}")
                            },
                            onFailure = { failure ->
                                isLaunchingPlaintextExportPicker = false
                                pendingPlaintextExport = null
                                viewModel.onCancelPlaintextExportAuth()
                                reportDocumentPickerUnavailable(failure)
                            },
                        )
                    },
                )
            },
            onCancelPlaintextExport = viewModel::onCancelPlaintextExport,
            onClickRetention = { viewModel.onOpenRetentionDialog(true) },
            onDismissRetentionDialog = { viewModel.onOpenRetentionDialog(false) },
            onUpdateRetention = viewModel::onUpdateRetention,
            onUpdateRetentionPolicy = viewModel::onUpdateRetentionPolicy,
            onClickSetPassphrase = { launchBackupAuth(PendingBackupAuthAction.CHANGE_PASSPHRASE) },
            onDismissPassphraseDialog = { viewModel.onOpenPassphraseDialog(false) },
            onSavePassphrase = viewModel::onSaveBackupPassphrase,
            onClickRecoveryKey = { launchBackupAuth(PendingBackupAuthAction.VIEW_RECOVERY_KEY) },
            onDismissRecoveryKeyDialog = viewModel::onDismissRecoveryKeyDialog,
            onOpenCredentialVerifyDialog = viewModel::onOpenCredentialVerifyDialog,
            onDismissCredentialVerifyDialog = viewModel::onDismissCredentialVerifyDialog,
            onClearCredentialVerifyFeedback = viewModel::onClearCredentialVerifyFeedback,
            onVerifyBackupCredential = viewModel::onVerifyBackupCredential,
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
            onDismissRecoveryAuthError = {
                recoveryAuthError = null
                offerPinSetupInBanner = false
            },
            onClickRestoreFile = {
                launchSafPickerWithFallback(
                    launch = { openBackupDocumentLauncher.launch(arrayOf("application/octet-stream", "*/*")) },
                    onFailure = reportDocumentPickerUnavailable,
                )
            },
            onClickRestoreFolder = {
                val configuredSaf = state.safFolder
                if (configuredSaf != null && configuredSaf.hasPersistedReadWritePermission) {
                    viewModel.onOpenSafRestorePicker(configuredSaf.treeUri)
                } else {
                    val initialUri = configuredSaf?.treeUri?.let(Uri::parse)
                    launchSafPickerWithFallback(
                        launch = { openRestoreFolderLauncher.launch(initialUri) },
                        onFailure = reportDocumentPickerUnavailable,
                    )
                }
            },
            onDismissSafRestorePicker = viewModel::onDismissSafRestorePicker,
            onSelectSafArchive = viewModel::onSafArchiveSelected,
            onRetrySafRestorePicker = viewModel::onRetrySafRestorePicker,
            onChooseAnotherRestoreFolder = {
                viewModel.onDismissSafRestorePicker()
                val initialUri = state.safFolder?.treeUri?.let(Uri::parse)
                launchSafPickerWithFallback(
                    launch = { openRestoreFolderLauncher.launch(initialUri) },
                    onFailure = reportDocumentPickerUnavailable,
                )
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
            onUpdateRestorePreviewSelection = viewModel::onUpdateRestorePreviewSelection,
            onUpdateRestorePreviewConflictPolicy = viewModel::onUpdateRestorePreviewConflictPolicy,
            onConfirmRestorePreview = viewModel::onConfirmRestorePreview,
            onCancelRestorePreview = {
                if (pendingAuthAction == PendingBackupAuthAction.UNLOCK_VAULT_FOR_RESTORE_PREVIEW) {
                    pendingAuthAction = null
                }
                recoveryAuthError = null
                offerPinSetupInBanner = false
                viewModel.onCancelRestorePreview()
            },
            onRequestRestorePhonePermission = {
                requestPhoneStatePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            },
            onRequestRestorePreviewUnlockVault = {
                launchBackupAuth(PendingBackupAuthAction.UNLOCK_VAULT_FOR_RESTORE_PREVIEW)
            },
            suspendRestorePreviewSheet = showRecoveryPinSheet,
            onDismissRestoreSummary = viewModel::onDismissRestoreSummary,
            onDismissStatusMessage = viewModel::onDismissStatusMessage,
            onViewSafArchive = viewModel::onViewSafArchive,
            onViewDriveArchive = viewModel::onViewDriveArchive,
            onViewPendingRestorePreview = viewModel::onViewPendingRestorePreview,
            onArchiveViewerSearchQueryChange = viewModel::onArchiveViewerSearchQueryChange,
            onArchiveViewerLoadMoreConversations = viewModel::onArchiveViewerLoadMoreConversations,
            onArchiveViewerLoadMoreSearchHits = viewModel::onArchiveViewerLoadMoreSearchHits,
            onArchiveViewerOpenConversation = viewModel::onArchiveViewerOpenConversation,
            onArchiveViewerLoadMoreMessages = viewModel::onArchiveViewerLoadMoreMessages,
            onArchiveViewerBackToConversations = viewModel::onArchiveViewerBackToConversations,
            onArchiveViewerUnlockVault = {
                launchBackupAuth(PendingBackupAuthAction.UNLOCK_VAULT_FOR_ARCHIVE_VIEWER)
            },
            onArchiveViewerRestoreConversation = viewModel::onArchiveViewerRestoreConversation,
            onArchiveViewerOpenThreadExportDialog = viewModel::onArchiveViewerOpenThreadExportDialog,
            onArchiveViewerDismissThreadExportDialog = viewModel::onDismissArchiveViewerThreadExportDialog,
            onArchiveViewerConfirmThreadExport = { format ->
                viewModel.onConfirmArchiveViewerThreadExport(
                    format = format,
                    onReadyToLaunchPicker = { request ->
                        pendingArchiveViewerExport = request
                        isLaunchingArchiveViewerExportPicker = true
                        launchSafPickerWithFallback(
                            launch = { createArchiveViewerExportLauncher.launch(request.suggestedFileName) },
                            onFailure = { failure ->
                                isLaunchingArchiveViewerExportPicker = false
                                pendingArchiveViewerExport = null
                                viewModel.onCancelArchiveViewerThreadExportPicker()
                                reportDocumentPickerUnavailable(failure)
                            },
                        )
                    },
                )
            },
            onArchiveViewerCancelThreadExport = viewModel::onCancelArchiveViewerThreadExport,
            onArchiveViewerDismissThreadExportStatus = viewModel::onDismissArchiveViewerThreadExportStatus,
            onRetryArchiveViewer = viewModel::onRetryArchiveViewer,
            onCloseArchiveViewer = viewModel::onCloseArchiveViewer,
            onLoadArchiveViewerAttachmentPreview = viewModel::loadArchiveViewerPreviewBitmap,
            otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
            onRetryFailedOperation = {
                when (val op = state.failedOperation) {
                    BackupRetryOperation.LocalBackup,
                    null,
                    -> viewModel.onTriggerBackupNow()
                    BackupRetryOperation.DriveSync -> viewModel.onReconnectDriveOAuth()
                    BackupRetryOperation.DriveRestorePicker,
                    BackupRetryOperation.DriveRestore,
                    -> viewModel.onOpenDriveRestorePicker()
                    BackupRetryOperation.Restore ->
                        launchSafPickerWithFallback(
                            launch = { openBackupDocumentLauncher.launch(arrayOf("application/octet-stream", "*/*")) },
                            onFailure = reportDocumentPickerUnavailable,
                        )
                    is BackupRetryOperation.SafRestore -> {
                        val targetTreeUri =
                            op.treeUri
                                ?: state.safRestorePickerTreeUri
                                ?: state.safFolder?.takeIf { it.hasPersistedReadWritePermission }?.treeUri
                        if (targetTreeUri != null) {
                            viewModel.onOpenSafRestorePicker(targetTreeUri)
                        } else {
                            val initialUri = state.safFolder?.treeUri?.let(Uri::parse)
                            launchSafPickerWithFallback(
                                launch = { openRestoreFolderLauncher.launch(initialUri) },
                                onFailure = reportDocumentPickerUnavailable,
                            )
                        }
                    }
                    BackupRetryOperation.PlaintextExport ->
                        launchBackupAuth(PendingBackupAuthAction.EXPORT_PLAINTEXT)
                    BackupRetryOperation.DriveDeleteAll ->
                        viewModel.onRequestDeleteAllDriveBackups()
                    is BackupRetryOperation.DriveDeleteArchive -> {
                        pendingDeleteDriveArchive = op.archive
                        launchBackupAuth(PendingBackupAuthAction.DELETE_DRIVE_ARCHIVE)
                    }
                    is BackupRetryOperation.SafDeleteArchive -> {
                        pendingDeleteSafArchive = op.archive
                        launchBackupAuth(PendingBackupAuthAction.DELETE_SAF_ARCHIVE)
                    }
                    BackupRetryOperation.XmlImport ->
                        launchXmlImportPicker()
                    BackupRetryOperation.RequestDefaultSmsRole ->
                        onRequestDefaultSmsRole?.invoke()
                    BackupRetryOperation.VerifyLatestBackup ->
                        viewModel.onVerifyLatestBackup()
                }
            },
            onRequestDefaultSmsRole = onRequestDefaultSmsRole,
        )

        if (showRecoveryPinSheet) {
            FlagSecureScreenEffect(enabled = true)
            val dismissRecoveryPinSheet = {
                pendingAuthAction = null
                pendingDeleteDriveArchive = null
                pendingDeleteSafArchive = null
                showRecoveryPinSheet = false
                isCreatingPinForRecovery = false
                awaitingFinancePinForAction = false
                recoveryAuthError = null
            }
            MySmsModalBottomSheet(
                onDismissRequest = dismissRecoveryPinSheet,
                allowScrimDismiss = false,
                securePolicy = SecureFlagPolicy.SecureOn,
                testTag = "recovery_key_pin_gate_overlay",
                dragHandle = null,
                containerColor = MaterialTheme.colorScheme.surface,
                scrollable = false,
            ) {
                val defaultPinStrings = defaultSharedVaultPinSheetStrings()
                val pinSheetStrings =
                    if (awaitingFinancePinForAction) {
                        defaultPinStrings.copy(
                            titleEnter = stringResource(R.string.backup_finance_pin_title_enter),
                        )
                    } else {
                        defaultPinStrings
                    }
                SharedVaultPinSheet(
                    isPinConfigured = !isCreatingPinForRecovery,
                    remainingThrottleSeconds =
                        when {
                            isCreatingPinForRecovery -> 0L
                            awaitingFinancePinForAction -> financeRemainingThrottleSeconds
                            else -> authOrchestrator.remainingThrottleSeconds
                        },
                    errorMessage = recoveryAuthError,
                    isBusy = authOrchestrator.isBusy,
                    isBiometricAvailable = isBiometricAvailable,
                    strings = pinSheetStrings,
                    onClose = dismissRecoveryPinSheet,
                    onRequestBiometricUnlock = {
                        pendingAuthAction?.let(::launchBackupAuth)
                    },
                    onRequestDeviceLockRecovery = {
                        pendingAuthAction?.let(::launchBackupAuth)
                    },
                    onSubmitPinForUnlock = { pin ->
                        val targetAction = pendingAuthAction
                        if (awaitingFinancePinForAction) {
                            authOrchestrator.submitPin(
                                pin = pin,
                                verify = { chars ->
                                    val mgr = financeAuthSessionManager
                                    if (mgr == null) {
                                        false
                                    } else {
                                        val ok = mgr.unlockWithPin(chars)
                                        if (ok) {
                                            mgr.lockSession()
                                        }
                                        ok
                                    }
                                },
                                onSuccess = {
                                    if (targetAction != null && pendingAuthAction == targetAction) {
                                        completeAuthenticatedAction(targetAction, financeVerified = true)
                                    } else {
                                        dismissRecoveryPinSheet()
                                    }
                                },
                                onFailure = {
                                    val remainingMs = financeAuthSessionManager?.remainingThrottleMillis() ?: 0L
                                    financeRemainingThrottleSeconds =
                                        if (remainingMs > 0L) {
                                            ceil(remainingMs / 1000.0).toLong()
                                        } else {
                                            0L
                                        }
                                    recoveryAuthError = resources.getString(R.string.backup_auth_incorrect_finance_pin)
                                },
                            )
                        } else {
                            authOrchestrator.submitPin(
                                pin = pin,
                                verify = { chars ->
                                    if (targetAction == PendingBackupAuthAction.UNLOCK_VAULT_FOR_ARCHIVE_VIEWER ||
                                        targetAction == PendingBackupAuthAction.UNLOCK_VAULT_FOR_RESTORE_PREVIEW
                                    ) {
                                        authSessionManager.unlockVaultWithPin(chars)
                                    } else {
                                        authSessionManager.verifyPinForAction(chars)
                                    }
                                },
                                onSuccess = {
                                    if (targetAction != null && pendingAuthAction == targetAction) {
                                        if (needsFinanceVerification(targetAction)) {
                                            if (isFinancePinConfigured &&
                                                isFinanceAuthStateHydrated &&
                                                !hasFinancePinStorageReadError
                                            ) {
                                                awaitingFinancePinForAction = true
                                                recoveryAuthError = resources.getString(R.string.backup_auth_enter_finance_pin)
                                            } else {
                                                dismissRecoveryPinSheet()
                                                recoveryAuthError =
                                                    resources.getString(R.string.backup_auth_biometric_required_for_finance)
                                            }
                                        } else {
                                            completeAuthenticatedAction(targetAction)
                                        }
                                    } else {
                                        showRecoveryPinSheet = false
                                        recoveryAuthError = null
                                    }
                                },
                                onFailure = {
                                    recoveryAuthError = resources.getString(R.string.backup_auth_incorrect_vault_pin)
                                },
                            )
                        }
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
                                recoveryAuthError = resources.getString(R.string.backup_auth_verify_before_setting_pin)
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
    onVerifyLatestBackup: () -> Unit = {},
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
    onSaveScheduleConfig: ((ScheduleFrequency, Boolean, Boolean, Int, Int) -> Unit)? = null,
    onSaveScheduleWithSkipUnchanged: ((ScheduleFrequency, Boolean, Boolean, Int, Int, Boolean) -> Unit)? = null,
    onSaveScheduleDraft: ((BackupScheduleConfig) -> Unit)? = null,
    onToggleChargingOnly: (Boolean) -> Unit = {},
    onUpdateContentSelection: (BackupContentSelection) -> Unit = {},
    onSelectDateRangePreset: (BackupDateRangePreset) -> Unit = {},
    onDismissCustomDateRangeDialog: () -> Unit = {},
    onApplyCustomDateRange: (Long?, Long?) -> Unit = { _, _ -> },
    onOpenConversationPicker: () -> Unit = {},
    onDismissConversationPicker: () -> Unit = {},
    onRetryLoadConversations: () -> Unit = {},
    onUpdateConversationSearchQuery: (String) -> Unit = {},
    onApplySelectedConversations: (Set<Long>) -> Unit = {},
    onDeleteDriveArchive: (DriveRemoteArchive) -> Unit = {},
    onDeleteSafArchive: (SafArchiveEntry) -> Unit = {},
    onRequestDeleteAllDriveBackups: () -> Unit = {},
    onDismissDeleteAllDriveBackups: () -> Unit = {},
    onConfirmDeleteAllDriveBackups: () -> Unit = {},
    onClickImportXml: () -> Unit = {},
    onClickExportPlaintext: () -> Unit = {},
    canExportRealVault: Boolean = false,
    showVaultPlaintextExportOption: Boolean = true,
    onDismissPlaintextExportDialog: () -> Unit = {},
    onOpenPlaintextConversationPicker: (Boolean) -> Unit = {},
    onDismissPlaintextConversationPicker: () -> Unit = {},
    onRetryLoadPlaintextConversations: () -> Unit = {},
    onUpdatePlaintextConversationSearchQuery: (String) -> Unit = {},
    onApplyPlaintextSelectedConversations: (Set<Long>) -> Unit = {},
    onUpdatePlaintextExportPreview: ((PlaintextExportFormat, Boolean, ExportDateRangeFilter) -> Unit)? = null,
    onUpdatePlaintextExportPreviewWithConversations: (
        (PlaintextExportFormat, Boolean, ExportDateRangeFilter, Set<Long>) -> Unit
    )? = null,
    onConfirmPlaintextExport: (PlaintextExportFormat, Boolean) -> Unit = { _, _ -> },
    onConfirmPlaintextExportWithDateRange: ((PlaintextExportFormat, Boolean, ExportDateRangeFilter) -> Unit)? = null,
    onConfirmPlaintextExportWithOptions: ((PlaintextExportFormat, Boolean, ExportDateRangeFilter, Boolean) -> Unit)? = null,
    onConfirmPlaintextExportWithConversations: (
        (PlaintextExportFormat, Boolean, ExportDateRangeFilter, Boolean, Set<Long>) -> Unit
    )? = null,
    onCancelPlaintextExport: () -> Unit = {},
    onClickRetention: () -> Unit = {},
    onDismissRetentionDialog: () -> Unit = {},
    onUpdateRetention: (Int) -> Unit = {},
    onUpdateRetentionPolicy: ((BackupRetentionMode, Int) -> Unit)? = null,
    onClickSetPassphrase: () -> Unit = {},
    onDismissPassphraseDialog: () -> Unit = {},
    onSavePassphrase: (CharArray) -> Unit = {},
    onClickRecoveryKey: () -> Unit = {},
    onDismissRecoveryKeyDialog: () -> Unit = {},
    onOpenCredentialVerifyDialog: (RestoreUnlockMode) -> Unit = {},
    onDismissCredentialVerifyDialog: () -> Unit = {},
    onClearCredentialVerifyFeedback: () -> Unit = {},
    onVerifyBackupCredential: (BackupUnlockCredential) -> Unit = {},
    recoveryAuthError: String? = null,
    onSetupVaultPinForRecovery: (() -> Unit)? = null,
    onDismissRecoveryAuthError: () -> Unit = {},
    onClickRestoreFile: () -> Unit = {},
    onClickRestoreFolder: () -> Unit = {},
    onDismissSafRestorePicker: () -> Unit = {},
    onSelectSafArchive: (SafArchiveEntry) -> Unit = {},
    onRetrySafRestorePicker: () -> Unit = {},
    onChooseAnotherRestoreFolder: () -> Unit = {},
    onClickRestoreDrive: () -> Unit = {},
    onDismissDriveRestorePicker: () -> Unit = {},
    onSelectDriveArchive: (DriveRemoteArchive) -> Unit = {},
    onRetryDriveRestorePicker: () -> Unit = {},
    onUnlockAndRestore: (BackupUnlockCredential) -> Unit = {},
    onUnlockWithSavedDeviceKey: () -> Unit = {},
    onDismissRestoreUnlock: () -> Unit = {},
    onConfirmRestoreConflict: (Boolean) -> Unit = {},
    onCancelRestoreConflict: () -> Unit = {},
    onUpdateRestorePreviewSelection: (RestoreContentSelection) -> Unit = {},
    onUpdateRestorePreviewConflictPolicy: (Boolean) -> Unit = {},
    onConfirmRestorePreview: () -> Unit = {},
    onCancelRestorePreview: () -> Unit = {},
    onRequestRestorePhonePermission: (() -> Unit)? = null,
    onRequestRestorePreviewUnlockVault: (() -> Unit)? = null,
    suspendRestorePreviewSheet: Boolean = false,
    onDismissRestoreSummary: () -> Unit = {},
    onDismissStatusMessage: () -> Unit = {},
    onRetryFailedOperation: (() -> Unit)? = null,
    onRequestDefaultSmsRole: (() -> Unit)? = null,
    onViewSafArchive: (SafArchiveEntry) -> Unit = {},
    onViewDriveArchive: (DriveRemoteArchive) -> Unit = {},
    onViewPendingRestorePreview: () -> Unit = {},
    onArchiveViewerSearchQueryChange: (String) -> Unit = {},
    onArchiveViewerLoadMoreConversations: () -> Unit = {},
    onArchiveViewerLoadMoreSearchHits: () -> Unit = {},
    onArchiveViewerOpenConversation: (String, String?) -> Unit = { _, _ -> },
    onArchiveViewerLoadMoreMessages: () -> Unit = {},
    onArchiveViewerBackToConversations: () -> Unit = {},
    onArchiveViewerUnlockVault: () -> Unit = {},
    onArchiveViewerRestoreConversation: (String) -> Unit = {},
    onArchiveViewerOpenThreadExportDialog: () -> Unit = {},
    onArchiveViewerDismissThreadExportDialog: () -> Unit = {},
    onArchiveViewerConfirmThreadExport: (PlaintextExportFormat) -> Unit = {},
    onArchiveViewerCancelThreadExport: () -> Unit = {},
    onArchiveViewerDismissThreadExportStatus: () -> Unit = {},
    onRetryArchiveViewer: () -> Unit = {},
    onCloseArchiveViewer: () -> Unit = {},
    onLoadArchiveViewerAttachmentPreview: (suspend (String) -> Bitmap?)? = null,
    otpClipboardAutoClearSeconds: Int = 0,
) {
    var currentSubScreen by rememberSaveable { mutableStateOf(BackupSubScreen.HUB) }
    val scrollState = rememberScrollState()
    LaunchedEffect(state.archiveViewer != null) {
        if (state.archiveViewer != null) {
            currentSubScreen = BackupSubScreen.ARCHIVE_VIEWER
        } else if (currentSubScreen == BackupSubScreen.ARCHIVE_VIEWER) {
            currentSubScreen = BackupSubScreen.HUB
        }
    }
    LaunchedEffect(currentSubScreen) {
        scrollState.scrollTo(0)
    }
    LaunchedEffect(state.statusMessage, state.statusKind, state.failedOperation, recoveryAuthError) {
        if (shouldAutoScrollBackupStatusToTop(recoveryAuthError, state)) {
            scrollState.animateScrollTo(0)
        }
    }

    val handleSubScreenBack: () -> Unit = {
        val viewer = state.archiveViewer
        when {
            viewer != null && viewer.isInThreadReader -> onArchiveViewerBackToConversations()
            viewer != null -> {
                onCloseArchiveViewer()
                currentSubScreen = BackupSubScreen.HUB
            }
            currentSubScreen != BackupSubScreen.HUB -> currentSubScreen = BackupSubScreen.HUB
            else -> onNavigateBack()
        }
    }

    BackHandler(enabled = currentSubScreen != BackupSubScreen.HUB || state.archiveViewer != null) {
        handleSubScreenBack()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                val viewer = state.archiveViewer
                val isThreadReader = viewer != null && viewer.isInThreadReader
                val topBarTitle =
                    when {
                        isThreadReader ->
                            viewer.selectedConversationLabel.ifBlank {
                                viewer.selectedConversationKey.orEmpty()
                            }
                        viewer != null -> BackupSubScreen.ARCHIVE_VIEWER.titleText(state.isDriveSupportedInFlavor)
                        else -> currentSubScreen.titleText(state.isDriveSupportedInFlavor)
                    }
                val topBarSubtitle =
                    if (isThreadReader) {
                        pluralStringResource(
                            R.plurals.backup_scope_conversation_message_count,
                            viewer.threadTotalMessageCount,
                            viewer.threadTotalMessageCount,
                        )
                    } else {
                        null
                    }
                BackupTopBar(
                    title = topBarTitle,
                    subtitle = topBarSubtitle,
                    showEncryptedSubtitle = currentSubScreen == BackupSubScreen.HUB && viewer == null,
                    titleMaxLines = if (isThreadReader) adaptiveMaxLines(standardMaxLines = 1) else Int.MAX_VALUE,
                    titleOverflow = if (isThreadReader) adaptiveTextOverflow() else TextOverflow.Clip,
                    backContentDescription =
                        if (isThreadReader) {
                            stringResource(R.string.backup_viewer_back_to_conversations_cd)
                        } else {
                            stringResource(R.string.backup_top_bar_back_cd)
                        },
                    onNavigateBack = handleSubScreenBack,
                )
            },
        ) { innerPadding ->
            val activeArchiveViewer = state.archiveViewer
            if (activeArchiveViewer != null) {
                BackupArchiveViewerScreen(
                    state = activeArchiveViewer,
                    onSearchQueryChange = onArchiveViewerSearchQueryChange,
                    onLoadMoreConversations = onArchiveViewerLoadMoreConversations,
                    onLoadMoreSearchHits = onArchiveViewerLoadMoreSearchHits,
                    onOpenConversation = onArchiveViewerOpenConversation,
                    onLoadMoreMessages = onArchiveViewerLoadMoreMessages,
                    onRestoreConversation = onArchiveViewerRestoreConversation,
                    onRequestUnlockVault = onArchiveViewerUnlockVault,
                    onOpenThreadExportDialog = onArchiveViewerOpenThreadExportDialog,
                    onDismissThreadExportDialog = onArchiveViewerDismissThreadExportDialog,
                    onConfirmThreadExport = onArchiveViewerConfirmThreadExport,
                    onCancelThreadExport = onArchiveViewerCancelThreadExport,
                    onDismissThreadExportStatus = onArchiveViewerDismissThreadExportStatus,
                    onRetry = onRetryArchiveViewer,
                    onCloseViewer = {
                        onCloseArchiveViewer()
                        currentSubScreen = BackupSubScreen.HUB
                    },
                    otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                    onLoadAttachmentPreview = onLoadArchiveViewerAttachmentPreview,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                )
            } else {
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .verticalScroll(scrollState)
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val staleAlert = state.staleBackupAlert
                    if (staleAlert != null) {
                        StaleBackupWarningBanner(
                            alert = staleAlert,
                            isBusy = state.isBackingUp || state.isVerifyingBackup,
                            onReauthorizeFolder = onChangeSafFolder,
                            onBackUpNow = onBackUpNow,
                        )
                    }

                    val recoveryNotice = state.credentialRecoveryNotice
                    if (recoveryNotice != null) {
                        CredentialRecoveryNoticeBanner(
                            message = recoveryNotice,
                            onViewRecoveryKey = onClickRecoveryKey,
                            onDismiss = onDismissCredentialRecoveryNotice,
                        )
                    }

                    val isRestorePreviewOpen = state.pendingRestorePreview != null && !suspendRestorePreviewSheet
                    if (!recoveryAuthError.isNullOrBlank() && !isRestorePreviewOpen) {
                        BackupRecoveryAuthErrorBanner(
                            errorMessage = recoveryAuthError,
                            onSetupVaultPinForRecovery = onSetupVaultPinForRecovery,
                            onDismiss = onDismissRecoveryAuthError,
                            bannerTestTag = "recovery_auth_error_banner",
                            setupVaultPinButtonTestTag = "backup_setup_vault_pin_btn",
                            dismissButtonTestTag = "recovery_auth_error_dismiss_button",
                        )
                    }

                    if (state.statusMessage != null) {
                        val isErrorStatus = isBackupStatusError(state)
                        val isWarningStatus = !isErrorStatus && state.statusKind == BackupStatusKind.WARNING
                        val isDefaultSmsRoleRecovery =
                            isErrorStatus && state.failedOperation == BackupRetryOperation.RequestDefaultSmsRole
                        val canRetryOperation =
                            isErrorStatus &&
                                canRetryFailedBackupOperation(state) &&
                                (!isDefaultSmsRoleRecovery || onRequestDefaultSmsRole != null)
                        val dismissTextColor =
                            if (isErrorStatus || isWarningStatus) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            }
                        AccessibleStatusBanner(
                            message = state.statusMessage,
                            severity =
                                when {
                                    isErrorStatus -> AccessibleStatusBannerSeverity.Error
                                    isWarningStatus -> AccessibleStatusBannerSeverity.Warning
                                    else -> AccessibleStatusBannerSeverity.Info
                                },
                            leadingIcon = if (isErrorStatus || isWarningStatus) Icons.Filled.Warning else null,
                            modifier =
                                Modifier
                                    .padding(horizontal = 4.dp)
                                    .testTag("status_feedback_text"),
                            actionsContent = {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    TextButton(
                                        onClick = onDismissStatusMessage,
                                        modifier =
                                            Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("status_error_dismiss_button"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.backup_status_dismiss),
                                            color = dismissTextColor,
                                        )
                                    }
                                    if (canRetryOperation) {
                                        TextButton(
                                            onClick = {
                                                if (isDefaultSmsRoleRecovery) {
                                                    onRequestDefaultSmsRole?.invoke()
                                                } else {
                                                    onRetryFailedOperation?.invoke() ?: onBackUpNow()
                                                }
                                            },
                                            modifier =
                                                Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("status_error_retry_button"),
                                        ) {
                                            Text(
                                                text =
                                                    stringResource(
                                                        if (isDefaultSmsRoleRecovery) {
                                                            R.string.backup_status_set_default_sms
                                                        } else {
                                                            R.string.backup_status_retry
                                                        },
                                                    ),
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                fontWeight =
                                                    if (isDefaultSmsRoleRecovery) {
                                                        FontWeight.Bold
                                                    } else {
                                                        FontWeight.SemiBold
                                                    },
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    }

                    when (currentSubScreen) {
                        BackupSubScreen.HUB -> {
                            PrimarySafBackupCard(
                                state = state,
                                onBackUpNow = onBackUpNow,
                                onVerifyLatestBackup = onVerifyLatestBackup,
                                onChangeSafFolder = onChangeSafFolder,
                            )

                            if (state.recentBackupRuns.isNotEmpty()) {
                                RecentBackupHistoryCard(
                                    runs = state.recentBackupRuns,
                                )
                            }

                            BackupRestoreCard(
                                state = state,
                                onClickRestoreFile = onClickRestoreFile,
                                onClickRestoreFolder = onClickRestoreFolder,
                                onClickRestoreDrive = onClickRestoreDrive,
                            )

                            val restoreSummary = state.lastRestoreSummary
                            if (restoreSummary != null) {
                                RestoreSummaryCard(
                                    summary = restoreSummary,
                                    organizationCounts = state.lastRestoreOrganizationCounts,
                                    simRemappingReport = state.lastRestoreSimRemappingReport,
                                    onDismiss = onDismissRestoreSummary,
                                )
                            }

                            BackupHubNavigationSection(
                                state = state,
                                onNavigateToSubScreen = { target -> currentSubScreen = target },
                            )
                        }

                        BackupSubScreen.CLOUD_SYNC_SCHEDULE -> {
                            if (state.isDriveSupportedInFlavor) {
                                OptionalDriveSyncCard(
                                    state = state,
                                    onToggleDriveSync = onToggleDriveSync,
                                    onSelectDriveScope = onSelectDriveScope,
                                    onReconnectDriveOAuth = onReconnectDriveOAuth,
                                )
                            }

                            BackupScheduleAndRetentionSection(
                                state = state,
                                onClickSchedule = onClickSchedule,
                                onClickRetention = onClickRetention,
                                showTitle = state.isDriveSupportedInFlavor,
                            )

                            if (state.isDriveSupportedInFlavor && state.driveStatus.enabled) {
                                OutlinedButton(
                                    onClick = onRequestDeleteAllDriveBackups,
                                    enabled = !state.isDeletingDriveBackups && !state.isBackingUp,
                                    shape = MaterialTheme.shapes.medium,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                                    colors =
                                        ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error,
                                        ),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN),
                                ) {
                                    Text(
                                        text =
                                            if (state.isDeletingDriveBackups) {
                                                stringResource(R.string.backup_deleting_all_cloud_btn)
                                            } else {
                                                stringResource(R.string.backup_delete_all_cloud_btn)
                                            },
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                                if (state.isDeletingDriveBackups) {
                                    AccessibleProgressIndicator(
                                        contentDescription = stringResource(R.string.backup_deleting_all_cloud_progress_cd),
                                        variant = AccessibleProgressIndicatorVariant.Linear,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .testTag("delete_cloud_backups_progress_indicator"),
                                        color = LocalPrivateSmsExtendedColors.current.accentForeground,
                                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    )
                                }
                            }
                        }

                        BackupSubScreen.SECURITY_RECOVERY -> {
                            BackupSecurityAndRecoverySection(
                                onClickSetPassphrase = onClickSetPassphrase,
                                onClickRecoveryKey = onClickRecoveryKey,
                                onClickVerifyCredentials = {
                                    onOpenCredentialVerifyDialog(RestoreUnlockMode.PASSPHRASE)
                                },
                                showTitle = false,
                            )
                        }

                        BackupSubScreen.CONTENT_SELECTION -> {
                            BackupContentSelectionCard(
                                selection = state.contentSelection,
                                onUpdateSelection = onUpdateContentSelection,
                                preBackupEstimate = state.preBackupEstimate,
                                isCalculatingEstimate = state.isCalculatingEstimate,
                                preBackupEstimateError = state.preBackupEstimateError,
                                onSelectDateRangePreset = onSelectDateRangePreset,
                                onOpenConversationPicker = onOpenConversationPicker,
                                showTitle = false,
                            )
                        }

                        BackupSubScreen.IMPORT_EXPORT -> {
                            BackupImportAndPlaintextExportCard(
                                isImportingXml = state.isImportingXml,
                                xmlImportProgressLabel = state.xmlImportProgressLabel,
                                isExportingPlaintext = state.isExportingPlaintext,
                                plaintextExportProgressLabel = state.plaintextExportProgressLabel,
                                onClickImportXml = onClickImportXml,
                                onClickExportPlaintext = onClickExportPlaintext,
                                onCancelPlaintextExport = onCancelPlaintextExport,
                                showTitle = false,
                            )
                        }

                        BackupSubScreen.ARCHIVE_VIEWER -> Unit
                    }
                }
            }
        }

        if (state.showSafRestorePickerSheet) {
            SafRestorePickerBottomSheet(
                archives = state.safLocalArchives,
                isLoading = state.isLoadingSafArchives,
                errorMessage = state.safArchivePickerError,
                onDismiss = onDismissSafRestorePicker,
                onContinueWithArchive = onSelectSafArchive,
                onViewArchive = onViewSafArchive,
                onRetry = onRetrySafRestorePicker,
                onChooseAnotherFolder = onChooseAnotherRestoreFolder,
                onDeleteArchive = onDeleteSafArchive,
            )
        }

        if (state.showDriveRestorePickerSheet && state.isDriveSupportedInFlavor) {
            DriveRestorePickerBottomSheet(
                archives = state.driveRemoteArchives,
                isLoading = state.isLoadingDriveArchives,
                errorMessage = state.driveArchivePickerError,
                onDismiss = onDismissDriveRestorePicker,
                onContinueWithArchive = onSelectDriveArchive,
                onViewArchive = onViewDriveArchive,
                onRetry = onRetryDriveRestorePicker,
                onRestoreLocalInstead = {
                    onDismissDriveRestorePicker()
                    onClickRestoreFile()
                },
                onDeleteArchive = onDeleteDriveArchive,
            )
        }

        if (state.showConversationPickerSheet) {
            BackupConversationPickerSheet(
                conversations = state.availableConversations,
                selectedThreadIds = state.contentSelection.includedThreadIds,
                searchQuery = state.conversationSearchQuery,
                isLoading = state.isLoadingConversations,
                errorMessage = state.conversationLoadError,
                onRetry = onRetryLoadConversations,
                onUpdateSearchQuery = onUpdateConversationSearchQuery,
                onApplySelection = onApplySelectedConversations,
                onDismiss = onDismissConversationPicker,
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

    if (state.showCustomDateRangeDialog) {
        BackupCustomDateRangeDialog(
            initialStartEpochMs = state.contentSelection.customDateRangeStartEpochMs,
            initialEndEpochMs = state.contentSelection.customDateRangeEndEpochMs,
            onDismiss = onDismissCustomDateRangeDialog,
            onApply = onApplyCustomDateRange,
        )
    }

    if (state.showAppDataKeystoreWarningDialog) {
        PrivateSmsAlertDialog(
            onDismissRequest = onDismissAppDataKeystoreWarning,
            icon = {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            },
            title = stringResource(R.string.backup_appdata_warning_title),
            text = {
                Text(stringResource(R.string.backup_appdata_warning_body))
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmAppDataKeystoreWarning,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("confirm_appdata_lockin_btn"),
                ) {
                    Text(stringResource(R.string.backup_appdata_confirm_btn))
                }
            },
            dismissButton = {
                PrivateSmsPrimaryButton(
                    onClick = onDismissAppDataKeystoreWarning,
                    modifier = Modifier.testTag("keep_visible_drive_file_btn"),
                ) {
                    Text(stringResource(R.string.backup_appdata_keep_visible_btn))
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
        val context = LocalContext.current
        val clipboardLabel = stringResource(R.string.backup_recovery_key_clipboard_label)
        var recoveryKeyCopied by remember(state.printableRecoveryKey) { mutableStateOf(false) }
        FlagSecureScreenEffect(enabled = true)
        PrivateSmsAlertDialog(
            onDismissRequest = onDismissRecoveryKeyDialog,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = stringResource(R.string.backup_recovery_key_dialog_title),
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.backup_recovery_key_dialog_body),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.small,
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
                    if (recoveryKeyCopied) {
                        Text(
                            text = stringResource(R.string.backup_recovery_key_copied_feedback),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier =
                                Modifier
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .testTag("recovery_key_copied_feedback"),
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (copySensitiveTextToClipboard(context, clipboardLabel, state.printableRecoveryKey)) {
                            recoveryKeyCopied = true
                        }
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("copy_recovery_key_btn"),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (recoveryKeyCopied) {
                                    R.string.backup_recovery_key_copied
                                } else {
                                    R.string.backup_recovery_key_copy
                                },
                            ),
                    )
                }
            },
            confirmButton = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            onDismissRecoveryKeyDialog()
                            onOpenCredentialVerifyDialog(RestoreUnlockMode.RECOVERY_KEY)
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("confirm_recovery_key_btn"),
                    ) {
                        Text(stringResource(R.string.backup_recovery_key_confirm_action))
                    }
                    TextButton(
                        onClick = onDismissRecoveryKeyDialog,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.backup_done))
                    }
                }
            },
        )
    }

    if (state.showCredentialVerifyDialog) {
        VerifyBackupCredentialSheet(
            initialMode = state.credentialVerifyInitialMode,
            isVerifying = state.isVerifyingCredential,
            verificationStatus = state.credentialVerifyStatus,
            errorMessage = state.credentialVerifyError,
            onClearFeedback = onClearCredentialVerifyFeedback,
            onDismiss = onDismissCredentialVerifyDialog,
            onVerify = onVerifyBackupCredential,
        )
    }

    if (state.showScheduleDialog) {
        BackupScheduleDialog(
            scheduleConfig = state.scheduleConfig,
            isDriveSupportedInFlavor = state.isDriveSupportedInFlavor,
            isDriveSyncEnabled = state.driveStatus.enabled,
            onDismiss = onDismissScheduleDialog,
            onSaveSchedule = { frequency, chargingOnly, wifiOnly, hourOfDay, minute ->
                if (onSaveScheduleConfig != null) {
                    onSaveScheduleConfig(frequency, wifiOnly, chargingOnly, hourOfDay, minute)
                } else {
                    if (chargingOnly != state.scheduleConfig.chargingOnly) {
                        onToggleChargingOnly(chargingOnly)
                    }
                    onUpdateSchedule(frequency, wifiOnly)
                }
            },
            onSaveScheduleWithSkipUnchanged =
                onSaveScheduleWithSkipUnchanged?.let { callback ->
                    { frequency, chargingOnly, wifiOnly, hourOfDay, minute, skipUnchanged ->
                        callback(frequency, wifiOnly, chargingOnly, hourOfDay, minute, skipUnchanged)
                    }
                },
            onSaveScheduleDraft = onSaveScheduleDraft,
        )
    }

    if (state.showRetentionDialog) {
        BackupRetentionDialog(
            scheduleConfig = state.scheduleConfig,
            showDriveRetentionHint = state.isDriveSupportedInFlavor && state.driveStatus.enabled,
            onDismiss = onDismissRetentionDialog,
            onSelectCount = { count ->
                if (onUpdateRetentionPolicy != null) {
                    onUpdateRetentionPolicy(BackupRetentionMode.COUNT, count)
                } else {
                    onUpdateRetention(count)
                }
            },
            onSelectDays = { days ->
                onUpdateRetentionPolicy?.invoke(BackupRetentionMode.DAYS, days)
            },
        )
    }

    val pendingRestore = state.pendingRestoreConfirmation
    if (pendingRestore != null) {
        PrivateSmsAlertDialog(
            onDismissRequest = onCancelRestoreConflict,
            title = stringResource(R.string.backup_restore_conflict_title),
            text = {
                Text(
                    stringResource(
                        R.string.backup_restore_conflict_body,
                        pendingRestore.conflictingMessageCount,
                        pendingRestore.totalArchiveMessages,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onConfirmRestoreConflict(true) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("confirm_overwrite_restore_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_conflict_overwrite))
                }
            },
            dismissButton = {
                PrivateSmsPrimaryButton(
                    onClick = { onConfirmRestoreConflict(false) },
                    modifier = Modifier.testTag("merge_keep_existing_btn"),
                ) {
                    Text(stringResource(R.string.backup_restore_conflict_merge))
                }
            },
        )
    }
    val pendingPreview = state.pendingRestorePreview
    if (pendingPreview != null && !suspendRestorePreviewSheet) {
        RestorePreviewBottomSheet(
            pending = pendingPreview,
            isRestoring = state.isRestoring,
            onSelectionChange = onUpdateRestorePreviewSelection,
            onConflictPolicyChange = onUpdateRestorePreviewConflictPolicy,
            onConfirmRestore = onConfirmRestorePreview,
            onViewBackup = onViewPendingRestorePreview,
            onDismiss = onCancelRestorePreview,
            onRequestPhoneStatePermission = onRequestRestorePhonePermission,
            onRequestUnlockVault = onRequestRestorePreviewUnlockVault,
            isVaultUnlocked = canExportRealVault,
            showProtectedVaultNotice = showVaultPlaintextExportOption,
            vaultAuthError = recoveryAuthError,
            onSetupVaultPinForRecovery = onSetupVaultPinForRecovery,
            onDismissVaultAuthError = onDismissRecoveryAuthError,
        )
    }
    if (state.showDeleteAllDriveDialog && state.isDriveSupportedInFlavor) {
        DeleteAllCloudBackupsDialog(
            scopeMode = state.driveStatus.scopeMode,
            onDismiss = onDismissDeleteAllDriveBackups,
            onConfirm = onConfirmDeleteAllDriveBackups,
        )
    }

    if (state.showPlaintextExportDialog) {
        PlaintextExportConfirmationDialog(
            onDismiss = onDismissPlaintextExportDialog,
            onConfirm = { format, includeVaultAndTrash, dateRange, includeMmsMedia ->
                when {
                    onConfirmPlaintextExportWithOptions != null ->
                        onConfirmPlaintextExportWithOptions(format, includeVaultAndTrash, dateRange, includeMmsMedia)
                    onConfirmPlaintextExportWithDateRange != null ->
                        onConfirmPlaintextExportWithDateRange(format, includeVaultAndTrash, dateRange)
                    else ->
                        onConfirmPlaintextExport(format, includeVaultAndTrash)
                }
            },
            canExportRealVault = canExportRealVault,
            showVaultExportControls = showVaultPlaintextExportOption,
            matchedMessageCount = state.plaintextExportPreviewCount,
            isCountingMatches = state.isCountingPlaintextExportMatches,
            onPreviewCriteriaChanged = onUpdatePlaintextExportPreview,
            selectedThreadIds = state.plaintextExportIncludedThreadIds,
            onOpenConversationPicker = onOpenPlaintextConversationPicker,
            onPreviewCriteriaWithConversationsChanged = onUpdatePlaintextExportPreviewWithConversations,
            onConfirmWithConversations = onConfirmPlaintextExportWithConversations,
        )
    }

    if (state.showPlaintextConversationPickerSheet) {
        BackupConversationPickerSheet(
            conversations = state.plaintextAvailableConversations,
            selectedThreadIds = state.plaintextExportIncludedThreadIds,
            searchQuery = state.plaintextConversationSearchQuery,
            isLoading = state.isLoadingPlaintextConversations,
            errorMessage = state.plaintextConversationLoadError,
            onRetry = onRetryLoadPlaintextConversations,
            onUpdateSearchQuery = onUpdatePlaintextConversationSearchQuery,
            onApplySelection = onApplyPlaintextSelectedConversations,
            onDismiss = onDismissPlaintextConversationPicker,
            subtitleRes = R.string.backup_export_plaintext_conversation_picker_subtitle,
            tags = PlaintextExportConversationPickerTags,
        )
    }
}

internal data class PendingPlaintextExportRequest(
    val format: PlaintextExportFormat,
    val includeVaultAndTrash: Boolean,
    val dateRange: ExportDateRangeFilter,
    val includeMmsMedia: Boolean = true,
    val includedThreadIds: Set<Long> = emptySet(),
)

private const val PLAINTEXT_EXPORT_FORMAT_INDEX = 0
private const val PLAINTEXT_EXPORT_INCLUDE_VAULT_INDEX = 1
private const val PLAINTEXT_EXPORT_PRESET_INDEX = 2
private const val PLAINTEXT_EXPORT_START_INDEX = 3
private const val PLAINTEXT_EXPORT_END_INDEX = 4
private const val PLAINTEXT_EXPORT_INCLUDE_MMS_INDEX = 5
private const val PLAINTEXT_EXPORT_THREAD_IDS_INDEX = 6

internal val PendingPlaintextExportRequestSaver: Saver<PendingPlaintextExportRequest?, Any> =
    listSaver(
        save = { request ->
            if (request == null) {
                emptyList()
            } else {
                listOf(
                    request.format.name,
                    request.includeVaultAndTrash,
                    request.dateRange.preset.name,
                    request.dateRange.startEpochMs,
                    request.dateRange.endEpochMs,
                    request.includeMmsMedia,
                    request.includedThreadIds.toLongArray(),
                )
            }
        },
        restore = { restored -> restorePendingPlaintextExportRequest(restored) },
    )

private fun restorePendingPlaintextExportRequest(restored: List<Any?>): PendingPlaintextExportRequest? {
    if (restored.isEmpty()) return null
    val formatName = restored.getOrNull(PLAINTEXT_EXPORT_FORMAT_INDEX) as? String ?: return null
    val format = PlaintextExportFormat.entries.firstOrNull { it.name == formatName } ?: return null
    val includeVaultAndTrash = restored.getOrNull(PLAINTEXT_EXPORT_INCLUDE_VAULT_INDEX) as? Boolean ?: return null
    val presetName = restored.getOrNull(PLAINTEXT_EXPORT_PRESET_INDEX) as? String
    val preset =
        presetName?.let { name -> ExportDateRangePreset.entries.firstOrNull { it.name == name } }
            ?: ExportDateRangePreset.ALL_MESSAGES
    val startEpochMs = restored.getOrNull(PLAINTEXT_EXPORT_START_INDEX) as? Long
    val endEpochMs = restored.getOrNull(PLAINTEXT_EXPORT_END_INDEX) as? Long
    val includeMmsMedia = restored.getOrNull(PLAINTEXT_EXPORT_INCLUDE_MMS_INDEX) as? Boolean ?: true
    val includedThreadIds = (restored.getOrNull(PLAINTEXT_EXPORT_THREAD_IDS_INDEX) as? LongArray)?.toSet().orEmpty()
    return PendingPlaintextExportRequest(
        format = format,
        includeVaultAndTrash = includeVaultAndTrash,
        dateRange =
            ExportDateRangeFilter(
                preset = preset,
                startEpochMs = startEpochMs,
                endEpochMs = endEpochMs,
            ),
        includeMmsMedia = includeMmsMedia,
        includedThreadIds = includedThreadIds,
    )
}

private const val ARCHIVE_EXPORT_CONVERSATION_KEY_INDEX = 0
private const val ARCHIVE_EXPORT_CONVERSATION_LABEL_INDEX = 1
private const val ARCHIVE_EXPORT_FORMAT_INDEX = 2
private const val ARCHIVE_EXPORT_INCLUDE_PROTECTED_INDEX = 3
private const val ARCHIVE_EXPORT_GENERATION_INDEX = 4
private const val ARCHIVE_EXPORT_SUGGESTED_FILENAME_INDEX = 5

internal val PendingArchiveViewerThreadExportRequestSaver: Saver<PendingArchiveViewerThreadExportRequest?, Any> =
    listSaver(
        save = { request ->
            if (request == null) {
                emptyList()
            } else {
                listOf(
                    request.conversationKey,
                    request.conversationLabel,
                    request.format.name,
                    request.includeProtected,
                    request.generation,
                    request.suggestedFileName,
                )
            }
        },
        restore = { restored -> restorePendingArchiveViewerThreadExportRequest(restored) },
    )

private fun restorePendingArchiveViewerThreadExportRequest(restored: List<Any?>): PendingArchiveViewerThreadExportRequest? {
    if (restored.isEmpty()) return null
    val conversationKey = restored.getOrNull(ARCHIVE_EXPORT_CONVERSATION_KEY_INDEX) as? String ?: return null
    val conversationLabel = restored.getOrNull(ARCHIVE_EXPORT_CONVERSATION_LABEL_INDEX) as? String ?: return null
    val formatName = restored.getOrNull(ARCHIVE_EXPORT_FORMAT_INDEX) as? String ?: return null
    val format = PlaintextExportFormat.entries.firstOrNull { it.name == formatName } ?: return null
    val includeProtected = restored.getOrNull(ARCHIVE_EXPORT_INCLUDE_PROTECTED_INDEX) as? Boolean ?: return null
    val generation = restored.getOrNull(ARCHIVE_EXPORT_GENERATION_INDEX) as? Long ?: return null
    val suggestedFileName = restored.getOrNull(ARCHIVE_EXPORT_SUGGESTED_FILENAME_INDEX) as? String ?: return null
    return PendingArchiveViewerThreadExportRequest(
        conversationKey = conversationKey,
        conversationLabel = conversationLabel,
        format = format,
        includeProtected = includeProtected,
        generation = generation,
        suggestedFileName = suggestedFileName,
    )
}

internal fun canRetryFailedBackupOperation(state: BackupSettingsUiState): Boolean =
    when (val op = state.failedOperation) {
        BackupRetryOperation.LocalBackup,
        null,
        BackupRetryOperation.VerifyLatestBackup,
        is BackupRetryOperation.SafRestore,
        is BackupRetryOperation.SafDeleteArchive,
        -> canRetryLocalOrSafBackupOperation(state, op)
        BackupRetryOperation.Restore -> !state.isRestoring
        BackupRetryOperation.PlaintextExport,
        BackupRetryOperation.XmlImport,
        -> !state.isExportingPlaintext && !state.isImportingXml
        BackupRetryOperation.RequestDefaultSmsRole -> !state.isRestoring && !state.isImportingXml
        else -> canRetryDriveBackupOperation(state, op)
    }

private fun canRetryLocalOrSafBackupOperation(
    state: BackupSettingsUiState,
    operation: BackupRetryOperation?,
): Boolean =
    when (operation) {
        BackupRetryOperation.LocalBackup,
        null,
        -> state.safFolder?.hasPersistedReadWritePermission == true && !state.isBackingUp
        BackupRetryOperation.VerifyLatestBackup ->
            state.safFolder?.hasPersistedReadWritePermission == true &&
                !state.isBackingUp &&
                !state.isVerifyingBackup
        is BackupRetryOperation.SafRestore -> !state.isRestoring && !state.isLoadingSafArchives
        is BackupRetryOperation.SafDeleteArchive -> !state.isDeletingSafBackups
        else -> false
    }

private fun canRetryDriveBackupOperation(
    state: BackupSettingsUiState,
    operation: BackupRetryOperation,
): Boolean {
    if (!state.isDriveSupportedInFlavor) return false
    return when (operation) {
        BackupRetryOperation.DriveSync -> !state.isBackingUp
        BackupRetryOperation.DriveRestorePicker -> !state.isLoadingDriveArchives
        BackupRetryOperation.DriveRestore -> !state.isRestoring && !state.isLoadingDriveArchives
        BackupRetryOperation.DriveDeleteAll,
        is BackupRetryOperation.DriveDeleteArchive,
        -> !state.isDeletingDriveBackups
        else -> false
    }
}

@Composable
private fun BackupRetentionDialog(
    scheduleConfig: BackupScheduleConfig,
    showDriveRetentionHint: Boolean,
    onDismiss: () -> Unit,
    onSelectCount: (Int) -> Unit,
    onSelectDays: (Int) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.backup_retention_dialog_title),
        text = {
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SectionHeader(
                    title = stringResource(R.string.backup_retention_section_count),
                    style = MaterialTheme.typography.labelMedium,
                    color = extendedColors.subtleText,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                listOf(5, 10, 20).forEach { count ->
                    val isSelected =
                        scheduleConfig.retentionMode == BackupRetentionMode.COUNT &&
                            scheduleConfig.keepLastN == count
                    RetentionOptionRow(
                        label = stringResource(R.string.backup_retention_keep_last, count),
                        isSelected = isSelected,
                        testTag = "retention_option_$count",
                        onClick = { onSelectCount(count) },
                    )
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                SectionHeader(
                    title = stringResource(R.string.backup_retention_section_age),
                    style = MaterialTheme.typography.labelMedium,
                    color = extendedColors.subtleText,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                listOf(7, 30, 90).forEach { days ->
                    val isSelected =
                        scheduleConfig.retentionMode == BackupRetentionMode.DAYS &&
                            scheduleConfig.maxAgeDays == days
                    RetentionOptionRow(
                        label = stringResource(R.string.backup_retention_keep_days, days),
                        isSelected = isSelected,
                        testTag = "retention_days_option_$days",
                        onClick = { onSelectDays(days) },
                    )
                }
                val safetyNote =
                    if (showDriveRetentionHint) {
                        stringResource(R.string.backup_retention_safety_note_with_drive)
                    } else {
                        stringResource(R.string.backup_retention_safety_note_local)
                    }
                Text(
                    text = safetyNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = extendedColors.subtleText,
                    modifier =
                        Modifier
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("retention_safety_note"),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.backup_close))
            }
        },
    )
}

@Composable
private fun RetentionOptionRow(
    label: String,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .selectable(
                    selected = isSelected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color =
                if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        if (isSelected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private val ScheduleFrequencySaver: Saver<ScheduleFrequency, String> =
    Saver(
        save = { it.name },
        restore = { name -> ScheduleFrequency.entries.firstOrNull { it.name == name } ?: ScheduleFrequency.MANUAL },
    )

@Composable
internal fun BackupScheduleDialog(
    scheduleConfig: BackupScheduleConfig,
    isDriveSupportedInFlavor: Boolean,
    isDriveSyncEnabled: Boolean = true,
    onDismiss: () -> Unit,
    onSaveSchedule: (ScheduleFrequency, Boolean, Boolean, Int, Int) -> Unit,
    is24Hour: Boolean = DateFormat.is24HourFormat(LocalContext.current),
    onSaveScheduleWithSkipUnchanged: ((ScheduleFrequency, Boolean, Boolean, Int, Int, Boolean) -> Unit)? = null,
    onSaveScheduleDraft: ((BackupScheduleConfig) -> Unit)? = null,
) {
    var draftFrequency by rememberSaveable(scheduleConfig, stateSaver = ScheduleFrequencySaver) {
        mutableStateOf(scheduleConfig.frequency)
    }
    var draftChargingOnly by rememberSaveable(scheduleConfig) { mutableStateOf(scheduleConfig.chargingOnly) }
    var draftRequiresBatteryNotLow by rememberSaveable(scheduleConfig) {
        mutableStateOf(scheduleConfig.requiresBatteryNotLow)
    }
    var draftRequiresDeviceIdle by rememberSaveable(scheduleConfig) {
        mutableStateOf(scheduleConfig.requiresDeviceIdle)
    }
    var draftWifiOnly by rememberSaveable(scheduleConfig) { mutableStateOf(scheduleConfig.wifiOnlyForDriveMirror) }
    var draftHourOfDay by rememberSaveable(scheduleConfig) { mutableIntStateOf(scheduleConfig.hourOfDay) }
    var draftMinute by rememberSaveable(scheduleConfig) { mutableIntStateOf(scheduleConfig.minute) }
    var draftDayOfWeek by rememberSaveable(scheduleConfig) {
        mutableIntStateOf(
            scheduleConfig.dayOfWeek.coerceIn(
                BackupScheduleConfig.MIN_DAY_OF_WEEK,
                BackupScheduleConfig.MAX_DAY_OF_WEEK,
            ),
        )
    }
    var draftSkipUnchanged by rememberSaveable(scheduleConfig) {
        mutableStateOf(scheduleConfig.skipScheduledIfUnchanged)
    }
    var showTimePickerDialog by rememberSaveable { mutableStateOf(false) }
    var showDiscardConfirmDialog by rememberSaveable(scheduleConfig) { mutableStateOf(false) }
    val draftConfig =
        scheduleConfig.copy(
            frequency = draftFrequency,
            hourOfDay = draftHourOfDay,
            minute = draftMinute,
            chargingOnly = draftChargingOnly,
            requiresBatteryNotLow = draftRequiresBatteryNotLow,
            requiresDeviceIdle = draftRequiresDeviceIdle,
            wifiOnlyForDriveMirror = draftWifiOnly,
            skipScheduledIfUnchanged = draftSkipUnchanged,
            dayOfWeek = draftDayOfWeek,
        )
    val hasUnsavedChanges = draftConfig != scheduleConfig
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirmDialog = true
        } else {
            onDismiss()
        }
    }

    PrivateSmsAlertDialog(
        onDismissRequest = requestDismiss,
        title = stringResource(R.string.backup_schedule_dialog_title),
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ScheduleFrequency.entries.forEach { freq ->
                        val isSelected = draftFrequency == freq
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = { draftFrequency = freq },
                                    ).padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("schedule_freq_${freq.name.lowercase(Locale.ROOT)}"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(freq.labelRes()),
                                style = MaterialTheme.typography.labelLarge,
                                color =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                if (draftFrequency == ScheduleFrequency.WEEKLY) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                    BackupScheduleWeekdaySelector(
                        selectedDayOfWeek = draftDayOfWeek,
                        onSelectDayOfWeek = { draftDayOfWeek = it },
                    )
                }

                if (draftFrequency != ScheduleFrequency.MANUAL) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

                    FlowRow(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(MaterialTheme.shapes.small)
                                .clickable(role = Role.Button) { showTimePickerDialog = true }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("schedule_time_row"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.backup_schedule_time_label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text =
                                    formatBackupScheduleTime(
                                        hourOfDay = draftHourOfDay,
                                        minute = draftMinute,
                                        is24Hour = is24Hour,
                                        locale = LocalLocale.current.platformLocale,
                                    ),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

                    BackupScheduleConstraintsSection(
                        chargingOnly = draftChargingOnly,
                        onChargingOnlyChange = { draftChargingOnly = it },
                        requiresBatteryNotLow = draftRequiresBatteryNotLow,
                        onRequiresBatteryNotLowChange = { draftRequiresBatteryNotLow = it },
                        requiresDeviceIdle = draftRequiresDeviceIdle,
                        onRequiresDeviceIdleChange = { draftRequiresDeviceIdle = it },
                        skipUnchanged = draftSkipUnchanged,
                        onSkipUnchangedChange = { draftSkipUnchanged = it },
                        isDriveSupportedInFlavor = isDriveSupportedInFlavor,
                        isDriveSyncEnabled = isDriveSyncEnabled,
                    )
                }

                if (isDriveSupportedInFlavor && isDriveSyncEnabled) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

                    PrivateSmsToggleRow(
                        title = stringResource(R.string.backup_schedule_wifi_only_title),
                        subtitle = stringResource(R.string.backup_schedule_wifi_only_subtitle),
                        checked = draftWifiOnly,
                        onCheckedChange = { draftWifiOnly = it },
                        modifier =
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .testTag("schedule_wifi_only_switch"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    dispatchScheduleDialogSave(
                        draftConfig = draftConfig,
                        onSaveSchedule = onSaveSchedule,
                        onSaveScheduleWithSkipUnchanged = onSaveScheduleWithSkipUnchanged,
                        onSaveScheduleDraft = onSaveScheduleDraft,
                    )
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("schedule_save_btn"),
            ) {
                Text(stringResource(R.string.backup_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("schedule_cancel_btn"),
            ) {
                Text(stringResource(R.string.backup_cancel))
            }
        },
    )

    if (showTimePickerDialog) {
        MySmsTimePickerModal(
            initialHour = draftHourOfDay,
            initialMinute = draftMinute,
            onDismiss = { showTimePickerDialog = false },
            onConfirmTime = { hour, minute ->
                draftHourOfDay = hour
                draftMinute = minute
                showTimePickerDialog = false
            },
            title = stringResource(R.string.backup_schedule_time_picker_title),
            confirmLabel = stringResource(R.string.backup_schedule_time_picker_confirm),
            dismissLabel = stringResource(R.string.backup_cancel),
            modalTestTag = "schedule_time_picker_dialog",
            confirmTestTag = "schedule_time_picker_confirm_btn",
            dismissTestTag = "schedule_time_picker_cancel_btn",
        )
    }

    if (showDiscardConfirmDialog && hasUnsavedChanges) {
        UnsavedChangesDiscardDialog(
            onConfirmDiscard = {
                showDiscardConfirmDialog = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirmDialog = false },
        )
    }
}

@Composable
internal fun BackupTopBar(
    title: String,
    showEncryptedSubtitle: Boolean,
    onNavigateBack: () -> Unit,
    subtitle: String? = null,
    titleMaxLines: Int = Int.MAX_VALUE,
    titleOverflow: TextOverflow = TextOverflow.Clip,
    backContentDescription: String = stringResource(R.string.backup_top_bar_back_cd),
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        ScreenTopBar(
            title = title,
            subtitle = if (showEncryptedSubtitle) null else subtitle,
            titleStyle = MaterialTheme.typography.titleLarge,
            titleColor = MaterialTheme.colorScheme.onSurface,
            titleMaxLines = titleMaxLines,
            titleOverflow = titleOverflow,
            titleTestTag = BackupHubTestTags.TOP_BAR_TITLE,
            subtitleMaxLines = adaptiveMaxLines(standardMaxLines = 1),
            subtitleOverflow = adaptiveTextOverflow(),
            onNavigateBack = onNavigateBack,
            backContentDescription = backContentDescription,
            backButtonTestTag = BackupHubTestTags.TOP_BAR_BACK_BUTTON,
            leadingSpacing = 4.dp,
            subtitleContent =
                if (showEncryptedSubtitle) {
                    {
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
                                text = stringResource(R.string.backup_top_bar_encrypted_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                } else {
                    null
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
    onVerifyLatestBackup: () -> Unit,
    onChangeSafFolder: () -> Unit,
) {
    val saf = state.safFolder
    val isSafActive = saf != null && saf.hasPersistedReadWritePermission

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("primary_saf_card"),
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, top = 6.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    SectionHeader(
                        title = stringResource(R.string.backup_primary_folder_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = titleModifier,
                    )
                },
                trailingContent = {
                    TextButton(
                        onClick = onChangeSafFolder,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("change_saf_folder_btn"),
                    ) {
                        Text(
                            text =
                                if (saf == null) {
                                    stringResource(R.string.backup_choose_folder)
                                } else {
                                    stringResource(R.string.backup_change_folder)
                                },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                },
            )

            // Status Pill Badge
            SafFolderStatusBadge(saf = saf, isSafActive = isSafActive)

            // Folder Path Box
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.small,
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
                        text = saf?.formattedFolderLabel ?: stringResource(R.string.backup_saf_no_folder_selected),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f).testTag("saf_folder_path_text"),
                    )
                }
            }

            val extendedColors = LocalPrivateSmsExtendedColors.current
            Text(
                text = state.lastVerifiedLabel,
                style = MaterialTheme.typography.bodySmall,
                color = extendedColors.subtleText,
                modifier = Modifier.testTag("saf_metadata_text"),
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsPrimaryButton(
                    onClick = onBackUpNow,
                    enabled = isSafActive && !state.isBackingUp && !state.isVerifyingBackup,
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier =
                        Modifier
                            .testTag("backup_now_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Backup,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text =
                            if (state.isBackingUp) {
                                stringResource(R.string.backup_now_in_progress)
                            } else {
                                stringResource(R.string.backup_now_button)
                            },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                OutlinedButton(
                    onClick = onVerifyLatestBackup,
                    enabled = isSafActive && !state.isBackingUp && !state.isVerifyingBackup,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, extendedColors.controlBorder),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("verify_latest_backup_btn"),
                ) {
                    Text(
                        text =
                            if (state.isVerifyingBackup) {
                                stringResource(R.string.backup_verify_latest_in_progress)
                            } else {
                                stringResource(R.string.backup_verify_latest_button)
                            },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            if (state.isBackingUp || state.isVerifyingBackup) {
                PrimarySafBackupProgressSection(
                    isVerifyingBackup = state.isVerifyingBackup,
                    backupProgressLabel = state.backupProgressLabel,
                )
            }
        }
    }
}

@Composable
private fun PrimarySafBackupProgressSection(
    isVerifyingBackup: Boolean,
    backupProgressLabel: String?,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val progressContentDescription =
        if (isVerifyingBackup) {
            stringResource(R.string.backup_verify_latest_progress_cd)
        } else {
            stringResource(R.string.backup_now_progress_cd)
        }
    val progressStageLabel =
        backupProgressLabel
            ?: if (isVerifyingBackup) {
                stringResource(R.string.backup_progress_verifying_latest)
            } else {
                stringResource(R.string.backup_progress_creating_encrypted)
            }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AccessibleProgressIndicator(
            contentDescription = progressContentDescription,
            variant = AccessibleProgressIndicatorVariant.Linear,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("backup_progress_indicator"),
            color = extendedColors.accentForeground,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
        Text(
            text = progressStageLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(BackupHubTestTags.BACKUP_PROGRESS_STAGE_LABEL),
        )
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
    val canToggleDrive = state.isDriveSupportedInFlavor && !state.isAuthorizingDrive

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("optional_drive_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.backup_drive_sync_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            PrivateSmsToggleRow(
                title = stringResource(R.string.backup_drive_sync_toggle_title),
                subtitle = stringResource(R.string.backup_drive_sync_subtitle),
                checked = driveEnabled,
                onCheckedChange = onToggleDriveSync,
                enabled = canToggleDrive,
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
                modifier =
                    Modifier
                        .clip(MaterialTheme.shapes.small)
                        .testTag("drive_sync_switch"),
            )

            if (state.isAuthorizingDrive) {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.backup_drive_authorizing_progress_cd),
                    variant = AccessibleProgressIndicatorVariant.Linear,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("drive_auth_progress_indicator"),
                    color = LocalPrivateSmsExtendedColors.current.accentForeground,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
                        enabled = driveEnabled && !state.isAuthorizingDrive,
                        onClick = { onSelectDriveScope(mode) },
                    )
                }
            }

            val alert = state.driveBannerAlert
            if (alert != null) {
                val alertMessage =
                    if (alert.healthState == DriveTokenHealthState.EXPIRING_SOON && alert.remainingDays != null) {
                        pluralStringResource(
                            R.plurals.backup_drive_token_expiring_soon,
                            alert.remainingDays,
                            alert.remainingDays,
                        )
                    } else {
                        alert.message
                    }
                AccessibleStatusBanner(
                    message = alertMessage,
                    severity = AccessibleStatusBannerSeverity.Warning,
                    leadingIcon = Icons.Filled.Warning,
                    modifier = Modifier.testTag("drive_oauth_warning_banner"),
                    hasInteractiveTrailingContent = true,
                    trailingContent = {
                        TextButton(
                            onClick = onReconnectDriveOAuth,
                            enabled = !state.isAuthorizingDrive,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("drive_reconnect_btn"),
                        ) {
                            Text(
                                text = stringResource(alert.actionLabelRes),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    },
                )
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
    val title =
        when (mode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> stringResource(R.string.backup_drive_scope_visible_title)
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> stringResource(R.string.backup_drive_scope_hidden_title)
        }
    val subtitle =
        when (mode) {
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> stringResource(R.string.backup_drive_scope_visible_subtitle)
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> stringResource(R.string.backup_drive_scope_hidden_subtitle)
        }
    SelectableRadioRow(
        title = title,
        subtitle = subtitle,
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.testTag(rowTag),
    )
}

@Composable
private fun CredentialRecoveryNoticeBanner(
    message: String,
    onViewRecoveryKey: () -> Unit,
    onDismiss: () -> Unit,
) {
    AccessibleStatusBanner(
        message = message,
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Filled.Warning,
        modifier = Modifier.testTag("credential_recovery_notice_banner"),
        actionsContent = {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("recovery_notice_dismiss_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.backup_status_dismiss),
                        color = MaterialTheme.colorScheme.onErrorContainer,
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
                        text = stringResource(R.string.backup_recovery_notice_view_key),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
    )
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
    BackHandler(enabled = !isRestoring) {
        dismissAndClear()
    }

    MySmsModalBottomSheet(
        onDismissRequest = {
            if (!isRestoring) {
                dismissAndClear()
            }
        },
        allowScrimDismiss = !isRestoring,
        securePolicy = SecureFlagPolicy.SecureOn,
        testTag = "restore_unlock_modal",
        shape = MaterialTheme.shapes.extraLarge.topOnly(),
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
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
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.backup_unlock_progress_cd),
                    variant = AccessibleProgressIndicatorVariant.Linear,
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

@Composable
private fun RestoreUnlockArchiveHeader(pendingUnlock: PendingRestoreUnlock) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(
            title = stringResource(R.string.backup_unlock_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        ) {
            FlowRow(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Description,
                    contentDescription = null,
                    tint = extendedColors.subtleText,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = pendingUnlock.displayName,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = extendedColors.subtleText,
                )
                val sizeBytes = pendingUnlock.archiveSizeBytes
                if (sizeBytes != null) {
                    Text(
                        text = "· ${formatArchiveSize(sizeBytes, locale = locale)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = extendedColors.subtleText,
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
    passphraseTag: String = "unlock_mode_passphrase",
    recoveryKeyTag: String = "unlock_mode_recovery_key",
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stackVertically = maxWidth < 360.dp || fontScale >= 1.3f
        val containerShape = if (stackVertically) MaterialTheme.shapes.medium else CircleShape
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = containerShape,
            border = BorderStroke(1.dp, extendedColors.controlBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (stackVertically) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(4.dp)
                            .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    UnlockModeSegmentButton(
                        label = stringResource(R.string.backup_unlock_mode_passphrase),
                        selected = mode == RestoreUnlockMode.PASSPHRASE,
                        enabled = enabled,
                        onClick = { onSelectMode(RestoreUnlockMode.PASSPHRASE) },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(passphraseTag),
                    )
                    UnlockModeSegmentButton(
                        label = stringResource(R.string.backup_unlock_mode_recovery_key),
                        selected = mode == RestoreUnlockMode.RECOVERY_KEY,
                        enabled = enabled,
                        onClick = { onSelectMode(RestoreUnlockMode.RECOVERY_KEY) },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(recoveryKeyTag),
                    )
                }
            } else {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(3.dp)
                            .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    UnlockModeSegmentButton(
                        label = stringResource(R.string.backup_unlock_mode_passphrase),
                        selected = mode == RestoreUnlockMode.PASSPHRASE,
                        enabled = enabled,
                        onClick = { onSelectMode(RestoreUnlockMode.PASSPHRASE) },
                        modifier =
                            Modifier
                                .weight(1f)
                                .testTag(passphraseTag),
                    )
                    UnlockModeSegmentButton(
                        label = stringResource(R.string.backup_unlock_mode_recovery_key),
                        selected = mode == RestoreUnlockMode.RECOVERY_KEY,
                        enabled = enabled,
                        onClick = { onSelectMode(RestoreUnlockMode.RECOVERY_KEY) },
                        modifier =
                            Modifier
                                .weight(1f)
                                .testTag(recoveryKeyTag),
                    )
                }
            }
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
        PrivateSmsLabeledTextField(
            value = secretInput,
            onValueChange = onSecretChange,
            label =
                if (isPassphrase) {
                    stringResource(R.string.backup_unlock_label_passphrase)
                } else {
                    stringResource(R.string.backup_unlock_label_recovery_key)
                },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("unlock_credential_input")
                    .let { base ->
                        if (isPassphrase) {
                            base.semantics { contentType = ContentType.Password }
                        } else {
                            base
                        }
                    },
            placeholder =
                if (isPassphrase) {
                    stringResource(R.string.backup_unlock_placeholder_passphrase)
                } else {
                    stringResource(R.string.backup_unlock_placeholder_recovery_key)
                },
            supportingText = stringResource(R.string.backup_unlock_helper_text),
            errorMessage = errorText,
            errorTestTag = "unlock_error_text",
            singleLine = true,
            enabled = enabled,
            shape = MaterialTheme.shapes.medium,
            textStyle =
                if (isPassphrase) {
                    MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
                } else {
                    MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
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
                    unfocusedBorderColor = LocalPrivateSmsExtendedColors.current.controlBorder,
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                ),
        )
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
            contentDescription =
                if (showSecret) {
                    stringResource(R.string.backup_passphrase_hide_cd)
                } else {
                    stringResource(R.string.backup_passphrase_show_cd)
                },
        )
    }
}

@Composable
private fun RestoreUnlockSavedKeyRow(
    useSavedDeviceKey: Boolean,
    isRestoring: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .toggleable(
                    value = useSavedDeviceKey,
                    enabled = !isRestoring,
                    role = Role.Checkbox,
                    onValueChange = onCheckedChange,
                ).padding(horizontal = 4.dp)
                .testTag("unlock_use_device_key_checkbox"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(
            checked = useSavedDeviceKey,
            onCheckedChange = null,
            enabled = !isRestoring,
            colors =
                CheckboxDefaults.colors(
                    checkedColor = extendedColors.primaryAction.container,
                    checkmarkColor = extendedColors.primaryAction.content,
                    uncheckedColor = extendedColors.controlBorder,
                ),
        )
        Text(
            text = stringResource(R.string.backup_unlock_use_saved_key),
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
        PrivateSmsPrimaryButton(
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
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("unlock_confirm_btn"),
        ) {
            Text(
                text =
                    if (isRestoring) {
                        stringResource(R.string.backup_unlock_decrypting)
                    } else {
                        stringResource(R.string.backup_unlock_confirm)
                    },
                style = MaterialTheme.typography.labelLarge,
            )
        }

        OutlinedButton(
            onClick = onDismiss,
            enabled = !isRestoring,
            shape = CircleShape,
            border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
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
                text = stringResource(R.string.backup_cancel),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun passphraseStrengthLabel(passphrase: String): String =
    when {
        passphrase.isEmpty() ->
            stringResource(R.string.backup_passphrase_min_length, BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH)
        passphrase.length < BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH ->
            stringResource(R.string.backup_passphrase_strength_short, BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH)
        passphrase.length < 12 -> stringResource(R.string.backup_passphrase_strength_fair)
        passphrase.any { it.isDigit() } && passphrase.any { !it.isLetterOrDigit() } ->
            stringResource(R.string.backup_passphrase_strength_strong)
        else -> stringResource(R.string.backup_passphrase_strength_good)
    }

private fun validateNewPassphrase(
    passphrase: String,
    confirmPassphrase: String,
    shortErrorMessage: String,
    mismatchErrorMessage: String,
): String? =
    when {
        passphrase.length < BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH -> shortErrorMessage
        passphrase != confirmPassphrase -> mismatchErrorMessage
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
    var showDiscardConfirmDialog by remember { mutableStateOf(false) }

    val hasUnsavedChanges = newPassphrase.isNotEmpty() || confirmPassphrase.isNotEmpty()
    val strengthLabel = passphraseStrengthLabel(newPassphrase)
    val shortErrorMessage =
        stringResource(R.string.backup_passphrase_error_short, BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH)
    val mismatchErrorMessage = stringResource(R.string.backup_passphrase_error_mismatch)
    val passwordTransformation =
        if (showPassphrase) {
            VisualTransformation.None
        } else {
            PasswordVisualTransformation()
        }
    val clearAndDismiss = {
        newPassphrase = ""
        confirmPassphrase = ""
        showDiscardConfirmDialog = false
        onDismiss()
    }
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirmDialog = true
        } else {
            clearAndDismiss()
        }
    }
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val textFieldColors =
        OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = extendedColors.controlBorder,
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
        )
    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        confirmDismiss = {
            if (hasUnsavedChanges) {
                showDiscardConfirmDialog = true
                false
            } else {
                true
            }
        },
        securePolicy = SecureFlagPolicy.SecureOn,
        testTag = "set_passphrase_dialog",
        shape = MaterialTheme.shapes.extraLarge.topOnly(),
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.backup_set_passphrase_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
                text = stringResource(R.string.backup_set_passphrase_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = extendedColors.subtleText,
            )

            val displayError = localError ?: errorMessage
            val isMismatchError = displayError == mismatchErrorMessage
            val isNewPassphraseError = displayError != null && !isMismatchError
            val isConfirmPassphraseError = displayError != null && isMismatchError

            PrivateSmsLabeledTextField(
                value = newPassphrase,
                onValueChange = {
                    newPassphrase = it
                    localError = null
                },
                label = stringResource(R.string.backup_set_passphrase_new_label),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("new_passphrase_input")
                        .semantics { contentType = ContentType.NewPassword },
                supportingText = strengthLabel,
                supportingTextModifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("passphrase_strength_label"),
                supportingTextStyle =
                    MaterialTheme.typography.labelSmall.copy(
                        color = extendedColors.subtleText,
                    ),
                errorMessage = displayError.takeIf { isNewPassphraseError },
                errorTestTag = "passphrase_error_text",
                singleLine = true,
                visualTransformation = passwordTransformation,
                keyboardOptions =
                    KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    ),
                trailingIcon = {
                    PassphraseVisibilityToggleButton(
                        showSecret = showPassphrase,
                        enabled = true,
                        onToggle = { showPassphrase = !showPassphrase },
                    )
                },
                colors = textFieldColors,
            )

            PrivateSmsLabeledTextField(
                value = confirmPassphrase,
                onValueChange = {
                    confirmPassphrase = it
                    localError = null
                },
                label = stringResource(R.string.backup_set_passphrase_confirm_label),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("confirm_passphrase_input")
                        .semantics { contentType = ContentType.NewPassword },
                errorMessage = displayError.takeIf { isConfirmPassphraseError },
                errorTestTag = "passphrase_error_text",
                singleLine = true,
                visualTransformation = passwordTransformation,
                keyboardOptions =
                    KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    ),
                colors = textFieldColors,
            )

            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsAccentTextButton(
                    onClick = requestDismiss,
                    modifier = Modifier.testTag("cancel_passphrase_btn"),
                ) {
                    Text(stringResource(R.string.backup_cancel))
                }
                PrivateSmsPrimaryButton(
                    onClick = {
                        val validationError =
                            validateNewPassphrase(
                                passphrase = newPassphrase,
                                confirmPassphrase = confirmPassphrase,
                                shortErrorMessage = shortErrorMessage,
                                mismatchErrorMessage = mismatchErrorMessage,
                            )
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
                    Text(stringResource(R.string.backup_set_passphrase_save))
                }
            }
        }
    }

    if (showDiscardConfirmDialog && hasUnsavedChanges) {
        UnsavedChangesDiscardDialog(
            onConfirmDiscard = clearAndDismiss,
            onKeepEditing = { showDiscardConfirmDialog = false },
        )
    }
}

@Composable
private fun VerifyBackupCredentialSheet(
    initialMode: RestoreUnlockMode,
    isVerifying: Boolean,
    verificationStatus: CredentialVerificationStatus,
    errorMessage: String?,
    onClearFeedback: () -> Unit,
    onDismiss: () -> Unit,
    onVerify: (BackupUnlockCredential) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    var mode by remember(initialMode) { mutableStateOf(initialMode) }
    var secretInput by remember { mutableStateOf("") }
    var showSecret by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            secretInput = ""
        }
    }

    val dismissAndClear = {
        secretInput = ""
        showSecret = false
        onDismiss()
    }

    val extendedColors = LocalPrivateSmsExtendedColors.current
    val isPassphrase = mode == RestoreUnlockMode.PASSPHRASE

    MySmsModalBottomSheet(
        onDismissRequest = {
            if (!isVerifying) {
                dismissAndClear()
            }
        },
        allowScrimDismiss = !isVerifying,
        securePolicy = SecureFlagPolicy.SecureOn,
        testTag = "verify_credential_sheet",
        shape = MaterialTheme.shapes.extraLarge.topOnly(),
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.backup_verify_credential_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Text(
                text = stringResource(R.string.backup_verify_credential_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = extendedColors.subtleText,
            )

            RestoreUnlockModeToggle(
                mode = mode,
                enabled = !isVerifying,
                onSelectMode = { nextMode ->
                    if (nextMode != mode) {
                        mode = nextMode
                        secretInput = ""
                        showSecret = false
                        onClearFeedback()
                    }
                },
                passphraseTag = "verify_mode_passphrase",
                recoveryKeyTag = "verify_mode_recovery_key",
            )

            VerifyCredentialInputField(
                isPassphrase = isPassphrase,
                secretInput = secretInput,
                showSecret = showSecret,
                isVerifying = isVerifying,
                errorMessage = errorMessage,
                onValueChange = { updated ->
                    secretInput = updated
                    onClearFeedback()
                },
                onToggleShowSecret = { showSecret = !showSecret },
            )

            if (isVerifying) {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.backup_verify_credential_progress_cd),
                    variant = AccessibleProgressIndicatorVariant.Linear,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("verify_credential_progress"),
                    color = extendedColors.accentForeground,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }

            VerifyCredentialFeedbackBanner(
                verificationStatus = verificationStatus,
                isPassphrase = isPassphrase,
            )

            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsAccentTextButton(
                    onClick = dismissAndClear,
                    enabled = !isVerifying,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("verify_credential_close_btn"),
                ) {
                    Text(stringResource(R.string.backup_done))
                }
                PrivateSmsPrimaryButton(
                    onClick = {
                        val credential =
                            when (mode) {
                                RestoreUnlockMode.PASSPHRASE ->
                                    BackupUnlockCredential.Passphrase(secretInput.toCharArray())
                                RestoreUnlockMode.RECOVERY_KEY ->
                                    BackupUnlockCredential.RecoveryKey(secretInput.trim())
                            }
                        secretInput = ""
                        onVerify(credential)
                    },
                    enabled = secretInput.isNotBlank() && !isVerifying,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("verify_credential_submit_btn"),
                ) {
                    Text(
                        text =
                            if (isVerifying) {
                                stringResource(R.string.backup_verify_credential_verifying)
                            } else {
                                stringResource(R.string.backup_verify_credential_btn)
                            },
                    )
                }
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun VerifyCredentialInputField(
    isPassphrase: Boolean,
    secretInput: String,
    showSecret: Boolean,
    isVerifying: Boolean,
    errorMessage: String?,
    onValueChange: (String) -> Unit,
    onToggleShowSecret: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val textFieldColors =
        OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = extendedColors.controlBorder,
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
        )
    PrivateSmsLabeledTextField(
        value = secretInput,
        onValueChange = onValueChange,
        label =
            if (isPassphrase) {
                stringResource(R.string.backup_unlock_label_passphrase)
            } else {
                stringResource(R.string.backup_unlock_label_recovery_key)
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("verify_credential_input")
                .let { base ->
                    if (isPassphrase) {
                        base.semantics { contentType = ContentType.Password }
                    } else {
                        base
                    }
                },
        placeholder =
            if (isPassphrase) {
                stringResource(R.string.backup_unlock_placeholder_passphrase)
            } else {
                stringResource(R.string.backup_unlock_placeholder_recovery_key)
            },
        supportingText =
            if (isPassphrase) {
                stringResource(R.string.backup_verify_credential_helper_passphrase)
            } else {
                stringResource(R.string.backup_verify_credential_helper_recovery_key)
            },
        errorMessage = errorMessage,
        errorTestTag = "verify_credential_error_text",
        singleLine = true,
        enabled = !isVerifying,
        shape = MaterialTheme.shapes.medium,
        textStyle =
            if (isPassphrase) {
                MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
            } else {
                MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
        trailingIcon =
            if (isPassphrase) {
                {
                    PassphraseVisibilityToggleButton(
                        showSecret = showSecret,
                        enabled = !isVerifying,
                        onToggle = onToggleShowSecret,
                        testTag = "verify_visibility_toggle",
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
        colors = textFieldColors,
    )
}

@Composable
private fun VerifyCredentialFeedbackBanner(
    verificationStatus: CredentialVerificationStatus,
    isPassphrase: Boolean,
) {
    if (verificationStatus == CredentialVerificationStatus.IDLE) return
    val matched = verificationStatus == CredentialVerificationStatus.MATCHED
    val feedbackText =
        when {
            matched && isPassphrase -> stringResource(R.string.backup_verify_credential_passphrase_matched)
            matched -> stringResource(R.string.backup_verify_credential_recovery_key_matched)
            isPassphrase -> stringResource(R.string.backup_verify_credential_passphrase_mismatched)
            else -> stringResource(R.string.backup_verify_credential_recovery_key_mismatched)
        }
    AccessibleStatusBanner(
        message = feedbackText,
        severity =
            if (matched) {
                AccessibleStatusBannerSeverity.Info
            } else {
                AccessibleStatusBannerSeverity.Error
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("verify_credential_feedback"),
    )
}

@Composable
private fun UnlockModeSegmentButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val selectedColors = extendedColors.primaryAction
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
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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
                textAlign = TextAlign.Center,
                color =
                    if (selected) {
                        selectedColors.content
                    } else {
                        extendedColors.subtleText
                    },
            )
        }
    }
}

internal fun isBackupStatusError(state: BackupSettingsUiState): Boolean {
    val message = state.statusMessage
    if (message.isNullOrBlank()) return false
    if (state.statusKind == BackupStatusKind.ERROR) return true
    if (state.failedOperation != null) return true
    return message == state.passphraseError ||
        message == state.driveArchivePickerError ||
        message == state.pendingRestoreUnlock?.errorMessage ||
        message == state.driveBannerAlert?.message
}

internal fun shouldAutoScrollBackupStatusToTop(
    recoveryAuthError: String?,
    state: BackupSettingsUiState,
): Boolean {
    if (!recoveryAuthError.isNullOrBlank()) return true
    if (state.statusMessage.isNullOrBlank()) return false
    if (isBackupStatusError(state)) return true
    return state.statusKind != BackupStatusKind.CONTENT_UPDATED
}

internal fun formatBackupScheduleTime(
    hourOfDay: Int,
    minute: Int,
    is24Hour: Boolean,
    locale: Locale = Locale.getDefault(),
): String {
    if (is24Hour) {
        return String.format(locale, "%02d:%02d", hourOfDay, minute)
    }
    val hour12 =
        when {
            hourOfDay == 0 -> 12
            hourOfDay > 12 -> hourOfDay - 12
            else -> hourOfDay
        }
    val amPm = if (hourOfDay < 12) "AM" else "PM"
    return String.format(locale, "%02d:%02d %s", hour12, minute, amPm)
}

@StringRes
internal fun ScheduleFrequency.labelRes(): Int =
    when (this) {
        ScheduleFrequency.DAILY -> R.string.backup_schedule_frequency_daily
        ScheduleFrequency.WEEKLY -> R.string.backup_schedule_frequency_weekly
        ScheduleFrequency.MONTHLY -> R.string.backup_schedule_frequency_monthly
        ScheduleFrequency.MANUAL -> R.string.backup_schedule_frequency_manual
    }

internal fun formatBackupRetentionSummary(
    config: BackupScheduleConfig,
    resources: Resources? = null,
): String =
    when (config.retentionMode) {
        BackupRetentionMode.COUNT ->
            resources?.getString(R.string.backup_retention_keep_last, config.keepLastN)
                ?: "Keep last ${config.keepLastN} encrypted backups"
        BackupRetentionMode.DAYS ->
            resources?.getString(R.string.backup_retention_keep_days, config.maxAgeDays)
                ?: "Keep backups for ${config.maxAgeDays} days"
    }

@Suppress("LongParameterList")
internal fun formatBackupScheduleSummary(
    config: BackupScheduleConfig,
    isDriveSupportedInFlavor: Boolean,
    isDriveSyncEnabled: Boolean = true,
    is24Hour: Boolean = false,
    locale: Locale = Locale.getDefault(),
    resources: Resources? = null,
): String {
    val baseSummary = formatBackupScheduleBaseSummary(config, is24Hour, locale, resources)
    val constraints =
        collectBackupScheduleConstraints(
            config = config,
            isDriveSupportedInFlavor = isDriveSupportedInFlavor,
            isDriveSyncEnabled = isDriveSyncEnabled,
            resources = resources,
        )
    return constraints.fold(baseSummary) { acc, constraint ->
        resources?.getString(R.string.backup_hub_summary_join, acc, constraint) ?: "$acc · $constraint"
    }
}

@Composable
private fun ScheduleSkipUnchangedToggleRow(
    checked: Boolean,
    isDriveSupportedInFlavor: Boolean,
    isDriveSyncEnabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val subtitle =
        if (isDriveSupportedInFlavor && isDriveSyncEnabled) {
            "Skip scheduled backups and Drive uploads when nothing changed"
        } else {
            "Skip scheduled backups when no messages or settings changed"
        }
    PrivateSmsToggleRow(
        title = "Skip when unchanged",
        subtitle = subtitle,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier =
            Modifier
                .clip(MaterialTheme.shapes.small)
                .testTag("schedule_skip_unchanged_switch"),
    )
}

@Composable
private fun BackupScheduleWeekdaySelector(
    selectedDayOfWeek: Int,
    onSelectDayOfWeek: (Int) -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .testTag("schedule_weekday_selector"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.backup_schedule_weekday_label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            java.time.DayOfWeek.entries.forEach { day ->
                val isSelected = selectedDayOfWeek == day.value
                val fullName = day.getDisplayName(java.time.format.TextStyle.FULL, locale)
                val shortName = day.getDisplayName(java.time.format.TextStyle.SHORT, locale)
                Surface(
                    shape = CircleShape,
                    color =
                        if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                    border =
                        if (isSelected) {
                            PrivateSmsInteractiveSurfaceDefaults.prominentBorder()
                        } else {
                            PrivateSmsInteractiveSurfaceDefaults.border()
                        },
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelectDayOfWeek(day.value) },
                            ).semantics {
                                contentDescription = fullName
                            }.testTag("schedule_weekday_${day.name.lowercase(Locale.ROOT)}"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    ) {
                        Text(
                            text = shortName,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                        )
                    }
                }
            }
        }
    }
}

private fun formatBackupScheduleBaseSummary(
    config: BackupScheduleConfig,
    is24Hour: Boolean,
    locale: Locale,
    resources: Resources?,
): String {
    if (config.frequency == ScheduleFrequency.MANUAL) {
        return resources?.getString(R.string.backup_schedule_summary_manual) ?: "Manual backups only"
    }
    val timeFormatted =
        formatBackupScheduleTime(
            hourOfDay = config.hourOfDay,
            minute = config.minute,
            is24Hour = is24Hour,
            locale = locale,
        )
    val frequencyLabel = resources?.getString(config.frequency.labelRes()) ?: config.frequency.label
    if (config.frequency == ScheduleFrequency.WEEKLY) {
        val dayName =
            java.time.DayOfWeek
                .of(
                    config.dayOfWeek.coerceIn(
                        BackupScheduleConfig.MIN_DAY_OF_WEEK,
                        BackupScheduleConfig.MAX_DAY_OF_WEEK,
                    ),
                ).getDisplayName(java.time.format.TextStyle.FULL, locale)
        return resources?.getString(R.string.backup_schedule_summary_weekly, frequencyLabel, dayName, timeFormatted)
            ?: "$frequencyLabel on $dayName at $timeFormatted"
    }
    return resources?.getString(R.string.backup_schedule_summary_scheduled, frequencyLabel, timeFormatted)
        ?: "$frequencyLabel at $timeFormatted"
}

@Suppress("LongParameterList")
@Composable
private fun BackupScheduleConstraintsSection(
    chargingOnly: Boolean,
    onChargingOnlyChange: (Boolean) -> Unit,
    requiresBatteryNotLow: Boolean,
    onRequiresBatteryNotLowChange: (Boolean) -> Unit,
    requiresDeviceIdle: Boolean,
    onRequiresDeviceIdleChange: (Boolean) -> Unit,
    skipUnchanged: Boolean,
    onSkipUnchangedChange: (Boolean) -> Unit,
    isDriveSupportedInFlavor: Boolean,
    isDriveSyncEnabled: Boolean,
) {
    PrivateSmsToggleRow(
        title = stringResource(R.string.backup_schedule_charging_only_title),
        subtitle = stringResource(R.string.backup_schedule_charging_only_subtitle),
        checked = chargingOnly,
        onCheckedChange = onChargingOnlyChange,
        modifier =
            Modifier
                .clip(MaterialTheme.shapes.small)
                .testTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH),
    )

    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

    PrivateSmsToggleRow(
        title = stringResource(R.string.backup_schedule_battery_not_low_title),
        subtitle = stringResource(R.string.backup_schedule_battery_not_low_subtitle),
        checked = requiresBatteryNotLow,
        onCheckedChange = onRequiresBatteryNotLowChange,
        modifier =
            Modifier
                .clip(MaterialTheme.shapes.small)
                .testTag(BackupWaveU2TestTags.SCHEDULE_BATTERY_NOT_LOW_SWITCH),
    )

    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

    PrivateSmsToggleRow(
        title = stringResource(R.string.backup_schedule_device_idle_title),
        subtitle = stringResource(R.string.backup_schedule_device_idle_subtitle),
        checked = requiresDeviceIdle,
        onCheckedChange = onRequiresDeviceIdleChange,
        modifier =
            Modifier
                .clip(MaterialTheme.shapes.small)
                .testTag(BackupWaveU2TestTags.SCHEDULE_DEVICE_IDLE_SWITCH),
    )

    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)

    ScheduleSkipUnchangedToggleRow(
        checked = skipUnchanged,
        isDriveSupportedInFlavor = isDriveSupportedInFlavor,
        isDriveSyncEnabled = isDriveSyncEnabled,
        onCheckedChange = onSkipUnchangedChange,
    )
}

private fun dispatchScheduleDialogSave(
    draftConfig: BackupScheduleConfig,
    onSaveSchedule: (ScheduleFrequency, Boolean, Boolean, Int, Int) -> Unit,
    onSaveScheduleWithSkipUnchanged: ((ScheduleFrequency, Boolean, Boolean, Int, Int, Boolean) -> Unit)?,
    onSaveScheduleDraft: ((BackupScheduleConfig) -> Unit)?,
) {
    when {
        onSaveScheduleDraft != null -> onSaveScheduleDraft(draftConfig)
        onSaveScheduleWithSkipUnchanged != null ->
            onSaveScheduleWithSkipUnchanged(
                draftConfig.frequency,
                draftConfig.chargingOnly,
                draftConfig.wifiOnlyForDriveMirror,
                draftConfig.hourOfDay,
                draftConfig.minute,
                draftConfig.skipScheduledIfUnchanged,
            )
        else ->
            onSaveSchedule(
                draftConfig.frequency,
                draftConfig.chargingOnly,
                draftConfig.wifiOnlyForDriveMirror,
                draftConfig.hourOfDay,
                draftConfig.minute,
            )
    }
}

private fun resolveScheduleConstraintLabel(
    resources: Resources?,
    resId: Int,
    fallback: String,
): String = resources?.getString(resId) ?: fallback

private fun collectBackupScheduleConstraints(
    config: BackupScheduleConfig,
    isDriveSupportedInFlavor: Boolean,
    isDriveSyncEnabled: Boolean,
    resources: Resources?,
): List<String> {
    val isScheduled = config.frequency != ScheduleFrequency.MANUAL
    val wifiOnlyActive = isDriveSupportedInFlavor && isDriveSyncEnabled && config.wifiOnlyForDriveMirror
    return buildList {
        if (isScheduled) {
            if (config.chargingOnly) {
                add(resolveScheduleConstraintLabel(resources, R.string.backup_schedule_summary_charging_only, "Charging only"))
            }
            if (config.requiresBatteryNotLow) {
                add(
                    resolveScheduleConstraintLabel(
                        resources,
                        R.string.backup_schedule_summary_battery_not_low,
                        "Battery not low",
                    ),
                )
            }
            if (config.requiresDeviceIdle) {
                add(resolveScheduleConstraintLabel(resources, R.string.backup_schedule_summary_device_idle, "Device idle"))
            }
        }
        if (wifiOnlyActive) {
            add(resolveScheduleConstraintLabel(resources, R.string.backup_schedule_summary_wifi_only, "Wi-Fi only"))
        }
        if (isScheduled && config.skipScheduledIfUnchanged) {
            add(
                resolveScheduleConstraintLabel(
                    resources,
                    R.string.backup_schedule_summary_skip_unchanged,
                    "Skip if unchanged",
                ),
            )
        }
    }
}

private fun formatArchiveSize(
    sizeBytes: Long,
    locale: Locale = Locale.getDefault(),
): String {
    val sizeMb = sizeBytes.toDouble() / (1024.0 * 1024.0)
    return if (sizeMb >= 0.1) {
        String.format(locale, "%.1f MB", sizeMb)
    } else {
        String.format(locale, "%.1f KB", sizeBytes.toDouble() / 1024.0)
    }
}

@Composable
internal fun SettingsActionRow(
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
                .clickable(role = Role.Button, onClick = onClick)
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

@Composable
private fun StaleBackupWarningBanner(
    alert: StaleBackupAlert,
    isBusy: Boolean,
    onReauthorizeFolder: () -> Unit,
    onBackUpNow: () -> Unit,
) {
    val actionLabel =
        when (alert.action) {
            StaleBackupAlertAction.CHOOSE_FOLDER ->
                stringResource(R.string.backup_choose_folder)
            StaleBackupAlertAction.REAUTHORIZE_FOLDER ->
                stringResource(R.string.backup_stale_alert_action_reauthorize)
            StaleBackupAlertAction.BACKUP_NOW ->
                stringResource(R.string.backup_stale_alert_action_backup_now)
        }
    AccessibleStatusBanner(
        title = alert.title,
        message = alert.message,
        severity =
            if (alert.isCritical) {
                AccessibleStatusBannerSeverity.Error
            } else {
                AccessibleStatusBannerSeverity.Warning
            },
        leadingIcon = Icons.Filled.Warning,
        modifier = Modifier.testTag("stale_backup_alert_banner"),
        actionsContent = {
            OutlinedButton(
                onClick = {
                    when (alert.action) {
                        StaleBackupAlertAction.CHOOSE_FOLDER,
                        StaleBackupAlertAction.REAUTHORIZE_FOLDER,
                        -> onReauthorizeFolder()
                        StaleBackupAlertAction.BACKUP_NOW -> onBackUpNow()
                    }
                },
                enabled =
                    !isBusy ||
                        alert.action == StaleBackupAlertAction.CHOOSE_FOLDER ||
                        alert.action == StaleBackupAlertAction.REAUTHORIZE_FOLDER,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                colors =
                    ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("stale_backup_alert_action_btn"),
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        },
    )
}

@Composable
private fun RecentBackupHistoryCard(runs: List<BackupRunHistoryEntry>) {
    var expanded by remember { mutableStateOf(false) }
    val locale = LocalLocale.current.platformLocale
    val extendedColors = LocalPrivateSmsExtendedColors.current

    val historyStateDescription =
        stringResource(
            if (expanded) {
                DesignSystemR.string.unlock_state_expanded
            } else {
                DesignSystemR.string.unlock_state_collapsed
            },
        )

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("recent_backup_history_card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SectionHeader(
                title = stringResource(R.string.backup_history_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp),
            )
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClick = { expanded = !expanded },
                        ).semantics { stateDescription = historyStateDescription }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("recent_backup_history_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text =
                        if (runs.isEmpty()) {
                            stringResource(R.string.backup_history_empty)
                        } else {
                            pluralStringResource(R.plurals.backup_history_count_summary, runs.size, runs.size)
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = extendedColors.subtleText,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }

            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                if (runs.isEmpty()) {
                    Text(
                        text = stringResource(R.string.backup_history_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = extendedColors.subtleText,
                        modifier =
                            Modifier
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .testTag("recent_backup_history_empty"),
                    )
                } else {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        runs.forEachIndexed { index, entry ->
                            BackupRunHistoryRow(
                                entry = entry,
                                locale = locale,
                                index = index,
                            )
                            if (index < runs.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHigh)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SafFolderStatusBadge(
    saf: com.mysmsapp.privatesms.core.model.SafFolderConfig?,
    isSafActive: Boolean,
) {
    if (isSafActive) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(16.dp),
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("saf_active_badge"),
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
                    text = stringResource(R.string.backup_saf_active_badge),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    } else {
        val isUnconfigured = saf == null
        val containerColor =
            if (isUnconfigured) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                MaterialTheme.colorScheme.errorContainer
            }
        val contentColor =
            if (isUnconfigured) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            }
        Surface(
            color = containerColor,
            shape = RoundedCornerShape(16.dp),
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("saf_inactive_badge"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text =
                        stringResource(
                            if (isUnconfigured) {
                                R.string.backup_saf_not_configured_badge
                            } else {
                                R.string.backup_saf_permission_lost_badge
                            },
                        ),
                    style = MaterialTheme.typography.labelMedium,
                    color = contentColor,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    }
}

@Composable
private fun BackupRunHistoryRow(
    entry: BackupRunHistoryEntry,
    locale: Locale,
    index: Int,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val triggerLabel = backupRunTriggerLabel(entry.trigger)
    val destinationLabel = backupRunDestinationLabel(entry.destination)
    val outcomeLabel = backupRunOutcomeLabel(entry.outcome)
    val outcomeColor = backupRunOutcomeColor(entry.outcome)
    val zoneId = ZoneId.systemDefault()
    val timestampLabel =
        remember(entry.timestampEpochMs, locale, zoneId) {
            Instant
                .ofEpochMilli(entry.timestampEpochMs)
                .atZone(zoneId)
                .format(BackupTimestampFormatters.backupHistoryTimestampFormatter(locale))
        }
    val detailParts =
        buildList {
            add(timestampLabel)
            if (entry.archiveSizeBytes > 0L) {
                add(formatArchiveSize(entry.archiveSizeBytes, locale))
            }
            if (entry.trigger != BackupRunTrigger.VERIFY &&
                entry.outcome != BackupRunOutcome.FAILED &&
                entry.outcome != BackupRunOutcome.SKIPPED_UNCHANGED
            ) {
                add(pluralStringResource(R.plurals.backup_scope_conversation_message_count, entry.messageCount, entry.messageCount))
            }
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .testTag("backup_history_row_$index"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        AdaptiveKeyValueRow(
            labelContent = { labelModifier ->
                Text(
                    text = "$triggerLabel · $destinationLabel",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = labelModifier,
                )
            },
            valueContent = {
                Text(
                    text = outcomeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = outcomeColor,
                )
            },
        )
        Text(
            text = detailParts.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = extendedColors.subtleText,
        )
        if (!entry.failureCategory.isNullOrBlank()) {
            Text(
                text = entry.failureCategory,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun backupRunTriggerLabel(trigger: BackupRunTrigger): String =
    when (trigger) {
        BackupRunTrigger.MANUAL -> stringResource(R.string.backup_history_trigger_manual)
        BackupRunTrigger.SCHEDULED -> stringResource(R.string.backup_history_trigger_scheduled)
        BackupRunTrigger.VERIFY -> stringResource(R.string.backup_history_trigger_verify)
    }

@Composable
private fun backupRunDestinationLabel(destination: BackupRunDestination): String =
    when (destination) {
        BackupRunDestination.SAF -> stringResource(R.string.backup_history_destination_saf)
        BackupRunDestination.SAF_AND_DRIVE -> stringResource(R.string.backup_history_destination_saf_and_drive)
    }

@Composable
private fun backupRunOutcomeLabel(outcome: BackupRunOutcome): String =
    when (outcome) {
        BackupRunOutcome.SUCCESS -> stringResource(R.string.backup_history_outcome_success)
        BackupRunOutcome.PARTIAL -> stringResource(R.string.backup_history_outcome_partial)
        BackupRunOutcome.FAILED -> stringResource(R.string.backup_history_outcome_failed)
        BackupRunOutcome.SKIPPED_UNCHANGED -> "Skipped (unchanged)"
    }

@Composable
private fun backupRunOutcomeColor(outcome: BackupRunOutcome): Color =
    when (outcome) {
        BackupRunOutcome.SUCCESS -> MaterialTheme.colorScheme.secondary
        BackupRunOutcome.PARTIAL -> MaterialTheme.colorScheme.tertiary
        BackupRunOutcome.FAILED -> MaterialTheme.colorScheme.error
        BackupRunOutcome.SKIPPED_UNCHANGED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

internal inline fun launchSafPickerWithFallback(
    launch: () -> Unit,
    onFailure: (ActivityLaunchResult) -> Unit,
): ActivityLaunchResult {
    val result = SafeActivityLauncher.launchActivityResult(launch)
    if (!result.isSuccess) {
        onFailure(result)
    }
    return result
}
