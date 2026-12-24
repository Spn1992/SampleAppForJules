package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.SelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.component.ToggleableChecklistRow
import com.mysmsapp.privatesms.core.designsystem.component.rememberSelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.HiddenThreadSelectionKey

internal enum class OffboardingPinSheetMode {
    ENTER_EXISTING,
    CREATE_NEW,
}

internal object OffboardingSelectionRules {
    fun requiresVaultAuth(thread: HiddenThreadSummary): Boolean =
        thread.storageState == MessageStorageState.VAULT_OWNED || thread.hasVaultOrigin

    fun requiresVaultAuth(vaultSessionMode: VaultSessionMode): Boolean = vaultSessionMode == VaultSessionMode.LOCKED

    fun hasLockedVaultRows(
        inventory: VaultTrashInventory?,
        vaultAuthRequired: Boolean,
    ): Boolean = vaultAuthRequired && inventory?.hiddenThreads?.any(::requiresVaultAuth) == true

    fun selectableHiddenThreadIndices(
        inventory: VaultTrashInventory?,
        isVaultUnlocked: Boolean,
    ): List<Int> = inventory?.let { selectableHiddenThreadIndices(it.hiddenThreads, isVaultUnlocked) } ?: emptyList()

    fun selectableHiddenThreadIndices(
        hiddenThreads: List<HiddenThreadSummary>,
        isVaultUnlocked: Boolean,
    ): List<Int> =
        hiddenThreads.indices.filter { idx ->
            !requiresVaultAuth(hiddenThreads[idx]) || isVaultUnlocked
        }

