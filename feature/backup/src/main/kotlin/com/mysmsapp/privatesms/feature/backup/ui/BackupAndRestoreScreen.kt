package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import java.text.NumberFormat
import java.util.Locale

data class VerifiedSnapshotUiModel(
    val documentId: String,
    val fileName: String,
    val sizeBytes: Long,
    val verifiedLabel: String = "Verified",
) {
    val formattedSize: String
        get() {
            val mb = sizeBytes.toDouble() / (1024.0 * 1024.0)
            return if (mb >= 0.1) {
                String.format(Locale.US, "%.1f MB", mb)
            } else {
                String.format(Locale.US, "%.1f KB", sizeBytes.toDouble() / 1024.0)
            }
        }

    val summaryRowText: String
        get() = "$fileName · $formattedSize · $verifiedLabel"
}

data class LowMemoryKdfPromptState(
    val requestedMemoryKiB: Int = Argon2idConfig.DEFAULT_MEMORY_KIB,
    val recommendedRetryMemoryKiB: Int = Argon2idConfig.MIN_MEMORY_KIB,
    val pbkdf2Iterations: Int = BackupKeyDerivation.PBKDF2_DEFAULT_ITERATIONS,
) {
    val requestedMemoryMiB: Int get() = requestedMemoryKiB / 1024
    val recommendedRetryMemoryMiB: Int get() = recommendedRetryMemoryKiB / 1024
    val formattedPbkdf2Iterations: String
        get() = NumberFormat.getIntegerInstance(Locale.US).format(pbkdf2Iterations)
}

data class BackupAndRestoreUiState(
    val folderDisplayPath: String = "SD Card / SMSBackups",
    val keepLastN: Int = 3,
    val activeKdfAlgorithm: Slot1KdfAlgorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
    val activeArgon2MemoryKiB: Int = Argon2idConfig.DEFAULT_MEMORY_KIB,
    val activePbkdf2Iterations: Int = BackupKeyDerivation.PBKDF2_DEFAULT_ITERATIONS,
    val verifiedSnapshots: List<VerifiedSnapshotUiModel> = emptyList(),
    val isDriveSupportedInFlavor: Boolean = BuildConfig.ALLOW_CLOUD_BACKUP,
    val isBackingUp: Boolean = false,
    val lowMemoryKdfPrompt: LowMemoryKdfPromptState? = null,
    val statusAnnouncement: String? = null,
) {
    val kdfBadgeLabel: String
        get() =
            when (activeKdfAlgorithm) {
                Slot1KdfAlgorithm.ARGON2ID_V13 -> "Argon2id (${activeArgon2MemoryKiB / 1024} MiB)"
                Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256 -> "PBKDF2 (${activePbkdf2Iterations / 1_000}k)"
            }

    companion object {
        fun previewMockupState(
            showLowMemorySheet: Boolean = true,
            isDriveSupportedInFlavor: Boolean = false,
            activeKdfAlgorithm: Slot1KdfAlgorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
            activeArgon2MemoryKiB: Int = Argon2idConfig.DEFAULT_MEMORY_KIB,
        ): BackupAndRestoreUiState =
            BackupAndRestoreUiState(
                folderDisplayPath = "SD Card / SMSBackups",
                keepLastN = 3,
                activeKdfAlgorithm = activeKdfAlgorithm,
                activeArgon2MemoryKiB = activeArgon2MemoryKiB,
                verifiedSnapshots =
                    listOf(
                        VerifiedSnapshotUiModel(
                            documentId = "doc-1",
                            fileName = "backup-2026-12-05.psmsbak",
                            sizeBytes = 3_670_016L,
                        ),
                        VerifiedSnapshotUiModel(
                            documentId = "doc-2",
                            fileName = "backup-2026-11-28.psmsbak",
                            sizeBytes = 3_565_158L,
                        ),
                    ),
                isDriveSupportedInFlavor = isDriveSupportedInFlavor,
                lowMemoryKdfPrompt = if (showLowMemorySheet) LowMemoryKdfPromptState() else null,
            )
    }
}

