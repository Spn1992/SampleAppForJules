package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.telephony.HiddenThreadSelectionKey

/**
 * Guided Default-SMS Offboarding Screen (Requirement 8 & Acceptance Criterion 5):
 * "Restore hidden messages before switching default SMS app".
 *
 * Enforces `FLAG_SECURE`, masks `VAULT_OWNED` thread titles while locked, and blocks
 * selecting or restoring `VAULT_OWNED` conversations until Vault authentication succeeds.
 */
@Composable
fun DefaultSmsOffboardingScreen(
    inventory: VaultTrashInventory,
    onNavigateBack: () -> Unit,
    onSaveEncryptedBackupClick: () -> Unit,
    onRestoreSelectedAndLaunchSystemPicker: (Set<HiddenThreadSelectionKey>) -> Unit,
    isVaultUnlocked: Boolean = !inventory.isVaultBiometricLocked,
    isPinConfigured: Boolean = false,
    hasPinStorageReadError: Boolean = false,
    showPinSheet: Boolean = false,
    remainingThrottleSeconds: Long = 0L,
    authFeedbackMessage: String? = null,
    isVerifyingPin: Boolean = false,
    onRequestBiometricUnlock: () -> Unit = {},
    onRequestDeviceLockRecovery: () -> Unit = onRequestBiometricUnlock,
    onOpenPinSheet: () -> Unit = {},
    onClosePinSheet: () -> Unit = {},
    onSubmitPinForUnlock: (CharArray) -> Unit = {},
    onConfigureNewPin: (CharArray) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Always enforce FLAG_SECURE on offboarding screen so vaulted metadata cannot be captured
    FlagSecureScreenEffect(enabled = true)
    val extended = LocalPrivateSmsExtendedColors.current
    val hasVaultThreads =
        inventory.vaultConversationCount > 0 ||
            inventory.hiddenThreads.any { it.storageState == MessageStorageState.VAULT_OWNED || it.hasVaultOrigin }
    val vaultAuthRequired = hasVaultThreads && !isVaultUnlocked

    var selectedIndices by rememberSaveable(inventory.hiddenThreads.size, isVaultUnlocked) {
        mutableStateOf(
            inventory.hiddenThreads.indices.filter { idx ->
                val item = inventory.hiddenThreads[idx]
                val requiresVaultAuth = item.storageState == MessageStorageState.VAULT_OWNED || item.hasVaultOrigin
                !requiresVaultAuth || isVaultUnlocked
            },
        )
    }
    var blockedRestoreNotice by rememberSaveable(isVaultUnlocked) { mutableStateOf<String?>(null) }

    val selectedKeys: Set<HiddenThreadSelectionKey> =
        selectedIndices
            .mapNotNull { idx -> inventory.hiddenThreads.getOrNull(idx) }
            .filter { item ->
                val requiresVaultAuth = item.storageState == MessageStorageState.VAULT_OWNED || item.hasVaultOrigin
                !requiresVaultAuth || isVaultUnlocked
            }.map { HiddenThreadSelectionKey(it.threadId, it.storageState) }
            .toSet()

    val blockedNoticeText = stringResource(R.string.offboarding_vault_restore_blocked)

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("default_sms_offboarding_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.offboarding_flow_title),
                onNavigateBack = onNavigateBack,
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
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

                if (vaultAuthRequired) {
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

                val canShowLockedEnterPinSheet = vaultAuthRequired && showPinSheet && isPinConfigured && !hasPinStorageReadError
                val canShowUnlockedCreatePinSheet = isVaultUnlocked && showPinSheet && (!isPinConfigured || hasPinStorageReadError)
                if (canShowLockedEnterPinSheet || canShowUnlockedCreatePinSheet) {
                    VaultPinSheet(
                        isPinConfigured = canShowLockedEnterPinSheet,
                        remainingThrottleSeconds = remainingThrottleSeconds,
                        errorMessage = authFeedbackMessage,
                        isBusy = isVerifyingPin,
                        onClose = onClosePinSheet,
                        onRequestBiometricUnlock = onRequestBiometricUnlock,
                        onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                        onSubmitPinForUnlock = onSubmitPinForUnlock,
                        onConfigureNewPin = onConfigureNewPin,
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    )
                } else if (!inventory.hasHiddenItems) {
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
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                if (vaultAuthRequired) {
                                    blockedRestoreNotice = blockedNoticeText
                                }
                                selectedIndices =
                                    inventory.hiddenThreads.indices.filter { idx ->
                                        val item = inventory.hiddenThreads[idx]
                                        val requiresVaultAuth =
                                            item.storageState == MessageStorageState.VAULT_OWNED || item.hasVaultOrigin
                                        !requiresVaultAuth || isVaultUnlocked
                                    }
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("offboarding_select_all_btn"),
                        ) {
                            Text(text = stringResource(R.string.offboarding_select_all))
                        }
                        TextButton(
                            onClick = { selectedIndices = emptyList() },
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
                                (thread.storageState == MessageStorageState.VAULT_OWNED || thread.hasVaultOrigin) &&
                                    !isVaultUnlocked
                            val checked = !isLockedVaultRow && idx in selectedIndices
                            OffboardingHiddenThreadRow(
                                thread = thread,
                                isLockedVaultRow = isLockedVaultRow,
                                checked = checked,
                                onToggle = {
                                    if (isLockedVaultRow) {
                                        blockedRestoreNotice = blockedNoticeText
                                        onRequestBiometricUnlock()
                                    } else {
                                        selectedIndices =
                                            if (checked) {
                                                selectedIndices - idx
                                            } else {
                                                selectedIndices + idx
                                            }
                                    }
                                },
                            )
                        }
                    }
                }
            }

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
                    onClick = {
                        if (vaultAuthRequired && selectedKeys.isEmpty()) {
                            blockedRestoreNotice = blockedNoticeText
                            onRequestBiometricUnlock()
                        } else {
                            onRestoreSelectedAndLaunchSystemPicker(selectedKeys)
                        }
                    },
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
                        if (selectedKeys.isNotEmpty()) {
                            stringResource(R.string.offboarding_restore_and_switch_cta, selectedKeys.size)
                        } else {
                            stringResource(R.string.offboarding_switch_without_restore_cta)
                        }
                    Text(text = label, style = MaterialTheme.typography.labelLarge)
                }
            }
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
                .clickable(onClick = onToggle)
                .testTag("offboarding_thread_row_${thread.storageState.name}_${thread.threadId}"),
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
                    onCheckedChange = { onToggle() },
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

