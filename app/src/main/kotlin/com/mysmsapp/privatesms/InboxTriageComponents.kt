@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveReflowChip
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderOptionChip
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.resolveCustomFolderPresentations
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ThreadDraftSummary
import com.mysmsapp.privatesms.feature.settings.SwipeActionUiOption
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Resolves the effective [InboxSwipeAction] by combining the base preference stored in
 * `SwipeGesturePreferencesStore` with any `OFF` or `PIN` override stored in
 * `SettingsExperiencePreferencesStore`.
 */
internal fun resolveEffectiveSwipeAction(
    baseAction: InboxSwipeAction,
    overrideOption: SwipeActionUiOption?,
): InboxSwipeAction =
    when (overrideOption) {
        null -> baseAction
        SwipeActionUiOption.OFF -> InboxSwipeAction.OFF
        SwipeActionUiOption.PIN -> InboxSwipeAction.PIN
        SwipeActionUiOption.MARK_READ_UNREAD -> InboxSwipeAction.MARK_READ_UNREAD
        SwipeActionUiOption.ARCHIVE -> InboxSwipeAction.ARCHIVE
        SwipeActionUiOption.MOVE_TO -> InboxSwipeAction.MOVE_TO
        SwipeActionUiOption.STAR -> InboxSwipeAction.STAR
        SwipeActionUiOption.MUTE -> InboxSwipeAction.MUTE
        SwipeActionUiOption.SNOOZE -> InboxSwipeAction.SNOOZE
        SwipeActionUiOption.MOVE_TO_TRASH -> InboxSwipeAction.MOVE_TO_TRASH
    }

/**
 * Formats an unread count for the inbox pill badge (`1`..`99`, or `99+`).
 */
internal fun formatUnreadBadgeCount(unreadCount: Int): String = if (unreadCount > 99) "99+" else unreadCount.toString()

/**
 * Inline `Unread (N)` filter toggle chip matching the approved Stitch inbox design.
 */
