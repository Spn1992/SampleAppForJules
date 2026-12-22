package com.mysmsapp.privatesms.feature.settings

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SelectableActionCard
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.HiddenThreadSelectionKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Guided Default-SMS Offboarding Screen (Requirement 8 & Acceptance Criterion 5):
 * "Restore hidden messages before switching default SMS app".
 *
 * Enforces `FLAG_SECURE`, masks `VAULT_OWNED` thread titles while locked, and blocks
 * selecting or restoring `VAULT_OWNED` conversations until Vault authentication succeeds.
 */
@Composable
fun DefaultSmsOffboardingScreen(
    inventory: VaultTrashInventory?,
    onNavigateBack: () -> Unit,
    onSaveEncryptedBackupClick: () -> Unit,
    onRestoreSelectedAndLaunchSystemPicker: (Set<HiddenThreadSelectionKey>) -> Unit,
    isVaultUnlocked: Boolean = !(inventory?.isVaultBiometricLocked ?: true),
    vaultSessionMode: VaultSessionMode =
        if (isVaultUnlocked) VaultSessionMode.UNLOCKED_REAL else VaultSessionMode.LOCKED,
    isPinConfigured: Boolean = false,
    hasPinStorageReadError: Boolean = false,
    isBiometricAvailable: Boolean = true,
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
    isLoading: Boolean = inventory == null,
    snackbarHostState: SnackbarHostState? = null,
    statusMessage: String? = null,
    statusSeverity: AccessibleStatusBannerSeverity = AccessibleStatusBannerSeverity.Info,
    onDismissStatusMessage: (() -> Unit)? = null,
) {
    // Always enforce FLAG_SECURE on offboarding screen so vaulted metadata cannot be captured
    FlagSecureScreenEffect(enabled = true)
    val effectiveLoading = isLoading || inventory == null
    val readyInventory = if (effectiveLoading) null else inventory
    val effectiveVaultUnlocked = vaultSessionMode == VaultSessionMode.UNLOCKED_REAL
    val vaultAuthRequired =
        readyInventory != null && OffboardingSelectionRules.requiresVaultAuth(vaultSessionMode)

    var selectedIndices by rememberSaveable(readyInventory?.hiddenThreads?.size ?: -1, effectiveVaultUnlocked) {
        mutableStateOf(
            OffboardingSelectionRules.selectableHiddenThreadIndices(
                inventory = readyInventory,
                isVaultUnlocked = effectiveVaultUnlocked,
            ),
        )
    }
    var blockedRestoreNotice by rememberSaveable(effectiveVaultUnlocked) { mutableStateOf<String?>(null) }

    val selectedKeys =
        OffboardingSelectionRules.resolveSelectedHiddenThreadKeys(
            inventory = readyInventory,
            selectedIndices = selectedIndices,
            isVaultUnlocked = effectiveVaultUnlocked,
        )
    val blockedNoticeText = stringResource(R.string.offboarding_vault_restore_blocked)
    val pinSheetMode =
        OffboardingSelectionRules.resolvePinSheetMode(
            vaultAuthRequired = vaultAuthRequired,
            isVaultUnlocked = effectiveVaultUnlocked,
            showPinSheet = showPinSheet,
            isPinConfigured = isPinConfigured,
            hasPinStorageReadError = hasPinStorageReadError,
        )

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("default_sms_offboarding_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = {
            if (snackbarHostState != null) {
                SnackbarHost(hostState = snackbarHostState)
            }
        },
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
                OffboardingInventorySummaryCard(inventory = readyInventory)

                OffboardingStatusBanner(
                    statusMessage = statusMessage,
                    statusSeverity = statusSeverity,
                    onDismissStatusMessage = onDismissStatusMessage,
                )

                if (vaultAuthRequired && pinSheetMode == null) {
                    OffboardingVaultAuthGateCard(
                        isPinConfigured = isPinConfigured,
                        hasPinStorageReadError = hasPinStorageReadError,
                        blockedRestoreNotice = blockedRestoreNotice,
                        authFeedbackMessage = authFeedbackMessage,
                        onRequestBiometricUnlock = onRequestBiometricUnlock,
                        onOpenPinSheet = onOpenPinSheet,
                    )
                }

                if (pinSheetMode != null) {
                    VaultPinSheet(
                        isPinConfigured = pinSheetMode == OffboardingPinSheetMode.ENTER_EXISTING,
                        remainingThrottleSeconds = remainingThrottleSeconds,
                        errorMessage = authFeedbackMessage,
                        isBusy = isVerifyingPin,
                        isBiometricAvailable = isBiometricAvailable,
                        onClose = onClosePinSheet,
                        onRequestBiometricUnlock = onRequestBiometricUnlock,
                        onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                        onSubmitPinForUnlock = onSubmitPinForUnlock,
                        onConfigureNewPin = onConfigureNewPin,
                    )
                } else {
                    OffboardingHiddenThreadsSection(
                        inventory = readyInventory,
                        vaultAuthRequired = vaultAuthRequired,
                        isVaultUnlocked = effectiveVaultUnlocked,
                        selectedIndices = selectedIndices,
                        onSelectAll = {
                            if (OffboardingSelectionRules.hasLockedVaultRows(readyInventory, vaultAuthRequired)) {
                                blockedRestoreNotice = blockedNoticeText
                            }
                            selectedIndices =
                                OffboardingSelectionRules.selectableHiddenThreadIndices(
                                    inventory = readyInventory,
                                    isVaultUnlocked = effectiveVaultUnlocked,
                                )
                        },
                        onClearSelection = { selectedIndices = emptyList() },
                        onToggleRow = { idx, isLockedVaultRow, checked ->
                            if (isLockedVaultRow) {
                                blockedRestoreNotice = blockedNoticeText
                                onRequestBiometricUnlock()
                            } else {
                                selectedIndices =
                                    OffboardingSelectionRules.toggleIndexSelection(
                                        selectedIndices,
                                        idx,
                                        checked,
                                    )
                            }
                        },
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }

            OffboardingFooterActions(
                selectedCount = selectedKeys.size,
                isLoading = effectiveLoading,
                onSaveEncryptedBackupClick = onSaveEncryptedBackupClick,
                onConfirmRestoreAndSwitch = {
                    onRestoreSelectedAndLaunchSystemPicker(selectedKeys)
                },
            )
        }
    }
}

