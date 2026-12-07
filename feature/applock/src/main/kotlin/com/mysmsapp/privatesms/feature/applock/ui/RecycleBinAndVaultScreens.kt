package com.mysmsapp.privatesms.feature.applock.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Mms
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.model.TrashedItemSummary
import com.mysmsapp.privatesms.core.model.VaultCandidateSummary
import com.mysmsapp.privatesms.core.model.VaultThreadSummary

/**
 * Approved Stitch M3 Warm Tactile / Editorial FinTech palette tokens
 * (`96e8cc40d7044856a043db082a367122.html`).
 */
object DualModeCustodyPalette {
    val Surface = Color(0xFFFAF9F5)
    val SurfaceContainerLowest = Color(0xFFFFFFFF)
    val SurfaceContainerLow = Color(0xFFF5F4F0)
    val SurfaceContainer = Color(0xFFEFEEEA)
    val SurfaceVariant = Color(0xFFE3E2DF)
    val Primary = Color(0xFF005C55)
    val PrimaryContainer = Color(0xFF0F766E)
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryFixed = Color(0xFF9CF2E8)
    val OnPrimaryFixed = Color(0xFF00201D)
    val SecondaryFixed = Color(0xFFFFDBCA)
    val Secondary = Color(0xFF9B4500)
    val OnSecondaryFixed = Color(0xFF331200)
    val OnSecondaryFixedVariant = Color(0xFF763300)
    val OnSurface = Color(0xFF1B1C1A)
    val OnSurfaceVariant = Color(0xFF3E4947)
    val Outline = Color(0xFF6E7977)
    val OutlineVariant = Color(0xFFBDC9C6)
    val Scrim = Color(0x661B1C1A)
}

object DualModeCustodyCopy {
    /**
     * Guardrail 1 truthful disclosure copy: explicitly informs the user that soft-deleted Recycle
     * Bin items stay in Android SMS storage for 30 days to survive app uninstall and remain visible
     * to other permitted SMS readers until permanently deleted.
     */
    const val RECYCLE_BIN_RETENTION_DISCLOSURE =
        "Kept in Android SMS storage for 30 days so trashed messages survive app uninstall. " +
            "Other permitted SMS readers can still see items until permanently deleted."

    const val ROLE_SMS_PAUSED_PURGE_NOTICE =
        "Default SMS access is currently paused. Restoring to Inbox works locally, while permanent " +
            "deletion from Android SMS storage resumes when default SMS status returns."

    const val VAULT_SHEET_TITLE = "Move to Private Vault?"
    const val VAULT_BULLET_ENCRYPT =
        "Encrypts messages and MMS attachments inside your private vault"
    const val VAULT_BULLET_REMOVE_PROVIDER =
        "Removes cleartext copies from Android SMS storage and OS backups"
    const val VAULT_UNINSTALL_WARNING =
        "Uninstalling this app without an encrypted backup will remove vaulted chats."

    const val PRIVATE_VAULT_BANNER =
        "Stored only inside your encrypted vault and removed from Android SMS storage. " +
            "Include vaulted chats in encrypted SAF or Drive backups before uninstalling."
}

data class RecycleBinUiState(
    val items: List<TrashedItemSummary> = emptyList(),
    val nowEpochMillis: Long = System.currentTimeMillis(),
    val isSmsRoleHeld: Boolean = true,
    val statusAnnouncement: String? = null,
    val pendingVaultCandidate: VaultCandidateSummary? = null,
)

data class PrivateVaultUiState(
    val isUnlocked: Boolean = false,
    val threads: List<VaultThreadSummary> = emptyList(),
    val isSmsRoleHeld: Boolean = true,
    val statusAnnouncement: String? = null,
    val pinError: String? = null,
    val pendingVaultCandidate: VaultCandidateSummary? = null,
)

/**
 * 30-Day Recycle Bin screen matching the approved Stitch design
 * (`96e8cc40d7044856a043db082a367122`), including:
 * - Truthful 30-day Android SMS storage disclosure banner (`Requirement 3`, `Guardrail 1`)
 * - `"Delete all permanently"` and `"Empty now"` immediate bulk purge actions
 * - Per-item `"Restore"` (local SQLCipher undo, zero provider rewrites) and
 *   `"Delete permanently now"` (`Requirement 3`, `Acceptance Criterion 2`) actions
 * - Optional overlaid `"Move to Private Vault?"` confirmation sheet (`Requirement 5`).
 */
