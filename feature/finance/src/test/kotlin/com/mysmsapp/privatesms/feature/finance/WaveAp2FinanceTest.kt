package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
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
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveAp2FinanceTest {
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

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    @Test
    fun `RoomPassbookCategoryOverrideStore persists in Room, migrates and deletes legacy prefs, and clears on erasure`() =
        runBlocking {
            val legacyPrefsName = "test_legacy_passbook_cat_overrides"
            val legacyPrefs = context.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE)
            legacyPrefs
                .edit()
                .clear()
                .putString("txn-legacy-1", PassbookExpenseCategory.TRAVEL.name)
                .putString("txn-legacy-corrupt", "INVALID_CATEGORY")
                .commit()

            val store =
                RoomPassbookCategoryOverrideStore(
                    context = context,
                    dao = database.passbookCategoryOverrideDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    clockMillis = { 1_765_500_000_000L },
                    legacyPrefsName = legacyPrefsName,
                )
            store.migrateLegacySharedPreferencesIfNeeded()

            // Legacy valid entry migrated to Room, corrupt entry ignored, legacy prefs cleared/deleted
            assertEquals(PassbookExpenseCategory.TRAVEL, store.overrides.value["txn-legacy-1"])
            assertNull(store.overrides.value["txn-legacy-corrupt"])
            assertTrue(context.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE).all.isEmpty())
            assertFalse(LegacyPassbookPrefsCleaner.resolveSharedPrefsFile(context, legacyPrefsName).exists())

            // New writes persist to Room and never write to SharedPreferences
            store.setCategoryOverride("txn-room-2", PassbookExpenseCategory.FOOD_AND_DINING)
            assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, store.overrides.value["txn-room-2"])
            assertTrue(context.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE).all.isEmpty())

            val persistedRows = database.passbookCategoryOverrideDao().getAllSnapshot()
            assertEquals(setOf("txn-legacy-1", "txn-room-2"), persistedRows.map { it.transactionId }.toSet())

            // Reload in a fresh store instance against the same Room DB
            val reloaded =
                RoomPassbookCategoryOverrideStore(
                    context = context,
                    dao = database.passbookCategoryOverrideDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    legacyPrefsName = legacyPrefsName,
                )
            assertEquals(PassbookExpenseCategory.TRAVEL, reloaded.overrides.value["txn-legacy-1"])
            assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, reloaded.overrides.value["txn-room-2"])

            // Clearing Room + triggering erasure notifier clears in-memory caches immediately
            database.passbookCategoryOverrideDao().clearAll()
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertTrue(store.overrides.value.isEmpty())
            assertTrue(reloaded.overrides.value.isEmpty())
        }

    @Test
    fun `RoomPassbookCategoryOverrideStore cleans up orphaned xml bak file during migration`() =
        runBlocking {
            val legacyPrefsName = "test_orphaned_bak_cat_overrides_${System.nanoTime()}"
            val xmlFile = LegacyPassbookPrefsCleaner.resolveSharedPrefsFile(context, legacyPrefsName)
            xmlFile.parentFile?.mkdirs()
            if (xmlFile.exists()) xmlFile.delete()
            val bakFile = File("${xmlFile.absolutePath}.bak")
            bakFile.writeText("<map><string name=\"txn-1\">TRAVEL</string></map>")
            assertFalse(xmlFile.exists())
            assertTrue(bakFile.exists())
            assertTrue(LegacyPassbookPrefsCleaner.shouldInspectLegacySharedPreferences(context, legacyPrefsName))

            val store =
                RoomPassbookCategoryOverrideStore(
                    context = context,
                    dao = database.passbookCategoryOverrideDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    legacyPrefsName = legacyPrefsName,
                )
            store.migrateLegacySharedPreferencesIfNeeded()

            assertFalse("Orphaned .xml.bak file must be deleted", bakFile.exists())
            assertFalse(xmlFile.exists())
        }

    @Test
    fun `PassbookStoreRegistry keys by applicationContext and clears fallback store on data erasure`() {
        var erasedCount = 0
        val registry =
            object : PassbookStoreRegistry<InMemoryPassbookCategoryOverrideStore>(
                createFallback = { InMemoryPassbookCategoryOverrideStore() },
                onEraseFallback = { store ->
                    erasedCount++
                    store.clearAllInMemory()
                },
            ) {}

        val wrapperA = ContextWrapper(context)
        val wrapperB = ContextWrapper(context)
        val fallbackA = registry.getOrCreate(wrapperA)
        val fallbackB = registry.getOrCreate(wrapperB)
        assertTrue("Wrappers around the same applicationContext must share one store instance", fallbackA === fallbackB)

        fallbackA.setCategoryOverride("txn-erasure-1", PassbookExpenseCategory.SHOPPING)
        assertEquals(PassbookExpenseCategory.SHOPPING, fallbackA.overrides.value["txn-erasure-1"])

        DatabaseDataErasureNotifier.notifyAllAppDataErased()
        assertTrue("Erasure listener must be invoked", erasedCount >= 1)
        assertTrue("Fallback store must be cleared on erasure", fallbackA.overrides.value.isEmpty())
    }

    @Test
    fun `PassbookBudgetCalculator validates rupee inputs, computes alert thresholds, and resolves month overrides`() {
        assertEquals(2_500_000L, PassbookBudgetCalculator.parseRupeeInputToPaise("25000"))
        assertEquals(1_500_050L, PassbookBudgetCalculator.parseRupeeInputToPaise("₹15,000.50"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise(""))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("0"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("-500"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("abc"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10.123"))

        assertEquals(BudgetAlertLevel.NORMAL, PassbookBudgetCalculator.computeAlertLevel(79_900L, 100_000L))
        assertEquals(BudgetAlertLevel.WARNING_80, PassbookBudgetCalculator.computeAlertLevel(80_000L, 100_000L))
        assertEquals(BudgetAlertLevel.WARNING_80, PassbookBudgetCalculator.computeAlertLevel(99_999L, 100_000L))
        assertEquals(BudgetAlertLevel.EXCEEDED_100, PassbookBudgetCalculator.computeAlertLevel(100_000L, 100_000L))
        assertEquals(BudgetAlertLevel.EXCEEDED_100, PassbookBudgetCalculator.computeAlertLevel(125_000L, 100_000L))

        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 200_000L,
                ),
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "2026-11",
                    limitPaise = 100_000L,
                    dismissedAlertLevel = BudgetAlertLevel.WARNING_80,
                ),
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 50_000L,
                ),
            )

        // In 2026-11, month override (₹1,000) applies; ₹1,200 spend exceeds 100% so WARNING_80 dismissal does NOT suppress EXCEEDED_100
        val novSummary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-11",
                netSpendPaise = 120_000L,
                categoryTotalsByKeyPaise = mapOf(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING) to 45_000L),
                budgets = budgets,
            )
        assertEquals(100_000L, novSummary.overallProgress?.limitPaise)
        assertEquals(BudgetAlertLevel.EXCEEDED_100, novSummary.overallProgress?.alertLevel)
        assertEquals(20_000L, novSummary.overallProgress?.overspentPaise)
        assertEquals(2, novSummary.activeAlerts.size)
        assertEquals(BudgetAlertLevel.WARNING_80, novSummary.categoryProgresses.single().alertLevel)

        // In 2026-12, recurring default (₹2,000) applies
        val decSummary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-12",
                netSpendPaise = 120_000L,
                categoryTotalsByKeyPaise = mapOf(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING) to 20_000L),
                budgets = budgets,
            )
        assertEquals(200_000L, decSummary.overallProgress?.limitPaise)
        assertEquals(BudgetAlertLevel.NORMAL, decSummary.overallProgress?.alertLevel)
        assertTrue(decSummary.activeAlerts.isEmpty())
    }

    @Test
    fun `recurring budget dismissal scopes to active month, escalates same month, and reactivates next month`() =
        runBlocking {
            val budgetStore =
                RoomPassbookBudgetStore(
                    dao = database.passbookMonthlyBudgetDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            budgetStore.setBudget(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 100_000L,
            )
            budgetStore.dismissAlert(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                level = BudgetAlertLevel.WARNING_80,
                dismissedYearMonth = "2026-11",
            )
            budgetStore.awaitPendingWrites()

            val novWarning =
                PassbookBudgetCalculator.computeSummaryByCategoryKey(
                    activeYearMonth = "2026-11",
                    netSpendPaise = 85_000L,
                    categoryTotalsByKeyPaise = emptyMap(),
                    budgets = budgetStore.budgets.value,
                )
            assertTrue(novWarning.overallProgress?.isAlertDismissed == true)
            assertTrue(novWarning.activeAlerts.isEmpty())

            val novExceeded =
                PassbookBudgetCalculator.computeSummaryByCategoryKey(
                    activeYearMonth = "2026-11",
                    netSpendPaise = 110_000L,
                    categoryTotalsByKeyPaise = emptyMap(),
                    budgets = budgetStore.budgets.value,
                )
            assertFalse(novExceeded.overallProgress?.isAlertDismissed == true)
            assertEquals(BudgetAlertLevel.EXCEEDED_100, novExceeded.activeAlerts.single().alertLevel)

            budgetStore.dismissAlert(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                level = BudgetAlertLevel.EXCEEDED_100,
                dismissedYearMonth = "2026-11",
            )
            budgetStore.awaitPendingWrites()
            val decRollover =
                PassbookBudgetCalculator.computeSummaryByCategoryKey(
                    activeYearMonth = "2026-12",
                    netSpendPaise = 85_000L,
                    categoryTotalsByKeyPaise = emptyMap(),
                    budgets = budgetStore.budgets.value,
                )
            assertFalse(decRollover.overallProgress?.isAlertDismissed == true)
            assertEquals(BudgetAlertLevel.WARNING_80, decRollover.activeAlerts.single().alertLevel)
        }

    @Test
    fun `setBudget clears dismissedYearMonth and legacy null recurring dismissal recovers`() =
        runBlocking {
            val budgetStore =
                RoomPassbookBudgetStore(
                    dao = database.passbookMonthlyBudgetDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            budgetStore.setBudget(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 100_000L,
            )
            budgetStore.dismissAlert(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                level = BudgetAlertLevel.EXCEEDED_100,
                dismissedYearMonth = "2026-11",
            )
            budgetStore.setBudget(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 120_000L,
            )
            budgetStore.awaitPendingWrites()
            val persisted = database.passbookMonthlyBudgetDao().getAllSnapshot().single()
            assertNull(persisted.dismissedAlertLevel)
            assertNull(persisted.dismissedYearMonth)

            val legacyRecurring =
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    dismissedAlertLevel = BudgetAlertLevel.EXCEEDED_100,
                    dismissedYearMonth = null,
                )
            val legacySummary =
                PassbookBudgetCalculator.computeSummaryByCategoryKey(
                    activeYearMonth = "2026-12",
                    netSpendPaise = 110_000L,
                    categoryTotalsByKeyPaise = emptyMap(),
                    budgets = listOf(legacyRecurring),
                )
            assertFalse(legacySummary.overallProgress?.isAlertDismissed == true)
            assertEquals(1, legacySummary.activeAlerts.size)
        }

    @Test
    fun `PassbookScreen budget editor validates, alerts, masks on hideBalances, and dismisses`() {
        val vm = mountBudgetPassbookScreen()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_DIALOG).assertIsDisplayed()

        // Invalid input (0) shows inline error and does not dismiss
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("0")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()

        // Enter ₹1,000 overall limit against ₹1,200 spend -> triggers 100% overspend banner + progress strip
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("1000")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.alertBanner(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
            .assertIsDisplayed()

        // Hide balances masks rupee figures in budget progress & alert banner
        composeRule.onNodeWithTag("toggle_hide_balances").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithText("₹1,000", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("₹1,200", substring = true).fetchSemanticsNodes().size)

        // Dismiss alert banner -> banner disappears
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.alertDismiss(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.alertBanner(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
            .assertDoesNotExist()
        assertEquals(
            1,
            vm.uiState.value.budgetSummary.activeAlerts.size
                .let { 1 - it },
        )
    }

    @Test
    fun `PassbookScreen category budget renders alert, clears overall budget, and resets on full erasure`() {
        val budgetStore =
            RoomPassbookBudgetStore(
                dao = database.passbookMonthlyBudgetDao(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        mountBudgetPassbookScreen(budgetStore)

        // Set overall budget then clear it
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("1000")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertDoesNotExist()

        // Set a Food & Dining category budget (₹500 vs ₹450 spend = 90% WARNING_80)
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.CATEGORY))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeChip(PassbookExpenseCategory.FOOD_AND_DINING))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("500")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(
                PassbookBudgetTestTags.alertBanner(
                    PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                ),
            ).assertIsDisplayed()

        // Full erasure clears Room & in-memory budget cache immediately
        runBlocking { database.passbookMonthlyBudgetDao().clearAll() }
        DatabaseDataErasureNotifier.notifyAllAppDataErased()
        composeRule.waitForIdle()
        assertTrue(budgetStore.budgets.value.isEmpty())
        composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_CARD).assertDoesNotExist()
    }

    private fun mountBudgetPassbookScreen(
        budgetStore: PassbookBudgetStore =
            RoomPassbookBudgetStore(
                dao = database.passbookMonthlyBudgetDao(),
                ioDispatcher = Dispatchers.Unconfined,
            ),
    ): PassbookViewModel {
        PassbookBudgetStoreRegistry.register(context, budgetStore)
        val vm = createSeededViewModel(budgetStore)
        // Intentionally omit budget callbacks to verify default registry wiring (matching app/FinancePassbookSection.kt)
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
                )
            }
        }
        composeRule.waitForIdle()
        return vm
    }

    private fun createSeededViewModel(budgetStore: PassbookBudgetStore): PassbookViewModel {
        val nov12 = 1_794_480_000_000L
        val nov14 = 1_794_652_800_000L
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-SWIGGY-B1",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.450.00 on HDFC Bank A/c XX4821 at Swiggy on 12-11-2026 via UPI Ref 300001.",
                    timestampEpochMillis = nov12,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "SMS-LOCAL-B2",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.750.00 on HDFC Bank A/c XX4821 at BigBasket on 14-11-2026 via UPI Ref 300002.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
            )
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                budgetStore = budgetStore,
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = nov14 + 86_400_000L,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }
}
