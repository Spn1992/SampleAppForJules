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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1387PassbookBudgetStoreParityTest {
    private lateinit var database: PrivateSmsDatabase

    private val diningScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name)
    private val shoppingScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.SHOPPING.name)
    private val legacySwiggyScope = "${PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX}  Swiggy@okaxis "
    private val canonicalSwiggyScope = PassbookMonthlyBudgetEntity.canonicalizeScopeKey(legacySwiggyScope)

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun createRoomStore(clockCalls: AtomicInteger = AtomicInteger(0)): RoomPassbookBudgetStore =
        RoomPassbookBudgetStore(
            dao = database.passbookMonthlyBudgetDao(),
            ioDispatcher = Dispatchers.Unconfined,
            clockMillis = { 1_700_000_000_000L + clockCalls.incrementAndGet() },
            appMetadataDao = database.appMetadataDao(),
        )

    private suspend fun assertStoresMatch(
        inMemory: InMemoryPassbookBudgetStore,
        room: RoomPassbookBudgetStore,
    ) {
        room.awaitPendingWrites()
        assertEquals(inMemory.budgets.value.size, room.budgets.value.size)
        assertEquals(inMemory.budgets.value.toSet(), room.budgets.value.toSet())
        assertEquals(inMemory.warningThresholdsByScope.value, room.warningThresholdsByScope.value)
        assertEquals(
            inMemory.budgets.value.toSet(),
            database
                .passbookMonthlyBudgetDao()
                .getAllSnapshot()
                .toCanonicalBudgetConfigs()
                .toSet(),
        )
    }

    @Test
    fun setBudget_invalidInputs_returnBeforeLockAndProduceZeroMutationsInBothStores() =
        runBlocking {
            val clockCalls = AtomicInteger(0)
            val inMemory = InMemoryPassbookBudgetStore()
            val room = createRoomStore(clockCalls)

            val invalidCases =
                listOf(
                    Triple("", "2026-12", 100_000L),
                    Triple("   ", "2026-12", 100_000L),
                    Triple("${PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX}   ", "2026-12", 100_000L),
                    Triple("${PassbookMonthlyBudgetEntity.MERCHANT_SCOPE_PREFIX}@@@", "2026-12", 100_000L),
                    Triple(diningScope, "2026-12", 0L),
                    Triple(diningScope, "2026-12", -50_000L),
                )

            invalidCases.forEach { (scope, yearMonth, limit) ->
                inMemory.setBudget(scope, yearMonth, limit)
                room.setBudget(scope, yearMonth, limit)
            }

            assertEquals(0, clockCalls.get())
            assertTrue(inMemory.budgets.value.isEmpty())
            assertTrue(room.budgets.value.isEmpty())
            assertTrue(database.passbookMonthlyBudgetDao().getAllSnapshot().isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun setBudget_canonicalizesLegacyMerchantNormalizesRolloverAndResetsDismissals() =
        runBlocking {
            val inMemory = InMemoryPassbookBudgetStore()
            val room = createRoomStore()

            // Rollover enabled with whitespace around rolloverStartYearMonth -> trimmed.
            inMemory.setBudget(
                scopeKey = legacySwiggyScope,
                yearMonth = "2026-12",
                limitPaise = 200_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                rolloverStartYearMonth = "  2026-10  ",
            )
            room.setBudget(
                scopeKey = legacySwiggyScope,
                yearMonth = "2026-12",
                limitPaise = 200_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
                rolloverStartYearMonth = "  2026-10  ",
            )
            assertStoresMatch(inMemory, room)

            val initialConfig = inMemory.budgets.value.single()
            assertEquals(canonicalSwiggyScope, initialConfig.scopeKey)
            assertEquals("2026-10", initialConfig.rolloverStartYearMonth)

            // Dismiss alert then update budget with rollover disabled -> clears rolloverStartYearMonth and dismissal.
            inMemory.dismissAlert(legacySwiggyScope, "2026-12", BudgetAlertLevel.WARNING_80)
            room.dismissAlert(legacySwiggyScope, "2026-12", BudgetAlertLevel.WARNING_80)
            assertStoresMatch(inMemory, room)

            inMemory.setBudget(
                scopeKey = canonicalSwiggyScope,
                yearMonth = "2026-12",
                limitPaise = 250_000L,
                rolloverPolicy = BudgetRolloverPolicy.NONE,
                rolloverStartYearMonth = "2026-10",
            )
            room.setBudget(
                scopeKey = canonicalSwiggyScope,
                yearMonth = "2026-12",
                limitPaise = 250_000L,
                rolloverPolicy = BudgetRolloverPolicy.NONE,
                rolloverStartYearMonth = "2026-10",
            )
            assertStoresMatch(inMemory, room)

            val updatedConfig = inMemory.budgets.value.single()
            assertEquals(250_000L, updatedConfig.limitPaise)
            assertEquals(BudgetRolloverPolicy.NONE, updatedConfig.rolloverPolicy)
            assertNull(updatedConfig.rolloverStartYearMonth)
            assertNull(updatedConfig.dismissedAlertLevel)
            assertNull(updatedConfig.dismissedYearMonth)

            // Rollover enabled with blank rolloverStartYearMonth -> null.
            inMemory.setBudget(
                scopeKey = diningScope,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 400_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                rolloverStartYearMonth = "   ",
            )
            room.setBudget(
                scopeKey = diningScope,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 400_000L,
                rolloverPolicy = BudgetRolloverPolicy.SURPLUS_AND_DEFICIT,
                rolloverStartYearMonth = "   ",
            )
            assertStoresMatch(inMemory, room)

            val diningConfig = inMemory.budgets.value.first { it.scopeKey == diningScope }
            assertNull(diningConfig.rolloverStartYearMonth)
        }

    @Test
    fun clearBudget_and_clearBudgetsForScope_matchAcrossStoresIncludingBlankAndLegacyKeys() =
        runBlocking {
            val clockCalls = AtomicInteger(0)
            val inMemory = InMemoryPassbookBudgetStore()
            val room = createRoomStore(clockCalls)

            listOf(inMemory, room).forEach { store ->
                store.setBudget(canonicalSwiggyScope, PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH, 150_000L)
                store.setBudget(canonicalSwiggyScope, "2026-12", 180_000L)
                store.setBudget(diningScope, "2026-12", 300_000L)
                store.setWarningThresholdPercent(legacySwiggyScope, 75)
                store.setWarningThresholdPercent(diningScope, 85)
            }
            assertStoresMatch(inMemory, room)

            // clearBudget with legacy merchant scope removes only the targeted month.
            inMemory.clearBudget(legacySwiggyScope, "2026-12")
            room.clearBudget(legacySwiggyScope, "2026-12")
            assertStoresMatch(inMemory, room)
            assertEquals(2, inMemory.budgets.value.size)

            // clearBudgetsForScope with blank scope is a no-op before acquiring lock/clock.
            val clockBeforeBlankClear = clockCalls.get()
            inMemory.clearBudgetsForScope("   ")
            room.clearBudgetsForScope("   ")
            assertEquals(clockBeforeBlankClear, clockCalls.get())
            assertStoresMatch(inMemory, room)

            // clearBudgetsForScope with legacy merchant scope removes all months and warning threshold for that scope.
            inMemory.clearBudgetsForScope(legacySwiggyScope)
            room.clearBudgetsForScope(legacySwiggyScope)
            assertStoresMatch(inMemory, room)

            assertEquals(listOf(diningScope), inMemory.budgets.value.map { it.scopeKey })
            assertEquals(mapOf(diningScope to 85), inMemory.warningThresholdsByScope.value)
        }

    @Test
    @Suppress("LongMethod")
    fun dismissAlert_normalizesDismissedYearMonthCanonicalizesScopeAndPreservesListOrder() =
        runBlocking {
            val inMemory = InMemoryPassbookBudgetStore()
            val room = createRoomStore()

            listOf(inMemory, room).forEach { store ->
                store.setBudget(diningScope, "2026-12", 300_000L)
                store.setBudget(canonicalSwiggyScope, "2026-12", 200_000L)
                store.setBudget(shoppingScope, PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH, 500_000L)
            }
            assertStoresMatch(inMemory, room)

            // Explicit whitespace-padded dismissedYearMonth -> trimmed.
            inMemory.dismissAlert(
                scopeKey = diningScope,
                yearMonth = "2026-12",
                level = BudgetAlertLevel.WARNING_80,
                dismissedYearMonth = " 2026-12 ",
            )
            room.dismissAlert(
                scopeKey = diningScope,
                yearMonth = "2026-12",
                level = BudgetAlertLevel.WARNING_80,
                dismissedYearMonth = " 2026-12 ",
            )
            assertStoresMatch(inMemory, room)

            // Blank dismissedYearMonth falls back to trimmed yearMonth; legacy merchant scope canonicalizes.
            val inMemoryOrderBefore = inMemory.budgets.value.map { it.scopeKey to it.yearMonth }
            inMemory.dismissAlert(
                scopeKey = legacySwiggyScope,
                yearMonth = "2026-12",
                level = BudgetAlertLevel.EXCEEDED_100,
                dismissedYearMonth = "   ",
            )
            room.dismissAlert(
                scopeKey = legacySwiggyScope,
                yearMonth = "2026-12",
                level = BudgetAlertLevel.EXCEEDED_100,
                dismissedYearMonth = "   ",
            )
            assertEquals(inMemoryOrderBefore, inMemory.budgets.value.map { it.scopeKey to it.yearMonth })
            assertStoresMatch(inMemory, room)

            val swiggyConfig = inMemory.budgets.value.first { it.scopeKey == canonicalSwiggyScope }
            assertEquals(BudgetAlertLevel.EXCEEDED_100, swiggyConfig.dismissedAlertLevel)
            assertEquals("2026-12", swiggyConfig.dismissedYearMonth)

            // Blank dismissedYearMonth with blank (recurring) yearMonth falls back to null.
            inMemory.dismissAlert(
                scopeKey = shoppingScope,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                level = BudgetAlertLevel.WARNING_80,
                dismissedYearMonth = "   ",
            )
            room.dismissAlert(
                scopeKey = shoppingScope,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                level = BudgetAlertLevel.WARNING_80,
                dismissedYearMonth = "   ",
            )
            assertStoresMatch(inMemory, room)

            val shoppingConfig = inMemory.budgets.value.first { it.scopeKey == shoppingScope }
            assertEquals(BudgetAlertLevel.WARNING_80, shoppingConfig.dismissedAlertLevel)
            assertNull(shoppingConfig.dismissedYearMonth)
        }
}
