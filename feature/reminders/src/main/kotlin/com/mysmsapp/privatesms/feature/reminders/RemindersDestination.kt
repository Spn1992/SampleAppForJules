package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Train
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.designsystem.component.ExactTimingPausedBanner
import com.mysmsapp.privatesms.core.designsystem.component.LockedRebootReadyStrip
import com.mysmsapp.privatesms.core.designsystem.component.MySmsBottomNavBar
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PerSegmentNeedsAttentionCard
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.component.SegmentStatusRowUiModel
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState

/**
 * Typed navigation destination descriptor and screen entrypoint for `:feature:reminders`.
 */
object RemindersDestination {
    const val ROUTE = "reminders"
}

data class ReminderCardUiModel(
    val reminderId: String,
    val reminderType: ReminderType,
    val title: String,
    val subtitle: String,
    val scheduleSummary: String,
    val hydratedFromDirectBoot: Boolean = false,
)

data class RemindersUiState(
    val isLoading: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val isDirectBootReady: Boolean = true,
    val armedDirectBootCount: Int = 0,
    val activeReminders: List<ReminderCardUiModel> = emptyList(),
    val needsAttentionMessages: List<NeedsAttentionMessageCardUiModel> = emptyList(),
) {
    companion object {
        fun previewMockupState(): RemindersUiState = RemindersUiState(
            isLoading = false,
            canScheduleExactAlarms = false,
            isDirectBootReady = true,
            armedDirectBootCount = 2,
            activeReminders = listOf(
                ReminderCardUiModel(
                    reminderId = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb",
                    reminderType = ReminderType.TRAVEL,
                    title = "Shatabdi Express 12009 · Mumbai Central",
                    subtitle = "IRCTC · PNR 8421904412 · Coach C4 Seat 21",
                    scheduleSummary = "Today, 5:45 AM · Hydrated after Direct Boot alert",
                    hydratedFromDirectBoot = true,
                ),
                ReminderCardUiModel(
                    reminderId = "cccccccc-2222-4333-8444-dddddddddddd",
                    reminderType = ReminderType.BILL,
                    title = "BESCOM Electricity Bill · ₹1,840",
                    subtitle = "Due tomorrow · Auto-extracted locally",
                    scheduleSummary = "Tomorrow, 9:00 AM · Approximate window (±10 min)",
                    hydratedFromDirectBoot = false,
                ),
            ),
            needsAttentionMessages = listOf(
                NeedsAttentionMessageCardUiModel(
                    scheduleUuid = "11111111-2222-4333-8444-555555555555",
                    recipientTitle = "Maa (+91 98201 44120)",
                    simBadgeLabel = "Airtel SIM 1",
                    scheduleSubtitle = "Today, 6:00 AM · Hindi (3 SMS parts)",
                    segments = listOf(
                        SegmentStatusRowUiModel(
                            partNumber = 1,
                            totalParts = 3,
                            state = ScheduledMessagePartState.SENT,
                            statusDetail = "Sent at 6:00 AM",
                        ),
                        SegmentStatusRowUiModel(
                            partNumber = 2,
                            totalParts = 3,
                            state = ScheduledMessagePartState.SENT,
                            statusDetail = "Sent at 6:00 AM",
                        ),
                        SegmentStatusRowUiModel(
                            partNumber = 3,
                            totalParts = 3,
                            state = ScheduledMessagePartState.FAILED,
                            statusDetail = "Failed (No mobile service)",
                        ),
                    ),
                ),
            ),
        )
    }
}

@Composable
fun RemindersRoute(
    viewModel: RemindersViewModel,
    onBackClick: (() -> Unit)? = null,
    onOpenSchedulerClick: () -> Unit = {},
    onNavigateBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleResumeEffect(viewModel) {
        viewModel.onForegroundResume()
        onPauseOrDispose { }
    }

    RemindersScreen(
        state = state,
        onBackClick = onBackClick,
        onOpenSchedulerClick = onOpenSchedulerClick,
        onAllowExactTimingClick = {
            runCatching { context.startActivity(viewModel.createRequestExactAlarmIntent()) }
        },
        onMarkReminderCompletedClick = viewModel::onMarkReminderCompleted,
        onRetryFailedSmsPartsClick = viewModel::onRetryFailedSmsParts,
        onEditOrCancelSmsClick = { onOpenSchedulerClick() },
        onSelectBottomTab = onNavigateBottomTab,
        modifier = modifier,
    )
}

