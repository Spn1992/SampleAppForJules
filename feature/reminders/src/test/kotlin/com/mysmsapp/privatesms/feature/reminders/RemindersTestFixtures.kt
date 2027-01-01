package com.mysmsapp.privatesms.feature.reminders

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.component.SchedulePreviewFixtures
import com.mysmsapp.privatesms.core.model.ReminderType

internal fun ComposeContentTestRule.selectReminderFilter(category: ReminderFilterCategory) {
    if (category in compactReminderFilterCategories(ReminderFilterCategory.ALL)) {
        onNodeWithTag("reminders_filter_${category.name}").performClick()
    } else {
        onNodeWithTag(RemindersTestTags.FILTER_MORE_BUTTON).performClick()
        waitForIdle()
        onNodeWithTag(RemindersTestTags.filterSheetOption(category)).performScrollTo().performClick()
    }
    waitForIdle()
}

internal object RemindersTestFixtures {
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
            subtitle = "Detected from SMS · Dec 18, 7:15 AM · Confirm to enable alert",
            scheduleSummary = "Dec 18, 7:15 AM · Confirm to enable alert",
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
            scheduleSummary = "Today, 5:45 AM · Alert shown while locked",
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
            smartAssistActions =
                SmartAssistActionHelper.deriveActions(
                    reminderType = ReminderType.BILL,
                    title = "BESCOM Electricity Bill",
                    providerName = "BESCOM",
                    referenceCode = null,
                ),
        )
}