    fun resolveSelectedHiddenThreadKeys(
        inventory: VaultTrashInventory?,
        selectedIndices: List<Int>,
        isVaultUnlocked: Boolean,
    ): Set<HiddenThreadSelectionKey> =
        inventory?.let { resolveSelectedHiddenThreadKeys(it.hiddenThreads, selectedIndices, isVaultUnlocked) }
            ?: emptySet()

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
internal fun OffboardingInventorySummaryCard(inventory: VaultTrashInventory?) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        shape = MaterialTheme.shapes.medium,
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
            if (inventory == null) {
                Box(
                    modifier =
                        Modifier
                            .height(16.dp)
                            .width(220.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .testTag("offboarding_summary_loading_placeholder"),
                )
                Text(
                    text = stringResource(R.string.offboarding_loading_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.onSecondaryFixedVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            } else {
                val vaultThreadsLabel =
                    pluralStringResource(
                        R.plurals.offboarding_vault_threads_count,
                        inventory.vaultConversationCount,
                        inventory.vaultConversationCount,
                    )
                val mmsPhotosLabel =
                    pluralStringResource(
                        R.plurals.offboarding_mms_photos_count,
                        inventory.vaultMmsPhotoCount,
                        inventory.vaultMmsPhotoCount,
                    )
                val binMsgsLabel =
                    pluralStringResource(
                        R.plurals.offboarding_recycle_bin_messages_count,
                        inventory.recycleBinMessageCount,
                        inventory.recycleBinMessageCount,
                    )
                Text(
                    text =
                        stringResource(
                            R.string.offboarding_inventory_summary_format,
                            vaultThreadsLabel,
                            mmsPhotosLabel,
                            binMsgsLabel,
                        ),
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
        shape = MaterialTheme.shapes.medium,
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
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsPrimaryButton(
                    onClick = onRequestBiometricUnlock,
                    shape = MaterialTheme.shapes.small,
                    modifier =
                        Modifier
                            .testTag("offboarding_unlock_biometric_btn"),
                ) {
                    Text(text = stringResource(R.string.vault_detail_unlock_cta))
                }
                OutlinedButton(
                    onClick = onOpenPinSheet,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, extended.controlBorder),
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

internal var onOffboardingHiddenThreadRowComposedForTest: ((Int) -> Unit)? = null

@Composable
internal fun OffboardingHiddenThreadsSection(
    inventory: VaultTrashInventory?,
    vaultAuthRequired: Boolean,
    isVaultUnlocked: Boolean,
    selectedIndices: List<Int>,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleRow: (index: Int, isLockedVaultRow: Boolean, checked: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val updatedIndicesState = rememberUpdatedState(selectedIndices)
    val selectedIndicesSetState =
        remember(updatedIndicesState) {
            derivedStateOf { updatedIndicesState.value.toSet() }
        }
    OffboardingHiddenThreadsSection(
        inventory = inventory,
        vaultAuthRequired = vaultAuthRequired,
        isVaultUnlocked = isVaultUnlocked,
        selectedIndicesState = selectedIndicesSetState,
        onSelectAll = onSelectAll,
        onClearSelection = onClearSelection,
        onToggleRow = onToggleRow,
        modifier = modifier,
    )
}

@Composable
internal fun OffboardingHiddenThreadsSection(
    inventory: VaultTrashInventory?,
    vaultAuthRequired: Boolean,
    isVaultUnlocked: Boolean,
    selectedIndicesState: State<Set<Int>>,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleRow: (index: Int, isLockedVaultRow: Boolean, checked: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val selectionState = rememberSelectionStateHolder(selectedIndicesState)
    if (inventory == null) {
        AccessibleStatePlaceholder(
            kind = AccessibleStatePlaceholderKind.Loading,
            title = stringResource(R.string.offboarding_loading_title),
            message = stringResource(R.string.offboarding_loading_body),
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag("offboarding_threads_loading_state"),
        )
        return
    }
    if (!inventory.hasHiddenItems) {
        Surface(
            shape = MaterialTheme.shapes.medium,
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
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                OffboardingHiddenThreadRowSelectionSlot(
                    idx = idx,
                    thread = thread,
                    isLockedVaultRow = isLockedVaultRow,
                    selectionState = selectionState,
                    onToggleRow = onToggleRow,
                )
            }
        }
    }
}

@Composable
private fun OffboardingHiddenThreadRowSelectionSlot(
    idx: Int,
    thread: HiddenThreadSummary,
    isLockedVaultRow: Boolean,
    selectionState: SelectionStateHolder<Int>,
    onToggleRow: (index: Int, isLockedVaultRow: Boolean, checked: Boolean) -> Unit,
) {
    val isIndexSelected = selectionState.isSelected(idx)
    val checked = !isLockedVaultRow && isIndexSelected
    val onToggle =
        remember(idx, isLockedVaultRow, checked, onToggleRow) {
            { onToggleRow(idx, isLockedVaultRow, checked) }
        }
    onOffboardingHiddenThreadRowComposedForTest?.invoke(idx)
    OffboardingHiddenThreadRow(
        thread = thread,
        isLockedVaultRow = isLockedVaultRow,
        checked = checked,
        onToggle = onToggle,
    )
}

@Composable
internal fun OffboardingFooterActions(
    selectedCount: Int,
    onSaveEncryptedBackupClick: () -> Unit,
    onConfirmRestoreAndSwitch: () -> Unit,
    isLoading: Boolean = false,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 12.dp),
    ) {
        OutlinedButton(
            onClick = onSaveEncryptedBackupClick,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, extended.controlBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("offboarding_backup_first_btn"),
        ) {
            Text(text = stringResource(R.string.offboarding_backup_first_cta))
        }

        PrivateSmsPrimaryButton(
            onClick = onConfirmRestoreAndSwitch,
            enabled = !isLoading,
            shape = MaterialTheme.shapes.medium,
            modifier =
                Modifier
                    .fillMaxWidth()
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
            stringResource(R.string.private_vault_title)
        } else {
            stringResource(R.string.recycle_bin_title)
        }
    val visibleTitle =
        if (isLockedVaultRow) {
            stringResource(R.string.offboarding_locked_vault_thread_title)
        } else {
            thread.displayTitle
        }
    val msgLabel =
        pluralStringResource(
            R.plurals.offboarding_thread_messages_count,
            thread.messageCount,
            thread.messageCount,
        )
    val attLabel =
        pluralStringResource(
            R.plurals.offboarding_thread_attachments_count,
            thread.mmsAttachmentCount,
            thread.mmsAttachmentCount,
        )
    val subtitle = stringResource(R.string.offboarding_thread_subtitle_format, badgeText, msgLabel, attLabel)
    val rowTag = "offboarding_thread_row_${thread.storageState.name}_${thread.threadId}"
    if (isLockedVaultRow) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = extended.surfaceLowest,
            border = BorderStroke(width = 1.dp, color = extended.controlBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onToggle)
                    .testTag(rowTag),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = visibleTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    } else {
        ToggleableChecklistRow(
            title = visibleTitle,
            subtitle = subtitle,
            checked = checked,
            onCheckedChange = { onToggle() },
            containerColor = extended.surfaceLowest,
            borderColor = if (checked) MaterialTheme.colorScheme.primary else extended.controlBorder,
            modifier = Modifier.testTag(rowTag),
        )
    }
}