@Composable
fun RecycleBinScreen(
    state: RecycleBinUiState,
    onBackClick: () -> Unit,
    onEmptyNowClick: () -> Unit,
    onDeleteAllPermanentlyClick: () -> Unit,
    onRestoreItemClick: (Long) -> Unit,
    onDeletePermanentlyNowClick: (Long) -> Unit,
    onConfirmMoveToVault: () -> Unit = {},
    onDismissMoveToVault: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val hasSheetOverlay = state.pendingVaultCandidate != null

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(DualModeCustodyPalette.Surface)
            .testTag("recycle_bin_screen"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top App Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("recycle_bin_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = DualModeCustodyPalette.OnSurface,
                        )
                    }
                    Text(
                        text = "Recycle Bin",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = DualModeCustodyPalette.OnSurface,
                    )
                }

                TextButton(
                    onClick = onEmptyNowClick,
                    enabled = state.items.isNotEmpty() && state.isSmsRoleHeld,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("recycle_bin_empty_now_button"),
                ) {
                    Text(
                        text = "Empty now",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = if (state.items.isNotEmpty() && state.isSmsRoleHeld) {
                            DualModeCustodyPalette.Primary
                        } else {
                            DualModeCustodyPalette.Outline
                        },
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "disclosure_banner") {
                    RecycleBinDisclosureBanner(
                        hasItems = state.items.isNotEmpty(),
                        isSmsRoleHeld = state.isSmsRoleHeld,
                        onDeleteAllPermanentlyClick = onDeleteAllPermanentlyClick,
                    )
                }

                if (!state.isSmsRoleHeld) {
                    item(key = "role_paused_notice") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = DualModeCustodyPalette.SurfaceContainerLow,
                            border = BorderStroke(1.dp, DualModeCustodyPalette.SurfaceVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("recycle_bin_role_paused_banner"),
                        ) {
                            Text(
                                text = DualModeCustodyCopy.ROLE_SMS_PAUSED_PURGE_NOTICE,
                                style = MaterialTheme.typography.bodySmall,
                                color = DualModeCustodyPalette.OnSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }

                state.statusAnnouncement?.let { message ->
                    item(key = "status_announcement") {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = DualModeCustodyPalette.PrimaryFixed.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("recycle_bin_status_announcement"),
                        ) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = DualModeCustodyPalette.OnPrimaryFixed,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }

                if (state.items.isEmpty()) {
                    item(key = "empty_state") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = DualModeCustodyPalette.SurfaceContainerLowest,
                            border = BorderStroke(1.dp, DualModeCustodyPalette.SurfaceVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("recycle_bin_empty_state"),
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Recycle Bin is empty",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = DualModeCustodyPalette.OnSurface,
                                )
                                Text(
                                    text = "Trashed chats appear here for 30 days before permanent removal.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DualModeCustodyPalette.OnSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    items(
                        items = state.items,
                        key = { it.messageId },
                    ) { item ->
                        TrashedMessageCard(
                            item = item,
                            nowEpochMillis = state.nowEpochMillis,
                            isSmsRoleHeld = state.isSmsRoleHeld,
                            dimmedUnderSheet = hasSheetOverlay,
                            onRestoreClick = { onRestoreItemClick(item.messageId) },
                            onDeletePermanentlyNowClick = { onDeletePermanentlyNowClick(item.messageId) },
                        )
                    }
                }
            }
        }

        val candidate = state.pendingVaultCandidate
        if (candidate != null) {
            MoveToPrivateVaultSheetOverlay(
                candidate = candidate,
                onConfirmMoveToVault = onConfirmMoveToVault,
                onCancel = onDismissMoveToVault,
            )
        }
    }
}

