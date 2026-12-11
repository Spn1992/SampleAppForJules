package com.mysmsapp.privatesms.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.RestrictedSettingsUnlockChecklistContent
import com.mysmsapp.privatesms.core.model.OemSkin

object SettingsTestTags {
    const val LOST_ROLE_BANNER = "lost_default_sms_banner"
    const val BANNER_RESTORE_BUTTON = "lost_default_sms_restore_button"
    const val SETTINGS_RESTORE_ROLE_BUTTON = "settings_restore_role_button"
    const val SETTINGS_OPEN_APP_INFO_BUTTON = "settings_open_app_info_button"
    const val SETTINGS_RETRY_ROLE_BUTTON = "settings_retry_role_button"
    const val SETTINGS_OPEN_BACKUP_BUTTON = "settings_open_backup_button"
}

/**
 * Prominent banner displayed in Inbox / Home whenever `RoleManager.ROLE_SMS` is lost after
 * onboarding (`Success metric 3`, `Requirement 7`, `SPEC.md` Section 4.1).
 */
@Composable
fun LostDefaultSmsBanner(
    appName: String,
    onRestoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(SettingsTestTags.LOST_ROLE_BANNER)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "$appName is no longer your default SMS app",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }

            Text(
                text = "SMS reading, receiving, and background sorting are paused to protect your privacy and obey Android policy. Existing saved rules and local categories remain intact.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )

            Button(
                onClick = onRestoreClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(SettingsTestTags.BANNER_RESTORE_BUTTON),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Text(
                    text = "Restore Default SMS Access",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onBackClick: (() -> Unit)?,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    onOpenBackupClick: (() -> Unit)? = null,
    onOpenRecycleBinClick: (() -> Unit)? = null,
    onOpenPrivateVaultClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val roleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        viewModel.onSmsRoleRequestResult()
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.onForegroundResume()
        onPauseOrDispose { }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                SettingsEffect.LaunchSmsRoleRequest -> {
                    runCatching {
                        roleLauncher.launch(viewModel.buildRequestSmsRoleIntent())
                    }.onFailure {
                        viewModel.onSmsRoleRequestResult()
                    }
                }

                SettingsEffect.OpenAppInfoSettings -> {
                    runCatching {
                        context.startActivity(viewModel.buildAppInfoSettingsIntent())
                    }
                }
            }
        }
    }

    SettingsScreen(
        uiState = uiState,
        onBackClick = onBackClick,
        onRestoreDefaultSmsClick = viewModel::onRestoreDefaultSmsClicked,
        onOpenAppInfoClick = viewModel::onOpenAppInfoClicked,
        onRetryRolePromptClick = viewModel::onManualRetryRoleClicked,
        onToggleOemGuide = viewModel::onToggleOemGuide,
        onSelectOemSkin = viewModel::onSelectOemSkin,
        onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
        onOpenBackupClick = onOpenBackupClick,
        onOpenRecycleBinClick = onOpenRecycleBinClick,
        onOpenPrivateVaultClick = onOpenPrivateVaultClick,
        modifier = modifier,
    )
}