/**
 * Private Vault management screen (`VAULT_OWNED`) enforcing `FLAG_SECURE` (`SPEC.md` Section 5.3)
 * and requiring biometric/PIN unlock (`SPEC.md` Section 4.15), matching the approved Stitch design
 * (`eaecdb59cc4e4a50ae9c8183eddf5b25`).
 */
@Composable
fun PrivateVaultManagementScreen(
    isUnlocked: Boolean,
    vaultMessages: List<MessageMetaRecord>,
    onNavigateBack: () -> Unit,
    onRequestBiometricUnlock: () -> Unit,
    onUnvaultMessageToInbox: (Long) -> Unit,
    onMoveVaultMessageToTrash: (Long) -> Unit,
    isPinConfigured: Boolean = false,
    hasPinStorageReadError: Boolean = false,
    showPinSheet: Boolean = false,
    remainingThrottleSeconds: Long = 0L,
    authFeedbackMessage: String? = null,
    isVerifyingPin: Boolean = false,
    onOpenPinSheet: () -> Unit = {},
    onClosePinSheet: () -> Unit = {},
    onRequestDeviceLockRecovery: () -> Unit = onRequestBiometricUnlock,
    onSubmitPinForUnlock: (CharArray) -> Unit = {},
    onConfigureNewPin: (CharArray) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Enforce FLAG_SECURE while viewing or unlocking Private Conversations
    FlagSecureScreenEffect(enabled = true)
    val extended = LocalPrivateSmsExtendedColors.current

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("private_vault_management_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.private_vault_title),
                onNavigateBack = onNavigateBack,
            )
        },
    ) { innerPadding ->
        if (!isUnlocked) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(extended.primaryFixed.copy(alpha = 0.45f)),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.vault_detail_locked_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.vault_detail_locked_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    val effectiveLockedFeedback =
                        authFeedbackMessage ?: if (hasPinStorageReadError) {
                            stringResource(R.string.vault_pin_storage_read_error)
                        } else {
                            null
                        }
                    val canShowLockedEnterPinSheet = showPinSheet && isPinConfigured && !hasPinStorageReadError
                    if (!effectiveLockedFeedback.isNullOrBlank() && !canShowLockedEnterPinSheet) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .testTag("vault_auth_feedback_banner"),
                        ) {
                            Text(
                                text = effectiveLockedFeedback,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    Button(
                        onClick = onRequestBiometricUnlock,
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
                                .testTag("unlock_vault_biometric_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Fingerprint,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.vault_detail_unlock_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    if (!canShowLockedEnterPinSheet) {
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onOpenPinSheet,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, extended.cardBorder),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("open_vault_pin_sheet_btn"),
                        ) {
                            Text(
                                text =
                                    if (isPinConfigured && !hasPinStorageReadError) {
                                        stringResource(R.string.vault_detail_use_pin_cta)
                                    } else {
                                        stringResource(R.string.vault_detail_setup_pin_cta)
                                    },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                if (showPinSheet && isPinConfigured && !hasPinStorageReadError) {
                    VaultPinSheet(
                        isPinConfigured = true,
                        remainingThrottleSeconds = remainingThrottleSeconds,
                        errorMessage = authFeedbackMessage,
                        isBusy = isVerifyingPin,
                        onClose = onClosePinSheet,
                        onRequestBiometricUnlock = onRequestBiometricUnlock,
                        onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                        onSubmitPinForUnlock = onSubmitPinForUnlock,
                        onConfigureNewPin = onConfigureNewPin,
                    )
                }
            }
        } else if (showPinSheet) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                VaultPinSheet(
                    isPinConfigured = false,
                    remainingThrottleSeconds = remainingThrottleSeconds,
                    errorMessage = authFeedbackMessage,
                    isBusy = isVerifyingPin,
                    onClose = onClosePinSheet,
                    onRequestBiometricUnlock = onRequestBiometricUnlock,
                    onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                    onSubmitPinForUnlock = onSubmitPinForUnlock,
                    onConfigureNewPin = onConfigureNewPin,
                )
            }
        } else {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!isPinConfigured || hasPinStorageReadError) {
                    item(key = "unlocked_pin_setup_header") {
                        OutlinedButton(
                            onClick = onOpenPinSheet,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, extended.cardBorder),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("unlocked_setup_vault_pin_btn"),
                        ) {
                            Text(
                                text = stringResource(R.string.vault_detail_setup_pin_cta),
                                style = MaterialTheme.typography.labelLarge,
                                color = extended.primaryContainerSolid,
                            )
                        }
                    }
                }
                items(vaultMessages, key = { it.messageMetaId }) { item ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = extended.surfaceLowest,
                        border = BorderStroke(1.dp, extended.cardBorder),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("vault_item_${item.messageMetaId}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = item.displayTitle,
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            Text(
                                text = "${item.protocol.name} · ${item.previewSummary}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { onUnvaultMessageToInbox(item.messageMetaId) },
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("unvault_btn_${item.messageMetaId}"),
                                ) {
                                    Text(text = stringResource(R.string.vault_detail_unvault_cta))
                                }
                                TextButton(
                                    onClick = { onMoveVaultMessageToTrash(item.messageMetaId) },
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("trash_vault_btn_${item.messageMetaId}"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.vault_detail_trash_cta),
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Recycle Bin review screen (`TRASH_OWNED`) enforcing `FLAG_SECURE`, hiding Vault-originated
 * trashed messages behind a locked summary card while Vault is locked (matching Stitch mockup
 * `28a9a9a62b844cd19e8e3637d507f017`), and allowing restoration of visible items.
 */
@Composable
fun RecycleBinReviewScreen(
    trashedMessages: List<MessageMetaRecord>,
    nowMillis: Long,
    onNavigateBack: () -> Unit,
    onRestoreToInbox: (Long) -> Unit,
    onRestoreToVault: (Long) -> Unit,
    onEmptyBinClick: () -> Unit,
    isVaultUnlocked: Boolean = true,
    lockedVaultTrashCount: Int = 0,
    isPinConfigured: Boolean = false,
    showPinSheet: Boolean = false,
    remainingThrottleSeconds: Long = 0L,
    authFeedbackMessage: String? = null,
    isVerifyingPin: Boolean = false,
    onRequestBiometricUnlock: () -> Unit = {},
    onRequestDeviceLockRecovery: () -> Unit = onRequestBiometricUnlock,
    onOpenPinSheet: () -> Unit = {},
    onClosePinSheet: () -> Unit = {},
    onSubmitPinForUnlock: (CharArray) -> Unit = {},
    onConfigureNewPin: (CharArray) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Always enforce FLAG_SECURE on Recycle Bin so trashed metadata cannot be captured
    FlagSecureScreenEffect(enabled = true)
    val extended = LocalPrivateSmsExtendedColors.current
    val visibleMessages =
        if (isVaultUnlocked) {
            trashedMessages
        } else {
            trashedMessages.filter { it.originBeforeTrash != MessageStorageState.VAULT_OWNED }
        }
    val hiddenVaultCount =
        if (isVaultUnlocked) {
            0
        } else {
            maxOf(
                lockedVaultTrashCount,
                trashedMessages.count { it.originBeforeTrash == MessageStorageState.VAULT_OWNED },
            )
        }
    val hasAnyTrash = visibleMessages.isNotEmpty() || hiddenVaultCount > 0

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("recycle_bin_review_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.recycle_bin_title),
                onNavigateBack = onNavigateBack,
                trailingAction =
                    if (hasAnyTrash) {
                        {
                            TextButton(
                                onClick = onEmptyBinClick,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("bin_review_empty_all_btn"),
                            ) {
                                Text(
                                    text = stringResource(R.string.bin_detail_empty_action),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                    } else {
                        null
                    },
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (hiddenVaultCount > 0 && !isVaultUnlocked) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("recycle_bin_locked_vault_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier =
                                    Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(extended.primaryContainerSolid.copy(alpha = 0.12f)),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Text(
                                text =
                                    if (hiddenVaultCount == 1) {
                                        stringResource(R.string.bin_locked_vault_single_title)
                                    } else {
                                        stringResource(R.string.bin_locked_vault_plural_title, hiddenVaultCount)
                                    },
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        Text(
                            text = stringResource(R.string.bin_locked_vault_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        if (!authFeedbackMessage.isNullOrBlank() && !showPinSheet) {
                            Text(
                                text = authFeedbackMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier =
                                    Modifier
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                        .testTag("recycle_bin_auth_feedback"),
                            )
                        }
                        Button(
                            onClick = onRequestBiometricUnlock,
                            shape = RoundedCornerShape(percent = 50),
                            colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = extended.primaryContainerSolid,
                                    contentColor = extended.onPrimaryContainerSolid,
                                ),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("recycle_bin_unlock_vault_btn"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Fingerprint,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.bin_locked_vault_unlock_cta),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        if (!authFeedbackMessage.isNullOrBlank() && isPinConfigured && !showPinSheet) {
                            TextButton(
                                onClick = onOpenPinSheet,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("recycle_bin_use_pin_btn"),
                            ) {
                                Text(
                                    text = stringResource(R.string.vault_detail_use_pin_cta),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }

            if (hiddenVaultCount > 0 && !isVaultUnlocked && showPinSheet && isPinConfigured) {
                VaultPinSheet(
                    isPinConfigured = true,
                    remainingThrottleSeconds = remainingThrottleSeconds,
                    errorMessage = authFeedbackMessage,
                    isBusy = isVerifyingPin,
                    onClose = onClosePinSheet,
                    onRequestBiometricUnlock = onRequestBiometricUnlock,
                    onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                    onSubmitPinForUnlock = onSubmitPinForUnlock,
                    onConfigureNewPin = onConfigureNewPin,
                )
            } else {
                if (visibleMessages.isNotEmpty()) {
                    Text(
                        text =
                            if (visibleMessages.size == 1) {
                                stringResource(R.string.bin_standard_section_single)
                            } else {
                                stringResource(R.string.bin_standard_section_plural, visibleMessages.size)
                            },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .padding(horizontal = 4.dp)
                                .semantics { heading() }
                                .testTag("recycle_bin_standard_section_header"),
                    )
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(visibleMessages, key = { it.messageMetaId }) { item ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = extended.surfaceLowest,
                            border = BorderStroke(1.dp, extended.cardBorder),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("trash_item_${item.messageMetaId}"),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = item.displayTitle,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text =
                                            stringResource(
                                                R.string.bin_detail_days_left_format,
                                                item.remainingDaysUntilPurge(nowMillis),
                                            ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                                Text(
                                    text = "${item.protocol.name} · ${item.previewSummary}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = { onRestoreToInbox(item.messageMetaId) },
                                        shape = RoundedCornerShape(percent = 50),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        modifier =
                                            Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("restore_inbox_btn_${item.messageMetaId}"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.bin_detail_restore_inbox_cta),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                    TextButton(
                                        onClick = { onRestoreToVault(item.messageMetaId) },
                                        shape = RoundedCornerShape(percent = 50),
                                        modifier =
                                            Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("restore_vault_btn_${item.messageMetaId}"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.bin_detail_restore_vault_cta),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