@Composable
private fun RecycleBinDisclosureBanner(
    hasItems: Boolean,
    isSmsRoleHeld: Boolean,
    onDeleteAllPermanentlyClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = DualModeCustodyPalette.SecondaryFixed,
        border = BorderStroke(1.dp, DualModeCustodyPalette.Secondary.copy(alpha = 0.22f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("recycle_bin_disclosure_banner"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = "Storage disclosure",
                    tint = DualModeCustodyPalette.Secondary,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp),
                )
                Text(
                    text = DualModeCustodyCopy.RECYCLE_BIN_RETENTION_DISCLOSURE,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        lineHeight = 20.sp,
                    ),
                    color = DualModeCustodyPalette.OnSecondaryFixed,
                )
            }

            Row(modifier = Modifier.padding(start = 32.dp)) {
                OutlinedButton(
                    onClick = onDeleteAllPermanentlyClick,
                    enabled = hasItems && isSmsRoleHeld,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = DualModeCustodyPalette.Secondary.copy(alpha = 0.45f),
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = DualModeCustodyPalette.SurfaceContainerLowest.copy(alpha = 0.78f),
                        contentColor = DualModeCustodyPalette.Secondary,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("recycle_bin_delete_all_permanently_button"),
                ) {
                    Text(
                        text = "Delete all permanently",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun TrashedMessageCard(
    item: TrashedItemSummary,
    nowEpochMillis: Long,
    isSmsRoleHeld: Boolean,
    dimmedUnderSheet: Boolean,
    onRestoreClick: () -> Unit,
    onDeletePermanentlyNowClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = DualModeCustodyPalette.SurfaceContainerLowest,
        border = BorderStroke(1.dp, DualModeCustodyPalette.SurfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (dimmedUnderSheet) 0.65f else 1f)
            .testTag("recycle_bin_item_${item.messageId}"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "${item.displayTitle} · ${item.relativeTimeLabel}",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = DualModeCustodyPalette.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.previewSnippet,
                        style = MaterialTheme.typography.bodyMedium,
                        color = DualModeCustodyPalette.OnSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(
                    onClick = onRestoreClick,
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("recycle_bin_restore_${item.messageId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestoreFromTrash,
                        contentDescription = "Restore ${item.displayTitle}",
                        tint = DualModeCustodyPalette.Primary,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier = Modifier
                        .background(
                            color = DualModeCustodyPalette.SecondaryFixed,
                            shape = CircleShape,
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = item.formatDaysLeftBadge(nowEpochMillis),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = DualModeCustodyPalette.OnSecondaryFixedVariant,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = onRestoreClick,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("recycle_bin_restore_text_${item.messageId}"),
                    ) {
                        Text(
                            text = "Restore",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = DualModeCustodyPalette.Primary,
                        )
                    }

                    TextButton(
                        onClick = onDeletePermanentlyNowClick,
                        enabled = isSmsRoleHeld,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("recycle_bin_delete_permanently_${item.messageId}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null,
                            tint = if (isSmsRoleHeld) {
                                DualModeCustodyPalette.Secondary
                            } else {
                                DualModeCustodyPalette.Outline
                            },
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Delete permanently now",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = if (isSmsRoleHeld) {
                                DualModeCustodyPalette.Secondary
                            } else {
                                DualModeCustodyPalette.Outline
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Explicit `"Move to Private Vault?"` confirmation bottom-sheet overlay matching the approved
 * Stitch design (`Requirement 5`), explaining encryption inside Private Vault, removal from
 * Android SMS storage and OS backups, and the app-uninstall backup reminder.
 */
@Composable
fun MoveToPrivateVaultSheetOverlay(
    candidate: VaultCandidateSummary,
    onConfirmMoveToVault: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(DualModeCustodyPalette.Scrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCancel,
            )
            .testTag("move_to_private_vault_scrim"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        MoveToPrivateVaultSheetContent(
            candidate = candidate,
            onConfirmMoveToVault = onConfirmMoveToVault,
            onCancel = onCancel,
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        )
    }
}

@Composable
fun MoveToPrivateVaultSheetContent(
    candidate: VaultCandidateSummary,
    onConfirmMoveToVault: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        color = DualModeCustodyPalette.SurfaceContainerLowest,
        shadowElevation = 12.dp,
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = DualModeCustodyPalette.SurfaceVariant,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            )
            .testTag("move_to_private_vault_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // Sheet drag handle
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(32.dp)
                    .height(4.dp)
                    .background(DualModeCustodyPalette.OutlineVariant, CircleShape),
            )

            Text(
                text = DualModeCustodyCopy.VAULT_SHEET_TITLE,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = DualModeCustodyPalette.OnSurface,
            )

            // Thread summary pill card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = DualModeCustodyPalette.SurfaceContainerLow,
                border = BorderStroke(1.dp, DualModeCustodyPalette.SurfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(DualModeCustodyPalette.PrimaryFixed, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (candidate.hasMms) Icons.Outlined.Mms else Icons.Outlined.Sms,
                            contentDescription = null,
                            tint = DualModeCustodyPalette.OnPrimaryFixed,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = candidate.formatThreadSummaryLine(),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = DualModeCustodyPalette.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Two security & custody disclosures
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = DualModeCustodyPalette.Primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(22.dp),
                    )
                    Text(
                        text = DualModeCustodyCopy.VAULT_BULLET_ENCRYPT,
                        style = MaterialTheme.typography.bodyMedium,
                        color = DualModeCustodyPalette.OnSurfaceVariant,
                    )
                }

                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteForever,
                        contentDescription = null,
                        tint = DualModeCustodyPalette.Primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(22.dp),
                    )
                    Text(
                        text = DualModeCustodyCopy.VAULT_BULLET_REMOVE_PROVIDER,
                        style = MaterialTheme.typography.bodyMedium,
                        color = DualModeCustodyPalette.OnSurfaceVariant,
                    )
                }
            }

            Text(
                text = DualModeCustodyCopy.VAULT_UNINSTALL_WARNING,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.sp),
                color = DualModeCustodyPalette.Outline,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, DualModeCustodyPalette.OutlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = DualModeCustodyPalette.SurfaceContainerLowest,
                        contentColor = DualModeCustodyPalette.Primary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("vault_sheet_cancel_button"),
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }

                Button(
                    onClick = onConfirmMoveToVault,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DualModeCustodyPalette.PrimaryContainer,
                        contentColor = DualModeCustodyPalette.OnPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("vault_sheet_confirm_button"),
                ) {
                    Text(
                        text = "Move to Vault",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

/**
 * Private Conversations screen (`SPEC.md` Section 4.15 & `Guardrail 4`):
 * - Automatically enforces `WindowManager.LayoutParams.FLAG_SECURE` on the host `Activity` window
 *   while composed so screenshots, Recents thumbnails, and screen recording are blocked.
 * - Requires credential unlock before displaying vaulted threads (while keeping Keystore keys
 *   unbound from biometric enrollment per `Guardrail 3`).
 * - Supports re-materializing vaulted conversations back into `TelephonyProvider` (`Requirement 7`).
 */
@Composable
fun PrivateVaultScreen(
    state: PrivateVaultUiState,
    onBackClick: () -> Unit,
    onUnlockWithPin: (String) -> Unit,
    onLockVaultClick: () -> Unit,
    onUnvaultConversationClick: (String) -> Unit,
    onConfirmMoveToVault: () -> Unit = {},
    onDismissMoveToVault: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    // Guardrail 4: Apply FLAG_SECURE automatically while Private Conversations is visible.
    DisposableEffect(context) {
        val window = context.findHostActivityWindow()
        val wasAlreadySecure = window != null &&
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (!wasAlreadySecure) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(DualModeCustodyPalette.Surface)
            .testTag("private_vault_screen"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("private_vault_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = DualModeCustodyPalette.OnSurface,
                        )
                    }
                    Text(
                        text = "Private Conversations",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = DualModeCustodyPalette.OnSurface,
                    )
                }

                if (state.isUnlocked) {
                    TextButton(
                        onClick = onLockVaultClick,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("private_vault_lock_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = DualModeCustodyPalette.Primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Lock",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = DualModeCustodyPalette.Primary,
                        )
                    }
                }
            }

            if (!state.isUnlocked) {
                PrivateVaultLockGate(
                    pinError = state.pinError,
                    onUnlockWithPin = onUnlockWithPin,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "vault_security_banner") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = DualModeCustodyPalette.PrimaryFixed.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, DualModeCustodyPalette.Primary.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("private_vault_custody_banner"),
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Shield,
                                    contentDescription = "Encrypted vault custody",
                                    tint = DualModeCustodyPalette.Primary,
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(20.dp),
                                )
                                Text(
                                    text = DualModeCustodyCopy.PRIVATE_VAULT_BANNER,
                                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                                    color = DualModeCustodyPalette.OnPrimaryFixed,
                                )
                            }
                        }
                    }

                    state.statusAnnouncement?.let { msg ->
                        item(key = "vault_announcement") {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = DualModeCustodyPalette.SurfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .testTag("private_vault_status_announcement"),
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = DualModeCustodyPalette.OnSurface,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }

                    if (state.threads.isEmpty()) {
                        item(key = "vault_empty") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = DualModeCustodyPalette.SurfaceContainerLowest,
                                border = BorderStroke(1.dp, DualModeCustodyPalette.SurfaceVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("private_vault_empty_state"),
                            ) {
                                Column(
                                    modifier = Modifier.padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "No vaulted conversations yet",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = DualModeCustodyPalette.OnSurface,
                                    )
                                    Text(
                                        text = "Move sensitive chats here to encrypt them and remove cleartext copies from Android SMS storage.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = DualModeCustodyPalette.OnSurfaceVariant,
                                    )
                                }
                            }
                        }
                    } else {
                        items(
                            items = state.threads,
                            key = { it.conversationKey },
                        ) { thread ->
                            VaultedThreadCard(
                                thread = thread,
                                isSmsRoleHeld = state.isSmsRoleHeld,
                                onUnvaultClick = { onUnvaultConversationClick(thread.conversationKey) },
                            )
                        }
                    }
                }
            }
        }

        val candidate = state.pendingVaultCandidate
        if (candidate != null) {
            MoveToPrivateVaultSheetOverlay(
                candidate = candidate,
                onConfirmMoveToVault = onConfirmMoveToVault,
                onCancel = onDismissMoveToVault,
            )
        }
    }
}

