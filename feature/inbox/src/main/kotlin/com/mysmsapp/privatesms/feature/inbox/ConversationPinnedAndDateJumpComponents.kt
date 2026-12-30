package com.mysmsapp.privatesms.feature.inbox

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val PINNED_PREVIEW_MAX_LENGTH = 160
private const val PINNED_STACK_MAX_SEGMENTS = 4
private const val PINNED_SHEET_MAX_HEIGHT_DP = 420
private val PINNED_PREVIEW_WHITESPACE_REGEX = Regex("\\s+")

/**
 * UI representation of a pinned message rendered in the sticky banner and pinned-messages sheet.
 */
data class PinnedConversationMessageUiModel(
    val messageId: String,
    val previewText: String,
    val messageTimestampEpochMillis: Long,
    val isVerifiedProviderBacked: Boolean = false,
    val pinnedAtEpochMillis: Long = 0L,
)

internal fun PinnedMessageEntity.toUiModel(isVerifiedProviderBacked: Boolean = false): PinnedConversationMessageUiModel =
    PinnedConversationMessageUiModel(
        messageId = messageId,
        previewText = previewText,
        messageTimestampEpochMillis = messageTimestampEpochMillis,
        isVerifiedProviderBacked = isVerifiedProviderBacked,
        pinnedAtEpochMillis = pinnedAtEpochMillis,
    )

internal fun buildPinnedMessagePreview(
    body: String,
    attachmentFallback: String,
): String {
    val collapsed =
        body
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(PINNED_PREVIEW_WHITESPACE_REGEX, " ")
            .trim()
    val candidate = collapsed.ifEmpty { attachmentFallback }
    return if (candidate.length <= PINNED_PREVIEW_MAX_LENGTH) {
        candidate
    } else {
        candidate.take(PINNED_PREVIEW_MAX_LENGTH - 1).trimEnd() + "…"
    }
}

/**
 * Resolves the canonical message ID of the first message (in ascending chronological order) whose
 * timestamp falls on or after the start of [targetEpochDay] in [zoneId].
 *
 * Returns `null` when all supplied messages occur strictly before the selected local day.
 */
internal fun resolveMessageIdForDateJump(
    messages: List<EvaluatedSmsMessage>,
    targetEpochDay: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String? {
    if (messages.isEmpty()) return null
    val startOfDayEpochMillis =
        LocalDate
            .ofEpochDay(targetEpochDay)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
    var bestMessageId: String? = null
    var bestTimestamp = Long.MAX_VALUE
    for (message in messages) {
        val timestamp = message.sms.timestampEpochMs
        if (timestamp >= startOfDayEpochMillis && (bestMessageId == null || timestamp < bestTimestamp)) {
            bestTimestamp = timestamp
            bestMessageId = message.sms.messageId
        }
    }
    return bestMessageId
}

/**
 * Sticky pinned message banner shown directly below the conversation top bar.
 *
 * When multiple messages are pinned, displays a vertical stacked-bar indicator, a compact
 * `position/total` label, tap-to-jump-and-cycle behavior (newest-pinned-first), and a list button
 * to open the full [ConversationPinnedMessagesSheet].
 */
@Composable
internal fun ConversationPinnedMessageBanner(
    pinnedMessages: List<PinnedConversationMessageUiModel>,
    activeIndex: Int,
    onJumpClick: () -> Unit,
    onUnpinClick: () -> Unit,
    onOpenListClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (pinnedMessages.isEmpty()) return
    val clampedIndex = activeIndex.coerceIn(0, pinnedMessages.lastIndex)
    val activePin = pinnedMessages[clampedIndex]
    val totalCount = pinnedMessages.size
    val isMultiPin = totalCount > 1

    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val bannerLabel =
        if (isMultiPin) {
            stringResource(R.string.inbox_pinned_banner_count_label, clampedIndex + 1, totalCount)
        } else {
            stringResource(R.string.inbox_pinned_banner_label)
        }
    val jumpActionLabel =
        stringResource(
            if (isMultiPin) {
                R.string.inbox_pinned_banner_jump_cycle_action
            } else {
                R.string.inbox_pinned_banner_jump_action
            },
        )
    val bannerSummaryCd =
        if (isMultiPin) {
            stringResource(
                R.string.inbox_pinned_banner_multi_cd,
                clampedIndex + 1,
                totalCount,
                activePin.previewText,
            )
        } else {
            stringResource(
                R.string.inbox_pinned_banner_cd,
                activePin.previewText,
            )
        }

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_pinned_banner"),
    ) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = jumpActionLabel,
                                onClick = onJumpClick,
                            ).semantics(mergeDescendants = true) {
                                contentDescription = bannerSummaryCd
                            }.testTag("conversation_pinned_banner_jump"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isMultiPin) {
                        PinnedMessageStackIndicator(
                            totalCount = totalCount,
                            activeIndex = clampedIndex,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.PushPin,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    val textMaxLines = adaptiveMaxLines()
                    val textOverflow = adaptiveTextOverflow()
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = bannerLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.primary,
                            maxLines = textMaxLines,
                            overflow = textOverflow,
                            modifier = Modifier.testTag("conversation_pinned_banner_label"),
                        )
                        Text(
                            text = activePin.previewText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                            maxLines = textMaxLines,
                            overflow = textOverflow,
                            modifier = Modifier.testTag("conversation_pinned_banner_preview"),
                        )
                    }
                }
                if (isMultiPin) {
                    IconButton(
                        onClick = onOpenListClick,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("conversation_pinned_banner_list"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.FormatListBulleted,
                            contentDescription = stringResource(R.string.inbox_pinned_banner_list_cd, totalCount),
                            tint = colors.primary,
                        )
                    }
                }
                IconButton(
                    onClick = onUnpinClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_pinned_banner_unpin"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.inbox_pinned_banner_unpin_cd),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = extended.cardBorder,
            )
        }
    }
}