@Composable
internal fun InboxUnreadFilterChip(
    unreadCount: Int,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val labelText =
        if (unreadCount > 0) {
            stringResource(R.string.inbox_unread_filter_label_count, unreadCount)
        } else {
            stringResource(R.string.inbox_unread_filter_label)
        }
    val toggleActionLabel =
        stringResource(
            if (isActive) {
                R.string.inbox_unread_filter_clear_action
            } else {
                R.string.inbox_unread_filter_apply_action
            },
        )
    InboxQuickFilterToggleChip(
        labelText = labelText,
        toggleActionLabel = toggleActionLabel,
        isActive = isActive,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * Inline `Drafts (N)` filter toggle chip reusing the same compact styling as [InboxUnreadFilterChip].
 */
@Composable
internal fun InboxDraftsFilterChip(
    draftCount: Int,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val labelText =
        if (draftCount > 0) {
            stringResource(R.string.inbox_drafts_filter_label_count, draftCount)
        } else {
            stringResource(R.string.inbox_drafts_filter_label)
        }
    val toggleActionLabel =
        stringResource(
            if (isActive) {
                R.string.inbox_drafts_filter_clear_action
            } else {
                R.string.inbox_drafts_filter_apply_action
            },
        )
    InboxQuickFilterToggleChip(
        labelText = labelText,
        toggleActionLabel = toggleActionLabel,
        isActive = isActive,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * Inline `Failed (N)` filter toggle chip reusing the same compact styling as [InboxUnreadFilterChip].
 */
@Composable
internal fun InboxFailedFilterChip(
    failedCount: Int,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val labelText =
        if (failedCount > 0) {
            stringResource(R.string.inbox_failed_filter_label_count, failedCount)
        } else {
            stringResource(R.string.inbox_failed_filter_label)
        }
    val toggleActionLabel =
        stringResource(
            if (isActive) {
                R.string.inbox_failed_filter_clear_action
            } else {
                R.string.inbox_failed_filter_apply_action
            },
        )
    InboxQuickFilterToggleChip(
        labelText = labelText,
        toggleActionLabel = toggleActionLabel,
        isActive = isActive,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * Compact inbox sort selector chip displaying the active [InboxSortMode] and opening a
 * `FLAG_SECURE`-inheriting dropdown menu with minimum 48dp touch targets.
 */
@Composable
internal fun InboxSortFilterChip(
    selectedSortMode: InboxSortMode,
    onSelectSortMode: (InboxSortMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val extended = LocalPrivateSmsExtendedColors.current
    val isCustomSort = selectedSortMode != InboxSortMode.DEFAULT
    val activeModeLabel = selectedSortMode.inboxLabel()
    val chipLabel = stringResource(R.string.inbox_sort_chip_label_format, activeModeLabel)
    val openActionLabel = stringResource(R.string.inbox_sort_chip_open_action)
    val contentColor =
        if (isCustomSort) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

    Box {
        AdaptiveReflowChip(
            label = chipLabel,
            containerColor =
                if (isCustomSort) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
            contentColor = contentColor,
            border =
                if (isCustomSort) {
                    null
                } else {
                    BorderStroke(1.dp, extended.controlBorder)
                },
            labelStyle =
                MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (isCustomSort) FontWeight.SemiBold else FontWeight.Medium,
                ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalSpacing = 4.dp,
            modifier = modifier,
            interactionModifier =
                Modifier
                    .clickable(
                        role = Role.DropdownList,
                        onClick = { expanded = true },
                    ).semantics(mergeDescendants = true) {
                        onClick(label = openActionLabel, action = null)
                    },
            leadingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Sort,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = contentColor,
                )
            },
            trailingContent = {
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = contentColor,
                )
            },
        )
        InboxSortDropdownMenu(
            expanded = expanded,
            selectedSortMode = selectedSortMode,
            onDismissRequest = { expanded = false },
            onSelectSortMode = onSelectSortMode,
        )
    }
}

/**
 * Compact 48dp top-bar sort action button displaying active-state styling when a non-default
 * [InboxSortMode] is active and opening the `FLAG_SECURE`-inheriting sort dropdown menu.
 */
@Composable
internal fun InboxTopBarSortButton(
    selectedSortMode: InboxSortMode,
    onSelectSortMode: (InboxSortMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val extended = LocalPrivateSmsExtendedColors.current
    val isCustomSort = selectedSortMode != InboxSortMode.DEFAULT
    val activeModeLabel = selectedSortMode.inboxLabel()
    val buttonLabel = stringResource(R.string.inbox_sort_chip_label_format, activeModeLabel)
    val openActionLabel = stringResource(R.string.inbox_sort_chip_open_action)
    val containerColor =
        if (isCustomSort) {
            extended.selectedSurface.container
        } else {
            Color.Transparent
        }
    val contentColor =
        if (isCustomSort) {
            extended.selectedSurface.content
        } else {
            MaterialTheme.colorScheme.onSurface
        }

    Box {
        IconButton(
            onClick = { expanded = true },
            colors =
                IconButtonDefaults.iconButtonColors(
                    containerColor = containerColor,
                    contentColor = contentColor,
                ),
            modifier =
                modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics {
                        role = Role.DropdownList
                        onClick(label = openActionLabel, action = null)
                    },
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Sort,
                contentDescription = buttonLabel,
                tint = contentColor,
            )
        }
        InboxSortDropdownMenu(
            expanded = expanded,
            selectedSortMode = selectedSortMode,
            onDismissRequest = { expanded = false },
            onSelectSortMode = onSelectSortMode,
        )
    }
}

@Composable
private fun InboxSortDropdownMenu(
    expanded: Boolean,
    selectedSortMode: InboxSortMode,
    onDismissRequest: () -> Unit,
    onSelectSortMode: (InboxSortMode) -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true, securePolicy = SecureFlagPolicy.Inherit),
        modifier =
            Modifier
                .selectableGroup()
                .testTag(InboxTestTags.SORT_MENU),
    ) {
        InboxSortMode.entries.forEach { mode ->
            val isSelected = mode == selectedSortMode
            val optionLabel = mode.inboxLabel()
            val selectOption = {
                onDismissRequest()
                onSelectSortMode(mode)
            }
            DropdownMenuItem(
                text = {
                    Text(
                        text = optionLabel,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
                trailingIcon =
                    if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                            )
                        }
                    } else {
                        null
                    },
                onClick = selectOption,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(InboxTestTags.sortOption(mode))
                        .clearAndSetSemantics {
                            contentDescription = optionLabel
                            selected = isSelected
                            role = Role.RadioButton
                            onClick {
                                selectOption()
                                true
                            }
                        },
            )
        }
    }
}

@Composable
private fun InboxSortMode.inboxLabel(): String =
    stringResource(
        when (this) {
            InboxSortMode.NEWEST_FIRST -> R.string.inbox_sort_mode_newest_first
            InboxSortMode.OLDEST_FIRST -> R.string.inbox_sort_mode_oldest_first
            InboxSortMode.UNREAD_FIRST -> R.string.inbox_sort_mode_unread_first
            InboxSortMode.SENDER_A_Z -> R.string.inbox_sort_mode_sender_a_z
        },
    )

@Composable
private fun InboxQuickFilterToggleChip(
    labelText: String,
    toggleActionLabel: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .toggleable(
                    value = isActive,
                    role = Role.Checkbox,
                    onValueChange = { onClick() },
                ).semantics {
                    onClick(label = toggleActionLabel, action = null)
                },
        shape = CircleShape,
        color =
            if (isActive) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
        border =
            if (isActive) {
                null
            } else {
                BorderStroke(1.dp, extended.controlBorder)
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isActive) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Text(
                text = labelText,
                style =
                    MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color =
                    if (isActive) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        extended.subtleText
                    },
            )
        }
    }
}