@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onBackClick: (() -> Unit)?,
    onRestoreDefaultSmsClick: () -> Unit,
    onOpenAppInfoClick: () -> Unit,
    onRetryRolePromptClick: () -> Unit,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    onOpenBackupClick: (() -> Unit)? = null,
    onOpenRecycleBinClick: (() -> Unit)? = null,
    onOpenPrivateVaultClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onBackClick != null) {
                        IconButton(
                            onClick = onBackClick,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Go back",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        text = "Settings & Permissions",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                OfflinePrivateBadge()
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Default SMS Role Status Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = if (uiState.isSmsRoleHeld) {
                    MaterialTheme.colorScheme.surfaceContainerLow
                } else {
                    MaterialTheme.colorScheme.errorContainer
                },
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (uiState.isSmsRoleHeld) {
                                Icons.Filled.CheckCircle
                            } else {
                                Icons.Filled.WarningAmber
                            },
                            contentDescription = null,
                            tint = if (uiState.isSmsRoleHeld) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                        )
                        Text(
                            text = if (uiState.isSmsRoleHeld) {
                                "Default SMS app: Active"
                            } else {
                                "Default SMS app: Inactive (Paused)"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = if (uiState.isSmsRoleHeld) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                        )
                    }

                    Text(
                        text = if (uiState.isSmsRoleHeld) {
                            "${uiState.appName} holds RoleManager.ROLE_SMS and classifies messages offline."
                        } else {
                            "When another messaging app becomes default, ${uiState.appName} immediately stops reading SMS until you restore default SMS access."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.isSmsRoleHeld) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onErrorContainer
                        },
                    )

                    if (!uiState.isSmsRoleHeld && !uiState.showRestrictedUnlockGuide) {
                        Button(
                            onClick = onRestoreDefaultSmsClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_RESTORE_ROLE_BUTTON),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        ) {
                            Text(
                                text = "Restore Default SMS",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            // Reused RestrictedSettingsUnlockChecklistContent when ROLE_SMS is lost and guarded (Requirement 7)
            if (!uiState.isSmsRoleHeld && uiState.showRestrictedUnlockGuide) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        RestrictedSettingsUnlockChecklistContent(
                            appName = uiState.appName,
                            phase = uiState.unlockPhase,
                            selectedOemSkin = uiState.selectedOemSkin,
                            isOemGuideExpanded = uiState.isOemGuideExpanded,
                            statusAnnouncement = uiState.statusAnnouncement,
                            onToggleOemGuide = onToggleOemGuide,
                            onSelectOemSkin = onSelectOemSkin,
                        )

                        Button(
                            onClick = onOpenAppInfoClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_OPEN_APP_INFO_BUTTON),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                        ) {
                            Text(
                                text = "Open App Info",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        TextButton(
                            onClick = onRetryRolePromptClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_RETRY_ROLE_BUTTON),
                            shape = CircleShape,
                        ) {
                            Text(
                                text = "I enabled it, try again",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            if (onOpenVaultAndRecycleBinClick != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Private Vault & 30-Day Recycle Bin",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Manage encrypted Private Conversations, review 30-day Recycle Bin items, or restore hidden messages before switching default SMS apps.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = onOpenVaultAndRecycleBinClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("settings_open_vault_recycle_bin_button"),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        ) {
                            Text(
                                text = "Open Vault & Recycle Bin",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            // Install Source & Privacy Diagnostics Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Install & Privacy Summary",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Package: ${uiState.packageName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Install source: ${uiState.installSource.sourceKind.name} (API ${uiState.installSource.sdkInt})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Notifications permission: ${if (uiState.isNotificationsGranted) "Granted" else "Not granted"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Network access: Disabled (offline-only build)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (onOpenRecycleBinClick != null || onOpenPrivateVaultClick != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Recycle Bin & Private Vault",
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Trashed messages remain in Android SMS storage for 30 days to survive uninstall. Private Vault encrypts chats and removes cleartext copies from Android SMS storage.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (onOpenRecycleBinClick != null) {
                                Button(
                                    onClick = onOpenRecycleBinClick,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_open_recycle_bin_button"),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    ),
                                ) {
                                    Text(
                                        text = "Recycle Bin",
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                            if (onOpenPrivateVaultClick != null) {
                                Button(
                                    onClick = onOpenPrivateVaultClick,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_open_private_vault_button"),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    ),
                                ) {
                                    Text(
                                        text = "Private Vault",
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (onOpenBackupClick != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Encrypted Backup & Restore",
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Manage persistent SAF backup folders, recovery keys, and `.psmsbak` archive restore.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = onOpenBackupClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(SettingsTestTags.SETTINGS_OPEN_BACKUP_BUTTON),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        ) {
                            Text(
                                text = "Backup & Restore",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}
