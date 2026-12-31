package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleNeedsAttentionSectionKeys
import com.mysmsapp.privatesms.core.designsystem.component.scheduleEmptyStateItem
import com.mysmsapp.privatesms.core.designsystem.component.scheduleNeedsAttentionSection
import com.mysmsapp.privatesms.core.designsystem.component.scheduleSectionHeaderItem
import com.mysmsapp.privatesms.core.designsystem.component.scheduleStatusBanners
import com.mysmsapp.privatesms.core.model.SmartReminderItem

internal data class RemindersFeedConfig(
    val showInlineErrorBanner: Boolean,
    val canScheduleExactAlarms: Boolean,
    val isDirectBootReady: Boolean,
    val canPostNotifications: Boolean,
    val needsAttentionItems: List<NeedsAttentionMessageCardUiModel>,
    val needsAttentionHeader: String,
    val suggestedItems: List<ReminderCardUiModel>,
    val showLockedAutoPayNotice: Boolean,
    val visibleAutoPay: List<SmartReminderItem>,
    val autoPayHeader: String,
    val showUnpaidBillsSummary: Boolean,
    val overdueActiveBills: List<ReminderCardUiModel>,
    val upcomingFilteredActive: List<ReminderCardUiModel>,
    val upcomingHeader: String,
    val completedReminders: List<ReminderCardUiModel>,
    val isLoading: Boolean,
    val showFullErrorState: Boolean,
    val showSearchEmptyState: Boolean,
    val showCompletedEmptyState: Boolean,
    val showFilteredEmptyState: Boolean,
    val showUpcomingEmptyState: Boolean,
    val emptyCompletedTitle: String,
    val emptyCompletedBody: String,
    val emptyUpcomingTitle: String,
    val emptyUpcomingBody: String,
)

@Suppress("LongParameterList")
internal class RemindersFeedSlots(
    val searchAndFilters: @Composable LazyItemScope.() -> Unit,
    val errorBanner: @Composable LazyItemScope.() -> Unit,
    val onAllowExactTimingClick: () -> Unit,
    val notificationPermissionBanner: @Composable LazyItemScope.() -> Unit,
    val onRetryFailedSmsPartsClick: (String) -> Unit,
    val onEditOrCancelSmsClick: (String) -> Unit,
    val suggestedHeader: @Composable LazyItemScope.() -> Unit,
    val suggestedReminderCard: @Composable LazyItemScope.(ReminderCardUiModel) -> Unit,
    val onOpenSourceSms: (String) -> Unit,
    val autoPayLockedConfig: AutoPayLockedConfig,
    val autoPayNoticeCard: @Composable (SmartReminderItem, () -> Unit) -> Unit,
    val unpaidBillsSummaryCard: @Composable LazyItemScope.() -> Unit,
    val overdueBillsHeader: @Composable LazyItemScope.() -> Unit,
    val activeReminderCard: @Composable LazyItemScope.(ReminderCardUiModel) -> Unit,
    val completedHeader: @Composable LazyItemScope.() -> Unit,
    val completedReminderCard: @Composable LazyItemScope.(ReminderCardUiModel) -> Unit,
    val loadingState: @Composable LazyItemScope.() -> Unit,
    val fullErrorState: @Composable LazyItemScope.() -> Unit,
    val searchEmptyState: @Composable LazyItemScope.() -> Unit,
    val filteredEmptyState: @Composable LazyItemScope.() -> Unit,
)

internal data class RemindersCalendarFeedConfig(
    val feedConfig: RemindersFeedConfig,
    val calendarMonth: RemindersCalendarMonth,
    val suggestedIds: Set<String>,
    val isAutoPayFilter: Boolean = false,
)

internal class RemindersCalendarFeedSlots(
    val feedSlots: RemindersFeedSlots,
    val calendarCard: @Composable LazyItemScope.() -> Unit,
    val agendaHeader: @Composable LazyItemScope.() -> Unit,
    val emptyAgendaCard: @Composable LazyItemScope.() -> Unit,
)

internal fun LazyListScope.remindersFeedItems(
    config: RemindersFeedConfig,
    slots: RemindersFeedSlots,
) {
    remindersBannerAndAttentionItems(config = config, slots = slots)
    remindersActiveAndCompletedItems(config = config, slots = slots)
    remindersStatePlaceholderItems(config = config, slots = slots)
}