/**
 * Numeric unread pill badge (`1`..`99+`) matching the approved Stitch inbox design.
 */
@Composable
internal fun InboxNumericUnreadBadge(
    unreadCount: Int,
    modifier: Modifier = Modifier,
) {
    val badgeText =
        if (unreadCount > 99) {
            stringResource(R.string.inbox_unread_badge_overflow)
        } else {
            formatUnreadBadgeCount(unreadCount)
        }
    val badgeDescription =
        pluralStringResource(
            R.plurals.inbox_unread_messages_cd,
            unreadCount,
            unreadCount,
        )
    Box(
        modifier =
            modifier
                .widthIn(min = 22.dp)
                .heightIn(min = 22.dp)
                .background(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = CircleShape,
                ).padding(horizontal = 6.dp, vertical = 2.dp)
                .semantics {
                    contentDescription = badgeDescription
                },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 1,
        )
    }
}

@Composable
internal fun localizedSwipeActionLabelForThread(
    action: InboxSwipeAction,
    thread: InboxThreadSummary,
): String =
    stringResource(
        when (action) {
            InboxSwipeAction.OFF -> R.string.inbox_action_swipe_off
            InboxSwipeAction.MOVE_TO -> R.string.inbox_action_move_to
            InboxSwipeAction.SNOOZE -> R.string.inbox_action_snooze
            InboxSwipeAction.MOVE_TO_TRASH -> R.string.inbox_action_move_to_trash
            else -> toggleSwipeActionLabelRes(action, thread)
        },
    )

private fun toggleSwipeActionLabelRes(
    action: InboxSwipeAction,
    thread: InboxThreadSummary,
): Int =
    when (action) {
        InboxSwipeAction.PIN -> if (thread.isPinned) R.string.inbox_action_unpin else R.string.inbox_action_pin
        InboxSwipeAction.MARK_READ_UNREAD ->
            if (thread.isUnread) R.string.inbox_action_mark_read else R.string.inbox_action_mark_unread
        InboxSwipeAction.ARCHIVE ->
            if (thread.isArchived) R.string.inbox_action_unarchive else R.string.inbox_action_archive
        InboxSwipeAction.STAR -> if (thread.isStarred) R.string.inbox_action_unstar else R.string.inbox_action_star
        InboxSwipeAction.MUTE -> if (thread.isEffectivelyMuted) R.string.inbox_action_unmute else R.string.inbox_action_mute
        else -> R.string.inbox_action_swipe_off
    }

