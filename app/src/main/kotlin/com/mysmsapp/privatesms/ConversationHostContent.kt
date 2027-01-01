package com.mysmsapp.privatesms

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.telephony.SubscriptionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.common.launchGuarded
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.inbox.ConversationForwardCallbacks
import com.mysmsapp.privatesms.feature.inbox.ConversationForwardSheetOverlay
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.ForwardRecentChatItem
import com.mysmsapp.privatesms.feature.inbox.GroupParticipantUiModel
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import com.mysmsapp.privatesms.feature.inbox.PendingForwardPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Immutable host-specific callback contract supplied by [MainActivity] and
 * [BubbleConversationActivity] to [ConversationHostContent].
 */
@Immutable
internal data class ConversationHostCallbacks(
    val onClose: () -> Unit,
    val onRefreshInbox: () -> Unit,
    val onReconcilePassbook: suspend (List<String>) -> Unit = {},
    val onCopyOtp: (otpCode: String) -> String,
    val onCopyMessage: (messageBody: String, isOtp: Boolean) -> String,
    val onMoveMessagesToTrashBatch: suspend (List<String>) -> Map<String, List<Long>>,
    val onRestoreTrashedMessages: suspend (List<String>, MutableMap<String, Deferred<List<Long>>>) -> List<Long>,
    val onTransitionSenderInVaultTrash: suspend (moveToTrash: Boolean) -> List<Long>,
    val isVaultPinConfigured: () -> Boolean,
    val isPrivateVaultLocked: () -> Boolean = { true },
    val onSetupVaultPinForConversation: () -> Unit,
    val onForwardMessage: (body: String, attachmentUris: List<String>) -> Unit,
    val onForwardToRecipients: ((recipients: String, body: String, attachmentUris: List<String>) -> Unit)? = null,
    val onForwardToChats: ((chats: List<ForwardRecentChatItem>, body: String, attachmentUris: List<String>) -> Unit)? = null,
    val onAddToHomeScreen: (() -> Unit)? = null,
    val onOpenBlocking: (
        sender: String,
        reportBody: String?,
        openReport: Boolean,
        incidentTimestampEpochMillis: Long?,
        subscriptionId: Int,
    ) -> Unit,
    val onOpenScheduler: () -> Unit,
    val onMessageParticipant: suspend (participantAddress: String) -> Unit,
    val onAddPeopleToGroup: ((recipientAddresses: List<String>) -> Unit)? = null,
    val onOpenSystemNotificationSettings: () -> ActivityLaunchResult,
    val onThreadMarkedUnread: ((threadId: Long, senderAddress: String) -> Unit)? = null,
    val onThreadArchived: ((threadId: Long, senderAddress: String) -> Unit)? = null,
)

private fun createAddPeopleToGroupHandler(
    conversationViewModel: LiveConversationViewModel,
    onAddPeopleToGroup: ((List<String>) -> Unit)?,
): ((List<String>) -> Unit)? =
    onAddPeopleToGroup?.let { addPeopleCallback ->
        { recipientAddresses ->
            conversationViewModel.dismissSheet()
            addPeopleCallback(recipientAddresses)
        }
    }

internal fun copyConversationOtpWithFeedback(
    context: Context,
    otpCode: String,
    otpClipboardAutoClearSeconds: Int,
): String {
    val result =
        SensitiveClipboardCopier.copyOtpWithResult(
            context = context,
            otpCode = otpCode,
            autoClearDelaySeconds = otpClipboardAutoClearSeconds.coerceAtLeast(0),
        )
    return if (result.isSuccess) {
        context.getString(R.string.inbox_feedback_code_copied)
    } else {
        context.getString(R.string.inbox_feedback_copy_failed)
    }
}

internal fun copyConversationMessageWithFeedback(
    context: Context,
    messageBody: String,
    isOtp: Boolean,
    otpClipboardAutoClearSeconds: Int,
): String {
    val copied =
        copyConversationMessageToClipboard(
            context = context,
            label = context.getString(R.string.inbox_feedback_message_clipboard_label),
            messageBody = messageBody,
            isOtp = isOtp,
            otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
        )
    if (!copied) {
        return context.getString(R.string.inbox_feedback_copy_failed)
    }
    return if (isOtp) {
        context.getString(R.string.inbox_feedback_code_copied)
    } else {
        context.getString(R.string.inbox_feedback_message_copied)
    }
}

