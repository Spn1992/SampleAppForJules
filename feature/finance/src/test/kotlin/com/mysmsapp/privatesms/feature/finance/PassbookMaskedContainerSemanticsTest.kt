package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookMaskedContainerSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cashflowForecastIncomeToggle_usesSpokenSubtitleWithoutBulletsWhenHiddenAndPlainTextWhenVisible() {
        val forecast = sampleForecastWithIncome()
        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    forecast = forecast,
                    hideBalances = true,
                    initialMode = PassbookCashflowDisplayMode.FORECAST,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        composeRule.waitForIdle()

        val toggle = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCLUDE_INCOME_TOGGLE)
        toggle.performScrollTo().performClick()
        composeRule.waitForIdle()

        val node =
            toggle
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
                .fetchSemanticsNode()
        assertNull(
            "Merged switch node must not leak visual mask Text alongside ContentDescription",
            node.config.getOrNull(SemanticsProperties.Text),
        )
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected toggle title first in ContentDescription ($cd)", cd.startsWith("Include recurring income"))
        assertTrue("Spoken subtitle must include hidden amount label ($cd)", cd.contains("Amount hidden"))
        assertFalse("Spoken subtitle must not leak mask glyphs ($cd)", cd.contains('•'))
    }

    @Test
    fun accountCardsAndWalletStrip_clearChildMaskGlyphsWhilePreservingButtonRoleSelectionClickAndBillDue() {
        val accounts = sampleAccounts()
        val billDue = sampleBillDue()
        var clickedAccountId: String? = null
        var openedReminderId: String? = null

        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = accounts,
                    selectedAccountId = "card-1",
                    hideBalances = true,
                    onToggleAccountFilter = { clickedAccountId = it },
                    cardBillDueByAccountId = mapOf("card-1" to billDue),
                    referenceTimeMillis = 1_764_500_000_000L,
                    onOpenBillReminder = { openedReminderId = it },
                    onOpenManageAccounts = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertClearedSelectableButtonCard(tag = "account_card_bank-1", expectedSelected = false, expectHidden = true)
        assertClearedSelectableButtonCard(tag = "account_card_card-1", expectedSelected = true, expectHidden = true)
        assertClearedSelectableButtonCard(tag = "account_card_wallet-1", expectedSelected = false, expectHidden = true)

        // Child tags under clearAndSetSemantics remain queryable via useUnmergedTree = true
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardTotalLimit("card-1"), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardUtilization("card-1"), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardBillingCycle("card-1"), useUnmergedTree = true)
            .assertIsDisplayed()

        // Card click still works and CardBillDueSection remains independently focusable & clickable
        composeRule.onNodeWithTag("account_card_bank-1").performClick()
        assertEquals("bank-1", clickedAccountId)
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.cardViewBillButton("card-1")).assertIsDisplayed().performClick()
        assertEquals("rem-1", openedReminderId)
    }

    @Test
    fun accountCardsAndWalletStrip_visibleMode_exposesSingleContentDescriptionWithoutDuplicateMergedText() {
        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = sampleAccounts(),
                    selectedAccountId = "bank-1",
                    hideBalances = false,
                    onToggleAccountFilter = {},
                    referenceTimeMillis = 1_764_500_000_000L,
                    onOpenManageAccounts = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertClearedSelectableButtonCard(tag = "account_card_bank-1", expectedSelected = true, expectHidden = false)
        assertClearedSelectableButtonCard(tag = "account_card_card-1", expectedSelected = false, expectHidden = false)
        assertClearedSelectableButtonCard(tag = "account_card_wallet-1", expectedSelected = false, expectHidden = false)
    }

    @Test
    fun recurringCommitmentRow_clearsChildMaskGlyphsPreservesRoleSelectedClickAndIndependentManageButton() {
        val summary = sampleRecurringSummary()
        var clickedItem: PassbookRecurringBillItem? = null
        var managedItem: PassbookRecurringBillItem? = null

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(
                        summary = summary,
                        hideBalances = true,
                        selectedRecurringMerchantKey = "netflix",
                        onSelectRecurringBill = { clickedItem = it },
                        onManageRecurringCommitment = { managedItem = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val rowTag = PassbookAnalyticsTestTags.recurringBillRow(0)
        composeRule.onNodeWithTag(rowTag).performScrollTo().assertIsSelected()
        assertClearedSelectableButtonCard(tag = rowTag, expectedSelected = true, expectHidden = true)

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringBillPriceChangeBadge("netflix"), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag(rowTag).performClick()
        assertEquals("netflix", clickedItem?.merchantKey)
        assertNull(managedItem)

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringBillManageButton("netflix"))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals("netflix", managedItem?.merchantKey)
    }

    @Test
    fun safeToSpend30dRow_hiddenMode_clearsMaskGlyphsAndOmitsShortfallLiveRegion() {
        val shortfallSummary = sampleLiquidPositionSummary(safeToSpendPaise = -50_000L)
        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = shortfallSummary,
                    hideBalances = true,
                )
            }
        }
        composeRule.waitForIdle()

        val node = composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_ROW).fetchSemanticsNode()
        assertNull(
            "Cleared SafeToSpend30dRow must not merge child Text nodes",
            node.config.getOrNull(SemanticsProperties.Text),
        )
        assertEquals("Cleared SafeToSpend30dRow should have no merged children", 0, node.children.size)
        assertNull(
            "Hidden SafeToSpend30dRow must not expose shortfall live region",
            node.config.getOrNull(SemanticsProperties.LiveRegion),
        )
        val cdList = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected single ContentDescription on SafeToSpend30dRow: $cdList", 1, cdList.size)
        val cd = cdList.first()
        assertTrue("Expected hidden amount copy in SafeToSpend30dRow CD: $cd", cd.contains("Amount hidden"))
        assertFalse("SafeToSpend30dRow CD must not leak mask glyphs: $cd", cd.contains('•'))
        assertFalse("Hidden SafeToSpend30dRow CD must not expose shortfall status: $cd", cd.contains("Shortfall"))

        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_VALUE, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_BILLS_SUBTITLE, useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun safeToSpend30dRow_visibleNormalMode_exposesSingleContentDescriptionWithoutLiveRegion() {
        val healthySummary = sampleLiquidPositionSummary(safeToSpendPaise = 150_000L)
        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = healthySummary,
                    hideBalances = false,
                )
            }
        }
        composeRule.waitForIdle()

        val node = composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_ROW).fetchSemanticsNode()
        assertNull("Cleared SafeToSpend30dRow must not merge child Text nodes", node.config.getOrNull(SemanticsProperties.Text))
        assertEquals("Cleared SafeToSpend30dRow should have no merged children", 0, node.children.size)
        assertNull(
            "Non-shortfall SafeToSpend30dRow must not expose live region",
            node.config.getOrNull(SemanticsProperties.LiveRegion),
        )
        val cdList = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected single ContentDescription on SafeToSpend30dRow: $cdList", 1, cdList.size)
        val cd = cdList.first()
        assertFalse("Visible SafeToSpend30dRow CD must not contain mask glyphs: $cd", cd.contains('•'))
        assertFalse("Healthy SafeToSpend30dRow CD must not contain Shortfall: $cd", cd.contains("Shortfall"))
    }

    @Test
    fun safeToSpend30dRow_visibleShortfallMode_appendsShortfallTextAndSetsPoliteLiveRegion() {
        val shortfallSummary = sampleLiquidPositionSummary(safeToSpendPaise = -50_000L)
        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = shortfallSummary,
                    hideBalances = false,
                )
            }
        }
        composeRule.waitForIdle()

        val node = composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_ROW).fetchSemanticsNode()
        assertNull("Cleared SafeToSpend30dRow must not merge child Text nodes", node.config.getOrNull(SemanticsProperties.Text))
        assertEquals("Cleared SafeToSpend30dRow should have no merged children", 0, node.children.size)
        assertEquals(
            "Shortfall SafeToSpend30dRow must expose LiveRegionMode.Polite",
            LiveRegionMode.Polite,
            node.config.getOrNull(SemanticsProperties.LiveRegion),
        )
        val cdList = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected single ContentDescription on SafeToSpend30dRow: $cdList", 1, cdList.size)
        val cd = cdList.first()
        assertTrue("Shortfall SafeToSpend30dRow CD must include shortfall warning: $cd", cd.contains("Shortfall"))
        assertFalse("Shortfall SafeToSpend30dRow CD must not contain mask glyphs: $cd", cd.contains('•'))

        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_SHORTFALL_BADGE, useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun calendarDayCell_hiddenAndVisibleModes_clearChildTextAndPreserveButtonRoleSelectionAndClick() {
        val selectedDate = LocalDate.of(2026, 12, 10)
        val otherDate = LocalDate.of(2026, 12, 11)
        val calendarMonth = sampleCalendarMonth(selectedDate = selectedDate, otherDate = otherDate)
        var clickedDate: LocalDate? = null

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookActivityCalendarCard(
                        calendarMonth = calendarMonth,
                        hideBalances = true,
                        onSelectDate = { clickedDate = it },
                        onNavigateMonth = {},
                        onReturnToMonthScope = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val selectedTag = PassbookActivityCalendarTestTags.dayCellTag(selectedDate)
        val otherTag = PassbookActivityCalendarTestTags.dayCellTag(otherDate)
        assertClearedSelectableButtonCard(tag = selectedTag, expectedSelected = true, expectHidden = true)
        assertClearedSelectableButtonCard(tag = otherTag, expectedSelected = false, expectHidden = true)

        composeRule.onNodeWithTag(otherTag).performClick()
        assertEquals(otherDate, clickedDate)
    }

    @Test
    fun calendarDayCell_visibleMode_exposesSingleContentDescriptionWithoutDuplicateMergedText() {
        val selectedDate = LocalDate.of(2026, 12, 10)
        val otherDate = LocalDate.of(2026, 12, 11)
        val calendarMonth = sampleCalendarMonth(selectedDate = selectedDate, otherDate = otherDate)
        var clickedDate: LocalDate? = null

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookActivityCalendarCard(
                        calendarMonth = calendarMonth,
                        hideBalances = false,
                        onSelectDate = { clickedDate = it },
                        onNavigateMonth = {},
                        onReturnToMonthScope = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val selectedTag = PassbookActivityCalendarTestTags.dayCellTag(selectedDate)
        val selectedNode = assertClearedSelectableButtonCard(tag = selectedTag, expectedSelected = true, expectHidden = false)
        val cd =
            selectedNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected bill summary in CalendarDayCell CD: $cd", cd.contains("bill"))
        assertTrue("Expected credit summary in CalendarDayCell CD: $cd", cd.contains("credit", ignoreCase = true))

        composeRule.onNodeWithTag(selectedTag).performClick()
        assertEquals(selectedDate, clickedDate)
    }

    @Test
    fun recurringCommitmentRow_includesAllBadgesInContentDescriptionForHiddenAndVisibleModes() {
        val summary = sampleRecurringSummaryWithAllBadges()
        var managedItem: PassbookRecurringBillItem? = null

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(
                        summary = summary,
                        hideBalances = true,
                        onSelectRecurringBill = {},
                        onManageRecurringCommitment = { managedItem = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val hiddenRowTag = PassbookAnalyticsTestTags.recurringBillRow(0)
        val hiddenNode = assertClearedSelectableButtonCard(tag = hiddenRowTag, expectedSelected = false, expectHidden = true)
        val hiddenCd =
            hiddenNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected cadence badge in hidden recurring row CD: $hiddenCd", hiddenCd.contains("Monthly"))
        assertTrue("Expected Manual badge in hidden recurring row CD: $hiddenCd", hiddenCd.contains("Manual"))
        assertTrue("Expected masked price-change badge in hidden recurring row CD: $hiddenCd", hiddenCd.contains("Price up"))
        assertTrue("Expected remaining EMI badge in hidden recurring row CD: $hiddenCd", hiddenCd.contains("4 EMIs left"))
        assertFalse("Hidden recurring row CD must not leak raw delta amount: $hiddenCd", hiddenCd.contains("150"))

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringBillEmiBadge("car_loan"), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringBillManageButton("car_loan"))
            .performScrollTo()
            .performClick()
        assertEquals("car_loan", managedItem?.merchantKey)
    }

    @Test
    fun recurringCommitmentRow_visibleMode_includesDetailedPriceChangeAndCompletedEmiInContentDescription() {
        val summary = sampleRecurringSummaryWithAllBadges(remainingInstallments = 0)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(
                        summary = summary,
                        hideBalances = false,
                        onSelectRecurringBill = {},
                        onManageRecurringCommitment = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val rowTag = PassbookAnalyticsTestTags.recurringBillRow(0)
        val node = assertClearedSelectableButtonCard(tag = rowTag, expectedSelected = false, expectHidden = false)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected cadence badge in visible recurring row CD: $cd", cd.contains("Monthly"))
        assertTrue("Expected Manual badge in visible recurring row CD: $cd", cd.contains("Manual"))
        assertTrue("Expected percentage price-change badge in visible recurring row CD: $cd", cd.contains("+30%"))
        assertTrue("Expected completed EMI badge in visible recurring row CD: $cd", cd.contains("Paid off"))
    }

    @Test
    fun passbookTabSegment_withAndWithoutBadgeCount_exposesTabRoleSelectionAndSingleAnnouncement() {
        var selectedTab: PassbookTab? = null
        composeRule.setContent {
            MySmsTheme {
                PassbookTabBar(
                    selectedTab = PassbookTab.OVERVIEW,
                    activeFilterCount = 2,
                    onSelectTab = { selectedTab = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Activity tab has badgeCount = 2 -> cleared semantics with single ContentDescription
        val activityNode =
            composeRule
                .onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
                .fetchSemanticsNode()
        assertNotNull("Expected OnClick action on Activity tab", activityNode.config.getOrNull(SemanticsActions.OnClick))
        assertNull(
            "Cleared Activity tab with badge must not merge duplicate child Text",
            activityNode.config.getOrNull(SemanticsProperties.Text),
        )
        assertEquals("Cleared Activity tab should have no merged children", 0, activityNode.children.size)
        val activityCdList = activityNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected single ContentDescription on Activity tab: $activityCdList", 1, activityCdList.size)
        assertTrue("Expected tab label in Activity tab CD: ${activityCdList.first()}", activityCdList.first().contains("Activity"))
        assertTrue("Expected filter count in Activity tab CD: ${activityCdList.first()}", activityCdList.first().contains("2"))
        composeRule
            .onNodeWithTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE, useUnmergedTree = true)
            .assertIsDisplayed()

        // Overview tab has no badge -> normal merged text with Role.Tab and Selected = true
        val overviewNode =
            composeRule
                .onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
                .fetchSemanticsNode()
        assertNotNull("Expected OnClick action on Overview tab", overviewNode.config.getOrNull(SemanticsActions.OnClick))
        val overviewText =
            overviewNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected Overview label text on tab without badge: $overviewText", overviewText.contains("Overview"))

        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        assertEquals(PassbookTab.ACTIVITY, selectedTab)
    }

    @Test
    fun calendarBillStripRow_wrapsLongTitleWithoutTruncationAt200PercentFontScale() {
        val longTitle = "Municipal Electricity & Piped Natural Gas AutoPay Monthly Utility Statement"
        val bill =
            PassbookCalendarBillItem(
                id = "bill-long",
                source = PassbookCalendarBillSource.UPCOMING_MANDATE,
                dueDate = LocalDate.of(2026, 12, 10),
                title = longTitle,
                amountPaise = 245_000L,
                accountLast4 = "1234",
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        PassbookCalendarSelectedDayBillsStrip(
                            selectedDate = LocalDate.of(2026, 12, 10),
                            bills = listOf(bill),
                            hideBalances = false,
                            onClearDate = {},
                            onBillClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val titleNode = composeRule.onNodeWithText(longTitle, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        val action = titleNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertNotNull("Expected GetTextLayoutResult on bill title", action)
        assertTrue(action?.action?.invoke(layouts) == true)
        val layout = layouts.first()
        assertTrue(
            "Expected long bill title to wrap across multiple lines at 200% font scale (lines=${layout.lineCount})",
            layout.lineCount > 1,
        )
        assertFalse("Bill title must not overflow visually at 200% font scale", layout.hasVisualOverflow)
        val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
        assertFalse("Bill title must not ellipsize at 200% font scale", ellipsized)
    }

    @Test
    fun passbookTabSegment_wrapsLabelWithoutClippingAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(160.dp)) {
                        PassbookTabBar(
                            selectedTab = PassbookTab.OVERVIEW,
                            activeFilterCount = 0,
                            onSelectTab = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        listOf("Overview", "Activity", "Budgets", "Trackers").forEach { tabLabel ->
            val labelNode = composeRule.onNodeWithText(tabLabel, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            val action = labelNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)
            assertNotNull("Expected GetTextLayoutResult on PassbookTabSegment label $tabLabel", action)
            assertTrue(action?.action?.invoke(layouts) == true)
            val layout = layouts.first()
            assertFalse(
                "Tab label '$tabLabel' must not clip or overflow at 200% font scale (lines=${layout.lineCount})",
                layout.hasVisualOverflow,
            )
            val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
            assertFalse("Tab label '$tabLabel' must not ellipsize at 200% font scale", ellipsized)
        }
    }

    @Test
    fun overallBudgetProgressContent_hiddenMode_clearsChildMaskGlyphsAndDuplicateProgressDescription() {
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetHeroStrip(
                    overallProgress = sampleOverallBudgetProgress(),
                    hasAnyBudget = true,
                    monthLabel = "Nov 2026",
                    hideBalances = true,
                    onOpenBudgetEditor = {},
                )
            }
        }
        composeRule.waitForIdle()

        val node = assertClearedSummaryContainer(tag = PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS, expectHidden = true)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected Monthly budget in hidden overall progress CD: $cd", cd.contains("Monthly budget"))
        composeRule.onNodeWithText("Utilization hidden", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun overallBudgetProgressContent_visibleMode_exposesSingleContentDescriptionWithoutMergedChildText() {
        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = sampleOverallBudgetProgress(),
                    hasAnyBudget = true,
                    monthLabel = "Nov 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                )
            }
        }
        composeRule.waitForIdle()

        val node = assertClearedSummaryContainer(tag = PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS, expectHidden = false)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected percentage in visible overall progress CD: $cd", cd.contains("80 percent used"))
        composeRule.onNodeWithText("80%", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun budgetProgressCardClickableRow_hiddenMode_clearsMaskGlyphsAndPreservesButtonRoleAndClick() {
        var editedCategory: PassbookExpenseCategory? = null
        composeRule.setContent {
            MySmsTheme {
                PassbookCategoryBudgetsCard(
                    categoryProgresses = listOf(sampleCategoryBudgetProgress()),
                    hideBalances = true,
                    onEditCategoryBudget = { editedCategory = it },
                )
            }
        }
        composeRule.waitForIdle()

        val rowTag = PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)
        val node = assertClearedClickableButtonRow(tag = rowTag, expectHidden = true)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected category label in hidden budget row CD: $cd", cd.contains("Food & Dining"))
        composeRule.onNodeWithText("Utilization hidden", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag(rowTag).performClick()
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, editedCategory)
    }

    @Test
    fun budgetProgressCardClickableRow_visibleMode_exposesSingleDescriptionAndPreservesButtonRoleAndClick() {
        var editedCategory: PassbookExpenseCategory? = null
        composeRule.setContent {
            MySmsTheme {
                PassbookCategoryBudgetsCard(
                    categoryProgresses = listOf(sampleCategoryBudgetProgress()),
                    hideBalances = false,
                    onEditCategoryBudget = { editedCategory = it },
                )
            }
        }
        composeRule.waitForIdle()

        val rowTag = PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)
        val node = assertClearedClickableButtonRow(tag = rowTag, expectHidden = false)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected category label in visible budget row CD: $cd", cd.contains("Food & Dining"))
        assertTrue("Expected percentage in visible budget row CD: $cd", cd.contains("75 percent used"))
        composeRule.onNodeWithText("75%", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag(rowTag).performClick()
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, editedCategory)
    }

    @Test
    fun netWorthTrendMonthRow_hiddenMode_clearsMaskGlyphsAndExposesSingleContentDescription() {
        composeRule.setContent {
            MySmsTheme {
                PassbookNetWorthTrendCard(
                    trend = sampleNetWorthTrendSummary(),
                    hideBalances = true,
                )
            }
        }
        composeRule.waitForIdle()

        val rowTag = PassbookNetWorthTestTags.trendMonthRow("2026-12")
        val node = assertClearedSummaryContainer(tag = rowTag, expectHidden = true)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected month label in hidden net worth trend CD: $cd", cd.contains("Dec 2026"))
        composeRule.onNodeWithText("Dec 2026", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun netWorthTrendMonthRow_visibleMode_exposesSingleContentDescriptionWithoutDuplicateProgressText() {
        composeRule.setContent {
            MySmsTheme {
                PassbookNetWorthTrendCard(
                    trend = sampleNetWorthTrendSummary(),
                    hideBalances = false,
                )
            }
        }
        composeRule.waitForIdle()

        val rowTag = PassbookNetWorthTestTags.trendMonthRow("2026-12")
        val node = assertClearedSummaryContainer(tag = rowTag, expectHidden = false)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected month label in visible net worth trend CD: $cd", cd.contains("Dec 2026"))
        composeRule.onNodeWithText("Dec 2026", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun cashflowSummaryRow_hiddenMode_clearsMaskGlyphsAndExposesSingleContentDescription() {
        composeRule.setContent {
            MySmsTheme {
                CashflowSummaryRow(
                    totalIncomePaise = 500_000L,
                    totalSpendPaise = 200_000L,
                    netCashflowPaise = 300_000L,
                    hideBalances = true,
                )
            }
        }
        composeRule.waitForIdle()

        assertClearedSummaryContainer(tag = "passbook_cashflow_summary_row", expectHidden = true)
        composeRule.onNodeWithTag("passbook_cashflow_income_value", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_cashflow_spend_value", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_cashflow_net_value", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun cashflowSummaryRow_visibleMode_exposesSingleContentDescriptionWithoutMergedChildText() {
        composeRule.setContent {
            MySmsTheme {
                CashflowSummaryRow(
                    totalIncomePaise = 500_000L,
                    totalSpendPaise = 200_000L,
                    netCashflowPaise = 300_000L,
                    hideBalances = false,
                )
            }
        }
        composeRule.waitForIdle()

        val node = assertClearedSummaryContainer(tag = "passbook_cashflow_summary_row", expectHidden = false)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertTrue("Expected Income in visible cashflow CD: $cd", cd.contains("Income"))
        composeRule.onNodeWithTag("passbook_cashflow_income_value", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_cashflow_spend_value", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_cashflow_net_value", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun trackersScopeCaption_exposesSingleContentDescriptionWithoutDuplicateMergedText() {
        composeRule.setContent {
            MySmsTheme {
                PassbookTrackersScopeCaption()
            }
        }
        composeRule.waitForIdle()

        val node = assertClearedSummaryContainer(tag = PassbookTabTestTags.TRACKERS_SCOPE_CAPTION, expectHidden = false)
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .first()
        assertEquals("Trackers show current and all-time balances across all accounts", cd)
        composeRule
            .onNodeWithText("All accounts · Current & all-time balances", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    private fun assertClearedSummaryContainer(
        tag: String,
        expectHidden: Boolean,
    ): SemanticsNode {
        val node = composeRule.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
        assertNull(
            "Cleared container $tag must not duplicate visual Text alongside ContentDescription",
            node.config.getOrNull(SemanticsProperties.Text),
        )
        val cdList = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected single ContentDescription on $tag: $cdList", 1, cdList.size)
        val cd = cdList.first()
        assertFalse("ContentDescription on $tag must not leak mask glyphs: $cd", cd.contains('•'))
        if (expectHidden) {
            assertTrue("Expected hidden amount copy in $tag CD: $cd", cd.contains("Amount hidden"))
        }
        assertEquals("Cleared container $tag should have no merged children", 0, node.children.size)
        return node
    }

    private fun assertClearedClickableButtonRow(
        tag: String,
        expectHidden: Boolean,
    ): SemanticsNode {
        val node =
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()
        assertNotNull("Expected OnClick semantics action on $tag", node.config.getOrNull(SemanticsActions.OnClick))
        assertNull(
            "Cleared clickable row $tag must not duplicate visual Text alongside ContentDescription",
            node.config.getOrNull(SemanticsProperties.Text),
        )
        val cdList = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected single ContentDescription on $tag: $cdList", 1, cdList.size)
        val cd = cdList.first()
        assertFalse("ContentDescription on $tag must not leak mask glyphs: $cd", cd.contains('•'))
        if (expectHidden) {
            assertTrue("Expected hidden amount copy in $tag CD: $cd", cd.contains("Amount hidden"))
        }
        assertEquals("Cleared clickable row $tag should have no merged children", 0, node.children.size)
        return node
    }

    private fun assertClearedSelectableButtonCard(
        tag: String,
        expectedSelected: Boolean,
        expectHidden: Boolean,
    ): SemanticsNode {
        val node =
            composeRule
                .onNodeWithTag(tag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, expectedSelected))
                .fetchSemanticsNode()
        assertNotNull("Expected OnClick semantics action on $tag", node.config.getOrNull(SemanticsActions.OnClick))
        assertNull(
            "Merged node $tag must not duplicate visual Text alongside ContentDescription",
            node.config.getOrNull(SemanticsProperties.Text),
        )
        val cdList = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected single ContentDescription on $tag: $cdList", 1, cdList.size)
        val cd = cdList.first()
        assertFalse("ContentDescription on $tag must not leak mask glyphs: $cd", cd.contains('•'))
        if (expectHidden) {
            assertTrue("Expected hidden amount copy in $tag CD: $cd", cd.contains("Amount hidden"))
        }
        assertEquals("Cleared container $tag should have no merged children", 0, node.children.size)
        return node
    }
}

private fun sampleForecastWithIncome(): PassbookForwardCashflowSummary {
    val monthPoint =
        PassbookForecastMonthPoint(
            yearMonth = YearMonth.of(2026, 12),
            monthLabel = "Dec 2026",
            projectedBillsPaise = 500_000L,
            projectedIncomePaise = 3_000_000L,
            netCashflowPaise = 2_500_000L,
            endingLiquidBalancePaise = 4_500_000L,
            billCount = 1,
        )
    val horizon =
        PassbookHorizonForecast(
            horizon = PassbookForecastHorizon.DAYS_30,
            includeRecurringIncome = true,
            startingLiquidBalancePaise = 2_000_000L,
            totalProjectedBillsPaise = 500_000L,
            totalProjectedIncomePaise = 3_000_000L,
            netCashflowPaise = 2_500_000L,
            endingLiquidBalancePaise = 4_500_000L,
            billCount = 1,
            monthlyPoints = listOf(monthPoint),
        )
    return PassbookForwardCashflowSummary(
        startingLiquidBalancePaise = 2_000_000L,
        inferredMonthlyIncomePaise = 3_000_000L,
        billsOnlyByHorizon =
            PassbookForecastHorizon.entries.associateWith {
                horizon.copy(
                    horizon = it,
                    includeRecurringIncome = false,
                )
            },
        withIncomeByHorizon = PassbookForecastHorizon.entries.associateWith { horizon.copy(horizon = it) },
    )
}

private fun sampleAccounts(): List<FinancialAccountRef> =
    listOf(
        FinancialAccountRef(
            accountId = "bank-1",
            institution = "HDFC Bank",
            displayName = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 250_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_764_500_000_000L,
            lastSmsId = "SMS-B1",
        ),
        FinancialAccountRef(
            accountId = "card-1",
            institution = "ICICI Bank",
            displayName = "ICICI Bank",
            accountKind = AccountKind.CREDIT_CARD,
            last4 = "9876",
            reportedBalancePaise = null,
            availableCreditLimitPaise = 12_000_000L,
            totalCreditLimitPaise = 15_000_000L,
            billingCycleDay = 15,
            cycleTotalSpendPaise = 3_000_000L,
            lastSmsTimestampMillis = 1_764_500_000_000L,
            lastSmsId = "SMS-C1",
        ),
        FinancialAccountRef(
            accountId = "wallet-1",
            institution = "Amazon Pay",
            displayName = "Amazon Pay",
            accountKind = AccountKind.WALLET,
            last4 = "0000",
            reportedBalancePaise = 75_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_764_500_000_000L,
            lastSmsId = "SMS-W1",
        ),
    )

private fun sampleBillDue(): CardBillDueSummary =
    CardBillDueSummary(
        accountId = "card-1",
        reminderId = "rem-1",
        totalDuePaise = 200_000L,
        minimumDuePaise = 10_000L,
        dueEpochMillis = 1_764_800_000_000L,
        providerName = "ICICI Bank",
        maskedLast4 = "9876",
    )

private fun sampleRecurringSummary(): PassbookRecurringBillsSummary {
    val item =
        PassbookRecurringBillItem(
            merchantKey = "netflix",
            merchantDisplayName = "Netflix",
            amountPaise = 64_900L,
            category = PassbookExpenseCategory.SUBSCRIPTIONS,
            status = PassbookRecurringBillStatus.UPCOMING,
            dateEpochMillis =
                LocalDate
                    .of(2026, 12, 10)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli(),
            accountLast4 = "1234",
            commitmentKind = PassbookCommitmentKind.SUBSCRIPTION,
            cadence = PassbookRecurringCadence.MONTHLY,
            monthlyEquivalentPaise = 64_900L,
            annualizedPaise = 778_800L,
            priceChange =
                PassbookRecurringPriceChange(
                    previousAmountPaise = 49_900L,
                    latestAmountPaise = 64_900L,
                    deltaPaise = 15_000L,
                    deltaPercent = 30,
                ),
        )
    return PassbookRecurringBillsSummary(
        items = listOf(item),
        totalMonthlyPaise = 64_900L,
        totalAnnualizedPaise = 778_800L,
        upcomingCount = 1,
        paidCount = 0,
        activeCount = 1,
        groupedSections =
            listOf(
                PassbookRecurringCommitmentGroup(
                    kind = PassbookCommitmentKind.SUBSCRIPTION,
                    items = listOf(item),
                    activeMonthlyPaise = 64_900L,
                    activeAnnualizedPaise = 778_800L,
                ),
            ),
    )
}

private fun sampleRecurringSummaryWithAllBadges(remainingInstallments: Int = 4): PassbookRecurringBillsSummary {
    val item =
        PassbookRecurringBillItem(
            merchantKey = "car_loan",
            merchantDisplayName = "HDFC Auto Loan",
            amountPaise = 1_500_000L,
            category = PassbookExpenseCategory.SUBSCRIPTIONS,
            status = PassbookRecurringBillStatus.UPCOMING,
            dateEpochMillis =
                LocalDate
                    .of(2026, 12, 10)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli(),
            accountLast4 = "1234",
            commitmentKind = PassbookCommitmentKind.EMI,
            cadence = PassbookRecurringCadence.MONTHLY,
            monthlyEquivalentPaise = 1_500_000L,
            annualizedPaise = 18_000_000L,
            manualTemplateId = "manual-car-loan",
            remainingInstallments = remainingInstallments,
            priceChange =
                PassbookRecurringPriceChange(
                    previousAmountPaise = 1_150_000L,
                    latestAmountPaise = 1_500_000L,
                    deltaPaise = 350_000L,
                    deltaPercent = 30,
                ),
        )
    return PassbookRecurringBillsSummary(
        items = listOf(item),
        totalMonthlyPaise = 1_500_000L,
        totalAnnualizedPaise = 18_000_000L,
        upcomingCount = 1,
        paidCount = 0,
        activeCount = 1,
        groupedSections =
            listOf(
                PassbookRecurringCommitmentGroup(
                    kind = PassbookCommitmentKind.EMI,
                    items = listOf(item),
                    activeMonthlyPaise = 1_500_000L,
                    activeAnnualizedPaise = 18_000_000L,
                ),
            ),
    )
}

private fun sampleLiquidPositionSummary(safeToSpendPaise: Long): PassbookLiquidPositionSummary =
    PassbookLiquidPositionSummary(
        totalLiquidBalancePaise = 200_000L,
        totalCardDuesPaise = 50_000L,
        netLiquidPositionPaise = 150_000L,
        reportingLiquidAccountCount = 1,
        totalLiquidAccountCount = 1,
        reportingCardDueCount = 1,
        oldestBalanceSmsTimestampMillis = 1_764_500_000_000L,
        upcoming30dObligationsPaise = if (safeToSpendPaise < 0L) 250_000L else 50_000L,
        upcoming30dObligationCount = 1,
        overdueBillsPaise = 0L,
        overdueBillCount = 0,
        safeToSpend30dPaise = safeToSpendPaise,
    )

private fun sampleCalendarMonth(
    selectedDate: LocalDate,
    otherDate: LocalDate,
): PassbookActivityCalendarMonth {
    val month = YearMonth.of(2026, 12)
    val bill =
        PassbookCalendarBillItem(
            id = "bill-1",
            source = PassbookCalendarBillSource.UPCOMING_MANDATE,
            dueDate = selectedDate,
            title = "Netflix",
            amountPaise = 64_900L,
            accountLast4 = "1234",
        )
    val days =
        listOf(
            PassbookCalendarDayAggregate(
                date = selectedDate,
                isInActivePeriod = true,
                isToday = false,
                isSelected = true,
                netSpendPaise = 125_000L,
                displaySpendMinorUnits = 125_000L,
                hasCredit = true,
                transactionCount = 2,
                bills = listOf(bill),
            ),
            PassbookCalendarDayAggregate(
                date = otherDate,
                isInActivePeriod = true,
                isToday = false,
                isSelected = false,
                netSpendPaise = 50_000L,
                displaySpendMinorUnits = 50_000L,
                hasCredit = false,
                transactionCount = 1,
                bills = emptyList(),
            ),
        )
    return PassbookActivityCalendarMonth(
        displayedYearMonth = month,
        navigableYearMonths = listOf(month),
        activePeriodDateRange = month.atDay(1) to month.atEndOfMonth(),
        isMultiMonthScope = false,
        leadingEmptyCellCount = 0,
        days = days,
        selectedDate = selectedDate,
        selectedDateBills = listOf(bill),
    )
}

private fun sampleOverallBudgetProgress(): PassbookBudgetProgress =
    PassbookBudgetProgress(
        scopeKey = "OVERALL",
        yearMonth = "2026-11",
        isMonthOverride = false,
        category = null,
        limitPaise = 100_000L,
        spentPaise = 80_000L,
        remainingPaise = 20_000L,
        overspentPaise = 0L,
        utilizationRatio = 0.8f,
        utilizationPercent = 80,
        alertLevel = BudgetAlertLevel.WARNING_80,
        isAlertDismissed = false,
    )

private fun sampleCategoryBudgetProgress(): PassbookBudgetProgress =
    PassbookBudgetProgress(
        scopeKey = PassbookExpenseCategory.FOOD_AND_DINING.name,
        yearMonth = "2026-11",
        isMonthOverride = false,
        category = PassbookExpenseCategory.FOOD_AND_DINING,
        limitPaise = 40_000L,
        spentPaise = 30_000L,
        remainingPaise = 10_000L,
        overspentPaise = 0L,
        utilizationRatio = 0.75f,
        utilizationPercent = 75,
        alertLevel = BudgetAlertLevel.NORMAL,
        isAlertDismissed = false,
    )

private fun sampleNetWorthTrendSummary(): PassbookNetWorthTrendSummary =
    PassbookNetWorthTrendSummary(
        points =
            listOf(
                PassbookNetWorthTrendPoint(
                    monthKey = "2026-12",
                    monthLabel = "Dec 2026",
                    netWorthPaise = 500_000L,
                    totalAssetsPaise = 650_000L,
                    totalLiabilitiesPaise = 150_000L,
                    deltaFromPreviousPaise = 50_000L,
                    isCurrentMonth = true,
                ),
            ),
        maxAbsNetWorthPaise = 500_000L,
        latestDeltaPaise = 50_000L,
    )
