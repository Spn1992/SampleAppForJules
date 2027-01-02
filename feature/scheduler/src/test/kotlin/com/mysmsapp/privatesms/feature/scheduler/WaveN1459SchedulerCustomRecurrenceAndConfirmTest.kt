package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1459SchedulerCustomRecurrenceAndConfirmTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `formatRecurrenceBadgeLabel formats standard and custom recurrence rules`() {
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        assertEquals("Repeats monthly", formatRecurrenceBadgeLabel("FREQ=MONTHLY;INTERVAL=1", resources))
        assertEquals("Repeats every 3 days", formatRecurrenceBadgeLabel("FREQ=DAILY;INTERVAL=3", resources))
        assertEquals(
            "Repeats every 2 weeks on Mon, Wed, Fri",
            formatRecurrenceBadgeLabel("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR", resources),
        )
        assertEquals("Repeats every 2 years", formatRecurrenceBadgeLabel("FREQ=YEARLY;INTERVAL=2", resources))
        assertEquals(null, formatRecurrenceBadgeLabel("FREQ=INVALID;INTERVAL=999", resources))
    }

    @Test
    fun `SchedulerScreen surfaces AWAITING_CONFIRMATION row with Send now and Snooze actions`() {
        var sentNowUuid: String? = null
        var snoozedUuid: String? = null
        val item =
            ScheduledQueueItemUiModel(
                scheduleUuid = "awaiting-uuid-1",
                recipientTitle = "Casey",
                timingSubtitle = "Waiting for confirmation · 10:00 AM",
                bodyPreview = "Ready to send?",
                simBadgeLabel = "SIM 1",
                recurrenceBadgeLabel = "Repeats every 2 weeks on Mon, Wed, Fri",
                timingDisplay = ScheduledTimingDisplay.AwaitingConfirmation("10:00 AM"),
                isAwaitingConfirmation = true,
                askBeforeSending = true,
                isEditable = true,
            )
        val uiState =
            SchedulerUiState(
                scheduledItems = listOf(item),
                isLoading = false,
            )

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state = uiState,
                    onBackClick = {},
                    onScheduleSmsClick = {},
                    onCancelScheduledSmsClick = {},
                    onRetryFailedPartsClick = {},
                    onSnoozeScheduledSmsClick = { snoozedUuid = it },
                    onSendNowScheduledSmsClick = { sentNowUuid = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Casey").assertIsDisplayed()
        composeRule.onNodeWithText("Repeats every 2 weeks on Mon, Wed, Fri").assertIsDisplayed()
        composeRule.onNodeWithTag("scheduled_send_now_awaiting-uuid-1").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("scheduled_snooze_awaiting-uuid-1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals("awaiting-uuid-1", sentNowUuid)
        assertEquals("awaiting-uuid-1", snoozedUuid)
        assertTrue(item.isAwaitingConfirmation)
    }
}
