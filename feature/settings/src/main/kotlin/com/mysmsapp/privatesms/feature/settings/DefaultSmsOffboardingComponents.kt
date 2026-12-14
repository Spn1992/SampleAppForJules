package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.telephony.HiddenThreadSelectionKey

internal enum class OffboardingPinSheetMode {
    ENTER_EXISTING,
    CREATE_NEW,
}

internal object OffboardingSelectionRules {
    fun requiresVaultAuth(thread: HiddenThreadSummary): Boolean =
        thread.storageState == MessageStorageState.VAULT_OWNED || thread.hasVaultOrigin

    fun requiresVaultAuth(
        inventory: VaultTrashInventory,
        isVaultUnlocked: Boolean,
    ): Boolean {
        val hasVaultThreads =
            inventory.vaultConversationCount > 0 ||
                inventory.hiddenThreads.any(::requiresVaultAuth)
        return hasVaultThreads && !isVaultUnlocked
    }

    fun selectableHiddenThreadIndices(
        hiddenThreads: List<HiddenThreadSummary>,
        isVaultUnlocked: Boolean,
    ): List<Int> =
        hiddenThreads.indices.filter { idx ->
            !requiresVaultAuth(hiddenThreads[idx]) || isVaultUnlocked
        }

    fun resolveSelectedHiddenThreadKeys(
        hiddenThreads: List<HiddenThreadSummary>,
        selectedIndices: List<Int>,
        isVaultUnlocked: Boolean,
    ): Set<HiddenThreadSelectionKey> =
        selectedIndices
            .mapNotNull { idx -> hiddenThreads.getOrNull(idx) }
            .filter { item -> !requiresVaultAuth(item) || isVaultUnlocked }
            .map { HiddenThreadSelectionKey(it.threadId, it.storageState) }
            .toSet()

    fun toggleIndexSelection(
        selectedIndices: List<Int>,
        index: Int,
        currentlyChecked: Boolean,
    ): List<Int> = if (currentlyChecked) selectedIndices - index else selectedIndices + index

    fun resolvePinSheetMode(
        vaultAuthRequired: Boolean,
        isVaultUnlocked: Boolean,
        showPinSheet: Boolean,
        isPinConfigured: Boolean,
        hasPinStorageReadError: Boolean,
    ): OffboardingPinSheetMode? {
        if (!showPinSheet) return null
        val canEnterExisting = vaultAuthRequired && isPinConfigured && !hasPinStorageReadError
        if (canEnterExisting) return OffboardingPinSheetMode.ENTER_EXISTING
        val canCreateNew = isVaultUnlocked && (!isPinConfigured || hasPinStorageReadError)
        return if (canCreateNew) OffboardingPinSheetMode.CREATE_NEW else null
    }
}

@Composable
internal fun OffboardingInventorySummaryCard(inventory: VaultTrashInventory) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = extended.secondaryFixed.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.20f)),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("offboarding_hidden_counts_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val vaultThreadsLabel =
                if (inventory.vaultConversationCount == 1) {
                    "1 Private Vault thread"
                } else {
                    "${inventory.vaultConversationCount} Private Vault threads"
                }
            val mmsPhotosLabel =
                if (inventory.vaultMmsPhotoCount == 1) {
                    "1 MMS photo"
                } else {
                    "${inventory.vaultMmsPhotoCount} MMS photos"
                }
            val binMsgsLabel =
                if (inventory.recycleBinMessageCount == 1) {
                    "1 Recycle Bin message"
                } else {
                    "${inventory.recycleBinMessageCount} Recycle Bin messages"
                }
            Text(
                text = "Hidden inventory: $vaultThreadsLabel ($mmsPhotosLabel) · $binMsgsLabel",
                style = MaterialTheme.typography.labelLarge,
                color = extended.onSecondaryFixed,
            )
            Text(
                text = stringResource(R.string.offboarding_flow_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = extended.onSecondaryFixedVariant,
            )
        }
    }
}

@Composable
internal fun OffboardingVaultAuthGateCard(
    isPinConfigured: Boolean,
    hasPinStorageReadError: Boolean,
    blockedRestoreNotice: String?,
    authFeedbackMessage: String?,
    onRequestBiometricUnlock: () -> Unit,
    onOpenPinSheet: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("offboarding_vault_auth_gate"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.offboarding_vault_auth_banner_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.offboarding_vault_auth_banner_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val storageErrorNotice =
                if (hasPinStorageReadError) {
                    stringResource(R.string.vault_pin_storage_read_error)
                } else {
                    null
                }
            val activeFeedback = blockedRestoreNotice ?: authFeedbackMessage ?: storageErrorNotice
            if (!activeFeedback.isNullOrBlank()) {
                Text(
                    text = activeFeedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("offboarding_auth_feedback"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onRequestBiometricUnlock,
                    shape = RoundedCornerShape(10.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = extended.primaryContainerSolid,
                            contentColor = extended.onPrimaryContainerSolid,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("offboarding_unlock_biometric_btn"),
                ) {
                    Text(text = stringResource(R.string.vault_detail_unlock_cta))
                }
                OutlinedButton(
                    onClick = onOpenPinSheet,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, extended.cardBorder),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("offboarding_unlock_pin_btn"),
                ) {
                    Text(
                        text =
                            if (isPinConfigured && !hasPinStorageReadError) {
                                stringResource(R.string.vault_detail_use_pin_cta)
                            } else {
                                stringResource(R.string.vault_detail_setup_pin_cta)
                            },
                    )
                }
            }
        }
    }
}