@Composable
private fun OffboardingStatusBanner(
    statusMessage: String?,
    statusSeverity: AccessibleStatusBannerSeverity,
    onDismissStatusMessage: (() -> Unit)?,
) {
    if (statusMessage.isNullOrBlank()) return
    AccessibleStatusBanner(
        message = statusMessage,
        severity = statusSeverity,
        trailingContent =
            onDismissStatusMessage?.let { onDismiss ->
                {
                    BannerDismissButton(
                        onDismiss = onDismiss,
                        testTag = "offboarding_status_banner_dismiss",
                    )
                }
            },
        modifier = Modifier.testTag("offboarding_status_banner"),
    )
}

/**
 * Private Vault management screen (`VAULT_OWNED`) enforcing `FLAG_SECURE` (`SPEC.md` Section 5.3)
 * and requiring biometric/PIN unlock (`SPEC.md` Section 4.15), matching the approved Stitch design
 * (`eaecdb59cc4e4a50ae9c8183eddf5b25`).
 */
@Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList")
@Composable
fun PrivateVaultManagementScreen(
    isUnlocked: Boolean,
    vaultMessages: List<MessageMetaRecord>,
    onNavigateBack: () -> Unit,
    onRequestBiometricUnlock: () -> Unit,
    onUnvaultMessageToInbox: (Long) -> Unit,
    onMoveVaultMessageToTrash: (Long) -> Unit,
    isDecoyMode: Boolean = false,
    isPinConfigured: Boolean = false,
    isDecoyPinConfigured: Boolean = false,
    hideVaultEntryPoints: Boolean = false,
    hasPinStorageReadError: Boolean = false,
    canBootstrapInitialPin: Boolean = false,
    isBiometricAvailable: Boolean = true,
    showPinSheet: Boolean = false,
    showDecoyPinSheet: Boolean = false,
    remainingThrottleSeconds: Long = 0L,
    authFeedbackMessage: String? = null,
    isVerifyingPin: Boolean = false,
    onOpenPinSheet: () -> Unit = {},
    onClosePinSheet: () -> Unit = {},
    onRequestDeviceLockRecovery: () -> Unit = onRequestBiometricUnlock,
    onSubmitPinForUnlock: (CharArray) -> Unit = {},
    onConfigureNewPin: (CharArray) -> Unit = {},
    onToggleHideVaultEntryPoints: (Boolean) -> Unit = {},
    onOpenDecoyPinSheet: () -> Unit = {},
    onCloseDecoyPinSheet: () -> Unit = {},
    onConfigureDecoyPin: (CharArray) -> Unit = {},
    onRemoveDecoyPin: () -> Unit = {},
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    snackbarHostState: SnackbarHostState? = null,
    onUnvaultMessagesToInbox: (List<Long>) -> Unit = { ids -> ids.forEach(onUnvaultMessageToInbox) },
    onMoveVaultMessagesToTrash: (List<Long>) -> Unit = { ids -> ids.forEach(onMoveVaultMessageToTrash) },
    archivedSearchableTextById: Map<Long, String> = emptyMap(),
    filteredVaultMessages: List<MessageMetaRecord>? = null,
    onLoadReaderContent: (suspend (MessageMetaRecord) -> VaultArchivedMessageContent?)? = null,
    onUserInteraction: () -> Unit = {},
    searchQuery: String? = null,
    onSearchQueryChange: ((String) -> Unit)? = null,
    discreetVaultNotificationsEnabled: Boolean = false,
    discreetVaultNotificationLabel: String = "",
    onToggleDiscreetVaultNotifications: (Boolean) -> Unit = {},
    onSaveDiscreetVaultNotificationLabel: (String) -> Unit = {},
) {
    // Enforce FLAG_SECURE while viewing or unlocking Private Conversations
    FlagSecureScreenEffect(enabled = true)
    val extended = LocalPrivateSmsExtendedColors.current

    var internalSearchQuery by remember { mutableStateOf("") }
    val effectiveSearchQuery = searchQuery ?: internalSearchQuery
    val updateSearchQuery: (String) -> Unit = { updated ->
        if (searchQuery == null) {
            internalSearchQuery = updated
        }
        onSearchQueryChange?.invoke(updated)
    }
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var readerTargetItem by remember { mutableStateOf<MessageMetaRecord?>(null) }
    var readerContent by remember { mutableStateOf<VaultArchivedMessageContent?>(null) }
    var isReaderLoading by remember { mutableStateOf(false) }

    LaunchedEffect(isUnlocked) {
        if (!isUnlocked) {
            if (searchQuery == null) {
                internalSearchQuery = ""
            } else if (searchQuery.isNotEmpty()) {
                onSearchQueryChange?.invoke("")
            }
            isSelectionMode = false
            selectedIds = emptySet()
            readerTargetItem = null
            readerContent = null
            isReaderLoading = false
        }
    }

    LaunchedEffect(vaultMessages) {
        val validIds = vaultMessages.map { it.messageMetaId }.toSet()
        selectedIds = selectedIds.intersect(validIds)
        if (readerTargetItem != null && readerTargetItem?.messageMetaId !in validIds) {
            readerTargetItem = null
            readerContent = null
            isReaderLoading = false
        }
    }

    LaunchedEffect(readerTargetItem?.messageMetaId, isUnlocked) {
        val target = readerTargetItem
        if (!isUnlocked || target == null) {
            readerContent = null
            isReaderLoading = false
            return@LaunchedEffect
        }
        val loader = onLoadReaderContent
        if (loader == null) {
            readerContent = null
            isReaderLoading = false
        } else {
            isReaderLoading = true
            readerContent = loader(target)
            isReaderLoading = false
        }
    }

    val isRealUnlocked = isUnlocked && !isDecoyMode
    val isAnyVaultViewOpen = isRealUnlocked || isDecoyMode
    val visibleVaultMessages = if (isRealUnlocked) vaultMessages else emptyList()
    val fallbackFilteredMessages by
        produceState(
            initialValue = visibleVaultMessages,
            filteredVaultMessages,
            visibleVaultMessages,
            archivedSearchableTextById,
            effectiveSearchQuery,
        ) {
            if (filteredVaultMessages != null) {
                value = filteredVaultMessages
            } else if (effectiveSearchQuery.isBlank()) {
                value = visibleVaultMessages
            } else {
                val computed =
                    withContext(Dispatchers.Default) {
                        filterPrivateVaultMessages(
                            messages = visibleVaultMessages,
                            archivedSearchableTextById = archivedSearchableTextById,
                            query = effectiveSearchQuery,
                        )
                    }
                withContext(Dispatchers.Main.immediate) {
                    value = computed
                }
            }
        }
    val filteredMessages = filteredVaultMessages ?: fallbackFilteredMessages
    val canShowSelectAction =
        isRealUnlocked && !showPinSheet && !showDecoyPinSheet && !isLoading && visibleVaultMessages.isNotEmpty() && !isSelectionMode

    BackHandler(enabled = isSelectionMode) {
        onUserInteraction()
        isSelectionMode = false
        selectedIds = emptySet()
    }

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("private_vault_management_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = {
            if (snackbarHostState != null) {
                SnackbarHost(hostState = snackbarHostState)
            }
        },
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.private_vault_title),
                onNavigateBack = onNavigateBack,
                trailingAction =
                    if (canShowSelectAction) {
                        {
                            TextButton(
                                onClick = {
                                    onUserInteraction()
                                    isSelectionMode = true
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("private_vault_select_btn"),
                            ) {
                                Text(
                                    text = stringResource(R.string.private_vault_select_cta),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    } else {
                        null
                    },
            )
        },
    ) { innerPadding ->
        if (!isAnyVaultViewOpen) {
            LockedPrivateVaultContent(
                isPinConfigured = isPinConfigured,
                hasPinStorageReadError = hasPinStorageReadError,
                canBootstrapInitialPin = canBootstrapInitialPin,
                isBiometricAvailable = isBiometricAvailable,
                showPinSheet = showPinSheet,
                remainingThrottleSeconds = remainingThrottleSeconds,
                authFeedbackMessage = authFeedbackMessage,
                isVerifyingPin = isVerifyingPin,
                onRequestBiometricUnlock = onRequestBiometricUnlock,
                onOpenPinSheet = onOpenPinSheet,
                onClosePinSheet = onClosePinSheet,
                onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                onSubmitPinForUnlock = onSubmitPinForUnlock,
                onConfigureNewPin = onConfigureNewPin,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
            )
        } else if (isRealUnlocked && showDecoyPinSheet) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                verticalArrangement = Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                VaultDecoyPinSheet(
                    errorMessage = authFeedbackMessage,
                    isBusy = isVerifyingPin,
                    onClose = onCloseDecoyPinSheet,
                    onConfigureDecoyPin = onConfigureDecoyPin,
                )
            }
        } else if (isRealUnlocked && showPinSheet) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                verticalArrangement = Arrangement.Bottom,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                VaultPinSheet(
                    isPinConfigured = false,
                    remainingThrottleSeconds = remainingThrottleSeconds,
                    errorMessage = authFeedbackMessage,
                    isBusy = isVerifyingPin,
                    isBiometricAvailable = isBiometricAvailable,
                    onClose = onClosePinSheet,
                    onRequestBiometricUnlock = onRequestBiometricUnlock,
                    onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                    onSubmitPinForUnlock = onSubmitPinForUnlock,
                    onConfigureNewPin = onConfigureNewPin,
                )
            }
        } else if (isLoading && !isDecoyMode) {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Loading,
                title = stringResource(R.string.vault_detail_loading_title),
                message = stringResource(R.string.vault_detail_loading_body),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .testTag("private_vault_loading_state"),
            )
        } else {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isRealUnlocked && (!isPinConfigured || hasPinStorageReadError)) {
                    item(key = "unlocked_pin_setup_header") {
                        OutlinedButton(
                            onClick = onOpenPinSheet,
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, extended.controlBorder),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("unlocked_setup_vault_pin_btn"),
                        ) {
                            Text(
                                text = stringResource(R.string.vault_detail_setup_pin_cta),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
                if (visibleVaultMessages.isNotEmpty() || effectiveSearchQuery.isNotEmpty()) {
                    item(key = "private_vault_search_bar") {
                        PrivateVaultSearchBar(
                            searchQuery = effectiveSearchQuery,
                            onSearchQueryChange = { updated ->
                                onUserInteraction()
                                updateSearchQuery(updated)
                            },
                        )
                    }
                }
                if (isSelectionMode) {
                    item(key = "private_vault_selection_bar") {
                        PrivateVaultSelectionBar(
                            selectedCount = selectedIds.size,
                            onSelectAll = {
                                onUserInteraction()
                                selectedIds = filteredMessages.map { it.messageMetaId }.toSet()
                            },
                            onClearSelection = {
                                onUserInteraction()
                                selectedIds = emptySet()
                                isSelectionMode = false
                            },
                            onUnvaultSelected = {
                                val ids = selectedIds.toList()
                                if (ids.isNotEmpty()) {
                                    onUserInteraction()
                                    onUnvaultMessagesToInbox(ids)
                                    selectedIds = emptySet()
                                    isSelectionMode = false
                                }
                            },
                            onMoveSelectedToTrash = {
                                val ids = selectedIds.toList()
                                if (ids.isNotEmpty()) {
                                    onUserInteraction()
                                    onMoveVaultMessagesToTrash(ids)
                                    selectedIds = emptySet()
                                    isSelectionMode = false
                                }
                            },
                        )
                    }
                }
                if (visibleVaultMessages.isEmpty()) {
                    item(key = "vault_empty_state") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = extended.surfaceLowest,
                            border = BorderStroke(1.dp, extended.cardBorder),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("private_vault_empty_state"),
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.vault_detail_empty_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Text(
                                    text = stringResource(R.string.vault_detail_empty_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else if (filteredMessages.isEmpty()) {
                    item(key = "private_vault_no_results") {
                        PrivateVaultNoResultsCard(
                            onClearSearch = {
                                onUserInteraction()
                                updateSearchQuery("")
                            },
                        )
                    }
                }
                items(filteredMessages, key = { it.messageMetaId }) { item ->
                    val isSelected = item.messageMetaId in selectedIds
                    val toggleItemSelection = {
                        onUserInteraction()
                        selectedIds =
                            if (isSelected) {
                                selectedIds - item.messageMetaId
                            } else {
                                selectedIds + item.messageMetaId
                            }
                    }
                    SelectableActionCard(
                        isSelected = isSelected,
                        isSelectionMode = isSelectionMode,
                        onToggleSelect = toggleItemSelection,
                        onPrimaryClick = {
                            onUserInteraction()
                            readerTargetItem = item
                        },
                        onLongClick = {
                            onUserInteraction()
                            isSelectionMode = true
                            selectedIds = selectedIds + item.messageMetaId
                        },
                        primaryClickLabel = stringResource(R.string.vault_item_open_action, item.displayTitle),
                        selectionClickLabel =
                            stringResource(
                                if (isSelected) {
                                    R.string.vault_item_deselect_action
                                } else {
                                    R.string.vault_item_select_action
                                },
                                item.displayTitle,
                            ),
                        showCheckbox = isSelectionMode,
                        checkboxModifier = Modifier.testTag("vault_select_checkbox_${item.messageMetaId}"),
                        containerColor =
                            if (isSelected) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                            } else {
                                extended.surfaceLowest
                            },
                        border =
                            if (isSelected) {
                                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                            } else {
                                BorderStroke(1.dp, extended.cardBorder)
                            },
                        contentPadding = PaddingValues(16.dp),
                        sectionSpacing = 8.dp,
                        contentVerticalSpacing = 8.dp,
                        contentModifier = Modifier.testTag("vault_item_${item.messageMetaId}"),
                        actions =
                            if (!isSelectionMode) {
                                {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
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
                            } else {
                                null
                            },
                    ) {
                        Text(
                            text = item.displayTitle,
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.vault_item_subtitle_format,
                                    item.protocol.name,
                                    item.previewSummary,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (isRealUnlocked && !isSelectionMode) {
                    item(key = "vault_stealth_and_decoy_controls") {
                        VaultStealthAndDecoyControlsCard(
                            hideVaultEntryPoints = hideVaultEntryPoints,
                            isPinConfigured = isPinConfigured && !hasPinStorageReadError,
                            isDecoyPinConfigured = isDecoyPinConfigured,
                            onToggleHideVaultEntryPoints = onToggleHideVaultEntryPoints,
                            onConfigureDecoyPinClick = onOpenDecoyPinSheet,
                            onRemoveDecoyPinClick = onRemoveDecoyPin,
                        )
                    }
                    item(key = "vault_discreet_alerts_controls") {
                        DiscreetVaultNotificationsCard(
                            enabled = discreetVaultNotificationsEnabled,
                            savedCustomLabel = discreetVaultNotificationLabel,
                            onToggleEnabled = onToggleDiscreetVaultNotifications,
                            onSaveCustomLabel = onSaveDiscreetVaultNotificationLabel,
                            onUserInteraction = onUserInteraction,
                        )
                    }
                }
            }
        }
    }

    val openReaderItem = readerTargetItem
    if (isUnlocked && openReaderItem != null) {
        PrivateVaultMessageReaderSheet(
            item = openReaderItem,
            content = readerContent,
            isLoading = isReaderLoading,
            onDismiss = {
                onUserInteraction()
                readerTargetItem = null
                readerContent = null
            },
            onUnvault = {
                onUserInteraction()
                onUnvaultMessageToInbox(openReaderItem.messageMetaId)
                readerTargetItem = null
                readerContent = null
            },
            onMoveToTrash = {
                onUserInteraction()
                onMoveVaultMessageToTrash(openReaderItem.messageMetaId)
                readerTargetItem = null
                readerContent = null
            },
        )
    }
}

@Composable
private fun LockedPrivateVaultContent(
    isPinConfigured: Boolean,
    hasPinStorageReadError: Boolean,
    canBootstrapInitialPin: Boolean,
    isBiometricAvailable: Boolean,
    showPinSheet: Boolean,
    remainingThrottleSeconds: Long,
    authFeedbackMessage: String?,
    isVerifyingPin: Boolean,
    onRequestBiometricUnlock: () -> Unit,
    onOpenPinSheet: () -> Unit,
    onClosePinSheet: () -> Unit,
    onRequestDeviceLockRecovery: () -> Unit,
    onSubmitPinForUnlock: (CharArray) -> Unit,
    onConfigureNewPin: (CharArray) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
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
            SectionHeader(
                title = stringResource(R.string.vault_detail_locked_title),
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
            val canShowLockedPinSheet =
                showPinSheet && !hasPinStorageReadError && (isPinConfigured || canBootstrapInitialPin)
            if (!effectiveLockedFeedback.isNullOrBlank() && !canShowLockedPinSheet) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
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
            PrivateSmsPrimaryButton(
                onClick = onRequestBiometricUnlock,
                shape = MaterialTheme.shapes.medium,
                modifier =
                    Modifier
                        .fillMaxWidth()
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
            if (!canShowLockedPinSheet) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onOpenPinSheet,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, extended.controlBorder),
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

        if (shouldShowLockedVaultPinSheet(showPinSheet, hasPinStorageReadError, isPinConfigured, canBootstrapInitialPin)) {
            VaultPinSheet(
                isPinConfigured = isPinConfigured,
                remainingThrottleSeconds = remainingThrottleSeconds,
                errorMessage = authFeedbackMessage,
                isBusy = isVerifyingPin,
                isBiometricAvailable = isBiometricAvailable,
                onClose = onClosePinSheet,
                onRequestBiometricUnlock = onRequestBiometricUnlock,
                onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                onSubmitPinForUnlock = onSubmitPinForUnlock,
                onConfigureNewPin = onConfigureNewPin,
                scrollable = false,
            )
        }
    }
}

private fun shouldShowLockedVaultPinSheet(
    showPinSheet: Boolean,
    hasPinStorageReadError: Boolean,
    isPinConfigured: Boolean,
    canBootstrapInitialPin: Boolean,
): Boolean {
    if (!showPinSheet || hasPinStorageReadError) return false
    return isPinConfigured || canBootstrapInitialPin
}

/**
 * Recycle Bin review screen (`TRASH_OWNED`) enforcing `FLAG_SECURE`, hiding Vault-originated
 * trashed messages behind a locked summary card while Vault is locked (matching Stitch mockup
 * `28a9a9a62b844cd19e8e3637d507f017`), and allowing restoration of visible items.
 */
@Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList")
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
    isBiometricAvailable: Boolean = true,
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
    isLoading: Boolean = false,
    snackbarHostState: SnackbarHostState? = null,
    onRestoreMessagesToInbox: (List<Long>, Boolean) -> Unit = { ids, _ -> ids.forEach(onRestoreToInbox) },
    onRestoreMessagesToVault: (List<Long>) -> Unit = { ids -> ids.forEach(onRestoreToVault) },
    onRestoreAllVisible: (List<Long>) -> Unit = { ids -> ids.forEach(onRestoreToInbox) },
    onDeleteMessagesForever: (List<Long>) -> Unit = {},
    onUserInteraction: () -> Unit = {},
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
    val hasAnyTrash = !isLoading && (visibleMessages.isNotEmpty() || hiddenVaultCount > 0)

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(RecycleBinFilter.ALL) }
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var pendingDeleteForeverIds by remember { mutableStateOf<List<Long>?>(null) }
    var showRestoreAllConfirm by remember { mutableStateOf(false) }
    var pendingCleartextRestoreIds by remember { mutableStateOf<List<Long>?>(null) }

    LaunchedEffect(isVaultUnlocked) {
        if (!isVaultUnlocked) {
            searchQuery = ""
            selectedFilter = RecycleBinFilter.ALL
            val nonVaultIds =
                trashedMessages
                    .filter { it.originBeforeTrash != MessageStorageState.VAULT_OWNED }
                    .map { it.messageMetaId }
                    .toSet()
            selectedIds = selectedIds.intersect(nonVaultIds)
            if (selectedIds.isEmpty()) {
                isSelectionMode = false
            }
            pendingCleartextRestoreIds = null
            pendingDeleteForeverIds =
                pendingDeleteForeverIds?.filter { it in nonVaultIds }?.takeIf { it.isNotEmpty() }
        }
    }

    LaunchedEffect(visibleMessages) {
        val visibleIdSet = visibleMessages.map { it.messageMetaId }.toSet()
        selectedIds = selectedIds.intersect(visibleIdSet)
    }

    val filteredMessages =
        remember(visibleMessages, searchQuery, selectedFilter, isVaultUnlocked) {
            filterRecycleBinMessages(
                messages = visibleMessages,
                query = searchQuery,
                filter = selectedFilter,
                isVaultUnlocked = isVaultUnlocked,
            )
        }
    val visibleById = remember(visibleMessages) { visibleMessages.associateBy { it.messageMetaId } }

    BackHandler(enabled = isSelectionMode) {
        onUserInteraction()
        isSelectionMode = false
        selectedIds = emptySet()
    }

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("recycle_bin_review_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = {
            if (snackbarHostState != null) {
                SnackbarHost(hostState = snackbarHostState)
            }
        },
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.recycle_bin_title),
                onNavigateBack = onNavigateBack,
                trailingAction =
                    if (hasAnyTrash) {
                        {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                if (visibleMessages.isNotEmpty() && !isSelectionMode) {
                                    TextButton(
                                        onClick = {
                                            onUserInteraction()
                                            isSelectionMode = true
                                        },
                                        modifier =
                                            Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("recycle_bin_select_btn"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.recycle_bin_select_cta),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            onUserInteraction()
                                            showRestoreAllConfirm = true
                                        },
                                        modifier =
                                            Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("recycle_bin_restore_all_btn"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.recycle_bin_restore_all_cta),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                }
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
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    } else {
                        null
                    },
            )
        },
    ) { innerPadding ->
        if (isLoading) {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Loading,
                title = stringResource(R.string.bin_detail_loading_title),
                message = stringResource(R.string.bin_detail_loading_body),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .testTag("recycle_bin_loading_state"),
            )
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (hiddenVaultCount > 0 && !isVaultUnlocked) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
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
                                            .clip(MaterialTheme.shapes.small)
                                            .background(extended.accentForeground.copy(alpha = 0.12f)),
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
                                        pluralStringResource(
                                            R.plurals.bin_locked_vault_title,
                                            hiddenVaultCount,
                                            hiddenVaultCount,
                                        ),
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
                            PrivateSmsPrimaryButton(
                                onClick = onRequestBiometricUnlock,
                                shape = CircleShape,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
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

                val hasLockedVaultItems = hiddenVaultCount > 0 && !isVaultUnlocked
                if (hasLockedVaultItems && showPinSheet && isPinConfigured) {
                    VaultPinSheet(
                        isPinConfigured = true,
                        remainingThrottleSeconds = remainingThrottleSeconds,
                        errorMessage = authFeedbackMessage,
                        isBusy = isVerifyingPin,
                        isBiometricAvailable = isBiometricAvailable,
                        onClose = onClosePinSheet,
                        onRequestBiometricUnlock = onRequestBiometricUnlock,
                        onRequestDeviceLockRecovery = onRequestDeviceLockRecovery,
                        onSubmitPinForUnlock = onSubmitPinForUnlock,
                        onConfigureNewPin = onConfigureNewPin,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                } else {
                    LazyColumn(
                        modifier =
                            Modifier
                                .weight(1f)
                                .testTag("recycle_bin_list"),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (visibleMessages.isNotEmpty() || searchQuery.isNotEmpty() || selectedFilter != RecycleBinFilter.ALL) {
                            item(key = "recycle_bin_search_and_filters") {
                                RecycleBinSearchAndFilterBar(
                                    searchQuery = searchQuery,
                                    onSearchQueryChange = { updated ->
                                        onUserInteraction()
                                        searchQuery = updated
                                    },
                                    selectedFilter = selectedFilter,
                                    onSelectFilter = { filter ->
                                        onUserInteraction()
                                        selectedFilter = filter
                                    },
                                    isVaultUnlocked = isVaultUnlocked,
                                )
                            }
                        }

                        if (isSelectionMode) {
                            item(key = "recycle_bin_selection_bar") {
                                RecycleBinSelectionBar(
                                    selectedCount = selectedIds.size,
                                    onSelectAllVisible = {
                                        onUserInteraction()
                                        selectedIds = filteredMessages.map { it.messageMetaId }.toSet()
                                    },
                                    onClearSelection = {
                                        onUserInteraction()
                                        selectedIds = emptySet()
                                        isSelectionMode = false
                                    },
                                    onRestoreSelectedToInbox = {
                                        val ids = selectedIds.toList()
                                        if (ids.isNotEmpty()) {
                                            onUserInteraction()
                                            val hasVaultOrigin =
                                                ids.any { id ->
                                                    visibleById[id]?.originBeforeTrash == MessageStorageState.VAULT_OWNED
                                                }
                                            if (hasVaultOrigin) {
                                                pendingCleartextRestoreIds = ids
                                            } else {
                                                onRestoreMessagesToInbox(ids, false)
                                                selectedIds = emptySet()
                                                isSelectionMode = false
                                            }
                                        }
                                    },
                                    onRestoreSelectedToVault = {
                                        val ids = selectedIds.toList()
                                        if (ids.isNotEmpty()) {
                                            onUserInteraction()
                                            onRestoreMessagesToVault(ids)
                                            selectedIds = emptySet()
                                            isSelectionMode = false
                                        }
                                    },
                                    onDeleteSelectedForever = {
                                        val ids = selectedIds.toList()
                                        if (ids.isNotEmpty()) {
                                            onUserInteraction()
                                            pendingDeleteForeverIds = ids
                                        }
                                    },
                                )
                            }
                        }

                        if (visibleMessages.isNotEmpty()) {
                            item(key = "recycle_bin_standard_section_header") {
                                Text(
                                    text =
                                        pluralStringResource(
                                            R.plurals.bin_standard_section_header,
                                            filteredMessages.size,
                                            filteredMessages.size,
                                        ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier
                                            .padding(horizontal = 4.dp)
                                            .semantics { heading() }
                                            .testTag("recycle_bin_standard_section_header"),
                                )
                            }
                        }

                        if (visibleMessages.isEmpty() && hiddenVaultCount == 0) {
                            item(key = "recycle_bin_empty_state") {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = extended.surfaceLowest,
                                    border = BorderStroke(1.dp, extended.cardBorder),
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .testTag("recycle_bin_empty_state"),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(20.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.bin_detail_empty_title),
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.semantics { heading() },
                                        )
                                        Text(
                                            text = stringResource(R.string.bin_detail_empty_body),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        } else if (visibleMessages.isNotEmpty() && filteredMessages.isEmpty()) {
                            item(key = "recycle_bin_no_results") {
                                RecycleBinNoResultsCard(
                                    onResetFilters = {
                                        onUserInteraction()
                                        searchQuery = ""
                                        selectedFilter = RecycleBinFilter.ALL
                                    },
                                )
                            }
                        }
                        items(filteredMessages, key = { it.messageMetaId }) { item ->
                            val isSelected = item.messageMetaId in selectedIds
                            val toggleItemSelection = {
                                onUserInteraction()
                                selectedIds =
                                    if (isSelected) {
                                        selectedIds - item.messageMetaId
                                    } else {
                                        selectedIds + item.messageMetaId
                                    }
                            }
                            SelectableActionCard(
                                isSelected = isSelected,
                                isSelectionMode = isSelectionMode,
                                onToggleSelect = toggleItemSelection,
                                onPrimaryClick = null,
                                onLongClick = {
                                    onUserInteraction()
                                    isSelectionMode = true
                                    selectedIds = selectedIds + item.messageMetaId
                                },
                                selectionClickLabel =
                                    stringResource(
                                        if (isSelected) {
                                            R.string.trash_item_deselect_action
                                        } else {
                                            R.string.trash_item_select_action
                                        },
                                        item.displayTitle,
                                    ),
                                showCheckbox = isSelectionMode,
                                checkboxModifier = Modifier.testTag("trash_select_checkbox_${item.messageMetaId}"),
                                containerColor =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                                    } else {
                                        extended.surfaceLowest
                                    },
                                border =
                                    if (isSelected) {
                                        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                    } else {
                                        BorderStroke(1.dp, extended.cardBorder)
                                    },
                                contentPadding = PaddingValues(16.dp),
                                sectionSpacing = 10.dp,
                                contentVerticalSpacing = 10.dp,
                                contentModifier = Modifier.testTag("trash_item_${item.messageMetaId}"),
                                actions =
                                    if (!isSelectionMode) {
                                        {
                                            FlowRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                OutlinedButton(
                                                    onClick = {
                                                        if (item.originBeforeTrash == MessageStorageState.VAULT_OWNED &&
                                                            isVaultUnlocked
                                                        ) {
                                                            onUserInteraction()
                                                            pendingCleartextRestoreIds = listOf(item.messageMetaId)
                                                        } else {
                                                            onRestoreToInbox(item.messageMetaId)
                                                        }
                                                    },
                                                    shape = CircleShape,
                                                    border = BorderStroke(1.dp, extended.controlBorder),
                                                    modifier =
                                                        Modifier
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
                                                    shape = CircleShape,
                                                    modifier =
                                                        Modifier
                                                            .heightIn(min = 48.dp)
                                                            .testTag("restore_vault_btn_${item.messageMetaId}"),
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.bin_detail_restore_vault_cta),
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = MaterialTheme.colorScheme.secondary,
                                                    )
                                                }
                                                TextButton(
                                                    onClick = {
                                                        onUserInteraction()
                                                        pendingDeleteForeverIds = listOf(item.messageMetaId)
                                                    },
                                                    shape = CircleShape,
                                                    modifier =
                                                        Modifier
                                                            .heightIn(min = 48.dp)
                                                            .testTag("delete_forever_btn_${item.messageMetaId}"),
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.recycle_bin_delete_forever_cta),
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = MaterialTheme.colorScheme.error,
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                            ) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = item.displayTitle,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    val remainingDays = item.remainingDaysUntilPurge(nowMillis)
                                    Text(
                                        text =
                                            pluralStringResource(
                                                R.plurals.bin_detail_days_left,
                                                remainingDays,
                                                remainingDays,
                                            ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                                Text(
                                    text =
                                        stringResource(
                                            R.string.vault_item_subtitle_format,
                                            item.protocol.name,
                                            item.previewSummary,
                                        ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDeleteForeverIds?.let { targetIds ->
        RecycleBinDeleteForeverConfirmDialog(
            itemCount = targetIds.size,
            onConfirm = {
                pendingDeleteForeverIds = null
                onUserInteraction()
                onDeleteMessagesForever(targetIds)
                selectedIds = selectedIds - targetIds.toSet()
                if (selectedIds.isEmpty()) {
                    isSelectionMode = false
                }
            },
            onDismiss = { pendingDeleteForeverIds = null },
        )
    }

    if (showRestoreAllConfirm && visibleMessages.isNotEmpty()) {
        val visibleIds = visibleMessages.map { it.messageMetaId }
        RecycleBinRestoreAllConfirmDialog(
            itemCount = visibleIds.size,
            onConfirm = {
                showRestoreAllConfirm = false
                onUserInteraction()
                onRestoreAllVisible(visibleIds)
            },
            onDismiss = { showRestoreAllConfirm = false },
        )
    }

    pendingCleartextRestoreIds?.let { targetIds ->
        val vaultCount =
            targetIds.count { id ->
                visibleById[id]?.originBeforeTrash == MessageStorageState.VAULT_OWNED
            }
        RecycleBinCleartextRestoreConfirmDialog(
            vaultOriginCount = maxOf(1, vaultCount),
            onConfirm = {
                pendingCleartextRestoreIds = null
                onUserInteraction()
                onRestoreMessagesToInbox(targetIds, true)
                selectedIds = selectedIds - targetIds.toSet()
                if (selectedIds.isEmpty()) {
                    isSelectionMode = false
                }
            },
            onDismiss = { pendingCleartextRestoreIds = null },
        )
    }
}
