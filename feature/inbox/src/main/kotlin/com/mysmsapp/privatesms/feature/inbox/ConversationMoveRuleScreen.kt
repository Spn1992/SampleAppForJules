package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorChip
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

enum class ActiveSheetMode {
    NONE,
    MESSAGE_ACTIONS,
    MOVE_AND_SET_RULE,
    WHY_IS_THIS_HERE,
}

/**
 * Outbound bubble states rendered in [ConversationMoveRuleScreen].
 * Carrier delivery reports are not requested, so `DELIVERED` is never rendered.
 */
enum class OutboundMessageStatus {
    SENDING,
    SENT,
    FAILED,
}

data class OutboundMessageMeta(
    val providerUri: String,
    val status: OutboundMessageStatus,
    val simLabel: String? = null,
    val subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
)

/**
 * MMS media parts and inbound download state metadata associated with a conversation bubble.
 */
data class MmsMessageMeta(
    val mmsId: Long,
    val parts: List<ThreadMmsPart> = emptyList(),
    val downloadState: MmsDownloadState = MmsDownloadState.DOWNLOADED,
    val contentLocation: String? = null,
    val transactionId: String? = null,
    val messageSizeBytes: Long = 0L,
    val subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val errorState: MmsUiErrorState? = null,
)

data class ConversationMoveUiState(
    val threadHeader: TraiHeaderInfo,
    val contactDisplayName: String? = null,
    val contactPhotoUri: String? = null,
    val dateLabel: String = "Today",
    val messages: List<EvaluatedSmsMessage>,
    val selectedMessageId: String?,
    val activeSheetMode: ActiveSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
    val selectedDestination: SmsCategory = SmsCategory.PROMOTIONS,
    val selectedScope: RuleScope = RuleScope.SIMILAR_MESSAGES,
    val customFolders: List<String> = emptyList(),
    val selectedCustomFolderName: String? = null,
    val showCustomFolderDialog: Boolean = false,
    val highlightedMessageId: String? = null,
    val actionFeedbackMessage: String? = null,
    val outboundMetaByMessageId: Map<String, OutboundMessageMeta> = emptyMap(),
    val mmsMetaByMessageId: Map<String, MmsMessageMeta> = emptyMap(),
    val replyDraft: String = "",
    val pendingAttachments: List<DraftMmsAttachment> = emptyList(),
    val mmsBudget: MmsDraftBudgetState? = null,
    val mmsStatusMessage: String? = null,
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val selectedSubscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val hasReadPhoneStatePermission: Boolean = false,
    val showSimPermissionRationale: Boolean = false,
    val isSendingReply: Boolean = false,
    val isSmsRoleHeld: Boolean = true,
) {
    val headerDisplayTitle: String
        get() = contactDisplayName?.takeIf { it.isNotBlank() } ?: threadHeader.rawSender

    val headerDisplaySubtitle: String
        get() {
            val resolvedName = contactDisplayName?.trim().orEmpty()
            return if (resolvedName.isNotEmpty() && !resolvedName.equals(threadHeader.rawSender, ignoreCase = true)) {
                threadHeader.rawSender
            } else {
                threadHeader.displaySubtitle
            }
        }

    val selectedItem: EvaluatedSmsMessage?
        get() =
            messages.firstOrNull { it.sms.messageId == selectedMessageId }
                ?: messages.lastOrNull()

    val selectedSim: ActiveSimSlot?
        get() =
            availableSims.firstOrNull { it.subscriptionId == selectedSubscriptionId }
                ?: availableSims.firstOrNull { it.isDefaultSms }
                ?: availableSims.firstOrNull()

    val selectedSimChipLabel: String
        get() = selectedSim?.chipLabel ?: "Default SIM"

    val isMmsReply: Boolean
        get() = pendingAttachments.isNotEmpty()

    val canSendReply: Boolean
        get() = isSmsRoleHeld && !isSendingReply && (replyDraft.isNotBlank() || pendingAttachments.isNotEmpty())
}

