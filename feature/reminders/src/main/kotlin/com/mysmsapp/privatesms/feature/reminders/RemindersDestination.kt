package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Train
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.component.ExactTimingPausedBanner
import com.mysmsapp.privatesms.core.designsystem.component.LockedRebootReadyStrip
import com.mysmsapp.privatesms.core.designsystem.component.MySmsBottomNavBar
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PerSegmentNeedsAttentionCard
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentIcon
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentTextButton
import com.mysmsapp.privatesms.core.designsystem.component.SegmentStatusRowUiModel
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.IntelligenceCapabilityFlags
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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
    val autoPayNotices: List<SmartReminderItem> = emptyList(),
    val activeReminders: List<ReminderCardUiModel> = emptyList(),
    val needsAttentionMessages: List<NeedsAttentionMessageCardUiModel> = emptyList(),
) {
    companion object {
        fun previewMockupState(): RemindersUiState =
            RemindersUiState(
                isLoading = false,
                canScheduleExactAlarms = false,
                isDirectBootReady = true,
                armedDirectBootCount = 2,
                activeReminders =
                    listOf(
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
                needsAttentionMessages =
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
            )
    }
}

@Composable
fun RemindersRoute(
    viewModel: RemindersViewModel,
    onBackClick: (() -> Unit)? = null,
    onOpenSchedulerClick: () -> Unit = {},
    onOpenSchedulerForSchedule: (String) -> Unit = { onOpenSchedulerClick() },
    onNavigateBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
    onOpenSourceSms: (String) -> Unit = {},
    showBottomNavBar: Boolean = true,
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
        onEditOrCancelSmsClick = onOpenSchedulerForSchedule,
        onOpenSourceSms = onOpenSourceSms,
        onCreateReminder = viewModel::onCreateReminder,
        capabilities = capabilities,
        onSelectBottomTab = onNavigateBottomTab,
        showBottomNavBar = showBottomNavBar,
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
    onOpenSourceSms: (String) -> Unit = {},
    onCreateReminder: (String, ReminderType, Long, String?) -> Unit = { _, _, _, _ -> },
    capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
    onSelectBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    showBottomNavBar: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var showCreateSheet by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = { showCreateSheet = true },
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                        )
                    },
                    text = { Text("New Reminder") },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("reminders_new_reminder_fab"),
                )
            },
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
                        if (onBackClick != null) {
                            IconButton(
                                onClick = onBackClick,
                                modifier =
                                    Modifier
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
                            style =
                                MaterialTheme.typography.titleLarge.copy(
                                    fontSize = 18.sp,
                                    lineHeight = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            maxLines = 1,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier =
                                Modifier
                                    .padding(start = if (onBackClick == null) 4.dp else 0.dp)
                                    .semantics { heading() },
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PrivateSmsAccentTextButton(
                            onClick = onOpenSchedulerClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier =
                                Modifier
                                    .testTag("reminders_open_scheduler_button")
                                    .semantics {
                                        contentDescription = "Open Scheduled Messages queue"
                                    },
                        ) {
                            Text(
                                text = "Scheduled SMS",
                                maxLines = 1,
                                style = MaterialTheme.typography.labelMedium,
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
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 84.dp),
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
                            modifier =
                                Modifier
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

                if (state.autoPayNotices.isNotEmpty()) {
                    item(key = "autopay_notices_header") {
                        Text(
                            text = "RBI AutoPay Notices (${state.autoPayNotices.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .padding(horizontal = 2.dp)
                                    .semantics { heading() },
                        )
                    }
                    items(
                        items = state.autoPayNotices,
                        key = { "autopay_${it.reminderId}" },
                    ) { notice ->
                        AutoPayNoticeCard(
                            item = notice,
                            onOpenSourceSms = { onOpenSourceSms(notice.sourceSmsId) },
                        )
                    }
                    if (!capabilities.nonAutoPayTravelAndBillRemindersEnabled) {
                        item(key = "autopay_scope_notice") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                border =
                                    BorderStroke(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    ),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .testTag(RemindersTestTags.CAPABILITY_NOTICE),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text =
                                            "Only RBI AutoPay pre-debit notices are auto-extracted in this release. " +
                                                "You can add manual Direct Boot reminders anytime with New Reminder.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                if (state.activeReminders.isNotEmpty()) {
                    item(key = "active_reminders_header") {
                        Text(
                            text = "Upcoming & unlocked cards (${state.activeReminders.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier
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
                    state.needsAttentionMessages.isEmpty() &&
                    state.autoPayNotices.isEmpty()
                ) {
                    item(key = "empty_reminders_card") {
                        Surface(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(RemindersTestTags.EMPTY_STATE),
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
                                    text = "No upcoming reminders",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text =
                                        "No RBI AutoPay notices yet. Tap New Reminder to add a Direct Boot reminder, " +
                                            "or bank 24-hour AutoPay pre-debit notices will appear here automatically.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showCreateSheet) {
            CreateReminderBottomSheet(
                onDismiss = { showCreateSheet = false },
                onSave = { title, type, triggerMillis ->
                    onCreateReminder(title, type, triggerMillis, null)
                    showCreateSheet = false
                },
            )
        }
    }
}

@Composable
private fun AutoPayNoticeCard(
    item: SmartReminderItem,
    onOpenSourceSms: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (badgeBg, badgeFg, badgeLabel) =
        when (item.state) {
            ReminderLifecycleState.ACTIVE ->
                Triple(
                    MaterialTheme.colorScheme.tertiaryContainer,
                    MaterialTheme.colorScheme.onTertiaryContainer,
                    "Upcoming 24h Notice",
                )
            ReminderLifecycleState.COMPLETED ->
                Triple(
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer,
                    "Settled via RRN",
                )
            ReminderLifecycleState.EXPIRED ->
                Triple(
                    MaterialTheme.colorScheme.surfaceContainer,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    "Expired (48h Opt-Out)",
                )
            ReminderLifecycleState.DISMISSED ->
                Triple(
                    MaterialTheme.colorScheme.surfaceContainer,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    "Dismissed",
                )
        }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(onClick = onOpenSourceSms)
                .testTag("autopay_notice_${item.reminderId}"),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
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
                    text = "${item.provider} · Scheduled ${SmsDateFormatter.formatDayMonth(item.dueAtEpochMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                item.umnOrMandateRef?.let { umn ->
                    Text(
                        text = "Mandate $umn · Tap for source SMS (${item.sourceSmsId})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = badgeBg,
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = InrCurrencyFormatter.formatRupeesFromPaise(item.amountPaise),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

private enum class NewReminderTimePreset(
    val label: String,
) {
    IN_ONE_HOUR("In 1 hour"),
    TONIGHT_8_PM("Tonight, 8:00 PM"),
    TOMORROW_9_AM("Tomorrow, 9:00 AM"),
    CUSTOM("Custom"),
}

@Composable
private fun CreateReminderBottomSheet(
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long) -> Unit,
) {
    var titleInput by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(ReminderType.CUSTOM) }
    var selectedPreset by remember { mutableStateOf(NewReminderTimePreset.TOMORROW_9_AM) }
    var customDayOffset by remember { mutableIntStateOf(1) }
    var customHour by remember { mutableIntStateOf(9) }

    val triggerMillis =
        remember(selectedPreset, customDayOffset, customHour) {
            val nowMillis = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(zone)
            when (selectedPreset) {
                NewReminderTimePreset.IN_ONE_HOUR -> nowMillis + 3_600_000L
                NewReminderTimePreset.TONIGHT_8_PM -> {
                    val tonight = nowZoned.toLocalDate().atTime(20, 0).atZone(zone)
                    if (tonight.toInstant().toEpochMilli() > nowMillis + 60_000L) {
                        tonight.toInstant().toEpochMilli()
                    } else {
                        tonight.plusDays(1).toInstant().toEpochMilli()
                    }
                }
                NewReminderTimePreset.TOMORROW_9_AM ->
                    nowZoned
                        .toLocalDate()
                        .plusDays(1)
                        .atTime(9, 0)
                        .atZone(zone)
                        .toInstant()
                        .toEpochMilli()
                NewReminderTimePreset.CUSTOM -> {
                    val candidate =
                        nowZoned
                            .toLocalDate()
                            .plusDays(customDayOffset.toLong().coerceAtLeast(0L))
                            .atTime(customHour.coerceIn(0, 23), 0)
                            .atZone(zone)
                            .toInstant()
                            .toEpochMilli()
                    candidate.coerceAtLeast(nowMillis + 300_000L)
                }
            }
        }
    val formattedTrigger =
        remember(triggerMillis) {
            val formatter = DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.US)
            Instant.ofEpochMilli(triggerMillis).atZone(ZoneId.systemDefault()).format(formatter)
        }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = false, onClick = {})
                    .testTag("new_reminder_sheet"),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "New Reminder",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("new_reminder_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close new reminder sheet",
                        )
                    }
                }

                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text("Reminder title") },
                    placeholder = { Text("e.g. Pay electricity bill") },
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("new_reminder_title_input"),
                )

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        ReminderType.CUSTOM to "Custom",
                        ReminderType.BILL to "Bill",
                        ReminderType.TRAVEL to "Travel",
                        ReminderType.APPOINTMENT to "Appointment",
                    ).forEach { (type, label) ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = type },
                            label = { Text(label) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("new_reminder_type_${type.name}"),
                        )
                    }
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NewReminderTimePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = selectedPreset == preset,
                            onClick = { selectedPreset = preset },
                            label = { Text(preset.label) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("new_reminder_preset_${preset.name}"),
                        )
                    }
                }

                if (selectedPreset == NewReminderTimePreset.CUSTOM) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { customDayOffset = (customDayOffset - 1).coerceAtLeast(0) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("-1d") }
                        OutlinedButton(
                            onClick = { customDayOffset = (customDayOffset + 1).coerceAtMost(365) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("+1d") }
                        OutlinedButton(
                            onClick = { customHour = (customHour + 23) % 24 },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("-1h") }
                        OutlinedButton(
                            onClick = { customHour = (customHour + 1) % 24 },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("+1h") }
                    }
                }

                Text(
                    text = "Rings at $formattedTrigger · Direct Boot ready",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Button(
                    onClick = { onSave(titleInput.trim(), selectedType, triggerMillis) },
                    enabled = titleInput.isNotBlank(),
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("new_reminder_save_button"),
                ) {
                    Text("Save Reminder")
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
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("reminder_card_${item.reminderId}"),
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                val icon =
                    when (item.reminderType) {
                        ReminderType.TRAVEL -> Icons.Outlined.Train
                        ReminderType.BILL -> Icons.Outlined.ReceiptLong
                        ReminderType.APPOINTMENT -> Icons.Outlined.EventAvailable
                        ReminderType.CUSTOM -> Icons.Outlined.Schedule
                    }
                PrivateSmsAccentIcon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier =
                        Modifier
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
                        color = LocalPrivateSmsExtendedColors.current.accentForeground,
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
                modifier =
                    Modifier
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