@Composable
internal fun OffboardingHiddenThreadsSection(
    inventory: VaultTrashInventory,
    vaultAuthRequired: Boolean,
    isVaultUnlocked: Boolean,
    selectedIndices: List<Int>,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleRow: (index: Int, isLockedVaultRow: Boolean, checked: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    if (!inventory.hasHiddenItems) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = extended.surfaceLowest,
            border = BorderStroke(1.dp, extended.cardBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.offboarding_no_hidden_items),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        return
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onSelectAll,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("offboarding_select_all_btn"),
            ) {
                Text(text = stringResource(R.string.offboarding_select_all))
            }
            TextButton(
                onClick = onClearSelection,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("offboarding_clear_selection_btn"),
            ) {
                Text(text = stringResource(R.string.offboarding_clear_selection))
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                count = inventory.hiddenThreads.size,
                key = { idx ->
                    val item = inventory.hiddenThreads[idx]
                    "${item.storageState.name}_${item.threadId}"
                },
            ) { idx ->
                val thread = inventory.hiddenThreads[idx]
                val isLockedVaultRow =
                    OffboardingSelectionRules.requiresVaultAuth(thread) && !isVaultUnlocked && vaultAuthRequired
                val checked = !isLockedVaultRow && idx in selectedIndices
                OffboardingHiddenThreadRow(
                    thread = thread,
                    isLockedVaultRow = isLockedVaultRow,
                    checked = checked,
                    onToggle = { onToggleRow(idx, isLockedVaultRow, checked) },
                )
            }
        }
    }
}

@Composable
internal fun OffboardingFooterActions(
    selectedCount: Int,
    onSaveEncryptedBackupClick: () -> Unit,
    onConfirmRestoreAndSwitch: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 12.dp),
    ) {
        OutlinedButton(
            onClick = onSaveEncryptedBackupClick,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, extended.cardBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("offboarding_backup_first_btn"),
        ) {
            Text(text = stringResource(R.string.offboarding_backup_first_cta))
        }

        Button(
            onClick = onConfirmRestoreAndSwitch,
            shape = RoundedCornerShape(12.dp),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = extended.primaryContainerSolid,
                    contentColor = extended.onPrimaryContainerSolid,
                ),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("offboarding_confirm_restore_and_switch_btn"),
        ) {
            val label =
                if (selectedCount > 0) {
                    stringResource(R.string.offboarding_restore_and_switch_cta, selectedCount)
                } else {
                    stringResource(R.string.offboarding_switch_without_restore_cta)
                }
            Text(text = label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun OffboardingHiddenThreadRow(
    thread: HiddenThreadSummary,
    isLockedVaultRow: Boolean,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val badgeText =
        if (thread.storageState == MessageStorageState.VAULT_OWNED) {
            "Private Vault"
        } else {
            "Recycle Bin"
        }
    val visibleTitle =
        if (isLockedVaultRow) {
            stringResource(R.string.offboarding_locked_vault_thread_title)
        } else {
            thread.displayTitle
        }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = extended.surfaceLowest,
        border =
            BorderStroke(
                width = 1.dp,
                color = if (checked) MaterialTheme.colorScheme.primary else extended.cardBorder,
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .then(
                    if (isLockedVaultRow) {
                        Modifier.clickable(onClick = onToggle)
                    } else {
                        Modifier.toggleable(
                            value = checked,
                            role = Role.Checkbox,
                            onValueChange = { onToggle() },
                        )
                    },
                ).testTag("offboarding_thread_row_${thread.storageState.name}_${thread.threadId}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isLockedVaultRow) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = stringResource(R.string.offboarding_locked_vault_thread_title),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            } else {
                Checkbox(
                    checked = checked,
                    onCheckedChange = null,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = visibleTitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val msgLabel = if (thread.messageCount == 1) "1 message" else "${thread.messageCount} messages"
                val attLabel = if (thread.mmsAttachmentCount == 1) "1 attachment" else "${thread.mmsAttachmentCount} attachments"
                Text(
                    text = "$badgeText · $msgLabel · $attLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
