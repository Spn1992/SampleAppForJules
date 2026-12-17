package com.mysmsapp.privatesms

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.launch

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
    val accessibilityDescription =
        if (isActive) {
            stringResource(R.string.inbox_unread_filter_active_cd, unreadCount)
        } else {
            stringResource(R.string.inbox_unread_filter_inactive_cd, unreadCount)
        }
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
                    selected = isActive
                    contentDescription = accessibilityDescription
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
    when (action) {
        InboxSwipeAction.MARK_READ_UNREAD ->
            stringResource(if (thread.isUnread) R.string.inbox_action_mark_read else R.string.inbox_action_mark_unread)
        InboxSwipeAction.ARCHIVE ->
            stringResource(if (thread.isArchived) R.string.inbox_action_unarchive else R.string.inbox_action_archive)
        InboxSwipeAction.MOVE_TO -> stringResource(R.string.inbox_action_move_to)
        InboxSwipeAction.STAR ->
            stringResource(if (thread.isStarred) R.string.inbox_action_unstar else R.string.inbox_action_star)
        InboxSwipeAction.MOVE_TO_TRASH -> stringResource(R.string.inbox_action_move_to_trash)
    }

internal fun swipeActionLabelForThread(
    action: InboxSwipeAction,
    thread: InboxThreadSummary,
): String =
    when (action) {
        InboxSwipeAction.MARK_READ_UNREAD -> if (thread.isUnread) "Mark read" else "Mark unread"
        InboxSwipeAction.ARCHIVE -> if (thread.isArchived) "Unarchive" else "Archive"
        InboxSwipeAction.MOVE_TO -> "Move to"
        InboxSwipeAction.STAR -> if (thread.isStarred) "Unstar" else "Star"
        InboxSwipeAction.MOVE_TO_TRASH -> "Move to Trash"
    }

private fun swipeActionIconForThread(
    action: InboxSwipeAction,
    thread: InboxThreadSummary,
): ImageVector =
    when (action) {
        InboxSwipeAction.MARK_READ_UNREAD ->
            if (thread.isUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread
        InboxSwipeAction.ARCHIVE ->
            if (thread.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive
        InboxSwipeAction.MOVE_TO -> Icons.AutoMirrored.Outlined.DriveFileMove
        InboxSwipeAction.STAR ->
            if (thread.isStarred) Icons.Outlined.StarOutline else Icons.Filled.Star
        InboxSwipeAction.MOVE_TO_TRASH -> Icons.Outlined.Delete
    }

/**
 * Material 3 swipe container wrapping each `InboxThreadRow` in `LazyColumn`.
 * - Left swipe (`EndToStart`) invokes [leftSwipeAction] (default: Mark Read/Unread).
 * - Right swipe (`StartToEnd`) invokes [rightSwipeAction] (default: Move To).
 * - Handles swipe actions in `SwipeToDismissBox`'s `onDismiss` callback and awaits
 *   `dismissState.reset()` before invoking [onTriggerSwipeAction] so rows snap back
 *   cleanly to `SwipeToDismissBoxValue.Settled` before list updates remove them from
 *   composition (preventing `SaveableStateHolder` from restoring a dismissed state).
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    val canSwipeLeft = !isSelectionMode && (!leftSwipeAction.requiresDefaultSmsRole || isSmsRoleHeld)
    val canSwipeRight = !isSelectionMode && (!rightSwipeAction.requiresDefaultSmsRole || isSmsRoleHeld)

    val dismissState = rememberSwipeToDismissBoxState()
    val coroutineScope = rememberCoroutineScope()

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = canSwipeRight,
        enableDismissFromEndToStart = canSwipeLeft,
        onDismiss = { dismissValue ->
            when (dismissValue) {
                SwipeToDismissBoxValue.EndToStart -> {
                    coroutineScope.launch {
                        dismissState.reset()
                        if (canSwipeLeft) {
                            onTriggerSwipeAction(thread, leftSwipeAction)
                        }
                    }
                }
                SwipeToDismissBoxValue.StartToEnd -> {
                    coroutineScope.launch {
                        dismissState.reset()
                        if (canSwipeRight) {
                            onTriggerSwipeAction(thread, rightSwipeAction)
                        }
                    }
                }
                SwipeToDismissBoxValue.Settled -> Unit
            }
        },
        backgroundContent = {
            InboxSwipeActionBackground(
                direction = dismissState.dismissDirection,
                thread = thread,
                leftSwipeAction = leftSwipeAction,
                rightSwipeAction = rightSwipeAction,
            )
        },
        content = { content() },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InboxSwipeActionBackground(
    direction: SwipeToDismissBoxValue,
    thread: InboxThreadSummary,
    leftSwipeAction: InboxSwipeAction,
    rightSwipeAction: InboxSwipeAction,
) {
    val activeAction =
        when (direction) {
            SwipeToDismissBoxValue.EndToStart -> leftSwipeAction
            SwipeToDismissBoxValue.StartToEnd -> rightSwipeAction
            SwipeToDismissBoxValue.Settled -> null
        } ?: return
    val scheme = MaterialTheme.colorScheme
    val (bgColor, fgColor) =
        when (activeAction) {
            InboxSwipeAction.MARK_READ_UNREAD -> scheme.primaryContainer to scheme.onPrimaryContainer
            InboxSwipeAction.ARCHIVE -> scheme.secondaryContainer to scheme.onSecondaryContainer
            InboxSwipeAction.MOVE_TO -> scheme.primary to scheme.onPrimary
            InboxSwipeAction.STAR -> Color(0xFF744800) to Color.White
            InboxSwipeAction.MOVE_TO_TRASH -> scheme.errorContainer to scheme.onErrorContainer
        }
    val alignment =
        if (direction == SwipeToDismissBoxValue.EndToStart) {
            Alignment.CenterEnd
        } else {
            Alignment.CenterStart
        }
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
                modifier = Modifier.size(22.dp),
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InboxMoveToBottomSheet(
    targetThreads: List<InboxThreadSummary>,
    onDismiss: () -> Unit,
    onConfirmMove: (destination: SmsCategory, scope: RuleScope) -> Unit,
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
    var selectedCategory by remember(targetThreads) { mutableStateOf(initialCategory) }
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

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    SmsCategory.PERSONAL,
                    SmsCategory.TRANSACTIONS,
                    SmsCategory.PROMOTIONS,
                ).forEach { category ->
                    val isSelected = selectedCategory == category
                    Surface(
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = { selectedCategory = category },
                                ).testTag(InboxTestTags.moveToCategoryOption(category)),
                        shape = RoundedCornerShape(12.dp),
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
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = category.displayName,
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

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(InboxTestTags.MOVE_TO_CANCEL_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.action_cancel),
                        maxLines = 2,
                    )
                }
                Button(
                    onClick = { onConfirmMove(selectedCategory, selectedScope) },
                    modifier =
                        Modifier
                            .weight(1.5f)
                            .heightIn(min = 48.dp)
                            .testTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON),
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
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
                .clip(RoundedCornerShape(12.dp))
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
        shape = RoundedCornerShape(12.dp),
        color =
            if (selected) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        border =
            BorderStroke(
                width = 1.dp,
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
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
