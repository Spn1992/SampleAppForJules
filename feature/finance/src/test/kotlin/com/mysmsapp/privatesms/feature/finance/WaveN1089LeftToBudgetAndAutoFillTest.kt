package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.YearMonth
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1089LeftToBudgetAndAutoFillTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun calculator_computeMonthlyIncome_filtersCreditsUsingCountsTowardMonthlyIncome() {
        val salaryCredit =
            sampleTransaction(
                id = "inc_salary",
                merchant = "ACME CORP SALARY",
                amountPaise = 5_000_000L, // ₹50,000
                direction = TransactionDirection.CREDIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
            )
        val refundCredit =
            sampleTransaction(
                id = "inc_refund",
                merchant = "Amazon Refund",
                amountPaise = 200_000L, // ₹2,000 — must be excluded by countsTowardMonthlyIncome
                direction = TransactionDirection.CREDIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
            )
        val debitExpense =
            sampleTransaction(
                id = "exp_food",
                merchant = "Swiggy",
                amountPaise = 150_000L,
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
            )
        val transfer =
            sampleTransaction(
                id = "xfer_1",
                merchant = "Self Transfer",
                amountPaise = 1_000_000L,
                direction = TransactionDirection.CREDIT,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
            )

        val incomePaise =
            PassbookBudgetCalculator.computeMonthlyIncomePaise(
                listOf(salaryCredit, refundCredit, debitExpense, transfer),
            )
        assertEquals(5_000_000L, incomePaise)
    }

    @Test
    fun calculator_allocationMath_handlesPositiveOverAllocatedZeroIncomeAndEmptyBudgets() {
        val incomePaise = 5_000_000L // ₹50,000
        val foodBudget = categoryBudget(PassbookExpenseCategory.FOOD_AND_DINING, 2_000_000L)
        val rentBudget = categoryBudget(PassbookExpenseCategory.BILLS_AND_UTILITIES, 1_500_000L)
        val positiveLeft =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-12",
                netSpendPaise = 150_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = listOf(foodBudget, rentBudget),
                monthlyIncomePaise = incomePaise,
            )
        assertEquals(5_000_000L, positiveLeft.monthlyIncomePaise)
        assertEquals(3_500_000L, positiveLeft.totalCategoryBudgetedPaise)
        assertEquals(1_500_000L, positiveLeft.leftToBudgetPaise)
        assertFalse(positiveLeft.isOverAllocated)

        val shoppingBudget = categoryBudget(PassbookExpenseCategory.SHOPPING, 2_500_000L)
        val overAllocated =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-12",
                netSpendPaise = 150_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = listOf(foodBudget, rentBudget, shoppingBudget),
                monthlyIncomePaise = incomePaise,
            )
        assertEquals(-1_000_000L, overAllocated.leftToBudgetPaise)
        assertTrue(overAllocated.isOverAllocated)

        val zeroIncome =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-12",
                netSpendPaise = 150_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = listOf(foodBudget, rentBudget),
                monthlyIncomePaise = 0L,
            )
        assertEquals(0L, zeroIncome.leftToBudgetPaise)
        assertFalse(zeroIncome.isOverAllocated)

        val emptyBudgetsWithIncome =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-12",
                netSpendPaise = 0L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = emptyList(),
                monthlyIncomePaise = incomePaise,
            )
        assertEquals(5_000_000L, emptyBudgetsWithIncome.leftToBudgetPaise)
        assertFalse(emptyBudgetsWithIncome.isOverAllocated)
    }

    private fun categoryBudget(
        category: PassbookExpenseCategory,
        limitPaise: Long,
    ): PassbookBudgetConfig =
        PassbookBudgetConfig(
            scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(category.name),
            yearMonth = "",
            limitPaise = limitPaise,
        )

    @Test
    fun rolloverHistoryResolver_resolveAutoFillSuggestions_computesPriorMonthAndThreeMonthAverageAcrossScopes() {
        val snapshots = sampleThreeMonthSnapshots()
        val loadedMonths = setOf(YearMonth.of(2026, 9), YearMonth.of(2026, 10), YearMonth.of(2026, 11))

        val overall =
            BudgetRolloverHistoryResolver.resolveAutoFillSuggestions(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                activeYearMonth = "2026-12",
                historicalSpendByYearMonth = snapshots,
                loadedLookbackMonths = loadedMonths,
            )
        assertEquals(1_200_000L, overall.lastMonthSpendPaise)
        assertEquals(1_200_000L, overall.threeMonthAverageSpendPaise)
        assertEquals(3, overall.threeMonthSampleCount)

        val food =
            BudgetRolloverHistoryResolver.resolveAutoFillSuggestions(
                scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                activeYearMonth = "2026-12",
                historicalSpendByYearMonth = snapshots,
                loadedLookbackMonths = loadedMonths,
            )
        assertEquals(450_000L, food.lastMonthSpendPaise)
        assertEquals(600_000L, food.threeMonthAverageSpendPaise)
        assertEquals(3, food.threeMonthSampleCount)

        val swiggy =
            BudgetRolloverHistoryResolver.resolveAutoFillSuggestions(
                scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy"),
                activeYearMonth = "2026-12",
                historicalSpendByYearMonth = snapshots,
                loadedLookbackMonths = loadedMonths,
            )
        assertEquals(300_000L, swiggy.lastMonthSpendPaise)
        assertEquals(300_000L, swiggy.threeMonthAverageSpendPaise)

        val travel =
            BudgetRolloverHistoryResolver.resolveAutoFillSuggestions(
                scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.TRAVEL.name),
                activeYearMonth = "2026-12",
                historicalSpendByYearMonth = snapshots,
                loadedLookbackMonths = loadedMonths,
            )
        assertFalse(travel.hasAnySuggestion)
        assertNull(travel.lastMonthSpendPaise)
        assertNull(travel.threeMonthAverageSpendPaise)
    }

    @Test
    fun calculator_computeAlertLevel_respectsCustomWarningThresholdPercent() {
        assertEquals(
            BudgetAlertLevel.WARNING_80,
            PassbookBudgetCalculator.computeAlertLevel(
                spentPaise = 720_000L,
                limitPaise = 1_000_000L,
                warningThresholdPercent = 70,
            ),
        )
        assertEquals(
            BudgetAlertLevel.NORMAL,
            PassbookBudgetCalculator.computeAlertLevel(
                spentPaise = 720_000L,
                limitPaise = 1_000_000L,
                warningThresholdPercent = 80,
            ),
        )
    }

    @Test
    fun customWarningThreshold_persistsInEncryptedAppMetadataAndEvaluatesAlertBanners() =
        runBlocking {
            val foodScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name)
            val store1 =
                RoomPassbookBudgetStore(
                    dao = database.passbookMonthlyBudgetDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    appMetadataDao = database.appMetadataDao(),
                )
            store1.setBudget(scopeKey = foodScope, yearMonth = "", limitPaise = 1_000_000L)
            store1.setWarningThresholdPercent(scopeKey = foodScope, thresholdPercent = 70)
            store1.awaitPendingWrites()

            val store2 =
                RoomPassbookBudgetStore(
                    dao = database.passbookMonthlyBudgetDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    appMetadataDao = database.appMetadataDao(),
                )
            store2.awaitPendingWrites()
            assertEquals(70, store2.warningThresholdsByScope.value[foodScope])

            val foodTxn =
                sampleTransaction(
                    id = "txn_swiggy_7200",
                    merchant = "Swiggy",
                    amountPaise = 720_000L,
                    direction = TransactionDirection.DEBIT,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                )
            val evaluated =
                PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                    yearMonth = YearMonth.of(2026, 12),
                    monthTransactions = listOf(foodTxn),
                    daos =
                        PassbookBudgetEvaluationDaos(
                            budgetDao = database.passbookMonthlyBudgetDao(),
                            categoryOverrideDao = database.passbookCategoryOverrideDao(),
                            appMetadataDao = database.appMetadataDao(),
                        ),
                    zoneId = ZoneOffset.UTC,
                )
            assertEquals(1, evaluated.activeAlerts.size)
            assertEquals(BudgetAlertLevel.WARNING_80, evaluated.activeAlerts.single().alertLevel)
            assertEquals(70, evaluated.activeAlerts.single().warningThresholdPercent)
        }

    @Test
    fun summaryCard_displaysLeftToBudget_zeroIncomeNeutral_overAllocatedBadge_andMasksBalances() {
        var hideBalances = false
        var monthlyIncome = 5_000_000L
        var totalBudgeted = 3_500_000L
        var leftToBudget = 1_500_000L
        var isOverAllocated = false

        // 1. Positive income with unallocated funds
        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = null,
                    hasAnyBudget = true,
                    monthLabel = "Dec 2026",
                    hideBalances = hideBalances,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                    monthlyIncomePaise = monthlyIncome,
                    totalCategoryBudgetedPaise = totalBudgeted,
                    leftToBudgetPaise = leftToBudget,
                    isOverAllocated = isOverAllocated,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_NO_INCOME).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_OVER_ALLOCATED_BADGE).assertDoesNotExist()
    }

    @Test
    fun summaryCard_zeroIncome_showsNeutralStateWithoutOverAllocationWarning() {
        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = null,
                    hasAnyBudget = true,
                    monthLabel = "Dec 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                    monthlyIncomePaise = 0L,
                    totalCategoryBudgetedPaise = 2_000_000L,
                    leftToBudgetPaise = 0L,
                    isOverAllocated = false,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_NO_INCOME)
            .assertIsDisplayed()
            .assertContentDescriptionContains("No income recorded yet", substring = true)
        composeRule
            .onNodeWithText("No income recorded yet", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_OVER_ALLOCATED_BADGE).assertDoesNotExist()
    }

    @Test
    fun summaryCard_overAllocated_displaysWarningBadgeWithPoliteLiveRegion_andMasksWhenHidden() {
        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = null,
                    hasAnyBudget = true,
                    monthLabel = "Dec 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                    monthlyIncomePaise = 5_000_000L,
                    totalCategoryBudgetedPaise = 6_000_000L,
                    leftToBudgetPaise = -1_000_000L,
                    isOverAllocated = true,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_STRIP).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_OVER_ALLOCATED_BADGE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val badgeNode =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_OVER_ALLOCATED_BADGE)
                .fetchSemanticsNode()
        val badgeCd =
            badgeNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected spoken warning description, got: $badgeCd", badgeCd.contains("exceed monthly income"))
    }

    @Test
    fun summaryCard_hideBalances_masksAllLeftToBudgetAmounts() {
        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = null,
                    hasAnyBudget = true,
                    monthLabel = "Dec 2026",
                    hideBalances = true,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                    monthlyIncomePaise = 5_000_000L,
                    totalCategoryBudgetedPaise = 6_000_000L,
                    leftToBudgetPaise = -1_000_000L,
                    isOverAllocated = true,
                )
            }
        }
        composeRule.waitForIdle()
        val badgeNode =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.LEFT_TO_BUDGET_OVER_ALLOCATED_BADGE)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val badgeCd =
            badgeNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertFalse("Masked badge must not leak digits: $badgeCd", badgeCd.contains("10,000") || badgeCd.contains("50,000"))
        assertTrue("Masked badge must announce hidden amount: $badgeCd", badgeCd.contains("amount hidden", ignoreCase = true))
    }

    @Test
    fun editorDialog_autoFillChipsPopulateFormattedInput_andSaveCustomWarningThreshold() {
        val foodScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name)
        var savedPaise: Long? = null
        var savedThresholdScope: String? = null
        var savedThresholdPercent: Int? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = PassbookExpenseCategory.FOOD_AND_DINING,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, paise, _ -> savedPaise = paise },
                    onClear = { _, _ -> },
                    historicalSpendByYearMonth = sampleThreeMonthSnapshots(),
                    onSetWarningThreshold = { scope, threshold ->
                        savedThresholdScope = scope
                        savedThresholdPercent = threshold
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_ROW).assertIsDisplayed()
        composeRule
            .onNodeWithText("Quick fill from history")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        val lastMonthCd = nodeContentDescription(PassbookBudgetTestTags.BUDGET_AUTOFILL_LAST_MONTH_CHIP)
        assertTrue("Last Month chip must start with visible label: $lastMonthCd", lastMonthCd.startsWith("Last Month"))
        assertTrue("Last Month chip must include amount: $lastMonthCd", lastMonthCd.contains("4,500"))
        val threeMonthCd = nodeContentDescription(PassbookBudgetTestTags.BUDGET_AUTOFILL_THREE_MONTH_AVG_CHIP)
        assertTrue("3-Month Avg chip must start with visible label: $threeMonthCd", threeMonthCd.startsWith("3-Month Avg"))
        assertTrue("3-Month Avg chip must include amount: $threeMonthCd", threeMonthCd.contains("6,000"))

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_LAST_MONTH_CHIP).performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("4500")
        assertAutoFillPoliteStatus(expectedSubstring = "4,500")

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_THREE_MONTH_AVG_CHIP).performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("6000")
        assertAutoFillPoliteStatus(expectedSubstring = "6,000")

        composeRule.onNodeWithTag(PassbookBudgetTestTags.warningThresholdChip(80)).performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.warningThresholdChip(70)).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.warningThresholdChip(70)).assertIsSelected()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(600_000L, savedPaise)
        assertEquals(foodScope, savedThresholdScope)
        assertEquals(70, savedThresholdPercent)
    }

    @Test
    fun editorDialog_hideBalances_masksAutoFillChipAmounts() {
        var savedPaise: Long? = null
        composeRule.setBudgetEditorContent(
            existingBudgets = emptyList(),
            snapshots = sampleThreeMonthSnapshots(),
            onSavePaise = { savedPaise = it },
        )

        composeRule
            .onNodeWithText("Quick fill from history")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val lastMonthCd = nodeContentDescription(PassbookBudgetTestTags.BUDGET_AUTOFILL_LAST_MONTH_CHIP)
        assertTrue("Masked chip must start with visible label: $lastMonthCd", lastMonthCd.startsWith("Last Month"))
        assertFalse("Masked chip must not leak digits: $lastMonthCd", lastMonthCd.contains("4,500") || lastMonthCd.contains("4500"))
        assertTrue("Masked chip must announce hidden amount: $lastMonthCd", lastMonthCd.contains("hidden", ignoreCase = true))

        val avgCd = nodeContentDescription(PassbookBudgetTestTags.BUDGET_AUTOFILL_THREE_MONTH_AVG_CHIP)
        assertTrue("Masked avg chip must start with visible label: $avgCd", avgCd.startsWith("3-Month Avg"))
        assertFalse("Masked avg chip must not leak digits: $avgCd", avgCd.contains("6,000") || avgCd.contains("6000"))

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_LAST_MONTH_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.assertBudgetAmountInputHasNoPlaintextDigits("4500", "4,500")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_PRIVACY_HINT).assertIsDisplayed()
        val maskedStatus = assertAutoFillPoliteStatus(expectedSubstring = "hidden")
        assertFalse("Masked status must not leak digits: $maskedStatus", maskedStatus.contains("4,500") || maskedStatus.contains("4500"))

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_THREE_MONTH_AVG_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.assertBudgetAmountInputHasNoPlaintextDigits("6000", "6,000", "4500", "4,500")
        val maskedAvgStatus = assertAutoFillPoliteStatus(expectedSubstring = "hidden")
        assertFalse(
            "Masked avg status must not leak digits: $maskedAvgStatus",
            maskedAvgStatus.contains("6,000") || maskedAvgStatus.contains("6000"),
        )

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_REVEAL_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("6000")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_REVEAL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.assertBudgetAmountInputHasNoPlaintextDigits("6000", "6,000")

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(600_000L, savedPaise)
    }

    @Test
    fun editorDialog_hideBalances_existingBudget_autoFillStaysMaskedAndScopeSwitchResets() {
        val foodScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name)
        var savedPaise: Long? = null
        composeRule.setBudgetEditorContent(
            existingBudgets = listOf(PassbookBudgetConfig(foodScope, PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH, 1_000_000L)),
            snapshots = sampleThreeMonthSnapshots(),
            onSavePaise = { savedPaise = it },
        )

        composeRule.assertBudgetAmountInputHasNoPlaintextDigits("10000", "10,000")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_LAST_MONTH_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.assertBudgetAmountInputHasNoPlaintextDigits("4500", "4,500", "10000", "10,000")
        assertAutoFillPoliteStatus(expectedSubstring = "hidden")

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(450_000L, savedPaise)

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_THREE_MONTH_AVG_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.assertBudgetAmountInputHasNoPlaintextDigits("6000", "6,000")

        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.OVERALL)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_REVEAL_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_PRIVACY_HINT).assertDoesNotExist()
        composeRule.assertBudgetAmountInputHasNoPlaintextDigits("6000", "6,000", "4500", "4,500", "10000", "10,000")
    }

    private fun nodeContentDescription(testTag: String): String =
        composeRule
            .onNodeWithTag(testTag)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString(" ")
            .orEmpty()

    private fun assertAutoFillPoliteStatus(expectedSubstring: String): String {
        val statusNode =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.BUDGET_AUTOFILL_STATUS_ANNOUNCEMENT)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        val statusCd =
            statusNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue(
            "Expected auto-fill status to contain '$expectedSubstring', got: $statusCd",
            statusCd.contains(expectedSubstring, ignoreCase = true),
        )
        return statusCd
    }

    private fun sampleThreeMonthSnapshots(): Map<String, PassbookMonthlySpendSnapshot> {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        return mapOf(
            "2026-11" to
                PassbookMonthlySpendSnapshot(
                    netSpendPaise = 1_200_000L,
                    categoryTotalsByKeyPaise = mapOf(foodKey to 450_000L),
                    merchantTotalsByKeyPaise = mapOf("swiggy" to 300_000L),
                ),
            "2026-10" to
                PassbookMonthlySpendSnapshot(
                    netSpendPaise = 1_500_000L,
                    categoryTotalsByKeyPaise = mapOf(foodKey to 600_000L),
                    merchantTotalsByKeyPaise = mapOf("swiggy" to 150_000L),
                ),
            "2026-09" to
                PassbookMonthlySpendSnapshot(
                    netSpendPaise = 900_000L,
                    categoryTotalsByKeyPaise = mapOf(foodKey to 750_000L),
                    merchantTotalsByKeyPaise = mapOf("swiggy" to 450_000L),
                ),
        )
    }

    private fun sampleTransaction(
        id: String,
        merchant: String,
        amountPaise: Long,
        direction: TransactionDirection,
        state: FinancialTransactionState,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = "hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = state,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis =
                YearMonth
                    .of(2026, 12)
                    .atDay(10)
                    .atTime(12, 0)
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli(),
            paymentRail = PaymentRail.UPI,
            direction = direction,
        )
}