internal fun LazyListScope.remindersCalendarFeedItems(
    config: RemindersCalendarFeedConfig,
    slots: RemindersCalendarFeedSlots,
) {
    val feedConfig = config.feedConfig
    val feedSlots = slots.feedSlots
    remindersBannerAndAttentionItems(config = feedConfig, slots = feedSlots)
    remindersAutoPaySection(
        showLockedNotice = feedConfig.showLockedAutoPayNotice,
        visibleAutoPay = feedConfig.visibleAutoPay,
        onOpenSourceSms = feedSlots.onOpenSourceSms,
        lockedConfig = feedSlots.autoPayLockedConfig,
        noticeCardContent = feedSlots.autoPayNoticeCard,
    )
    if (feedConfig.isLoading) {
        item(
            key = "reminders_loading_state",
            contentType = RemindersListContentType.LOADING_STATE,
            content = feedSlots.loadingState,
        )
        return
    }
    if (feedConfig.showFullErrorState) {
        item(
            key = "reminders_error_state",
            contentType = RemindersListContentType.ERROR_STATE,
            content = feedSlots.fullErrorState,
        )
        return
    }
    if (feedConfig.showSearchEmptyState) {
        item(
            key = "empty_search_reminders_card",
            contentType = RemindersListContentType.EMPTY_STATE_PLACEHOLDER,
            content = feedSlots.searchEmptyState,
        )
        return
    }
    if (feedConfig.showFilteredEmptyState) {
        item(
            key = "empty_filtered_reminders_card",
            contentType = RemindersListContentType.EMPTY_STATE_PLACEHOLDER,
            content = feedSlots.filteredEmptyState,
        )
        return
    }
    if (config.isAutoPayFilter) {
        return
    }
    item(
        key = "reminders_calendar_card",
        contentType = RemindersCalendarListContentType.CALENDAR_CARD,
        content = slots.calendarCard,
    )
    item(
        key = "reminders_calendar_agenda_header",
        contentType = RemindersCalendarListContentType.CALENDAR_AGENDA_HEADER,
        content = slots.agendaHeader,
    )
    remindersCalendarAgendaItems(config = config, slots = slots)
}

private fun LazyListScope.remindersCalendarAgendaItems(
    config: RemindersCalendarFeedConfig,
    slots: RemindersCalendarFeedSlots,
) {
    val feedSlots = slots.feedSlots
    val agendaReminders = config.calendarMonth.agendaReminders
    if (agendaReminders.isEmpty()) {
        item(
            key = "reminders_calendar_empty_agenda",
            contentType = RemindersCalendarListContentType.CALENDAR_AGENDA_EMPTY,
            content = slots.emptyAgendaCard,
        )
        return
    }
    items(
        items = agendaReminders,
        key = { reminder ->
            when {
                reminder.reminderId in config.suggestedIds -> "calendar_suggested_${reminder.reminderId}"
                reminder.isCompleted -> "calendar_completed_${reminder.reminderId}"
                else -> "calendar_reminder_${reminder.reminderId}"
            }
        },
        contentType = { reminder ->
            when {
                reminder.reminderId in config.suggestedIds -> RemindersListContentType.SUGGESTED_REMINDER_CARD
                reminder.isCompleted -> RemindersListContentType.COMPLETED_REMINDER_CARD
                else -> RemindersListContentType.ACTIVE_REMINDER_CARD
            }
        },
    ) { reminder ->
        when {
            reminder.reminderId in config.suggestedIds -> feedSlots.suggestedReminderCard(this, reminder)
            reminder.isCompleted -> feedSlots.completedReminderCard(this, reminder)
            else -> feedSlots.activeReminderCard(this, reminder)
        }
    }
}

private fun LazyListScope.remindersBannerAndAttentionItems(
    config: RemindersFeedConfig,
    slots: RemindersFeedSlots,
) {
    item(
        key = "reminders_search_and_filters",
        contentType = RemindersListContentType.SEARCH_AND_FILTERS,
        content = slots.searchAndFilters,
    )
    if (config.showInlineErrorBanner) {
        item(
            key = "reminders_error_banner",
            contentType = RemindersListContentType.ERROR_BANNER,
            content = slots.errorBanner,
        )
    }
    scheduleStatusBanners(
        canScheduleExactAlarms = config.canScheduleExactAlarms,
        isDirectBootReady = config.isDirectBootReady,
        exactAlarmBannerKey = "reminders_exact_alarm_banner",
        directBootStripKey = "reminders_direct_boot_strip",
        onAllowExactTimingClick = slots.onAllowExactTimingClick,
    )
    if (!config.canPostNotifications) {
        item(
            key = "reminders_notification_permission_banner",
            contentType = RemindersListContentType.NOTIFICATION_PERMISSION_BANNER,
            content = slots.notificationPermissionBanner,
        )
    }
    if (config.needsAttentionItems.isNotEmpty()) {
        scheduleNeedsAttentionSection(
            items = config.needsAttentionItems,
            headerTitle = config.needsAttentionHeader,
            keys =
                ScheduleNeedsAttentionSectionKeys(
                    headerKey = "reminders_sms_needs_attention_header",
                    itemKeyPrefix = "rem_needs_attention_",
                ),
            onRetryFailedPartsClick = slots.onRetryFailedSmsPartsClick,
            onEditOrCancelClick = slots.onEditOrCancelSmsClick,
        )
    }
}

