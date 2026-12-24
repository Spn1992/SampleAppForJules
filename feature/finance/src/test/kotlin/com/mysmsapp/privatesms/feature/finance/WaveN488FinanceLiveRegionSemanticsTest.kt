package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN488FinanceLiveRegionSemanticsTest {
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
    fun calendarMonthLabel_exposesPoliteLiveRegion() {
        val month =
            PassbookActivityCalendarMonth(
                displayedYearMonth = YearMonth.of(2026, 12),
                navigableYearMonths = listOf(YearMonth.of(2026, 11), YearMonth.of(2026, 12)),
                activePeriodDateRange = null,
                isMultiMonthScope = false,
                leadingEmptyCellCount = 1,
                days = emptyList(),
                selectedDate = null,
                selectedDateBills = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookActivityCalendarCard(
                    calendarMonth = month,
                    hideBalances = false,
                    onSelectDate = {},
                    onNavigateMonth = {},
                    onReturnToMonthScope = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookActivityCalendarTestTags.CALENDAR_MONTH_LABEL)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun analyticsEmptyStates_allExposePoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategorySpendBreakdownCard(
                        items = emptyList(),
                        hideBalances = false,
                        onSelectCategory = {},
                    )
                    PassbookTopMerchantsCard(
                        items = emptyList(),
                        hideBalances = false,
                    )
                    PassbookTagSpendBreakdownCard(
                        items = emptyList(),
                        hideBalances = false,
                    )
                    PassbookSpendTrendsCard(
                        trend = PassbookSpendTrendComparison(),
                        hideBalances = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val emptyTags =
            listOf(
                PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_EMPTY,
                PassbookAnalyticsTestTags.TOP_MERCHANTS_EMPTY,
                PassbookAnalyticsTestTags.TAG_BREAKDOWN_EMPTY,
                PassbookAnalyticsTestTags.SPEND_TRENDS_EMPTY,
            )

        emptyTags.forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }
    }
}
