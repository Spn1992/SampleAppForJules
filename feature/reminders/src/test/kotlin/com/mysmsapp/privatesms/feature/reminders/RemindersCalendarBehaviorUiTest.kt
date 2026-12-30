package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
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
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class RemindersCalendarBehaviorUiTest {
    private val zoneId: ZoneId = ZoneId.of("Asia/Kolkata")
    private val fixedNowMillis: Long = epochMillis(2026, 5, 15, 10, 0)

    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
                Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun calendarMode_emptyCategoryFilterShowsFilterEmptyStateWithWorkingResetButton() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = sampleUiState(),
                    currentTimeMillisProvider = { fixedNowMillis },
                    zoneIdProvider = { zoneId },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()

        // No DELIVERIES reminders exist in sampleUiState().
        scrollToNode(hasTestTag("reminders_filter_DELIVERIES"))
        composeRule.onNodeWithTag("reminders_filter_DELIVERIES").performClick()
        composeRule.waitForIdle()

        scrollToNode(hasTestTag(RemindersTestTags.FILTER_EMPTY_STATE))
        composeRule.onNodeWithTag(RemindersTestTags.FILTER_EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CARD).assertDoesNotExist()

        composeRule.onNodeWithTag(RemindersTestTags.FILTER_EMPTY_RESET_BUTTON).performClick()
        composeRule.waitForIdle()

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CARD).assertIsDisplayed()
    }

    @Test
    fun calendarMode_autoPayFilterSuppressesEmptyCalendarGridAndPreservesFinanceLockPrivacy() {
        val autoPayItem =
            SmartReminderItem(
                reminderId = "ap-1",
                sourceSmsId = "sms-ap-1",
                linkedTransactionId = "txn-1",
                title = "Netflix AutoPay Mandate",
                provider = "HDFC Bank",
                amountPaise = 64_900L,
                dueAtEpochMillis = epochMillis(2026, 5, 16, 9, 0),
                umnOrMandateRef = "UMN123",
                accountLast4 = "4321",
                state = ReminderLifecycleState.ACTIVE,
            )
        var uiState by mutableStateOf(
            sampleUiState().copy(
                isFinanceLocked = true,
                autoPayNotices = listOf(autoPayItem),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = uiState,
                    currentTimeMillisProvider = { fixedNowMillis },
                    zoneIdProvider = { zoneId },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()
        scrollToNode(hasTestTag("reminders_filter_AUTOPAY"))
        composeRule.onNodeWithTag("reminders_filter_AUTOPAY").performClick()
        composeRule.waitForIdle()

        // Locked: shows locked notice, never exposes masked AutoPay title, never renders empty calendar grid.
        scrollToNode(hasTestTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE))
        composeRule.onNodeWithTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithText("Netflix AutoPay Mandate").assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA).assertDoesNotExist()

        // Unlocked with AutoPay notices: shows notice, suppresses empty reminder calendar grid.
        uiState = uiState.copy(isFinanceLocked = false)
        composeRule.waitForIdle()
        scrollToNode(hasText("Netflix AutoPay Mandate"))
        composeRule.onNodeWithText("Netflix AutoPay Mandate").assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA).assertDoesNotExist()

        // Unlocked without AutoPay notices: shows FILTER_EMPTY_STATE with Reset filter button.
        uiState = uiState.copy(autoPayNotices = emptyList())
        composeRule.waitForIdle()
        scrollToNode(hasTestTag(RemindersTestTags.FILTER_EMPTY_STATE))
        composeRule.onNodeWithTag(RemindersTestTags.FILTER_EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA).assertDoesNotExist()
    }

    @Test
    fun calendarMode_emptyAgendaCardExposes48dpInlineActionsAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    RemindersScreen(
                        state = sampleUiState(),
                        currentTimeMillisProvider = { fixedNowMillis },
                        zoneIdProvider = { zoneId },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()

        // Select an empty day (May 18, 2026) -> both Show full month and New Reminder buttons appear.
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.dayCellTag(LocalDate.of(2026, 5, 18))).performClick()
        composeRule.waitForIdle()

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA).assertIsDisplayed()
        val showMonthNode =
            composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA_SHOW_MONTH_BUTTON)
        val newReminderNode =
            composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA_NEW_REMINDER_BUTTON)
        showMonthNode.assertIsDisplayed()
        newReminderNode.assertIsDisplayed()

        val showMonthHeightDp =
            with(composeRule.density) {
                showMonthNode
                    .fetchSemanticsNode()
                    .boundsInRoot.height
                    .toDp()
            }
        val newReminderHeightDp =
            with(composeRule.density) {
                newReminderNode
                    .fetchSemanticsNode()
                    .boundsInRoot.height
                    .toDp()
            }
        assertTrue("Show full month height ($showMonthHeightDp) must be >= 48.dp", showMonthHeightDp >= 48.dp)
        assertTrue("New Reminder height ($newReminderHeightDp) must be >= 48.dp", newReminderHeightDp >= 48.dp)

        // Tapping Show full month clears selected day and restores May agenda.
        showMonthNode.performClick()
        composeRule.waitForIdle()
        scrollToNode(hasText("Electricity Bill"))
        composeRule.onNodeWithText("Electricity Bill").assertIsDisplayed()

        // Navigate to July 2026 (empty month) -> only New Reminder button appears.
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_NEXT_MONTH_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_NEXT_MONTH_BUTTON).performClick()
        composeRule.waitForIdle()

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA))
        composeRule
            .onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA_SHOW_MONTH_BUTTON)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA_NEW_REMINDER_BUTTON)
            .assertIsDisplayed()
    }

    @Test
    fun calendarMode_prefillsFutureSelectedDateFromEmptyCardAndFab() {
        val savedTriggers = mutableListOf<Long>()
        setRemindersContent { savedTriggers.add(it) }

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()

        // Select future empty date (May 22, 2026) -> empty-agenda New Reminder button prefills May 22 9:00 AM.
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.dayCellTag(LocalDate.of(2026, 5, 22))).performClick()
        composeRule.waitForIdle()
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA_NEW_REMINDER_BUTTON))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA_NEW_REMINDER_BUTTON).performClick()
        composeRule.waitForIdle()
        saveReminderWithTitle("From empty card")
        assertEquals(1, savedTriggers.size)
        assertEquals(epochMillis(2026, 5, 22, 9, 0), savedTriggers.last())

        // Same future date selected -> FAB also prefills May 22 9:00 AM.
        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()
        saveReminderWithTitle("From FAB")
        assertEquals(2, savedTriggers.size)
        assertEquals(epochMillis(2026, 5, 22, 9, 0), savedTriggers.last())
    }

    @Test
    fun calendarMode_creationFallsBackSafelyForListModeUnselectedCalendarAndPastDate() {
        val savedTriggers = mutableListOf<Long>()
        setRemindersContent { savedTriggers.add(it) }

        // 1. List mode -> default tomorrow 9:00 AM (May 16, 2026 09:00).
        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()
        saveReminderWithTitle("List default")
        assertEquals(1, savedTriggers.size)
        assertEquals(epochMillis(2026, 5, 16, 9, 0), savedTriggers.last())

        // 2. Unselected calendar mode -> retains default tomorrow 9:00 AM.
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()
        saveReminderWithTitle("Unselected calendar")
        assertEquals(2, savedTriggers.size)
        assertEquals(epochMillis(2026, 5, 16, 9, 0), savedTriggers.last())

        // 3. Past date selected (May 10, 2026) -> falls back safely to future default, never past.
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.dayCellTag(LocalDate.of(2026, 5, 10))).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()
        saveReminderWithTitle("From past date")
        assertEquals(3, savedTriggers.size)
        val pastSelectionTrigger = savedTriggers.last()
        assertTrue("Trigger ($pastSelectionTrigger) must be strictly in the future", pastSelectionTrigger > fixedNowMillis)
        assertEquals(epochMillis(2026, 5, 16, 9, 0), pastSelectionTrigger)
    }

    @Test
    @Config(qualifiers = "en-rGB-w390dp-h844dp-xxhdpi")
    fun calendarMode_usesMondayFirstWeekdaysAndAlignedColumnsUnderUkLocale() {
        setRemindersContent {}
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))

        val mondayBounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.weekdayHeaderTag(DayOfWeek.MONDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val sundayBounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.weekdayHeaderTag(DayOfWeek.SUNDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val fridayBounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.weekdayHeaderTag(DayOfWeek.FRIDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val may1Bounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.dayCellTag(LocalDate.of(2026, 5, 1)))
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Monday header must be left of Sunday header in en-GB", mondayBounds.left < sundayBounds.left)
        assertTrue(
            "May 1, 2026 (Friday) must align beneath Friday header in en-GB",
            abs(may1Bounds.center.x - fridayBounds.center.x) <= 4f,
        )
    }

    @Test
    @Config(qualifiers = "en-rUS-w390dp-h844dp-xxhdpi")
    fun calendarMode_usesSundayFirstWeekdaysAndAlignedColumnsUnderUsLocale() {
        setRemindersContent {}
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))

        val sundayBounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.weekdayHeaderTag(DayOfWeek.SUNDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val mondayBounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.weekdayHeaderTag(DayOfWeek.MONDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val fridayBounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.weekdayHeaderTag(DayOfWeek.FRIDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val may1Bounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.dayCellTag(LocalDate.of(2026, 5, 1)))
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Sunday header must be left of Monday header in en-US", sundayBounds.left < mondayBounds.left)
        assertTrue(
            "May 1, 2026 (Friday) must align beneath Friday header in en-US",
            abs(may1Bounds.center.x - fridayBounds.center.x) <= 4f,
        )
    }

    private fun setRemindersContent(onTriggerSaved: (Long) -> Unit) {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = sampleUiState(),
                    onCreateReminder = { _, _, triggerMillis, _ -> onTriggerSaved(triggerMillis) },
                    currentTimeMillisProvider = { fixedNowMillis },
                    zoneIdProvider = { zoneId },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun saveReminderWithTitle(title: String) {
        composeRule.onNodeWithTag("new_reminder_title_input").performTextInput(title)
        composeRule.onNodeWithTag("new_reminder_save_button").performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun scrollToNode(matcher: SemanticsMatcher) {
        composeRule.onNode(hasScrollAction()).performScrollToNode(matcher)
        composeRule.waitForIdle()
    }

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zoneId).toInstant().toEpochMilli()

    private fun sampleUiState(): RemindersUiState =
        RemindersUiState(
            isLoading = false,
            activeReminders =
                listOf(
                    ReminderCardUiModel(
                        reminderId = "bill-10",
                        reminderType = ReminderType.BILL,
                        title = "Electricity Bill",
                        subtitle = "BESCOM",
                        scheduleSummary = "10 May",
                        eventEpochMillis = epochMillis(2026, 5, 10, 9, 0),
                        isOverdue = true,
                    ),
                    ReminderCardUiModel(
                        reminderId = "travel-20",
                        reminderType = ReminderType.TRAVEL,
                        title = "Flight to Bengaluru",
                        subtitle = "IndiGo",
                        scheduleSummary = "20 May",
                        eventEpochMillis = epochMillis(2026, 5, 20, 14, 0),
                    ),
                    ReminderCardUiModel(
                        reminderId = "bill-june",
                        reminderType = ReminderType.BILL,
                        title = "June Internet Bill",
                        subtitle = "ACT Fibernet",
                        scheduleSummary = "05 Jun",
                        eventEpochMillis = epochMillis(2026, 6, 5, 10, 0),
                    ),
                ),
        )
}