private fun swipeActionIconForThread(
    action: InboxSwipeAction,
    thread: InboxThreadSummary,
): ImageVector =
    when (action) {
        InboxSwipeAction.OFF -> Icons.Outlined.Block
        InboxSwipeAction.PIN -> Icons.Filled.PushPin
        InboxSwipeAction.MARK_READ_UNREAD ->
            if (thread.isUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread
        InboxSwipeAction.ARCHIVE ->
            if (thread.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive
        InboxSwipeAction.MOVE_TO -> Icons.AutoMirrored.Outlined.DriveFileMove
        InboxSwipeAction.STAR ->
            if (thread.isStarred) Icons.Outlined.StarOutline else Icons.Filled.Star
        InboxSwipeAction.MUTE ->
            if (thread.isEffectivelyMuted) Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsOff
        InboxSwipeAction.SNOOZE -> Icons.Outlined.Snooze
        InboxSwipeAction.MOVE_TO_TRASH -> Icons.Outlined.Delete
    }

internal const val INBOX_SWIPE_THRESHOLD_FRACTION = 0.30f
internal val INBOX_SWIPE_THRESHOLD_MAX_DP = 96.dp
internal const val INBOX_SWIPE_ICON_SCALE_DEFAULT = 1.0f
internal const val INBOX_SWIPE_ICON_SCALE_THRESHOLD = 1.2f

internal fun computeInboxSwipeThresholdPx(
    totalDistancePx: Float,
    maxThresholdPx: Float,
): Float = (totalDistancePx * INBOX_SWIPE_THRESHOLD_FRACTION).coerceAtMost(maxThresholdPx).coerceAtLeast(0f)

/**
 * Material 3 swipe container wrapping each `InboxThreadRow` in `LazyColumn`.
 * - Left swipe (`EndToStart`) invokes [leftSwipeAction] (default: Mark Read/Unread).
 * - Right swipe (`StartToEnd`) invokes [rightSwipeAction] (default: Move To).
 * - Setting either direction to [InboxSwipeAction.OFF] disables swipe gestures in that direction.
 * - Uses a 30% positional threshold (capped at `96.dp` on wide displays) with a single
 *   `HapticFeedbackType.TextHandleMove` pulse and spring icon scale emphasis upon crossing.
 * - Handles swipe actions in `SwipeToDismissBox`'s `onDismiss` callback and awaits
 *   `dismissState.reset()` before invoking [onTriggerSwipeAction] so rows snap back
 *   cleanly to `SwipeToDismissBoxValue.Settled` before list updates remove them from
 *   composition (preventing `SaveableStateHolder` from restoring a dismissed state).
 */
private fun isSwipeActionEnabled(
    isSelectionMode: Boolean,
    isSmsRoleHeld: Boolean,
    action: InboxSwipeAction,
): Boolean =
    !isSelectionMode &&
        action != InboxSwipeAction.OFF &&
        (!action.requiresDefaultSmsRole || isSmsRoleHeld)

private fun resolveSwipeActionForDirection(
    direction: SwipeToDismissBoxValue,
    canSwipeLeft: Boolean,
    canSwipeRight: Boolean,
    leftSwipeAction: InboxSwipeAction,
    rightSwipeAction: InboxSwipeAction,
): InboxSwipeAction? =
    when (direction) {
        SwipeToDismissBoxValue.EndToStart -> leftSwipeAction.takeIf { canSwipeLeft }
        SwipeToDismissBoxValue.StartToEnd -> rightSwipeAction.takeIf { canSwipeRight }
        SwipeToDismissBoxValue.Settled -> null
    }

@Composable
internal fun InboxSwipeableThreadRow(
    thread: InboxThreadSummary,
    isSelectionMode: Boolean,
    isSmsRoleHeld: Boolean,
    leftSwipeAction: InboxSwipeAction,
    rightSwipeAction: InboxSwipeAction,
    onTriggerSwipeAction: (InboxThreadSummary, InboxSwipeAction) -> Unit,
    content: @Composable () -> Unit,
) {
    val canSwipeLeft = isSwipeActionEnabled(isSelectionMode, isSmsRoleHeld, leftSwipeAction)
    val canSwipeRight = isSwipeActionEnabled(isSelectionMode, isSmsRoleHeld, rightSwipeAction)

    val density = LocalDensity.current
    val maxThresholdPx = remember(density) { with(density) { INBOX_SWIPE_THRESHOLD_MAX_DP.toPx() } }
    val hapticFeedback = LocalHapticFeedback.current
    val dismissState =
        rememberSwipeToDismissBoxState(
            positionalThreshold = { totalDistance ->
                computeInboxSwipeThresholdPx(
                    totalDistancePx = totalDistance,
                    maxThresholdPx = maxThresholdPx,
                )
            },
        )
    val coroutineScope = rememberCoroutineScope()
    val isThresholdReached by remember(dismissState, canSwipeLeft, canSwipeRight, leftSwipeAction, rightSwipeAction) {
        derivedStateOf {
            resolveSwipeActionForDirection(
                direction = dismissState.targetValue,
                canSwipeLeft = canSwipeLeft,
                canSwipeRight = canSwipeRight,
                leftSwipeAction = leftSwipeAction,
                rightSwipeAction = rightSwipeAction,
            ) != null
        }
    }
    var hasTriggeredHapticForDrag by remember { mutableStateOf(false) }

    LaunchedEffect(isThresholdReached, dismissState.dismissDirection) {
        if (dismissState.dismissDirection == SwipeToDismissBoxValue.Settled) {
            hasTriggeredHapticForDrag = false
        } else if (isThresholdReached && !hasTriggeredHapticForDrag) {
            hasTriggeredHapticForDrag = true
            hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        gesturesEnabled = canSwipeLeft || canSwipeRight,
        enableDismissFromStartToEnd = canSwipeRight,
        enableDismissFromEndToStart = canSwipeLeft,
        onDismiss = { dismissValue ->
            val action =
                resolveSwipeActionForDirection(
                    direction = dismissValue,
                    canSwipeLeft = canSwipeLeft,
                    canSwipeRight = canSwipeRight,
                    leftSwipeAction = leftSwipeAction,
                    rightSwipeAction = rightSwipeAction,
                )
            if (dismissValue != SwipeToDismissBoxValue.Settled) {
                coroutineScope.launch {
                    dismissState.reset()
                    hasTriggeredHapticForDrag = false
                    if (action != null) {
                        onTriggerSwipeAction(thread, action)
                    }
                }
            }
        },
        backgroundContent = {
            InboxSwipeActionBackground(
                direction = dismissState.dismissDirection,
                thread = thread,
                leftSwipeAction = leftSwipeAction,
                rightSwipeAction = rightSwipeAction,
                isThresholdReached = isThresholdReached,
            )
        },
        content = { content() },
    )
}

private fun swipeActionBackgroundColors(
    action: InboxSwipeAction,
    scheme: ColorScheme,
): Pair<Color, Color>? =
    when (action) {
        InboxSwipeAction.OFF -> null
        InboxSwipeAction.PIN -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        InboxSwipeAction.MARK_READ_UNREAD -> scheme.primaryContainer to scheme.onPrimaryContainer
        InboxSwipeAction.ARCHIVE -> scheme.secondaryContainer to scheme.onSecondaryContainer
        InboxSwipeAction.MOVE_TO -> scheme.primary to scheme.onPrimary
        InboxSwipeAction.STAR -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        InboxSwipeAction.MUTE -> scheme.secondaryContainer to scheme.onSecondaryContainer
        InboxSwipeAction.SNOOZE -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        InboxSwipeAction.MOVE_TO_TRASH -> scheme.errorContainer to scheme.onErrorContainer
    }

@Composable
internal fun InboxSwipeActionBackground(
    direction: SwipeToDismissBoxValue,
    thread: InboxThreadSummary,
    leftSwipeAction: InboxSwipeAction,
    rightSwipeAction: InboxSwipeAction,
    isThresholdReached: Boolean = false,
) {
    val activeAction =
        when (direction) {
            SwipeToDismissBoxValue.EndToStart -> leftSwipeAction
            SwipeToDismissBoxValue.StartToEnd -> rightSwipeAction
            SwipeToDismissBoxValue.Settled -> null
        } ?: return
    if (activeAction == InboxSwipeAction.OFF) return
    val (bgColor, fgColor) = swipeActionBackgroundColors(activeAction, MaterialTheme.colorScheme) ?: return
    val alignment =
        if (direction == SwipeToDismissBoxValue.EndToStart) {
            Alignment.CenterEnd
        } else {
            Alignment.CenterStart
        }
    val iconScale by animateFloatAsState(
        targetValue =
            if (isThresholdReached) {
                INBOX_SWIPE_ICON_SCALE_THRESHOLD
            } else {
                INBOX_SWIPE_ICON_SCALE_DEFAULT
            },
        animationSpec =
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        label = "inboxSwipeActionIconScale",
    )
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(bgColor)
                .padding(horizontal = 24.dp),
        contentAlignment = alignment,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = swipeActionIconForThread(activeAction, thread),
                contentDescription = null,
                tint = fgColor,
                modifier =
                    Modifier
                        .size(22.dp)
                        .graphicsLayer {
                            scaleX = iconScale
                            scaleY = iconScale
                        },
            )
            Text(
                text = localizedSwipeActionLabelForThread(activeAction, thread),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = fgColor,
                maxLines = 1,
            )
        }
    }
}

