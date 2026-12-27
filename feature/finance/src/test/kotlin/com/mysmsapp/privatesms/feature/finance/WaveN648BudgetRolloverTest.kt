package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN648BudgetRolloverTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun calculator_nonePolicy_doesNotCarryOverPriorSurplusOrDeficit() {
        val configs =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.NONE,
                ),
            )
        val historicalSpend =
            mapOf(
                "2026-02" to PassbookMonthlySpendSnapshot(netSpendPaise = 40_000L),
            )

        val summary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-03",
                netSpendPaise = 50_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = configs,
                historicalSpendByYearMonth = historicalSpend,
            )

        val overall = summary.overallProgress
        assertNotNull(overall)
        assertEquals(100_000L, overall!!.baseLimitPaise)
        assertEquals(0L, overall.carriedOverPaise)
        assertEquals(100_000L, overall.effectiveLimitPaise)
        assertEquals(100_000L, overall.limitPaise)
        assertEquals(BudgetRolloverPolicy.NONE, overall.rolloverPolicy)
    }

    @Test
    fun calculator_surplusOnly_chainsMultiCycleSurplusAndClampsOverspendToZero() {
        val configs =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = "2026-01",
                ),
            )
        // Jan: base 1000, spent 600 -> carry +400 into Feb (effective 1400)
        // Feb: effective 1400, spent 1600 -> overspent 200 -> clamped to 0 for SURPLUS_ONLY
        // Mar: base 1000 + 0 = 1000, spent 700 -> carry +300 into Apr
        // Apr: base 1000 + 300 = 1300
        val historicalSpend =
            mapOf(
                "2026-01" to PassbookMonthlySpendSnapshot(netSpendPaise = 60_000L),
                "2026-02" to PassbookMonthlySpendSnapshot(netSpendPaise = 160_000L),
                "2026-03" to PassbookMonthlySpendSnapshot(netSpendPaise = 70_000L),
            )

        val summary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-04",
                netSpendPaise = 104_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = configs,
                historicalSpendByYearMonth = historicalSpend,
            )

        val overall = summary.overallProgress!!
        assertEquals(100_000L, overall.baseLimitPaise)
        assertEquals(30_000L, overall.carriedOverPaise)
        assertEquals(130_000L, overall.effectiveLimitPaise)
        assertEquals(130_000L, overall.limitPaise)
        assertEquals(26_000L, overall.remainingPaise)
        assertEquals(80, overall.utilizationPercent)
        assertEquals(BudgetAlertLevel.WARNING_80, overall.alertLevel)
    }

    @Test
    fun calculator_surplusAndDeficit_carriesDeficitAndFloorsEffectiveLimitAtZero() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val foodScope = PassbookMonthlyBudgetEntity.categoryScopeKey(foodKey.rawKey)
        val configs =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = foodScope,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 50_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                    rolloverStartYearMonth = "2026-02",
                ),
            )
        // Feb: base 500, spent 1200 -> carry -700 into Mar -> base 500 - 700 = -200 -> floored to 0
        val historicalSpend =
            mapOf(
                "2026-02" to
                    PassbookMonthlySpendSnapshot(
                        netSpendPaise = 120_000L,
                        categoryTotalsByKeyPaise = mapOf(foodKey to 120_000L),
                    ),
            )

        val summaryWithSpend =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-03",
                netSpendPaise = 10_000L,
                categoryTotalsByKeyPaise = mapOf(foodKey to 10_000L),
                budgets = configs,
                historicalSpendByYearMonth = historicalSpend,
            )
        val foodWithSpend = summaryWithSpend.categoryProgresses.single()
        assertEquals(50_000L, foodWithSpend.baseLimitPaise)
        assertEquals(-70_000L, foodWithSpend.carriedOverPaise)
        assertEquals(0L, foodWithSpend.effectiveLimitPaise)
        assertEquals(0L, foodWithSpend.remainingPaise)
        assertEquals(10_000L, foodWithSpend.overspentPaise)
        assertEquals(BudgetAlertLevel.EXCEEDED_100, foodWithSpend.alertLevel)

        val summaryWithZeroSpend =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-03",
                netSpendPaise = 0L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = configs,
                historicalSpendByYearMonth = historicalSpend,
            )
        val foodZeroSpend = summaryWithZeroSpend.categoryProgresses.single()
        assertEquals(0L, foodZeroSpend.effectiveLimitPaise)
        assertEquals(0L, foodZeroSpend.overspentPaise)
        assertEquals(BudgetAlertLevel.NORMAL, foodZeroSpend.alertLevel)
    }

    @Test
    fun calculator_respectsBounded12CycleLookbackCap() {
        val configs =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 10_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = "2024-01",
                ),
            )
        val targetYm = YearMonth.of(2026, 4)
        val requirement = BudgetRolloverHistoryResolver.resolveWindowRequirement(configs, targetYm)
        val lookback = BudgetRolloverHistoryResolver.resolveLookbackYearMonths(targetYm, requirement)
        assertEquals(12, lookback.size)
        assertEquals(YearMonth.of(2025, 4), lookback.first())
        assertEquals(YearMonth.of(2026, 3), lookback.last())

        // Zero spend across all 12 prior cycles -> 12 * 10_000 = 120_000 carried over (not 27 cycles from 2024-01)
        val summary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = targetYm.toString(),
                netSpendPaise = 0L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = configs,
                historicalSpendByYearMonth = emptyMap(),
            )
        val overall = summary.overallProgress!!
        assertEquals(120_000L, overall.carriedOverPaise)
        assertEquals(130_000L, overall.effectiveLimitPaise)
    }

    @Test
    fun calculator_monthOverrideCanResetPolicyToNone() {
        val configs =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                    rolloverStartYearMonth = "2026-01",
                ),
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "2026-03",
                    limitPaise = 80_000L,
                    rolloverPolicy = BudgetRolloverPolicy.NONE,
                    rolloverStartYearMonth = null,
                ),
            )
        val historicalSpend =
            mapOf(
                "2026-01" to PassbookMonthlySpendSnapshot(netSpendPaise = 50_000L),
                "2026-02" to PassbookMonthlySpendSnapshot(netSpendPaise = 50_000L),
            )

        val summary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-03",
                netSpendPaise = 40_000L,
                categoryTotalsByKeyPaise = emptyMap(),
                budgets = configs,
                historicalSpendByYearMonth = historicalSpend,
            )
        val overall = summary.overallProgress!!
        assertTrue(overall.isMonthOverride)
        assertEquals(80_000L, overall.baseLimitPaise)
        assertEquals(0L, overall.carriedOverPaise)
        assertEquals(80_000L, overall.effectiveLimitPaise)
        assertEquals(BudgetRolloverPolicy.NONE, overall.rolloverPolicy)
    }

    @Suppress("LongMethod")
    @Test
    fun alertEvaluationSupport_customFinancialMonthStartDay_carriesOverPriorCycleSurplus() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val zone = ZoneId.of("Asia/Kolkata")
                // Financial month starts on the 15th:
                // 2026-03 cycle = [2026-03-15, 2026-04-15)
                // 2026-04 cycle = [2026-04-15, 2026-05-15)
                db.passbookMonthlyBudgetDao().upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 100_000L,
                        rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY,
                        rolloverStartYearMonth = "2026-03",
                        updatedAtEpochMillis = 1_000L,
                    ),
                )

                val priorCycleTxn =
                    samplePostedExpense(
                        id = "txn_prior_cycle",
                        amountPaise = 40_000L,
                        occurredAt =
                            LocalDate
                                .of(2026, 3, 20)
                                .atStartOfDay(zone)
                                .toInstant()
                                .toEpochMilli(),
                    )
                val currentCycleTxn =
                    samplePostedExpense(
                        id = "txn_current_cycle",
                        amountPaise = 128_000L,
                        occurredAt =
                            LocalDate
                                .of(2026, 4, 20)
                                .atStartOfDay(zone)
                                .toInstant()
                                .toEpochMilli(),
                    )
                var historicalLoadCalls = 0
                val summary =
                    PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                        yearMonth = YearMonth.of(2026, 4),
                        monthTransactions = listOf(currentCycleTxn),
                        daos =
                            PassbookBudgetEvaluationDaos(
                                budgetDao = db.passbookMonthlyBudgetDao(),
                                categoryOverrideDao = db.passbookCategoryOverrideDao(),
                                appMetadataDao = db.appMetadataDao(),
                            ),
                        zoneId = zone,
                        financialMonthStartDay = 15,
                        loadHistoricalTransactions = { startMillis, endExclusiveMillis ->
                            historicalLoadCalls += 1
                            listOf(priorCycleTxn).filter {
                                it.occurredAtEpochMillis in startMillis until endExclusiveMillis
                            }
                        },
                    )

                assertEquals(1, historicalLoadCalls)
                val overall = summary.overallProgress!!
                // Prior cycle (2026-03): 1000 - 400 = +600 carry -> 2026-04 effective = 1600
                // Current spend = 1280 -> 80% -> WARNING_80 (without rollover it would have been EXCEEDED_100)
                assertEquals(100_000L, overall.baseLimitPaise)
                assertEquals(60_000L, overall.carriedOverPaise)
                assertEquals(160_000L, overall.effectiveLimitPaise)
                assertEquals(80, overall.utilizationPercent)
                assertEquals(BudgetAlertLevel.WARNING_80, overall.alertLevel)
            } finally {
                db.close()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun roomPassbookBudgetStore_persistsRolloverPolicyAndStartYearMonth() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor { it.run() }
                    .setTransactionExecutor { it.run() }
                    .build()
            try {
                val store =
                    RoomPassbookBudgetStore(
                        dao = db.passbookMonthlyBudgetDao(),
                        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    )
                store.setBudget(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 250_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                    rolloverStartYearMonth = "2026-03",
                )
                testScheduler.advanceUntilIdle()

                val saved = db.passbookMonthlyBudgetDao().getAllSnapshot().single()
                assertEquals(
                    PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_AND_DEFICIT,
                    saved.rolloverPolicy,
                )
                assertEquals("2026-03", saved.rolloverStartYearMonth)
            } finally {
                db.close()
            }
        }

    @Suppress("LongMethod")
    @Test
    fun budgetEditorDialog_selectsRolloverPolicyShowsPreviewAndSaves() {
        var savedPolicy: BudgetRolloverPolicy? = null
        var savedStartYm: String? = null
        var savedLimitPaise: Long? = null

        val existingBudgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.NONE,
                ),
            )
        val historicalSpend =
            mapOf(
                "2026-02" to PassbookMonthlySpendSnapshot(netSpendPaise = 65_000L),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Mar 2026",
                    activeYearMonth = "2026-03",
                    existingBudgets = existingBudgets,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    onSaveWithRollover = { _, limitPaise, _, policy, startYm ->
                        savedLimitPaise = limitPaise
                        savedPolicy = policy
                        savedStartYm = startYm
                    },
                    historicalSpendByYearMonth = historicalSpend,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.rolloverPolicyChip(BudgetRolloverPolicy.SURPLUS_ONLY))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_ROLLOVER_PREVIEW)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Base ₹1,000 · ₹0 rollover · Effective ₹1,000", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Rollover starts from 2026-03", useUnmergedTree = true)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(100_000L, savedLimitPaise)
        assertEquals(BudgetRolloverPolicy.SURPLUS_ONLY, savedPolicy)
        assertEquals("2026-03", savedStartYm)
    }

    @Test
    fun budgetEditorDialog_hideBalances_masksRolloverPreviewDirectionAndAmounts() {
        val existingBudgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                    rolloverStartYearMonth = "2026-02",
                ),
            )
        val historicalSpend =
            mapOf(
                "2026-02" to PassbookMonthlySpendSnapshot(netSpendPaise = 140_000L),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Mar 2026",
                    activeYearMonth = "2026-03",
                    existingBudgets = existingBudgets,
                    hideBalances = true,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    historicalSpendByYearMonth = historicalSpend,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_ROLLOVER_PREVIEW)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Base ₹••••• · Rollover hidden · Effective ₹•••••", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("-₹400", substring = true, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Suppress("LongMethod")
    @Test
    fun summaryAndCategoryCards_renderRolloverBreakdownAndTalkBackSemantics() {
        val overallProgress =
            PassbookBudgetProgress(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-03",
                isMonthOverride = false,
                category = null,
                limitPaise = 135_000L,
                spentPaise = 60_000L,
                remainingPaise = 75_000L,
                overspentPaise = 0L,
                utilizationRatio = 60_000f / 135_000f,
                utilizationPercent = 44,
                alertLevel = BudgetAlertLevel.NORMAL,
                isAlertDismissed = false,
                baseLimitPaise = 100_000L,
                carriedOverPaise = 35_000L,
                effectiveLimitPaise = 135_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                rolloverStartYearMonth = "2026-02",
            )
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val foodScope = PassbookMonthlyBudgetEntity.categoryScopeKey(foodKey.rawKey)
        val categoryProgress =
            PassbookBudgetProgress(
                scopeKey = foodScope,
                yearMonth = "2026-03",
                isMonthOverride = false,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                limitPaise = 30_000L,
                spentPaise = 15_000L,
                remainingPaise = 15_000L,
                overspentPaise = 0L,
                utilizationRatio = 0.5f,
                utilizationPercent = 50,
                alertLevel = BudgetAlertLevel.NORMAL,
                isAlertDismissed = false,
                categoryKey = foodKey,
                baseLimitPaise = 50_000L,
                carriedOverPaise = -20_000L,
                effectiveLimitPaise = 30_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                rolloverStartYearMonth = "2026-02",
            )

        composeRule.setContent {
            MySmsTheme {
                androidx.compose.foundation.layout.Column {
                    PassbookMonthlyBudgetSummaryCard(
                        isMonthlyBudgetScope = true,
                        overallProgress = overallProgress,
                        hasAnyBudget = true,
                        monthLabel = "Mar 2026",
                        hideBalances = false,
                        onOpenBudgetEditor = {},
                        onSwitchToMonth = {},
                    )
                    PassbookCategoryBudgetsCard(
                        categoryProgresses = listOf(categoryProgress),
                        hideBalances = false,
                        onEditCategoryBudget = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_ROLLOVER_BREAKDOWN, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Base ₹1,000 · +₹350 rollover · Effective ₹1,350", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.categoryRolloverBreakdown(foodScope), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Base ₹500 · −₹200 rollover · Effective ₹300", useUnmergedTree = true)
            .assertIsDisplayed()

        val progressCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue(progressCd.contains("Base limit ₹1,000, plus ₹350 carried over, effective limit ₹1,350"))
    }

    @Suppress("LongMethod")
    @Test
    fun summaryCard_hideBalances_masksRolloverBreakdownWithoutLeakingDirection() {
        val overallProgress =
            PassbookBudgetProgress(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-03",
                isMonthOverride = false,
                category = null,
                limitPaise = 80_000L,
                spentPaise = 40_000L,
                remainingPaise = 40_000L,
                overspentPaise = 0L,
                utilizationRatio = 0.5f,
                utilizationPercent = 50,
                alertLevel = BudgetAlertLevel.NORMAL,
                isAlertDismissed = false,
                baseLimitPaise = 100_000L,
                carriedOverPaise = -20_000L,
                effectiveLimitPaise = 80_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                rolloverStartYearMonth = "2026-02",
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = overallProgress,
                    hasAnyBudget = true,
                    monthLabel = "Mar 2026",
                    hideBalances = true,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_ROLLOVER_BREAKDOWN, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Base ₹••••• · Rollover hidden · Effective ₹•••••", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("minus", substring = true, ignoreCase = true, useUnmergedTree = true)
            .assertDoesNotExist()
        val progressCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue(
            "Unexpected progressCd: $progressCd",
            progressCd.contains("Base limit Amount hidden, carryover hidden, effective limit Amount hidden"),
        )
        assertNull(
            progressCd.takeIf { it.contains("minus", ignoreCase = true) || it.contains("plus", ignoreCase = true) },
        )
    }

    private fun samplePostedExpense(
        id: String,
        amountPaise: Long,
        occurredAt: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            pairedSourceSmsId = null,
            accountId = "acct_hdfc_1234",
            counterpartyAccountId = null,
            institution = "HDFC",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = null,
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = amountPaise,
            direction = TransactionDirection.DEBIT,
            paymentRail = PaymentRail.UPI,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = occurredAt,
            confidence = 0.95f,
            userOverridden = false,
        )
}
