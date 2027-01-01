package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1359PassbookMoveMoneyStoreTest {
    private lateinit var database: PrivateSmsDatabase

    private val shoppingScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.SHOPPING.name)
    private val diningScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name)
    private val travelScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.TRAVEL.name)

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun inMemoryStore_reallocateCategoryBudget_createsMonthOverridesPreservingRecurringAndRolloverAndClearingDismissals() {
        val store =
            InMemoryPassbookBudgetStore(
                initialBudgets =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = shoppingScope,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 500_000L, // ₹5,000
                            dismissedAlertLevel = BudgetAlertLevel.WARNING_80,
                            dismissedYearMonth = "2026-12",
                            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                            rolloverStartYearMonth = "2026-10",
                        ),
                        PassbookBudgetConfig(
                            scopeKey = diningScope,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 300_000L, // ₹3,000
                            dismissedAlertLevel = BudgetAlertLevel.EXCEEDED_100,
                            dismissedYearMonth = "2026-12",
                            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                            rolloverStartYearMonth = "2026-09",
                        ),
                    ),
            )

        val result =
            store.reallocateCategoryBudget(
                sourceScopeKey = shoppingScope,
                targetScopeKey = diningScope,
                yearMonth = "2026-12",
                amountPaise = 100_000L, // ₹1,000
            )

        assertTrue(result.isSuccess)
        val success = result as PassbookBudgetReallocationResult.Success
        assertEquals(400_000L, success.newSourceLimitPaise)
        assertEquals(400_000L, success.newTargetLimitPaise)

        val budgets = store.budgets.value
        val recurringShopping =
            budgets.first {
                it.scopeKey == shoppingScope && it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            }
        val recurringDining =
            budgets.first {
                it.scopeKey == diningScope && it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            }
        assertEquals(500_000L, recurringShopping.limitPaise)
        assertEquals(300_000L, recurringDining.limitPaise)

        val decShopping = budgets.first { it.scopeKey == shoppingScope && it.yearMonth == "2026-12" }
        val decDining = budgets.first { it.scopeKey == diningScope && it.yearMonth == "2026-12" }
        assertEquals(400_000L, decShopping.limitPaise)
        assertEquals(400_000L, decDining.limitPaise)
        assertEquals(BudgetRolloverPolicy.SURPLUS_ONLY, decShopping.rolloverPolicy)
        assertEquals("2026-10", decShopping.rolloverStartYearMonth)
        assertEquals(BudgetRolloverPolicy.SURPLUS_AND_DEFICIT, decDining.rolloverPolicy)
        assertEquals("2026-09", decDining.rolloverStartYearMonth)
        assertNull(decShopping.dismissedAlertLevel)
        assertNull(decShopping.dismissedYearMonth)
        assertNull(decDining.dismissedAlertLevel)
        assertNull(decDining.dismissedYearMonth)

        // Next month (2027-01) still resolves recurring limits unchanged.
        val janEffective = PassbookBudgetCalculator.resolveEffectiveBudgets("2027-01", budgets)
        assertEquals(500_000L, janEffective[shoppingScope]?.limitPaise)
        assertEquals(300_000L, janEffective[diningScope]?.limitPaise)
    }

    @Test
    fun inMemoryStore_reallocateCategoryBudget_prefersExistingMonthOverrideAndSupportsUnbudgetedTarget() {
        val store =
            InMemoryPassbookBudgetStore(
                initialBudgets =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = shoppingScope,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 500_000L,
                        ),
                        PassbookBudgetConfig(
                            scopeKey = shoppingScope,
                            yearMonth = "2026-12",
                            limitPaise = 600_000L, // override should take precedence
                            dismissedAlertLevel = BudgetAlertLevel.WARNING_80,
                            dismissedYearMonth = "2026-12",
                        ),
                    ),
            )

        val result =
            store.reallocateCategoryBudget(
                sourceScopeKey = shoppingScope,
                targetScopeKey = travelScope,
                yearMonth = "2026-12",
                amountPaise = 150_000L,
            )

        val success = result as PassbookBudgetReallocationResult.Success
        assertEquals(450_000L, success.newSourceLimitPaise)
        assertEquals(150_000L, success.newTargetLimitPaise)

        val decShopping = store.budgets.value.first { it.scopeKey == shoppingScope && it.yearMonth == "2026-12" }
        val decTravel = store.budgets.value.first { it.scopeKey == travelScope && it.yearMonth == "2026-12" }
        assertEquals(450_000L, decShopping.limitPaise)
        assertNull(decShopping.dismissedAlertLevel)
        assertEquals(150_000L, decTravel.limitPaise)
        assertEquals(BudgetRolloverPolicy.NONE, decTravel.rolloverPolicy)
    }

    @Test
    @Suppress("LongMethod")
    fun inMemoryStore_reallocateCategoryBudget_rejectsInvalidInputsWithZeroMutations() {
        val initial =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = shoppingScope,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 500_000L,
                ),
                PassbookBudgetConfig(
                    scopeKey = diningScope,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = PASSBOOK_BUDGET_MAX_LIMIT_PAISE - 50_000L,
                ),
            )
        val store = InMemoryPassbookBudgetStore(initialBudgets = initial)

        val blankMonth = store.reallocateCategoryBudget(shoppingScope, diningScope, "  ", 10_000L)
        assertEquals(
            PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.BLANK_YEAR_MONTH),
            blankMonth,
        )

        val overallScope =
            store.reallocateCategoryBudget(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, diningScope, "2026-12", 10_000L)
        assertEquals(
            PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.INVALID_SCOPE),
            overallScope,
        )

        val merchantScope =
            store.reallocateCategoryBudget(
                shoppingScope,
                PassbookMonthlyBudgetEntity.merchantScopeKey("swiggy"),
                "2026-12",
                10_000L,
            )
        assertEquals(
            PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.INVALID_SCOPE),
            merchantScope,
        )

        val sameScope = store.reallocateCategoryBudget(shoppingScope, shoppingScope, "2026-12", 10_000L)
        assertEquals(
            PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.SAME_SOURCE_AND_TARGET),
            sameScope,
        )

        val zeroAmount = store.reallocateCategoryBudget(shoppingScope, diningScope, "2026-12", 0L)
        assertEquals(
            PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.NON_POSITIVE_AMOUNT),
            zeroAmount,
        )

        val missingSource = store.reallocateCategoryBudget(travelScope, diningScope, "2026-12", 10_000L)
        assertEquals(
            PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.MISSING_SOURCE_BUDGET),
            missingSource,
        )

        val exhaustsSource = store.reallocateCategoryBudget(shoppingScope, travelScope, "2026-12", 500_000L)
        assertEquals(
            PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.SOURCE_LIMIT_NOT_POSITIVE),
            exhaustsSource,
        )

        val exceedsMax = store.reallocateCategoryBudget(shoppingScope, diningScope, "2026-12", 100_000L)
        assertEquals(
            PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.TARGET_LIMIT_EXCEEDS_MAX),
            exceedsMax,
        )

        assertFalse(exceedsMax.isSuccess)
        assertEquals(initial, store.budgets.value)
    }

    @Test
    @Suppress("LongMethod")
    fun roomStore_reallocateCategoryBudget_atomicallyUpsertsMonthOverridesAndPreservesRecurringAndRollover() =
        runBlocking {
            val dao = database.passbookMonthlyBudgetDao()
            val store =
                RoomPassbookBudgetStore(
                    dao = dao,
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { 1_700_000_000_000L },
                )
            store.setBudget(
                scopeKey = shoppingScope,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 500_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                rolloverStartYearMonth = "2026-10",
            )
            store.setBudget(
                scopeKey = diningScope,
                yearMonth = "2026-12",
                limitPaise = 300_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                rolloverStartYearMonth = "2026-11",
            )
            store.dismissAlert(
                scopeKey = diningScope,
                yearMonth = "2026-12",
                level = BudgetAlertLevel.EXCEEDED_100,
            )
            store.awaitPendingWrites()

            val result =
                store.reallocateCategoryBudget(
                    sourceScopeKey = shoppingScope,
                    targetScopeKey = diningScope,
                    yearMonth = "2026-12",
                    amountPaise = 120_000L, // ₹1,200
                )
            store.awaitPendingWrites()

            assertTrue(result.isSuccess)
            val success = result as PassbookBudgetReallocationResult.Success
            assertEquals(380_000L, success.newSourceLimitPaise)
            assertEquals(420_000L, success.newTargetLimitPaise)

            val persisted = dao.getAllSnapshot()
            val recurringShopping =
                persisted.first {
                    it.scopeKey == shoppingScope && it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                }
            val decShopping = persisted.first { it.scopeKey == shoppingScope && it.yearMonth == "2026-12" }
            val decDining = persisted.first { it.scopeKey == diningScope && it.yearMonth == "2026-12" }

            assertEquals(500_000L, recurringShopping.limitPaise)
            assertEquals(380_000L, decShopping.limitPaise)
            assertEquals(BudgetRolloverPolicy.SURPLUS_ONLY.name, decShopping.rolloverPolicy)
            assertEquals("2026-10", decShopping.rolloverStartYearMonth)
            assertNull(decShopping.dismissedAlertLevel)
            assertNull(decShopping.dismissedYearMonth)

            assertEquals(420_000L, decDining.limitPaise)
            assertEquals(BudgetRolloverPolicy.SURPLUS_AND_DEFICIT.name, decDining.rolloverPolicy)
            assertEquals("2026-11", decDining.rolloverStartYearMonth)
            assertNull(decDining.dismissedAlertLevel)
            assertNull(decDining.dismissedYearMonth)

            // Summary reflects updated limits without totalCategoryBudgetedPaise drift and clears overspent alert.
            val summaryBefore =
                PassbookBudgetCalculator.computeSummaryByCategoryKey(
                    activeYearMonth = "2026-12",
                    netSpendPaise = 420_000L,
                    categoryTotalsByKeyPaise =
                        mapOf(
                            PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING) to 410_000L,
                            PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING) to 10_000L,
                        ),
                    budgets =
                        listOf(
                            PassbookBudgetConfig(
                                scopeKey = shoppingScope,
                                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                                limitPaise = 500_000L,
                                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                                rolloverStartYearMonth = "2026-10",
                            ),
                            PassbookBudgetConfig(
                                scopeKey = diningScope,
                                yearMonth = "2026-12",
                                limitPaise = 300_000L,
                                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                                rolloverStartYearMonth = "2026-11",
                            ),
                        ),
                )
            val summary =
                PassbookBudgetCalculator.computeSummaryByCategoryKey(
                    activeYearMonth = "2026-12",
                    netSpendPaise = 420_000L,
                    categoryTotalsByKeyPaise =
                        mapOf(
                            PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING) to 410_000L,
                            PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING) to 10_000L,
                        ),
                    budgets = store.budgets.value,
                )
            assertEquals(summaryBefore.totalCategoryBudgetedPaise, summary.totalCategoryBudgetedPaise)
            val diningProgress = summary.categoryProgresses.first { it.scopeKey == diningScope }
            assertEquals(420_000L, diningProgress.baseLimitPaise)
            assertEquals(0L, diningProgress.overspentPaise)
            assertEquals(10_000L, diningProgress.remainingPaise)
            assertTrue(summary.activeAlerts.none { it.scopeKey == diningScope && it.alertLevel == BudgetAlertLevel.EXCEEDED_100 })
        }

    @Test
    fun roomStore_reallocateCategoryBudget_rejectsInvalidInputWithoutDaoWrites() =
        runBlocking {
            val dao = database.passbookMonthlyBudgetDao()
            val store =
                RoomPassbookBudgetStore(
                    dao = dao,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            store.setBudget(
                scopeKey = shoppingScope,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 200_000L,
            )
            store.awaitPendingWrites()

            val result =
                store.reallocateCategoryBudget(
                    sourceScopeKey = shoppingScope,
                    targetScopeKey = diningScope,
                    yearMonth = "2026-12",
                    amountPaise = 250_000L,
                )
            store.awaitPendingWrites()

            assertEquals(
                PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.SOURCE_LIMIT_NOT_POSITIVE),
                result,
            )
            assertEquals(1, dao.getAllSnapshot().size)
        }
}