/**
 * Inbox-level Move-To modal bottom sheet allowing users to categorize one or more threads
 * and persist a scoped sender rule via `ScopedInboxRepository.applyMoveDecision` without
 * opening the conversation.
 */
@Composable
internal fun InboxMoveToBottomSheet(
    targetThreads: List<InboxThreadSummary>,
    onDismiss: () -> Unit,
    onConfirmMove: (destination: SmsCategory, scope: RuleScope) -> Unit,
    customFolders: List<String> = emptyList(),
    customFolderOptions: List<CustomFolderPresentation> = emptyList(),
    onConfirmMoveToCustomFolder: ((destination: SmsCategory, scope: RuleScope, customFolderName: String?) -> Unit)? = null,
) {
    if (targetThreads.isEmpty()) return
    val initialCategory =
        remember(targetThreads) {
            when (targetThreads.first().category) {
                SmsCategory.TRANSACTIONS -> SmsCategory.PROMOTIONS
                SmsCategory.PROMOTIONS -> SmsCategory.TRANSACTIONS
                else -> SmsCategory.TRANSACTIONS
            }
        }
    val normalizedCustomFolders =
        remember(customFolderOptions, customFolders) {
            resolveCustomFolderPresentations(
                styledFolders = customFolderOptions,
                fallbackNames = customFolders,
            )
        }
    var selectedCategory by remember(targetThreads) { mutableStateOf(initialCategory) }
    var selectedCustomFolder by remember(targetThreads) { mutableStateOf<String?>(null) }
    var selectedScope by remember(targetThreads) { mutableStateOf(RuleScope.SIMILAR_MESSAGES) }

    val targetLabel =
        if (targetThreads.size == 1) {
            targetThreads.first().displayTitle
        } else {
            pluralStringResource(
                R.plurals.inbox_move_to_conversations_count,
                targetThreads.size,
                targetThreads.size,
            )
        }

    val extended = LocalPrivateSmsExtendedColors.current
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .testTag(InboxTestTags.MOVE_TO_SHEET),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.inbox_move_to_title, targetLabel),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.inbox_move_to_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = extended.subtleText,
            )

            Text(
                text = stringResource(R.string.inbox_move_to_destination_label),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    SmsCategory.PERSONAL,
                    SmsCategory.TRANSACTIONS,
                    SmsCategory.PROMOTIONS,
                ).forEach { category ->
                    val isSelected = selectedCustomFolder == null && selectedCategory == category
                    MoveToDestinationOptionChip(
                        label = category.displayName,
                        isSelected = isSelected,
                        onClick = {
                            selectedCategory = category
                            selectedCustomFolder = null
                        },
                        modifier = Modifier.testTag(InboxTestTags.moveToCategoryOption(category)),
                    )
                }
                normalizedCustomFolders.forEach { folder ->
                    val isSelected =
                        selectedCategory == SmsCategory.CUSTOM_FOLDER &&
                            selectedCustomFolder.equals(folder.displayName, ignoreCase = true)
                    CustomFolderOptionChip(
                        folder = folder,
                        selected = isSelected,
                        onClick = {
                            selectedCategory = SmsCategory.CUSTOM_FOLDER
                            selectedCustomFolder = folder.displayName
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier =
                            Modifier
                                .widthIn(min = 88.dp)
                                .testTag(InboxTestTags.moveToCustomFolderOption(folder.displayName)),
                    )
                }
            }

            Text(
                text = stringResource(R.string.inbox_move_to_scope_label),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MoveToScopeOptionCard(
                    title = stringResource(R.string.inbox_move_to_scope_similar_title),
                    subtitle = stringResource(R.string.inbox_move_to_scope_similar_subtitle),
                    selected = selectedScope == RuleScope.SIMILAR_MESSAGES,
                    onClick = { selectedScope = RuleScope.SIMILAR_MESSAGES },
                    modifier = Modifier.testTag(InboxTestTags.MOVE_TO_SCOPE_SIMILAR),
                )

                MoveToScopeOptionCard(
                    title = stringResource(R.string.inbox_move_to_scope_all_title),
                    subtitle = stringResource(R.string.inbox_move_to_scope_all_subtitle),
                    selected = selectedScope == RuleScope.ALL_NON_OTP,
                    onClick = { selectedScope = RuleScope.ALL_NON_OTP },
                    modifier = Modifier.testTag(InboxTestTags.MOVE_TO_SCOPE_ALL_NON_OTP),
                )
            }

            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(InboxTestTags.MOVE_TO_CANCEL_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.action_cancel),
                        maxLines = 2,
                    )
                }
                PrivateSmsPrimaryButton(
                    onClick = {
                        if (onConfirmMoveToCustomFolder != null) {
                            onConfirmMoveToCustomFolder(selectedCategory, selectedScope, selectedCustomFolder)
                        } else {
                            onConfirmMove(selectedCategory, selectedScope)
                        }
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(R.string.inbox_move_to_confirm),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun MoveToDestinationOptionChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        modifier =
            modifier
                .widthIn(min = 88.dp)
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.medium)
                .selectable(
                    selected = isSelected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
        shape = MaterialTheme.shapes.medium,
        color =
            if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        border =
            if (isSelected) {
                null
            } else {
                BorderStroke(1.dp, extended.controlBorder)
            },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color =
                    if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MoveToScopeOptionCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(MaterialTheme.shapes.medium)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
        shape = MaterialTheme.shapes.medium,
        color =
            if (selected) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        border =
            BorderStroke(
                width = if (selected) 1.5.dp else 1.dp,
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        extended.controlBorder
                    },
            ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                modifier = Modifier.sizeIn(minWidth = 24.dp, minHeight = 24.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.subtleText,
                )
            }
        }
    }
}