@Composable
fun BackupAndRestoreScreen(
    state: BackupAndRestoreUiState,
    onNavigateBack: () -> Unit = {},
    onBackUpNow: () -> Unit = {},
    onChooseSafFolder: () -> Unit = {},
    onConfigureGoogleDrive: () -> Unit = {},
    onRetryLowMemoryArgon2id: () -> Unit = {},
    onConsentPbkdf2Once: () -> Unit = {},
    onCancelLowMemoryBackup: () -> Unit = {},
) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .testTag("backup_and_restore_root"),
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                BackupAndRestoreTopBar(
                    isOfflineFlavor = !state.isDriveSupportedInFlavor,
                    onNavigateBack = onNavigateBack,
                )
            },
        ) { innerPadding ->
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                LocalSafFolderCard(state = state)

                RecentVerifiedSnapshotsCard(state = state)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = onBackUpNow,
                        enabled = !state.isBackingUp,
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("backup_restore_now_btn"),
                    ) {
                        Text(
                            text = if (state.isBackingUp) "Backing up..." else "Back up now",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    OutlinedButton(
                        onClick = onChooseSafFolder,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.primary,
                            ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("backup_restore_choose_folder_btn"),
                    ) {
                        Text(
                            text = "Choose folder",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                // Strictly hide Google Drive controls in the offline flavor.
                if (state.isDriveSupportedInFlavor) {
                    GoogleDriveBackupCard(onConfigureGoogleDrive = onConfigureGoogleDrive)
                }

                if (state.statusAnnouncement != null) {
                    Text(
                        text = state.statusAnnouncement,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("backup_restore_status_text"),
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        val prompt = state.lowMemoryKdfPrompt
        if (prompt != null) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                        .testTag("low_memory_kdf_scrim"),
            )
            LowMemoryKdfConsentSheet(
                prompt = prompt,
                onRetryLowMemoryArgon2id = onRetryLowMemoryArgon2id,
                onConsentPbkdf2Once = onConsentPbkdf2Once,
                onCancelBackup = onCancelLowMemoryBackup,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun BackupAndRestoreTopBar(
    isOfflineFlavor: Boolean,
    onNavigateBack: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("backup_restore_back_btn"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = "Backup & Restore",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = CircleShape,
                modifier = Modifier.testTag("privacy_mode_badge"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (isOfflineFlavor) "Offline Private" else "End-to-End Private",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun LocalSafFolderCard(state: BackupAndRestoreUiState) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("local_saf_folder_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Local SAF Folder",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .semantics {
                                contentDescription = "Key derivation algorithm ${state.kdfBadgeLabel}"
                            }.testTag("slot1_kdf_badge"),
                ) {
                    Text(
                        text = state.kdfBadgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Folder path",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = state.folderDisplayPath,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("local_saf_folder_path"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Retention rule",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Keep last ${state.keepLastN} verified snapshots",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("retention_rule_text"),
                )
            }
        }
    }
}

@Composable
private fun RecentVerifiedSnapshotsCard(state: BackupAndRestoreUiState) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("recent_verified_snapshots_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Recent Verified Snapshots",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }

            if (state.verifiedSnapshots.isEmpty()) {
                Text(
                    text = "No verified .psmsbak snapshots yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.verifiedSnapshots.forEachIndexed { index, snapshot ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                                    .testTag("snapshot_row_$index"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = "Verified",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = snapshot.summaryRowText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (index < state.verifiedSnapshots.lastIndex) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                        }
                    }
                }
            }

            Text(
                text = "Previous backups stay intact until verification completes",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GoogleDriveBackupCard(onConfigureGoogleDrive: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("google_drive_backup_card"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CloudUpload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Column {
                    Text(
                        text = "Google Drive Backup",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Optional E2E encrypted cloud mirror",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(
                onClick = onConfigureGoogleDrive,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("configure_google_drive_btn"),
            ) {
                Text(
                    text = "Manage",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
fun LowMemoryKdfConsentSheet(
    prompt: LowMemoryKdfPromptState,
    onRetryLowMemoryArgon2id: () -> Unit,
    onConsentPbkdf2Once: () -> Unit,
    onCancelBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        color = extended.surfaceLowest,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        shadowElevation = 12.dp,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("low_memory_kdf_sheet"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(top = 12.dp, bottom = 24.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .width(32.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                        .align(Alignment.CenterHorizontally),
            )

            Spacer(modifier = Modifier.height(16.dp))

            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(extended.secondaryFixed),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = "Low memory warning",
                    tint = extended.onSecondaryFixedVariant,
                    modifier = Modifier.size(24.dp),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Low memory for ${prompt.requestedMemoryMiB} MiB Argon2id",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier
                        .semantics { heading() }
                        .testTag("low_memory_kdf_sheet_title"),
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text =
                    "Your phone ran out of memory while deriving a ${prompt.requestedMemoryMiB} MiB " +
                        "Argon2id backup key. Your existing SAF snapshots were not modified. Choose how to protect this backup:",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(24.dp))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onRetryLowMemoryArgon2id,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("retry_16mib_argon2id_btn"),
                ) {
                    Text(
                        text = "Retry with ${prompt.recommendedRetryMemoryMiB} MiB Argon2id (Recommended)",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                OutlinedButton(
                    onClick = onConsentPbkdf2Once,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("consent_pbkdf2_once_btn"),
                ) {
                    Text(
                        text = "Use PBKDF2 (${prompt.formattedPbkdf2Iterations} iterations) once",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                TextButton(
                    onClick = onCancelBackup,
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("cancel_low_memory_backup_btn"),
                ) {
                    Text(
                        text = "Cancel backup",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