@Composable
@Suppress("CyclomaticComplexMethod")
fun ConversationMoveRuleScreen(
    state: ConversationMoveUiState,
    onBackClick: () -> Unit = {},
    onSelectMessage: (String) -> Unit = {},
    onSelectDestination: (SmsCategory) -> Unit = {},
    onSelectScope: (RuleScope) -> Unit = {},
    onApplyScopedMove: () -> Unit = {},
    onJustThisMessageClick: () -> Unit = {},
    onOpenWhyIsThisHere: () -> Unit = {},
    onEditRuleFromWhySheet: () -> Unit = {},
    onDeleteActiveRule: (String) -> Unit = {},
    onDismissSheet: () -> Unit = {},
    onReplyDraftChanged: (String) -> Unit = {},
    onSendReply: () -> Unit = {},
    onRetryFailedMessage: (String) -> Unit = {},
    onRetryMmsDownload: (Long) -> Unit = {},
    onAttachClick: () -> Unit = {},
    onAttachVisualMediaClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
    onDismissMmsStatus: () -> Unit = {},
    onSelectSim: (Int) -> Unit = {},
    onRequestSimPermissionRationale: () -> Unit = {},
    onConfirmSimPermissionRequest: () -> Unit = {},
    onDismissSimPermissionRationale: () -> Unit = {},
    onLockConversationToVault: () -> Unit = {},
    onMoveConversationToTrash: () -> Unit = {},
    onCopyOtp: (String) -> Unit = {},
    onCopyMessage: (String) -> Unit = {},
    onOpenMoveAndSetRuleFromActions: () -> Unit = {},
    onBlockSender: () -> Unit = {},
    onReportSpam1909: () -> Unit = {},
    onSelectCustomFolder: (String) -> Unit = {},
    onDismissCustomFolderDialog: () -> Unit = {},
    onDismissActionFeedback: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val selectedItem = state.selectedItem

    if (state.showSimPermissionRationale) {
        AlertDialog(
            onDismissRequest = onDismissSimPermissionRationale,
            modifier = Modifier.testTag("conversation_sim_permission_dialog"),
            title = { Text("Choose which SIM sends your SMS") },
            text = {
                Text(
                    "Allow phone state access so MySMSApp can list your active SIM cards. " +
                        "If you decline, messages still send using your default SIM.",
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmSimPermissionRequest) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissSimPermissionRationale) {
                    Text("Use default SIM")
                }
            },
        )
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.surface),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            ConversationTopBar(
                header = state.threadHeader,
                displayTitle = state.headerDisplayTitle,
                displaySubtitle = state.headerDisplaySubtitle,
                contactPhotoUri = state.contactPhotoUri,
                onBackClick = onBackClick,
                onLockConversationToVault = onLockConversationToVault,
                onBlockSender = onBlockSender,
                onReportSpam1909 = onReportSpam1909,
                onMoveConversationToTrash = onMoveConversationToTrash,
            )

            val activePhishingBanner =
                remember(state.messages) {
                    state.messages.firstNotNullOfOrNull { it.decision.phishingBanner }
                }
            val messageListState =
                remember(state.messages, state.outboundMetaByMessageId) {
                    buildConversationMessageEntries(
                        messages = state.messages,
                        outboundMetaByMessageId = state.outboundMetaByMessageId,
                    )
                }

            LazyColumn(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                if (!messageListState.usePerDaySeparators && state.dateLabel.isNotBlank()) {
                    item(key = "conversation_date_pill") {
                        ConversationDateSeparator(
                            label = state.dateLabel,
                            modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
                        )
                    }
                }

                // Requirement 2: Phishing banner when OTP or banking text arrives on -P
                if (activePhishingBanner != null) {
                    item(key = "conversation_phishing_banner") {
                        PromotionalPhishingWarningBanner(
                            banner = activePhishingBanner,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                }

                items(
                    items = messageListState.entries,
                    key = { it.item.sms.messageId },
                ) { entry ->
                    ConversationMessageListItem(
                        entry = entry,
                        state = state,
                        selectedItem = selectedItem,
                        onSelectMessage = onSelectMessage,
                        onRetryFailedMessage = onRetryFailedMessage,
                        onRetryMmsDownload = onRetryMmsDownload,
                    )
                }
            }

            state.actionFeedbackMessage?.let { feedback ->
                Surface(
                    color = colors.secondaryContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("conversation_action_feedback_banner")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = feedback,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onDismissActionFeedback,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("OK", color = colors.primary)
                        }
                    }
                }
            }

            state.mmsStatusMessage?.let { statusText ->
                Surface(
                    color = colors.errorContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("conversation_mms_status_banner")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onDismissMmsStatus,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Dismiss", color = colors.error)
                        }
                    }
                }
            }

            ConversationReplyBar(
                draft = state.replyDraft,
                pendingAttachments = state.pendingAttachments,
                mmsBudget = state.mmsBudget,
                selectedSimLabel = state.selectedSimChipLabel,
                availableSims = state.availableSims,
                hasReadPhoneStatePermission = state.hasReadPhoneStatePermission,
                canSend = state.canSendReply,
                onDraftChanged = onReplyDraftChanged,
                onSendClick = onSendReply,
                onAttachClick = onAttachClick,
                onAttachVisualMediaClick = onAttachVisualMediaClick,
                onAttachDocumentClick = onAttachDocumentClick,
                onRemoveAttachment = onRemoveAttachment,
                onSelectSim = onSelectSim,
                onRequestSimPermissionRationale = onRequestSimPermissionRationale,
            )
        }

        if (state.activeSheetMode != ActiveSheetMode.NONE && selectedItem != null) {
            // Dimmed Scrim Overlay
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(colors.onSurface.copy(alpha = 0.40f))
                        .clickable(onClick = onDismissSheet)
                        .testTag("sheet_scrim"),
            )

            when (state.activeSheetMode) {
                ActiveSheetMode.MESSAGE_ACTIONS -> {
                    val detectedOtp =
                        remember(selectedItem.sms.body) {
                            OtpCodeExtractor.extractOtpCode(selectedItem.sms.body)
                        }
                    MessageActionsBottomSheetContent(
                        detectedOtp = detectedOtp,
                        selectedCustomFolderName = state.selectedCustomFolderName,
                        onCopyOtp = {
                            if (detectedOtp != null) {
                                onCopyOtp(detectedOtp)
                            }
                        },
                        onCopyMessage = { onCopyMessage(selectedItem.sms.body) },
                        onMoveAndSetRuleClick = onOpenMoveAndSetRuleFromActions,
                        onBlockSenderClick = {
                            onDismissSheet()
                            onBlockSender()
                        },
                        onReportSpam1909Click = {
                            onDismissSheet()
                            onReportSpam1909()
                        },
                        onMoveToTrashClick = {
                            onDismissSheet()
                            onMoveConversationToTrash()
                        },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }

                ActiveSheetMode.MOVE_AND_SET_RULE -> {
                    MoveMessageBottomSheetContent(
                        senderDisplay = state.threadHeader.rawSender,
                        decision = selectedItem.decision,
                        selectedDestination = state.selectedDestination,
                        selectedScope = state.selectedScope,
                        selectedCustomFolderName = state.selectedCustomFolderName,
                        onWhyCardClick = onOpenWhyIsThisHere,
                        onSelectDestination = onSelectDestination,
                        onSelectScope = onSelectScope,
                        onPrimaryMoveClick = onApplyScopedMove,
                        onJustThisMessageClick = onJustThisMessageClick,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }

                ActiveSheetMode.WHY_IS_THIS_HERE -> {
                    WhyIsThisHereSheetContent(
                        senderDisplay = state.threadHeader.rawSender,
                        decision = selectedItem.decision,
                        onEditRuleClick = onEditRuleFromWhySheet,
                        onRemoveRuleClick = { ruleId -> onDeleteActiveRule(ruleId) },
                        onCloseClick = onDismissSheet,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }

                ActiveSheetMode.NONE -> Unit
            }
        }

        if (state.showCustomFolderDialog) {
            CustomFolderPickerOverlay(
                existingFolders = state.customFolders,
                selectedFolderName = state.selectedCustomFolderName,
                onSelectFolder = onSelectCustomFolder,
                onDismiss = onDismissCustomFolderDialog,
            )
        }
    }
}

private data class ConversationMessageEntry(
    val item: EvaluatedSmsMessage,
    val outboundMeta: OutboundMessageMeta?,
    val dateSeparatorLabel: String?,
    val isFirstMessage: Boolean,
    val topGapDp: Int,
    val isFirstInGroup: Boolean,
)

private data class ConversationMessageListState(
    val usePerDaySeparators: Boolean,
    val entries: List<ConversationMessageEntry>,
)

private fun buildConversationMessageEntries(
    messages: List<EvaluatedSmsMessage>,
    outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
): ConversationMessageListState {
    val distinctDates =
        messages
            .mapNotNull {
                it.sms.timestampEpochMs
                    .takeIf { ts -> ts > 0L }
                    ?.toLocalDateOrNull()
            }.distinct()
    val usePerDaySeparators = distinctDates.size > 1

    var previousDate: LocalDate? = null
    var previousWasOutbound: Boolean? = null

    val entries =
        messages.mapIndexed { index, item ->
            val outboundMeta = outboundMetaByMessageId[item.sms.messageId]
            val isOutbound = outboundMeta != null
            val currentDate =
                item.sms.timestampEpochMs
                    .takeIf { it > 0L }
                    ?.toLocalDateOrNull()
            val isNewDay = usePerDaySeparators && currentDate != null && currentDate != previousDate
            val dateSeparatorLabel =
                if (isNewDay) {
                    formatThreadDateSeparator(checkNotNull(currentDate))
                } else {
                    null
                }
            val topGapDp =
                when {
                    isNewDay || index == 0 -> 0
                    previousWasOutbound == isOutbound -> 6
                    else -> 14
                }
            val isFirstInGroup = isNewDay || previousWasOutbound != isOutbound

            if (currentDate != null) {
                previousDate = currentDate
            }
            previousWasOutbound = isOutbound

            ConversationMessageEntry(
                item = item,
                outboundMeta = outboundMeta,
                dateSeparatorLabel = dateSeparatorLabel,
                isFirstMessage = index == 0,
                topGapDp = topGapDp,
                isFirstInGroup = isFirstInGroup,
            )
        }

    return ConversationMessageListState(
        usePerDaySeparators = usePerDaySeparators,
        entries = entries,
    )
}

