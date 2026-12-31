package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookActivityCalendarLocaleComposeTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val indiaZone = ZoneId.of("Asia/Kolkata")

    private fun march2026Month(locale: Locale): PassbookActivityCalendarMonth {
        val baseIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = emptyList(),
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                zoneId = indiaZone,
            )
        return PassbookActivityCalendarCalculator.projectCalendarMonth(
            baseIndex = baseIndex,
            periodScope = PassbookPeriodScope.Month,
            selectedYearMonth = YearMonth.of(2026, 3),
            referenceTimeMillis = ZonedDateTime.of(2026, 3, 14, 12, 0, 0, 0, indiaZone).toInstant().toEpochMilli(),
            zoneId = indiaZone,
            locale = locale,
        )
    }

    @Test
    @Config(qualifiers = "fr-rFR-w390dp-h1180dp-xxhdpi")
    fun calendarWeekdayHeadersAndDayAlignmentUseMondayFirstUnderFrenchLocale() {
        val calendarMonth = march2026Month(Locale.FRANCE)

        composeRule.setContent {
            MySmsTheme {
                PassbookActivityCalendarCard(
                    calendarMonth = calendarMonth,
                    hideBalances = false,
                    onSelectDate = {},
                    onNavigateMonth = {},
                    onReturnToMonthScope = {},
                )
            }
        }

        val mondayBounds =
            composeRule
                .onNodeWithTag(PassbookActivityCalendarTestTags.weekdayHeaderTag(DayOfWeek.MONDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val sundayBounds =
            composeRule
                .onNodeWithTag(PassbookActivityCalendarTestTags.weekdayHeaderTag(DayOfWeek.SUNDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val march1Bounds =
            composeRule
                .onNodeWithTag(PassbookActivityCalendarTestTags.dayCellTag(LocalDate.of(2026, 3, 1)))
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Monday header must be left of Sunday header in fr-FR", mondayBounds.left < sundayBounds.left)
        assertTrue(
            "March 1, 2026 (Sunday) must align beneath Sunday column in fr-FR",
            abs(march1Bounds.center.x - sundayBounds.center.x) <= 4f,
        )
    }

    @Test
    @Config(qualifiers = "en-rUS-w390dp-h1180dp-xxhdpi")
    fun calendarWeekdayHeadersAndDayAlignmentUseSundayFirstUnderUsLocale() {
        val calendarMonth = march2026Month(Locale.US)

        composeRule.setContent {
            MySmsTheme {
                PassbookActivityCalendarCard(
                    calendarMonth = calendarMonth,
                    hideBalances = false,
                    onSelectDate = {},
                    onNavigateMonth = {},
                    onReturnToMonthScope = {},
                )
            }
        }

        val sundayBounds =
            composeRule
                .onNodeWithTag(PassbookActivityCalendarTestTags.weekdayHeaderTag(DayOfWeek.SUNDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val mondayBounds =
            composeRule
                .onNodeWithTag(PassbookActivityCalendarTestTags.weekdayHeaderTag(DayOfWeek.MONDAY))
                .fetchSemanticsNode()
                .boundsInRoot
        val march1Bounds =
            composeRule
                .onNodeWithTag(PassbookActivityCalendarTestTags.dayCellTag(LocalDate.of(2026, 3, 1)))
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Sunday header must be left of Monday header in en-US", sundayBounds.left < mondayBounds.left)
        assertTrue(
            "March 1, 2026 (Sunday) must align beneath Sunday column in en-US",
            abs(march1Bounds.center.x - sundayBounds.center.x) <= 4f,
        )
    }
}
