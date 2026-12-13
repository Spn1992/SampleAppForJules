package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Backup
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BackupSettingsRoute(
    viewModel: BackupSettingsViewModel,
    onNavigateBack: () -> Unit = {},
    authSessionManager: VaultAuthSessionManager = remember { VaultAuthSessionManager() },
    biometricAuthenticator: VaultBiometricAuthenticator = remember { AndroidXVaultBiometricAuthenticator() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context: Context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var showRecoveryPinSheet by remember { mutableStateOf(false) }
    var recoveryAuthError by remember { mutableStateOf<String?>(null) }
    var isVerifyingPin by remember { mutableStateOf(false) }
    val isPinConfigured by authSessionManager.isPinConfigured.collectAsState()
    val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsState()
    var remainingThrottleSeconds by remember { mutableLongStateOf(0L) }

    // Clear any displayed recovery key immediately when backgrounding or leaving the screen.
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                showRecoveryPinSheet = false
                recoveryAuthError = null
                viewModel.onDismissRecoveryKeyDialog()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onDismissRecoveryKeyDialog()
        }
    }

    LaunchedEffect(throttledUntilMillis, authSessionManager) {
        while (true) {
            val remainingMs = authSessionManager.remainingThrottleMillis()
            remainingThrottleSeconds = if (remainingMs > 0L) {
                ceil(remainingMs / 1000.0).toLong()
            } else {
                0L
            }
            if (remainingMs <= 0L) break
            delay(250L)
        }
    }

    fun launchRecoveryKeyAuth() {
        val activity = context.findHostActivity()
        if (activity == null) {
            if (isPinConfigured) {
                recoveryAuthError = "Biometrics unavailable on this device. Use your Vault PIN."
                showRecoveryPinSheet = true
            } else {
                recoveryAuthError = "Biometric or device credential verification is required to view the recovery key."
            }
            return
        }
        biometricAuthenticator.authenticate(
            activity = activity,
            request = VaultBiometricPromptRequest(
                title = "View recovery key",
                subtitle = "Authenticate to view your 256-bit backup recovery key",
                negativeButtonText = "Use Vault PIN",
                allowDeviceCredentialFallback = true,
            ),
            onResult = { result ->
                when (result) {
                    VaultBiometricAuthResult.Succeeded -> {
                        authSessionManager.unlockWithBiometricSuccess()
                        showRecoveryPinSheet = false
                        recoveryAuthError = null
                        viewModel.onRecoveryKeyAuthenticated()
                    }

                    VaultBiometricAuthResult.Unavailable -> {
                        if (isPinConfigured) {
                            recoveryAuthError = "Biometrics unavailable. Enter your Vault PIN to continue."
                            showRecoveryPinSheet = true
                        } else {
                            recoveryAuthError = "Biometric or device lock verification is unavailable."
                        }
                    }

                    VaultBiometricAuthResult.Cancelled -> {
                        if (isPinConfigured) {
                            recoveryAuthError = "Biometric verification cancelled. Enter your Vault PIN to continue."
                            showRecoveryPinSheet = true
                        } else {
                            recoveryAuthError = "Biometric verification cancelled. Verify your identity to view the recovery key."
                        }
                    }

                    is VaultBiometricAuthResult.Failed -> {
                        if (isPinConfigured) {
                            recoveryAuthError = "Biometric verification failed. Enter your Vault PIN to continue."
                            showRecoveryPinSheet = true
                        } else {
                            recoveryAuthError = "Biometric verification failed. Verify your identity to view the recovery key."
                        }
                    }
                }
            },
        )
    }

    val openDocumentTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { selectedTreeUri: Uri? ->
        if (selectedTreeUri != null) {
            val persistedConfig = SafBackupFolderManager.persistSelectedTreeUri(
                contentResolver = context.contentResolver,
                treeUri = selectedTreeUri,
            )
            viewModel.onSafFolderPersisted(persistedConfig)
        }
    }

    val openBackupDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { selectedFileUri: Uri? ->
        if (selectedFileUri != null) {
            var displayName: String? = null
            var sizeBytes: Long? = null
            runCatching {
                context.contentResolver.query(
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
                displayName = selectedFileUri.lastPathSegment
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
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(pendingOAuthUrl)).apply {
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
            onClickRetention = { viewModel.onOpenRetentionDialog(true) },
            onDismissRetentionDialog = { viewModel.onOpenRetentionDialog(false) },
            onUpdateRetention = viewModel::onUpdateRetention,
            onClickSetPassphrase = { viewModel.onOpenPassphraseDialog(true) },
            onDismissPassphraseDialog = { viewModel.onOpenPassphraseDialog(false) },
            onSavePassphrase = viewModel::onSaveBackupPassphrase,
            onClickRecoveryKey = ::launchRecoveryKeyAuth,
            onDismissRecoveryKeyDialog = viewModel::onDismissRecoveryKeyDialog,
            recoveryAuthError = if (showRecoveryPinSheet) null else recoveryAuthError,
            onClickRestoreFile = {
                openBackupDocumentLauncher.launch(arrayOf("application/octet-stream", "*/*"))
            },
            onUnlockAndRestore = viewModel::onUnlockAndRestore,
            onUnlockWithSavedDeviceKey = viewModel::onUnlockWithSavedDeviceKey,
            onDismissRestoreUnlock = viewModel::onDismissRestoreUnlockDialog,
            onConfirmRestoreConflict = viewModel::onResolveRestoreConflict,
            onCancelRestoreConflict = viewModel::onCancelPendingRestore,
        )

        if (showRecoveryPinSheet) {
            FlagSecureScreenEffect(enabled = true)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                    .testTag("recovery_key_pin_gate_overlay"),
                contentAlignment = Alignment.BottomCenter,
            ) {
                SharedVaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = remainingThrottleSeconds,
                    errorMessage = recoveryAuthError,
                    isBusy = isVerifyingPin,
                    onClose = {
                        showRecoveryPinSheet = false
                        recoveryAuthError = null
                    },
                    onRequestBiometricUnlock = ::launchRecoveryKeyAuth,
                    onRequestDeviceLockRecovery = ::launchRecoveryKeyAuth,
                    onSubmitPinForUnlock = { pin ->
                        if (isVerifyingPin) {
                            SecretMemory.zeroize(pin)
                        } else {
                            isVerifyingPin = true
                            scope.launch {
                                try {
                                    val matched = withContext(Dispatchers.Default) {
                                        authSessionManager.unlockWithPin(pin)
                                    }
                                    if (matched) {
                                        showRecoveryPinSheet = false
                                        recoveryAuthError = null
                                        viewModel.onRecoveryKeyAuthenticated()
                                    } else {
                                        val remMs = authSessionManager.remainingThrottleMillis()
                                        remainingThrottleSeconds = if (remMs > 0L) {
                                            ceil(remMs / 1000.0).toLong()
                                        } else {
                                            0L
                                        }
                                        recoveryAuthError = "Incorrect Vault PIN. Try again."
                                    }
                                } finally {
                                    SecretMemory.zeroize(pin)
                                    isVerifyingPin = false
                                }
                            }
                        }
                    },
                    onConfigureNewPin = { pin -> SecretMemory.zeroize(pin) },
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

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
    onClickRetention: () -> Unit = {},
    onDismissRetentionDialog: () -> Unit = {},
    onUpdateRetention: (Int) -> Unit = {},
    onClickSetPassphrase: () -> Unit = {},
    onDismissPassphraseDialog: () -> Unit = {},
    onSavePassphrase: (CharArray) -> Unit = {},
    onClickRecoveryKey: () -> Unit = {},
    onDismissRecoveryKeyDialog: () -> Unit = {},
    recoveryAuthError: String? = null,
    onClickRestoreFile: () -> Unit = {},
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
                modifier = Modifier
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

                PrimarySafBackupCard(
                    state = state,
                    onBackUpNow = onBackUpNow,
                    onChangeSafFolder = onChangeSafFolder,
                )

                OptionalDriveSyncCard(
                    state = state,
                    onToggleDriveSync = onToggleDriveSync,
                    onSelectDriveScope = onSelectDriveScope,
                    onReconnectDriveOAuth = onReconnectDriveOAuth,
                )

                ScheduleAndEncryptionSection(
                    state = state,
                    onClickSchedule = onClickSchedule,
                    onClickRetention = onClickRetention,
                    onClickSetPassphrase = onClickSetPassphrase,
                    onClickRecoveryKey = onClickRecoveryKey,
                    onClickRestoreFile = onClickRestoreFile,
                )

                if (!recoveryAuthError.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("recovery_auth_error_banner"),
                    ) {
                        Text(
                            text = recoveryAuthError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }

                if (state.statusMessage != null) {
                    Text(
                        text = state.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("status_feedback_text"),
                    )
                }
            }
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
                Button(
                    onClick = onDismissAppDataKeystoreWarning,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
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
                            modifier = Modifier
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
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ScheduleFrequency.entries.forEach { freq ->
                        TextButton(
                            onClick = {
                                onUpdateSchedule(freq, state.scheduleConfig.wifiOnlyForDriveMirror)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(freq.label)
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
                Button(
                    onClick = { onConfirmRestoreConflict(false) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    modifier = Modifier.testTag("merge_keep_existing_btn"),
                ) {
                    Text("Merge & keep existing")
                }
            },
        )
    }
}

@Composable
private fun BackupTopBar(
    onNavigateBack: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .heightIn(min = 64.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Column {
                Text(
                    text = "Backup & restore",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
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
            }
        }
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
        modifier = Modifier
            .fillMaxWidth()
            .testTag("primary_saf_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Primary Backup Folder · SAF",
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
                    color = if (saf == null) {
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
                            tint = if (saf == null) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (saf == null) {
                                "Not configured · No Google Auth Needed"
                            } else {
                                "Permission lost · Re-select SAF folder"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (saf == null) {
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
                Button(
                    onClick = onBackUpNow,
                    enabled = isSafActive && !state.isBackingUp,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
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
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier = Modifier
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
        modifier = Modifier
            .fillMaxWidth()
            .testTag("optional_drive_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Optional Google Drive Sync",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (state.isDriveSupportedInFlavor) {
                            "Encrypted mirror of local archives"
                        } else {
                            "Disabled in offline flavor (no INTERNET permission)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Switch(
                    checked = driveEnabled,
                    onCheckedChange = onToggleDriveSync,
                    enabled = state.isDriveSupportedInFlavor,
                    thumbContent = if (driveEnabled) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    } else {
                        null
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        checkedTrackColor = MaterialTheme.colorScheme.primaryContainer,
                        uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ),
                    modifier = Modifier.testTag("drive_sync_switch"),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (driveEnabled) 1f else 0.55f),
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
                    modifier = Modifier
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
                                modifier = Modifier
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
                            modifier = Modifier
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
    val rowTag = when (mode) {
        DriveSyncScopeMode.DRIVE_FILE_VISIBLE -> "radio_drive_file_visible"
        DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN -> "radio_drive_appdata_hidden"
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.surfaceContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
            )
            .clickable(
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(12.dp)
            .testTag(rowTag),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = if (selected) {
                    Icons.Filled.RadioButtonChecked
                } else {
                    Icons.Filled.RadioButtonUnchecked
                },
                contentDescription = null,
                tint = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = mode.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = mode.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ScheduleAndEncryptionSection(
    state: BackupSettingsUiState,
    onClickSchedule: () -> Unit,
    onClickRetention: () -> Unit,
    onClickSetPassphrase: () -> Unit,
    onClickRecoveryKey: () -> Unit,
    onClickRestoreFile: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Schedule & Encryption",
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
                    label = state.scheduleConfig.formatSummary(),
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
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.primary,
            ),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            modifier = Modifier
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

        if (state.isRestoring) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("restore_progress_indicator"),
                color = MaterialTheme.colorScheme.primary,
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
        modifier = Modifier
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
                    modifier = Modifier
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
                    modifier = Modifier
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
                    modifier = Modifier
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
    var mode by remember(pendingUnlock.displayName) { mutableStateOf(RestoreUnlockMode.PASSPHRASE) }
    var secretInput by remember(pendingUnlock.displayName) { mutableStateOf("") }
    var showSecret by remember(pendingUnlock.displayName) { mutableStateOf(false) }
    var useSavedDeviceKey by remember(pendingUnlock.displayName) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.40f))
            .clickable(
                enabled = !isRestoring,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    secretInput = ""
                    onDismiss()
                },
            )
            .testTag("restore_unlock_modal"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Drag handle
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(36.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Unlock .psmsbak archive",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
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

                // Two-segment toggle: Passphrase (default) | Recovery key
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        UnlockModeSegmentButton(
                            label = "Passphrase",
                            selected = mode == RestoreUnlockMode.PASSPHRASE,
                            enabled = !isRestoring && !useSavedDeviceKey,
                            onClick = { mode = RestoreUnlockMode.PASSPHRASE },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("unlock_mode_passphrase"),
                        )
                        UnlockModeSegmentButton(
                            label = "Recovery key",
                            selected = mode == RestoreUnlockMode.RECOVERY_KEY,
                            enabled = !isRestoring && !useSavedDeviceKey,
                            onClick = { mode = RestoreUnlockMode.RECOVERY_KEY },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("unlock_mode_recovery_key"),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = secretInput,
                        onValueChange = { secretInput = it },
                        enabled = !isRestoring && !useSavedDeviceKey,
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        label = {
                            Text(
                                text = if (mode == RestoreUnlockMode.PASSPHRASE) {
                                    "Backup passphrase"
                                } else {
                                    "Printable recovery key"
                                },
                            )
                        },
                        textStyle = if (mode == RestoreUnlockMode.RECOVERY_KEY) {
                            MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        } else {
                            MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        placeholder = {
                            Text(
                                text = if (mode == RestoreUnlockMode.RECOVERY_KEY) {
                                    "K7M9-P4Q2-W8X3-R5T6..."
                                } else {
                                    "Enter backup passphrase"
                                },
                                fontFamily = if (mode == RestoreUnlockMode.RECOVERY_KEY) {
                                    FontFamily.Monospace
                                } else {
                                    FontFamily.Default
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            )
                        },
                        trailingIcon = if (mode == RestoreUnlockMode.PASSPHRASE) {
                            {
                                IconButton(
                                    onClick = { showSecret = !showSecret },
                                    enabled = !isRestoring && !useSavedDeviceKey,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("unlock_visibility_toggle"),
                                ) {
                                    Icon(
                                        imageVector = if (showSecret) {
                                            Icons.Outlined.VisibilityOff
                                        } else {
                                            Icons.Outlined.Visibility
                                        },
                                        contentDescription = if (showSecret) {
                                            "Hide passphrase"
                                        } else {
                                            "Show passphrase"
                                        },
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        visualTransformation = if (mode == RestoreUnlockMode.PASSPHRASE && !showSecret) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("unlock_credential_input"),
                    )

                    Text(
                        text = "Enter the passphrase or 256-bit recovery key from the device that created this archive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )

                    val errorText = pendingUnlock.errorMessage
                    if (errorText != null) {
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("unlock_error_text"),
                        )
                    }
                }

                // "Use this device's saved backup key" option
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !isRestoring) {
                            useSavedDeviceKey = !useSavedDeviceKey
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(
                        checked = useSavedDeviceKey,
                        onCheckedChange = { checked -> useSavedDeviceKey = checked },
                        enabled = !isRestoring,
                        colors = CheckboxDefaults.colors(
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

                if (isRestoring) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("unlock_progress_indicator"),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            if (useSavedDeviceKey) {
                                onUseSavedDeviceKey()
                            } else {
                                val credential = when (mode) {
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
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        modifier = Modifier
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
                        onClick = {
                            secretInput = ""
                            onDismiss()
                        },
                        enabled = !isRestoring,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                        modifier = Modifier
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
        }
    }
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

    val strengthLabel = remember(newPassphrase) {
        when {
            newPassphrase.isEmpty() -> "Minimum ${BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH} characters"
            newPassphrase.length < BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH ->
                "Strength: Too short (min ${BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH} chars)"
            newPassphrase.length < 12 -> "Strength: Fair"
            newPassphrase.any { it.isDigit() } && newPassphrase.any { !it.isLetterOrDigit() } ->
                "Strength: Strong"
            else -> "Strength: Good"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.40f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    newPassphrase = ""
                    confirmPassphrase = ""
                    onDismiss()
                },
            )
            .padding(horizontal = 24.dp)
            .testTag("set_passphrase_dialog"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(28.dp),
            shadowElevation = 12.dp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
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
                    visualTransformation = if (showPassphrase) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { showPassphrase = !showPassphrase },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = if (showPassphrase) {
                                    Icons.Outlined.VisibilityOff
                                } else {
                                    Icons.Outlined.Visibility
                                },
                                contentDescription = if (showPassphrase) {
                                    "Hide passphrase"
                                } else {
                                    "Show passphrase"
                                },
                            )
                        }
                    },
                    modifier = Modifier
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
                    visualTransformation = if (showPassphrase) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    modifier = Modifier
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
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("passphrase_error_text"),
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            newPassphrase = ""
                            confirmPassphrase = ""
                            onDismiss()
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("cancel_passphrase_btn"),
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            if (newPassphrase.length < BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH) {
                                localError =
                                    "Passphrase must be at least ${BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH} characters"
                            } else if (newPassphrase != confirmPassphrase) {
                                localError = "Passphrases do not match"
                            } else {
                                val chars = newPassphrase.toCharArray()
                                newPassphrase = ""
                                confirmPassphrase = ""
                                onSave(chars)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("save_passphrase_btn"),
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
    Surface(
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        shape = CircleShape,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Tab, onClick = onClick),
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
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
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
        modifier = Modifier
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
