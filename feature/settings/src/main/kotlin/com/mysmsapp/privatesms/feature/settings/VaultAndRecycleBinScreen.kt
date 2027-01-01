package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry

/**
 * Primary `Vault & Recycle Bin` hub screen matching the approved Stitch design
 * (`0e20fc6b46954d77b442ac4857ad4ac1`).
 */
@Composable
@Suppress("LongParameterList")
fun VaultAndRecycleBinScreen(
    inventory: VaultTrashInventory?,
    statusMessage: String? = null,
    onNavigateBack: () -> Unit,
    onManageVaultClick: () -> Unit,
    onReviewRecycleBinClick: () -> Unit,
    onEmptyRecycleBinClick: () -> Unit,
    onRestoreOrBackupBeforeSwitchingClick: () -> Unit,
    onCheckDefaultSmsStatusClick: () -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = inventory == null,
    statusSeverity: AccessibleStatusBannerSeverity = AccessibleStatusBannerSeverity.Info,
    onDismissStatusMessage: (() -> Unit)? = null,
    authFeedbackMessage: String? = null,
    onDismissAuthFeedback: (() -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null,
    unacknowledgedIntrusionCount: Int = 0,
    intrusionAuditEntries: List<PinIntrusionAuditEntry> = emptyList(),
    onDismissIntrusionAlert: () -> Unit = {},
    onClearIntrusionHistory: () -> Unit = {},
    formatIntrusionTimestamp: ((Long) -> String)? = null,
    recycleBinRetentionWindow: RecycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_30,
    onSelectRecycleBinRetention: ((RecycleBinRetentionWindow) -> Unit)? = null,
) {
    FlagSecureScreenEffect(enabled = true)
    val effectiveLoading = isLoading || inventory == null
    val isVaultAuthenticated = !effectiveLoading && inventory != null && !inventory.isVaultBiometricLocked

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("vault_recycle_bin_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = {
            if (snackbarHostState != null) {
                SnackbarHost(hostState = snackbarHostState)
            }
        },
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.vault_bin_screen_title),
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
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AssuranceBannerCard()

                if (!statusMessage.isNullOrBlank()) {
                    AccessibleStatusBanner(
                        message = statusMessage,
                        severity = statusSeverity,
                        hasInteractiveTrailingContent = onDismissStatusMessage != null,
                        trailingContent =
                            onDismissStatusMessage?.let { onDismiss ->
                                {
                                    BannerDismissButton(
                                        onDismiss = onDismiss,
                                        testTag = "vault_status_banner_dismiss",
                                    )
                                }
                            },
                        modifier = Modifier.testTag("vault_status_banner"),
                    )
                }

                if (!authFeedbackMessage.isNullOrBlank()) {
                    AccessibleStatusBanner(
                        message = authFeedbackMessage,
                        severity = AccessibleStatusBannerSeverity.Error,
                        hasInteractiveTrailingContent = onDismissAuthFeedback != null,
                        trailingContent =
                            onDismissAuthFeedback?.let { onDismiss ->
                                {
                                    BannerDismissButton(
                                        onDismiss = onDismiss,
                                        testTag = "vault_hub_auth_feedback_dismiss",
                                    )
                                }
                            },
                        modifier = Modifier.testTag("vault_hub_auth_feedback_banner"),
                    )
                }

                VaultIntrusionAlertBannerSection(
                    isAuthenticated = isVaultAuthenticated,
                    unacknowledgedCount = unacknowledgedIntrusionCount,
                    onDismiss = onDismissIntrusionAlert,
                )

                PrivateVaultInventoryCard(
                    inventory = if (effectiveLoading) null else inventory,
                    onManageVaultClick = onManageVaultClick,
                )

                VaultIntrusionHistoryCardSection(
                    isAuthenticated = isVaultAuthenticated,
                    entries = intrusionAuditEntries,
                    onClearHistory = onClearIntrusionHistory,
                    formatTimestamp = formatIntrusionTimestamp,
                )

                RecycleBinInventoryCard(
                    inventory = if (effectiveLoading) null else inventory,
                    recycleBinRetentionWindow = recycleBinRetentionWindow,
                    onSelectRecycleBinRetention = onSelectRecycleBinRetention,
                    onReviewClick = onReviewRecycleBinClick,
                    onEmptyBinClick = onEmptyRecycleBinClick,
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            DefaultSmsOffboardingCard(
                onRestoreOrBackupClick = onRestoreOrBackupBeforeSwitchingClick,
                onCheckDefaultStatusClick = onCheckDefaultSmsStatusClick,
            )
        }
    }
}

