package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.component.SchedulePreviewFixtures
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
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
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAk4RemindersTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
                Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun remindersScreen_markDoneShowsUndoSnackbarAndInvokesReopen() {
        val completedIds = mutableListOf<String>()
        val reopenedIds = mutableListOf<String>()
        val card =
            ReminderCardUiModel(
                reminderId = "bill-undo-1",
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                subtitle = "Due tomorrow",
                scheduleSummary = "Tomorrow, 9:00 AM",
                eventEpochMillis = 1_765_942_200_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(activeReminders = listOf(card)),
                    onMarkReminderCompletedClick = { completedIds.add(it) },
                    onReopenReminderClick = { reopenedIds.add(it) },
                )
            }
        }

        composeRule.onNodeWithTag("reminder_mark_done_bill-undo-1").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("bill-undo-1"), completedIds)

        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("bill-undo-1"), reopenedIds)
    }

    @Test
    fun remindersScreen_dismissSuggestedShowsUndoSnackbarAndInvokesRestore() {
        val dismissedIds = mutableListOf<String>()
        val restoredIds = mutableListOf<String>()
        val suggested =
            ReminderCardUiModel(
                reminderId = "sug-undo-1",
                reminderType = ReminderType.BILL,
                title = "Airtel Postpaid Bill",
                subtitle = "Detected from SMS",
                scheduleSummary = "In 2 days",
                eventEpochMillis = 1_765_942_200_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(suggestedReminders = listOf(suggested)),
                    onDismissSuggestedReminderClick = { dismissedIds.add(it) },
                    onRestoreSuggestedReminderClick = { restoredIds.add(it) },
                )
            }
        }

        composeRule.onNodeWithTag("suggested_dismiss_sug-undo-1").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("sug-undo-1"), dismissedIds)

        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("sug-undo-1"), restoredIds)
    }

    @Test
    fun remindersScreen_completedCardExposesReopenAndConfirmedDelete() {
        val reopenedIds = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()
        val completed =
            ReminderCardUiModel(
                reminderId = "done-1",
                reminderType = ReminderType.CUSTOM,
                title = "Renew passport",
                subtitle = "Completed",
                scheduleSummary = "Yesterday",
                eventEpochMillis = 1_765_942_200_000L,
                isCompleted = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(completedReminders = listOf(completed)),
                    onReopenReminderClick = { reopenedIds.add(it) },
                    onDeleteReminderClick = { deletedIds.add(it) },
                )
            }
        }

        composeRule.onNodeWithTag("reminders_filter_COMPLETED").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("completed_reopen_done-1").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("done-1"), reopenedIds)

        composeRule.onNodeWithTag("completed_more_done-1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("completed_delete_done-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.DELETE_CONFIRM_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("done-1"), deletedIds)
    }

    @Test
    fun remindersScreen_editSnoozedReminderPreservesSnoozedTriggerTimestamp() {
        val now = System.currentTimeMillis()
        val originalDue = now + 2L * 3_600_000L
        val snoozedTrigger = now + 26L * 3_600_000L
        var savedEpochMillis: Long? = null
        val snoozedCard =
            ReminderCardUiModel(
                reminderId = "snoozed-1",
                reminderType = ReminderType.CUSTOM,
                title = "Call insurance agent",
                subtitle = "Snoozed",
                scheduleSummary = "Snoozed",
                eventEpochMillis = originalDue,
                triggerEpochMillis = snoozedTrigger,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(activeReminders = listOf(snoozedCard)),
                    onEditReminderClick = { _, _, _, trigger -> savedEpochMillis = trigger },
                )
            }
        }

        composeRule.onNodeWithTag("reminder_more_snoozed-1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_edit_snoozed-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_save_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(snoozedTrigger, savedEpochMillis)
    }

    @Test
    fun remindersScreen_failedScheduledSmsOnlyShownInAllFilterTab() {
        val failedSms = SchedulePreviewFixtures.threePartHindiNeedsAttentionMessage()
        val bill =
            ReminderCardUiModel(
                reminderId = "bill-1",
                reminderType = ReminderType.BILL,
                title = "Electricity Bill",
                subtitle = "Due tomorrow",
                scheduleSummary = "Tomorrow",
                eventEpochMillis = 1_765_942_200_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            activeReminders = listOf(bill),
                            needsAttentionMessages = listOf(failedSms),
                        ),
                )
            }
        }

        composeRule.onNodeWithText("Maa", substring = true).assertIsDisplayed()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag("reminders_filter_ALL")),
                useUnmergedTree = true,
            ).assertIsDisplayed()

        composeRule.onNodeWithTag("reminders_filter_BILLS").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag("reminders_filter_BILLS")),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag("reminders_filter_ALL")),
                useUnmergedTree = true,
            ).assertDoesNotExist()
        composeRule.onNodeWithText("Maa", substring = true).assertDoesNotExist()
    }

    @Test
    fun reminderEditorBottomSheet_validatesAgainstLiveClockWhenTimeAdvances() {
        var currentNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val initialTrigger = Instant.parse("2026-05-15T10:05:00Z").toEpochMilli()
        var saved = false

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit reminder",
                    initialTitle = "Take medicine",
                    initialType = ReminderType.CUSTOM,
                    initialEventEpochMillis = initialTrigger,
                    nowProvider = { currentNow },
                    onDismiss = {},
                    onSave = { _, _, _ -> saved = true },
                )
            }
        }

        // Select Custom time (seeded to initialTrigger = +5m), then advance live clock past it
        composeRule.onNodeWithTag("new_reminder_preset_CUSTOM").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag("new_reminder_preset_CUSTOM")),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        currentNow = Instant.parse("2026-05-15T10:10:00Z").toEpochMilli()
        composeRule.onNodeWithTag("new_reminder_save_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue("Save must be blocked when live clock has passed trigger time", !saved)
        composeRule
            .onNodeWithTag("new_reminder_past_time_error")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
    }

    @Test
    fun remindersScreen_errorBannerSurfacesErrorWithRetryAndDismiss() {
        var retried = false
        var dismissed = false

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            errorMessage = "Could not load reminders.",
                            canRetryError = true,
                        ),
                    onRetryErrorClick = { retried = true },
                    onDismissErrorClick = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithTag(RemindersTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_RETRY_BUTTON).performClick()
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        assertTrue(retried)
        assertTrue(dismissed)
    }

    @Test
    fun remindersScreen_interactiveLabeledControlsComplyWithWcag253LabelInName() {
        val activeReminders =
            listOf(
                ReminderCardUiModel(
                    reminderId = "bill-253",
                    reminderType = ReminderType.BILL,
                    title = "BESCOM Electricity Bill",
                    subtitle = "Due tomorrow",
                    scheduleSummary = "Tomorrow, 9:00 AM",
                ),
                ReminderCardUiModel(
                    reminderId = "travel-253",
                    reminderType = ReminderType.TRAVEL,
                    title = "Shatabdi Express 12009",
                    subtitle = "IRCTC",
                    scheduleSummary = "Today, 5:45 AM",
                ),
            )

        composeRule.setContent {
            MySmsTheme { RemindersScreen(state = RemindersUiState(activeReminders = activeReminders)) }
        }
        composeRule.waitForIdle()

        val expectedControls =
            listOf(
                Triple("reminders_open_scheduler_button", false, "Scheduled SMS" to "Scheduled SMS, open queue"),
                Triple("reminder_mark_done_bill-253", true, "Mark Paid" to "Mark Paid, BESCOM Electricity Bill"),
                Triple("reminder_mark_done_travel-253", true, "Mark Done" to "Mark Done, Shatabdi Express 12009"),
            )
        expectedControls.forEach { (tag, needsScroll, expected) ->
            val matcher = composeRule.onNodeWithTag(tag)
            val node = (if (needsScroll) matcher.performScrollTo() else matcher).fetchSemanticsNode()
            val visibleLabel =
                node.config
                    .getOrNull(SemanticsProperties.Text)
                    ?.joinToString(" ") { it.text }
                    .orEmpty()
            val accessibleName =
                node.config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    ?.joinToString(" ")
                    .orEmpty()
            assertEquals("Visible label mismatch for $tag", expected.first, visibleLabel)
            assertEquals("Accessible name mismatch for $tag", expected.second, accessibleName)
        }

        val interactiveNodes =
            composeRule
                .onAllNodes(SemanticsMatcher("clickable") { SemanticsActions.OnClick in it.config })
                .fetchSemanticsNodes()
        assertTrue("Expected interactive nodes in RemindersScreen", interactiveNodes.isNotEmpty())
        interactiveNodes.forEach(::assertNodeCompliesWithLabelInName)
    }

    private fun assertNodeCompliesWithLabelInName(node: SemanticsNode) {
        val visibleTexts =
            node.config
                .getOrNull(SemanticsProperties.Text)
                ?.map { it.text.trim().replace(Regex("\\s+"), " ") }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        val contentDescriptions =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.map { it.trim().replace(Regex("\\s+"), " ") }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        if (visibleTexts.isEmpty() || contentDescriptions.isEmpty()) return

        val accessibleName = contentDescriptions.joinToString(" ").lowercase()
        val primaryVisibleLabel = visibleTexts.first().lowercase()
        assertTrue(
            "WCAG 2.5.3 violation: accessible name '$accessibleName' must start with visible label '$primaryVisibleLabel'",
            accessibleName.startsWith(primaryVisibleLabel),
        )
        visibleTexts.forEach { label ->
            assertTrue(
                "WCAG 2.5.3 violation: accessible name '$accessibleName' must contain visible text '${label.lowercase()}'",
                accessibleName.contains(label.lowercase()),
            )
        }
    }
}
