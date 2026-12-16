package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Train
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.component.MySmsBottomNavBar
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentTextButton
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleNeedsAttentionSectionKeys
import com.mysmsapp.privatesms.core.designsystem.component.SchedulePreviewFixtures
import com.mysmsapp.privatesms.core.designsystem.component.scheduleEmptyStateItem
import com.mysmsapp.privatesms.core.designsystem.component.scheduleNeedsAttentionSection
import com.mysmsapp.privatesms.core.designsystem.component.scheduleSectionHeaderItem
import com.mysmsapp.privatesms.core.designsystem.component.scheduleStatusBanners
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.IntelligenceCapabilityFlags
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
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

object RemindersTestTags {
    const val EMPTY_STATE = "reminders_empty_state"
    const val CAPABILITY_NOTICE = "reminders_capability_notice"
    const val FILTER_CHIPS_ROW = "reminders_filter_chips_row"
    const val SUGGESTED_SECTION_HEADER = "reminders_suggested_section_header"
    const val AUTOPAY_LOCKED_NOTICE = "reminders_autopay_locked_notice"
}

enum class ReminderFilterCategory(
    val label: String,
) {
    ALL("All"),
    BILLS("Bills"),
    TRAVEL("Travel"),
    AUTOPAY("AutoPay"),
    CUSTOM("Custom"),
    ;

    fun matchesReminderType(type: ReminderType): Boolean =
        when (this) {
            ALL -> true
            BILLS -> type == ReminderType.BILL
            TRAVEL -> type == ReminderType.TRAVEL
            AUTOPAY -> false
            CUSTOM -> type == ReminderType.CUSTOM || type == ReminderType.APPOINTMENT
        }
}

data class ReminderCardUiModel(
    val reminderId: String,
    val reminderType: ReminderType,
    val title: String,
    val subtitle: String,
    val scheduleSummary: String,
    val hydratedFromDirectBoot: Boolean = false,
    val providerName: String? = null,
    val amountPaise: Long? = null,
    val eventEpochMillis: Long = 0L,
    val referenceCode: String? = null,
    val sourceMessageId: Long? = null,
    val smartAssistActions: List<SmartAssistAction> = emptyList(),
)