/**
 * Callbacks for per-thread overflow/context menu quick triage actions on `InboxThreadRow`.
 */
@Immutable
internal data class InboxThreadMenuActions(
    val onTogglePin: () -> Unit = {},
    val onToggleStar: () -> Unit = {},
    val onToggleRead: () -> Unit = {},
    val onToggleArchive: () -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onSnooze: () -> Unit = {},
    val onMoveTo: () -> Unit = {},
    val onDiscardDraft: () -> Unit = {},
    val onLockToVault: () -> Unit = {},
    val onMoveToTrash: () -> Unit = {},
)

/**
 * Visible per-thread overflow menu button and Material 3 `DropdownMenu` for quick single-thread
 * triage without entering multi-select mode.
 */
@Composable
internal fun InboxThreadOverflowMenu(
    thread: InboxThreadSummary,
    isSmsRoleHeld: Boolean,
    actions: InboxThreadMenuActions,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(thread.threadKey) { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(
            onClick = { expanded = true },
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(InboxTestTags.threadOverflowMenu(thread.threadKey)),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.inbox_thread_more_actions_cd, thread.displayTitle),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text =
                            stringResource(
                                if (thread.isPinned) R.string.inbox_action_unpin else R.string.inbox_action_pin,
                            ),
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    expanded = false
                    actions.onTogglePin()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "pin")),
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text =
                            stringResource(
                                if (thread.isStarred) R.string.inbox_action_unstar else R.string.inbox_action_star,
                            ),
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (thread.isStarred) Icons.Outlined.StarOutline else Icons.Filled.Star,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    expanded = false
                    actions.onToggleStar()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "star")),
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text =
                            stringResource(
                                if (thread.isUnread) {
                                    R.string.inbox_action_mark_read
                                } else {
                                    R.string.inbox_action_mark_unread
                                },
                            ),
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector =
                            if (thread.isUnread) {
                                Icons.Outlined.MarkEmailRead
                            } else {
                                Icons.Outlined.MarkEmailUnread
                            },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                enabled = isSmsRoleHeld,
                onClick = {
                    expanded = false
                    actions.onToggleRead()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "read")),
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text =
                            stringResource(
                                if (thread.isArchived) {
                                    R.string.inbox_action_unarchive
                                } else {
                                    R.string.inbox_action_archive
                                },
                            ),
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (thread.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    expanded = false
                    actions.onToggleArchive()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "archive")),
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text =
                            stringResource(
                                if (thread.isEffectivelyMuted) R.string.inbox_action_unmute else R.string.inbox_action_mute,
                            ),
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector =
                            if (thread.isEffectivelyMuted) {
                                Icons.Outlined.NotificationsActive
                            } else {
                                Icons.Outlined.NotificationsOff
                            },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    expanded = false
                    actions.onToggleMute()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "mute")),
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.inbox_action_snooze)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Snooze,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    expanded = false
                    actions.onSnooze()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "snooze")),
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.inbox_action_move_to)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.DriveFileMove,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    expanded = false
                    actions.onMoveTo()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "move_to")),
            )
            if (thread.hasDraft) {
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.inbox_action_discard_draft)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        expanded = false
                        actions.onDiscardDraft()
                    },
                    modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "discard_draft")),
                )
            }
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.inbox_action_lock_to_vault)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    expanded = false
                    actions.onLockToVault()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "vault")),
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.inbox_action_move_to_trash)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                enabled = isSmsRoleHeld,
                onClick = {
                    expanded = false
                    actions.onMoveToTrash()
                },
                modifier = Modifier.testTag(InboxTestTags.threadOverflowAction(thread.threadKey, "trash")),
            )
        }
    }
}