internal fun openAppSystemNotificationSettings(context: Context): ActivityLaunchResult =
    SafeActivityLauncher.startActivity(
        context = context,
        primaryIntent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            },
        fallbackIntent = SafeActivityLauncher.buildAppDetailsSettingsIntent(context.packageName),
    )

/**
 * Shared internal conversation host composable used by both [MainActivity] and
 * [BubbleConversationActivity]. Owns runtime permission and attachment launchers,
 * [ConversationSecurityBindingEffect], memoized conversation action callbacks,
 * [ConversationHostChrome], and the single [ConversationMoveRuleScreen] invocation in `:app`.
 */
@Composable
@Suppress("LongParameterList")
internal fun ConversationHostContent(
    senderAddress: String,
    threadId: Long,
    isAppLocked: Boolean,
    callbacks: ConversationHostCallbacks,
    trashUndoCoordinator: TrashUndoCoordinator,
    smsRoleController: SmsRoleController,
    backgroundInboxSorter: BackgroundInboxSorter,
    onRequestDefaultSmsRole: () -> Unit,
    mutationScope: CoroutineScope,
    modifier: Modifier = Modifier,
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    highlightedMessageId: String? = null,
    hostIsSmsRoleHeld: Boolean? = null,
    roleRefreshTrigger: Int = 0,
    onRoleStateRefreshed: ((isRoleHeld: Boolean) -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null,
    chatFontScale: Float? = null,
    onChatFontScaleChanged: ((Float) -> Unit)? = null,
    isPrivateVaultLocked: Boolean = callbacks.isPrivateVaultLocked(),
    conversationViewModel: LiveConversationViewModel = hiltViewModel(),
) {
    val conversationState by conversationViewModel.uiState.collectAsStateWithLifecycle()
    val notificationSettingsUnavailableMessage =
        stringResource(R.string.inbox_feedback_notification_settings_unavailable)
    val moveTrashFailedMessage =
        stringResource(R.string.inbox_feedback_move_trash_failed)
    val restoreFailedMessage =
        stringResource(R.string.inbox_feedback_restore_failed)
    val lockVaultFailedMessage =
        stringResource(R.string.inbox_feedback_lock_vault_failed)
    val updateConversationsFailedMessage =
        stringResource(R.string.inbox_feedback_update_conversations_failed)
    val conversationScope = rememberCoroutineScope()
    val trashedMetaIdsByMessageId =
        remember(senderAddress, threadId) { ConcurrentHashMap<String, Deferred<List<Long>>>() }

    val phoneStatePermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            conversationViewModel.onSimPermissionResult(granted)
        }
    val attachmentLaunchers =
        rememberConversationAttachmentLaunchers(
            onAddAttachment = conversationViewModel::onAddAttachment,
        )

    ConversationSecurityBindingEffect(
        senderAddress = senderAddress,
        threadId = threadId,
        isAppLocked = isAppLocked,
        messages = conversationState.messages,
        onBindConversation = conversationViewModel::bindConversation,
        onMarkBoundThreadAsRead = conversationViewModel::markBoundThreadAsRead,
        highlightedMessageId = highlightedMessageId,
    )

    LaunchedEffect(isPrivateVaultLocked, conversationViewModel) {
        if (isPrivateVaultLocked) {
            conversationViewModel.cancelForwardCountdownOnVaultLock()
        }
    }

    val latestConversationState by rememberUpdatedState(conversationState)
    val latestSelectedItem by rememberUpdatedState(conversationState.selectedItem)
    val launchVisualMediaPicker: () -> Unit = attachmentLaunchers.launchVisualMediaPicker
    val onAttachDocumentClick: () -> Unit = attachmentLaunchers.launchDocumentPicker

    val batchMoveToTrash: (List<EvaluatedSmsMessage>) -> Unit =
        remember(mutationScope, callbacks, trashedMetaIdsByMessageId, conversationViewModel, moveTrashFailedMessage) {
            { messages ->
                val messageIds = messages.map { it.sms.messageId }
                val batchJob =
                    mutationScope.async(Dispatchers.IO) {
                        runSuspendCatching {
                            callbacks.onMoveMessagesToTrashBatch(messageIds)
                        }.onFailure {
                            withContext(Dispatchers.Main) {
                                conversationViewModel.showActionFeedback(moveTrashFailedMessage)
                            }
                        }.getOrDefault(emptyMap())
                    }
                messages.forEach { msg ->
                    trashedMetaIdsByMessageId[msg.sms.messageId] =
                        mutationScope.async(Dispatchers.IO) {
                            runSuspendCatching {
                                batchJob.await()[msg.sms.messageId].orEmpty()
                            }.getOrDefault(emptyList())
                        }
                }
            }
        }

    val forwardSessionState by conversationViewModel.forwardSessionState.collectAsStateWithLifecycle()
    val onForwardMessage =
        remember(conversationViewModel, callbacks) {
            { msg: EvaluatedSmsMessage ->
                conversationViewModel.dismissSheet()
                dispatchConversationForward(
                    callbacks = callbacks,
                    body = msg.sms.body,
                    attachmentUris = emptyList(),
                    onOpenRecentForwardSheet = conversationViewModel::openForwardSession,
                )
            }
        }
    val onForwardMessageWithAttachments =
        remember(conversationViewModel, callbacks) {
            { msg: EvaluatedSmsMessage, attachmentUris: List<String> ->
                conversationViewModel.dismissSheet()
                dispatchConversationForward(
                    callbacks = callbacks,
                    body = msg.sms.body,
                    attachmentUris = attachmentUris,
                    onOpenRecentForwardSheet = conversationViewModel::openForwardSession,
                )
            }
        }
    val onDeleteMessage =
        remember(conversationViewModel, mutationScope, callbacks, trashedMetaIdsByMessageId, moveTrashFailedMessage) {
            { msg: EvaluatedSmsMessage ->
                conversationViewModel.dismissSheet()
                val trashJob =
                    mutationScope.async(Dispatchers.IO) {
                        runSuspendCatching {
                            val movedIds =
                                callbacks
                                    .onMoveMessagesToTrashBatch(listOf(msg.sms.messageId))[msg.sms.messageId]
                                    .orEmpty()
                            conversationViewModel.refreshThreadAfterMutation()
                            movedIds
                        }.onFailure {
                            withContext(Dispatchers.Main) {
                                conversationViewModel.showActionFeedback(moveTrashFailedMessage)
                            }
                        }.getOrDefault(emptyList())
                    }
                trashedMetaIdsByMessageId[msg.sms.messageId] = trashJob
            }
        }
    val onUndoDeleteMessage =
        remember(conversationViewModel, mutationScope, callbacks, trashedMetaIdsByMessageId, restoreFailedMessage) {
            { msg: EvaluatedSmsMessage ->
                mutationScope.launchGuarded(
                    context = Dispatchers.IO,
                    onError = {
                        withContext(Dispatchers.Main) {
                            conversationViewModel.showActionFeedback(restoreFailedMessage)
                        }
                    },
                ) {
                    val restored =
                        callbacks.onRestoreTrashedMessages(
                            listOf(msg.sms.messageId),
                            trashedMetaIdsByMessageId,
                        )
                    if (restored.isNotEmpty()) {
                        conversationViewModel.refreshThreadAfterMutation()
                    }
                }
                Unit
            }
        }
    val onApplyScopedMove =
        remember(conversationViewModel, mutationScope, callbacks) {
            {
                conversationViewModel.applyScopedMove {
                    val affectedSmsIds = conversationViewModel.currentThreadSmsIds()
                    mutationScope.launchGuarded(Dispatchers.IO) {
                        callbacks.onReconcilePassbook(affectedSmsIds)
                    }
                    callbacks.onRefreshInbox()
                }
            }
        }
    val onJustThisMessageClick =
        remember(conversationViewModel, mutationScope, callbacks) {
            {
                conversationViewModel.applyJustThisMessageMove {
                    val affectedSmsIds = conversationViewModel.currentThreadSmsIds()
                    mutationScope.launchGuarded(Dispatchers.IO) {
                        callbacks.onReconcilePassbook(affectedSmsIds)
                    }
                    callbacks.onRefreshInbox()
                }
            }
        }
    val onDeleteActiveRule =
        remember(conversationViewModel, mutationScope, callbacks) {
            { ruleId: String ->
                conversationViewModel.removeRule(ruleId) {
                    val affectedSmsIds = conversationViewModel.currentThreadSmsIds()
                    mutationScope.launchGuarded(Dispatchers.IO) {
                        callbacks.onReconcilePassbook(affectedSmsIds)
                    }
                    callbacks.onRefreshInbox()
                }
            }
        }
    val onConfirmSimPermissionRequest =
        remember(conversationViewModel, phoneStatePermissionLauncher) {
            {
                conversationViewModel.dismissSimPermissionRationale()
                phoneStatePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            }
        }
    val onCopyOtp =
        remember(conversationViewModel, callbacks) {
            { otpCode: String ->
                val feedback = callbacks.onCopyOtp(otpCode)
                conversationViewModel.dismissSheet()
                conversationViewModel.showActionFeedback(feedback)
            }
        }
    val onCopyMessage =
        remember(conversationViewModel, callbacks) {
            { messageBody: String ->
                val isOtp =
                    latestSelectedItem?.let { selected ->
                        MessageLabel.OTP in selected.decision.labels
                    } == true ||
                        OtpCodeExtractor.isOtpMessage(messageBody)
                val feedback = callbacks.onCopyMessage(messageBody, isOtp)
                conversationViewModel.dismissSheet()
                conversationViewModel.showActionFeedback(feedback)
            }
        }
    val onBlockSender =
        remember(callbacks, senderAddress) {
            {
                callbacks.onOpenBlocking(
                    senderAddress,
                    null,
                    false,
                    null,
                    SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                )
            }
        }
    val onReportSpam1909 =
        remember(callbacks, senderAddress) {
            {
                val selected = latestSelectedItem
                val resolvedSubId =
                    resolveConversationReport1909SubscriptionId(
                        selected = selected,
                        messageSubIdByMessageId = latestConversationState.messageSubIdByMessageId,
                        availableSims = latestConversationState.availableSims,
                        selectedSubscriptionId = latestConversationState.selectedSubscriptionId,
                    )
                callbacks.onOpenBlocking(
                    senderAddress,
                    selected?.sms?.body,
                    true,
                    selected?.sms?.timestampEpochMs?.takeIf { it > 0L },
                    resolvedSubId,
                )
            }
        }
    val onBlockSenderAddress =
        remember(callbacks, senderAddress) {
            { targetAddress: String ->
                val resolvedSender = targetAddress.trim().ifEmpty { senderAddress }
                callbacks.onOpenBlocking(
                    resolvedSender,
                    null,
                    false,
                    null,
                    SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                )
            }
        }
    val onReportSpam1909Address =
        remember(callbacks, senderAddress) {
            { targetAddress: String ->
                val resolvedSender = targetAddress.trim().ifEmpty { senderAddress }
                val selected = latestSelectedItem
                val resolvedSubId =
                    resolveConversationReport1909SubscriptionId(
                        selected = selected,
                        messageSubIdByMessageId = latestConversationState.messageSubIdByMessageId,
                        availableSims = latestConversationState.availableSims,
                        selectedSubscriptionId = latestConversationState.selectedSubscriptionId,
                    )
                callbacks.onOpenBlocking(
                    resolvedSender,
                    selected?.sms?.body,
                    true,
                    selected?.sms?.timestampEpochMs?.takeIf { it > 0L },
                    resolvedSubId,
                )
            }
        }
    val onMessageParticipant =
        remember(conversationViewModel, conversationScope, callbacks, updateConversationsFailedMessage) {
            { participant: GroupParticipantUiModel ->
                val targetAddress = participant.address.trim()
                if (targetAddress.isNotEmpty()) {
                    conversationViewModel.dismissSheet()
                    conversationScope.launchGuarded(
                        onError = {
                            conversationViewModel.showActionFeedback(updateConversationsFailedMessage)
                        },
                    ) {
                        callbacks.onMessageParticipant(targetAddress)
                    }
                }
            }
        }
    val onAddPeopleToGroup =
        remember(conversationViewModel, callbacks.onAddPeopleToGroup) {
            createAddPeopleToGroupHandler(
                conversationViewModel = conversationViewModel,
                onAddPeopleToGroup = callbacks.onAddPeopleToGroup,
            )
        }
    val onLockConversationToVault =
        remember(callbacks, conversationScope, conversationViewModel, lockVaultFailedMessage) {
            {
                if (!callbacks.isVaultPinConfigured()) {
                    callbacks.onSetupVaultPinForConversation()
                } else {
                    conversationScope.launchGuarded(
                        context = Dispatchers.IO,
                        onError = {
                            withContext(Dispatchers.Main) {
                                conversationViewModel.showActionFeedback(lockVaultFailedMessage)
                            }
                        },
                    ) {
                        val lockedIds = callbacks.onTransitionSenderInVaultTrash(false)
                        withContext(Dispatchers.Main) {
                            if (lockedIds.isNotEmpty()) {
                                callbacks.onClose()
                            } else {
                                conversationViewModel.showActionFeedback(lockVaultFailedMessage)
                            }
                        }
                    }
                }
                Unit
            }
        }
    val onLockConversationToVaultResult: suspend () -> Result<Unit> =
        remember(callbacks) {
            {
                if (!callbacks.isVaultPinConfigured()) {
                    callbacks.onSetupVaultPinForConversation()
                    Result.success(Unit)
                } else {
                    runSuspendCatching {
                        val lockedIds =
                            withContext(Dispatchers.IO) {
                                callbacks.onTransitionSenderInVaultTrash(false)
                            }
                        check(lockedIds.isNotEmpty())
                        callbacks.onClose()
                        Unit
                    }
                }
            }
        }
    val onMoveConversationToTrash =
        remember(trashUndoCoordinator, callbacks, conversationViewModel) {
            {
                trashUndoCoordinator.moveConversationToTrash(
                    transitionToTrash = { callbacks.onTransitionSenderInVaultTrash(true) },
                    onRestored = conversationViewModel::refreshThreadAfterMutation,
                    onDismissHost = callbacks.onClose,
                )
                Unit
            }
        }
    val onBatchDeleteSelected =
        remember(conversationViewModel, batchMoveToTrash) {
            { conversationViewModel.deleteSelectedMessages(batchMoveToTrash) }
        }
    val onUndoLastAction =
        remember(conversationViewModel, mutationScope, callbacks, trashedMetaIdsByMessageId, restoreFailedMessage) {
            {
                conversationViewModel.undoLastAction { restoredMessages ->
                    mutationScope.launchGuarded(
                        context = Dispatchers.IO,
                        onError = {
                            withContext(Dispatchers.Main) {
                                conversationViewModel.showActionFeedback(restoreFailedMessage)
                            }
                        },
                    ) {
                        val restored =
                            callbacks.onRestoreTrashedMessages(
                                restoredMessages.map { it.sms.messageId },
                                trashedMetaIdsByMessageId,
                            )
                        if (restored.isNotEmpty()) {
                            conversationViewModel.refreshThreadAfterMutation()
                        }
                    }
                }
            }
        }
    val onEmptySpam =
        remember(conversationViewModel, batchMoveToTrash) {
            { conversationViewModel.emptySpamMessages(batchMoveToTrash) }
        }
    val onOpenSystemNotificationSettings =
        remember(conversationViewModel, callbacks, notificationSettingsUnavailableMessage) {
            {
                val result = callbacks.onOpenSystemNotificationSettings()
                if (!result.isSuccess) {
                    conversationViewModel.showActionFeedback(
                        notificationSettingsUnavailableMessage,
                    )
                }
            }
        }

    ConversationHostChrome(
        appName = appName,
        isConversationSmsRoleHeld = conversationState.isSmsRoleHeld,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        onRefreshConversationRoleState = conversationViewModel::refreshSimAndRoleState,
        onRequestDefaultSmsRole = onRequestDefaultSmsRole,
        modifier = modifier,
        hostIsSmsRoleHeld = hostIsSmsRoleHeld,
        roleRefreshTrigger = roleRefreshTrigger,
        onRoleStateRefreshed = onRoleStateRefreshed,
        snackbarHostState = snackbarHostState,
    ) {
        ConversationMoveRuleScreen(
            state = conversationState,
            onBackClick = callbacks.onClose,
            onSelectMessage = conversationViewModel::openMessageActions,
            onLongPressMessage = conversationViewModel::openMessageActionBar,
            onForwardMessage = onForwardMessage,
            onForwardMessageWithAttachments = onForwardMessageWithAttachments,
            onToggleStarMessage = conversationViewModel::toggleStarMessage,
            onDeleteMessage = onDeleteMessage,
            onUndoDeleteMessage = onUndoDeleteMessage,
            onMoveSelectedMessage = conversationViewModel::openMoveRuleForSelectedMessage,
            onSelectDestination = conversationViewModel::selectDestination,
            onSelectScope = conversationViewModel::selectScope,
            onApplyScopedMove = onApplyScopedMove,
            onJustThisMessageClick = onJustThisMessageClick,
            onOpenWhyIsThisHere = conversationViewModel::openWhyIsThisHere,
            onEditRuleFromWhySheet = conversationViewModel::openEditRuleSheet,
            onDeleteActiveRule = onDeleteActiveRule,
            onDismissSheet = conversationViewModel::dismissSheet,
            onLoadOlderMessages = conversationViewModel::loadOlderMessages,
            onReplyDraftChanged = conversationViewModel::onReplyDraftChanged,
            onSendReply = conversationViewModel::onSendReply,
            onAttachClick = launchVisualMediaPicker,
            onAttachVisualMediaClick = launchVisualMediaPicker,
            onAttachDocumentClick = onAttachDocumentClick,
            onAddAttachments = conversationViewModel::onAddAttachments,
            onRemoveAttachment = conversationViewModel::onRemoveAttachment,
            openAttachmentInputStream = conversationViewModel::openStagedAttachmentInputStream,
            onRetryMmsDownload = conversationViewModel::onRetryMmsDownload,
            onDismissMmsStatus = conversationViewModel::onDismissMmsStatus,
            onReportMmsStatus = conversationViewModel::onReportMmsStatus,
            onRetryFailedMessage = conversationViewModel::onRetryFailedMessage,
            onSelectSim = conversationViewModel::onSelectSim,
            onRequestSimPermissionRationale = conversationViewModel::onRequestSimPermissionRationale,
            onConfirmSimPermissionRequest = onConfirmSimPermissionRequest,
            onDismissSimPermissionRationale = conversationViewModel::dismissSimPermissionRationale,
            onCopyOtp = onCopyOtp,
            onCopyMessage = onCopyMessage,
            onOpenMoveAndSetRuleFromActions = conversationViewModel::openMoveAndSetRuleFromActions,
            onBlockSender = onBlockSender,
            onReportSpam1909 = onReportSpam1909,
            onBlockSenderAddress = onBlockSenderAddress,
            onReportSpam1909Address = onReportSpam1909Address,
            onMessageParticipant = onMessageParticipant,
            onAddPeopleToGroup = onAddPeopleToGroup,
            onSelectCustomFolder = conversationViewModel::selectCustomFolder,
            onDismissCustomFolderDialog = conversationViewModel::dismissCustomFolderDialog,
            onDismissActionFeedback = conversationViewModel::dismissActionFeedback,
            onLockConversationToVault = onLockConversationToVault,
            onLockConversationToVaultResult = onLockConversationToVaultResult,
            onMoveConversationToTrash = onMoveConversationToTrash,
            onOpenScheduleSheet = conversationViewModel::onOpenScheduleSheet,
            onDismissScheduleSheet = conversationViewModel::onDismissScheduleSheet,
            onSelectSchedulePreset = conversationViewModel::onSelectSchedulePreset,
            onAdjustCustomSchedule = conversationViewModel::onAdjustCustomSchedule,
            onConfirmScheduleReply = conversationViewModel::onConfirmScheduleReply,
            onDismissScheduleConfirmation = conversationViewModel::onDismissScheduleConfirmation,
            onOpenSchedulerClick = callbacks.onOpenScheduler,
            onToggleSignatureEnabled = conversationViewModel::setSignatureEnabled,
            replyDraftStateFlow = conversationViewModel.replyDraftState,
            onOpenGroupParticipants = conversationViewModel::openGroupParticipantsSheet,
            onShowActionFeedback = conversationViewModel::showActionFeedback,
            onOpenThreadSearch = conversationViewModel::openThreadSearch,
            onCloseThreadSearch = conversationViewModel::closeThreadSearch,
            onThreadSearchQueryChange = conversationViewModel::onThreadSearchQueryChange,
            onNavigateToPreviousThreadMatch = conversationViewModel::navigateToPreviousThreadMatch,
            onNavigateToNextThreadMatch = conversationViewModel::navigateToNextThreadMatch,
            onEnterSelectionMode = conversationViewModel::enterSelectionMode,
            onToggleMessageSelection = conversationViewModel::toggleMessageSelection,
            onSelectAllMessages = conversationViewModel::selectAllMessages,
            onClearMessageSelection = conversationViewModel::clearMessageSelection,
            onBatchToggleStarSelected = conversationViewModel::batchToggleStarSelectedMessages,
            onBatchDeleteSelected = onBatchDeleteSelected,
            onUndoLastAction = onUndoLastAction,
            onDismissPendingUndo = conversationViewModel::dismissPendingUndoAction,
            onInsertQuickReplyTemplate = conversationViewModel::onInsertQuickReplyTemplate,
            onVoiceTypingResult = conversationViewModel::onVoiceTypingTextRecognized,
            onOpenMessageDetails = conversationViewModel::openMessageDetails,
            onOpenThreadGallery = conversationViewModel::openThreadGallery,
            onCloseThreadGallery = conversationViewModel::closeThreadGallery,
            onJumpToMessageFromGallery = conversationViewModel::jumpToMessageFromGallery,
            onToggleSimpleCharacters = conversationViewModel::setSimpleCharactersEnabled,
            chatFontScale = chatFontScale ?: conversationState.chatFontScale,
            onChatFontScaleChanged = onChatFontScaleChanged ?: conversationViewModel::onChatFontScaleChanged,
            onReportNotSpam = conversationViewModel::reportNotSpam,
            onSnoozeChat = conversationViewModel::snoozeChat,
            onClearChatSnooze = conversationViewModel::clearChatSnooze,
            onScheduleRemindMe = { message, request ->
                conversationViewModel.scheduleRemindMe(message, request)
            },
            onEmptySpam = onEmptySpam,
            onSetCustomScheduleEpochMillis = conversationViewModel::onSetCustomScheduleEpochMillis,
            onEditScheduledMessage = conversationViewModel::onEditScheduledMessage,
            onEditScheduledMessageWithRecurrence = {
                scheduleUuid,
                updatedBody,
                updatedEpochMillis,
                recurrenceRule,
                updateRecurrenceRule,
                ->
                conversationViewModel.onEditScheduledMessage(
                    scheduleUuid = scheduleUuid,
                    updatedBody = updatedBody,
                    updatedEpochMillis = updatedEpochMillis,
                    recurrenceRule = recurrenceRule,
                    updateRecurrenceRule = updateRecurrenceRule,
                )
            },
            onSendScheduledMessageNow = conversationViewModel::onSendScheduledMessageNow,
            onCancelScheduledMessage = conversationViewModel::onCancelScheduledMessage,
            isSessionLocked =
                isConversationSessionLocked(
                    isAppLocked = isAppLocked,
                    isVaultOwnedThread = conversationState.isVaultOwnedThread,
                    isPrivateVaultLocked = isPrivateVaultLocked,
                ),
            onToggleMuteChat = conversationViewModel::setChatMuted,
            onSelectNotificationMode = conversationViewModel::setChatNotificationMode,
            onOpenSystemNotificationSettings = onOpenSystemNotificationSettings,
            onSelectChatThemeColor = conversationViewModel::setChatThemeColor,
            onThreadMarkedUnread = { result ->
                dispatchConversationExit(
                    handler = callbacks.onThreadMarkedUnread,
                    threadId = result.threadId,
                    senderAddress = result.senderAddress,
                    onClose = callbacks.onClose,
                )
            },
            onThreadArchived = { result ->
                dispatchConversationExit(
                    handler = callbacks.onThreadArchived,
                    threadId = result.threadId,
                    senderAddress = result.senderAddress,
                    onClose = callbacks.onClose,
                )
            },
            onAddToHomeScreen = callbacks.onAddToHomeScreen,
            modifier = Modifier.fillMaxSize(),
        )
        ConversationForwardSheetOverlay(
            sessionState = forwardSessionState,
            callbacks = rememberConversationForwardCallbacks(callbacks, conversationViewModel),
            onDismiss = { conversationViewModel.requestDismissForwardSession(force = false) },
        )
    }
}

