package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager

@Composable
fun BackupSettingsRoute(
    viewModel: BackupSettingsViewModel,
    onNavigateBack: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context: Context = LocalContext.current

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
            val archiveBytes = context.contentResolver.openInputStream(selectedFileUri)
                ?.use { it.readBytes() }
            if (archiveBytes != null) {
                viewModel.onRestoreArchiveSelected(archiveBytes)
            }
        }
    }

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
        onClickSchedule = { viewModel.onOpenScheduleDialog(true) },
        onDismissScheduleDialog = { viewModel.onOpenScheduleDialog(false) },
        onUpdateSchedule = viewModel::onUpdateSchedule,
        onClickRetention = { viewModel.onOpenRetentionDialog(true) },
        onDismissRetentionDialog = { viewModel.onOpenRetentionDialog(false) },
        onUpdateRetention = viewModel::onUpdateRetention,
        onClickPassphraseSetup = { viewModel.onOpenPassphraseSetupDialog(true) },
        onDismissPassphraseSetupDialog = { viewModel.onOpenPassphraseSetupDialog(false) },
        onSubmitPassphraseSetup = viewModel::onConfigureBackupPassphrase,
        onClickVerifyLatestBackup = { viewModel.onRequestManualDecryptVerification() },
        onClickRecoveryKey = { viewModel.onOpenRecoveryKeyDialog(true) },
        onDismissRecoveryKeyDialog = { viewModel.onOpenRecoveryKeyDialog(false) },
        onClickRestoreFile = {
            openBackupDocumentLauncher.launch(arrayOf("application/octet-stream", "*/*"))
        },
        onSubmitUnlockCredential = viewModel::onSubmitUnlockCredential,
        onDismissUnlockDialog = viewModel::onDismissUnlockDialog,
        onConfirmRestoreConflict = viewModel::onResolveRestoreConflict,
        onCancelRestoreConflict = viewModel::onCancelPendingRestore,
    )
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
    onClickSchedule: () -> Unit = {},
    onDismissScheduleDialog: () -> Unit = {},
    onUpdateSchedule: (ScheduleFrequency, Boolean) -> Unit = { _, _ -> },
    onClickRetention: () -> Unit = {},
    onDismissRetentionDialog: () -> Unit = {},
    onUpdateRetention: (Int) -> Unit = {},
    onClickPassphraseSetup: () -> Unit = {},
    onDismissPassphraseSetupDialog: () -> Unit = {},
    onSubmitPassphraseSetup: (CharArray) -> Unit = {},
    onClickVerifyLatestBackup: () -> Unit = {},
    onClickRecoveryKey: () -> Unit = {},
    onDismissRecoveryKeyDialog: () -> Unit = {},
    onClickRestoreFile: () -> Unit = {},
    onSubmitUnlockCredential: (Boolean, CharArray) -> Unit = { _, _ -> },
    onDismissUnlockDialog: () -> Unit = {},
    onConfirmRestoreConflict: (Boolean) -> Unit = {},
    onCancelRestoreConflict: () -> Unit = {},
) {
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
                onClickPassphraseSetup = onClickPassphraseSetup,
                onClickVerifyLatestBackup = onClickVerifyLatestBackup,
                onClickRecoveryKey = onClickRecoveryKey,
                onClickRestoreFile = onClickRestoreFile,
            )

            if (state.statusMessage != null) {
                Text(
                    text = state.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .testTag("status_feedback_text"),
                )
            }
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
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier.testTag("keep_visible_drive_file_btn"),
                ) {
                    Text("Keep visible drive.file")
                }
            },
        )
    }

    if (state.showRecoveryKeyDialog) {
        AlertDialog(
            onDismissRequest = onDismissRecoveryKeyDialog,
            title = { Text("Printable recovery key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.printableRecoveryKey.isNotBlank()) {
                        Text(
                            "Write down or print this 256-bit recovery key now. It is never stored on disk; " +
                                "either your passphrase or this key can decrypt .psmsbak archives on a new phone.",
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
                    } else {
                        Text(
                            "For your security, recovery keys and passphrases are never stored on this device. " +
                                "To generate a new hybrid key pair and view a fresh printable recovery key, set a new backup passphrase.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onDismissRecoveryKeyDialog,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Done")
                }
            },
            dismissButton = if (state.printableRecoveryKey.isBlank()) {
                {
                    TextButton(
                        onClick = {
                            onDismissRecoveryKeyDialog()
                            onClickPassphraseSetup()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Set new passphrase")
                    }
                }
            } else {
                null
            },
        )
    }

    if (state.showPassphraseSetupDialog) {
        var passphraseInput by remember { mutableStateOf("") }
        var confirmInput by remember { mutableStateOf("") }
        val mismatch = confirmInput.isNotEmpty() && passphraseInput != confirmInput
        val canSubmit = passphraseInput.length >= 8 && passphraseInput == confirmInput

        AlertDialog(
            onDismissRequest = onDismissPassphraseSetupDialog,
            title = { Text("Set backup passphrase") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Only the Tink hybrid public key is stored on this phone for unattended backups. " +
                            "Your passphrase is never saved on disk.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = passphraseInput,
                        onValueChange = { passphraseInput = it },
                        label = { Text("Backup passphrase (min 8 chars)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("setup_passphrase_input"),
                    )
                    OutlinedTextField(
                        value = confirmInput,
                        onValueChange = { confirmInput = it },
                        label = { Text("Confirm passphrase") },
                        singleLine = true,
                        isError = mismatch,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("setup_passphrase_confirm_input"),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val chars = passphraseInput.toCharArray()
                        passphraseInput = ""
                        confirmInput = ""
                        onSubmitPassphraseSetup(chars)
                    },
                    enabled = canSubmit,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_passphrase_setup_btn"),
                ) {
                    Text("Save & generate key")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissPassphraseSetupDialog,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel")
                }
            },
        )
    }

    val pendingUnlock = state.pendingUnlockAction
    if (pendingUnlock != null) {
        var useRecoveryKey by remember(pendingUnlock) { mutableStateOf(false) }
        var secretInput by remember(pendingUnlock) { mutableStateOf("") }
        val titleText = when (pendingUnlock) {
            is PendingUnlockAction.Restore -> "Unlock .psmsbak to restore"
            is PendingUnlockAction.VerifyArchive -> "Decrypt-verify .psmsbak archive"
        }
        val actionLabel = when (pendingUnlock) {
            is PendingUnlockAction.Restore -> "Decrypt & restore"
            is PendingUnlockAction.VerifyArchive -> "Decrypt & verify"
        }

        AlertDialog(
            onDismissRequest = onDismissUnlockDialog,
            title = { Text(titleText) },
            text = {
                ArchiveUnlockDialogBody(
                    useRecoveryKey = useRecoveryKey,
                    onSelectRecoveryKeyMode = { useRecoveryKey = it },
                    secretInput = secretInput,
                    onSecretInputChange = { secretInput = it },
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val chars = secretInput.toCharArray()
                        secretInput = ""
                        onSubmitUnlockCredential(useRecoveryKey, chars)
                    },
                    enabled = secretInput.isNotBlank(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_unlock_archive_btn"),
                ) {
                    Text(actionLabel)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissUnlockDialog,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel")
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
                        contentColor = MaterialTheme.colorScheme.onPrimary,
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
                        contentColor = MaterialTheme.colorScheme.onPrimary,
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
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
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
    onClickPassphraseSetup: () -> Unit,
    onClickVerifyLatestBackup: () -> Unit,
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
                    icon = Icons.Outlined.Key,
                    label = "View printable recovery key",
                    onClick = onClickRecoveryKey,
                    testTag = "recovery_key_row",
                )
            }
        }

        Button(
            onClick = onClickRestoreFile,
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
                text = "Restore from .psmsbak file",
                style = MaterialTheme.typography.labelLarge,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onClickPassphraseSetup,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("passphrase_setup_row"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (state.isEncryptionConfigured) "Rotate passphrase" else "Set passphrase",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onClickVerifyLatestBackup,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("verify_latest_backup_row"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.VerifiedUser,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Decrypt-verify",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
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

@Composable
internal fun ArchiveUnlockDialogBody(
    useRecoveryKey: Boolean,
    onSelectRecoveryKeyMode: (Boolean) -> Unit,
    secretInput: String,
    onSecretInputChange: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Enter your backup passphrase or printable recovery key. Secrets are zeroized from memory immediately after key derivation.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !useRecoveryKey,
                onClick = { onSelectRecoveryKeyMode(false) },
                label = { Text("Passphrase") },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("unlock_mode_passphrase_chip"),
            )
            FilterChip(
                selected = useRecoveryKey,
                onClick = { onSelectRecoveryKeyMode(true) },
                label = { Text("Recovery key") },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("unlock_mode_recovery_chip"),
            )
        }
        OutlinedTextField(
            value = secretInput,
            onValueChange = onSecretInputChange,
            placeholder = {
                Text(if (useRecoveryKey) "Printable recovery key" else "Backup passphrase")
            },
            singleLine = true,
            visualTransformation = if (useRecoveryKey) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("unlock_secret_input"),
        )
    }
}
