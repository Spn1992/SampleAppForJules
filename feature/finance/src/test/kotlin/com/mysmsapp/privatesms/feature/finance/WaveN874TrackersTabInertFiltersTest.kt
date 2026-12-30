package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN874TrackersTabInertFiltersTest {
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

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, 12, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    private fun createSeededViewModel(): PassbookViewModel {
        val vm = PassbookViewModel()
        runBlocking {
            vm.ingestMessages(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "n874-oct-hdfc",
                            senderAddress = "HDFCBK",
                            body =
                                "Rs.850.00 debited from A/c XX1234 to VPA swiggy@axisbank on 12-Oct-26. " +
                                    "UPI Ref 628510001122. Avl Bal Rs.48,501.00.",
                            timestampEpochMillis = utcEpoch(2026, 10, 12),
                        ),
                        PassbookSmsRecord(
                            smsId = "n874-nov-hdfc",
                            senderAddress = "HDFCBK",
                            body =
                                "Rs.1,200.00 debited from A/c XX1234 to VPA zomato@axisbank on 14-Nov-26. " +
                                    "UPI Ref 631810009988. Avl Bal Rs.47,301.00.",
                            timestampEpochMillis = utcEpoch(2026, 11, 14),
                        ),
                    ),
                referenceTimeMillis = utcEpoch(2026, 11, 21),
                monthLabelOverride = "Nov 2026",
            )
        }
        val accountId =
            vm.uiState.value.summary.accounts
                .first()
                .accountId
        vm.toggleAccountFilter(accountId)
        return vm
    }

    private fun renderScreen(vm: PassbookViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val uiState by vm.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleAccountFilter = vm::toggleAccountFilter,
                    onPreviousMonthClick = vm::previousMonth,
                    onNextMonthClick = vm::nextMonth,
                    onSelectPeriodScope = vm::setPeriodScope,
                    onPreviousPeriodClick = vm::previousPeriod,
                    onNextPeriodClick = vm::nextPeriod,
                    selectedTab = uiState.selectedTab,
                    onSelectTab = vm::selectTab,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun bannerVisibility_matchesExpectedContractAcrossAllFourTabs() {
        val vm = createSeededViewModel()
        renderScreen(vm)

        // OVERVIEW: period header + account filter indicator visible, trackers caption absent
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).assertIsSelected()
        composeRule.onNodeWithTag("passbook_period_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION).assertDoesNotExist()

        // BUDGETS_AND_BILLS: period header + account filter indicator visible, trackers caption absent
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).assertIsSelected()
        composeRule.onNodeWithTag("passbook_period_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION).assertDoesNotExist()

        // ACTIVITY: period header visible, account filter indicator hidden, trackers caption absent
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag("passbook_period_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION).assertDoesNotExist()

        // TRACKERS: period header + account filter indicator hidden, trackers scope caption above net worth card
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_TAB).assertIsSelected()
        composeRule.onNodeWithTag("passbook_period_header_card").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertDoesNotExist()

        val captionNode = composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION)
        captionNode.assertIsDisplayed()
        val netWorthNode = composeRule.onNodeWithTag(PassbookNetWorthTestTags.SUMMARY_CARD)
        netWorthNode.assertIsDisplayed()

        val captionBounds = captionNode.fetchSemanticsNode().boundsInRoot
        val netWorthBounds = netWorthNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected scope caption above net_worth_summary_card (caption.bottom=${captionBounds.bottom}, card.top=${netWorthBounds.top})",
            captionBounds.bottom <= netWorthBounds.top + 1f,
        )
    }

    @Test
    fun switchingToTrackersAndBackToOverview_preservesPeriodScopeYearMonthAndAccountFilter() {
        val vm = createSeededViewModel()
        val expectedAccountId = vm.uiState.value.selectedAccountId
        assertNotNull(expectedAccountId)

        renderScreen(vm)

        composeRule.onNodeWithTag("passbook_period_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_prev_month_btn").performClick()
        composeRule.waitUntil(3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule
                .onAllNodes(
                    hasTestTag("passbook_period_header_label") and hasText("Oct 2026", substring = true),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        val expectedYearMonth = vm.uiState.value.selectedYearMonth
        val expectedPeriodScope = vm.uiState.value.periodScope
        assertEquals(YearMonth.of(2026, 10), expectedYearMonth)
        assertEquals(PassbookPeriodScope.Month, expectedPeriodScope)

        composeRule.onNodeWithTag("passbook_period_header_label").assertTextContains("Oct 2026", substring = true)
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertIsDisplayed()

        // Switch to TRACKERS
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_TAB).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_period_header_card").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION).assertIsDisplayed()

        // Filter state in ViewModel must remain untouched on TRACKERS
        assertEquals(expectedPeriodScope, vm.uiState.value.periodScope)
        assertEquals(expectedYearMonth, vm.uiState.value.selectedYearMonth)
        assertEquals(expectedAccountId, vm.uiState.value.selectedAccountId)

        // Switch back to OVERVIEW
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()

        assertEquals(expectedPeriodScope, vm.uiState.value.periodScope)
        assertEquals(expectedYearMonth, vm.uiState.value.selectedYearMonth)
        assertEquals(expectedAccountId, vm.uiState.value.selectedAccountId)
        composeRule.onNodeWithTag("passbook_period_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_period_header_label").assertTextContains("Oct 2026", substring = true)
        composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION).assertDoesNotExist()
    }

    @Test
    fun trackersTab_hidesPeriodHeaderAcrossAllPeriodScopes() {
        val vm = createSeededViewModel()
        vm.selectTab(PassbookTab.TRACKERS)
        renderScreen(vm)

        val scopes =
            listOf(
                PassbookPeriodScope.Month,
                PassbookPeriodScope.Quarter(2026, 4),
                PassbookPeriodScope.Year(2026),
            )
        scopes.forEach { scope ->
            vm.setPeriodScope(scope)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("passbook_period_header_card").assertDoesNotExist()
            composeRule.onNodeWithTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR).assertDoesNotExist()
            composeRule.onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION).assertIsDisplayed()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
    fun trackersScopeCaption_isNonInteractiveAccessibleAndFitsTwoLinesAt100And200FontScale() {
        assertCaptionSemanticsAndLayout(fontScale = 1.0f)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
    fun trackersScopeCaption_fitsTwoLinesWithoutClippingAt200FontScale() {
        assertCaptionSemanticsAndLayout(fontScale = 2.0f)
    }

    private fun assertCaptionSemanticsAndLayout(fontScale: Float) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expectedText = context.getString(R.string.passbook_trackers_scope_caption)
        val expectedCd = context.getString(R.string.passbook_trackers_scope_caption_cd)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                MySmsTheme {
                    PassbookTrackersScopeCaption(
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val captionSemantics =
            composeRule
                .onNodeWithTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION)
                .assertIsDisplayed()
                .fetchSemanticsNode()

        // Non-interactive: must not expose OnClick or interactive Role
        assertNull(
            "Scope caption must be non-interactive",
            captionSemantics.config.getOrNull(SemanticsActions.OnClick),
        )
        assertNull(
            "Scope caption must not have an interactive Role",
            captionSemantics.config.getOrNull(SemanticsProperties.Role),
        )
        assertEquals(
            listOf(expectedCd),
            captionSemantics.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val textNode = composeRule.onNodeWithText(expectedText, useUnmergedTree = true).assertIsDisplayed()
        val textSemantics = textNode.fetchSemanticsNode()
        val layoutResults = mutableListOf<TextLayoutResult>()
        val getTextLayoutAction = textSemantics.config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertNotNull("Missing GetTextLayoutResult for scope caption", getTextLayoutAction)
        getTextLayoutAction?.action?.invoke(layoutResults)
        assertTrue("Empty TextLayoutResult for scope caption", layoutResults.isNotEmpty())

        val layout = layoutResults.first()
        val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
        assertTrue(
            "Expected scope caption to fit in 1-2 lines at fontScale=$fontScale, got ${layout.lineCount}",
            layout.lineCount in 1..2,
        )
        assertFalse(
            "Scope caption overflowed or ellipsized at fontScale=$fontScale " +
                "(lines=${layout.lineCount}, hOverflow=${layout.didOverflowHeight}, ellipsized=$ellipsized)",
            layout.didOverflowHeight || ellipsized,
        )
    }
}