@Composable
internal fun VaultTopBar(
    title: String,
    onNavigateBack: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        ScreenTopBar(
            title = title,
            titleStyle = MaterialTheme.typography.headlineMedium,
            titleColor = MaterialTheme.colorScheme.onSurface,
            onNavigateBack = onNavigateBack,
            backIcon = Icons.AutoMirrored.Outlined.ArrowBack,
            backContentDescription = stringResource(R.string.vault_bin_nav_back),
            backButtonTestTag = "nav_back_button",
            leadingSpacing = 4.dp,
            trailingActions = trailingAction?.let { action -> { action() } },
            modifier =
                Modifier
                    .statusBarsPadding()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun AssuranceBannerCard() {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.primaryFixed.copy(alpha = 0.30f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("assurance_zero_cleartext_card"),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier =
                    Modifier
                        .padding(top = 2.dp)
                        .size(36.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(extended.primaryFixed.copy(alpha = 0.60f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.assurance_card_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = extended.onPrimaryFixed,
                )
                Text(
                    text = stringResource(R.string.assurance_card_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PrivateVaultInventoryCard(
    inventory: VaultTrashInventory?,
    onManageVaultClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val isLoading = inventory == null
    val countSubtitle =
        if (inventory != null) {
            if (inventory.isVaultBiometricLocked) {
                stringResource(R.string.private_vault_counts_locked_masked)
            } else {
                val conversationsLabel =
                    pluralStringResource(
                        R.plurals.private_vault_conversations_count,
                        inventory.vaultConversationCount,
                        inventory.vaultConversationCount,
                    )
                val mmsPhotosLabel =
                    pluralStringResource(
                        R.plurals.private_vault_mms_photos_count,
                        inventory.vaultMmsPhotoCount,
                        inventory.vaultMmsPhotoCount,
                    )
                stringResource(R.string.private_vault_counts_format, conversationsLabel, mmsPhotosLabel)
            }
        } else {
            null
        }
    val loadingStatusText = stringResource(R.string.private_vault_badge_loading)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("private_vault_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            InventoryCardHeader(
                icon = Icons.Outlined.Lock,
                title = stringResource(R.string.private_vault_title),
                subtitle = countSubtitle,
                loadingSubtitleWidth = 160.dp,
                loadingSubtitleTag = "private_vault_loading_placeholder",
            )
            if (isLoading) {
                StatusPillBadge(
                    label = loadingStatusText,
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("private_vault_loading_badge"),
                )
            } else {
                StatusPillBadge(
                    label =
                        if (inventory.isVaultBiometricLocked) {
                            stringResource(R.string.private_vault_badge_locked)
                        } else {
                            stringResource(R.string.private_vault_badge_unlocked)
                        },
                )
            }
            Text(
                text = stringResource(R.string.private_vault_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PrivateSmsPrimaryButton(
                onClick = onManageVaultClick,
                shape = MaterialTheme.shapes.medium,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("manage_vault_button"),
            ) {
                Text(
                    text = stringResource(R.string.private_vault_manage_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun RecycleBinInventoryCard(
    inventory: VaultTrashInventory?,
    recycleBinRetentionWindow: RecycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_30,
    onSelectRecycleBinRetention: ((RecycleBinRetentionWindow) -> Unit)? = null,
    onReviewClick: () -> Unit,
    onEmptyBinClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    var showRetentionSheet by remember { mutableStateOf(false) }
    val isLoading = inventory == null
    val messageCount = inventory?.recycleBinMessageCount ?: 0
    val leadItemTitle = inventory?.recycleBinLeadItemTitle
    val loadingStatusText = stringResource(R.string.recycle_bin_loading_status)
    val badgeContainerColor: Color
    val badgeContentColor: Color
    val countSubtitle: String?
    val description: String?
    if (inventory == null) {
        badgeContainerColor = MaterialTheme.colorScheme.surfaceContainer
        badgeContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        countSubtitle = null
        description = null
    } else {
        badgeContainerColor = extended.primaryFixed.copy(alpha = 0.45f)
        badgeContentColor = MaterialTheme.colorScheme.primary
        countSubtitle =
            pluralStringResource(
                R.plurals.recycle_bin_counts_format,
                messageCount,
                messageCount,
                recycleBinRetentionWindow.days,
            )
        description =
            when {
                messageCount <= 0 || leadItemTitle.isNullOrBlank() ->
                    stringResource(R.string.recycle_bin_empty_description, recycleBinRetentionWindow.days)
                messageCount == 1 ->
                    stringResource(R.string.recycle_bin_single_item_format, leadItemTitle)
                else ->
                    stringResource(R.string.recycle_bin_lead_and_others_format, leadItemTitle, messageCount - 1)
            }
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("recycle_bin_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            InventoryCardHeader(
                icon = Icons.Outlined.AutoDelete,
                title = stringResource(R.string.recycle_bin_title),
                subtitle = countSubtitle,
                loadingSubtitleWidth = 120.dp,
                loadingSubtitleTag = "recycle_bin_loading_placeholder",
            )
            StatusPillBadge(
                label = stringResource(R.string.recycle_bin_badge_encrypted),
                containerColor = badgeContainerColor,
                contentColor = badgeContentColor,
            )
            if (description == null) {
                Box(
                    modifier =
                        Modifier
                            .height(16.dp)
                            .width(220.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = loadingStatusText
                            }.testTag("recycle_bin_loading_description_placeholder"),
                )
            } else {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onSelectRecycleBinRetention != null) {
                PrivateSmsInteractiveRowSurface(
                    onClick = { showRetentionSheet = true },
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, extended.cardBorder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("recycle_bin_retention_trigger"),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.recycle_bin_retention_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text =
                                    stringResource(
                                        R.string.recycle_bin_retention_days_option,
                                        recycleBinRetentionWindow.days,
                                    ),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onReviewClick,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, extended.controlBorder),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = extended.surfaceLowest,
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("review_recycle_bin_button"),
                ) {
                    Text(
                        text = stringResource(R.string.recycle_bin_review_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                val canEmptyBin = !isLoading && messageCount > 0
                TextButton(
                    onClick = onEmptyBinClick,
                    enabled = canEmptyBin,
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("empty_recycle_bin_button"),
                ) {
                    Text(
                        text = stringResource(R.string.recycle_bin_empty_cta),
                        style = MaterialTheme.typography.labelLarge,
                        color =
                            if (canEmptyBin) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                    )
                }
            }
        }
    }

    if (showRetentionSheet && onSelectRecycleBinRetention != null) {
        MySmsModalBottomSheet(
            onDismissRequest = { showRetentionSheet = false },
            testTag = "recycle_bin_retention_sheet",
            securePolicy = SecureFlagPolicy.SecureOn,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RecycleBinRetentionSelector(
                    selectedWindow = recycleBinRetentionWindow,
                    onSelect = { window ->
                        onSelectRecycleBinRetention(window)
                        showRetentionSheet = false
                    },
                )
            }
        }
    }
}

@Composable
private fun RecycleBinRetentionSelector(
    selectedWindow: RecycleBinRetentionWindow,
    onSelect: ((RecycleBinRetentionWindow) -> Unit)?,
) {
    if (onSelect == null) return
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("recycle_bin_retention_selector"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.recycle_bin_retention_label),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RecycleBinRetentionWindow.entries.forEach { window ->
                SettingsSelectablePill(
                    label = stringResource(R.string.recycle_bin_retention_days_option, window.days),
                    selected = window == selectedWindow,
                    onClick = { onSelect(window) },
                    testTag = "recycle_bin_retention_option_${window.days}_days",
                )
            }
        }
    }
}

@Composable
private fun DefaultSmsOffboardingCard(
    onRestoreOrBackupClick: () -> Unit,
    onCheckDefaultStatusClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("default_sms_offboarding_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionHeader(
                    title = stringResource(R.string.offboarding_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.offboarding_card_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onRestoreOrBackupClick,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, extended.controlBorder),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = extended.surfaceLowest,
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("restore_or_backup_before_switching_button"),
                ) {
                    Text(
                        text = stringResource(R.string.offboarding_card_primary_cta),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                TextButton(
                    onClick = onCheckDefaultStatusClick,
                    shape = MaterialTheme.shapes.small,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("check_default_sms_status_button"),
                ) {
                    Text(
                        text = stringResource(R.string.offboarding_card_secondary_cta),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun InventoryCardHeader(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    loadingSubtitleWidth: Dp,
    loadingSubtitleTag: String,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = extended.surfaceContainerLow,
            border = BorderStroke(1.dp, extended.cardBorder),
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SectionHeader(
                title = title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Box(
                    modifier =
                        Modifier
                            .padding(vertical = 3.dp)
                            .height(14.dp)
                            .width(loadingSubtitleWidth)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .testTag(loadingSubtitleTag),
                )
            }
        }
    }
}

@Composable
private fun StatusPillBadge(
    label: String,
    modifier: Modifier = Modifier,
    containerColor: Color = LocalPrivateSmsExtendedColors.current.primaryFixed.copy(alpha = 0.45f),
    contentColor: Color = MaterialTheme.colorScheme.primary,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        modifier = modifier,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
internal fun BannerDismissButton(
    onDismiss: () -> Unit,
    testTag: String,
) {
    IconButton(
        onClick = onDismiss,
        modifier = Modifier.testTag(testTag),
    ) {
        Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = stringResource(R.string.vault_banner_dismiss_cd),
        )
    }
}