@Composable
private fun rememberConversationForwardCallbacks(
    callbacks: ConversationHostCallbacks,
    conversationViewModel: LiveConversationViewModel,
): ConversationForwardCallbacks? {
    val onForwardToRecipients = callbacks.onForwardToRecipients ?: return null
    return remember(conversationViewModel, callbacks.isPrivateVaultLocked, callbacks.onRefreshInbox, onForwardToRecipients) {
        ConversationForwardCallbacks(
            onLoadRecentChats = {
                conversationViewModel.loadForwardRecentChats(
                    isPrivateVaultLocked = callbacks.isPrivateVaultLocked(),
                )
            },
            onSearchContacts = { query, existingChats ->
                conversationViewModel.searchForwardContacts(
                    query = query,
                    existingChats = existingChats,
                    isPrivateVaultLocked = callbacks.isPrivateVaultLocked(),
                )
            },
            onForwardToRecipients = onForwardToRecipients,
            onForwardToChats = { _, _, _ ->
                conversationViewModel.requestStartForward(
                    isPrivateVaultLockedProvider = callbacks.isPrivateVaultLocked,
                    onCompleted = { callbacks.onRefreshInbox() },
                )
            },
            onSearchQueryChange = conversationViewModel::updateForwardSearchQuery,
            onToggleChatSelection = { chat -> conversationViewModel.toggleForwardChatSelection(chat) },
            onRemoveSelectedChat = conversationViewModel::removeForwardSelectedChat,
            onConfirmVaultBoundary = {
                conversationViewModel.confirmForwardVaultBoundary(
                    isPrivateVaultLockedProvider = callbacks.isPrivateVaultLocked,
                    onCompleted = { callbacks.onRefreshInbox() },
                )
            },
            onSelectSim = { subId ->
                conversationViewModel.selectForwardSim(
                    subscriptionId = subId,
                    isPrivateVaultLockedProvider = callbacks.isPrivateVaultLocked,
                    onCompleted = { callbacks.onRefreshInbox() },
                )
            },
            onCancelGuardStep = conversationViewModel::cancelForwardGuardStep,
            onSendNow = conversationViewModel::sendForwardNow,
            onRetryFailed = {
                conversationViewModel.retryFailedForwardTargets(
                    isPrivateVaultLockedProvider = callbacks.isPrivateVaultLocked,
                    onCompleted = { callbacks.onRefreshInbox() },
                )
            },
            onKeepOpenDuringDispatch = conversationViewModel::dismissForwardInFlightWarning,
            onForceDismiss = { conversationViewModel.requestDismissForwardSession(force = true) },
        )
    }
}