internal fun mergeThreadDraftPreviews(
    threads: List<InboxThreadSummary>,
    draftsByThreadKey: Map<String, ThreadDraftSummary>,
    fallbackDraftsByKey: Map<String, String> = emptyMap(),
): List<InboxThreadSummary> {
    if (threads.isEmpty()) return threads
    return threads.map { thread ->
        if (thread.hasDraft || !thread.draftPreview.isNullOrBlank()) {
            thread
        } else {
            val providerDraft = draftsByThreadKey[thread.threadKey]?.draftBody
            val metadataKey = replyDraftMetadataKeyForThread(thread)
            val fallbackDraft = metadataKey?.let { fallbackDraftsByKey[it] }
            val resolvedDraft =
                (providerDraft?.takeIf { it.isNotBlank() } ?: fallbackDraft)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            if (resolvedDraft != null) {
                thread.copy(draftPreview = resolvedDraft, hasDraft = true)
            } else {
                thread
            }
        }
    }
}

internal fun replyDraftMetadataKeyForThread(thread: InboxThreadSummary): String? =
    when {
        thread.threadId > 0L -> "reply_draft:thread:${thread.threadId}"
        thread.senderAddress.isNotBlank() ->
            "reply_draft:addr:${thread.senderAddress.trim().lowercase(Locale.ROOT)}"
        else -> null
    }
