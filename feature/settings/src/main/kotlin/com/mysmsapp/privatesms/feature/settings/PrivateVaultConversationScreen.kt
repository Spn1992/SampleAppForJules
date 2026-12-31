@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import android.telephony.SubscriptionManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.common.SmsSegmentWarningLevel
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.common.resolveSmsSegmentWarningLevel
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.JumpToLatestButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SearchFilterBackHandler
import com.mysmsapp.privatesms.core.designsystem.component.SignaturePreviewRow
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.enterToSendKeyEvent
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.localizedAttachmentMediaLabel
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsEncoding
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NEAR_BOTTOM_INDEX_THRESHOLD = 1

internal var onPrivateVaultConversationBubbleComposedForTest: ((Long) -> Unit)? = null

private const val VAULT_JUMP_HIGHLIGHT_DURATION_MS = 1_500L
private const val VAULT_JUMP_HIGHLIGHT_ANIMATION_MS = 250
internal const val VAULT_SMS_SEGMENT_LOW_REMAINING_THRESHOLD = 20

private enum class PrivateVaultConversationItemType {
    INBOUND,
    OUTBOUND,
    OUTBOUND_FAILED,
    DAY_HEADER,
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
    onDeleteFailedMessage: ((Long) -> Unit)? = null,
    onOpenPhotoPreview: ((List<VaultAttachmentMetadata>, Int) -> Unit)? = null,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)? = null,
    onDecodeVaultImage: (suspend (EncryptedAttachmentMetadata, Int) -> DecodedVaultBitmap?)? = null,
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
    searchDebounceMs: Long = VAULT_SEARCH_DEBOUNCE_MS,
    searchDispatcher: CoroutineDispatcher = Dispatchers.Default,
    isVaultUnlocked: Boolean = true,
    selectionClearNonce: Int = 0,
    onCopySelectedText: ((String) -> ClipboardCopyResult)? = null,
    onMoveSelectedMessagesToTrash: ((List<Long>) -> Unit)? = null,
    onUnvaultSelectedMessages: ((List<Long>) -> Unit)? = null,
    onExportSelectedMessages: ((List<PrivateVaultConversationItem>, VaultSelectionExportFormat) -> Unit)? = null,
    simpleCharactersEnabled: Boolean = false,
    activeSignature: String? = null,
    isSignatureHiddenForSession: Boolean = false,
    onToggleSignatureHiddenForSession: ((Boolean) -> Unit)? = null,
    onLockVaultNow: (() -> Unit)? = null,
) {
    FlagSecureScreenEffect(enabled = true)
    val context = LocalContext.current
    val accessibilityManager = LocalAccessibilityManager.current
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val fallbackDraftTextState = rememberUpdatedState(draftText)
    val effectiveDraftTextState = draftTextState ?: fallbackDraftTextState
    val latestOnUserInteraction by rememberUpdatedState(onUserInteraction)
    val latestOnDraftChange by rememberUpdatedState(onDraftChange)
    val latestOnRetryFailedMessage by rememberUpdatedState(onRetryFailedMessage)
    val effectiveOnDeleteFailedMessage =
        onDeleteFailedMessage
            ?: onMoveSelectedMessagesToTrash?.let { onTrash -> { id: Long -> onTrash(listOf(id)) } }
    val latestOnDeleteFailedMessage by rememberUpdatedState(effectiveOnDeleteFailedMessage)
    val latestOnOpenMessageDetails by rememberUpdatedState(onOpenMessageDetails)
    val latestOnCopySelectedText by rememberUpdatedState(onCopySelectedText)
    val locale = LocalLocale.current.platformLocale
    val todayLabel = stringResource(R.string.private_vault_date_today)
    val yesterdayLabel = stringResource(R.string.private_vault_date_yesterday)
    val youSenderLabel = stringResource(R.string.private_vault_msg_sender_you)
    val copyClipLabel = stringResource(R.string.private_vault_reader_copy_clip_label)
    val copySuccessMessage =
        stringResource(R.string.private_vault_reader_copy_success, VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS)
    val copyFailedMessage = stringResource(R.string.private_vault_reader_copy_failed)
    val reversedMessages = remember(messages) { messages.asReversed() }
    val reversedTimeline =
        remember(messages, locale, todayLabel, yesterdayLabel) {
            buildPrivateVaultReversedTimeline(
                messages = messages,
                dateConfig =
                    VaultTimelineDateConfig(
                        locale = locale,
                        todayLabel = todayLabel,
                        yesterdayLabel = yesterdayLabel,
                    ),
            )
        }
    val timelineIndexByMessageId =
        remember(reversedTimeline) {
            buildVaultTimelineIndexByMessageId(reversedTimeline)
        }
    val latestMessage = reversedMessages.firstOrNull()
    val latestMessageId = latestMessage?.meta?.messageMetaId
    var previousLatestMessageId by remember(thread.threadKey) { mutableStateOf<Long?>(null) }
    var pendingScrollToLatestAfterSend by remember(thread.threadKey) { mutableStateOf(false) }
    var trackedUnseenInboundIds by remember(thread.threadKey) { mutableStateOf(emptySet<Long>()) }

    // In-memory only (never rememberSaveable) and keyed per thread so closing search,
    // switching threads, exiting the conversation, or locking the vault clears all state.
    var isSearchOpen by remember(thread.threadKey) { mutableStateOf(false) }
    var searchQuery by remember(thread.threadKey) { mutableStateOf("") }
    var searchMatchIds by remember(thread.threadKey) { mutableStateOf<List<Long>>(emptyList()) }
    var activeMatchMessageId by remember(thread.threadKey) { mutableStateOf<Long?>(null) }
    var searchJumpNonce by remember(thread.threadKey) { mutableIntStateOf(0) }
    var completedSearchQuery by remember(thread.threadKey) { mutableStateOf("") }
    // In-memory only (never rememberSaveable) multi-select state keyed to thread.threadKey.
    var isMultiSelectMode by remember(thread.threadKey) { mutableStateOf(false) }
    var selectedMessageIds by remember(thread.threadKey) { mutableStateOf<Set<Long>>(emptySet()) }
    var copyFeedback by remember(thread.threadKey) {
        mutableStateOf<Pair<String, AccessibleStatusBannerSeverity>?>(null)
    }
    var pendingExportMessages by remember(thread.threadKey) {
        mutableStateOf<List<PrivateVaultConversationItem>>(emptyList())
    }
    // In-memory only (never rememberSaveable) thread gallery & fallback lightbox state.
    var isGalleryOpen by remember(thread.threadKey) { mutableStateOf(false) }
    var internalLightboxPhotos by remember(thread.threadKey) {
        mutableStateOf<List<VaultAttachmentMetadata>>(emptyList())
    }
    var internalLightboxInitialIndex by remember(thread.threadKey) { mutableIntStateOf(0) }
    var highlightedMessageMetaId by remember(thread.threadKey) { mutableStateOf<Long?>(null) }
    var highlightPulseNonce by remember(thread.threadKey) { mutableIntStateOf(0) }

    val clearSearchState = {
        isSearchOpen = false
        searchQuery = ""
        searchMatchIds = emptyList()
        activeMatchMessageId = null
        completedSearchQuery = ""
    }
    val clearMultiSelectState = {
        isMultiSelectMode = false
        selectedMessageIds = emptySet()
        pendingExportMessages = emptyList()
    }
    val enterMultiSelectMode: (Long?) -> Unit = { initialMessageId ->
        latestOnUserInteraction()
        clearSearchState()
        isMultiSelectMode = true
        if (initialMessageId != null) {
            selectedMessageIds = selectedMessageIds + initialMessageId
        }
    }
    val toggleMessageSelection: (Long) -> Unit = { messageMetaId ->
        latestOnUserInteraction()
        selectedMessageIds =
            if (messageMetaId in selectedMessageIds) {
                selectedMessageIds - messageMetaId
            } else {
                selectedMessageIds + messageMetaId
            }
    }

    LaunchedEffect(isVaultUnlocked) {
        if (!isVaultUnlocked) {
            clearMultiSelectState()
            clearSearchState()
            isGalleryOpen = false
            internalLightboxPhotos = emptyList()
            internalLightboxInitialIndex = 0
            highlightedMessageMetaId = null
            copyFeedback = null
        }
    }
    LaunchedEffect(highlightedMessageMetaId, highlightPulseNonce) {
        if (highlightedMessageMetaId != null) {
            delay(VAULT_JUMP_HIGHLIGHT_DURATION_MS)
            highlightedMessageMetaId = null
        }
    }
    LaunchedEffect(selectionClearNonce) {
        if (selectionClearNonce > 0) {
            clearMultiSelectState()
        }
    }
    LaunchedEffect(messages) {
        val validIds = messages.mapTo(HashSet()) { it.meta.messageMetaId }
        val pruned = selectedMessageIds.intersect(validIds)
        if (pruned.size != selectedMessageIds.size) {
            selectedMessageIds = pruned
        }
        if (messages.isEmpty()) {
            if (isMultiSelectMode) {
                clearMultiSelectState()
            }
            isGalleryOpen = false
        }
    }
    LaunchedEffect(copyFeedback, accessibilityManager) {
        val autoDismissMillis =
            copyFeedback?.let { (_, severity) ->
                PrivateVaultReaderCopyFeedbackHelper.resolveAutoDismissMillis(
                    severity = severity,
                    accessibilityManager = accessibilityManager,
                )
            } ?: return@LaunchedEffect
        delay(autoDismissMillis)
        copyFeedback = null
    }
    val trimmedSearchQuery = searchQuery.trim()
    val isSearchPending =
        isSearchOpen && trimmedSearchQuery.isNotEmpty() && completedSearchQuery != trimmedSearchQuery

    LaunchedEffect(isSearchOpen, thread.threadKey, messages, searchQuery, searchDebounceMs, searchDispatcher) {
        if (!isSearchOpen || trimmedSearchQuery.isEmpty()) {
            searchMatchIds = emptyList()
            activeMatchMessageId = null
            completedSearchQuery = ""
            return@LaunchedEffect
        }
        val queryChanged = completedSearchQuery != trimmedSearchQuery
        if (searchDebounceMs > 0L) {
            delay(searchDebounceMs)
        }
        val computedMatches =
            withContext(searchDispatcher) {
                computePrivateVaultSearchMatchIds(messages, searchQuery)
            }
        searchMatchIds = computedMatches
        completedSearchQuery = trimmedSearchQuery
        if (computedMatches.isEmpty()) {
            activeMatchMessageId = null
        } else if (queryChanged) {
            activeMatchMessageId = computedMatches.last()
            searchJumpNonce += 1
        } else if (activeMatchMessageId == null || activeMatchMessageId !in computedMatches) {
            activeMatchMessageId = computedMatches.last()
        }
    }

    val resolvedActiveMatchIndex =
        if (!isSearchOpen || searchMatchIds.isEmpty()) {
            -1
        } else {
            searchMatchIds.indexOf(activeMatchMessageId)
        }
    val resolvedActiveMatchMessageId =
        if (isSearchOpen && resolvedActiveMatchIndex in searchMatchIds.indices) {
            searchMatchIds[resolvedActiveMatchIndex]
        } else {
            null
        }
    val activeHighlightQuery =
        if (isSearchOpen && completedSearchQuery.isNotBlank()) {
            completedSearchQuery
        } else {
            ""
        }

    val latestTimelineIndexByMessageId by rememberUpdatedState(timelineIndexByMessageId)
    LaunchedEffect(isSearchOpen, resolvedActiveMatchMessageId, searchJumpNonce) {
        if (!isSearchOpen || resolvedActiveMatchMessageId == null) return@LaunchedEffect
        val targetIndex = latestTimelineIndexByMessageId[resolvedActiveMatchMessageId] ?: -1
        if (targetIndex >= 0) {
            listState.animateScrollToItem(targetIndex)
        }
    }

    SearchFilterBackHandler(
        hasActiveQuery = isSearchOpen && searchQuery.isNotEmpty(),
        hasActiveFilters = isSearchOpen,
        onClearQuery = {
            onUserInteraction()
            searchQuery = ""
            searchMatchIds = emptyList()
            activeMatchMessageId = null
            completedSearchQuery = ""
        },
        onClearFilters = {
            onUserInteraction()
            clearSearchState()
        },
    )
    BackHandler(enabled = isMultiSelectMode) {
        onUserInteraction()
        clearMultiSelectState()
    }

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
    val unreadBelowViewportCount by remember(listState, reversedTimeline) {
        derivedStateOf {
            countTrackedVaultUnseenBelowViewport(
                reversedTimeline = reversedTimeline,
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
            if (isMultiSelectMode) {
                val allSelected = messages.isNotEmpty() && selectedMessageIds.size >= messages.size
                PrivateVaultConversationMultiSelectTopBar(
                    selectedCount = selectedMessageIds.size,
                    totalCount = messages.size,
                    callbacks =
                        VaultConversationMultiSelectCallbacks(
                            onClose = {
                                onUserInteraction()
                                clearMultiSelectState()
                            },
                            onToggleSelectAll = {
                                onUserInteraction()
                                selectedMessageIds =
                                    if (allSelected) {
                                        emptySet()
                                    } else {
                                        messages.mapTo(LinkedHashSet()) { it.meta.messageMetaId }
                                    }
                            },
                            onCopySelected = {
                                val selectedItems = messages.filter { it.meta.messageMetaId in selectedMessageIds }
                                if (selectedItems.isNotEmpty()) {
                                    onUserInteraction()
                                    val formatted =
                                        formatVaultMessagesForClipboard(
                                            context = context,
                                            messages = selectedItems,
                                            youLabel = youSenderLabel,
                                            locale = locale,
                                        )
                                    val customCopier = latestOnCopySelectedText
                                    val result =
                                        if (customCopier != null) {
                                            customCopier(formatted)
                                        } else {
                                            SensitiveClipboardCopier.copyTextWithResult(
                                                context = context,
                                                label = copyClipLabel,
                                                text = formatted,
                                                isSensitive = true,
                                                autoClearDelaySeconds = VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                                            )
                                        }
                                    copyFeedback =
                                        if (result.isSuccess) {
                                            clearMultiSelectState()
                                            copySuccessMessage to AccessibleStatusBannerSeverity.Info
                                        } else {
                                            copyFailedMessage to AccessibleStatusBannerSeverity.Error
                                        }
                                }
                            },
                            onExportSelected =
                                onExportSelectedMessages?.let {
                                    {
                                        val selectedItems =
                                            messages.filter { it.meta.messageMetaId in selectedMessageIds }
                                        if (selectedItems.isNotEmpty()) {
                                            onUserInteraction()
                                            pendingExportMessages = selectedItems
                                        }
                                    }
                                },
                            onUnvaultSelected =
                                onUnvaultSelectedMessages?.let { onUnvault ->
                                    {
                                        val selectedIds =
                                            messages
                                                .filter { it.meta.messageMetaId in selectedMessageIds }
                                                .map { it.meta.messageMetaId }
                                        if (selectedIds.isNotEmpty()) {
                                            onUserInteraction()
                                            onUnvault(selectedIds)
                                        }
                                    }
                                },
                            onMoveSelectedToTrash =
                                onMoveSelectedMessagesToTrash?.let { onTrash ->
                                    {
                                        val selectedIds =
                                            messages
                                                .filter { it.meta.messageMetaId in selectedMessageIds }
                                                .map { it.meta.messageMetaId }
                                        if (selectedIds.isNotEmpty()) {
                                            onUserInteraction()
                                            onTrash(selectedIds)
                                            clearMultiSelectState()
                                        }
                                    }
                                },
                        ),
                )
            } else if (isSearchOpen) {
                PrivateVaultConversationSearchTopBar(
                    query = searchQuery,
                    matchCount = searchMatchIds.size,
                    activeMatchIndex = resolvedActiveMatchIndex,
                    isSearchPending = isSearchPending,
                    onQueryChange = { updated ->
                        onUserInteraction()
                        searchQuery = updated
                    },
                    onCloseClick = {
                        onUserInteraction()
                        clearSearchState()
                    },
                    onPreviousMatchClick = {
                        onUserInteraction()
                        val nextIndex =
                            stepPrivateVaultSearchMatchIndex(
                                currentIndex = resolvedActiveMatchIndex,
                                matchCount = searchMatchIds.size,
                                forward = false,
                            )
                        activeMatchMessageId = searchMatchIds.getOrNull(nextIndex)
                        searchJumpNonce += 1
                    },
                    onNextMatchClick = {
                        onUserInteraction()
                        val nextIndex =
                            stepPrivateVaultSearchMatchIndex(
                                currentIndex = resolvedActiveMatchIndex,
                                matchCount = searchMatchIds.size,
                                forward = true,
                            )
                        activeMatchMessageId = searchMatchIds.getOrNull(nextIndex)
                        searchJumpNonce += 1
                    },
                )
            } else {
                VaultTopBar(
                    title = thread.displayTitle,
                    onNavigateBack = {
                        onUserInteraction()
                        onNavigateBack()
                    },
                    trailingAction = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (messages.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        onUserInteraction()
                                        clearMultiSelectState()
                                        clearSearchState()
                                        isGalleryOpen = true
                                    },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("vault_thread_gallery_btn"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PhotoLibrary,
                                        contentDescription =
                                            stringResource(R.string.private_vault_thread_gallery_open_cd),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                IconButton(
                                    onClick = { enterMultiSelectMode(null) },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("vault_thread_select_btn"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Checklist,
                                        contentDescription = stringResource(R.string.private_vault_thread_select_open_cd),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    onUserInteraction()
                                    clearMultiSelectState()
                                    isSearchOpen = true
                                },
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("vault_thread_search_btn"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = stringResource(R.string.private_vault_thread_search_open_cd),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            if (isVaultUnlocked && onLockVaultNow != null) {
                                IconButton(
                                    onClick = onLockVaultNow,
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("vault_thread_lock_now_btn"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Lock,
                                        contentDescription = stringResource(R.string.private_vault_lock_now_cd),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    },
                )
            }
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
                simpleCharactersEnabled = simpleCharactersEnabled,
                activeSignature = activeSignature,
                isSignatureHiddenForSession = isSignatureHiddenForSession,
                onToggleSignatureHiddenForSession =
                    onToggleSignatureHiddenForSession?.let { toggle ->
                        { hidden ->
                            onUserInteraction()
                            toggle(hidden)
                        }
                    },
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
            if (copyFeedback != null) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    PrivateVaultReaderCopyFeedbackHelper.Banner(
                        feedback = copyFeedback,
                        onDismiss = {
                            onUserInteraction()
                            copyFeedback = null
                        },
                    )
                }
            }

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
                            items = reversedTimeline,
                            key = { it.stableKey },
                            contentType = { entry ->
                                when (entry) {
                                    is PrivateVaultTimelineItem.DayHeader ->
                                        PrivateVaultConversationItemType.DAY_HEADER
                                    is PrivateVaultTimelineItem.Message ->
                                        when {
                                            entry.item.sendStatus == VaultMessageSendStatus.FAILED ->
                                                PrivateVaultConversationItemType.OUTBOUND_FAILED
                                            entry.item.isOutbound -> PrivateVaultConversationItemType.OUTBOUND
                                            else -> PrivateVaultConversationItemType.INBOUND
                                        }
                                }
                            },
                        ) { entry ->
                            when (entry) {
                                is PrivateVaultTimelineItem.DayHeader -> {
                                    PrivateVaultDateHeaderPill(
                                        label = entry.label,
                                        dateKey = entry.dateKey,
                                    )
                                }
                                is PrivateVaultTimelineItem.Message -> {
                                    val item = entry.item
                                    val messageMetaId = item.meta.messageMetaId
                                    val latestItemMeta by rememberUpdatedState(item.meta)
                                    val latestItemBodyText by rememberUpdatedState(item.bodyText)
                                    val onRetryItem =
                                        remember(messageMetaId) {
                                            {
                                                latestOnUserInteraction()
                                                latestOnRetryFailedMessage(messageMetaId)
                                            }
                                        }
                                    val onEditItemInComposer =
                                        remember(messageMetaId) {
                                            {
                                                latestOnUserInteraction()
                                                val mergedDraft =
                                                    mergeRestoredVaultDraft(
                                                        currentDraft = effectiveDraftTextState.value,
                                                        restoredBody = latestItemBodyText,
                                                    )
                                                latestOnDraftChange(mergedDraft)
                                            }
                                        }
                                    val onDeleteFailedItem: (() -> Unit)? =
                                        remember(messageMetaId, effectiveOnDeleteFailedMessage != null) {
                                            if (effectiveOnDeleteFailedMessage != null) {
                                                {
                                                    latestOnUserInteraction()
                                                    latestOnDeleteFailedMessage?.invoke(messageMetaId)
                                                }
                                            } else {
                                                null
                                            }
                                        }
                                    val onOpenItemDetails =
                                        remember(messageMetaId) {
                                            {
                                                latestOnUserInteraction()
                                                latestOnOpenMessageDetails(latestItemMeta)
                                            }
                                        }
                                    val onEnterItemMultiSelect =
                                        remember(messageMetaId) {
                                            { enterMultiSelectMode(messageMetaId) }
                                        }
                                    val onToggleItemSelect =
                                        remember(messageMetaId) {
                                            { toggleMessageSelection(messageMetaId) }
                                        }
                                    PrivateVaultConversationBubble(
                                        item = item,
                                        isDefaultSmsApp = isDefaultSmsApp,
                                        isRetrying = messageMetaId in retryingMessageIds,
                                        isActiveSearchMatch = messageMetaId == resolvedActiveMatchMessageId,
                                        isJumpHighlighted = messageMetaId == highlightedMessageMetaId,
                                        searchHighlightQuery = activeHighlightQuery,
                                        isMultiSelectMode = isMultiSelectMode,
                                        isSelected = messageMetaId in selectedMessageIds,
                                        onEnterMultiSelect = onEnterItemMultiSelect,
                                        onToggleSelect = onToggleItemSelect,
                                        onRetryFailedMessage = onRetryItem,
                                        onEditFailedInComposer = onEditItemInComposer,
                                        onDeleteFailedMessage = onDeleteFailedItem,
                                        onOpenMessageDetails = onOpenItemDetails,
                                        onUserInteraction = latestOnUserInteraction,
                                        onOpenPhotoPreview = onOpenPhotoPreview,
                                        onLoadVaultThumbnail = onLoadVaultThumbnail,
                                    )
                                }
                            }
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

    if (isVaultUnlocked && pendingExportMessages.isNotEmpty() && onExportSelectedMessages != null) {
        val messagesToExport = pendingExportMessages
        PrivateVaultExportConfirmDialog(
            selectedCount = messagesToExport.size,
            onDismiss = {
                onUserInteraction()
                pendingExportMessages = emptyList()
            },
            onConfirm = { format ->
                onUserInteraction()
                pendingExportMessages = emptyList()
                onExportSelectedMessages(messagesToExport, format)
            },
        )
    }

    if (isVaultUnlocked && isGalleryOpen) {
        val onOpenGalleryPhoto: ((List<VaultAttachmentMetadata>, Int) -> Unit)? =
            when {
                onOpenPhotoPreview != null -> onOpenPhotoPreview
                onDecodeVaultImage != null -> { photos, initialIndex ->
                    internalLightboxPhotos = photos
                    internalLightboxInitialIndex = initialIndex
                }
                else -> null
            }
        PrivateVaultThreadGalleryDialog(
            threadKey = thread.threadKey,
            threadTitle = thread.displayTitle,
            messages = messages,
            isVaultUnlocked = isVaultUnlocked,
            onDismiss = { isGalleryOpen = false },
            onShowInChat = { messageMetaId ->
                isGalleryOpen = false
                highlightedMessageMetaId = messageMetaId
                highlightPulseNonce += 1
                val targetIndex = latestTimelineIndexByMessageId[messageMetaId] ?: -1
                if (targetIndex >= 0) {
                    coroutineScope.launch {
                        listState.animateScrollToItem(targetIndex)
                    }
                }
            },
            onUserInteraction = latestOnUserInteraction,
            onOpenPhoto = onOpenGalleryPhoto,
            onDecodeVaultImage = onDecodeVaultImage,
            onLoadVaultThumbnail = onLoadVaultThumbnail,
        )
    }

    if (isVaultUnlocked && internalLightboxPhotos.isNotEmpty() && onDecodeVaultImage != null) {
        PrivateVaultPhotoLightboxDialog(
            photos = internalLightboxPhotos,
            initialIndex = internalLightboxInitialIndex,
            onDecodeVaultImage = onDecodeVaultImage,
            onUserInteraction = latestOnUserInteraction,
            onDismiss = {
                internalLightboxPhotos = emptyList()
                internalLightboxInitialIndex = 0
            },
        )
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
    reversedTimeline: List<PrivateVaultTimelineItem>,
    firstVisibleItemIndex: Int,
    trackedUnseenIds: Set<Long>,
): Int {
    if (trackedUnseenIds.isEmpty()) return 0
    var count = 0
    for (index in reversedTimeline.indices) {
        if (index >= firstVisibleItemIndex) break
        val entry = reversedTimeline[index] as? PrivateVaultTimelineItem.Message ?: continue
        val item = entry.item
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

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun PrivateVaultConversationBubble(
    item: PrivateVaultConversationItem,
    isDefaultSmsApp: Boolean,
    isRetrying: Boolean,
    isActiveSearchMatch: Boolean = false,
    isJumpHighlighted: Boolean = false,
    searchHighlightQuery: String = "",
    isMultiSelectMode: Boolean = false,
    isSelected: Boolean = false,
    onEnterMultiSelect: () -> Unit = {},
    onToggleSelect: () -> Unit = {},
    onRetryFailedMessage: () -> Unit,
    onEditFailedInComposer: () -> Unit = {},
    onDeleteFailedMessage: (() -> Unit)? = null,
    onOpenMessageDetails: () -> Unit,
    onUserInteraction: () -> Unit,
    onOpenPhotoPreview: ((List<VaultAttachmentMetadata>, Int) -> Unit)?,
    onLoadVaultThumbnail: (suspend (EncryptedAttachmentMetadata, Int) -> ImageBitmap?)?,
) {
    onPrivateVaultConversationBubbleComposedForTest?.invoke(item.meta.messageMetaId)
    val context = LocalContext.current
    val extended = LocalPrivateSmsExtendedColors.current
    val isOutbound = item.isOutbound
    val isFailed = item.sendStatus == VaultMessageSendStatus.FAILED
    val activeMatchStateLabel =
        if (isActiveSearchMatch) {
            stringResource(R.string.private_vault_thread_search_active_match_state)
        } else {
            null
        }
    val jumpHighlightedStateLabel =
        if (isJumpHighlighted) {
            stringResource(R.string.private_vault_gallery_jumped_message_state)
        } else {
            null
        }
    val selectionStateLabel =
        if (isMultiSelectMode) {
            if (isSelected) {
                stringResource(R.string.private_vault_multiselect_bubble_selected_state)
            } else {
                stringResource(R.string.private_vault_multiselect_bubble_not_selected_state)
            }
        } else {
            null
        }
    val toggleActionLabel = stringResource(R.string.private_vault_multiselect_toggle_action_label)
    val longPressActionLabel = stringResource(R.string.private_vault_multiselect_long_press_label)
    val targetBubbleContainerColor =
        when {
            isSelected -> MaterialTheme.colorScheme.secondaryContainer
            isFailed -> MaterialTheme.colorScheme.errorContainer
            isJumpHighlighted -> MaterialTheme.colorScheme.tertiaryContainer
            isActiveSearchMatch && isOutbound -> MaterialTheme.colorScheme.tertiaryContainer
            isActiveSearchMatch -> MaterialTheme.colorScheme.secondaryContainer
            isOutbound -> MaterialTheme.colorScheme.primaryContainer
            else -> extended.surfaceLowest
        }
    val bubbleContainerColor by animateColorAsState(
        targetValue = targetBubbleContainerColor,
        animationSpec = tween(durationMillis = VAULT_JUMP_HIGHLIGHT_ANIMATION_MS),
        label = "vault_bubble_highlight_color",
    )
    val bubbleContentColor =
        when {
            isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
            isFailed -> MaterialTheme.colorScheme.onErrorContainer
            isJumpHighlighted -> MaterialTheme.colorScheme.onTertiaryContainer
            isActiveSearchMatch && isOutbound -> MaterialTheme.colorScheme.onTertiaryContainer
            isActiveSearchMatch -> MaterialTheme.colorScheme.onSecondaryContainer
            isOutbound -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurface
        }
    val bubbleBorder =
        when {
            isSelected -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            isJumpHighlighted -> BorderStroke(2.dp, MaterialTheme.colorScheme.tertiary)
            isActiveSearchMatch -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            !isOutbound && !isFailed -> BorderStroke(1.dp, extended.cardBorder)
            else -> null
        }
    val bubbleShape =
        if (isOutbound) {
            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp)
        } else {
            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp)
        }
    val locale = LocalLocale.current.platformLocale
    val formattedTime =
        remember(context, item.timestampMillis, locale) {
            formatVaultReaderTimestamp(
                context = context,
                timestampMillis = item.timestampMillis,
                locale = locale,
            )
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
    val searchHighlightColors =
        if (isActiveSearchMatch) {
            VaultSearchHighlightColors(
                background = MaterialTheme.colorScheme.primary,
                content = MaterialTheme.colorScheme.onPrimary,
            )
        } else {
            VaultSearchHighlightColors(
                background = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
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
            border = bubbleBorder,
            shadowElevation = if (isActiveSearchMatch || isSelected || isJumpHighlighted) 2.dp else 0.dp,
            modifier = Modifier.widthIn(max = 312.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics {
                            if (isMultiSelectMode) {
                                toggleableState = ToggleableState(isSelected)
                                if (selectionStateLabel != null) {
                                    stateDescription = selectionStateLabel
                                }
                            }
                        }.combinedClickable(
                            role = if (isMultiSelectMode) Role.Checkbox else null,
                            onClickLabel = if (isMultiSelectMode) toggleActionLabel else null,
                            onLongClickLabel = if (!isMultiSelectMode) longPressActionLabel else null,
                            onClick = {
                                if (isMultiSelectMode) {
                                    onToggleSelect()
                                } else {
                                    onUserInteraction()
                                }
                            },
                            onLongClick = {
                                if (isMultiSelectMode) {
                                    onToggleSelect()
                                } else {
                                    onEnterMultiSelect()
                                }
                            },
                        ).testTag("vault_thread_msg_bubble_${item.meta.messageMetaId}")
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    val textColumnModifier =
                        if (isMultiSelectMode) {
                            Modifier.weight(1f)
                        } else {
                            Modifier
                                .weight(1f)
                                .semantics(mergeDescendants = true) {
                                    val effectiveStateDescription =
                                        activeMatchStateLabel ?: jumpHighlightedStateLabel
                                    if (effectiveStateDescription != null) {
                                        stateDescription = effectiveStateDescription
                                    }
                                }
                        }
                    Column(
                        modifier = textColumnModifier,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (!item.subject.isNullOrBlank()) {
                            val formattedSubject =
                                stringResource(R.string.private_vault_reader_subject_format, item.subject)
                            val highlightedSubject =
                                remember(formattedSubject, item.subject, searchHighlightQuery, searchHighlightColors) {
                                    buildPrivateVaultHighlightedSubject(
                                        formattedSubject = formattedSubject,
                                        rawSubject = item.subject,
                                        searchQuery = searchHighlightQuery,
                                        highlightColors = searchHighlightColors,
                                    )
                                }
                            Text(
                                text = highlightedSubject,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = bubbleContentColor,
                            )
                        }
                        if (item.bodyText.isNotBlank()) {
                            val highlightedBody =
                                remember(item.bodyText, searchHighlightQuery, searchHighlightColors) {
                                    buildPrivateVaultSearchHighlightedText(
                                        text = item.bodyText,
                                        searchQuery = searchHighlightQuery,
                                        highlightColors = searchHighlightColors,
                                    )
                                }
                            Text(
                                text = highlightedBody,
                                style = MaterialTheme.typography.bodyMedium,
                                color = bubbleContentColor,
                            )
                        } else if (item.attachments.isEmpty()) {
                            Text(
                                text = stringResource(R.string.private_vault_reader_no_text),
                                style = MaterialTheme.typography.bodySmall,
                                color = bubbleContentColor,
                            )
                        }
                    }
                    if (isMultiSelectMode) {
                        Icon(
                            imageVector =
                                if (isSelected) {
                                    Icons.Outlined.CheckCircle
                                } else {
                                    Icons.Outlined.RadioButtonUnchecked
                                },
                            contentDescription = null,
                            tint =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    bubbleContentColor.copy(alpha = 0.65f)
                                },
                            modifier =
                                Modifier
                                    .padding(start = 8.dp, top = 2.dp)
                                    .size(22.dp)
                                    .testTag("vault_msg_selection_icon_${item.meta.messageMetaId}"),
                        )
                    } else {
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
                }

                if (item.attachments.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item.attachments.forEachIndexed { index, attachment ->
                            VaultConversationAttachmentItem(
                                messageMetaId = item.meta.messageMetaId,
                                index = index,
                                attachment = attachment,
                                previewablePhotos = previewablePhotos,
                                onUserInteraction = onUserInteraction,
                                onOpenPhotoPreview = onOpenPhotoPreview,
                                onLoadVaultThumbnail = onLoadVaultThumbnail,
                                isMultiSelectMode = isMultiSelectMode,
                                onEnterMultiSelect = onEnterMultiSelect,
                            )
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
                            val statusRowModifier =
                                if (isMultiSelectMode) {
                                    Modifier.testTag("vault_msg_status_${item.meta.messageMetaId}")
                                } else {
                                    Modifier
                                        .semantics(mergeDescendants = true) {
                                            if (isFailed) {
                                                liveRegion = LiveRegionMode.Polite
                                            }
                                        }.testTag("vault_msg_status_${item.meta.messageMetaId}")
                                }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = statusRowModifier,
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
                        remember(context, item.failureDetails, item.mmsFailureState) {
                            resolveVaultSmsFailureDetailsMessage(context, item.failureDetails)
                                ?: item.mmsFailureState?.let { mmsFailure ->
                                    runCatching {
                                        com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
                                            .localize(context, mmsFailure)
                                            .userMessage
                                    }.getOrNull()?.takeIf { it.isNotBlank() }
                                        ?: mmsFailure.userMessage.takeIf { it.isNotBlank() }
                                }
                        }
                    if (!failureReasonText.isNullOrBlank()) {
                        val failureReasonModifier =
                            if (isMultiSelectMode) {
                                Modifier.testTag("vault_msg_failure_reason_${item.meta.messageMetaId}")
                            } else {
                                Modifier
                                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                                    .testTag("vault_msg_failure_reason_${item.meta.messageMetaId}")
                            }
                        Text(
                            text = failureReasonText,
                            style = MaterialTheme.typography.bodySmall,
                            color = bubbleContentColor,
                            modifier = failureReasonModifier,
                        )
                    }
                    val canRetry = item.mmsFailureState?.canRetry ?: true
                    if (canRetry && !isMultiSelectMode) {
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
                    } else if (!canRetry && !isMultiSelectMode) {
                        val editContentDescription =
                            stringResource(
                                R.string.private_vault_msg_edit_in_composer_cd_format,
                                senderLabel,
                                formattedTime,
                            )
                        val deleteContentDescription =
                            stringResource(
                                R.string.private_vault_msg_delete_failed_cd_format,
                                senderLabel,
                                formattedTime,
                            )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("vault_failed_recovery_actions_${item.meta.messageMetaId}"),
                        ) {
                            TextButton(
                                onClick = onEditFailedInComposer,
                                enabled = item.bodyText.isNotBlank(),
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .semantics { contentDescription = editContentDescription }
                                        .testTag("vault_edit_in_composer_btn_${item.meta.messageMetaId}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.private_vault_msg_edit_in_composer_cta))
                            }
                            if (onDeleteFailedMessage != null) {
                                TextButton(
                                    onClick = onDeleteFailedMessage,
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .semantics { contentDescription = deleteContentDescription }
                                            .testTag("vault_delete_failed_btn_${item.meta.messageMetaId}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(text = stringResource(R.string.private_vault_msg_delete_failed_cta))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun mergeRestoredVaultDraft(
    currentDraft: String,
    restoredBody: String,
): String {
    val cleanedRestored = restoredBody.trim()
    if (cleanedRestored.isEmpty()) return currentDraft
    if (currentDraft.isBlank()) return cleanedRestored
    if (currentDraft.trim() == cleanedRestored) return currentDraft
    return "$currentDraft\n$cleanedRestored"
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
    simpleCharactersEnabled: Boolean = false,
    activeSignature: String? = null,
    isSignatureHiddenForSession: Boolean = false,
    onToggleSignatureHiddenForSession: ((Boolean) -> Unit)? = null,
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
    val hasAttachments = pendingAttachments.isNotEmpty()
    val configuredSignature = activeSignature?.trim()?.takeIf { it.isNotEmpty() }
    val effectiveDraft =
        remember(
            draftText,
            configuredSignature,
            isSignatureHiddenForSession,
            simpleCharactersEnabled,
            hasAttachments,
        ) {
            computeVaultEffectiveDraft(
                draftText = draftText,
                activeSignature = configuredSignature,
                isSignatureHiddenForSession = isSignatureHiddenForSession,
                simpleCharactersEnabled = simpleCharactersEnabled,
                isMms = hasAttachments,
            )
        }
    val segmentMetrics = remember(effectiveDraft) { SmsSegmentCounter.calculate(effectiveDraft) }
    val segmentWarningLevel =
        remember(segmentMetrics) {
            resolveSmsSegmentWarningLevel(
                charCount = segmentMetrics.charCount,
                segmentCount = segmentMetrics.segmentCount,
                isUcs2 = segmentMetrics.encoding == SmsEncoding.UCS_2,
            )
        }
    val isNearSegmentBoundary =
        segmentMetrics.charCount > 0 &&
            segmentMetrics.remainingInCurrentSegment <= VAULT_SMS_SEGMENT_LOW_REMAINING_THRESHOLD
    val effectiveMmsBudget =
        if (hasAttachments && mmsBudget != null) {
            remember(mmsBudget, effectiveDraft) { mmsBudget.withTextBody(effectiveDraft) }
        } else {
            null
        }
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
    val overCarrierLimit = effectiveMmsBudget?.isOverBudget == true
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
            } else if (configuredSignature != null) {
                VaultComposerSignatureIndicator(
                    configuredSignature = configuredSignature,
                    isSignatureHiddenForSession = isSignatureHiddenForSession,
                    onToggleSignatureHiddenForSession = onToggleSignatureHiddenForSession,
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

            if (hasAttachments && effectiveMmsBudget != null) {
                val usedLabel = MmsDraftBudgetState.formatKiB(effectiveMmsBudget.estimatedTotalBytes)
                val maxLabel = MmsDraftBudgetState.formatKiB(effectiveMmsBudget.maxMessageSizeBytes)
                val budgetText =
                    if (effectiveMmsBudget.isOverBudget) {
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
                        fontWeight = if (effectiveMmsBudget.isOverBudget) FontWeight.SemiBold else FontWeight.Normal,
                        color =
                            if (effectiveMmsBudget.isOverBudget) {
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
                val (counterColor, counterFontWeight) =
                    resolveVaultCounterStyle(
                        segmentWarningLevel = segmentWarningLevel,
                        isNearSegmentBoundary = isNearSegmentBoundary,
                    )
                val hasWarning =
                    segmentWarningLevel != SmsSegmentWarningLevel.NONE || isNearSegmentBoundary
                val counterModifier =
                    if (hasWarning) {
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("vault_composer_char_counter")
                    } else {
                        Modifier.testTag("vault_composer_char_counter")
                    }
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = segmentMetrics.formatUserSummary(includeRemaining = true),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = counterFontWeight,
                        color = counterColor,
                        modifier = counterModifier,
                    )
                }
            }
        }
    }
}

internal fun computeVaultEffectiveDraft(
    draftText: String,
    activeSignature: String?,
    isSignatureHiddenForSession: Boolean,
    simpleCharactersEnabled: Boolean,
    isMms: Boolean,
): String {
    if (isMms) return draftText
    val effectiveSignature =
        if (isSignatureHiddenForSession) null else activeSignature?.trim()?.takeIf { it.isNotEmpty() }
    val withSignature =
        SmsSignatureResolver.applySignatureToBody(
            body = draftText,
            activeSignature = effectiveSignature,
        )
    return if (simpleCharactersEnabled) {
        SmsSimpleCharacterTransliterator.transliterate(withSignature)
    } else {
        withSignature
    }
}

@Composable
internal fun resolveVaultCounterStyle(
    segmentWarningLevel: SmsSegmentWarningLevel,
    isNearSegmentBoundary: Boolean,
): Pair<Color, FontWeight> {
    val colors = MaterialTheme.colorScheme
    val color =
        when {
            segmentWarningLevel == SmsSegmentWarningLevel.UCS2 -> colors.error
            segmentWarningLevel == SmsSegmentWarningLevel.MULTIPART || isNearSegmentBoundary -> colors.tertiary
            else -> colors.onSurfaceVariant
        }
    val weight =
        when {
            segmentWarningLevel != SmsSegmentWarningLevel.NONE -> FontWeight.SemiBold
            isNearSegmentBoundary -> FontWeight.Medium
            else -> FontWeight.Normal
        }
    return color to weight
}

@Composable
private fun VaultComposerSignatureIndicator(
    configuredSignature: String,
    isSignatureHiddenForSession: Boolean,
    onToggleSignatureHiddenForSession: ((Boolean) -> Unit)?,
) {
    if (!isSignatureHiddenForSession) {
        SignaturePreviewRow(
            previewText = stringResource(R.string.private_vault_composer_signature_preview_format, configuredSignature),
            disableActionLabel = stringResource(R.string.private_vault_composer_signature_hide_cta),
            previewTestTag = "vault_composer_signature_preview",
            disableButtonTestTag = "vault_composer_signature_hide_btn",
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            onDisableSignatureClick =
                onToggleSignatureHiddenForSession?.let { toggle ->
                    { toggle(true) }
                },
        )
    } else if (onToggleSignatureHiddenForSession != null) {
        val showCd = stringResource(R.string.private_vault_composer_signature_show_cd)
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("vault_composer_signature_hidden_row"),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.private_vault_composer_signature_hidden_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = { onToggleSignatureHiddenForSession(false) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_composer_signature_show_btn")
                            .semantics { contentDescription = showCd },
                ) {
                    Text(stringResource(R.string.private_vault_composer_signature_show_cta))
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