internal fun resolveConversationReport1909SubscriptionId(
    selected: EvaluatedSmsMessage?,
    messageSubIdByMessageId: Map<String, Int>,
    availableSims: List<ActiveSimSlot>,
    selectedSubscriptionId: Int,
): Int {
    val selectedMessageSubId =
        selected?.let { item ->
            messageSubIdByMessageId[item.sms.messageId]?.takeIf { it >= 0 }
                ?: item.sms.simSlot
                    .takeIf { it > 0 }
                    ?.let { slot -> availableSims.firstOrNull { it.slotNumber == slot }?.subscriptionId }
                    ?.takeIf { it >= 0 }
        }
    return selectedMessageSubId
        ?: selectedSubscriptionId.takeIf { it >= 0 }
        ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
}

private fun dispatchConversationExit(
    handler: ((Long, String) -> Unit)?,
    threadId: Long,
    senderAddress: String,
    onClose: () -> Unit,
) {
    if (handler != null) {
        handler(threadId, senderAddress)
    } else {
        onClose()
    }
}

private fun isConversationSessionLocked(
    isAppLocked: Boolean,
    isVaultOwnedThread: Boolean,
    isPrivateVaultLocked: Boolean,
): Boolean = isAppLocked || (isVaultOwnedThread && isPrivateVaultLocked)

private fun dispatchConversationForward(
    callbacks: ConversationHostCallbacks,
    body: String,
    attachmentUris: List<String>,
    onOpenRecentForwardSheet: (PendingForwardPayload) -> Unit,
) {
    if (callbacks.onForwardToRecipients != null) {
        onOpenRecentForwardSheet(PendingForwardPayload(body = body, attachmentUris = attachmentUris))
    } else {
        callbacks.onForwardMessage(body, attachmentUris)
    }
}