private fun LazyListScope.remindersActiveAndCompletedItems(
    config: RemindersFeedConfig,
    slots: RemindersFeedSlots,
) {
    if (config.suggestedItems.isNotEmpty()) {
        item(
            key = "suggested_reminders_header",
            contentType = RemindersListContentType.SECTION_HEADER,
            content = slots.suggestedHeader,
        )
        items(
            items = config.suggestedItems,
            key = { "suggested_${it.reminderId}" },
            contentType = { RemindersListContentType.SUGGESTED_REMINDER_CARD },
            itemContent = slots.suggestedReminderCard,
        )
    }
    remindersAutoPaySection(
        showLockedNotice = config.showLockedAutoPayNotice,
        visibleAutoPay = config.visibleAutoPay,
        onOpenSourceSms = slots.onOpenSourceSms,
        lockedConfig = slots.autoPayLockedConfig,
        noticeCardContent = slots.autoPayNoticeCard,
    )
    if (config.showUnpaidBillsSummary) {
        item(
            key = "unpaid_bills_summary_card",
            contentType = RemindersListContentType.UNPAID_BILLS_SUMMARY,
            content = slots.unpaidBillsSummaryCard,
        )
    }
    if (config.overdueActiveBills.isNotEmpty()) {
        item(
            key = "overdue_bills_header",
            contentType = RemindersListContentType.SECTION_HEADER,
            content = slots.overdueBillsHeader,
        )
        items(
            items = config.overdueActiveBills,
            key = { "reminder_${it.reminderId}" },
            contentType = { RemindersListContentType.ACTIVE_REMINDER_CARD },
            itemContent = slots.activeReminderCard,
        )
    }
    if (config.upcomingFilteredActive.isNotEmpty()) {
        scheduleSectionHeaderItem(
            key = "active_reminders_header",
            title = config.upcomingHeader,
        )
        items(
            items = config.upcomingFilteredActive,
            key = { "reminder_${it.reminderId}" },
            contentType = { RemindersListContentType.ACTIVE_REMINDER_CARD },
            itemContent = slots.activeReminderCard,
        )
    }
    remindersCompletedItems(config = config, slots = slots)
}

private fun LazyListScope.remindersCompletedItems(
    config: RemindersFeedConfig,
    slots: RemindersFeedSlots,
) {
    if (config.completedReminders.isNotEmpty()) {
        item(
            key = "completed_reminders_header",
            contentType = RemindersListContentType.COMPLETED_SECTION_HEADER,
            content = slots.completedHeader,
        )
        items(
            items = config.completedReminders,
            key = { "completed_${it.reminderId}" },
            contentType = { RemindersListContentType.COMPLETED_REMINDER_CARD },
            itemContent = slots.completedReminderCard,
        )
    }
}

private fun LazyListScope.remindersStatePlaceholderItems(
    config: RemindersFeedConfig,
    slots: RemindersFeedSlots,
) {
    if (config.isLoading) {
        item(
            key = "reminders_loading_state",
            contentType = RemindersListContentType.LOADING_STATE,
            content = slots.loadingState,
        )
    }
    if (config.showFullErrorState) {
        item(
            key = "reminders_error_state",
            contentType = RemindersListContentType.ERROR_STATE,
            content = slots.fullErrorState,
        )
    } else if (config.showSearchEmptyState) {
        item(
            key = "empty_search_reminders_card",
            contentType = RemindersListContentType.EMPTY_STATE_PLACEHOLDER,
            content = slots.searchEmptyState,
        )
    } else if (config.showCompletedEmptyState) {
        scheduleEmptyStateItem(
            key = "empty_completed_reminders_card",
            title = config.emptyCompletedTitle,
            body = config.emptyCompletedBody,
            cardTestTag = RemindersTestTags.EMPTY_STATE,
        )
    } else if (config.showFilteredEmptyState) {
        item(
            key = "empty_filtered_reminders_card",
            contentType = RemindersListContentType.EMPTY_STATE_PLACEHOLDER,
            content = slots.filteredEmptyState,
        )
    } else if (config.showUpcomingEmptyState) {
        scheduleEmptyStateItem(
            key = "empty_reminders_card",
            title = config.emptyUpcomingTitle,
            body = config.emptyUpcomingBody,
            cardTestTag = RemindersTestTags.EMPTY_STATE,
        )
    }
}
