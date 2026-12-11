package com.mysmsapp.privatesms.feature.scheduler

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
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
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
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState

/**
 * Typed navigation destination descriptor and Stitch-verified screen entrypoint for `:feature:scheduler`.
 */
object SchedulerDestination {
    const val ROUTE = "messages/scheduler"
}

data class ScheduledQueueItemUiModel(
    val scheduleUuid: String,
    val recipientTitle: String,
    val timingSubtitle: String,
    val simBadgeLabel: String? = null,
)

data class SchedulerUiState(
    val isLoading: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val isDirectBootReady: Boolean = true,
    val armedDirectBootCount: Int = 0,
    val needsAttentionItems: List<NeedsAttentionMessageCardUiModel> = emptyList(),
    val scheduledItems: List<ScheduledQueueItemUiModel> = emptyList(),
    val sentItems: List<ScheduledQueueItemUiModel> = emptyList(),
    val statusMessage: String? = null,
) {
    companion object {
        /**
         * Canonical Stitch reference state (Node ID `1cb61b2633d94232adf242f3ee809dce`)
         * showing exact-alarm revocation warning, Direct Boot readiness strip, and a 3-part
         * Hindi scheduled SMS where parts 1–2 succeeded and part 3 failed with no service.
         */
        fun previewStitchMockupState(): SchedulerUiState =
            SchedulerUiState(
                isLoading = false,
                canScheduleExactAlarms = false,
                isDirectBootReady = true,
                armedDirectBootCount = 1,
                needsAttentionItems =
                    listOf(
                        NeedsAttentionMessageCardUiModel(
                            scheduleUuid = "11111111-2222-4333-8444-555555555555",
                            recipientTitle = "Maa (+91 98201 44120)",
                            simBadgeLabel = "Airtel SIM 1",
                            scheduleSubtitle = "Today, 6:00 AM · Hindi (3 SMS parts)",
                            segments =
                                listOf(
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
                scheduledItems =
                    listOf(
                        ScheduledQueueItemUiModel(
                            scheduleUuid = "22222222-3333-4444-8555-666666666666",
                            recipientTitle = "Rohan Sharma",
                            timingSubtitle = "Tomorrow, 8:30 AM · Approximate window (±10 min)",
                        ),
                    ),
            )
    }
}

@Composable
fun SchedulerRoute(
    viewModel: SchedulerViewModel,
    onBackClick: () -> Unit,
    onScheduleSmsClick: () -> Unit = {},
    onEditScheduledSmsClick: (String) -> Unit = {},
    onNavigateBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleResumeEffect(viewModel) {
        viewModel.onForegroundResume()
        onPauseOrDispose { }
    }

    SchedulerScreen(
        state = state,
        onBackClick = onBackClick,
        onScheduleSmsClick = onScheduleSmsClick,
        onEditScheduledSmsClick = onEditScheduledSmsClick,
        onCancelScheduledSmsClick = viewModel::onCancelScheduledMessage,
        onAllowExactTimingClick = { launchExactAlarmSettings(context, viewModel) },
        onRetryFailedPartsClick = viewModel::onRetryFailedParts,
        onEditOrCancelClick = viewModel::onCancelScheduledMessage,
        onSelectBottomTab = onNavigateBottomTab,
        modifier = modifier,
    )
}

private fun launchExactAlarmSettings(
    context: Context,
    viewModel: SchedulerViewModel,
) {
    runCatching {
        context.startActivity(viewModel.createRequestExactAlarmIntent())
    }
}

@Composable
fun SchedulerScreen(
    state: SchedulerUiState,
    onBackClick: () -> Unit = {},
    onScheduleSmsClick: () -> Unit = {},
    onEditScheduledSmsClick: (String) -> Unit = {},
    onCancelScheduledSmsClick: ((String) -> Unit)? = null,
    onAllowExactTimingClick: () -> Unit = {},
    onRetryFailedPartsClick: (String) -> Unit = {},
    onEditOrCancelClick: (String) -> Unit = {},
    onSelectBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    showBottomNavBar: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Row(
                modifier =
                    Modifier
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
                    IconButton(
                        onClick = onBackClick,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("scheduler_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = "Scheduled Messages",
                        style =
                            MaterialTheme.typography.titleLarge.copy(
                                fontSize = 18.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                OfflinePrivateBadge()
            }
        },
        bottomBar = {
            if (showBottomNavBar) {
                MySmsBottomNavBar(
                    selectedTab = PrimaryBottomNavTab.MESSAGES,
                    onSelectTab = onSelectBottomTab,
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "schedule_new_sms_cta") {
                Button(
                    onClick = onScheduleSmsClick,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("scheduler_new_sms_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Schedule SMS",
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            if (!state.canScheduleExactAlarms) {
                item(key = "exact_alarm_banner") {
                    ExactTimingPausedBanner(
                        onAllowExactTimingClick = onAllowExactTimingClick,
                    )
                }
            }

            if (state.isDirectBootReady) {
                item(key = "direct_boot_strip") {
                    LockedRebootReadyStrip()
                }
            }

            if (state.needsAttentionItems.isNotEmpty()) {
                item(key = "needs_attention_header") {
                    Text(
                        text = "Needs attention (${state.needsAttentionItems.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .padding(horizontal = 2.dp)
                                .semantics { heading() },
                    )
                }
                items(
                    items = state.needsAttentionItems,
                    key = { "needs_attention_${it.scheduleUuid}" },
                ) { attentionItem ->
                    PerSegmentNeedsAttentionCard(
                        item = attentionItem,
                        onRetryFailedPartsClick = onRetryFailedPartsClick,
                        onEditOrCancelClick = onEditOrCancelClick,
                    )
                }
            }

            if (state.scheduledItems.isNotEmpty()) {
                item(key = "scheduled_header") {
                    Text(
                        text = "Scheduled (${state.scheduledItems.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .padding(horizontal = 2.dp)
                                .semantics { heading() },
                    )
                }
                items(
                    items = state.scheduledItems,
                    key = { "scheduled_${it.scheduleUuid}" },
                ) { scheduled ->
                    ScheduledQueueCard(
                        item = scheduled,
                        onEditClick = { onEditScheduledSmsClick(scheduled.scheduleUuid) },
                        onCancelClick = {
                            (onCancelScheduledSmsClick ?: onEditOrCancelClick)(scheduled.scheduleUuid)
                        },
                    )
                }
            }

            if (state.sentItems.isNotEmpty()) {
                item(key = "sent_header") {
                    Text(
                        text = "Sent (${state.sentItems.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .padding(horizontal = 2.dp)
                                .semantics { heading() },
                    )
                }
                items(
                    items = state.sentItems,
                    key = { "sent_${it.scheduleUuid}" },
                ) { sent ->
                    ScheduledQueueCard(item = sent)
                }
            }

            if (!state.isLoading &&
                state.needsAttentionItems.isEmpty() &&
                state.scheduledItems.isEmpty() &&
                state.sentItems.isEmpty()
            ) {
                item(key = "empty_scheduler_state") {
                    Surface(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("scheduler_empty_state_card"),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border =
                            BorderStroke(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            ),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "No scheduled messages queued",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text =
                                    "Messages you schedule are tracked per SMS segment " +
                                        "so interrupted sends retry only failed parts without duplicates.",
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
private fun ScheduledQueueCard(
    item: ScheduledQueueItemUiModel,
    onEditClick: (() -> Unit)? = null,
    onCancelClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("scheduled_queue_card_${item.scheduleUuid}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border =
            BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = item.recipientTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = item.timingSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (onEditClick != null || onCancelClick != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onEditClick != null) {
                        OutlinedButton(
                            onClick = onEditClick,
                            shape = CircleShape,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("scheduled_edit_${item.scheduleUuid}"),
                        ) {
                            Text("Edit")
                        }
                    }
                    if (onCancelClick != null) {
                        TextButton(
                            onClick = onCancelClick,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("scheduled_cancel_${item.scheduleUuid}"),
                        ) {
                            Text(
                                text = "Cancel",
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}