@Composable
private fun PinnedMessageStackIndicator(
    totalCount: Int,
    activeIndex: Int,
) {
    val colors = MaterialTheme.colorScheme
    val segmentCount = totalCount.coerceAtMost(PINNED_STACK_MAX_SEGMENTS)
    val activeSegment =
        if (totalCount <= PINNED_STACK_MAX_SEGMENTS) {
            activeIndex
        } else {
            ((activeIndex * (segmentCount - 1)) / (totalCount - 1)).coerceIn(0, segmentCount - 1)
        }
    val segmentHeight = (28 / segmentCount).coerceAtLeast(4).dp

    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier
                .width(4.dp)
                .testTag("conversation_pinned_banner_indicator"),
    ) {
        repeat(segmentCount) { segmentIndex ->
            Box(
                modifier =
                    Modifier
                        .width(3.dp)
                        .height(segmentHeight)
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            if (segmentIndex == activeSegment) {
                                colors.primary
                            } else {
                                colors.outlineVariant
                            },
                        ),
            )
        }
    }
}

/**
 * `FLAG_SECURE`-protected modal bottom sheet listing all pinned messages in reverse chronological
 * (newest-pinned-first) order with tap-to-jump, per-item unpin, and unpin-all actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationPinnedMessagesSheet(
    pinnedMessages: List<PinnedConversationMessageUiModel>,
    activeIndex: Int,
    onJumpToMessage: (String) -> Unit,
    onUnpinMessage: (String) -> Unit,
    onUnpinAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val zoneId = ZoneId.systemDefault()
    val timestampFormatter =
        remember(locale) {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
        }
    var showUnpinAllConfirmDialog by remember { mutableStateOf(false) }

    if (showUnpinAllConfirmDialog && pinnedMessages.isNotEmpty()) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.inbox_pinned_unpin_all_confirm_title),
            impactSummary =
                pluralStringResource(
                    R.plurals.inbox_pinned_unpin_all_confirm_body,
                    pinnedMessages.size,
                    pinnedMessages.size,
                ),
            confirmLabel = stringResource(R.string.inbox_pinned_sheet_unpin_all),
            onConfirm = {
                showUnpinAllConfirmDialog = false
                onUnpinAll()
            },
            onDismiss = { showUnpinAllConfirmDialog = false },
            dialogTestTag = "conversation_pinned_unpin_all_confirm_dialog",
            confirmTestTag = "conversation_pinned_unpin_all_confirm_button",
            dismissTestTag = "conversation_pinned_unpin_all_cancel_button",
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        )
    }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "conversation_pinned_messages_sheet",
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
        ) {
            AdaptiveHeaderRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 12.dp, bottom = 8.dp),
                titleContent = { titleModifier ->
                    Text(
                        text = stringResource(R.string.inbox_pinned_sheet_title, pinnedMessages.size),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        modifier =
                            titleModifier
                                .semantics { heading() }
                                .testTag("conversation_pinned_sheet_title"),
                    )
                },
                trailingContent = {
                    if (pinnedMessages.isNotEmpty()) {
                        TextButton(
                            onClick = { showUnpinAllConfirmDialog = true },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("conversation_pinned_sheet_unpin_all"),
                        ) {
                            Text(
                                text = stringResource(R.string.inbox_pinned_sheet_unpin_all),
                                color = colors.error,
                            )
                        }
                    }
                },
            )
            HorizontalDivider(thickness = 1.dp, color = extended.cardBorder)
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = PINNED_SHEET_MAX_HEIGHT_DP.dp)
                        .testTag("conversation_pinned_sheet_list"),
            ) {
                itemsIndexed(
                    items = pinnedMessages,
                    key = { _, item -> item.messageId },
                ) { index, item ->
                    val formattedTime =
                        remember(item.messageTimestampEpochMillis, timestampFormatter, zoneId) {
                            if (item.messageTimestampEpochMillis > 0L) {
                                Instant
                                    .ofEpochMilli(item.messageTimestampEpochMillis)
                                    .atZone(zoneId)
                                    .format(timestampFormatter)
                            } else {
                                ""
                            }
                        }
                    PinnedMessageSheetRow(
                        item = item,
                        formattedTimestamp = formattedTime,
                        isActive = index == activeIndex.coerceIn(0, pinnedMessages.lastIndex),
                        onJumpClick = { onJumpToMessage(item.messageId) },
                        onUnpinClick = { onUnpinMessage(item.messageId) },
                    )
                    if (index < pinnedMessages.lastIndex) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = extended.cardBorder,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PinnedMessageSheetRow(
    item: PinnedConversationMessageUiModel,
    formattedTimestamp: String,
    isActive: Boolean,
    onJumpClick: () -> Unit,
    onUnpinClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val itemCd = stringResource(R.string.inbox_pinned_sheet_item_cd, item.previewText)
    val unpinCd = stringResource(R.string.inbox_pinned_sheet_unpin_item_cd, item.previewText)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.inbox_pinned_banner_jump_action),
                        onClick = onJumpClick,
                    ).semantics(mergeDescendants = true) {
                        contentDescription = itemCd
                    }.testTag("conversation_pinned_sheet_item_${item.messageId}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = if (isActive) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                contentDescription = null,
                tint = if (isActive) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.previewText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (formattedTimestamp.isNotEmpty()) {
                    Text(
                        text = formattedTimestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = adaptiveMaxLines(),
                        overflow = adaptiveTextOverflow(),
                    )
                }
            }
        }
        IconButton(
            onClick = onUnpinClick,
            modifier =
                Modifier
                    .size(48.dp)
                    .testTag("conversation_pinned_sheet_unpin_${item.messageId}"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = unpinCd,
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

/**
 * Accessible status banner with polite live-region announcements for date-jump and pinned-jump
 * outcomes (e.g., no messages on/after the picked day, or pagination cap reached with a Load older
 * action).
 */
