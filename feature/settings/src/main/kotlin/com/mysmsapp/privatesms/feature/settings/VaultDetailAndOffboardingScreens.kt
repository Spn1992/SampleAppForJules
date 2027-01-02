package com.mysmsapp.privatesms.feature.settings

import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SignatureSettings
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContact
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactSaveResult
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleSearchEmptyStateCard
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsExtendedFloatingActionButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.SearchFilterBackHandler
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SelectableActionCard
import com.mysmsapp.privatesms.core.designsystem.component.SelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.rememberSelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.HiddenThreadSelectionKey
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureMapper
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.StrictMmsAttachmentBatchResult
import com.mysmsapp.privatesms.core.telephony.mms.appendDraftAttachmentIfAbsent
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.estimateDraftMmsBudget
import com.mysmsapp.privatesms.core.telephony.mms.inspectDraftAttachmentWithFallback
import com.mysmsapp.privatesms.core.telephony.mms.loadDraftMmsAttachmentsStrict
import com.mysmsapp.privatesms.core.telephony.mms.removeDraftAttachmentByUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream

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

    val selectedIndicesState =
        rememberSaveable(readyInventory?.hiddenThreads?.size ?: -1, effectiveVaultUnlocked) {
            mutableStateOf(
                OffboardingSelectionRules.selectableHiddenThreadIndices(
                    inventory = readyInventory,
                    isVaultUnlocked = effectiveVaultUnlocked,
                ),
            )
        }
    val selectedIndicesSetState =
        remember(selectedIndicesState) {
            derivedStateOf { selectedIndicesState.value.toSet() }
        }
    var blockedRestoreNotice by rememberSaveable(effectiveVaultUnlocked) { mutableStateOf<String?>(null) }

    val selectedKeysState =
        remember(readyInventory, effectiveVaultUnlocked, selectedIndicesState) {
            derivedStateOf {
                OffboardingSelectionRules.resolveSelectedHiddenThreadKeys(
                    inventory = readyInventory,
                    selectedIndices = selectedIndicesState.value,
                    isVaultUnlocked = effectiveVaultUnlocked,
                )
            }
        }
    val blockedNoticeText = stringResource(R.string.offboarding_vault_restore_blocked)
    val latestOnRequestBiometricUnlock by rememberUpdatedState(onRequestBiometricUnlock)
    val onSelectAllHiddenThreads =
        remember(readyInventory, vaultAuthRequired, effectiveVaultUnlocked, blockedNoticeText, selectedIndicesState) {
            {
                if (OffboardingSelectionRules.hasLockedVaultRows(readyInventory, vaultAuthRequired)) {
                    blockedRestoreNotice = blockedNoticeText
                }
                selectedIndicesState.value =
                    OffboardingSelectionRules.selectableHiddenThreadIndices(
                        inventory = readyInventory,
                        isVaultUnlocked = effectiveVaultUnlocked,
                    )
            }
        }
    val onClearHiddenThreadsSelection =
        remember(selectedIndicesState) {
            { selectedIndicesState.value = emptyList() }
        }
    val onToggleHiddenThreadRow =
        remember(blockedNoticeText, selectedIndicesState) {
            { idx: Int, isLockedVaultRow: Boolean, checked: Boolean ->
                if (isLockedVaultRow) {
                    blockedRestoreNotice = blockedNoticeText
                    latestOnRequestBiometricUnlock()
                } else {
                    selectedIndicesState.value =
                        OffboardingSelectionRules.toggleIndexSelection(
                            selectedIndicesState.value,
                            idx,
                            checked,
                        )
                }
            }
        }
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
                        selectedIndicesState = selectedIndicesSetState,
                        onSelectAll = onSelectAllHiddenThreads,
                        onClearSelection = onClearHiddenThreadsSelection,
                        onToggleRow = onToggleHiddenThreadRow,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }

            OffboardingFooterActionsSlot(
                selectedKeysState = selectedKeysState,
                isLoading = effectiveLoading,
                onSaveEncryptedBackupClick = onSaveEncryptedBackupClick,
                onRestoreSelectedAndLaunchSystemPicker = onRestoreSelectedAndLaunchSystemPicker,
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
        hasInteractiveTrailingContent = onDismissStatusMessage != null,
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
    onLoadThreadReaderContent: (suspend (List<MessageMetaRecord>) -> Map<Long, VaultArchivedMessageContent>)? = null,
    onDecodeVaultImage: (suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?)? = null,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)? = null,
    onUserInteraction: () -> Unit = {},
    searchQuery: String? = null,
    onSearchQueryChange: ((String) -> Unit)? = null,
    discreetVaultNotificationsEnabled: Boolean = false,
    discreetVaultNotificationLabel: String = "",
    onToggleDiscreetVaultNotifications: (Boolean) -> Unit = {},
    onSaveDiscreetVaultNotificationLabel: (String) -> Unit = {},
    selectedLauncherIconPreset: LauncherIconPreset = LauncherIconPreset.DEFAULT,
    onOpenAppIconDisguiseClick: () -> Unit = {},
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    isDefaultSmsApp: Boolean = true,
    activeSims: List<ActiveSimSlot> = emptyList(),
    defaultSmsSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    onObserveThreadSmsEnvelopes: ((PrivateVaultThreadSummary) -> Flow<List<ArchivedSmsEnvelopeEntity>>)? = null,
    onObserveThreadMmsPdus: ((PrivateVaultThreadSummary) -> Flow<List<ArchivedMmsPduEntity>>)? = null,
    onLoadSendFailureDetails: (suspend (Long) -> SmsSendFailureDetails?)? = null,
    onLoadMmsSendFailureDetails: (suspend (Long) -> MmsUiErrorState?)? = null,
    onSendVaultReply: (suspend (PrivateVaultThreadSummary, String, Int) -> OutboundSmsResult)? = null,
    onSendVaultMmsReply: (suspend (PrivateVaultThreadSummary, String?, List<MmsAttachmentInput>, Int) -> OutboundSmsResult)? = null,
    onRetryVaultReply: (suspend (Long, Int?) -> OutboundSmsResult)? = null,
    retryingMessageIds: Set<Long> = emptySet(),
    onShowTransientMessage: ((String) -> Unit)? = null,
    enterKeySendsMessage: Boolean = false,
    attachmentUriLoader: MmsAttachmentUriLoader? = null,
    carrierConfigResolver: MmsCarrierConfigResolver? = null,
    attachmentPreparer: MmsAttachmentPreparer = remember { MmsAttachmentPreparer() },
    onBeginExternalPickerHandoff: () -> Unit = {},
    onEndExternalPickerHandoff: () -> Unit = {},
    isVaultUnlockedNow: () -> Boolean = { isUnlocked && !isDecoyMode },
    openExportOutputStream: ((Uri) -> OutputStream?)? = null,
    preRegisteredContacts: List<VaultPreRegisteredContact> = emptyList(),
    onRegisterPrivateContact: (suspend (String, String?) -> VaultPreRegisteredContactSaveResult)? = null,
    onRemovePrivateContact: ((String) -> Unit)? = null,
    contactsResolver: ContactsResolver? = null,
    simpleCharactersEnabled: Boolean = false,
    signatureSettings: SignatureSettings = SignatureSettings(),
    onLoadThreadSignatureOverride: (suspend (PrivateVaultThreadSummary) -> ConversationSignatureOverride)? = null,
    onSendVaultReplyWithSignatureOption: (suspend (PrivateVaultThreadSummary, String, Int, Boolean) -> OutboundSmsResult)? = null,
    onLockVaultNow: (() -> Unit)? = null,
) {
    // Enforce FLAG_SECURE while viewing or unlocking Private Conversations
    FlagSecureScreenEffect(enabled = true)
    val context = LocalContext.current
    val resources = LocalResources.current
    val extended = LocalPrivateSmsExtendedColors.current
    val scope = rememberCoroutineScope()
    val replySendFailedMsg = stringResource(R.string.private_vault_reply_send_failed)
    val replyUnavailableMsg = stringResource(R.string.private_vault_reply_unavailable)
    val pickerUnavailableMsg = stringResource(R.string.private_vault_composer_picker_unavailable)
    val exportAbortedLockedMsg = stringResource(R.string.private_vault_export_aborted_locked)
    val exportFailedMsg = stringResource(R.string.private_vault_export_failed)
    val youSenderLabel = stringResource(R.string.private_vault_msg_sender_you)
    val contactSavedStatusMsg = stringResource(R.string.private_vault_contact_saved_status)
    val contactSaveFailedMsg = stringResource(R.string.private_vault_contact_save_failed)

    var internalSearchQuery by remember { mutableStateOf("") }
    val effectiveSearchQuery = searchQuery ?: internalSearchQuery
    val updateSearchQuery: (String) -> Unit = { updated ->
        if (searchQuery == null) {
            internalSearchQuery = updated
        }
        onSearchQueryChange?.invoke(updated)
    }
    var isSelectionMode by remember { mutableStateOf(false) }
    val selectedIdsState = remember { mutableStateOf<Set<Long>>(emptySet()) }
    val selectionState = rememberSelectionStateHolder(selectedIdsState)
    // In-memory only (never rememberSaveable) so drafts and open thread never persist across lock/process death.
    var activeThreadKey by remember { mutableStateOf<String?>(null) }
    var activeDraftContact by remember { mutableStateOf<VaultPreRegisteredContact?>(null) }
    var showNewChatSheet by remember { mutableStateOf(false) }
    var showVaultSettingsSheet by rememberSaveable { mutableStateOf(false) }
    var discreetLabelDraft by rememberSaveable(discreetVaultNotificationLabel) {
        mutableStateOf(discreetVaultNotificationLabel)
    }
    var isSavingPrivateContact by remember { mutableStateOf(false) }
    var selectedSimSubId by remember { mutableIntStateOf(defaultSmsSubId) }
    var failureRefreshNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(activeSims, defaultSmsSubId) {
        val isCurrentActive =
            selectedSimSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
                activeSims.any { it.subscriptionId == selectedSimSubId }
        if (!isCurrentActive) {
            selectedSimSubId =
                when {
                    defaultSmsSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
                        activeSims.any { it.subscriptionId == defaultSmsSubId } -> defaultSmsSubId
                    activeSims.isNotEmpty() ->
                        activeSims.firstOrNull { it.isDefaultSms }?.subscriptionId
                            ?: activeSims.first().subscriptionId
                    else -> defaultSmsSubId
                }
        }
    }
    var readerTargetItem by remember { mutableStateOf<MessageMetaRecord?>(null) }
    var readerContent by remember { mutableStateOf<VaultArchivedMessageContent?>(null) }
    var isReaderLoading by remember { mutableStateOf(false) }
    var lightboxPhotos by remember { mutableStateOf<List<VaultAttachmentMetadata>>(emptyList()) }
    var lightboxInitialIndex by remember { mutableIntStateOf(0) }
    var pendingUnvaultTarget by remember { mutableStateOf<PendingPrivateVaultUnvaultTarget?>(null) }

    val latestOnUserInteraction by rememberUpdatedState(onUserInteraction)
    val latestOnLoadReaderContent by rememberUpdatedState(onLoadReaderContent)
    val latestOnLoadThreadReaderContent by rememberUpdatedState(onLoadThreadReaderContent)
    val latestOnObserveThreadSmsEnvelopes by rememberUpdatedState(onObserveThreadSmsEnvelopes)
    val latestOnObserveThreadMmsPdus by rememberUpdatedState(onObserveThreadMmsPdus)
    val latestAttachmentUriLoader by rememberUpdatedState(attachmentUriLoader)
    val latestOnBeginExternalPickerHandoff by rememberUpdatedState(onBeginExternalPickerHandoff)
    val latestOnEndExternalPickerHandoff by rememberUpdatedState(onEndExternalPickerHandoff)
    val latestIsVaultUnlockedNow by rememberUpdatedState(isVaultUnlockedNow)
    val latestOpenExportOutputStream by rememberUpdatedState(openExportOutputStream)
    val latestOnShowTransientMessage by rememberUpdatedState(onShowTransientMessage)
    val latestOnSendVaultReply by rememberUpdatedState(onSendVaultReply)
    val latestOnSendVaultReplyWithSignatureOption by rememberUpdatedState(onSendVaultReplyWithSignatureOption)
    val latestOnLoadThreadSignatureOverride by rememberUpdatedState(onLoadThreadSignatureOverride)
    val latestOnSendVaultMmsReply by rememberUpdatedState(onSendVaultMmsReply)
    val latestOnRetryVaultReply by rememberUpdatedState(onRetryVaultReply)
    val latestIsDefaultSmsApp by rememberUpdatedState(isDefaultSmsApp)
    val latestRetryingMessageIds by rememberUpdatedState(retryingMessageIds)
    val latestReplySendFailedMsg by rememberUpdatedState(replySendFailedMsg)
    val latestReplyUnavailableMsg by rememberUpdatedState(replyUnavailableMsg)
    val latestPickerUnavailableMsg by rememberUpdatedState(pickerUnavailableMsg)

    val onToggleVaultThreadSelection =
        remember(selectedIdsState) {
            { messageIds: List<Long> ->
                latestOnUserInteraction()
                val current = selectedIdsState.value
                val allSelected = messageIds.isNotEmpty() && messageIds.all { it in current }
                selectedIdsState.value =
                    if (allSelected) {
                        current - messageIds.toSet()
                    } else {
                        current + messageIds
                    }
            }
        }
    val onOpenVaultThread =
        remember {
            { thread: PrivateVaultThreadSummary ->
                latestOnUserInteraction()
                activeThreadKey = thread.threadKey
            }
        }
    val onLongClickVaultThread =
        remember(selectedIdsState) {
            { messageIds: List<Long> ->
                latestOnUserInteraction()
                isSelectionMode = true
                selectedIdsState.value = selectedIdsState.value + messageIds
            }
        }

    val isRealUnlocked = isUnlocked && !isDecoyMode
    val isAnyVaultViewOpen = isRealUnlocked || isDecoyMode
    val latestIsRealUnlocked by rememberUpdatedState(isRealUnlocked)
    val latestOnLoadVaultThumbnail by rememberUpdatedState(onLoadVaultThumbnail)

    LaunchedEffect(context) {
        VaultPhotoThumbnailCache.registerMemoryTrimCallbackIfNeeded(context)
    }

    LaunchedEffect(isRealUnlocked, isAnyVaultViewOpen) {
        if (!isRealUnlocked) {
            VaultPhotoThumbnailCache.evictAll()
            if (searchQuery == null) {
                internalSearchQuery = ""
            } else if (searchQuery.isNotEmpty()) {
                onSearchQueryChange?.invoke("")
            }
            isSelectionMode = false
            selectedIdsState.value = emptySet()
            activeThreadKey = null
            activeDraftContact = null
            showNewChatSheet = false
            showVaultSettingsSheet = false
            discreetLabelDraft = discreetVaultNotificationLabel
            isSavingPrivateContact = false
            readerTargetItem = null
            readerContent = null
            isReaderLoading = false
            lightboxPhotos = emptyList()
            lightboxInitialIndex = 0
            pendingUnvaultTarget = null
        }
    }

    LaunchedEffect(vaultMessages) {
        val validIds = vaultMessages.map { it.messageMetaId }.toSet()
        selectedIdsState.value = selectedIdsState.value.intersect(validIds)
        if (readerTargetItem != null && readerTargetItem?.messageMetaId !in validIds) {
            readerTargetItem = null
            readerContent = null
            isReaderLoading = false
            lightboxPhotos = emptyList()
            lightboxInitialIndex = 0
        }
        pendingUnvaultTarget?.let { target ->
            val remainingIds = target.messageIds.filter { it in validIds }
            pendingUnvaultTarget =
                if (remainingIds.isEmpty()) {
                    null
                } else {
                    target.copy(messageIds = remainingIds)
                }
        }
    }

    LaunchedEffect(readerTargetItem?.messageMetaId, isRealUnlocked) {
        val target = readerTargetItem
        if (!isRealUnlocked || target == null) {
            readerContent = null
            isReaderLoading = false
            return@LaunchedEffect
        }
        val loader = latestOnLoadReaderContent
        if (loader == null) {
            readerContent = null
            isReaderLoading = false
        } else {
            isReaderLoading = true
            readerContent = loader(target)
            isReaderLoading = false
        }
    }

    val visibleVaultMessages = if (isRealUnlocked) vaultMessages else emptyList()
    val visiblePreRegisteredContacts = if (isRealUnlocked) preRegisteredContacts else emptyList()
    val allGroupedThreadsState by
        produceState(
            initialValue = GroupedVaultThreadsState(),
            visibleVaultMessages,
        ) {
            if (visibleVaultMessages.isEmpty()) {
                value = GroupedVaultThreadsState(source = visibleVaultMessages, threads = emptyList())
            } else {
                val computed =
                    withContext(Dispatchers.Default) {
                        groupVaultMessagesByThread(visibleVaultMessages)
                    }
                withContext(Dispatchers.Main.immediate) {
                    value = GroupedVaultThreadsState(source = visibleVaultMessages, threads = computed)
                }
            }
        }
    val allGroupedThreads =
        if (visibleVaultMessages.isEmpty()) {
            emptyList()
        } else {
            allGroupedThreadsState.threads
        }
    val isAllThreadsGroupingInFlight =
        visibleVaultMessages.isNotEmpty() && allGroupedThreadsState.source !== visibleVaultMessages
    val activePreRegisteredAddresses =
        remember(visiblePreRegisteredContacts) {
            visiblePreRegisteredContacts.mapTo(HashSet()) { it.normalizedAddress }.apply { remove("") }
        }
    val filteredPreRegisteredContacts =
        remember(visiblePreRegisteredContacts, effectiveSearchQuery) {
            val query = effectiveSearchQuery.trim()
            if (query.isEmpty()) {
                visiblePreRegisteredContacts
            } else {
                visiblePreRegisteredContacts.filter { contact ->
                    contact.displayTitle.contains(query, ignoreCase = true) ||
                        contact.normalizedAddress.contains(query, ignoreCase = true) ||
                        contact.displayAddress.contains(query, ignoreCase = true)
                }
            }
        }
    val activeThread =
        if (isRealUnlocked && activeThreadKey != null) {
            allGroupedThreads.firstOrNull { it.threadKey == activeThreadKey }
                ?: activeDraftContact
                    ?.takeIf { "addr:${it.normalizedAddress}" == activeThreadKey }
                    ?.let { buildPreRegisteredVaultThreadSummary(it) }
        } else {
            null
        }

    LaunchedEffect(activeThreadKey, activeThread, isAllThreadsGroupingInFlight) {
        if (activeThreadKey != null && activeThread == null && !isAllThreadsGroupingInFlight) {
            activeThreadKey = null
            activeDraftContact = null
        }
    }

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
    val filteredMessages =
        when {
            !isRealUnlocked -> emptyList()
            filteredVaultMessages != null -> filteredVaultMessages
            effectiveSearchQuery.isBlank() -> visibleVaultMessages
            else -> fallbackFilteredMessages
        }
    val reuseAllGroupedThreads = filteredMessages === visibleVaultMessages
    val groupedFilteredThreadsState by
        produceState(
            initialValue = GroupedVaultThreadsState(),
            filteredMessages,
            reuseAllGroupedThreads,
        ) {
            if (reuseAllGroupedThreads || filteredMessages.isEmpty()) {
                value = GroupedVaultThreadsState(source = filteredMessages, threads = emptyList())
            } else {
                val computed =
                    withContext(Dispatchers.Default) {
                        groupVaultMessagesByThread(filteredMessages)
                    }
                withContext(Dispatchers.Main.immediate) {
                    value = GroupedVaultThreadsState(source = filteredMessages, threads = computed)
                }
            }
        }
    val groupedFilteredThreads =
        when {
            reuseAllGroupedThreads -> allGroupedThreads
            filteredMessages.isEmpty() -> emptyList()
            else -> groupedFilteredThreadsState.threads
        }
    val canShowSelectAction =
        isRealUnlocked &&
            activeThread == null &&
            !showPinSheet &&
            !showDecoyPinSheet &&
            !isLoading &&
            visibleVaultMessages.isNotEmpty() &&
            !isSelectionMode
    val canShowVaultSettingsAction =
        isRealUnlocked &&
            activeThread == null &&
            !showPinSheet &&
            !showDecoyPinSheet &&
            !isLoading &&
            !isSelectionMode
    val canShowLockNowAction =
        isAnyVaultViewOpen &&
            onLockVaultNow != null &&
            !showPinSheet &&
            !showDecoyPinSheet
    val canShowNewChatAction =
        isRealUnlocked &&
            activeThread == null &&
            !showPinSheet &&
            !showDecoyPinSheet &&
            !isLoading &&
            !isSelectionMode

    LaunchedEffect(canShowVaultSettingsAction) {
        if (!canShowVaultSettingsAction) {
            showVaultSettingsSheet = false
        }
    }

    SearchFilterBackHandler(
        hasActiveQuery = isRealUnlocked && activeThread == null && effectiveSearchQuery.isNotBlank(),
        hasActiveFilters = false,
        onClearQuery = {
            onUserInteraction()
            updateSearchQuery("")
        },
        onClearFilters = {},
    )
    BackHandler(enabled = isSelectionMode && activeThread == null) {
        onUserInteraction()
        isSelectionMode = false
        selectedIdsState.value = emptySet()
    }
    BackHandler(enabled = activeThread != null) {
        onUserInteraction()
        activeThreadKey = null
        activeDraftContact = null
    }

    if (activeThread != null) {
        key(activeThread.threadKey) {
            // In-memory only (never rememberSaveable) and keyed per thread so thread changes,
            // disappearance, back navigation, or vault lock/decoy automatically clear composer
            // state and cancel in-flight attachment inspection.
            val composerDraftState = remember { mutableStateOf("") }
            var pendingAttachments by remember { mutableStateOf<List<DraftMmsAttachment>>(emptyList()) }
            var attachmentErrorMessage by remember { mutableStateOf<String?>(null) }
            var isSendingReply by remember { mutableStateOf(false) }
            var selectionClearNonce by remember { mutableIntStateOf(0) }
            var isSignatureHiddenForSession by remember { mutableStateOf(false) }
            var conversationSignatureOverride by remember {
                mutableStateOf<ConversationSignatureOverride>(ConversationSignatureOverride.Inherit)
            }
            var pendingExportJob by remember {
                mutableStateOf<PendingVaultConversationExport?>(null)
            }
            val attachmentStagingScope = rememberCoroutineScope()
            val latestIsRealUnlocked by rememberUpdatedState(isRealUnlocked)
            LaunchedEffect(isRealUnlocked) {
                if (!isRealUnlocked) {
                    pendingExportJob = null
                    isSignatureHiddenForSession = false
                    conversationSignatureOverride = ConversationSignatureOverride.Inherit
                }
            }
            LaunchedEffect(
                activeThread.threadKey,
                activeThread.threadId,
                activeThread.replyAddress,
                isRealUnlocked,
                onLoadThreadSignatureOverride != null,
            ) {
                conversationSignatureOverride =
                    if (!isRealUnlocked) {
                        ConversationSignatureOverride.Inherit
                    } else {
                        latestOnLoadThreadSignatureOverride?.invoke(activeThread)
                            ?: ConversationSignatureOverride.Inherit
                    }
            }
            val effectiveSelectedSubId =
                if (selectedSimSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
                    activeSims.any { it.subscriptionId == selectedSimSubId }
                ) {
                    selectedSimSubId
                } else {
                    activeSims.firstOrNull { it.isDefaultSms }?.subscriptionId
                        ?: activeSims.firstOrNull()?.subscriptionId
                        ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
                }
            val configuredSignature =
                remember(signatureSettings, effectiveSelectedSubId, conversationSignatureOverride) {
                    SmsSignatureResolver.resolveActiveSignature(
                        isSignatureEnabled = signatureSettings.isEnabled,
                        globalSignature = signatureSettings.globalSignature,
                        perSimSignatures = signatureSettings.perSimSignatures,
                        selectedSubscriptionId = effectiveSelectedSubId,
                        conversationOverride = conversationSignatureOverride,
                        isSignatureHiddenForSession = false,
                    )
                }
            val latestConfiguredSignature by rememberUpdatedState(configuredSignature)
            val latestIsSignatureHiddenForSession by rememberUpdatedState(isSignatureHiddenForSession)
            val exportDocumentLauncher =
                rememberLauncherForActivityResult(
                    contract = CreateVaultExportDocumentContract(),
                ) { uri ->
                    latestOnEndExternalPickerHandoff()
                    val job = pendingExportJob
                    pendingExportJob = null
                    if (job == null) {
                        return@rememberLauncherForActivityResult
                    }
                    if (!latestIsRealUnlocked || !latestIsVaultUnlockedNow()) {
                        latestOnShowTransientMessage?.invoke(exportAbortedLockedMsg)
                        return@rememberLauncherForActivityResult
                    }
                    if (uri == null) {
                        return@rememberLauncherForActivityResult
                    }
                    latestOnUserInteraction()
                    attachmentStagingScope.launch {
                        val outcome =
                            exportVaultSelectionToUri(
                                payload =
                                    VaultSelectionExportPayload(
                                        threadTitle = job.threadTitle,
                                        messages = job.messages,
                                        format = job.format,
                                        youLabel = youSenderLabel,
                                    ),
                                uri = uri,
                                isVaultUnlocked = { latestIsRealUnlocked && latestIsVaultUnlockedNow() },
                                openOutputStream = { targetUri ->
                                    latestOpenExportOutputStream?.invoke(targetUri)
                                        ?: context.contentResolver.openOutputStream(targetUri, "wt")
                                },
                            )
                        when (outcome) {
                            is VaultSelectionExportOutcome.Success -> {
                                selectionClearNonce += 1
                                val res = outcome.result
                                val statusMsg =
                                    if (res.redactedOtpMessageCount > 0) {
                                        resources.getQuantityString(
                                            R.plurals.private_vault_export_success_redacted_status,
                                            res.redactedOtpMessageCount,
                                            res.exportedMessageCount,
                                            res.format.displayName,
                                            res.redactedOtpMessageCount,
                                        )
                                    } else {
                                        resources.getQuantityString(
                                            R.plurals.private_vault_export_success_status,
                                            res.exportedMessageCount,
                                            res.exportedMessageCount,
                                            res.format.displayName,
                                        )
                                    }
                                latestOnShowTransientMessage?.invoke(statusMsg)
                            }
                            VaultSelectionExportOutcome.AbortedVaultLocked -> {
                                latestOnShowTransientMessage?.invoke(exportAbortedLockedMsg)
                            }
                            VaultSelectionExportOutcome.Failed -> {
                                latestOnShowTransientMessage?.invoke(exportFailedMsg)
                            }
                        }
                    }
                }
            val stagePickedUris: (List<Uri>) -> Unit = { uris ->
                if (latestIsRealUnlocked && uris.isNotEmpty()) {
                    attachmentErrorMessage = null
                    attachmentStagingScope.launch {
                        val inspected =
                            withContext(Dispatchers.IO) {
                                uris.map { uri ->
                                    inspectDraftAttachmentWithFallback(uri, latestAttachmentUriLoader)
                                }
                            }
                        if (!latestIsRealUnlocked) {
                            return@launch
                        }
                        var updated = pendingAttachments
                        for (item in inspected) {
                            updated = appendDraftAttachmentIfAbsent(updated, item).attachments
                        }
                        pendingAttachments = updated
                    }
                }
            }
            val visualMediaPickerLauncher =
                rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
                ) { uris ->
                    latestOnEndExternalPickerHandoff()
                    if (!latestIsRealUnlocked) {
                        return@rememberLauncherForActivityResult
                    }
                    latestOnUserInteraction()
                    stagePickedUris(uris)
                }
            val documentPickerLauncher =
                rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument(),
                ) { uri ->
                    latestOnEndExternalPickerHandoff()
                    if (!latestIsRealUnlocked) {
                        return@rememberLauncherForActivityResult
                    }
                    latestOnUserInteraction()
                    if (uri != null) {
                        stagePickedUris(listOf(uri))
                    }
                }
            val hasEnvelopeObserver = onObserveThreadSmsEnvelopes != null
            val hasMmsPduObserver = onObserveThreadMmsPdus != null
            val hasBatchLoader = onLoadThreadReaderContent != null
            val hasSingleLoader = onLoadReaderContent != null
            val smsEnvelopesFlow =
                remember(activeThread.threadKey, activeThread.threadId, activeThread.normalizedAddress, hasEnvelopeObserver) {
                    if (hasEnvelopeObserver) {
                        latestOnObserveThreadSmsEnvelopes?.invoke(activeThread) ?: flowOf(emptyList())
                    } else {
                        flowOf(emptyList())
                    }
                }
            val mmsPdusFlow =
                remember(activeThread.threadKey, activeThread.threadId, activeThread.normalizedAddress, hasMmsPduObserver) {
                    if (hasMmsPduObserver) {
                        latestOnObserveThreadMmsPdus?.invoke(activeThread) ?: flowOf(emptyList())
                    } else {
                        flowOf(emptyList())
                    }
                }
            val smsEnvelopesState by
                smsEnvelopesFlow.collectAsStateWithLifecycle<List<ArchivedSmsEnvelopeEntity>?>(
                    initialValue = if (hasEnvelopeObserver) null else emptyList(),
                )
            val mmsPdusState by
                mmsPdusFlow.collectAsStateWithLifecycle<List<ArchivedMmsPduEntity>>(
                    initialValue = emptyList(),
                )
            val hasObservedEnvelopes = smsEnvelopesState != null
            val smsEnvelopes = smsEnvelopesState.orEmpty()
            val envelopesByMetaId =
                remember(smsEnvelopes) {
                    smsEnvelopes.associateBy { it.messageMetaId }
                }
            val mmsPdusByMetaId =
                remember(mmsPdusState) {
                    mmsPdusState.associateBy { it.messageMetaId }
                }
            val mmsBudget by
                produceState<MmsDraftBudgetState?>(
                    initialValue = null,
                    pendingAttachments,
                    composerDraftState,
                    selectedSimSubId,
                    carrierConfigResolver,
                    attachmentUriLoader,
                    attachmentPreparer,
                    configuredSignature,
                    isSignatureHiddenForSession,
                    simpleCharactersEnabled,
                ) {
                    if (pendingAttachments.isEmpty()) {
                        value = null
                    } else {
                        snapshotFlow { composerDraftState.value }.collectLatest { currentDraft ->
                            val effectiveDraft =
                                computeVaultEffectiveDraft(
                                    draftText = currentDraft,
                                    activeSignature = configuredSignature,
                                    isSignatureHiddenForSession = isSignatureHiddenForSession,
                                    simpleCharactersEnabled = simpleCharactersEnabled,
                                    isMms = true,
                                )
                            value =
                                withContext(Dispatchers.IO) {
                                    estimateDraftMmsBudget(
                                        attachments = pendingAttachments,
                                        textBody = effectiveDraft,
                                        subscriptionId = selectedSimSubId,
                                        carrierConfigResolver = carrierConfigResolver,
                                        attachmentUriLoader = attachmentUriLoader,
                                        attachmentPreparer = attachmentPreparer,
                                    )
                                }
                        }
                    }
                }
            val messagesNeedingHydration =
                remember(activeThread.messages, hasBatchLoader, hasEnvelopeObserver) {
                    if (hasBatchLoader && hasEnvelopeObserver) {
                        activeThread.messages.filter { it.protocol == MessageProtocol.MMS }
                    } else {
                        activeThread.messages
                    }
                }
            val hydrationMessageIds =
                remember(messagesNeedingHydration) {
                    messagesNeedingHydration.map { it.messageMetaId }
                }
            var loadedContentById by
                remember(activeThread.threadKey, hasBatchLoader, hasSingleLoader, hasEnvelopeObserver, isRealUnlocked) {
                    mutableStateOf<Map<Long, VaultArchivedMessageContent>>(emptyMap())
                }
            var attemptedContentIds by
                remember(activeThread.threadKey, hasBatchLoader, hasSingleLoader, hasEnvelopeObserver, isRealUnlocked) {
                    mutableStateOf<Set<Long>>(emptySet())
                }
            var hasCompletedInitialContentHydration by
                remember(activeThread.threadKey, hasBatchLoader, hasSingleLoader, hasEnvelopeObserver, isRealUnlocked) {
                    mutableStateOf((!hasBatchLoader && !hasSingleLoader) || !isRealUnlocked || hydrationMessageIds.isEmpty())
                }
            LaunchedEffect(
                activeThread.threadKey,
                hydrationMessageIds,
                hasBatchLoader,
                hasSingleLoader,
                hasEnvelopeObserver,
                isRealUnlocked,
            ) {
                if (!isRealUnlocked || (!hasBatchLoader && !hasSingleLoader)) {
                    loadedContentById = emptyMap()
                    attemptedContentIds = emptySet()
                    hasCompletedInitialContentHydration = true
                    return@LaunchedEffect
                }
                val activeIds = hydrationMessageIds.toHashSet()
                val prunedLoaded = loadedContentById.filterKeys { it in activeIds }
                val prunedAttempted = attemptedContentIds.filterTo(HashSet()) { it in activeIds }
                val pendingMessages = messagesNeedingHydration.filter { it.messageMetaId !in prunedAttempted }
                if (pendingMessages.isEmpty()) {
                    if (prunedLoaded.size != loadedContentById.size) {
                        loadedContentById = prunedLoaded
                    }
                    if (prunedAttempted.size != attemptedContentIds.size) {
                        attemptedContentIds = prunedAttempted
                    }
                    hasCompletedInitialContentHydration = true
                    return@LaunchedEffect
                }
                val resolved = LinkedHashMap(prunedLoaded)
                val updatedAttempted = HashSet(prunedAttempted)
                if (hasBatchLoader) {
                    val batchContent =
                        runVaultGuarded {
                            latestOnLoadThreadReaderContent?.invoke(pendingMessages).orEmpty()
                        }.getOrNull()
                    if (batchContent != null) {
                        resolved.putAll(batchContent)
                    }
                    for (msg in pendingMessages) {
                        updatedAttempted.add(msg.messageMetaId)
                    }
                } else {
                    val singleLoader = latestOnLoadReaderContent
                    for (msg in pendingMessages) {
                        val content = singleLoader?.let { loader -> runVaultGuarded { loader(msg) }.getOrNull() }
                        if (content != null) {
                            resolved[msg.messageMetaId] = content
                        }
                        updatedAttempted.add(msg.messageMetaId)
                    }
                }
                loadedContentById = resolved
                attemptedContentIds = updatedAttempted
                hasCompletedInitialContentHydration = true
            }
            val loadedFailureDetailsById by
                produceState<Map<Long, SmsSendFailureDetails>>(
                    initialValue = emptyMap(),
                    activeThread.messages,
                    smsEnvelopes,
                    onLoadSendFailureDetails,
                    isRealUnlocked,
                    failureRefreshNonce,
                ) {
                    val loader = onLoadSendFailureDetails
                    if (!isRealUnlocked || loader == null) {
                        value = emptyMap()
                    } else {
                        val resolved = LinkedHashMap<Long, SmsSendFailureDetails>()
                        for (msg in activeThread.messages) {
                            val envelope = envelopesByMetaId[msg.messageMetaId]
                            if (envelope?.toVaultSendStatus() == VaultMessageSendStatus.FAILED) {
                                val details = runVaultGuarded { loader(msg.messageMetaId) }.getOrNull()
                                if (details != null) {
                                    resolved[msg.messageMetaId] = details
                                }
                            }
                        }
                        value = resolved
                    }
                }
            val loadedMmsFailureById by
                produceState<Map<Long, MmsUiErrorState>>(
                    initialValue = emptyMap(),
                    activeThread.messages,
                    mmsPdusState,
                    onLoadMmsSendFailureDetails,
                    isRealUnlocked,
                    failureRefreshNonce,
                ) {
                    val loader = onLoadMmsSendFailureDetails
                    if (!isRealUnlocked || loader == null) {
                        value = emptyMap()
                    } else {
                        val resolved = LinkedHashMap<Long, MmsUiErrorState>()
                        for (msg in activeThread.messages) {
                            val mmsPdu = mmsPdusByMetaId[msg.messageMetaId]
                            if (mmsPdu?.toVaultSendStatus() == VaultMessageSendStatus.FAILED) {
                                val details = runVaultGuarded { loader(msg.messageMetaId) }.getOrNull()
                                if (details != null) {
                                    resolved[msg.messageMetaId] = details
                                }
                            }
                        }
                        value = resolved
                    }
                }
            val isConversationLoading = !hasObservedEnvelopes || !hasCompletedInitialContentHydration
            val conversationItems =
                remember(
                    activeThread.messages,
                    envelopesByMetaId,
                    mmsPdusByMetaId,
                    loadedContentById,
                    loadedFailureDetailsById,
                    loadedMmsFailureById,
                ) {
                    activeThread.messages.map { meta ->
                        val envelope = envelopesByMetaId[meta.messageMetaId]
                        val mmsPdu = mmsPdusByMetaId[meta.messageMetaId]
                        val hydrated = loadedContentById[meta.messageMetaId]
                        val sendStatus =
                            envelope?.toVaultSendStatus()
                                ?: mmsPdu?.toVaultSendStatus()
                                ?: if (meta.isOutbound == true) {
                                    VaultMessageSendStatus.SENT
                                } else {
                                    VaultMessageSendStatus.INBOUND
                                }
                        val isOutbound =
                            when {
                                envelope != null -> envelope.smsType != android.provider.Telephony.Sms.MESSAGE_TYPE_INBOX
                                mmsPdu != null -> mmsPdu.msgBox != android.provider.Telephony.Mms.MESSAGE_BOX_INBOX
                                else -> meta.isOutbound == true
                            }
                        val failureDetails =
                            if (sendStatus == VaultMessageSendStatus.FAILED && envelope != null) {
                                loadedFailureDetailsById[meta.messageMetaId]
                                    ?: SmsSendFailureMapper.fromPersistedErrorCode(envelope.errorCode)
                            } else {
                                null
                            }
                        val mmsFailureState =
                            if (sendStatus == VaultMessageSendStatus.FAILED && mmsPdu != null) {
                                loadedMmsFailureById[meta.messageMetaId]
                                    ?: mmsPdu.responseStatus
                                        ?.takeIf { it > 0 }
                                        ?.let { MmsResponseStatus.fromWireOctet(it) }
                                        ?.takeIf { !it.isSuccess }
                                        ?.let { MmsErrorMapper.mapSendConfFailure(it) }
                                    ?: MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_UNSPECIFIED)
                            } else {
                                null
                            }
                        PrivateVaultConversationItem(
                            meta = meta,
                            bodyText = envelope?.body ?: hydrated?.bodyText ?: meta.previewSummary,
                            subject = hydrated?.subject ?: envelope?.subject?.takeIf { it.isNotBlank() },
                            attachments = hydrated?.attachments.orEmpty(),
                            isOutbound = isOutbound,
                            sendStatus = sendStatus,
                            timestampMillis = envelope?.dateMillis ?: hydrated?.timestampMillis ?: meta.timestampMillis,
                            subscriptionId =
                                envelope?.subId?.takeIf {
                                    it >= 0
                                } ?: mmsPdu?.subId?.takeIf { it >= 0 } ?: meta.subscriptionId,
                            simSlot = meta.simSlot,
                            failureDetails = failureDetails,
                            mmsFailureState = mmsFailureState,
                        )
                    }
                }
            val displayedConversationItems =
                if (isConversationLoading) {
                    emptyList()
                } else {
                    conversationItems
                }

            val latestActiveThread by rememberUpdatedState(activeThread)
            val latestMmsBudget by rememberUpdatedState(mmsBudget)

            fun reportVaultSendFailure(
                details: SmsSendFailureDetails?,
                fallbackReason: String?,
                mmsFailureState: MmsUiErrorState? = null,
            ) {
                failureRefreshNonce += 1
                val failureMessage =
                    resolveVaultSmsFailureMessage(
                        context = context,
                        details = details,
                        fallbackReason = fallbackReason,
                        defaultMessage = latestReplySendFailedMsg,
                        mmsFailureState = mmsFailureState,
                    )
                latestOnShowTransientMessage?.invoke(failureMessage)
            }

            suspend fun executeVaultOutboundSend(
                onSent: () -> Unit = {},
                onFailedWithUris: (OutboundSmsResult.Failed) -> Unit = {},
                sendAction: suspend () -> OutboundSmsResult?,
            ) {
                try {
                    when (val result = sendAction()) {
                        is OutboundSmsResult.Sent -> onSent()
                        is OutboundSmsResult.Failed -> {
                            if (result.failedUris.isNotEmpty()) {
                                onFailedWithUris(result)
                            }
                            reportVaultSendFailure(
                                details = result.failureDetails,
                                fallbackReason = result.reason,
                                mmsFailureState = result.mmsFailureState,
                            )
                        }
                        null -> Unit
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (
                    @Suppress("TooGenericExceptionCaught") error: Throwable,
                ) {
                    reportVaultSendFailure(
                        details = SmsSendFailureMapper.fromDispatchException(error),
                        fallbackReason = null,
                    )
                }
            }

            val onComposerDraftChange =
                remember(composerDraftState) {
                    { updated: String -> composerDraftState.value = updated }
                }
            val onComposerSelectSim =
                remember {
                    { subId: Int -> selectedSimSubId = subId }
                }
            val onDismissComposerAttachmentError =
                remember {
                    { attachmentErrorMessage = null }
                }
            val hasMmsReplySender = onSendVaultMmsReply != null
            val onAttachVisualMediaClick: (() -> Unit)? =
                remember(hasMmsReplySender, visualMediaPickerLauncher) {
                    if (hasMmsReplySender) {
                        {
                            attachmentErrorMessage = null
                            latestOnBeginExternalPickerHandoff()
                            runCatching {
                                visualMediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                                )
                            }.onFailure {
                                latestOnEndExternalPickerHandoff()
                                latestOnShowTransientMessage?.invoke(latestPickerUnavailableMsg)
                            }
                            Unit
                        }
                    } else {
                        null
                    }
                }
            val onAttachDocumentClick: (() -> Unit)? =
                remember(hasMmsReplySender, documentPickerLauncher) {
                    if (hasMmsReplySender) {
                        {
                            attachmentErrorMessage = null
                            latestOnBeginExternalPickerHandoff()
                            runCatching {
                                documentPickerLauncher.launch(
                                    arrayOf("audio/*", "text/x-vcard", "text/vcard", "application/pdf"),
                                )
                            }.onFailure {
                                latestOnEndExternalPickerHandoff()
                                latestOnShowTransientMessage?.invoke(latestPickerUnavailableMsg)
                            }
                            Unit
                        }
                    } else {
                        null
                    }
                }
            val onRemoveComposerAttachment =
                remember {
                    { uriString: String ->
                        attachmentErrorMessage = null
                        pendingAttachments = removeDraftAttachmentByUri(pendingAttachments, uriString).attachments
                    }
                }
            val onSendConversationReply =
                remember(composerDraftState, scope) {
                    {
                        val currentThread = latestActiveThread
                        val trimmed = composerDraftState.value.trim()
                        val stagedAttachments = pendingAttachments
                        val hasContent = trimmed.isNotEmpty() || stagedAttachments.isNotEmpty()
                        val canDispatch =
                            latestIsDefaultSmsApp &&
                                latestIsRealUnlocked &&
                                !isSendingReply &&
                                !currentThread.replyAddress.isNullOrBlank() &&
                                latestMmsBudget?.isOverBudget != true
                        if (hasContent && canDispatch) {
                            if (stagedAttachments.isNotEmpty()) {
                                val mmsSender = latestOnSendVaultMmsReply
                                if (mmsSender == null) {
                                    latestOnShowTransientMessage?.invoke(latestReplyUnavailableMsg)
                                } else {
                                    isSendingReply = true
                                    attachmentErrorMessage = null
                                    val chosenSubId = selectedSimSubId
                                    scope.launch {
                                        try {
                                            executeVaultOutboundSend(
                                                onSent = {
                                                    composerDraftState.value = ""
                                                    pendingAttachments = emptyList()
                                                    attachmentErrorMessage = null
                                                },
                                                onFailedWithUris = { failed ->
                                                    if (failed.mmsFailureState?.canRetry != false) {
                                                        composerDraftState.value = ""
                                                        pendingAttachments = emptyList()
                                                    }
                                                },
                                            ) {
                                                when (
                                                    val loadResult =
                                                        withContext(Dispatchers.IO) {
                                                            loadDraftMmsAttachmentsStrict(
                                                                stagedAttachments,
                                                                latestAttachmentUriLoader,
                                                            )
                                                        }
                                                ) {
                                                    is StrictMmsAttachmentBatchResult.Failed -> {
                                                        attachmentErrorMessage = loadResult.formatErrorMessage()
                                                        null
                                                    }
                                                    is StrictMmsAttachmentBatchResult.Loaded -> {
                                                        mmsSender(
                                                            currentThread,
                                                            trimmed.ifEmpty { null },
                                                            loadResult.inputs,
                                                            chosenSubId,
                                                        )
                                                    }
                                                }
                                            }
                                        } finally {
                                            isSendingReply = false
                                        }
                                    }
                                }
                            } else {
                                val signatureAwareSender = latestOnSendVaultReplyWithSignatureOption
                                val sender = latestOnSendVaultReply
                                if (signatureAwareSender == null && sender == null) {
                                    latestOnShowTransientMessage?.invoke(latestReplyUnavailableMsg)
                                } else {
                                    isSendingReply = true
                                    val chosenSubId = selectedSimSubId
                                    val includeSignature = !latestIsSignatureHiddenForSession
                                    val fallbackPayload =
                                        if (includeSignature) {
                                            SmsSignatureResolver.applySignatureToBody(
                                                body = trimmed,
                                                activeSignature = latestConfiguredSignature,
                                            )
                                        } else {
                                            trimmed
                                        }
                                    scope.launch {
                                        try {
                                            executeVaultOutboundSend(
                                                onSent = { composerDraftState.value = "" },
                                                onFailedWithUris = { failed ->
                                                    if (failed.mmsFailureState?.canRetry != false) {
                                                        composerDraftState.value = ""
                                                    }
                                                },
                                            ) {
                                                if (signatureAwareSender != null) {
                                                    signatureAwareSender(
                                                        currentThread,
                                                        trimmed,
                                                        chosenSubId,
                                                        includeSignature,
                                                    )
                                                } else {
                                                    sender!!.invoke(currentThread, fallbackPayload, chosenSubId)
                                                }
                                            }
                                        } finally {
                                            isSendingReply = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            val onRetryConversationFailedMessage =
                remember(scope) {
                    { messageMetaId: Long ->
                        if (messageMetaId !in latestRetryingMessageIds && latestIsDefaultSmsApp && latestIsRealUnlocked) {
                            val retrier = latestOnRetryVaultReply
                            if (retrier == null) {
                                latestOnShowTransientMessage?.invoke(latestReplyUnavailableMsg)
                            } else {
                                val chosenSubId =
                                    selectedSimSubId.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID && it >= 0 }
                                scope.launch {
                                    executeVaultOutboundSend {
                                        retrier(messageMetaId, chosenSubId)
                                    }
                                }
                            }
                        }
                    }
                }
            val onOpenConversationMessageDetails =
                remember {
                    { meta: MessageMetaRecord ->
                        latestOnUserInteraction()
                        readerTargetItem = meta
                    }
                }
            val onNavigateBackFromConversation =
                remember {
                    {
                        activeThreadKey = null
                        activeDraftContact = null
                    }
                }
            val onConversationUserInteraction =
                remember {
                    { latestOnUserInteraction() }
                }
            val hasVaultImageDecoder = onDecodeVaultImage != null
            val hasVaultThumbnailLoader = onLoadVaultThumbnail != null
            val onOpenConversationPhotoPreview =
                remember(hasVaultImageDecoder) {
                    if (hasVaultImageDecoder) {
                        { photos: List<VaultAttachmentMetadata>, initialIndex: Int ->
                            latestOnUserInteraction()
                            lightboxPhotos = photos
                            lightboxInitialIndex = initialIndex
                        }
                    } else {
                        null
                    }
                }
            val onLoadConversationVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)? =
                remember(hasVaultThumbnailLoader) {
                    if (hasVaultThumbnailLoader) {
                        { metadata, maxDimensionPx ->
                            if (!latestIsRealUnlocked) {
                                null
                            } else {
                                latestOnLoadVaultThumbnail?.invoke(metadata, maxDimensionPx)
                            }
                        }
                    } else {
                        null
                    }
                }

            val latestOnDecodeVaultImage by rememberUpdatedState(onDecodeVaultImage)
            val onDecodeConversationVaultImage: (suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?)? =
                remember(hasVaultImageDecoder) {
                    if (hasVaultImageDecoder) {
                        { metadata, maxDimensionPx ->
                            if (!latestIsRealUnlocked) {
                                null
                            } else {
                                latestOnDecodeVaultImage?.invoke(metadata, maxDimensionPx)
                            }
                        }
                    } else {
                        null
                    }
                }

            PrivateVaultConversationScreen(
                thread = activeThread,
                messages = displayedConversationItems,
                isLoading = isConversationLoading,
                draftTextState = composerDraftState,
                onDraftChange = onComposerDraftChange,
                isDefaultSmsApp = isDefaultSmsApp,
                activeSims = activeSims,
                selectedSubId = selectedSimSubId,
                onSelectSim = onComposerSelectSim,
                isSending = isSendingReply,
                retryingMessageIds = retryingMessageIds,
                enterKeySendsMessage = enterKeySendsMessage,
                simpleCharactersEnabled = simpleCharactersEnabled,
                activeSignature = configuredSignature,
                isSignatureHiddenForSession = isSignatureHiddenForSession,
                onToggleSignatureHiddenForSession = { hidden -> isSignatureHiddenForSession = hidden },
                pendingAttachments = pendingAttachments,
                mmsBudget = mmsBudget,
                attachmentErrorMessage = attachmentErrorMessage,
                onDismissAttachmentError = onDismissComposerAttachmentError,
                onAttachVisualMediaClick = onAttachVisualMediaClick,
                onAttachDocumentClick = onAttachDocumentClick,
                onRemoveAttachment = onRemoveComposerAttachment,
                onSendReply = onSendConversationReply,
                onRetryFailedMessage = onRetryConversationFailedMessage,
                onDeleteFailedMessage = onMoveVaultMessageToTrash,
                onOpenMessageDetails = onOpenConversationMessageDetails,
                onNavigateBack = onNavigateBackFromConversation,
                onLockVaultNow = onLockVaultNow,
                onUserInteraction = onConversationUserInteraction,
                onOpenPhotoPreview = onOpenConversationPhotoPreview,
                onLoadVaultThumbnail = onLoadConversationVaultThumbnail,
                onDecodeVaultImage = onDecodeConversationVaultImage,
                snackbarHostState = snackbarHostState,
                isVaultUnlocked = isRealUnlocked,
                selectionClearNonce = selectionClearNonce,
                onMoveSelectedMessagesToTrash = { ids ->
                    if (ids.size == 1) {
                        onMoveVaultMessageToTrash(ids.first())
                    } else if (ids.isNotEmpty()) {
                        onMoveVaultMessagesToTrash(ids)
                    }
                },
                onUnvaultSelectedMessages = { ids ->
                    if (ids.isNotEmpty()) {
                        onUserInteraction()
                        pendingUnvaultTarget =
                            PendingPrivateVaultUnvaultTarget(
                                messageIds = ids,
                                displayTitle = latestActiveThread.displayTitle,
                                useSingleCallback = ids.size == 1,
                                onConfirmed = { selectionClearNonce += 1 },
                            )
                    }
                },
                onExportSelectedMessages = { selectedMessages, format ->
                    if (selectedMessages.isNotEmpty() && latestIsRealUnlocked && latestIsVaultUnlockedNow()) {
                        val currentTitle = latestActiveThread.displayTitle
                        pendingExportJob =
                            PendingVaultConversationExport(
                                threadTitle = currentTitle,
                                messages = selectedMessages,
                                format = format,
                            )
                        val fileName =
                            buildSanitizedVaultExportFilename(
                                threadTitle = currentTitle,
                                format = format,
                            )
                        latestOnBeginExternalPickerHandoff()
                        runCatching {
                            exportDocumentLauncher.launch(
                                VaultCreateExportDocumentRequest(
                                    format = format,
                                    fileName = fileName,
                                ),
                            )
                        }.onFailure {
                            latestOnEndExternalPickerHandoff()
                            pendingExportJob = null
                            latestOnShowTransientMessage?.invoke(latestPickerUnavailableMsg)
                        }
                    }
                },
                modifier = modifier,
            )
        }
    } else {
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
            floatingActionButton = {
                if (canShowNewChatAction) {
                    PrivateSmsExtendedFloatingActionButton(
                        onClick = {
                            onUserInteraction()
                            showNewChatSheet = true
                        },
                        icon = {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = null,
                            )
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.private_vault_new_chat_cta),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("private_vault_new_chat_fab"),
                    )
                }
            },
            topBar = {
                VaultTopBar(
                    title = stringResource(R.string.private_vault_title),
                    onNavigateBack = onNavigateBack,
                    trailingAction =
                        if (canShowSelectAction || canShowVaultSettingsAction || canShowLockNowAction) {
                            {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (canShowSelectAction) {
                                        TextButton(
                                            onClick = {
                                                onUserInteraction()
                                                showVaultSettingsSheet = false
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
                                    if (canShowVaultSettingsAction) {
                                        IconButton(
                                            onClick = {
                                                onUserInteraction()
                                                showVaultSettingsSheet = true
                                            },
                                            modifier =
                                                Modifier
                                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("private_vault_settings_btn"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Settings,
                                                contentDescription =
                                                    stringResource(R.string.private_vault_settings_cd),
                                                tint = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                    if (canShowLockNowAction) {
                                        IconButton(
                                            onClick = {
                                                showVaultSettingsSheet = false
                                                onLockVaultNow()
                                            },
                                            modifier =
                                                Modifier
                                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                    .testTag("private_vault_lock_now_btn"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Lock,
                                                contentDescription =
                                                    stringResource(R.string.private_vault_lock_now_cd),
                                                tint = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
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
                        item(
                            key = "unlocked_pin_setup_header",
                            contentType = VaultAndBinListContentType.PIN_SETUP_HEADER,
                        ) {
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
                    if (visibleVaultMessages.isNotEmpty() ||
                        visiblePreRegisteredContacts.isNotEmpty() ||
                        effectiveSearchQuery.isNotEmpty()
                    ) {
                        item(
                            key = "private_vault_search_bar",
                            contentType = VaultAndBinListContentType.SEARCH_BAR,
                        ) {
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
                        item(
                            key = "private_vault_selection_bar",
                            contentType = VaultAndBinListContentType.SELECTION_BAR,
                        ) {
                            PrivateVaultSelectionBar(
                                selectedCount = selectedIdsState.value.size,
                                onSelectAll = {
                                    onUserInteraction()
                                    selectedIdsState.value = filteredMessages.map { it.messageMetaId }.toSet()
                                },
                                onClearSelection = {
                                    onUserInteraction()
                                    selectedIdsState.value = emptySet()
                                    isSelectionMode = false
                                },
                                onUnvaultSelected = {
                                    val ids = selectedIdsState.value.toList()
                                    if (ids.isNotEmpty()) {
                                        onUserInteraction()
                                        val selectedIdSet = ids.toSet()
                                        val matchingThreads =
                                            allGroupedThreads.filter { thread ->
                                                thread.messageIds.any { it in selectedIdSet }
                                            }
                                        pendingUnvaultTarget =
                                            PendingPrivateVaultUnvaultTarget(
                                                messageIds = ids,
                                                displayTitle = matchingThreads.singleOrNull()?.displayTitle,
                                                useSingleCallback = false,
                                                clearSelectionOnConfirm = true,
                                            )
                                    }
                                },
                                onMoveSelectedToTrash = {
                                    val ids = selectedIdsState.value.toList()
                                    if (ids.isNotEmpty()) {
                                        onUserInteraction()
                                        onMoveVaultMessagesToTrash(ids)
                                        selectedIdsState.value = emptySet()
                                        isSelectionMode = false
                                    }
                                },
                            )
                        }
                    }
                    if (visibleVaultMessages.isEmpty() && visiblePreRegisteredContacts.isEmpty()) {
                        item(
                            key = "vault_empty_state",
                            contentType = VaultAndBinListContentType.EMPTY_STATE,
                        ) {
                            AccessibleSearchEmptyStateCard(
                                title = stringResource(R.string.vault_detail_empty_title),
                                message = stringResource(R.string.vault_detail_empty_body),
                                modifier = Modifier.testTag("private_vault_empty_state"),
                            )
                        }
                    } else if (filteredMessages.isEmpty() && filteredPreRegisteredContacts.isEmpty()) {
                        item(
                            key = "private_vault_no_results",
                            contentType = VaultAndBinListContentType.NO_RESULTS_STATE,
                        ) {
                            PrivateVaultNoResultsCard(
                                onClearSearch = {
                                    onUserInteraction()
                                    updateSearchQuery("")
                                },
                            )
                        }
                    }
                    if (isRealUnlocked && !isSelectionMode && filteredPreRegisteredContacts.isNotEmpty()) {
                        item(
                            key = "private_vault_contacts_header",
                            contentType = VaultAndBinListContentType.SECTION_HEADER,
                        ) {
                            SectionHeader(
                                title = stringResource(R.string.private_vault_contacts_section_title),
                                modifier = Modifier.testTag("private_vault_contacts_section_header"),
                            )
                        }
                        items(
                            items = filteredPreRegisteredContacts,
                            key = { "pre_contact:${it.normalizedAddress}" },
                            contentType = { VaultAndBinListContentType.PRIVATE_CONTACT_ROW },
                        ) { contact ->
                            PrivateVaultPreRegisteredContactRow(
                                contact = contact,
                                onOpenChat = {
                                    onUserInteraction()
                                    val existing =
                                        allGroupedThreads.firstOrNull {
                                            it.normalizedAddress == contact.normalizedAddress
                                        }
                                    if (existing != null) {
                                        activeDraftContact = null
                                        activeThreadKey = existing.threadKey
                                    } else {
                                        activeDraftContact = contact
                                        activeThreadKey = "addr:${contact.normalizedAddress}"
                                    }
                                },
                                onRemoveRule =
                                    onRemovePrivateContact?.let { remove ->
                                        {
                                            onUserInteraction()
                                            remove(contact.normalizedAddress)
                                        }
                                    },
                            )
                        }
                    }
                    items(
                        items = groupedFilteredThreads,
                        key = { it.threadKey },
                        contentType = { VaultAndBinListContentType.VAULT_MESSAGE_ROW },
                    ) { thread ->
                        PrivateVaultThreadRowSelectionSlot(
                            thread = thread,
                            isSelectionMode = isSelectionMode,
                            selectionState = selectionState,
                            hasActivePreRegisteredRule =
                                isRealUnlocked && thread.normalizedAddress in activePreRegisteredAddresses,
                            onToggleSelect = onToggleVaultThreadSelection,
                            onOpenThread = onOpenVaultThread,
                            onLongClick = onLongClickVaultThread,
                            onUnvaultThreadToInbox = { ids ->
                                if (ids.isNotEmpty()) {
                                    onUserInteraction()
                                    pendingUnvaultTarget =
                                        PendingPrivateVaultUnvaultTarget(
                                            messageIds = ids,
                                            displayTitle = thread.displayTitle,
                                            useSingleCallback = ids.size == 1,
                                        )
                                }
                            },
                            onMoveThreadToTrash = { ids ->
                                if (ids.size == 1) {
                                    onMoveVaultMessageToTrash(ids.first())
                                } else if (ids.isNotEmpty()) {
                                    onMoveVaultMessagesToTrash(ids)
                                }
                            },
                        )
                    }
                    if (isRealUnlocked && !isSelectionMode && canShowNewChatAction) {
                        item(key = "vault_fab_bottom_spacer") {
                            Spacer(modifier = Modifier.height(72.dp))
                        }
                    }
                }
            }
        }
    }

    if (canShowVaultSettingsAction && showVaultSettingsSheet) {
        MySmsModalBottomSheet(
            onDismissRequest = {
                onUserInteraction()
                showVaultSettingsSheet = false
                discreetLabelDraft = discreetVaultNotificationLabel
            },
            testTag = "private_vault_settings_sheet",
            includeImeInsets = true,
            securePolicy = SecureFlagPolicy.SecureOn,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SectionHeader(
                    title = stringResource(R.string.private_vault_settings_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                VaultStealthAndDecoyControlsCard(
                    hideVaultEntryPoints = hideVaultEntryPoints,
                    isPinConfigured = isPinConfigured && !hasPinStorageReadError,
                    isDecoyPinConfigured = isDecoyPinConfigured,
                    onToggleHideVaultEntryPoints = onToggleHideVaultEntryPoints,
                    onConfigureDecoyPinClick = {
                        showVaultSettingsSheet = false
                        onOpenDecoyPinSheet()
                    },
                    onRemoveDecoyPinClick = onRemoveDecoyPin,
                    selectedLauncherIconPreset = selectedLauncherIconPreset,
                    onOpenAppIconDisguiseClick = {
                        showVaultSettingsSheet = false
                        onOpenAppIconDisguiseClick()
                    },
                    appName = appName,
                )
                DiscreetVaultNotificationsCard(
                    enabled = discreetVaultNotificationsEnabled,
                    savedCustomLabel = discreetVaultNotificationLabel,
                    onToggleEnabled = onToggleDiscreetVaultNotifications,
                    onSaveCustomLabel = onSaveDiscreetVaultNotificationLabel,
                    onUserInteraction = onUserInteraction,
                    draftLabel = discreetLabelDraft,
                    onDraftLabelChange = { discreetLabelDraft = it },
                )
            }
        }
    }

    if (isRealUnlocked && showNewChatSheet) {
        PrivateVaultNewChatSheetHost(
            contactsResolver = contactsResolver,
            isBusy = isSavingPrivateContact,
            contactSavedStatusMsg = contactSavedStatusMsg,
            contactSaveFailedMsg = contactSaveFailedMsg,
            onRegisterPrivateContact = onRegisterPrivateContact,
            onSetBusy = { isSavingPrivateContact = it },
            onDismiss = { showNewChatSheet = false },
            onOpenComposerForContact = { saved ->
                val existing =
                    allGroupedThreads.firstOrNull { it.normalizedAddress == saved.normalizedAddress }
                if (existing != null) {
                    activeDraftContact = null
                    activeThreadKey = existing.threadKey
                } else {
                    activeDraftContact = saved
                    activeThreadKey = "addr:${saved.normalizedAddress}"
                }
            },
            onBeginExternalPickerHandoff = onBeginExternalPickerHandoff,
            onEndExternalPickerHandoff = onEndExternalPickerHandoff,
            onShowTransientMessage = onShowTransientMessage,
            onUserInteraction = onUserInteraction,
        )
    }

    val openReaderItem = readerTargetItem
    if (isRealUnlocked && openReaderItem != null) {
        PrivateVaultMessageReaderSheet(
            item = openReaderItem,
            content = readerContent,
            isLoading = isReaderLoading,
            onDismiss = {
                onUserInteraction()
                readerTargetItem = null
                readerContent = null
                lightboxPhotos = emptyList()
                lightboxInitialIndex = 0
            },
            onUnvault = {
                onUserInteraction()
                pendingUnvaultTarget =
                    PendingPrivateVaultUnvaultTarget(
                        messageIds = listOf(openReaderItem.messageMetaId),
                        displayTitle = openReaderItem.displayTitle,
                        useSingleCallback = true,
                        dismissReaderOnConfirm = true,
                    )
            },
            onMoveToTrash = {
                onUserInteraction()
                onMoveVaultMessageToTrash(openReaderItem.messageMetaId)
                readerTargetItem = null
                readerContent = null
                lightboxPhotos = emptyList()
                lightboxInitialIndex = 0
            },
            onUserInteraction = onUserInteraction,
            onOpenPhotoPreview =
                if (onDecodeVaultImage != null) {
                    { photos, initialIndex ->
                        onUserInteraction()
                        lightboxPhotos = photos
                        lightboxInitialIndex = initialIndex
                    }
                } else {
                    null
                },
            onLoadVaultThumbnail =
                if (onLoadVaultThumbnail != null) {
                    { metadata, maxDimensionPx ->
                        if (!latestIsRealUnlocked) {
                            null
                        } else {
                            latestOnLoadVaultThumbnail?.invoke(metadata, maxDimensionPx)
                        }
                    }
                } else {
                    null
                },
        )
    }

    if (isRealUnlocked && lightboxPhotos.isNotEmpty() && onDecodeVaultImage != null) {
        PrivateVaultPhotoLightboxDialog(
            photos = lightboxPhotos,
            initialIndex = lightboxInitialIndex,
            onDecodeVaultImage = onDecodeVaultImage,
            onUserInteraction = onUserInteraction,
            onDismiss = {
                lightboxPhotos = emptyList()
                lightboxInitialIndex = 0
            },
        )
    }

    if (isRealUnlocked) {
        pendingUnvaultTarget?.let { target ->
            PrivateVaultCleartextUnvaultConfirmDialog(
                threadTitle = target.displayTitle,
                messageCount = target.messageIds.size,
                onConfirm = {
                    pendingUnvaultTarget = null
                    onUserInteraction()
                    if (target.useSingleCallback && target.messageIds.size == 1) {
                        onUnvaultMessageToInbox(target.messageIds.first())
                    } else if (target.messageIds.isNotEmpty()) {
                        onUnvaultMessagesToInbox(target.messageIds)
                    }
                    if (target.clearSelectionOnConfirm) {
                        selectedIdsState.value = selectedIdsState.value - target.messageIds.toSet()
                        if (selectedIdsState.value.isEmpty()) {
                            isSelectionMode = false
                        }
                    }
                    if (target.dismissReaderOnConfirm) {
                        readerTargetItem = null
                        readerContent = null
                        lightboxPhotos = emptyList()
                        lightboxInitialIndex = 0
                    }
                    target.onConfirmed?.invoke()
                },
                onDismiss = { pendingUnvaultTarget = null },
            )
        }
    }
}

private data class PendingVaultConversationExport(
    val threadTitle: String,
    val messages: List<PrivateVaultConversationItem>,
    val format: VaultSelectionExportFormat,
)

private data class PendingPrivateVaultUnvaultTarget(
    val messageIds: List<Long>,
    val displayTitle: String?,
    val useSingleCallback: Boolean,
    val clearSelectionOnConfirm: Boolean = false,
    val dismissReaderOnConfirm: Boolean = false,
    val onConfirmed: (() -> Unit)? = null,
)

@Composable
internal fun PrivateVaultCleartextUnvaultConfirmDialog(
    threadTitle: String?,
    messageCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val safeCount = maxOf(1, messageCount)
    val impactSummary =
        if (!threadTitle.isNullOrBlank()) {
            pluralStringResource(
                R.plurals.private_vault_cleartext_unvault_thread_body,
                safeCount,
                safeCount,
                threadTitle,
            )
        } else {
            pluralStringResource(
                R.plurals.private_vault_cleartext_unvault_bulk_body,
                safeCount,
                safeCount,
            )
        }
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.private_vault_cleartext_unvault_title),
        impactSummary = impactSummary,
        confirmLabel = stringResource(R.string.private_vault_cleartext_unvault_confirm_cta),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        dialogTestTag = "private_vault_cleartext_unvault_dialog",
        confirmTestTag = "private_vault_cleartext_unvault_confirm_btn",
        dismissTestTag = "private_vault_cleartext_unvault_dismiss_btn",
    )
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
 * trashed messages completely while Vault is locked to preserve plausible deniability, and
 * allowing restoration of visible items.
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
    isPinConfigured: Boolean = false,
    isBiometricAvailable: Boolean = true,
    showPinSheet: Boolean = false,
    remainingThrottleSeconds: Long = 0L,
    authFeedbackMessage: String? = null,
    isVerifyingPin: Boolean = false,
    onRequestBiometricUnlock: () -> Unit = {},
    onRequestDeviceLockRecovery: () -> Unit = onRequestBiometricUnlock,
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
    recycleBinRetentionWindow: RecycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_30,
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
    val hasAnyTrash = !isLoading && visibleMessages.isNotEmpty()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable(stateSaver = RecycleBinFilterSaver) {
        mutableStateOf(RecycleBinFilter.ALL)
    }
    var isSelectionMode by rememberSaveable { mutableStateOf(false) }
    val selectedIdsState =
        rememberSaveable(stateSaver = RecycleBinLongSetSaver) {
            mutableStateOf<Set<Long>>(emptySet())
        }
    val selectionState = rememberSelectionStateHolder(selectedIdsState)
    var pendingDeleteForeverIds by rememberSaveable(stateSaver = RecycleBinNullableLongListSaver) {
        mutableStateOf<List<Long>?>(null)
    }
    var showRestoreAllConfirm by rememberSaveable { mutableStateOf(false) }
    var pendingCleartextRestoreIds by rememberSaveable(stateSaver = RecycleBinNullableLongListSaver) {
        mutableStateOf<List<Long>?>(null)
    }
    var wasVaultUnlocked by rememberSaveable { mutableStateOf(isVaultUnlocked) }

    val latestOnUserInteraction by rememberUpdatedState(onUserInteraction)
    val latestOnRestoreToInbox by rememberUpdatedState(onRestoreToInbox)
    val onToggleRecycleBinItemSelection =
        remember(selectedIdsState) {
            { messageMetaId: Long ->
                latestOnUserInteraction()
                val current = selectedIdsState.value
                selectedIdsState.value =
                    if (messageMetaId in current) {
                        current - messageMetaId
                    } else {
                        current + messageMetaId
                    }
            }
        }
    val onLongClickRecycleBinItem =
        remember(selectedIdsState) {
            { messageMetaId: Long ->
                latestOnUserInteraction()
                isSelectionMode = true
                selectedIdsState.value = selectedIdsState.value + messageMetaId
            }
        }
    val onRestoreRecycleBinItemToInbox =
        remember(isVaultUnlocked) {
            { item: MessageMetaRecord ->
                if (item.originBeforeTrash == MessageStorageState.VAULT_OWNED && isVaultUnlocked) {
                    latestOnUserInteraction()
                    pendingCleartextRestoreIds = listOf(item.messageMetaId)
                } else {
                    latestOnRestoreToInbox(item.messageMetaId)
                }
            }
        }
    val onRequestDeleteRecycleBinItemForever =
        remember {
            { messageMetaId: Long ->
                latestOnUserInteraction()
                pendingDeleteForeverIds = listOf(messageMetaId)
            }
        }

    LaunchedEffect(isVaultUnlocked) {
        if (!isVaultUnlocked) {
            val nonVaultIds =
                trashedMessages
                    .filter { it.originBeforeTrash != MessageStorageState.VAULT_OWNED }
                    .map { it.messageMetaId }
                    .toSet()
            val scrubbedSelection = selectedIdsState.value.intersect(nonVaultIds)
            val removedVaultSelection = scrubbedSelection.size != selectedIdsState.value.size
            selectedIdsState.value = scrubbedSelection
            if (wasVaultUnlocked) {
                searchQuery = ""
                selectedFilter = RecycleBinFilter.ALL
                showRestoreAllConfirm = false
            } else if (selectedFilter == RecycleBinFilter.VAULT_ORIGIN) {
                selectedFilter = RecycleBinFilter.ALL
            }
            if ((wasVaultUnlocked || removedVaultSelection) && scrubbedSelection.isEmpty()) {
                isSelectionMode = false
            }
            pendingCleartextRestoreIds = null
            pendingDeleteForeverIds =
                pendingDeleteForeverIds?.filter { it in nonVaultIds }?.takeIf { it.isNotEmpty() }
        }
        wasVaultUnlocked = isVaultUnlocked
    }

    LaunchedEffect(visibleMessages) {
        val visibleIdSet = visibleMessages.map { it.messageMetaId }.toSet()
        selectedIdsState.value = selectedIdsState.value.intersect(visibleIdSet)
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
    val hasActiveFilters = searchQuery.isNotBlank() || selectedFilter != RecycleBinFilter.ALL
    val visibleById = remember(visibleMessages) { visibleMessages.associateBy { it.messageMetaId } }

    SearchFilterBackHandler(
        hasActiveQuery = searchQuery.isNotBlank(),
        hasActiveFilters = selectedFilter != RecycleBinFilter.ALL,
        onClearQuery = {
            onUserInteraction()
            searchQuery = ""
        },
        onClearFilters = {
            onUserInteraction()
            selectedFilter = RecycleBinFilter.ALL
        },
    )
    BackHandler(enabled = isSelectionMode) {
        onUserInteraction()
        isSelectionMode = false
        selectedIdsState.value = emptySet()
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
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    VaultTopBar(
                        title = stringResource(R.string.recycle_bin_title),
                        onNavigateBack = onNavigateBack,
                        trailingAction = null,
                    )
                    if (hasAnyTrash) {
                        FlowRow(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (filteredMessages.isNotEmpty() && !isSelectionMode) {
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
                                        text =
                                            stringResource(
                                                if (hasActiveFilters) {
                                                    R.string.recycle_bin_restore_matching_cta
                                                } else {
                                                    R.string.recycle_bin_restore_all_cta
                                                },
                                            ),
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
                }
            }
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
                if (!isVaultUnlocked && showPinSheet && isPinConfigured) {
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
                            item(
                                key = "recycle_bin_search_and_filters",
                                contentType = VaultAndBinListContentType.SEARCH_BAR,
                            ) {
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
                            item(
                                key = "recycle_bin_selection_bar",
                                contentType = VaultAndBinListContentType.SELECTION_BAR,
                            ) {
                                RecycleBinSelectionBar(
                                    selectedCount = selectedIdsState.value.size,
                                    onSelectAllVisible = {
                                        onUserInteraction()
                                        selectedIdsState.value = filteredMessages.map { it.messageMetaId }.toSet()
                                    },
                                    onClearSelection = {
                                        onUserInteraction()
                                        selectedIdsState.value = emptySet()
                                        isSelectionMode = false
                                    },
                                    onRestoreSelectedToInbox = {
                                        val ids = selectedIdsState.value.toList()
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
                                                selectedIdsState.value = emptySet()
                                                isSelectionMode = false
                                            }
                                        }
                                    },
                                    onRestoreSelectedToVault = {
                                        val ids = selectedIdsState.value.toList()
                                        if (ids.isNotEmpty()) {
                                            onUserInteraction()
                                            onRestoreMessagesToVault(ids)
                                            selectedIdsState.value = emptySet()
                                            isSelectionMode = false
                                        }
                                    },
                                    onDeleteSelectedForever = {
                                        val ids = selectedIdsState.value.toList()
                                        if (ids.isNotEmpty()) {
                                            onUserInteraction()
                                            pendingDeleteForeverIds = ids
                                        }
                                    },
                                )
                            }
                        }

                        if (visibleMessages.isNotEmpty()) {
                            item(
                                key = "recycle_bin_standard_section_header",
                                contentType = VaultAndBinListContentType.SECTION_HEADER,
                            ) {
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

                        if (visibleMessages.isEmpty()) {
                            item(
                                key = "recycle_bin_empty_state",
                                contentType = VaultAndBinListContentType.EMPTY_STATE,
                            ) {
                                AccessibleSearchEmptyStateCard(
                                    title = stringResource(R.string.bin_detail_empty_title),
                                    message =
                                        stringResource(
                                            R.string.bin_detail_empty_body,
                                            recycleBinRetentionWindow.days,
                                        ),
                                    modifier = Modifier.testTag("recycle_bin_empty_state"),
                                )
                            }
                        } else if (visibleMessages.isNotEmpty() && filteredMessages.isEmpty()) {
                            item(
                                key = "recycle_bin_no_results",
                                contentType = VaultAndBinListContentType.NO_RESULTS_STATE,
                            ) {
                                RecycleBinNoResultsCard(
                                    onResetFilters = {
                                        onUserInteraction()
                                        searchQuery = ""
                                        selectedFilter = RecycleBinFilter.ALL
                                    },
                                )
                            }
                        }
                        items(
                            items = filteredMessages,
                            key = { it.messageMetaId },
                            contentType = { VaultAndBinListContentType.RECYCLE_BIN_MESSAGE_ROW },
                        ) { item ->
                            RecycleBinMessageRowSelectionSlot(
                                item = item,
                                isSelectionMode = isSelectionMode,
                                nowMillis = nowMillis,
                                selectionState = selectionState,
                                onToggleSelect = onToggleRecycleBinItemSelection,
                                onLongClick = onLongClickRecycleBinItem,
                                onRestoreItemToInbox = onRestoreRecycleBinItemToInbox,
                                onRestoreToVault = onRestoreToVault,
                                onRequestDeleteForever = onRequestDeleteRecycleBinItemForever,
                            )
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
                selectedIdsState.value = selectedIdsState.value - targetIds.toSet()
                if (selectedIdsState.value.isEmpty()) {
                    isSelectionMode = false
                }
            },
            onDismiss = { pendingDeleteForeverIds = null },
        )
    }

    if (showRestoreAllConfirm && filteredMessages.isNotEmpty()) {
        val targetIds = filteredMessages.map { it.messageMetaId }
        RecycleBinRestoreAllConfirmDialog(
            itemCount = targetIds.size,
            hasActiveFilters = hasActiveFilters,
            onConfirm = {
                showRestoreAllConfirm = false
                onUserInteraction()
                onRestoreAllVisible(targetIds)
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
                selectedIdsState.value = selectedIdsState.value - targetIds.toSet()
                if (selectedIdsState.value.isEmpty()) {
                    isSelectionMode = false
                }
            },
            onDismiss = { pendingCleartextRestoreIds = null },
        )
    }
}

private val RecycleBinFilterSaver: Saver<RecycleBinFilter, String> =
    Saver(
        save = { it.name },
        restore = { saved ->
            RecycleBinFilter.entries.firstOrNull { it.name == saved } ?: RecycleBinFilter.ALL
        },
    )

private val RecycleBinLongSetSaver: Saver<Set<Long>, Any> =
    listSaver(
        save = { it.toList() },
        restore = { it.toSet() },
    )

private val RecycleBinNullableLongListSaver: Saver<List<Long>?, Any> =
    listSaver(
        save = { it.orEmpty() },
        restore = { saved -> saved.takeIf { it.isNotEmpty() } },
    )

internal var onPrivateVaultRowComposedForTest: ((Long) -> Unit)? = null
internal var onRecycleBinRowComposedForTest: ((Long) -> Unit)? = null

@Composable
private fun OffboardingFooterActionsSlot(
    selectedKeysState: State<Set<HiddenThreadSelectionKey>>,
    isLoading: Boolean,
    onSaveEncryptedBackupClick: () -> Unit,
    onRestoreSelectedAndLaunchSystemPicker: (Set<HiddenThreadSelectionKey>) -> Unit,
) {
    val selectedKeys = selectedKeysState.value
    OffboardingFooterActions(
        selectedCount = selectedKeys.size,
        isLoading = isLoading,
        onSaveEncryptedBackupClick = onSaveEncryptedBackupClick,
        onConfirmRestoreAndSwitch = {
            onRestoreSelectedAndLaunchSystemPicker(selectedKeys)
        },
    )
}

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun PrivateVaultThreadRowSelectionSlot(
    thread: PrivateVaultThreadSummary,
    isSelectionMode: Boolean,
    selectionState: SelectionStateHolder<Long>,
    hasActivePreRegisteredRule: Boolean = false,
    onToggleSelect: (List<Long>) -> Unit,
    onOpenThread: (PrivateVaultThreadSummary) -> Unit,
    onLongClick: (List<Long>) -> Unit,
    onUnvaultThreadToInbox: (List<Long>) -> Unit,
    onMoveThreadToTrash: (List<Long>) -> Unit,
) {
    val context = LocalContext.current
    val extended = LocalPrivateSmsExtendedColors.current
    val latestItem = thread.latestMessage ?: return
    val threadMessageIds = thread.messageIds
    val isSelected =
        threadMessageIds.isNotEmpty() && threadMessageIds.all { id -> selectionState.isSelected(id) }
    val onToggle = remember(threadMessageIds, onToggleSelect) { { onToggleSelect(threadMessageIds) } }
    val onPrimaryClick = remember(thread, onOpenThread) { { onOpenThread(thread) } }
    val onLongPress = remember(threadMessageIds, onLongClick) { { onLongClick(threadMessageIds) } }
    val locale = LocalLocale.current.platformLocale
    val formattedTimestamp =
        remember(context, thread.latestTimestampMillis, locale) {
            formatVaultReaderTimestamp(
                context = context,
                timestampMillis = thread.latestTimestampMillis,
                locale = locale,
            )
        }
    val messageCountLabel =
        pluralStringResource(
            R.plurals.private_vault_thread_message_count,
            thread.messageCount,
            thread.messageCount,
        )
    onPrivateVaultRowComposedForTest?.invoke(latestItem.messageMetaId)
    SelectableActionCard(
        isSelected = isSelected,
        isSelectionMode = isSelectionMode,
        onToggleSelect = onToggle,
        onPrimaryClick = onPrimaryClick,
        onLongClick = onLongPress,
        primaryClickLabel = stringResource(R.string.vault_item_open_action, thread.displayTitle),
        selectionClickLabel =
            stringResource(
                if (isSelected) {
                    R.string.vault_item_deselect_action
                } else {
                    R.string.vault_item_select_action
                },
                thread.displayTitle,
            ),
        showCheckbox = isSelectionMode,
        checkboxModifier = Modifier.testTag("vault_select_checkbox_${latestItem.messageMetaId}"),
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
        contentVerticalSpacing = 6.dp,
        contentModifier = Modifier.testTag("vault_item_${latestItem.messageMetaId}"),
        actions =
            if (!isSelectionMode) {
                {
                    val unvaultLabel = stringResource(R.string.vault_detail_unvault_cta)
                    val trashLabel = stringResource(R.string.vault_detail_trash_cta)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onUnvaultThreadToInbox(threadMessageIds) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("unvault_btn_${latestItem.messageMetaId}")
                                    .accessibleLabelWithContext(
                                        visibleLabel = unvaultLabel,
                                        supplementalContext = thread.displayTitle,
                                    ),
                        ) {
                            Text(text = unvaultLabel)
                        }
                        TextButton(
                            onClick = { onMoveThreadToTrash(threadMessageIds) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("trash_vault_btn_${latestItem.messageMetaId}")
                                    .accessibleLabelWithContext(
                                        visibleLabel = trashLabel,
                                        supplementalContext = thread.displayTitle,
                                    ),
                        ) {
                            Text(
                                text = trashLabel,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                }
            } else {
                null
            },
    ) {
        AdaptiveHeaderRow(
            titleContent = { titleModifier ->
                Text(
                    text = thread.displayTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = titleModifier,
                )
            },
            trailingContent = {
                Text(
                    text = messageCountLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("vault_thread_count_${latestItem.messageMetaId}"),
                )
            },
        )
        Text(
            text =
                stringResource(
                    R.string.private_vault_thread_meta_format,
                    latestItem.protocol.name,
                    formattedTimestamp,
                ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasActivePreRegisteredRule) {
            Text(
                text = stringResource(R.string.private_vault_contacts_section_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("vault_thread_auto_vault_rule_${latestItem.messageMetaId}"),
            )
        }
        Text(
            text = thread.latestPreview,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun RecycleBinMessageRowSelectionSlot(
    item: MessageMetaRecord,
    isSelectionMode: Boolean,
    nowMillis: Long,
    selectionState: SelectionStateHolder<Long>,
    onToggleSelect: (Long) -> Unit,
    onLongClick: (Long) -> Unit,
    onRestoreItemToInbox: (MessageMetaRecord) -> Unit,
    onRestoreToVault: (Long) -> Unit,
    onRequestDeleteForever: (Long) -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val isSelected = selectionState.isSelected(item.messageMetaId)
    val onToggle = remember(item.messageMetaId, onToggleSelect) { { onToggleSelect(item.messageMetaId) } }
    val onLongPress = remember(item.messageMetaId, onLongClick) { { onLongClick(item.messageMetaId) } }
    onRecycleBinRowComposedForTest?.invoke(item.messageMetaId)
    SelectableActionCard(
        isSelected = isSelected,
        isSelectionMode = isSelectionMode,
        onToggleSelect = onToggle,
        onPrimaryClick = null,
        onLongClick = onLongPress,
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
                    val restoreInboxLabel = stringResource(R.string.bin_detail_restore_inbox_cta)
                    val restoreVaultLabel = stringResource(R.string.bin_detail_restore_vault_cta)
                    val deleteForeverLabel = stringResource(R.string.recycle_bin_delete_forever_cta)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onRestoreItemToInbox(item) },
                            shape = CircleShape,
                            border = BorderStroke(1.dp, extended.controlBorder),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("restore_inbox_btn_${item.messageMetaId}")
                                    .accessibleLabelWithContext(
                                        visibleLabel = restoreInboxLabel,
                                        supplementalContext = item.displayTitle,
                                    ),
                        ) {
                            Text(
                                text = restoreInboxLabel,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        TextButton(
                            onClick = { onRestoreToVault(item.messageMetaId) },
                            shape = CircleShape,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("restore_vault_btn_${item.messageMetaId}")
                                    .accessibleLabelWithContext(
                                        visibleLabel = restoreVaultLabel,
                                        supplementalContext = item.displayTitle,
                                    ),
                        ) {
                            Text(
                                text = restoreVaultLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                        TextButton(
                            onClick = { onRequestDeleteForever(item.messageMetaId) },
                            shape = CircleShape,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("delete_forever_btn_${item.messageMetaId}")
                                    .accessibleLabelWithContext(
                                        visibleLabel = deleteForeverLabel,
                                        supplementalContext = item.displayTitle,
                                    ),
                        ) {
                            Text(
                                text = deleteForeverLabel,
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

private data class GroupedVaultThreadsState(
    val source: List<MessageMetaRecord> = emptyList(),
    val threads: List<PrivateVaultThreadSummary> = emptyList(),
)

internal enum class VaultAndBinListContentType {
    PIN_SETUP_HEADER,
    SEARCH_BAR,
    SELECTION_BAR,
    SECTION_HEADER,
    EMPTY_STATE,
    NO_RESULTS_STATE,
    PRIVATE_CONTACT_ROW,
    VAULT_MESSAGE_ROW,
    RECYCLE_BIN_MESSAGE_ROW,
}