@Composable
private fun ConversationDateSeparator(
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = colors.surfaceContainerHigh,
            shape = CircleShape,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.testTag("conversation_date_separator"),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ConversationTopBar(
    header: TraiHeaderInfo,
    displayTitle: String = header.rawSender,
    displaySubtitle: String = header.displaySubtitle,
    contactPhotoUri: String? = null,
    onBackClick: () -> Unit,
    onLockConversationToVault: () -> Unit,
    onBlockSender: () -> Unit,
    onReportSpam1909: () -> Unit,
    onMoveConversationToTrash: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    var overflowExpanded by remember { mutableStateOf(false) }
    val avatarInitials = remember(displayTitle) { extractSenderInitials(displayTitle) }
    val contactBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = contactPhotoUri) {
        value =
            if (contactPhotoUri.isNullOrBlank()) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    decodeConversationContactPhoto(context, contactPhotoUri)
                }
            }
    }

    Surface(
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.onSurface,
                    )
                }

                Surface(
                    color = colors.secondaryContainer,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .padding(end = 10.dp)
                            .size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        val photo = contactBitmap
                        if (photo != null) {
                            Image(
                                bitmap = photo,
                                contentDescription = displayTitle,
                                contentScale = ContentScale.Crop,
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape),
                            )
                        } else if (avatarInitials != null) {
                            Text(
                                text = avatarInitials,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = colors.onSecondaryContainer,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Person,
                                contentDescription = null,
                                tint = colors.onSecondaryContainer,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier
                                .testTag("conversation_top_bar_title")
                                .semantics { heading() },
                    )
                    Text(
                        text = displaySubtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("conversation_top_bar_subtitle"),
                    )
                }

                Box {
                    IconButton(
                        onClick = { overflowExpanded = true },
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("conversation_overflow_menu_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "More options",
                            tint = colors.onSurface,
                        )
                    }
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Lock conversation to Vault") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Lock,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                onLockConversationToVault()
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("conversation_menu_lock_to_vault"),
                        )
                        DropdownMenuItem(
                            text = { Text("Block sender") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Block,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                onBlockSender()
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("conversation_menu_block_sender"),
                        )
                        DropdownMenuItem(
                            text = { Text("Report spam to 1909") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Report,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                onReportSpam1909()
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("conversation_menu_report_1909"),
                        )
                        DropdownMenuItem(
                            text = { Text("Move to Trash") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                onMoveConversationToTrash()
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("conversation_menu_move_to_trash"),
                        )
                    }
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = colors.outlineVariant.copy(alpha = 0.7f),
            )
        }
    }
}

@Composable
fun PromotionalPhishingWarningBanner(
    banner: PhishingBanner,
    modifier: Modifier = Modifier,
) {
    AccessibleStatusBanner(
        title = banner.title,
        message = banner.description,
        severity = AccessibleStatusBannerSeverity.SecurityAlert,
        leadingIcon = Icons.Outlined.WarningAmber,
        leadingIconContentDescription = "Phishing warning",
        modifier = modifier.testTag("phishing_warning_banner"),
    )
}