private fun ComposeContentTestRule.setBudgetEditorContent(
    existingBudgets: List<PassbookBudgetConfig>,
    snapshots: Map<String, PassbookMonthlySpendSnapshot>,
    onSavePaise: (Long) -> Unit,
) {
    setContent {
        MySmsTheme {
            PassbookBudgetEditorDialog(
                initialCategory = PassbookExpenseCategory.FOOD_AND_DINING,
                monthLabel = "Dec 2026",
                activeYearMonth = "2026-12",
                existingBudgets = existingBudgets,
                hideBalances = true,
                onDismiss = {},
                onSave = { _, paise, _ -> onSavePaise(paise) },
                onClear = { _, _ -> },
                historicalSpendByYearMonth = snapshots,
            )
        }
    }
    waitForIdle()
}

private fun ComposeTestRule.assertBudgetAmountInputHasNoPlaintextDigits(vararg forbidden: String) {
    val inputNode =
        onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT)
            .fetchSemanticsNode()
    val editableText =
        inputNode.config
            .getOrNull(SemanticsProperties.EditableText)
            ?.text
            .orEmpty()
    val displayText =
        inputNode.config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString(" ") { it.text }
            .orEmpty()
    forbidden.forEach { token ->
        assertFalse(
            "BUDGET_AMOUNT_INPUT EditableText must not contain '$token', got: '$editableText'",
            editableText.contains(token),
        )
        assertFalse(
            "BUDGET_AMOUNT_INPUT Text must not contain '$token', got: '$displayText'",
            displayText.contains(token),
        )
        onNodeWithText(token, substring = true).assertDoesNotExist()
    }
}
