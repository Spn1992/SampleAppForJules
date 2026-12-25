package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleListContentType
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class RemindersFeedContentTypeTest {
    private data class RecordedSlot(
        val key: Any?,
        val contentType: Any?,
    )

    private class RecordingLazyListScope : LazyListScope {
        val slots = mutableListOf<RecordedSlot>()

        override fun item(
            key: Any?,
            contentType: Any?,
            content: @Composable LazyItemScope.() -> Unit,
        ) {
            slots.add(RecordedSlot(key = key, contentType = contentType))
        }

        override fun items(
            count: Int,
            key: ((index: Int) -> Any)?,
            contentType: (index: Int) -> Any?,
            itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
        ) {
            repeat(count) { index ->
                slots.add(
                    RecordedSlot(
                        key = key?.invoke(index),
                        contentType = contentType(index),
                    ),
                )
            }
        }
    }

    private fun sampleReminder(id: String): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = id,
            reminderType = ReminderType.BILL,
            title = "Electricity bill",
            subtitle = "BESCOM",
            scheduleSummary = "Tomorrow",
        )

    private fun sampleFeedConfig(): RemindersFeedConfig =
        RemindersFeedConfig(
            showInlineErrorBanner = true,
            canScheduleExactAlarms = false,
            isDirectBootReady = true,
            canPostNotifications = false,
            needsAttentionItems =
                listOf(
                    NeedsAttentionMessageCardUiModel(
                        scheduleUuid = "att-1",
                        recipientTitle = "Alice",
                        simBadgeLabel = null,
                        scheduleSubtitle = "Failed",
                        segments = emptyList(),
                    ),
                ),
            needsAttentionHeader = "Needs attention",
            suggestedItems = listOf(sampleReminder("sug-1")),
            showLockedAutoPayNotice = false,
            visibleAutoPay =
                listOf(
                    SmartReminderItem(
                        reminderId = "ap-1",
                        sourceSmsId = "sms-ap-1",
                        linkedTransactionId = "txn-1",
                        title = "Netflix",
                        provider = "HDFC",
                        amountPaise = 49_900L,
                        dueAtEpochMillis = 1_700_000_000_000L,
                        umnOrMandateRef = "UMN123",
                        accountLast4 = "1234",
                        state = ReminderLifecycleState.ACTIVE,
                    ),
                ),
            autoPayHeader = "AutoPay",
            showUnpaidBillsSummary = true,
            overdueActiveBills = listOf(sampleReminder("over-1")),
            upcomingFilteredActive = listOf(sampleReminder("up-1")),
            upcomingHeader = "Upcoming",
            completedReminders = listOf(sampleReminder("done-1")),
            isLoading = true,
            showFullErrorState = false,
            showSearchEmptyState = true,
            showCompletedEmptyState = false,
            showFilteredEmptyState = false,
            showUpcomingEmptyState = false,
            emptyCompletedTitle = "No completed",
            emptyCompletedBody = "Done",
            emptyUpcomingTitle = "No upcoming",
            emptyUpcomingBody = "Clear",
        )

    private fun noopFeedSlots(): RemindersFeedSlots =
        RemindersFeedSlots(
            searchAndFilters = {},
            errorBanner = {},
            onAllowExactTimingClick = {},
            notificationPermissionBanner = {},
            onRetryFailedSmsPartsClick = {},
            onEditOrCancelSmsClick = {},
            suggestedHeader = {},
            suggestedReminderCard = {},
            onOpenSourceSms = {},
            autoPayLockedConfig = AutoPayLockedConfig(headerTitle = "AutoPay"),
            autoPayNoticeCard = { _, _ -> },
            unpaidBillsSummaryCard = {},
            overdueBillsHeader = {},
            activeReminderCard = {},
            completedHeader = {},
            completedReminderCard = {},
            loadingState = {},
            fullErrorState = {},
            searchEmptyState = {},
            filteredEmptyState = {},
        )

    @Test
    fun remindersFeedItems_emitNonNullLayoutMatchedContentTypes() {
        val scope = RecordingLazyListScope()
        scope.remindersFeedItems(config = sampleFeedConfig(), slots = noopFeedSlots())

        scope.slots.forEach { slot ->
            assertNotNull("Expected non-null contentType for key=${slot.key}", slot.contentType)
        }
        assertEquals(
            listOf(
                RecordedSlot("reminders_search_and_filters", RemindersListContentType.SEARCH_AND_FILTERS),
                RecordedSlot("reminders_error_banner", RemindersListContentType.ERROR_BANNER),
                RecordedSlot("reminders_exact_alarm_banner", ScheduleListContentType.EXACT_ALARM_BANNER),
                RecordedSlot("reminders_direct_boot_strip", ScheduleListContentType.DIRECT_BOOT_STRIP),
                RecordedSlot("reminders_notification_permission_banner", RemindersListContentType.NOTIFICATION_PERMISSION_BANNER),
                RecordedSlot("reminders_sms_needs_attention_header", ScheduleListContentType.SECTION_HEADER),
                RecordedSlot("rem_needs_attention_att-1", ScheduleListContentType.NEEDS_ATTENTION_CARD),
                RecordedSlot("suggested_reminders_header", RemindersListContentType.SECTION_HEADER),
                RecordedSlot("suggested_sug-1", RemindersListContentType.SUGGESTED_REMINDER_CARD),
                RecordedSlot("autopay_notices_header", ScheduleListContentType.SECTION_HEADER),
                RecordedSlot("autopay_ap-1", RemindersListContentType.AUTOPAY_NOTICE_CARD),
                RecordedSlot("unpaid_bills_summary_card", RemindersListContentType.UNPAID_BILLS_SUMMARY),
                RecordedSlot("overdue_bills_header", RemindersListContentType.SECTION_HEADER),
                RecordedSlot("reminder_over-1", RemindersListContentType.ACTIVE_REMINDER_CARD),
                RecordedSlot("active_reminders_header", ScheduleListContentType.SECTION_HEADER),
                RecordedSlot("reminder_up-1", RemindersListContentType.ACTIVE_REMINDER_CARD),
                RecordedSlot("completed_reminders_header", RemindersListContentType.COMPLETED_SECTION_HEADER),
                RecordedSlot("completed_done-1", RemindersListContentType.COMPLETED_REMINDER_CARD),
                RecordedSlot("reminders_loading_state", RemindersListContentType.LOADING_STATE),
                RecordedSlot("empty_search_reminders_card", RemindersListContentType.EMPTY_STATE_PLACEHOLDER),
            ),
            scope.slots,
        )
    }
}