@Composable
private fun IncomingSmsBubble(
    item: EvaluatedSmsMessage,
    mmsMeta: MmsMessageMeta? = null,
    isHighlighted: Boolean,
    isFirstInGroup: Boolean,
    onClick: () -> Unit,
    onRetryMmsDownload: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val shape =
        RoundedCornerShape(
            topStart = if (isFirstInGroup) 4.dp else 18.dp,
            topEnd = 18.dp,
            bottomEnd = 18.dp,
            bottomStart = 18.dp,
        )

    if (mmsMeta != null &&
        (
            mmsMeta.downloadState == MmsDownloadState.RETRYABLE_FAILURE ||
                mmsMeta.downloadState == MmsDownloadState.DOWNLOADING
        )
    ) {
        val isDownloading = mmsMeta.downloadState == MmsDownloadState.DOWNLOADING
        val errorState = mmsMeta.errorState
        val canRetry = !isDownloading && (errorState?.canRetry ?: true)
        val sizeText = formatAttachmentSizeText(mmsMeta.messageSizeBytes)
        val simText = if (mmsMeta.subscriptionId >= 0) "SIM ${mmsMeta.subscriptionId}" else "your SIM"
        val cardTitle =
            when {
                isDownloading -> "Downloading MMS…"
                errorState != null -> errorState.title
                else -> "MMS download incomplete"
            }
        val cardDescription =
            when {
                isDownloading ->
                    if (sizeText != null) {
                        "Retrieving $sizeText attachment over mobile data…"
                    } else {
                        "Retrieving attachment over mobile data…"
                    }
                errorState != null -> errorState.userMessage
                sizeText != null -> "Enable Mobile Data on $simText to retrieve this $sizeText attachment"
                else -> "Enable Mobile Data on $simText to retrieve this MMS attachment"
            }
        val buttonLabel =
            when {
                isDownloading -> "Downloading…"
                errorState != null -> "Retry"
                else -> "Retry"
            }

        Surface(
            color = colors.errorContainer,
            shape = shape,
            border = BorderStroke(1.dp, colors.error.copy(alpha = 0.25f)),
            modifier =
                Modifier
                    .widthIn(max = 315.dp)
                    .testTag("mms_download_failed_bubble_${mmsMeta.mmsId}")
                    .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = cardTitle,
                        tint = colors.error,
                        modifier =
                            Modifier
                                .size(22.dp)
                                .padding(top = 1.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = cardTitle,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onErrorContainer,
                        )
                        Text(
                            text = cardDescription,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onErrorContainer.copy(alpha = 0.92f),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = onRetryMmsDownload,
                        enabled = canRetry,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, colors.error.copy(alpha = 0.45f)),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                                contentColor = colors.error,
                                disabledContentColor = colors.onErrorContainer.copy(alpha = 0.7f),
                            ),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .widthIn(min = 84.dp)
                                .testTag("retry_mms_download_${mmsMeta.mmsId}"),
                    ) {
                        Text(
                            text = buttonLabel,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
            }
        }
        return
    }

    val bgColor =
        if (isHighlighted) {
            colors.secondaryContainer
        } else {
            colors.surfaceContainerHigh
        }
    val textColor = if (isHighlighted) colors.onSecondaryContainer else colors.onSurface
    val metaColor =
        if (isHighlighted) {
            colors.onSecondaryContainer.copy(alpha = 0.80f)
        } else {
            colors.onSurfaceVariant
        }
    val borderStroke =
        if (isHighlighted) {
            BorderStroke(2.dp, colors.primary)
        } else {
            BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f))
        }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart,
    ) {
        val hasMmsParts = mmsMeta != null && mmsMeta.parts.isNotEmpty()
        Surface(
            color = bgColor,
            shape = shape,
            border = borderStroke,
            modifier =
                Modifier
                    .widthIn(max = 288.dp)
                    .clickable(onClick = onClick)
                    .testTag("sms_bubble_${item.sms.messageId}"),
        ) {
            Column(
                modifier =
                    Modifier
                        .then(if (hasMmsParts) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (hasMmsParts) {
                    MmsPartsBlock(
                        parts = mmsMeta.parts,
                        isOutbound = false,
                    )
                }

                if (item.sms.body.isNotBlank()) {
                    Text(
                        text = item.sms.body,
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp),
                        color = textColor,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement =
                        if (isHighlighted) {
                            Arrangement.End
                        } else {
                            Arrangement.SpaceBetween
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!isHighlighted) {
                        Surface(
                            color = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                        ) {
                            Text(
                                text = item.decision.category.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        if (item.sms.formattedTime.isNotBlank()) {
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                    }

                    if (item.sms.formattedTime.isNotBlank()) {
                        Text(
                            text = item.sms.formattedTime,
                            style = MaterialTheme.typography.labelSmall,
                            color = metaColor,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OutboundSmsBubble(
    item: EvaluatedSmsMessage,
    meta: OutboundMessageMeta,
    mmsMeta: MmsMessageMeta? = null,
    isFirstInGroup: Boolean,
    onRetryClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isFailed = meta.status == OutboundMessageStatus.FAILED
    val shape =
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = if (isFirstInGroup) 4.dp else 18.dp,
            bottomEnd = 18.dp,
            bottomStart = 18.dp,
        )
    val bgColor = if (isFailed) colors.errorContainer else colors.primaryContainer
    val bodyColor = if (isFailed) colors.onErrorContainer else colors.onPrimaryContainer
    val metaColor = colors.onPrimaryContainer.copy(alpha = 0.78f)
    val borderStroke = if (isFailed) BorderStroke(1.dp, colors.error) else null

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Surface(
            color = bgColor,
            shape = shape,
            border = borderStroke,
            modifier =
                Modifier
                    .widthIn(max = if (isFailed) 296.dp else 288.dp)
                    .testTag("outbound_sms_bubble_${item.sms.messageId}"),
        ) {
            val hasMmsParts = mmsMeta != null && mmsMeta.parts.isNotEmpty()
            Column(
                modifier =
                    Modifier
                        .then(
                            when {
                                isFailed -> Modifier
                                hasMmsParts -> Modifier.fillMaxWidth()
                                else -> Modifier.width(IntrinsicSize.Max)
                            },
                        ).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (hasMmsParts) {
                    MmsPartsBlock(
                        parts = mmsMeta.parts,
                        isOutbound = true,
                    )
                }

                if (item.sms.body.isNotBlank()) {
                    Text(
                        text = item.sms.body,
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp),
                        color = bodyColor,
                    )
                }

                if (isFailed) {
                    val mmsError = mmsMeta?.errorState
                    if (mmsError != null) {
                        Text(
                            text = mmsError.userMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onErrorContainer,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = "Failed to send",
                                tint = colors.error,
                                modifier = Modifier.size(18.dp),
                            )
                            val failedLabel =
                                buildString {
                                    append(mmsError?.title ?: "Failed to send")
                                    if (!meta.simLabel.isNullOrBlank()) {
                                        append(" · ")
                                        append(meta.simLabel)
                                    }
                                }
                            Text(
                                text = failedLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onErrorContainer,
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        OutlinedButton(
                            onClick = onRetryClick,
                            enabled = mmsError?.canRetry ?: true,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, colors.error),
                            colors =
                                ButtonDefaults.outlinedButtonColors(
                                    containerColor = colors.surfaceContainerLowest.copy(alpha = 0.85f),
                                    contentColor = colors.error,
                                ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .widthIn(min = 64.dp)
                                    .testTag("retry_sms_${item.sms.messageId}"),
                        ) {
                            Text(
                                text = "Retry",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                } else {
                    val statusWord =
                        when (meta.status) {
                            OutboundMessageStatus.SENDING -> "Sending…"
                            OutboundMessageStatus.SENT -> "Sent"
                            OutboundMessageStatus.FAILED -> "Failed to send"
                        }
                    val metaParts =
                        buildList {
                            if (item.sms.formattedTime.isNotBlank()) add(item.sms.formattedTime)
                            if (!meta.simLabel.isNullOrBlank()) add(meta.simLabel)
                            add(statusWord)
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Text(
                            text = metaParts.joinToString(separator = " · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = metaColor,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MmsPartsBlock(
    parts: List<ThreadMmsPart>,
    isOutbound: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (part in parts) {
            when {
                part.isImage ->
                    LocalMmsImageThumbnail(
                        uriString = part.partUri.toString(),
                        contentDescription = part.filename ?: "MMS photo",
                        maxDimensionPx = 640,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(172.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .testTag("mms_image_part_${part.partId}"),
                    )
                part.isVideo ->
                    MmsVideoPosterTile(
                        part = part,
                        isOutbound = isOutbound,
                    )
                part.isAudio ->
                    MmsAudioPlayerPill(
                        part = part,
                        isOutbound = isOutbound,
                    )
                part.isVCard ->
                    MmsVCardAttachmentCard(
                        part = part,
                        isOutbound = isOutbound,
                    )
                else ->
                    MmsAttachmentFileChip(
                        part = part,
                        isOutbound = isOutbound,
                    )
            }
        }
    }
}

private data class VideoPosterMeta(
    val thumbnail: ImageBitmap? = null,
    val durationLabel: String? = null,
)

@Composable
private fun MmsVideoPosterTile(
    part: ThreadMmsPart,
    isOutbound: Boolean,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val videoMeta by produceState(initialValue = VideoPosterMeta(), key1 = part.partUri.toString()) {
        value =
            withContext(Dispatchers.IO) {
                extractVideoPosterMeta(context, part.partUri)
            }
    }

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(160.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.16f) else colors.surfaceContainerLow)
                .border(
                    width = 1.dp,
                    color = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.25f) else colors.outlineVariant,
                    shape = RoundedCornerShape(12.dp),
                ).testTag("mms_video_part_${part.partId}"),
    ) {
        val poster = videoMeta.thumbnail
        if (poster != null) {
            Image(
                bitmap = poster,
                contentDescription = part.filename ?: "Video attachment",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.Videocam,
                contentDescription = part.filename ?: "Video attachment",
                tint = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.6f) else colors.onSurfaceVariant,
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .size(36.dp),
            )
        }

        // Centered Play badge overlay
        Surface(
            color = colors.inverseSurface.copy(alpha = 0.78f),
            shape = CircleShape,
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .size(48.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Play video ${part.filename.orEmpty()}".trim(),
                    tint = colors.inverseOnSurface,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        // Bottom-end duration badge pill
        Surface(
            color = colors.inverseSurface.copy(alpha = 0.80f),
            shape = CircleShape,
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
        ) {
            Text(
                text = videoMeta.durationLabel ?: "Video",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.inverseOnSurface,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun MmsAudioPlayerPill(
    part: ThreadMmsPart,
    isOutbound: Boolean,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val durationLabel by produceState<String?>(initialValue = null, key1 = part.partUri.toString()) {
        value =
            withContext(Dispatchers.IO) {
                extractMediaDurationLabel(context, part.partUri)
            }
    }
    var isPlaying by remember(part.partUri) { mutableStateOf(false) }
    var activePlayer by remember(part.partUri) { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(part.partUri) {
        onDispose {
            runCatching {
                activePlayer?.stop()
                activePlayer?.release()
            }
            activePlayer = null
        }
    }

    val pillBg = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.14f) else colors.surfaceContainerLow
    val pillFg = if (isOutbound) colors.onPrimaryContainer else colors.onSurface
    val subFg = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.78f) else colors.onSurfaceVariant

    Surface(
        color = pillBg,
        shape = CircleShape,
        border = BorderStroke(1.dp, if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.25f) else colors.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("mms_audio_part_${part.partId}"),
    ) {
        Row(
            modifier = Modifier.padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    if (isPlaying) {
                        runCatching { activePlayer?.pause() }
                        isPlaying = false
                    } else {
                        val started =
                            runCatching {
                                val player =
                                    activePlayer ?: MediaPlayer().apply {
                                        setDataSource(context, part.partUri)
                                        setOnCompletionListener { isPlaying = false }
                                        prepare()
                                        activePlayer = this
                                    }
                                player.start()
                                true
                            }.getOrDefault(false)
                        isPlaying = started
                    }
                },
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("mms_audio_toggle_${part.partId}"),
            ) {
                Surface(
                    color = if (isOutbound) colors.onPrimaryContainer else colors.primaryContainer,
                    shape = CircleShape,
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause audio" else "Play audio",
                            tint = if (isOutbound) colors.primaryContainer else colors.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = part.filename ?: "Voice note",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = pillFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = durationLabel ?: "Audio clip",
                    style = MaterialTheme.typography.labelSmall,
                    color = subFg,
                    maxLines = 1,
                )
            }

            Icon(
                imageVector = Icons.Outlined.AudioFile,
                contentDescription = null,
                tint = subFg,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun MmsVCardAttachmentCard(
    part: ThreadMmsPart,
    isOutbound: Boolean,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val contactDisplayName by produceState<String?>(initialValue = null, key1 = part.partUri.toString()) {
        value =
            withContext(Dispatchers.IO) {
                extractVCardFormattedName(context, part.partUri)
            }
    }
    val cardBg = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.12f) else colors.surfaceContainerLow
    val cardFg = if (isOutbound) colors.onPrimaryContainer else colors.onSurface
    val subFg = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.78f) else colors.onSurfaceVariant

    Surface(
        color = cardBg,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.25f) else colors.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("mms_attachment_chip_${part.partId}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.16f) else colors.secondaryContainer,
                shape = CircleShape,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.ContactPage,
                        contentDescription = "Contact card",
                        tint = if (isOutbound) colors.onPrimaryContainer else colors.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = contactDisplayName ?: part.filename ?: "Contact card",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = cardFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text =
                        part.filename
                            ?.takeIf { contactDisplayName != null && it != contactDisplayName }
                            ?.let { "Contact card · $it" }
                            ?: "Contact card · vCard",
                    style = MaterialTheme.typography.labelSmall,
                    color = subFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun extractVideoPosterMeta(
    context: Context,
    uri: Uri,
): VideoPosterMeta {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val durationMs =
            retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
        val frame =
            retriever
                .getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?.asImageBitmap()
        VideoPosterMeta(
            thumbnail = frame,
            durationLabel = durationMs?.let(::formatMediaDuration),
        )
    } catch (_: Throwable) {
        VideoPosterMeta()
    } finally {
        runCatching { retriever.release() }
    }
}

private fun extractMediaDurationLabel(
    context: Context,
    uri: Uri,
): String? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull()
            ?.let(::formatMediaDuration)
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

private fun extractVCardFormattedName(
    context: Context,
    uri: Uri,
): String? {
    return runCatching {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
            repeat(40) {
                val line = reader.readLine() ?: return@use null
                if (line.startsWith("FN", ignoreCase = true) && line.contains(':')) {
                    val value = line.substringAfter(':').trim()
                    if (value.isNotEmpty()) return@use value
                }
            }
            null
        }
    }.getOrNull()
}

private fun formatMediaDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(1L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}

@Composable
private fun MmsAttachmentFileChip(
    part: ThreadMmsPart,
    isOutbound: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val chipBg = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.10f) else colors.surfaceContainerLow
    val chipFg = if (isOutbound) colors.onPrimaryContainer else colors.onSurface
    val subFg = if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.78f) else colors.onSurfaceVariant
    val icon =
        when {
            part.isAudio -> Icons.Outlined.AudioFile
            part.isVideo -> Icons.Outlined.Videocam
            part.isVCard -> Icons.Outlined.ContactPage
            else -> Icons.Outlined.Description
        }
    val typeLabel =
        when {
            part.isAudio -> "Audio attachment"
            part.isVideo -> "Video attachment"
            part.isVCard -> "Contact card"
            else -> part.contentType
        }

    Surface(
        color = chipBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (isOutbound) colors.onPrimaryContainer.copy(alpha = 0.25f) else colors.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("mms_attachment_chip_${part.partId}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = typeLabel,
                tint = chipFg,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = part.filename ?: typeLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = chipFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = typeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = subFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun LocalMmsImageThumbnail(
    uriString: String,
    contentDescription: String,
    maxDimensionPx: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = uriString, key2 = maxDimensionPx) {
        value =
            withContext(Dispatchers.IO) {
                decodeSampledLocalImage(context, uriString, maxDimensionPx)
            }
    }

    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = modifier,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Image,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

private fun decodeSampledLocalImage(
    context: Context,
    uriString: String,
    maxDimensionPx: Int,
): ImageBitmap? {
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val boundsOk =
        runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            bounds.outWidth > 0 && bounds.outHeight > 0
        }.getOrDefault(false)
    if (!boundsOk) return null

    var sampleSize = 1
    while (bounds.outWidth / (sampleSize * 2) >= maxDimensionPx &&
        bounds.outHeight / (sampleSize * 2) >= maxDimensionPx
    ) {
        sampleSize *= 2
    }

    val decodeOpts =
        BitmapFactory.Options().apply {
            inSampleSize = max(1, sampleSize)
        }
    return runCatching {
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
        }
    }.getOrNull()
}

private fun formatAttachmentSizeText(sizeBytes: Long): String? =
    when {
        sizeBytes >= 1024L -> "${sizeBytes / 1024L} KB"
        sizeBytes > 0L -> "$sizeBytes B"
        else -> null
    }

@Composable
private fun ConversationMessageListItem(
    entry: ConversationMessageEntry,
    state: ConversationMoveUiState,
    selectedItem: EvaluatedSmsMessage?,
    onSelectMessage: (String) -> Unit,
    onRetryFailedMessage: (String) -> Unit,
    onRetryMmsDownload: (Long) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val dateSeparatorLabel = entry.dateSeparatorLabel
        if (dateSeparatorLabel != null) {
            ConversationDateSeparator(
                label = dateSeparatorLabel,
                modifier =
                    Modifier.padding(
                        top = if (entry.isFirstMessage) 2.dp else 16.dp,
                        bottom = 10.dp,
                    ),
            )
        } else if (entry.topGapDp > 0) {
            Spacer(modifier = Modifier.height(entry.topGapDp.dp))
        }

        val outboundMeta = entry.outboundMeta
        val mmsMeta = state.mmsMetaByMessageId[entry.item.sms.messageId]
        if (outboundMeta != null) {
            OutboundSmsBubble(
                item = entry.item,
                meta = outboundMeta,
                mmsMeta = mmsMeta,
                isFirstInGroup = entry.isFirstInGroup,
                onRetryClick = { onRetryFailedMessage(outboundMeta.providerUri) },
            )
        } else {
            val isHighlighted =
                entry.item.sms.messageId == state.highlightedMessageId ||
                    (
                        state.activeSheetMode != ActiveSheetMode.NONE &&
                            entry.item.sms.messageId == selectedItem?.sms?.messageId
                    )
            IncomingSmsBubble(
                item = entry.item,
                mmsMeta = mmsMeta,
                isHighlighted = isHighlighted,
                isFirstInGroup = entry.isFirstInGroup,
                onClick = { onSelectMessage(entry.item.sms.messageId) },
                onRetryMmsDownload = {
                    if (mmsMeta != null) onRetryMmsDownload(mmsMeta.mmsId)
                },
            )
        }
    }
}

@Composable
private fun ConversationReplyBar(
    draft: String,
    pendingAttachments: List<DraftMmsAttachment>,
    mmsBudget: MmsDraftBudgetState?,
    selectedSimLabel: String,
    availableSims: List<ActiveSimSlot>,
    hasReadPhoneStatePermission: Boolean,
    canSend: Boolean,
    onDraftChanged: (String) -> Unit,
    onSendClick: () -> Unit,
    onAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit,
    onSelectSim: (Int) -> Unit,
    onRequestSimPermissionRationale: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var attachMenuExpanded by remember { mutableStateOf(false) }
    val isMms = pendingAttachments.isNotEmpty()
    val segmentMetrics = remember(draft) { SmsSegmentCounter.calculate(draft) }
    val effectiveMmsBudget =
        if (isMms) {
            mmsBudget ?: remember(pendingAttachments, draft) {
                MmsDraftBudgetState.fromFallbackSizes(
                    attachments = pendingAttachments,
                    textBody = draft,
                )
            }
        } else {
            null
        }
    val statusText = effectiveMmsBudget?.formatBudgetLabel() ?: segmentMetrics.formatSummary()
    val statusColor =
        if (effectiveMmsBudget?.isOverBudget == true) {
            colors.error
        } else {
            colors.onSurfaceVariant
        }

    Surface(
        color = colors.surfaceContainerLowest,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        shadowElevation = 6.dp,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("conversation_reply_bar"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding(),
        ) {
            HorizontalDivider(
                thickness = 1.dp,
                color = colors.outlineVariant.copy(alpha = 0.45f),
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Metadata Row: Dual-SIM chip + live GSM-7/UCS-2 segment counter or MMS byte budget
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConversationReplySimChip(
                        selectedSimLabel = selectedSimLabel,
                        availableSims = availableSims,
                        hasReadPhoneStatePermission = hasReadPhoneStatePermission,
                        onSelectSim = onSelectSim,
                        onRequestSimPermissionRationale = onRequestSimPermissionRationale,
                    )

                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor,
                        modifier = Modifier.testTag("conversation_segment_counter"),
                    )
                }

                // Middle Strip: Removable draft attachment thumbnails / file chips
                if (pendingAttachments.isNotEmpty()) {
                    ConversationReplyAttachmentStrip(
                        pendingAttachments = pendingAttachments,
                        onRemoveAttachment = onRemoveAttachment,
                    )
                }

                // Input Row: Attach icon button + multi-line SMS/MMS input + circular Send button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Box {
                        val hasSplitPickers = onAttachVisualMediaClick != null || onAttachDocumentClick != null
                        Surface(
                            color = colors.surfaceContainerLow,
                            shape = CircleShape,
                            modifier = Modifier.size(48.dp),
                        ) {
                            IconButton(
                                onClick = {
                                    if (hasSplitPickers) {
                                        attachMenuExpanded = true
                                    } else {
                                        onAttachClick()
                                    }
                                },
                                modifier =
                                    Modifier
                                        .size(48.dp)
                                        .testTag("conversation_attach_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AttachFile,
                                    contentDescription = "Attach file",
                                    tint = colors.onSurfaceVariant,
                                )
                            }
                        }

                        if (hasSplitPickers) {
                            DropdownMenu(
                                expanded = attachMenuExpanded,
                                onDismissRequest = { attachMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Photos & videos") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.PhotoLibrary,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        attachMenuExpanded = false
                                        (onAttachVisualMediaClick ?: onAttachClick).invoke()
                                    },
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("conversation_attach_menu_media"),
                                )
                                DropdownMenuItem(
                                    text = { Text("Audio & contact card") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Description,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        attachMenuExpanded = false
                                        (onAttachDocumentClick ?: onAttachClick).invoke()
                                    },
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("conversation_attach_menu_files"),
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = draft,
                        onValueChange = onDraftChanged,
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("conversation_reply_input"),
                        textStyle = MaterialTheme.typography.bodyLarge,
                        label = { Text("Reply") },
                        placeholder = {
                            Text(
                                text = "Write a reply",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        },
                        maxLines = 4,
                        shape = RoundedCornerShape(24.dp),
                        colors =
                            OutlinedTextFieldDefaults.colors(
                                focusedTextColor = colors.onSurface,
                                unfocusedTextColor = colors.onSurface,
                                focusedPlaceholderColor = colors.onSurfaceVariant,
                                unfocusedPlaceholderColor = colors.onSurfaceVariant,
                                focusedBorderColor = colors.primary,
                                unfocusedBorderColor = colors.outlineVariant.copy(alpha = 0.6f),
                                focusedContainerColor = colors.surfaceContainerLow,
                                unfocusedContainerColor = colors.surfaceContainerLow,
                            ),
                    )

                    Surface(
                        color = if (canSend) colors.primaryContainer else colors.surfaceContainerHigh,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("conversation_send_button")
                                .clickable(enabled = canSend, onClick = onSendClick),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = if (isMms) "Send MMS" else "Send SMS",
                                tint = if (canSend) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationReplySimChip(
    selectedSimLabel: String,
    availableSims: List<ActiveSimSlot>,
    hasReadPhoneStatePermission: Boolean,
    onSelectSim: (Int) -> Unit,
    onRequestSimPermissionRationale: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var simMenuExpanded by remember { mutableStateOf(false) }

    Box {
        SimSelectorChip(
            label = selectedSimLabel,
            onClickLabel =
                if (!hasReadPhoneStatePermission) {
                    "Request SIM permission"
                } else {
                    "Switch SIM"
                },
            onClick = {
                when {
                    !hasReadPhoneStatePermission -> onRequestSimPermissionRationale()
                    availableSims.size > 1 -> simMenuExpanded = true
                }
            },
            borderColor = colors.primary.copy(alpha = 0.5f),
            contentColor = colors.onSecondaryContainer,
            labelStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("conversation_sim_chip"),
        )

        DropdownMenu(
            expanded = simMenuExpanded,
            onDismissRequest = { simMenuExpanded = false },
        ) {
            for (sim in availableSims) {
                DropdownMenuItem(
                    text = { Text(sim.chipLabel) },
                    onClick = {
                        simMenuExpanded = false
                        onSelectSim(sim.subscriptionId)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
private fun ConversationReplyAttachmentStrip(
    pendingAttachments: List<DraftMmsAttachment>,
    onRemoveAttachment: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 2.dp)
                .testTag("conversation_attachment_strip"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        pendingAttachments.forEachIndexed { index, attachment ->
            if (attachment.isImage) {
                Box(modifier = Modifier.size(56.dp)) {
                    LocalMmsImageThumbnail(
                        uriString = attachment.uri,
                        contentDescription = attachment.displayName,
                        maxDimensionPx = 192,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(12.dp)),
                    )
                    IconButton(
                        onClick = { onRemoveAttachment(attachment.uri) },
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 12.dp, y = (-12).dp)
                                .size(48.dp)
                                .testTag("remove_attachment_$index"),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(colors.inverseSurface.copy(alpha = 0.85f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove ${attachment.displayName}",
                                tint = colors.inverseOnSurface,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            } else {
                val chipIcon =
                    when {
                        attachment.isVCard -> Icons.Outlined.ContactPage
                        attachment.isAudio -> Icons.Outlined.AudioFile
                        attachment.isVideo -> Icons.Outlined.Videocam
                        else -> Icons.Outlined.Description
                    }
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
                    modifier = Modifier.heightIn(min = 56.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = chipIcon,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = attachment.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 132.dp),
                        )
                        IconButton(
                            onClick = { onRemoveAttachment(attachment.uri) },
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("remove_attachment_$index"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove ${attachment.displayName}",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MessageActionsBottomSheetContent(
    detectedOtp: String?,
    selectedCustomFolderName: String?,
    onCopyOtp: () -> Unit,
    onCopyMessage: () -> Unit,
    onMoveAndSetRuleClick: () -> Unit,
    onBlockSenderClick: () -> Unit,
    onReportSpam1909Click: () -> Unit,
    onMoveToTrashClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLowest,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        shadowElevation = 12.dp,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("message_actions_bottom_sheet"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(top = 12.dp, bottom = 18.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(32.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(colors.outlineVariant),
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Message actions",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                if (detectedOtp != null) {
                    Surface(
                        color = colors.primaryContainer,
                        shape = CircleShape,
                        modifier = Modifier.testTag("message_actions_otp_badge"),
                    ) {
                        Text(
                            text = "OTP $detectedOtp",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (detectedOtp != null) {
                    Button(
                        onClick = onCopyOtp,
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary,
                            ),
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("message_action_copy_otp"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Key,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Copy OTP",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
                OutlinedButton(
                    onClick = onCopyMessage,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colors.outline),
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("message_action_copy_message"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Copy message",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(
                thickness = 1.dp,
                color = colors.outlineVariant.copy(alpha = 0.6f),
            )
            Spacer(modifier = Modifier.height(4.dp))

            MessageActionRow(
                icon = Icons.AutoMirrored.Outlined.DriveFileMove,
                title = "Move & Set Rule",
                subtitle =
                    selectedCustomFolderName?.let { "Custom folder: $it" }
                        ?: "Move to category or custom folder",
                tint = colors.onSurface,
                testTag = "message_action_move_and_set_rule",
                onClick = onMoveAndSetRuleClick,
            )
            MessageActionRow(
                icon = Icons.Outlined.Block,
                title = "Block sender",
                subtitle = "Suppress future alerts from this sender on device",
                tint = colors.onSurface,
                testTag = "message_action_block_sender",
                onClick = onBlockSenderClick,
            )
            MessageActionRow(
                icon = Icons.Outlined.Report,
                title = "Report spam to 1909",
                subtitle = "Prepare TRAI DND complaint with confirmation",
                tint = colors.onSurface,
                testTag = "message_action_report_1909",
                onClick = onReportSpam1909Click,
            )

            HorizontalDivider(
                thickness = 1.dp,
                color = colors.outlineVariant.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )

            MessageActionRow(
                icon = Icons.Outlined.Delete,
                title = "Move to Trash",
                subtitle = null,
                tint = colors.error,
                testTag = "message_action_move_to_trash",
                onClick = onMoveToTrashClick,
            )
        }
    }
}

@Composable
private fun MessageActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String?,
    tint: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .testTag(testTag),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = tint,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CustomFolderPickerOverlay(
    existingFolders: List<String>,
    selectedFolderName: String?,
    onSelectFolder: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var newFolderName by remember { mutableStateOf("") }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.onSurface.copy(alpha = 0.45f))
                .clickable(onClick = onDismiss)
                .testTag("custom_folder_picker_overlay"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = colors.surfaceContainerLowest,
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 12.dp,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .clickable(enabled = false, onClick = {})
                    .testTag("custom_folder_picker_card"),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Choose or create folder",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Pick an existing custom folder or create a new one stored offline on your device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )

                if (existingFolders.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (folder in existingFolders) {
                            val isSelected = folder.equals(selectedFolderName, ignoreCase = true)
                            Surface(
                                color = if (isSelected) colors.secondaryContainer else colors.surfaceContainerLow,
                                shape = RoundedCornerShape(12.dp),
                                border =
                                    BorderStroke(
                                        1.dp,
                                        if (isSelected) colors.primary else colors.outlineVariant,
                                    ),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable(role = Role.Button) { onSelectFolder(folder) }
                                        .testTag("custom_folder_option_$folder"),
                            ) {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Folder,
                                        contentDescription = null,
                                        tint = if (isSelected) colors.onSecondaryContainer else colors.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = folder,
                                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                        color = if (isSelected) colors.onSecondaryContainer else colors.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = colors.onSecondaryContainer,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("New folder name") },
                    placeholder = { Text("e.g., Bills, Travel, Receipts") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("custom_folder_name_input"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("custom_folder_cancel_button"),
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onSelectFolder(newFolderName.trim()) },
                        enabled = newFolderName.trim().isNotEmpty(),
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("custom_folder_save_button"),
                    ) {
                        Text("Use folder")
                    }
                }
            }
        }
    }
}

@Composable
fun MoveMessageBottomSheetContent(
    senderDisplay: String,
    decision: ClassificationDecision,
    selectedDestination: SmsCategory,
    selectedScope: RuleScope,
    selectedCustomFolderName: String? = null,
    onWhyCardClick: () -> Unit,
    onSelectDestination: (SmsCategory) -> Unit,
    onSelectScope: (RuleScope) -> Unit,
    onPrimaryMoveClick: () -> Unit,
    onJustThisMessageClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val destinations =
        listOf(
            SmsCategory.TRANSACTIONS,
            SmsCategory.PROMOTIONS,
            SmsCategory.PERSONAL,
            SmsCategory.CUSTOM_FOLDER,
        )

    Surface(
        color = colors.surfaceContainerLowest,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        shadowElevation = 12.dp,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("move_message_bottom_sheet"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(top = 12.dp, bottom = 18.dp),
        ) {
            // Drag Handle
            Box(
                modifier =
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(32.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(colors.outlineVariant),
            )

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Move message & set rule",
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface,
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Compact Soft-Slate "Why is this here?" Info Card
            Surface(
                color = colors.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onWhyCardClick)
                        .testTag("why_is_this_here_card"),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = "Why is this here info",
                        tint = colors.onSurfaceVariant,
                        modifier =
                            Modifier
                                .size(20.dp)
                                .padding(top = 1.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Why is this here?",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurface,
                        )
                        Text(
                            text = decision.whyIsThisHere.compactCardSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Horizontal Destination Chips
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (dest in destinations) {
                    val isSelected = dest == selectedDestination
                    val chipLabel =
                        if (dest == SmsCategory.CUSTOM_FOLDER && !selectedCustomFolderName.isNullOrBlank()) {
                            selectedCustomFolderName
                        } else {
                            dest.displayName
                        }
                    DestinationChip(
                        category = dest,
                        label = chipLabel,
                        isSelected = isSelected,
                        onClick = { onSelectDestination(dest) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Section Label
            Text(
                text = "Apply to future messages from $senderDisplay",
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Stacked Selectable Radio Cards (Scoped rules only — no whole-sender override)
            val similarSubtitle = buildSimilarSubtitle(decision.labels)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ScopedRuleRadioCard(
                    title = "Only similar messages from $senderDisplay",
                    subtitle = similarSubtitle,
                    isSelected = selectedScope == RuleScope.SIMILAR_MESSAGES,
                    testTag = "radio_card_similar",
                    onClick = { onSelectScope(RuleScope.SIMILAR_MESSAGES) },
                )

                ScopedRuleRadioCard(
                    title = "All non-OTP messages from $senderDisplay",
                    subtitle = "Moves promos & general updates. Protects OTPs and debit alerts.",
                    isSelected = selectedScope == RuleScope.ALL_NON_OTP,
                    testTag = "radio_card_all_non_otp",
                    onClick = { onSelectScope(RuleScope.ALL_NON_OTP) },
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Primary Action CTA
            Button(
                onClick = onPrimaryMoveClick,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer,
                    ),
                shape = CircleShape,
                contentPadding = PaddingValues(vertical = 12.dp, horizontal = 20.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("primary_move_cta"),
            ) {
                val targetLabel =
                    if (selectedDestination == SmsCategory.CUSTOM_FOLDER &&
                        !selectedCustomFolderName.isNullOrBlank()
                    ) {
                        selectedCustomFolderName
                    } else {
                        selectedDestination.displayName
                    }
                Text(
                    text = "Move to $targetLabel",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Secondary Action CTA
            TextButton(
                onClick = onJustThisMessageClick,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("just_this_message_cta"),
            ) {
                Text(
                    text = "Just this message",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.primary,
                )
            }
        }
    }
}

@Composable
private fun DestinationChip(
    category: SmsCategory,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
            )
        },
        leadingIcon =
            if (isSelected) {
                {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                    )
                }
            } else {
                null
            },
        shape = CircleShape,
        colors =
            FilterChipDefaults.filterChipColors(
                containerColor = colors.surfaceContainerLow,
                labelColor = colors.onSurfaceVariant,
                iconColor = colors.onSurfaceVariant,
                selectedContainerColor = colors.secondaryContainer,
                selectedLabelColor = colors.onSecondaryContainer,
                selectedLeadingIconColor = colors.onSecondaryContainer,
            ),
        border =
            FilterChipDefaults.filterChipBorder(
                enabled = true,
                selected = isSelected,
                borderColor = colors.outlineVariant.copy(alpha = 0.65f),
                selectedBorderColor = Color.Transparent,
                selectedBorderWidth = 0.dp,
            ),
        modifier =
            Modifier
                .minimumInteractiveComponentSize()
                .semantics {
                    role = Role.RadioButton
                    selected = isSelected
                }.testTag("dest_chip_${category.name}"),
    )
}

@Composable
private fun ScopedRuleRadioCard(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bgColor =
        if (isSelected) {
            colors.secondaryContainer.copy(alpha = 0.25f)
        } else {
            colors.surfaceContainerLowest
        }
    val border =
        if (isSelected) {
            BorderStroke(2.dp, colors.primary)
        } else {
            BorderStroke(1.dp, colors.outlineVariant)
        }
    val ringColor = if (isSelected) colors.primary else colors.onSurfaceVariant

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(16.dp),
        border = border,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.RadioButton, onClick = onClick)
                .semantics { selected = isSelected }
                .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier =
                    Modifier
                        .padding(top = 2.dp)
                        .size(20.dp)
                        .border(width = 2.dp, color = ringColor, shape = CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Box(
                        modifier =
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(colors.primary),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Requirement 11 & Acceptance Criterion 5:
 * Dedicated `Why is this here?` sheet displaying both the parsed TRAI suffix prior signal
 * and the winning content anchor or scoped user rule, with an interactive Edit rule action.
 */
@Composable
fun WhyIsThisHereSheetContent(
    senderDisplay: String,
    decision: ClassificationDecision,
    onEditRuleClick: () -> Unit,
    onRemoveRuleClick: (String) -> Unit,
    onCloseClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val why = decision.whyIsThisHere

    Surface(
        color = colors.surfaceContainerLowest,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        shadowElevation = 12.dp,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("why_is_this_here_sheet"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(32.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(colors.outlineVariant),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Why is this here?",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface,
                )
                IconButton(
                    onClick = onCloseClick,
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = colors.onSurfaceVariant,
                    )
                }
            }

            // 1. Parsed TRAI Suffix Prior Signal
            WhySignalDetailRow(
                label = "TRAI Header Signal",
                primaryValue = "$senderDisplay • ${why.traiSignalSummary}",
                secondaryValue = "Parsed suffix: ${decision.traiHeader.displaySubtitle}",
                testTag = "why_trai_signal_row",
            )

            // 2. Winning Content Anchor or Scoped User Rule
            val ruleHeading =
                if (why.appliedScopedRule != null) {
                    "Winning Scoped User Rule"
                } else {
                    "Winning Content Intent / Anchor"
                }
            WhySignalDetailRow(
                label = ruleHeading,
                primaryValue = why.winningSignalSummary,
                secondaryValue = "Rule ID: ${decision.winningRuleId} • Pack v${decision.rulePackVersion}",
                testTag = "why_winning_rule_row",
            )

            // 3. Passbook Ledger Gate Status
            Surface(
                color = colors.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Passbook & Alert Gate",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurface,
                        )
                        Text(
                            text = "Placed in ${decision.category.displayName} • ${why.passbookNote}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Edit Rule Action (Acceptance Criterion 5)
            OutlinedButton(
                onClick = onEditRuleClick,
                shape = CircleShape,
                border = BorderStroke(1.5.dp, colors.primary),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("why_edit_rule_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (why.appliedScopedRule != null) "Edit rule" else "Set or edit rule",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.primary,
                )
            }

            if (why.appliedScopedRule != null) {
                TextButton(
                    onClick = { onRemoveRuleClick(why.appliedScopedRule!!.ruleId) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("why_remove_rule_button"),
                ) {
                    Text(
                        text = "Remove scoped rule",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun WhySignalDetailRow(
    label: String,
    primaryValue: String,
    secondaryValue: String,
    testTag: String,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(testTag),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
            )
            Text(
                text = primaryValue,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
            )
            Text(
                text = secondaryValue,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

private fun buildSimilarSubtitle(labels: Set<MessageLabel>): String =
    if (labels.contains(MessageLabel.LOAN) && labels.contains(MessageLabel.OFFER)) {
        "Matches Loan & Offer templates. Keeps OTPs, debits & balance alerts in Transactions."
    } else if (labels.isNotEmpty()) {
        val labelSummary = labels.take(2).joinToString(" & ") { it.displayName }
        "Matches $labelSummary templates. Keeps OTPs, debits & balance alerts in Transactions."
    } else {
        "Matches similar message templates. Keeps OTPs, debits & balance alerts in Transactions."
    }

private val THREAD_DATE_SAME_YEAR_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

private val THREAD_DATE_OTHER_YEAR_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

private fun Long.toLocalDateOrNull(): LocalDate? =
    runCatching {
        Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()
    }.getOrNull()

private fun formatThreadDateSeparator(date: LocalDate): String {
    val today = LocalDate.now(ZoneId.systemDefault())
    return when {
        date == today -> "Today"
        date == today.minusDays(1) -> "Yesterday"
        date.year == today.year -> date.format(THREAD_DATE_SAME_YEAR_FORMATTER)
        else -> date.format(THREAD_DATE_OTHER_YEAR_FORMATTER)
    }
}

private fun decodeConversationContactPhoto(
    context: Context,
    uriString: String,
): ImageBitmap? {
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream)?.asImageBitmap()
        }
    }.getOrNull()
}

private fun extractSenderInitials(rawSender: String): String? {
    val trimmed = rawSender.trim()
    if (trimmed.isEmpty()) return null
    val lettersOnly = trimmed.filter { it.isLetter() }
    if (lettersOnly.isEmpty()) return null

    // Handle TRAI-style hyphenated headers like "AX-HDFCBK-S" -> "HD"
    if (trimmed.contains('-')) {
        val coreSegment =
            trimmed
                .split('-')
                .filter { segment -> segment.length >= 3 && segment.any { it.isLetter() } }
                .maxByOrNull { it.length }
        if (!coreSegment.isNullOrBlank()) {
            return coreSegment.filter { it.isLetterOrDigit() }.take(2).uppercase(Locale.ENGLISH)
        }
    }

    val words = trimmed.split(Regex("\\s+")).filter { word -> word.any { it.isLetter() } }
    return when {
        words.size >= 2 -> {
            val first = words[0].firstOrNull { it.isLetter() }
            val second = words[1].firstOrNull { it.isLetter() }
            listOfNotNull(first, second).joinToString("").uppercase(Locale.ENGLISH).ifEmpty { null }
        }
        else -> lettersOnly.take(2).uppercase(Locale.ENGLISH)
    }
}