data class RemindersUiState(
    val isLoading: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val isDirectBootReady: Boolean = true,
    val armedDirectBootCount: Int = 0,
    val isFinanceLocked: Boolean = false,
    val autoPayNotices: List<SmartReminderItem> = emptyList(),
    val suggestedReminders: List<ReminderCardUiModel> = emptyList(),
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
                suggestedReminders = listOf(previewSuggestedFlightCard()),
                activeReminders = listOf(previewTrainCard(), previewBillCard()),
                needsAttentionMessages = listOf(SchedulePreviewFixtures.threePartHindiNeedsAttentionMessage()),
            )

        private fun previewSuggestedFlightCard(): ReminderCardUiModel =
            ReminderCardUiModel(
                reminderId = "99999999-1111-4222-8333-eeeeeeeeeeee",
                reminderType = ReminderType.TRAVEL,
                title = "IndiGo 6E-204 · BLR to DEL",
                subtitle = "Detected from SMS · Dec 18, 7:15 AM · Confirm to arm alert",
                scheduleSummary = "Dec 18, 7:15 AM · Confirm to arm alert",
                providerName = "IndiGo",
                eventEpochMillis = 1_766_022_300_000L,
                sourceMessageId = 501L,
                smartAssistActions =
                    SmartAssistActionHelper.deriveActions(
                        reminderType = ReminderType.TRAVEL,
                        title = "IndiGo 6E-204 · BLR to DEL",
                        providerName = "IndiGo",
                        referenceCode = null,
                    ),
            )

        private fun previewTrainCard(): ReminderCardUiModel =
            ReminderCardUiModel(
                reminderId = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb",
                reminderType = ReminderType.TRAVEL,
                title = "Shatabdi Express 12009 · Mumbai Central",
                subtitle = "IRCTC · PNR 8421904412 · Coach C4 Seat 21",
                scheduleSummary = "Today, 5:45 AM · Hydrated after Direct Boot alert",
                hydratedFromDirectBoot = true,
                providerName = "IRCTC",
                eventEpochMillis = 1_765_844_100_000L,
                referenceCode = "PNR 8421904412 · Coach C4 Seat 21",
                sourceMessageId = 502L,
                smartAssistActions =
                    SmartAssistActionHelper.deriveActions(
                        reminderType = ReminderType.TRAVEL,
                        title = "Shatabdi Express 12009 · Mumbai Central",
                        providerName = "IRCTC",
                        referenceCode = "PNR 8421904412",
                    ),
            )

        private fun previewBillCard(): ReminderCardUiModel =
            ReminderCardUiModel(
                reminderId = "cccccccc-2222-4333-8444-dddddddddddd",
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                subtitle = "Due tomorrow · Auto-extracted locally",
                scheduleSummary = "Tomorrow, 9:00 AM · Approximate window (±10 min)",
                hydratedFromDirectBoot = false,
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = 1_765_942_200_000L,
                sourceMessageId = 503L,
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

    RemindersScreen(
        state = state,
        onBackClick = onBackClick,
        onOpenSchedulerClick = onOpenSchedulerClick,
        onAllowExactTimingClick = {
            runCatching { context.startActivity(viewModel.createRequestExactAlarmIntent()) }
        },
        onMarkReminderCompletedClick = viewModel::onMarkReminderCompleted,
        onConfirmSuggestedReminderClick = viewModel::onConfirmSuggestedReminder,
        onDismissSuggestedReminderClick = viewModel::onDismissReminder,
        onSnoozeReminderClick = { reminderId -> viewModel.onSnoozeReminder(reminderId) },
        onEditReminderClick = viewModel::onEditReminder,
        onSmartAssistActionClick = { action ->
            runCatching { context.startActivity(SmartAssistActionHelper.createViewUrlIntent(action.url)) }
        },
        onShareBillClick = { reminder ->
            val shareIntent =
                SmartAssistActionHelper.createShareBillIntent(
                    title = reminder.title,
                    providerName = reminder.providerName,
                    amountPaise = reminder.amountPaise,
                    dueEpochMillis = reminder.eventEpochMillis,
                    referenceCode = reminder.referenceCode,
                )
            runCatching { context.startActivity(shareIntent) }
        },
        onAddToCalendarClick = { reminder ->
            val calIntent =
                SmartAssistActionHelper.createAddToCalendarIntent(
                    title = reminder.title,
                    description = reminder.subtitle,
                    startEpochMillis = reminder.eventEpochMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
            runCatching { context.startActivity(calIntent) }
        },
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
    onConfirmSuggestedReminderClick: (String) -> Unit = {},
    onDismissSuggestedReminderClick: (String) -> Unit = {},
    onSnoozeReminderClick: (String) -> Unit = {},
    onEditReminderClick: (String, String, ReminderType, Long) -> Unit = { _, _, _, _ -> },
    onSmartAssistActionClick: (SmartAssistAction) -> Unit = {},
    onShareBillClick: (ReminderCardUiModel) -> Unit = {},
    onAddToCalendarClick: (ReminderCardUiModel) -> Unit = {},
    onRetryFailedSmsPartsClick: (String) -> Unit = {},
    onEditOrCancelSmsClick: (String) -> Unit = {},
    onOpenSourceSms: (String) -> Unit = {},
    onCreateReminder: (String, ReminderType, Long, String?) -> Unit = { _, _, _, _ -> },
    @Suppress("UNUSED_PARAMETER")
    capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
    onSelectBottomTab: (PrimaryBottomNavTab) -> Unit = {},
    showBottomNavBar: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var showCreateSheet by remember { mutableStateOf(false) }
    var editingReminder by remember { mutableStateOf<ReminderCardUiModel?>(null) }
    var selectedFilter by remember { mutableStateOf(ReminderFilterCategory.ALL) }

    val filteredSuggested =
        remember(state.suggestedReminders, selectedFilter) {
            state.suggestedReminders.filter { selectedFilter.matchesReminderType(it.reminderType) }
        }
    val filteredActive =
        remember(state.activeReminders, selectedFilter) {
            state.activeReminders.filter { selectedFilter.matchesReminderType(it.reminderType) }
        }
    val showAutoPay =
        selectedFilter == ReminderFilterCategory.ALL || selectedFilter == ReminderFilterCategory.AUTOPAY
    val showLockedAutoPayNotice = showAutoPay && state.isFinanceLocked
    val visibleAutoPay = if (showAutoPay && !state.isFinanceLocked) state.autoPayNotices else emptyList()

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
                RemindersTopBar(
                    onBackClick = onBackClick,
                    onOpenSchedulerClick = onOpenSchedulerClick,
                )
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
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "reminders_filter_chips") {
                    ReminderCategoryFilterRow(
                        selectedFilter = selectedFilter,
                        onSelectFilter = { selectedFilter = it },
                    )
                }

                scheduleStatusBanners(
                    canScheduleExactAlarms = state.canScheduleExactAlarms,
                    isDirectBootReady = state.isDirectBootReady,
                    exactAlarmBannerKey = "reminders_exact_alarm_banner",
                    directBootStripKey = "reminders_direct_boot_strip",
                    onAllowExactTimingClick = onAllowExactTimingClick,
                )

                scheduleNeedsAttentionSection(
                    items = state.needsAttentionMessages,
                    headerTitle = "Scheduled SMS needs attention (${state.needsAttentionMessages.size})",
                    keys =
                        ScheduleNeedsAttentionSectionKeys(
                            headerKey = "reminders_sms_needs_attention_header",
                            itemKeyPrefix = "rem_needs_attention_",
                        ),
                    onRetryFailedPartsClick = onRetryFailedSmsPartsClick,
                    onEditOrCancelClick = onEditOrCancelSmsClick,
                )

                if (filteredSuggested.isNotEmpty()) {
                    item(key = "suggested_reminders_header") {
                        Text(
                            text = "Suggested reminders (${filteredSuggested.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(RemindersTestTags.SUGGESTED_SECTION_HEADER),
                        )
                    }
                    items(
                        items = filteredSuggested,
                        key = { "suggested_${it.reminderId}" },
                    ) { suggestion ->
                        SuggestedReminderCard(
                            item = suggestion,
                            onConfirmClick = { onConfirmSuggestedReminderClick(suggestion.reminderId) },
                            onDismissClick = { onDismissSuggestedReminderClick(suggestion.reminderId) },
                            onViewSmsClick =
                                suggestion.sourceMessageId?.let { id ->
                                    { onOpenSourceSms("sms:$id") }
                                },
                        )
                    }
                }

                remindersAutoPaySection(
                    showLockedNotice = showLockedAutoPayNotice,
                    visibleAutoPay = visibleAutoPay,
                    onOpenSourceSms = onOpenSourceSms,
                ) { notice, onOpen ->
                    AutoPayNoticeCard(
                        item = notice,
                        onOpenSourceSms = onOpen,
                    )
                }

                if (filteredActive.isNotEmpty()) {
                    scheduleSectionHeaderItem(
                        key = "active_reminders_header",
                        title = "Upcoming reminders (${filteredActive.size})",
                    )
                    items(
                        items = filteredActive,
                        key = { "reminder_${it.reminderId}" },
                    ) { reminder ->
                        ReminderDetailCard(
                            item = reminder,
                            onMarkDoneClick = { onMarkReminderCompletedClick(reminder.reminderId) },
                            onSnoozeClick = { onSnoozeReminderClick(reminder.reminderId) },
                            onEditClick = { editingReminder = reminder },
                            onViewSmsClick =
                                reminder.sourceMessageId?.let { id ->
                                    { onOpenSourceSms("sms:$id") }
                                },
                            onAddToCalendarClick = { onAddToCalendarClick(reminder) },
                            onShareBillClick = { onShareBillClick(reminder) },
                            onSmartAssistClick = onSmartAssistActionClick,
                        )
                    }
                }

                if (!showLockedAutoPayNotice &&
                    shouldShowEmptyRemindersState(
                        isLoading = state.isLoading,
                        filteredActive = filteredActive,
                        filteredSuggested = filteredSuggested,
                        needsAttention = state.needsAttentionMessages,
                        visibleAutoPay = visibleAutoPay,
                    )
                ) {
                    scheduleEmptyStateItem(
                        key = "empty_reminders_card",
                        title = "No upcoming reminders",
                        body =
                            "Bill dues, IRCTC trains, flights, deliveries, and AutoPay notices extracted " +
                                "on-device will appear here automatically. Tap New Reminder to add one anytime.",
                        cardTestTag = RemindersTestTags.EMPTY_STATE,
                    )
                }
            }
        }

        if (showCreateSheet) {
            ReminderEditorBottomSheet(
                sheetTitle = "New Reminder",
                initialTitle = "",
                initialType = ReminderType.CUSTOM,
                onDismiss = { showCreateSheet = false },
                onSave = { title, type, triggerMillis ->
                    onCreateReminder(title, type, triggerMillis, null)
                    showCreateSheet = false
                },
            )
        }

        editingReminder?.let { target ->
            ReminderEditorBottomSheet(
                sheetTitle = "Edit Reminder",
                initialTitle = target.title,
                initialType = target.reminderType,
                onDismiss = { editingReminder = null },
                onSave = { title, type, triggerMillis ->
                    onEditReminderClick(target.reminderId, title, type, triggerMillis)
                    editingReminder = null
                },
            )
        }
    }
}

