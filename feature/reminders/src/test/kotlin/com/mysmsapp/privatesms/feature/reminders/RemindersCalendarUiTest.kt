package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class RemindersCalendarUiTest {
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
    fun viewModeToggle_defaultsToList_exposesTabSemantics_andSwitchesToCalendar() {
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

        val selectableGroupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        composeRule
            .onNode(hasTestTag(RemindersCalendarTestTags.LIST_MODE_BUTTON) and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
        composeRule
            .onNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON) and hasAnyAncestor(selectableGroupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsNotSelected()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CARD).assertDoesNotExist()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).assertIsSelected()
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_LEGEND_ROW).assertIsDisplayed()
    }

    @Test
    fun calendarMode_navigatesMonthsAndJumpsBackToToday() {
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

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_TODAY_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_NEXT_MONTH_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_TODAY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MONTH_LABEL).assert(hasText("June 2026"))
        scrollToNode(hasText("June Internet Bill"))
        composeRule.onNodeWithText("June Internet Bill").assertIsDisplayed()

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_TODAY_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MONTH_LABEL).assert(hasText("May 2026"))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_TODAY_BUTTON).assertDoesNotExist()
    }

    @Test
    fun calendarMode_daySelectionFiltersAgenda_clearRestoresMonth_andPreservesCardActions() {
        var markedPaidId: String? = null
        var exportedTitle: String? = null

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = sampleUiState(),
                    onMarkReminderCompletedClick = { markedPaidId = it },
                    onAddToCalendarClick = { exportedTitle = it.title },
                    currentTimeMillisProvider = { fixedNowMillis },
                    zoneIdProvider = { zoneId },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        val may20Tag = RemindersCalendarTestTags.dayCellTag(LocalDate.of(2026, 5, 20))
        composeRule.onNodeWithTag(may20Tag).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(may20Tag).assertIsSelected()
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_AGENDA_HEADER))
        composeRule
            .onNodeWithTag(RemindersCalendarTestTags.CALENDAR_AGENDA_HEADER)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CLEAR_DAY_BUTTON).assertIsDisplayed()

        scrollToNode(hasText("Flight to Bengaluru"))
        composeRule.onNodeWithText("Flight to Bengaluru").assertIsDisplayed()
        composeRule.onNodeWithText("Electricity Bill").assertDoesNotExist()

        scrollToNode(hasTestTag("reminder_more_travel-20"))
        composeRule.onNodeWithTag("reminder_more_travel-20").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Add to calendar").performClick()
        composeRule.waitForIdle()
        assertEquals("Flight to Bengaluru", exportedTitle)

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CLEAR_DAY_BUTTON))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CLEAR_DAY_BUTTON).performClick()
        composeRule.waitForIdle()

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(may20Tag).assertIsNotSelected()

        scrollToNode(hasTestTag("reminder_mark_done_bill-10"))
        composeRule.onNodeWithTag("reminder_mark_done_bill-10").performClick()
        composeRule.waitForIdle()
        assertEquals("bill-10", markedPaidId)
    }

    @Test
    fun calendarMode_updatesWithCategoryFilterSearch_andRespectsFinanceLockForAutoPay() {
        val baseActive = sampleUiState().activeReminders
        var uiState by mutableStateOf(
            sampleUiState().copy(
                isFinanceLocked = true,
                autoPayNotices = listOf(sampleAutoPayNotice()),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = uiState,
                    onSearchQueryChange = { query ->
                        uiState =
                            uiState.copy(
                                searchQuery = query,
                                activeReminders =
                                    if (query.isBlank()) {
                                        baseActive
                                    } else {
                                        baseActive.filter { it.title.contains(query, ignoreCase = true) }
                                    },
                            )
                    },
                    currentTimeMillisProvider = { fixedNowMillis },
                    zoneIdProvider = { zoneId },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_MODE_BUTTON).performClick()
        composeRule.waitForIdle()

        scrollToNode(hasTestTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE))
        composeRule.onNodeWithTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithText("Secret AutoPay Mandate").assertDoesNotExist()

        scrollToNode(hasTestTag("reminders_filter_BILLS"))
        composeRule.onNodeWithTag("reminders_filter_BILLS").performClick()
        composeRule.waitForIdle()

        scrollToNode(hasText("Electricity Bill"))
        composeRule.onNodeWithText("Electricity Bill").assertIsDisplayed()
        composeRule.onNodeWithText("Flight to Bengaluru").assertDoesNotExist()

        // Unmatched search in calendar mode shows SEARCH_EMPTY_STATE with a working Clear search button.
        uiState = uiState.copy(searchQuery = "NonExistent", activeReminders = emptyList())
        composeRule.waitForIdle()
        scrollToNode(hasTestTag(RemindersTestTags.SEARCH_EMPTY_STATE))
        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_EMPTY_AGENDA).assertDoesNotExist()

        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_EMPTY_CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("", uiState.searchQuery)
        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        composeRule.onNodeWithTag(RemindersCalendarTestTags.CALENDAR_CARD).assertIsDisplayed()
    }

    @Test
    fun calendarMode_dayCellsExposeTalkBackSemanticsAndMeet48dpTouchTargetsAt200PercentFontScale() {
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

        scrollToNode(hasTestTag(RemindersCalendarTestTags.CALENDAR_CARD))
        val may10Tag = RemindersCalendarTestTags.dayCellTag(LocalDate.of(2026, 5, 10))
        composeRule
            .onNodeWithTag(may10Tag)
            .assertContentDescriptionContains("1 reminder", substring = true)
            .assertContentDescriptionContains("1 overdue", substring = true)

        val may10Bounds = composeRule.onNodeWithTag(may10Tag).fetchSemanticsNode().boundsInRoot
        val may10HeightDp = with(composeRule.density) { may10Bounds.height.toDp() }
        val may10WidthDp = with(composeRule.density) { may10Bounds.width.toDp() }
        assertTrue("Day cell height ($may10HeightDp) must be >= 48.dp", may10HeightDp >= 48.dp)
        assertTrue("Day cell width ($may10WidthDp) must be >= 48.dp", may10WidthDp >= 48.dp)

        val prevBounds =
            composeRule
                .onNodeWithTag(RemindersCalendarTestTags.CALENDAR_PREV_MONTH_BUTTON)
                .fetchSemanticsNode()
                .boundsInRoot
        val prevHeightDp = with(composeRule.density) { prevBounds.height.toDp() }
        assertTrue("Prev month button height ($prevHeightDp) must be >= 48.dp", prevHeightDp >= 48.dp)
    }

    @Test
    fun rememberRemindersCalendarMonth_skipsBuildsInListMode_andReusesSameDayCacheInCalendarMode() {
        val activeReminders = sampleUiState().activeReminders
        var viewMode by mutableStateOf(RemindersViewMode.LIST)
        var nowMillis by mutableLongStateOf(epochMillis(2026, 5, 15, 10, 0))
        var tick by mutableIntStateOf(0)
        var buildCount = 0
        var latestMonth: RemindersCalendarMonth? = null

        composeRule.setContent {
            tick
            latestMonth =
                rememberRemindersCalendarMonth(
                    selectedViewMode = viewMode,
                    filteredActive = activeReminders,
                    filteredSuggested = emptyList(),
                    completedReminders = emptyList(),
                    isCompletedFilter = false,
                    displayedYearMonth = null,
                    selectedCalendarDate = null,
                    currentTimeMillisProvider = { nowMillis },
                    zoneIdProvider = { zoneId },
                    locale = Locale.US,
                    buildCalendarMonth = { reminders, month, selected, refMillis, zone, locale ->
                        buildCount += 1
                        RemindersCalendarCalculator.buildCalendarMonth(reminders, month, selected, refMillis, zone, locale)
                    },
                )
        }
        composeRule.waitForIdle()
        assertEquals(0, buildCount)
        assertNull(latestMonth)

        nowMillis = epochMillis(2026, 5, 15, 10, 5)
        tick += 1
        composeRule.waitForIdle()
        assertEquals(0, buildCount)
        assertNull(latestMonth)

        viewMode = RemindersViewMode.CALENDAR
        composeRule.waitForIdle()
        assertEquals(1, buildCount)
        assertNotNull(latestMonth)
        assertEquals(LocalDate.of(2026, 5, 15), latestMonth?.today)

        nowMillis += 250L
        tick += 1
        composeRule.waitForIdle()
        nowMillis = epochMillis(2026, 5, 15, 23, 59) + 59_999L
        tick += 1
        composeRule.waitForIdle()
        assertEquals(1, buildCount)
        assertEquals(LocalDate.of(2026, 5, 15), latestMonth?.today)

        viewMode = RemindersViewMode.LIST
        composeRule.waitForIdle()
        assertEquals(1, buildCount)
        assertNull(latestMonth)
    }

    @Test
    fun rememberRemindersCalendarMonth_rebuildsOnMidnightRolloverAndZoneIdChange() {
        val activeReminders = sampleUiState().activeReminders
        var nowMillis by mutableLongStateOf(epochMillis(2026, 5, 15, 23, 59) + 59_000L)
        var currentZone by mutableStateOf(zoneId)
        var currentLocale by mutableStateOf(Locale.US)
        var buildCount = 0
        var latestMonth: RemindersCalendarMonth? = null

        composeRule.setContent {
            latestMonth =
                rememberRemindersCalendarMonth(
                    selectedViewMode = RemindersViewMode.CALENDAR,
                    filteredActive = activeReminders,
                    filteredSuggested = emptyList(),
                    completedReminders = emptyList(),
                    isCompletedFilter = false,
                    displayedYearMonth = null,
                    selectedCalendarDate = null,
                    currentTimeMillisProvider = { nowMillis },
                    zoneIdProvider = { currentZone },
                    locale = currentLocale,
                    buildCalendarMonth = { reminders, month, selected, refMillis, zone, locale ->
                        buildCount += 1
                        RemindersCalendarCalculator.buildCalendarMonth(reminders, month, selected, refMillis, zone, locale)
                    },
                )
        }
        composeRule.waitForIdle()
        assertEquals(1, buildCount)
        assertEquals(LocalDate.of(2026, 5, 15), latestMonth?.today)
        assertEquals(5, latestMonth?.leadingEmptyCellCount)

        // Crossing midnight in Asia/Kolkata updates calendarToday and triggers a rebuild.
        nowMillis = epochMillis(2026, 5, 16, 0, 0) + 1_000L
        composeRule.waitForIdle()
        assertEquals(2, buildCount)
        assertEquals(LocalDate.of(2026, 5, 16), latestMonth?.today)

        // Changing ZoneId to a zone where the same instant is the previous local date rebuilds.
        currentZone = ZoneId.of("America/Los_Angeles")
        composeRule.waitForIdle()
        assertEquals(3, buildCount)
        assertEquals(LocalDate.of(2026, 5, 15), latestMonth?.today)

        // Changing ZoneId when localDate is unchanged still rebuilds because ZoneId is a remember key.
        nowMillis = epochMillis(2026, 5, 16, 12, 0)
        currentZone = ZoneId.of("Asia/Kolkata")
        composeRule.waitForIdle()
        assertEquals(4, buildCount)
        assertEquals(LocalDate.of(2026, 5, 16), latestMonth?.today)

        currentZone = ZoneId.of("UTC")
        composeRule.waitForIdle()
        assertEquals(5, buildCount)
        assertEquals(LocalDate.of(2026, 5, 16), latestMonth?.today)

        // Changing Locale from Sunday-first (en-US) to Monday-first (en-GB) rebuilds with updated offset.
        currentLocale = Locale.UK
        composeRule.waitForIdle()
        assertEquals(6, buildCount)
        assertEquals(4, latestMonth?.leadingEmptyCellCount)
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

    private fun sampleAutoPayNotice(): SmartReminderItem =
        SmartReminderItem(
            reminderId = "ap-1",
            sourceSmsId = "sms-ap-1",
            linkedTransactionId = "txn-1",
            title = "Secret AutoPay Mandate",
            provider = "HDFC Bank",
            amountPaise = 99_900L,
            dueAtEpochMillis = epochMillis(2026, 5, 16, 9, 0),
            umnOrMandateRef = "UMN999",
            accountLast4 = "4321",
            state = ReminderLifecycleState.ACTIVE,
        )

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
