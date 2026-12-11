package com.mysmsapp.privatesms.feature.settings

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.VaultTrashInventory

/**
 * Primary `Vault & Recycle Bin` hub screen matching the approved Stitch design
 * (`0e20fc6b46954d77b442ac4857ad4ac1`).
 */
@Composable
fun VaultAndRecycleBinScreen(
    inventory: VaultTrashInventory,
    statusMessage: String? = null,
    onNavigateBack: () -> Unit,
    onManageVaultClick: () -> Unit,
    onReviewRecycleBinClick: () -> Unit,
    onEmptyRecycleBinClick: () -> Unit,
    onRestoreOrBackupBeforeSwitchingClick: () -> Unit,
    onCheckDefaultSmsStatusClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("vault_recycle_bin_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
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
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = extended.primaryFixed.copy(alpha = 0.35f),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("vault_status_banner"),
                    ) {
                        Text(
                            text = statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = extended.onPrimaryFixed,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }

                PrivateVaultInventoryCard(
                    conversationCount = inventory.vaultConversationCount,
                    mmsPhotoCount = inventory.vaultMmsPhotoCount,
                    isBiometricLocked = inventory.isVaultBiometricLocked,
                    onManageVaultClick = onManageVaultClick,
                )

                RecycleBinInventoryCard(
                    messageCount = inventory.recycleBinMessageCount,
                    leadItemTitle = inventory.recycleBinLeadItemTitle,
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
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onNavigateBack,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("nav_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.vault_bin_nav_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(start = 4.dp),
            )
            if (trailingAction != null) {
                trailingAction()
            }
        }
    }
}

@Composable
private fun AssuranceBannerCard() {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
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
                        .clip(RoundedCornerShape(8.dp))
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
    conversationCount: Int,
    mmsPhotoCount: Int,
    isBiometricLocked: Boolean,
    onManageVaultClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val countSubtitle =
        if (conversationCount == 1) {
            stringResource(R.string.private_vault_counts_singular_format, conversationCount, mmsPhotoCount)
        } else {
            stringResource(R.string.private_vault_counts_format, conversationCount, mmsPhotoCount)
        }

    Surface(
        shape = RoundedCornerShape(12.dp),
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
            )
            StatusPillBadge(
                label =
                    if (isBiometricLocked) {
                        stringResource(R.string.private_vault_badge_locked)
                    } else {
                        stringResource(R.string.private_vault_badge_unlocked)
                    },
            )
            Text(
                text = stringResource(R.string.private_vault_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onManageVaultClick,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("manage_vault_button"),
            ) {
                Text(
                    text = stringResource(R.string.private_vault_manage_cta),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun RecycleBinInventoryCard(
    messageCount: Int,
    leadItemTitle: String?,
    onReviewClick: () -> Unit,
    onEmptyBinClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val countSubtitle =
        if (messageCount == 1) {
            stringResource(R.string.recycle_bin_counts_singular_format, messageCount)
        } else {
            stringResource(R.string.recycle_bin_counts_format, messageCount)
        }

    val description =
        when {
            messageCount <= 0 || leadItemTitle.isNullOrBlank() ->
                stringResource(R.string.recycle_bin_empty_description)
            messageCount == 1 ->
                stringResource(R.string.recycle_bin_single_item_format, leadItemTitle)
            else ->
                stringResource(R.string.recycle_bin_lead_and_others_format, leadItemTitle, messageCount - 1)
        }

    Surface(
        shape = RoundedCornerShape(12.dp),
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
            )
            StatusPillBadge(label = stringResource(R.string.recycle_bin_badge_encrypted))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onReviewClick,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, extended.cardBorder),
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

                TextButton(
                    onClick = onEmptyBinClick,
                    enabled = messageCount > 0,
                    shape = RoundedCornerShape(12.dp),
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
                            if (messageCount > 0) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                    )
                }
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
        shape = RoundedCornerShape(12.dp),
        color = extended.secondaryFixed.copy(alpha = 0.40f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.20f)),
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
                Text(
                    text = stringResource(R.string.offboarding_card_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = extended.onSecondaryFixed,
                )
                Text(
                    text = stringResource(R.string.offboarding_card_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.onSecondaryFixedVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onRestoreOrBackupClick,
                    shape = RoundedCornerShape(12.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = extended.primaryContainerSolid,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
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
                    shape = RoundedCornerShape(8.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("check_default_sms_status_button"),
                ) {
                    Text(
                        text = stringResource(R.string.offboarding_card_secondary_cta),
                        style = MaterialTheme.typography.labelLarge,
                        color = extended.onSecondaryFixedVariant,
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
    subtitle: String,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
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
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatusPillBadge(label: String) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = extended.primaryFixed.copy(alpha = 0.45f),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