@Composable
private fun RemindersTopBar(
    onBackClick: (() -> Unit)?,
    onOpenSchedulerClick: () -> Unit,
) {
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
                        fontSize = 20.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.Bold,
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
}

@Composable
private fun ReminderCategoryFilterRow(
    selectedFilter: ReminderFilterCategory,
    onSelectFilter: (ReminderFilterCategory) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag(RemindersTestTags.FILTER_CHIPS_ROW),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ReminderFilterCategory.entries.forEach { category ->
            val isSelected = selectedFilter == category
            FilterChip(
                selected = isSelected,
                onClick = { onSelectFilter(category) },
                label = {
                    Text(
                        text = category.label,
                        style = MaterialTheme.typography.labelLarge,
                    )
                },
                shape = CircleShape,
                colors =
                    FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("reminders_filter_${category.name}"),
            )
        }
    }
}

@Composable
private fun SuggestedReminderCard(
    item: ReminderCardUiModel,
    onConfirmClick: () -> Unit,
    onDismissClick: () -> Unit,
    onViewSmsClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .then(if (onViewSmsClick != null) Modifier.clickable(onClick = onViewSmsClick) else Modifier)
                .testTag("suggested_reminder_card_${item.reminderId}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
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
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = reminderIconFor(item),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onConfirmClick,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("suggested_confirm_${item.reminderId}"),
                ) {
                    Text("Confirm", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButton(
                    onClick = onDismissClick,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("suggested_dismiss_${item.reminderId}"),
                ) {
                    Text("Dismiss", style = MaterialTheme.typography.labelLarge)
                }
            }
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
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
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
                    shape = RoundedCornerShape(8.dp),
                    color = badgeBg,
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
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
private fun ReminderEditorBottomSheet(
    sheetTitle: String,
    initialTitle: String,
    initialType: ReminderType,
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long) -> Unit,
) {
    var titleInput by remember(initialTitle) { mutableStateOf(initialTitle) }
    var selectedType by remember(initialType) { mutableStateOf(initialType) }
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
                        text = sheetTitle,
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
                            contentDescription = "Close reminder sheet",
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
    onSnoozeClick: () -> Unit,
    onEditClick: () -> Unit,
    onViewSmsClick: (() -> Unit)?,
    onAddToCalendarClick: () -> Unit,
    onShareBillClick: () -> Unit,
    onSmartAssistClick: (SmartAssistAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .then(if (onViewSmsClick != null) Modifier.clickable(onClick = onViewSmsClick) else Modifier)
                .testTag("reminder_card_${item.reminderId}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border =
            BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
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
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = reminderIconFor(item),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        item.amountPaise?.let { paise ->
                            Text(
                                text = InrCurrencyFormatter.formatRupeesFromPaise(paise),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Alarm,
                            contentDescription = null,
                            tint = LocalPrivateSmsExtendedColors.current.accentForeground,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = item.scheduleSummary,
                            style = MaterialTheme.typography.labelMedium,
                            color = LocalPrivateSmsExtendedColors.current.accentForeground,
                        )
                    }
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            if (item.reminderType == ReminderType.BILL) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onShareBillClick,
                        shape = CircleShape,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("reminder_share_bill_${item.reminderId}"),
                    ) {
                        Text("Share Bill", style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = onMarkDoneClick,
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("reminder_mark_done_${item.reminderId}")
                                .semantics {
                                    contentDescription = "Mark ${item.title} completed"
                                },
                    ) {
                        Text("Mark Paid", style = MaterialTheme.typography.labelLarge)
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier =
                            Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item.smartAssistActions.forEach { action ->
                            OutlinedButton(
                                onClick = { onSmartAssistClick(action) },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("smart_assist_${action.id}_${item.reminderId}"),
                            ) {
                                Text(action.label, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    TextButton(
                        onClick = onMarkDoneClick,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("reminder_mark_done_${item.reminderId}")
                                .semantics {
                                    contentDescription = "Mark ${item.title} completed"
                                },
                    ) {
                        Text("Mark Done", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                TextButton(
                    onClick = onSnoozeClick,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("reminder_snooze_${item.reminderId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Snooze,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Snooze",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                TextButton(
                    onClick = onEditClick,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("reminder_edit_${item.reminderId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Edit",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                if (onViewSmsClick != null) {
                    TextButton(
                        onClick = onViewSmsClick,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("reminder_view_sms_${item.reminderId}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Forum,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "View SMS",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
                TextButton(
                    onClick = onAddToCalendarClick,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("reminder_add_calendar_${item.reminderId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CalendarMonth,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Add to calendar",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }
    }
}

private fun shouldShowEmptyRemindersState(
    isLoading: Boolean,
    filteredActive: List<ReminderCardUiModel>,
    filteredSuggested: List<ReminderCardUiModel>,
    needsAttention: List<*>,
    visibleAutoPay: List<SmartReminderItem>,
): Boolean =
    !isLoading &&
        filteredActive.isEmpty() &&
        filteredSuggested.isEmpty() &&
        needsAttention.isEmpty() &&
        visibleAutoPay.isEmpty()

private val FLIGHT_ICON_TOKENS = listOf("flight", "indigo", "air india", "6e-", "ai-")

private fun reminderIconFor(item: ReminderCardUiModel): ImageVector {
    if (item.reminderType == ReminderType.TRAVEL) {
        val lower = "${item.title} ${item.providerName.orEmpty()}".lowercase(Locale.ROOT)
        return if (FLIGHT_ICON_TOKENS.any { lower.contains(it) }) Icons.Outlined.Flight else Icons.Outlined.Train
    }
    return when (item.reminderType) {
        ReminderType.BILL -> Icons.Outlined.ReceiptLong
        ReminderType.APPOINTMENT -> Icons.Outlined.EventAvailable
        ReminderType.CUSTOM -> Icons.Outlined.Schedule
        ReminderType.TRAVEL -> Icons.Outlined.Train
    }
}
