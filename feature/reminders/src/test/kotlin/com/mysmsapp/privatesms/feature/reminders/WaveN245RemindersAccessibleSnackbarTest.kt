package com.mysmsapp.privatesms.feature.reminders

import android.os.Build
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN245RemindersAccessibleSnackbarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun suggestedReminderDismiss_usesIndefiniteWhenExtendedTimeoutAndLongWhenDefault() {
        verifySuggestedDismissSnackbar(recommendedTimeoutMillis = 30_000L, expectedDuration = SnackbarDuration.Indefinite)
    }

    @Test
    fun suggestedReminderDismiss_usesLongWithDismissActionAtDefaultTimeout() {
        verifySuggestedDismissSnackbar(recommendedTimeoutMillis = 10_000L, expectedDuration = SnackbarDuration.Long)
    }

    @Test
    fun stagedCompletion_extendedTimeout_undoCancelsAndManualDismissCommits() {
        val snackbarHostState = SnackbarHostState()
        val stagedIds = mutableListOf<String>()
        val cancelledIds = mutableListOf<String>()
        val committedIds = mutableListOf<String>()
        val activeReminder = sampleActiveReminder(id = "rem-bill-1", title = "Electricity Bill", type = ReminderType.BILL)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides FixedAccessibilityManager(30_000L)) {
                MySmsTheme {
                    RemindersScreen(
                        state = RemindersUiState(isLoading = false, activeReminders = listOf(activeReminder)),
                        snackbarHostState = snackbarHostState,
                        onStageReminderCompletionClick = { stagedIds += it },
                        onCancelStagedReminderCompletionClick = { cancelledIds += it },
                        onCommitStagedReminderCompletionClick = { committedIds += it },
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        // First trigger: Undo cancels staged completion.
        composeRule.onNodeWithText("Mark Paid").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val firstVisuals = snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(firstVisuals)
        assertEquals(SnackbarDuration.Indefinite, firstVisuals?.duration)
        assertTrue(firstVisuals?.withDismissAction == true)
        assertEquals(listOf("rem-bill-1"), stagedIds)

        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertEquals(listOf("rem-bill-1"), cancelledIds)
        assertTrue(committedIds.isEmpty())

        // Second trigger: Manual dismiss icon commits staged completion without hanging.
        composeRule.onNodeWithText("Mark Paid").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        assertNull(snackbarHostState.currentSnackbarData)
        assertEquals(listOf("rem-bill-1"), committedIds)
    }

    @Test
    fun stagedCompletion_replacementSnackbarCommitsPreviousIndefiniteSnackbar() {
        val snackbarHostState = SnackbarHostState()
        val committedIds = mutableListOf<String>()
        val firstReminder = sampleActiveReminder(id = "rem-1", title = "Internet Bill", type = ReminderType.BILL)
        val secondReminder = sampleActiveReminder(id = "rem-2", title = "Water Bill", type = ReminderType.BILL)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides FixedAccessibilityManager(30_000L)) {
                MySmsTheme {
                    RemindersScreen(
                        state = RemindersUiState(isLoading = false, activeReminders = listOf(firstReminder, secondReminder)),
                        snackbarHostState = snackbarHostState,
                        onStageReminderCompletionClick = {},
                        onCancelStagedReminderCompletionClick = {},
                        onCommitStagedReminderCompletionClick = { committedIds += it },
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Mark Paid, Internet Bill").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertEquals(SnackbarDuration.Indefinite, snackbarHostState.currentSnackbarData?.visuals?.duration)

        composeRule.onNodeWithContentDescription("Mark Paid, Water Bill").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        assertEquals(listOf("rem-1"), committedIds)
        assertTrue(
            snackbarHostState.currentSnackbarData
                ?.visuals
                ?.message
                ?.contains("Water Bill") == true,
        )
    }

    @Test
    fun stagedSnooze_extendedTimeout_undoCancelsAndManualDismissCommits() {
        val snackbarHostState = SnackbarHostState()
        val cancelledIds = mutableListOf<String>()
        val committedIds = mutableListOf<String>()
        val reminder = sampleActiveReminder(id = "rem-snooze-1", title = "Flight Check-in", type = ReminderType.TRAVEL)

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides FixedAccessibilityManager(30_000L)) {
                MySmsTheme {
                    RemindersScreen(
                        state = RemindersUiState(isLoading = false, activeReminders = listOf(reminder)),
                        snackbarHostState = snackbarHostState,
                        onStageReminderSnoozeClick = { _, _ -> },
                        onCancelStagedReminderSnoozeClick = { cancelledIds += it },
                        onCommitStagedReminderSnoozeClick = { committedIds += it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // First snooze -> Undo cancels.
        composeRule.onNodeWithTag("reminder_snooze_rem-snooze-1").performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("snooze_option_1h").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val visuals = snackbarHostState.currentSnackbarData?.visuals
        assertEquals(SnackbarDuration.Indefinite, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertEquals(listOf("rem-snooze-1"), cancelledIds)
        assertTrue(committedIds.isEmpty())

        // Second snooze -> Manual dismiss commits.
        composeRule.mainClock.autoAdvance = true
        composeRule.onNodeWithTag("reminder_snooze_rem-snooze-1").performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("snooze_option_1h").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertEquals(listOf("rem-snooze-1"), committedIds)
    }

    @Test
    fun nonStagedSnooze_preservesShortDurationWithoutActionLabel() {
        val snackbarHostState = SnackbarHostState()
        val reminder = sampleActiveReminder(id = "rem-snooze-2", title = "Doctor Visit", type = ReminderType.CUSTOM)

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides FixedAccessibilityManager(30_000L)) {
                MySmsTheme {
                    RemindersScreen(
                        state = RemindersUiState(isLoading = false, activeReminders = listOf(reminder)),
                        snackbarHostState = snackbarHostState,
                        onSnoozeReminderClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminder_snooze_rem-snooze-2").performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("snooze_option_1h").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val visuals = snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(SnackbarDuration.Short, visuals?.duration)
        assertNull(visuals?.actionLabel)
    }

    private fun verifySuggestedDismissSnackbar(
        recommendedTimeoutMillis: Long,
        expectedDuration: SnackbarDuration,
    ) {
        val snackbarHostState = SnackbarHostState()
        var restoredId: String? = null
        val suggestion =
            ReminderCardUiModel(
                reminderId = "sug-1",
                reminderType = ReminderType.TRAVEL,
                title = "IndiGo 6E-204",
                subtitle = "Detected from SMS",
                scheduleSummary = "Tomorrow, 7:15 AM",
                eventEpochMillis = 1_766_022_300_000L,
            )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides FixedAccessibilityManager(recommendedTimeoutMillis)) {
                MySmsTheme {
                    RemindersScreen(
                        state = RemindersUiState(isLoading = false, suggestedReminders = listOf(suggestion)),
                        snackbarHostState = snackbarHostState,
                        onRestoreSuggestedReminderClick = { restoredId = it },
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Dismiss").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        val visuals = snackbarHostState.currentSnackbarData?.visuals
        assertNotNull(visuals)
        assertEquals(expectedDuration, visuals?.duration)
        assertTrue(visuals?.withDismissAction == true)
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertEquals("sug-1", restoredId)
    }

    private fun sampleActiveReminder(
        id: String,
        title: String,
        type: ReminderType,
    ): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = id,
            reminderType = type,
            title = title,
            subtitle = "Upcoming",
            scheduleSummary = "Tomorrow, 9:00 AM",
            eventEpochMillis = 1_766_022_300_000L,
        )

    private class FixedAccessibilityManager(
        private val recommendedTimeoutMillis: Long,
    ) : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean,
        ): Long = recommendedTimeoutMillis
    }
}
