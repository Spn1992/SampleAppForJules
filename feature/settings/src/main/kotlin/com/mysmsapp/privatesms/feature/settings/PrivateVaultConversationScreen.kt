package com.mysmsapp.privatesms.feature.settings

import android.telephony.SubscriptionManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.JumpToLatestButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SensitiveSelectionContainer
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.enterToSendKeyEvent
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentMediaLabel
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentSize
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import kotlinx.coroutines.launch

private const val NEAR_BOTTOM_INDEX_THRESHOLD = 1

internal var onPrivateVaultConversationBubbleComposedForTest: ((Long) -> Unit)? = null

private enum class PrivateVaultConversationItemType {
    INBOUND,
    OUTBOUND,
    OUTBOUND_FAILED,
}

/**
 * Dedicated full-screen `FLAG_SECURE` Private Vault conversation view displaying chronological
 * inbound and outbound vaulted messages, timestamps, send/delivery status, encrypted MMS
 * attachments, and an inline encrypted SMS/MMS reply composer backed by vault-only SQLCipher
 * custody.
 */
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
fun PrivateVaultConversationScreen(
    thread: PrivateVaultThreadSummary,
    messages: List<PrivateVaultConversationItem>,
    isLoading: Boolean,
    draftText: String = "",
    onDraftChange: (String) -> Unit,
    isDefaultSmsApp: Boolean,
    activeSims: List<ActiveSimSlot>,
    selectedSubId: Int,
    onSelectSim: (Int) -> Unit,
    isSending: Boolean,
    retryingMessageIds: Set<Long>,
    onSendReply: () -> Unit,
    onRetryFailedMessage: (Long) -> Unit,
    onOpenMessageDetails: (MessageMetaRecord) -> Unit,
    onNavigateBack: () -> Unit,
    onUserInteraction: () -> Unit = {},
    onOpenPhotoPreview: ((List<VaultAttachmentMetadata>, Int) -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null,
    enterKeySendsMessage: Boolean = false,
    pendingAttachments: List<DraftMmsAttachment> = emptyList(),
    mmsBudget: MmsDraftBudgetState? = null,
    attachmentErrorMessage: String? = null,
    onDismissAttachmentError: (() -> Unit)? = null,
    onAttachVisualMediaClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    draftTextState: State<String>? = null,
) {
    FlagSecureScreenEffect(enabled = true)
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val fallbackDraftTextState = rememberUpdatedState(draftText)
    val effectiveDraftTextState = draftTextState ?: fallbackDraftTextState
    val latestOnUserInteraction by rememberUpdatedState(onUserInteraction)
    val latestOnRetryFailedMessage by rememberUpdatedState(onRetryFailedMessage)
    val latestOnOpenMessageDetails by rememberUpdatedState(onOpenMessageDetails)
    val reversedMessages = remember(messages) { messages.asReversed() }
    val latestMessage = reversedMessages.firstOrNull()
    val latestMessageId = latestMessage?.meta?.messageMetaId
    var previousLatestMessageId by remember(thread.threadKey) { mutableStateOf<Long?>(null) }
    var pendingScrollToLatestAfterSend by remember(thread.threadKey) { mutableStateOf(false) }
    var trackedUnseenInboundIds by remember(thread.threadKey) { mutableStateOf(emptySet<Long>()) }

    LaunchedEffect(thread.threadKey, latestMessageId, reversedMessages.size, isLoading) {
        if (isLoading || latestMessageId == null) {
            return@LaunchedEffect
        }
        val prevLatestId = previousLatestMessageId
        val newestChanged = prevLatestId != null && prevLatestId != latestMessageId
        if (newestChanged) {
            val isNearBottom =
                listState.firstVisibleItemIndex <= NEAR_BOTTOM_INDEX_THRESHOLD &&
                    !listState.isScrollInProgress
            val shouldScrollToLatest =
                isNearBottom || pendingScrollToLatestAfterSend || latestMessage.isOutbound
            if (shouldScrollToLatest) {
                listState.scrollToItem(0)
                trackedUnseenInboundIds = emptySet()
            } else {
                val newlyArrivedInboundIds =
                    collectNewlyArrivedVaultInboundIds(
                        reversedMessages = reversedMessages,
                        previousLatestId = prevLatestId,
                    )
                if (newlyArrivedInboundIds.isNotEmpty()) {
                    trackedUnseenInboundIds = trackedUnseenInboundIds + newlyArrivedInboundIds
                }
            }
            pendingScrollToLatestAfterSend = false
        }
        previousLatestMessageId = latestMessageId
    }

    LaunchedEffect(listState, thread.threadKey) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            Triple(
                layoutInfo.totalItemsCount,
                listState.canScrollBackward && listState.firstVisibleItemIndex > 0,
                layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Long }.toSet(),
            )
        }.collect { (totalItemsCount, isScrolledUp, visibleKeys) ->
            if (totalItemsCount <= 0 || trackedUnseenInboundIds.isEmpty()) return@collect
            if (!isScrolledUp) {
                trackedUnseenInboundIds = emptySet()
            } else if (visibleKeys.isNotEmpty()) {
                val remaining = trackedUnseenInboundIds - visibleKeys
                if (remaining.size != trackedUnseenInboundIds.size) {
                    trackedUnseenInboundIds = remaining
                }
            }
        }
    }

    val showJumpToLatest by remember(listState) {
        derivedStateOf {
            listState.layoutInfo.totalItemsCount > 0 && listState.canScrollBackward
        }
    }
    val unreadBelowViewportCount by remember(listState, reversedMessages) {
        derivedStateOf {
            countTrackedVaultUnseenBelowViewport(
                reversedMessages = reversedMessages,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                trackedUnseenIds = trackedUnseenInboundIds,
            )
        }
    }

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag("private_vault_conversation_screen"),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = {
            if (snackbarHostState != null) {
                SnackbarHost(hostState = snackbarHostState)
            }
        },
        topBar = {
            VaultTopBar(
                title = thread.displayTitle,
                onNavigateBack = {
                    onUserInteraction()
                    onNavigateBack()
                },
            )
        },
        bottomBar = {
            PrivateVaultReplyComposerBar(
                draftTextState = effectiveDraftTextState,
                onDraftChange = { updated ->
                    latestOnUserInteraction()
                    onDraftChange(updated)
                },
                isDefaultSmsApp = isDefaultSmsApp,
                hasReplyAddress = !thread.replyAddress.isNullOrBlank(),
                activeSims = activeSims,
                selectedSubId = selectedSubId,
                onSelectSim = { subId ->
                    onUserInteraction()
                    onSelectSim(subId)
                },
                isSending = isSending,
                enterKeySendsMessage = enterKeySendsMessage,
                pendingAttachments = pendingAttachments,
                mmsBudget = mmsBudget,
                attachmentErrorMessage = attachmentErrorMessage,
                onDismissAttachmentError = onDismissAttachmentError,
                onAttachVisualMediaClick =
                    onAttachVisualMediaClick?.let { handler ->
                        {
                            onUserInteraction()
                            handler()
                        }
                    },
                onAttachDocumentClick =
                    onAttachDocumentClick?.let { handler ->
                        {
                            onUserInteraction()
                            handler()
                        }
                    },
                onRemoveAttachment = { uri ->
                    onUserInteraction()
                    onRemoveAttachment(uri)
                },
                onSendReply = {
                    onUserInteraction()
                    pendingScrollToLatestAfterSend = true
                    trackedUnseenInboundIds = emptySet()
                    if (reversedMessages.isNotEmpty() && listState.canScrollBackward) {
                        coroutineScope.launch {
                            listState.animateScrollToItem(0)
                        }
                    }
                    onSendReply()
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            VaultConversationCustodyNoticeBanner(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            if (isLoading && messages.isEmpty()) {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Loading,
                    title = stringResource(R.string.private_vault_reader_loading),
                    message = stringResource(R.string.vault_detail_loading_body),
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("private_vault_conversation_loading"),
                )
            } else if (messages.isEmpty()) {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Empty,
                    title = stringResource(R.string.private_vault_conversation_empty_title),
                    message = stringResource(R.string.private_vault_conversation_empty_body),
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("private_vault_conversation_empty_state"),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        reverseLayout = true,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .testTag("private_vault_conversation_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(
                            items = reversedMessages,
                            key = { it.meta.messageMetaId },
                            contentType = { item ->
                                when {
                                    item.sendStatus == VaultMessageSendStatus.FAILED ->
                                        PrivateVaultConversationItemType.OUTBOUND_FAILED
                                    item.isOutbound -> PrivateVaultConversationItemType.OUTBOUND
                                    else -> PrivateVaultConversationItemType.INBOUND
                                }
                            },
                        ) { item ->
                            val messageMetaId = item.meta.messageMetaId
                            val latestItemMeta by rememberUpdatedState(item.meta)
                            val onRetryItem =
                                remember(messageMetaId) {
                                    {
                                        latestOnUserInteraction()
                                        latestOnRetryFailedMessage(messageMetaId)
                                    }
                                }
                            val onOpenItemDetails =
                                remember(messageMetaId) {
                                    {
                                        latestOnUserInteraction()
                                        latestOnOpenMessageDetails(latestItemMeta)
                                    }
                                }
                            PrivateVaultConversationBubble(
                                item = item,
                                isDefaultSmsApp = isDefaultSmsApp,
                                isRetrying = messageMetaId in retryingMessageIds,
                                onRetryFailedMessage = onRetryItem,
                                onOpenMessageDetails = onOpenItemDetails,
                                onOpenPhotoPreview = onOpenPhotoPreview,
                            )
                        }
                    }

                    if (showJumpToLatest) {
                        PrivateVaultJumpToLatestButton(
                            unreadCount = unreadBelowViewportCount,
                            onClick = {
                                onUserInteraction()
                                trackedUnseenInboundIds = emptySet()
                                coroutineScope.launch {
                                    listState.animateScrollToItem(0)
                                }
                            },
                            modifier =
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivateVaultJumpToLatestButton(
    unreadCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentDescription =
        if (unreadCount > 0) {
            pluralStringResource(
                id = R.plurals.private_vault_jump_to_latest_unread_cd,
                count = unreadCount,
                unreadCount,
            )
        } else {
            stringResource(R.string.private_vault_jump_to_latest_cd)
        }
    JumpToLatestButton(
        unreadCount = unreadCount,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier,
        buttonTestTag = "private_vault_jump_to_latest_button",
        badgeTestTag = "private_vault_jump_to_latest_badge",
    )
}

private fun collectNewlyArrivedVaultInboundIds(
    reversedMessages: List<PrivateVaultConversationItem>,
    previousLatestId: Long,
): List<Long> =
    reversedMessages
        .takeWhile { it.meta.messageMetaId != previousLatestId }
        .mapNotNull { item ->
            if (!item.isOutbound) item.meta.messageMetaId else null
        }

private fun countTrackedVaultUnseenBelowViewport(
    reversedMessages: List<PrivateVaultConversationItem>,
    firstVisibleItemIndex: Int,
    trackedUnseenIds: Set<Long>,
): Int {
    if (trackedUnseenIds.isEmpty()) return 0
    var count = 0
    for (index in reversedMessages.indices) {
        if (index >= firstVisibleItemIndex) break
        val item = reversedMessages[index]
        if (!item.isOutbound && item.meta.messageMetaId in trackedUnseenIds) {
            count += 1
        }
    }
    return count
}

@Composable
private fun VaultConversationCustodyNoticeBanner(modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("private_vault_conversation_custody_notice"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.private_vault_thread_custody_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
private fun PrivateVaultConversationBubble(
    item: PrivateVaultConversationItem,
    isDefaultSmsApp: Boolean,
    isRetrying: Boolean,
    onRetryFailedMessage: () -> Unit,
    onOpenMessageDetails: () -> Unit,
    onOpenPhotoPreview: ((List<VaultAttachmentMetadata>, Int) -> Unit)?,
) {
    onPrivateVaultConversationBubbleComposedForTest?.invoke(item.meta.messageMetaId)
    val context = LocalContext.current
    val extended = LocalPrivateSmsExtendedColors.current
    val isOutbound = item.isOutbound
    val isFailed = item.sendStatus == VaultMessageSendStatus.FAILED
    val bubbleContainerColor =
        when {
            isFailed -> MaterialTheme.colorScheme.errorContainer
            isOutbound -> MaterialTheme.colorScheme.primaryContainer
            else -> extended.surfaceLowest
        }
    val bubbleContentColor =
        when {
            isFailed -> MaterialTheme.colorScheme.onErrorContainer
            isOutbound -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurface
        }
    val bubbleShape =
        if (isOutbound) {
            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp)
        } else {
            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp)
        }
    val formattedTime =
        remember(context, item.timestampMillis) {
            formatVaultReaderTimestamp(context = context, timestampMillis = item.timestampMillis)
        }
    val senderLabel =
        if (isOutbound) {
            stringResource(R.string.private_vault_msg_sender_you)
        } else {
            item.meta.displayTitle.ifBlank { item.meta.address }
        }
    val detailsContentDescription =
        if (senderLabel.isNotBlank()) {
            stringResource(
                R.string.private_vault_msg_details_cd_format,
                senderLabel,
                formattedTime,
            )
        } else {
            stringResource(R.string.private_vault_msg_details_cd)
        }
    val previewablePhotos =
        remember(item.attachments) {
            item.attachments.filter { it.isPreviewableImage }
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("vault_thread_msg_${item.meta.messageMetaId}"),
        horizontalAlignment = if (isOutbound) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = bubbleShape,
            color = bubbleContainerColor,
            border =
                if (!isOutbound && !isFailed) {
                    BorderStroke(1.dp, extended.cardBorder)
                } else {
                    null
                },
            modifier = Modifier.widthIn(max = 312.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (!item.subject.isNullOrBlank()) {
                            Text(
                                text = stringResource(R.string.private_vault_reader_subject_format, item.subject),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = bubbleContentColor,
                            )
                        }
                        if (item.bodyText.isNotBlank()) {
                            SensitiveSelectionContainer(
                                isSensitive = true,
                                autoClearDelaySeconds = VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                                clipLabel = stringResource(R.string.private_vault_reader_copy_clip_label),
                            ) {
                                Text(
                                    text = item.bodyText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = bubbleContentColor,
                                )
                            }
                        } else if (item.attachments.isEmpty()) {
                            Text(
                                text = stringResource(R.string.private_vault_reader_no_text),
                                style = MaterialTheme.typography.bodySmall,
                                color = bubbleContentColor,
                            )
                        }
                    }
                    IconButton(
                        onClick = onOpenMessageDetails,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("vault_msg_details_btn_${item.meta.messageMetaId}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = detailsContentDescription,
                            tint = bubbleContentColor.copy(alpha = 0.8f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (item.attachments.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item.attachments.forEachIndexed { index, attachment ->
                            val photoIndex =
                                if (attachment.isPreviewableImage) {
                                    previewablePhotos.indexOf(attachment)
                                } else {
                                    -1
                                }
                            val canPreview = photoIndex >= 0 && onOpenPhotoPreview != null
                            val displayName =
                                attachment.displayName?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.private_vault_reader_attachment_unnamed)
                            val mediaLabel = localizedAttachmentMediaLabel(attachment.mimeType)
                            val sizeLabel =
                                attachment.byteSize?.let { localizedAttachmentSize(it) }
                                    ?: stringResource(R.string.private_vault_reader_attachment_size_unknown)
                            val attachmentSummary =
                                stringResource(
                                    R.string.private_vault_reader_attachment_item_format,
                                    displayName,
                                    mediaLabel,
                                    sizeLabel,
                                )
                            val previewActionLabel =
                                stringResource(
                                    R.string.private_vault_reader_attachment_preview_cd,
                                    displayName,
                                )
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .then(
                                            if (canPreview) {
                                                Modifier.clickable(
                                                    role = Role.Button,
                                                    onClickLabel = previewActionLabel,
                                                ) {
                                                    onOpenPhotoPreview?.invoke(previewablePhotos, photoIndex)
                                                }
                                            } else {
                                                Modifier
                                            },
                                        ).testTag("vault_thread_attachment_${item.meta.messageMetaId}_$index"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Image,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = attachmentSummary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        if (canPreview) {
                                            Text(
                                                text = stringResource(R.string.private_vault_reader_attachment_preview_hint),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formattedTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = bubbleContentColor.copy(alpha = 0.78f),
                    )
                    if (isOutbound) {
                        val statusLabel =
                            when (item.sendStatus) {
                                VaultMessageSendStatus.SENDING ->
                                    stringResource(R.string.private_vault_msg_status_sending)
                                VaultMessageSendStatus.SENT ->
                                    stringResource(R.string.private_vault_msg_status_sent)
                                VaultMessageSendStatus.DELIVERED ->
                                    stringResource(R.string.private_vault_msg_status_delivered)
                                VaultMessageSendStatus.FAILED ->
                                    stringResource(R.string.private_vault_msg_status_failed)
                                VaultMessageSendStatus.INBOUND -> ""
                            }
                        if (statusLabel.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier =
                                    Modifier
                                        .semantics {
                                            if (isFailed) {
                                                liveRegion = LiveRegionMode.Polite
                                            }
                                        }.testTag("vault_msg_status_${item.meta.messageMetaId}"),
                            ) {
                                if (isFailed) {
                                    Icon(
                                        imageVector = Icons.Outlined.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isFailed) FontWeight.SemiBold else FontWeight.Normal,
                                    color =
                                        if (isFailed) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            bubbleContentColor.copy(alpha = 0.85f)
                                        },
                                )
                            }
                        }
                    }
                }

                if (isFailed) {
                    val failureReasonText =
                        remember(context, item.failureDetails) {
                            resolveVaultSmsFailureDetailsMessage(context, item.failureDetails)
                        }
                    if (!failureReasonText.isNullOrBlank()) {
                        Text(
                            text = failureReasonText,
                            style = MaterialTheme.typography.bodySmall,
                            color = bubbleContentColor,
                            modifier =
                                Modifier
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .testTag("vault_msg_failure_reason_${item.meta.messageMetaId}"),
                        )
                    }
                    val retryContentDescription =
                        if (isRetrying) {
                            stringResource(
                                R.string.private_vault_msg_retrying_cd_format,
                                senderLabel,
                                formattedTime,
                            )
                        } else {
                            stringResource(
                                R.string.private_vault_msg_retry_cd_format,
                                senderLabel,
                                formattedTime,
                            )
                        }
                    TextButton(
                        onClick = onRetryFailedMessage,
                        enabled = isDefaultSmsApp && !isRetrying,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = retryContentDescription }
                                .testTag("vault_retry_btn_${item.meta.messageMetaId}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text =
                                if (isRetrying) {
                                    stringResource(R.string.private_vault_msg_retrying_cta)
                                } else {
                                    stringResource(R.string.private_vault_msg_retry_cta)
                                },
                        )
                    }
                }
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun PrivateVaultReplyComposerBar(
    draftTextState: State<String>,
    onDraftChange: (String) -> Unit,
    isDefaultSmsApp: Boolean,
    hasReplyAddress: Boolean,
    activeSims: List<ActiveSimSlot>,
    selectedSubId: Int,
    onSelectSim: (Int) -> Unit,
    isSending: Boolean,
    enterKeySendsMessage: Boolean = false,
    pendingAttachments: List<DraftMmsAttachment> = emptyList(),
    mmsBudget: MmsDraftBudgetState? = null,
    attachmentErrorMessage: String? = null,
    onDismissAttachmentError: (() -> Unit)? = null,
    onAttachVisualMediaClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
    onSendReply: () -> Unit,
) {
    val draftText = draftTextState.value
    val segmentMetrics = remember(draftText) { SmsSegmentCounter.calculate(draftText) }
    val effectiveSelectedSubId =
        if (selectedSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
            activeSims.any { it.subscriptionId == selectedSubId }
        ) {
            selectedSubId
        } else {
            activeSims.firstOrNull { it.isDefaultSms }?.subscriptionId
                ?: activeSims.firstOrNull()?.subscriptionId
                ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
    val hasAttachments = pendingAttachments.isNotEmpty()
    val overCarrierLimit = mmsBudget?.isOverBudget == true
    val canCompose = isDefaultSmsApp && hasReplyAddress && !isSending
    val canSend = canCompose && (draftText.isNotBlank() || hasAttachments) && !overCarrierLimit

    Surface(
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
        modifier =
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .testTag("private_vault_composer"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!isDefaultSmsApp) {
                AccessibleStatusBanner(
                    message = stringResource(R.string.private_vault_composer_default_sms_required),
                    severity = AccessibleStatusBannerSeverity.Warning,
                    modifier = Modifier.testTag("vault_composer_default_sms_banner"),
                )
            }

            if (!hasReplyAddress) {
                AccessibleStatusBanner(
                    message = stringResource(R.string.private_vault_composer_single_sms_recipient_required),
                    severity = AccessibleStatusBannerSeverity.Info,
                    modifier = Modifier.testTag("vault_composer_reply_unsupported_banner"),
                )
            }

            if (!attachmentErrorMessage.isNullOrBlank()) {
                AccessibleStatusBanner(
                    message = attachmentErrorMessage,
                    severity = AccessibleStatusBannerSeverity.Error,
                    trailingContent =
                        onDismissAttachmentError?.let { dismiss ->
                            {
                                IconButton(
                                    onClick = dismiss,
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("vault_composer_attachment_error_dismiss_btn"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.vault_banner_dismiss_cd),
                                    )
                                }
                            }
                        },
                    modifier = Modifier.testTag("vault_composer_attachment_error_banner"),
                )
            }

            if (activeSims.isNotEmpty()) {
                PrivateSmsSingleSelectChipGroup(
                    layout = SingleSelectChipLayout.FlowWrap,
                    groupModifier = Modifier.testTag("vault_composer_sim_selector"),
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 8.dp,
                ) {
                    activeSims.forEach { sim ->
                        RadioChip(
                            selected = sim.subscriptionId == effectiveSelectedSubId,
                            onClick = { onSelectSim(sim.subscriptionId) },
                            enabled = canCompose,
                            label = { Text(text = sim.chipLabel) },
                            modifier = Modifier.testTag("vault_sim_chip_${sim.subscriptionId}"),
                        )
                    }
                }
            }

            if (hasAttachments) {
                VaultStagedAttachmentChipsRow(
                    attachments = pendingAttachments,
                    enabled = canCompose,
                    onRemoveAttachment = onRemoveAttachment,
                )
            }

            val fontScale = LocalDensity.current.fontScale
            val attachMediaButton: @Composable () -> Unit = {
                if (onAttachVisualMediaClick != null) {
                    IconButton(
                        onClick = onAttachVisualMediaClick,
                        enabled = canCompose,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("vault_composer_attach_media_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Image,
                            contentDescription = stringResource(R.string.private_vault_composer_attach_media_cd),
                        )
                    }
                }
            }
            val attachDocumentButton: @Composable () -> Unit = {
                if (onAttachDocumentClick != null) {
                    IconButton(
                        onClick = onAttachDocumentClick,
                        enabled = canCompose,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("vault_composer_attach_document_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AttachFile,
                            contentDescription = stringResource(R.string.private_vault_composer_attach_document_cd),
                        )
                    }
                }
            }
            val composerInputField: @Composable (Modifier) -> Unit = { inputModifier ->
                PrivateSmsLabeledTextField(
                    value = draftText,
                    onValueChange = onDraftChange,
                    label = stringResource(R.string.private_vault_composer_placeholder),
                    enabled = canCompose,
                    maxLines = 4,
                    keyboardOptions = vaultComposerKeyboardOptions(enterKeySendsMessage),
                    keyboardActions =
                        vaultComposerKeyboardActions(
                            enterKeySendsMessage = enterKeySendsMessage,
                            canSend = canSend,
                            onSendReply = onSendReply,
                        ),
                    modifier =
                        inputModifier
                            .enterToSendKeyEvent(
                                enabled = enterKeySendsMessage,
                                canSend = canSend,
                                onSendClick = onSendReply,
                            ).testTag("vault_composer_input"),
                )
            }
            val sendButton: @Composable () -> Unit = {
                FilledIconButton(
                    onClick = onSendReply,
                    enabled = canSend,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("vault_composer_send_btn"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.private_vault_composer_send_cd),
                    )
                }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val shouldReflow =
                    shouldReflowAdaptiveLayout(
                        maxWidth = maxWidth,
                        fontScale = fontScale,
                    )
                if (shouldReflow) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        composerInputField(Modifier.fillMaxWidth())
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            attachMediaButton()
                            attachDocumentButton()
                            sendButton()
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        attachMediaButton()
                        attachDocumentButton()
                        composerInputField(Modifier.weight(1f))
                        sendButton()
                    }
                }
            }

            if (hasAttachments && mmsBudget != null) {
                val usedLabel = MmsDraftBudgetState.formatKiB(mmsBudget.estimatedTotalBytes)
                val maxLabel = MmsDraftBudgetState.formatKiB(mmsBudget.maxMessageSizeBytes)
                val budgetText =
                    if (mmsBudget.isOverBudget) {
                        stringResource(
                            R.string.private_vault_composer_mms_budget_over_limit_format,
                            usedLabel,
                            maxLabel,
                        )
                    } else {
                        stringResource(
                            R.string.private_vault_composer_mms_budget_format,
                            usedLabel,
                            maxLabel,
                        )
                    }
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = budgetText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (mmsBudget.isOverBudget) FontWeight.SemiBold else FontWeight.Normal,
                        color =
                            if (mmsBudget.isOverBudget) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("vault_composer_mms_budget"),
                    )
                }
            } else if (draftText.isNotEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = segmentMetrics.formatUserSummary(includeRemaining = true),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("vault_composer_char_counter"),
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultStagedAttachmentChipsRow(
    attachments: List<DraftMmsAttachment>,
    enabled: Boolean,
    onRemoveAttachment: (String) -> Unit,
) {
    val expandForLargeText = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("vault_composer_attachments_row"),
    ) {
        attachments.forEachIndexed { index, attachment ->
            val mediaLabel = localizedAttachmentMediaLabel(attachment.contentType)
            val removeCd =
                stringResource(
                    R.string.private_vault_composer_remove_attachment_cd,
                    attachment.displayName,
                )
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.testTag("vault_composer_attachment_chip_$index"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(start = 10.dp, end = 2.dp),
                ) {
                    val textColumnModifier =
                        if (expandForLargeText) {
                            Modifier
                                .weight(1f, fill = false)
                                .padding(vertical = 6.dp)
                        } else {
                            Modifier
                                .widthIn(max = 180.dp)
                                .padding(vertical = 6.dp)
                        }
                    val textMaxLines = if (expandForLargeText) Int.MAX_VALUE else 1
                    Column(
                        modifier = textColumnModifier,
                    ) {
                        Text(
                            text = attachment.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = textMaxLines,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = mediaLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = textMaxLines,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { onRemoveAttachment(attachment.uri) },
                        enabled = enabled,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("vault_composer_remove_attachment_$index"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = removeCd,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun vaultComposerKeyboardOptions(enterKeySendsMessage: Boolean): KeyboardOptions =
    if (enterKeySendsMessage) {
        KeyboardOptions(imeAction = ImeAction.Send)
    } else {
        KeyboardOptions.Default
    }

private fun vaultComposerKeyboardActions(
    enterKeySendsMessage: Boolean,
    canSend: Boolean,
    onSendReply: () -> Unit,
): KeyboardActions =
    if (enterKeySendsMessage) {
        KeyboardActions(
            onSend = {
                if (canSend) {
                    onSendReply()
                }
            },
        )
    } else {
        KeyboardActions.Default
    }