@Composable
internal fun ConversationDateJumpStatusBanner(
    message: String,
    showLoadOlderAction: Boolean,
    isLoadingOlderMessages: Boolean,
    onLoadOlderClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_date_jump_status_banner"),
    ) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DateRange,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("conversation_date_jump_status_text"),
                    )
                    if (showLoadOlderAction) {
                        TextButton(
                            onClick = onLoadOlderClick,
                            enabled = !isLoadingOlderMessages,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("conversation_date_jump_load_older"),
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        if (isLoadingOlderMessages) {
                                            R.string.inbox_thread_search_loading_older
                                        } else {
                                            R.string.inbox_thread_search_load_older
                                        },
                                    ),
                                color = colors.primary,
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("conversation_date_jump_status_dismiss"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.inbox_date_jump_status_dismiss_cd),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = extended.cardBorder,
            )
        }
    }
}

@Immutable
data class BulkUnpinUndoEvent(
    val id: Long,
    val removedPins: List<PinnedConversationMessageUiModel>,
    val previousActiveIndex: Int,
)

internal data class ConversationPinnedMessagesStrings(
    val attachmentFallback: String,
    val pinnedFeedback: String,
    val unpinnedFeedback: String,
)

@Suppress("TooManyFunctions")
internal class ConversationPinnedMessagesController(
    private val strings: ConversationPinnedMessagesStrings,
    private val onDismissSheet: () -> Unit,
    private val reportActionFeedback: (String) -> Unit,
    private val onLocalJumpToMessage: (String) -> Unit,
) {
    private var localPinnedMessages by mutableStateOf<List<PinnedConversationMessageUiModel>>(emptyList())
    private var hasLocalPinOverride by mutableStateOf(false)
    private var localActivePinnedIndex by mutableIntStateOf(0)
    private var localHasJumpedToActivePin: Boolean = false
    private var localLastJumpedPinnedMessageId: String? = null
    private var lastSyncedPinIds: List<String> = emptyList()
    private var localUndoEventCounter: Long = 0L
    private var localBulkUnpinUndoEvent by mutableStateOf<BulkUnpinUndoEvent?>(null)
    var showSheet by mutableStateOf(false)
        private set

    private var currentState: ConversationMoveUiState? = null
    private var hasSyncedEffectivePins: Boolean = false
    private var lastSyncedRawPins: List<PinnedConversationMessageUiModel>? = null
    private var lastSyncedMessages: List<EvaluatedSmsMessage>? = null
    private var lastSyncedHasMoreOlderMessages: Boolean = false
    var effectivePinnedMessages: List<PinnedConversationMessageUiModel> = emptyList()
        private set
    var effectiveActivePinnedIndex: Int = 0
        private set
    val effectivePinnedMessage: PinnedConversationMessageUiModel?
        get() = effectivePinnedMessages.getOrNull(effectiveActivePinnedIndex)
    val effectiveBulkUnpinUndoEvent: BulkUnpinUndoEvent?
        get() = currentState?.bulkUnpinUndoEvent ?: localBulkUnpinUndoEvent

    fun sync(state: ConversationMoveUiState) {
        currentState = state
        val hasExternalBridge = state.actionBridge?.onTogglePinMessage != null
        val rawPins =
            if (hasExternalBridge) {
                state.pinnedMessages
            } else if (hasLocalPinOverride) {
                localPinnedMessages
            } else {
                state.pinnedMessages.ifEmpty { localPinnedMessages }
            }
        val messages = state.messages
        val hasMoreOlderMessages = state.hasMoreOlderMessages
        val needsPinRecompute =
            !hasSyncedEffectivePins ||
                rawPins !== lastSyncedRawPins ||
                messages !== lastSyncedMessages ||
                hasMoreOlderMessages != lastSyncedHasMoreOlderMessages
        if (needsPinRecompute) {
            hasSyncedEffectivePins = true
            lastSyncedRawPins = rawPins
            lastSyncedMessages = messages
            lastSyncedHasMoreOlderMessages = hasMoreOlderMessages
            effectivePinnedMessages =
                filterEffectivePinnedMessages(
                    rawPins = rawPins,
                    messages = messages,
                    hasMoreOlderMessages = hasMoreOlderMessages,
                )
            val pinIdsChanged =
                effectivePinnedMessages.size != lastSyncedPinIds.size ||
                    effectivePinnedMessages.indices.any { index ->
                        effectivePinnedMessages[index].messageId != lastSyncedPinIds[index]
                    }
            if (pinIdsChanged) {
                lastSyncedPinIds = effectivePinnedMessages.map { it.messageId }
                localHasJumpedToActivePin = false
                localLastJumpedPinnedMessageId = null
            }
        }
        effectiveActivePinnedIndex =
            if (effectivePinnedMessages.isEmpty()) {
                0
            } else {
                val rawIndex = if (hasExternalBridge) state.activePinnedMessageIndex else localActivePinnedIndex
                rawIndex.coerceIn(0, effectivePinnedMessages.lastIndex)
            }
    }

    fun openSheet() {
        showSheet = true
    }

    fun dismissSheet() {
        showSheet = false
    }

    fun togglePinMessage(item: EvaluatedSmsMessage) {
        val bridgeToggle = currentState?.actionBridge?.onTogglePinMessage
        if (bridgeToggle != null) {
            bridgeToggle(item)
            return
        }
        val currentPins = if (hasLocalPinOverride) localPinnedMessages else effectivePinnedMessages
        if (currentPins.any { it.messageId == item.sms.messageId }) {
            removeLocalPin(item.sms.messageId)
        } else {
            val nextPinnedAt =
                maxOf(
                    System.currentTimeMillis(),
                    (currentPins.maxOfOrNull { it.pinnedAtEpochMillis } ?: 0L) + 1L,
                )
            hasLocalPinOverride = true
            localPinnedMessages =
                listOf(
                    PinnedConversationMessageUiModel(
                        messageId = item.sms.messageId,
                        previewText = buildPinnedMessagePreview(item.sms.body, strings.attachmentFallback),
                        messageTimestampEpochMillis = item.sms.timestampEpochMs,
                        pinnedAtEpochMillis = nextPinnedAt,
                    ),
                ) + currentPins
            localActivePinnedIndex = 0
            localHasJumpedToActivePin = false
            localLastJumpedPinnedMessageId = null
            localBulkUnpinUndoEvent = null
            reportActionFeedback(strings.pinnedFeedback)
        }
        onDismissSheet()
    }

    fun unpinActiveMessage() {
        val bridgeUnpin = currentState?.actionBridge?.onUnpinMessage
        if (bridgeUnpin != null) {
            bridgeUnpin()
            return
        }
        effectivePinnedMessage?.messageId?.let(::removeLocalPin)
    }

    fun unpinMessageById(targetId: String) {
        val bridgeUnpinById = currentState?.actionBridge?.onUnpinPinnedMessageById
        if (bridgeUnpinById != null) {
            bridgeUnpinById(targetId)
        } else {
            removeLocalPin(targetId)
        }
        if (effectivePinnedMessages.size <= 1) {
            showSheet = false
        }
    }

    fun unpinAllMessages() {
        val bridgeUnpinAll = currentState?.actionBridge?.onUnpinAllPinnedMessages
        if (bridgeUnpinAll != null) {
            bridgeUnpinAll()
        } else {
            val previousPins = effectivePinnedMessages
            if (previousPins.isNotEmpty()) {
                localUndoEventCounter += 1L
                localBulkUnpinUndoEvent =
                    BulkUnpinUndoEvent(
                        id = localUndoEventCounter,
                        removedPins = previousPins,
                        previousActiveIndex = effectiveActivePinnedIndex.coerceIn(0, previousPins.lastIndex),
                    )
            }
            hasLocalPinOverride = true
            localPinnedMessages = emptyList()
            localActivePinnedIndex = 0
            localHasJumpedToActivePin = false
            localLastJumpedPinnedMessageId = null
        }
        showSheet = false
    }

    fun undoUnpinAllMessages(event: BulkUnpinUndoEvent) {
        val bridgeUndo = currentState?.actionBridge?.onUndoUnpinAllPinnedMessages
        if (bridgeUndo != null) {
            bridgeUndo(event)
            return
        }
        if (event.removedPins.isEmpty()) {
            localBulkUnpinUndoEvent = null
            return
        }
        hasLocalPinOverride = true
        localPinnedMessages = event.removedPins
        localActivePinnedIndex = event.previousActiveIndex.coerceIn(0, event.removedPins.lastIndex)
        localHasJumpedToActivePin = false
        localLastJumpedPinnedMessageId = null
        localBulkUnpinUndoEvent = null
    }

    fun consumeBulkUnpinUndoEvent(eventId: Long) {
        val bridgeConsume = currentState?.actionBridge?.onConsumeBulkUnpinUndoEvent
        if (bridgeConsume != null) {
            bridgeConsume(eventId)
            return
        }
        if (localBulkUnpinUndoEvent?.id == eventId) {
            localBulkUnpinUndoEvent = null
        }
    }

    fun jumpToActivePinnedMessage() {
        val bridgeJump = currentState?.actionBridge?.onJumpToPinnedMessage
        if (bridgeJump != null) {
            bridgeJump()
            return
        }
        val pins = effectivePinnedMessages
        if (pins.isEmpty()) return
        val currentIndex = effectiveActivePinnedIndex.coerceIn(0, pins.lastIndex)
        val currentPin = pins[currentIndex]
        val shouldAdvanceFirst =
            localHasJumpedToActivePin &&
                localLastJumpedPinnedMessageId == currentPin.messageId &&
                pins.size > 1
        val targetIndex = if (shouldAdvanceFirst) (currentIndex + 1) % pins.size else currentIndex
        val targetPin = pins[targetIndex]
        localActivePinnedIndex = targetIndex
        localHasJumpedToActivePin = true
        localLastJumpedPinnedMessageId = targetPin.messageId
        onLocalJumpToMessage(targetPin.messageId)
    }

    fun jumpToPinnedMessageById(targetId: String) {
        showSheet = false
        val bridgeJumpById = currentState?.actionBridge?.onJumpToPinnedMessageById
        if (bridgeJumpById != null) {
            bridgeJumpById(targetId)
            return
        }
        val targetIdx = effectivePinnedMessages.indexOfFirst { it.messageId == targetId }
        if (targetIdx >= 0) {
            localActivePinnedIndex = targetIdx
            localHasJumpedToActivePin = true
            localLastJumpedPinnedMessageId = targetId
        }
        onLocalJumpToMessage(targetId)
    }

    private fun removeLocalPin(targetId: String) {
        val currentPins = if (hasLocalPinOverride) localPinnedMessages else effectivePinnedMessages
        hasLocalPinOverride = true
        localPinnedMessages = currentPins.filterNot { it.messageId == targetId }
        localActivePinnedIndex =
            if (localPinnedMessages.isEmpty()) 0 else localActivePinnedIndex.coerceIn(0, localPinnedMessages.lastIndex)
        localHasJumpedToActivePin = false
        localLastJumpedPinnedMessageId = null
        reportActionFeedback(strings.unpinnedFeedback)
    }

    private fun filterEffectivePinnedMessages(
        rawPins: List<PinnedConversationMessageUiModel>,
        messages: List<EvaluatedSmsMessage>,
        hasMoreOlderMessages: Boolean,
    ): List<PinnedConversationMessageUiModel> {
        if (rawPins.isEmpty() || messages.isEmpty()) return emptyList()
        var loadedMessageIds: HashSet<String>? = null
        return rawPins.filter { pin ->
            if (hasMoreOlderMessages && pin.isVerifiedProviderBacked) {
                true
            } else {
                val ids =
                    loadedMessageIds
                        ?: messages.mapTo(HashSet(messages.size)) { it.sms.messageId }.also {
                            loadedMessageIds = it
                        }
                pin.messageId in ids
            }
        }
    }
}