@Composable
private fun PrivateVaultLockGate(
    pinError: String?,
    onUnlockWithPin: (String) -> Unit,
) {
    var pinInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = DualModeCustodyPalette.SurfaceContainerLowest,
            border = BorderStroke(1.dp, DualModeCustodyPalette.SurfaceVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("private_vault_lock_gate"),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(DualModeCustodyPalette.PrimaryFixed, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = DualModeCustodyPalette.OnPrimaryFixed,
                    )
                }
                Text(
                    text = "Unlock Private Vault",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = DualModeCustodyPalette.OnSurface,
                )
                Text(
                    text = "Vault encryption keys stay protected in Android Keystore without biometric key invalidation risk.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DualModeCustodyPalette.OnSurfaceVariant,
                )
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { pinInput = it.take(12) },
                    label = { Text("Vault PIN (4+ digits)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("private_vault_pin_input"),
                )
                if (!pinError.isNullOrBlank()) {
                    Text(
                        text = pinError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = { onUnlockWithPin(pinInput) },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DualModeCustodyPalette.PrimaryContainer,
                        contentColor = DualModeCustodyPalette.OnPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("private_vault_unlock_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Unlock Vault",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultedThreadCard(
    thread: VaultThreadSummary,
    isSmsRoleHeld: Boolean,
    onUnvaultClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = DualModeCustodyPalette.SurfaceContainerLowest,
        border = BorderStroke(1.dp, DualModeCustodyPalette.SurfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_thread_card_${thread.conversationKey}"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(DualModeCustodyPalette.PrimaryFixed, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (thread.mmsAttachmentCount > 0) {
                            Icons.Outlined.Mms
                        } else {
                            Icons.Outlined.Lock
                        },
                        contentDescription = null,
                        tint = DualModeCustodyPalette.OnPrimaryFixed,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = thread.displayTitle,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = DualModeCustodyPalette.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = thread.previewSnippet,
                        style = MaterialTheme.typography.bodyMedium,
                        color = DualModeCustodyPalette.OnSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val metaLabel = buildString {
                    append("${thread.messageCount} ")
                    append(if (thread.messageCount == 1) "message" else "messages")
                    if (thread.mmsAttachmentCount > 0) {
                        append(" · ${thread.mmsAttachmentCount} encrypted MMS")
                    }
                }
                Box(
                    modifier = Modifier
                        .background(DualModeCustodyPalette.SurfaceContainerLow, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = metaLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = DualModeCustodyPalette.Primary,
                    )
                }

                OutlinedButton(
                    onClick = onUnvaultClick,
                    enabled = isSmsRoleHeld,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, DualModeCustodyPalette.OutlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = DualModeCustodyPalette.Primary,
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("unvault_button_${thread.conversationKey}"),
                ) {
                    Text(
                        text = "Restore to Inbox",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

private tailrec fun Context.findHostActivityWindow(): Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext?.findHostActivityWindow()
    else -> null
}