@Composable
fun RemindersScreen(
    state: RemindersUiState,
    onBackClick: (() -> Unit)? = null,
    onOpenSchedulerClick: () -> Unit = {},
    onAllowExactTimingClick: () -> Unit = {},
    onMarkReminderCompletedClick: (String) -> Unit = {},
    onRetryFailedSmsPartsClick: (String) -> Unit = {},
    onEditOrCancelSmsClick: (String) -> Unit = {},
    onSelectBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    showBottomNavBar: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (onBackClick != null) {
                        IconButton(
                            onClick = onBackClick,
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("reminders_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Text(
                        text = "Reminders",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 18.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .padding(start = if (onBackClick == null) 4.dp else 0.dp)
                            .semantics { heading() },
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = onOpenSchedulerClick,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("reminders_open_scheduler_button")
                            .semantics {
                                contentDescription = "Open Scheduled Messages queue"
                            },
                    ) {
                        Text(
                            text = "Scheduled SMS",
                            maxLines = 1,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primaryContainer,
                        )
                    }
                    OfflinePrivateBadge()
                }
            }
        },
        bottomBar = {
            if (showBottomNavBar) {
                MySmsBottomNavBar(
                    selectedTab = PrimaryBottomNavTab.REMINDERS,
                    onSelectTab = onSelectBottomTab,
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!state.canScheduleExactAlarms) {
                item(key = "reminders_exact_alarm_banner") {
                    ExactTimingPausedBanner(
                        onAllowExactTimingClick = onAllowExactTimingClick,
                    )
                }
            }

            if (state.isDirectBootReady) {
                item(key = "reminders_direct_boot_strip") {
                    LockedRebootReadyStrip()
                }
            }

            if (state.needsAttentionMessages.isNotEmpty()) {
                item(key = "reminders_sms_needs_attention_header") {
                    Text(
                        text = "Scheduled SMS needs attention (${state.needsAttentionMessages.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .semantics { heading() },
                    )
                }
                items(
                    items = state.needsAttentionMessages,
                    key = { "rem_needs_attention_${it.scheduleUuid}" },
                ) { item ->
                    PerSegmentNeedsAttentionCard(
                        item = item,
                        onRetryFailedPartsClick = onRetryFailedSmsPartsClick,
                        onEditOrCancelClick = onEditOrCancelSmsClick,
                    )
                }
            }

            if (state.activeReminders.isNotEmpty()) {
                item(key = "active_reminders_header") {
                    Text(
                        text = "Upcoming & unlocked cards (${state.activeReminders.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .semantics { heading() },
                    )
                }
                items(
                    items = state.activeReminders,
                    key = { "reminder_${it.reminderId}" },
                ) { reminder ->
                    ReminderDetailCard(
                        item = reminder,
                        onMarkDoneClick = { onMarkReminderCompletedClick(reminder.reminderId) },
                    )
                }
            }

            if (!state.isLoading &&
                state.activeReminders.isEmpty() &&
                state.needsAttentionMessages.isEmpty()
            ) {
                item(key = "empty_reminders_card") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reminders_empty_state_card"),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "No upcoming reminders",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Travel and bill alerts extracted on-device ring safely even after an overnight reboot before unlock.",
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

@Composable
private fun ReminderDetailCard(
    item: ReminderCardUiModel,
    onMarkDoneClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("reminder_card_${item.reminderId}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                val icon = when (item.reminderType) {
                    ReminderType.TRAVEL -> Icons.Outlined.Train
                    ReminderType.BILL -> Icons.Outlined.ReceiptLong
                    ReminderType.APPOINTMENT -> Icons.Outlined.EventAvailable
                    ReminderType.CUSTOM -> Icons.Outlined.Schedule
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(22.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = item.scheduleSummary,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    )
                }
            }

            if (item.hydratedFromDirectBoot) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = "Rang privacy-safe during Direct Boot · Full card unlocked",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            OutlinedButton(
                onClick = onMarkDoneClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("reminder_mark_done_${item.reminderId}")
                    .semantics {
                        contentDescription = "Mark ${item.title} completed"
                    },
                shape = CircleShape,
            ) {
                Text(
                    text = if (item.reminderType == ReminderType.BILL) "Mark Paid" else "Mark Done",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}