@Composable
internal fun rememberConversationPinnedMessagesController(
    state: ConversationMoveUiState,
    onDismissSheet: () -> Unit,
    reportActionFeedback: (String) -> Unit,
    onLocalJumpToMessage: (String) -> Unit,
    snackbarHostState: SnackbarHostState? = null,
): ConversationPinnedMessagesController {
    val attachmentFallback = stringResource(R.string.inbox_pinned_attachment_fallback)
    val pinnedFeedback = stringResource(R.string.inbox_feedback_message_pinned)
    val unpinnedFeedback = stringResource(R.string.inbox_feedback_message_unpinned)
    val strings =
        remember(attachmentFallback, pinnedFeedback, unpinnedFeedback) {
            ConversationPinnedMessagesStrings(
                attachmentFallback = attachmentFallback,
                pinnedFeedback = pinnedFeedback,
                unpinnedFeedback = unpinnedFeedback,
            )
        }
    val controller =
        remember(state.threadId, state.threadHeader.rawSender) {
            ConversationPinnedMessagesController(
                strings = strings,
                onDismissSheet = onDismissSheet,
                reportActionFeedback = reportActionFeedback,
                onLocalJumpToMessage = onLocalJumpToMessage,
            )
        }
    controller.sync(state)
    if (snackbarHostState != null) {
        val resources = LocalResources.current
        val accessibilityManager = LocalAccessibilityManager.current
        LaunchedEffect(controller.effectiveBulkUnpinUndoEvent?.id) {
            val undoEvent = controller.effectiveBulkUnpinUndoEvent ?: return@LaunchedEffect
            snackbarHostState.currentSnackbarData?.dismiss()
            val result =
                showAccessibleActionSnackbar(
                    snackbarHostState = snackbarHostState,
                    accessibilityManager = accessibilityManager,
                    message =
                        resources.getQuantityString(
                            R.plurals.inbox_pinned_all_unpinned_snackbar,
                            undoEvent.removedPins.size,
                            undoEvent.removedPins.size,
                        ),
                    actionLabel = resources.getString(R.string.inbox_action_undo),
                )
            if (result == SnackbarResult.ActionPerformed) {
                controller.undoUnpinAllMessages(undoEvent)
            } else {
                controller.consumeBulkUnpinUndoEvent(undoEvent.id)
            }
        }
    }
    return controller
}

@Composable
internal fun ConversationPinnedMessagesSheetHost(controller: ConversationPinnedMessagesController) {
    if (controller.showSheet && controller.effectivePinnedMessages.isNotEmpty()) {
        ConversationPinnedMessagesSheet(
            pinnedMessages = controller.effectivePinnedMessages,
            activeIndex = controller.effectiveActivePinnedIndex,
            onJumpToMessage = controller::jumpToPinnedMessageById,
            onUnpinMessage = controller::unpinMessageById,
            onUnpinAll = controller::unpinAllMessages,
            onDismiss = controller::dismissSheet,
        )
    }
}
