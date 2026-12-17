package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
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
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookCategoryOverrideTest {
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

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun sharedPreferencesStore_persistsLoadsClearsAndIgnoresCorruptValues() {
        val prefsName = "test_passbook_cat_overrides"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs
            .edit()
            .clear()
            .putString("txn-unknown", "NOT_A_REAL_CATEGORY")
            .putString("txn-blank", "   ")
            .putInt("txn-int", 42)
            .putString("txn-valid", PassbookExpenseCategory.TRAVEL.name)
            .commit()

        val store = SharedPreferencesPassbookCategoryOverrideStore(context, prefsName)
        assertEquals(mapOf("txn-valid" to PassbookExpenseCategory.TRAVEL), store.overrides.value)
        assertNull(store.getCategoryOverride("txn-unknown"))
        assertNull(store.getCategoryOverride("txn-blank"))
        assertNull(store.getCategoryOverride("txn-int"))

        store.setCategoryOverride("txn-local-upi", PassbookExpenseCategory.FOOD_AND_DINING)
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, store.getCategoryOverride("txn-local-upi"))

        // Reload in a brand-new store instance against the same SharedPreferences
        val reloaded = SharedPreferencesPassbookCategoryOverrideStore(context, prefsName)
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, reloaded.getCategoryOverride("txn-local-upi"))
        assertEquals(PassbookExpenseCategory.TRAVEL, reloaded.getCategoryOverride("txn-valid"))

        // Clear override and confirm removal persists
        reloaded.clearCategoryOverride("txn-local-upi")
        assertNull(reloaded.getCategoryOverride("txn-local-upi"))
        val afterClear = SharedPreferencesPassbookCategoryOverrideStore(context, prefsName)
        assertNull(afterClear.getCategoryOverride("txn-local-upi"))
        assertEquals(PassbookExpenseCategory.TRAVEL, afterClear.getCategoryOverride("txn-valid"))
    }

    @Test
    fun categorizer_overrideTakesPrecedenceAndNullFallsBackToAutomatic() {
        val localMerchant = sampleTxn(id = "txn-kirana", merchant = "Sri Lakshmi Kirana")
        val swiggy = sampleTxn(id = "txn-swiggy", merchant = "Swiggy")
        val transfer =
            sampleTxn(
                id = "txn-xfer",
                merchant = "Self Transfer",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
            )

        assertEquals(PassbookExpenseCategory.OTHER, PassbookExpenseCategorizer.categorize(localMerchant))
        assertEquals(
            PassbookExpenseCategory.FOOD_AND_DINING,
            PassbookExpenseCategorizer.categorize(localMerchant, PassbookExpenseCategory.FOOD_AND_DINING),
        )
        assertEquals(
            PassbookExpenseCategory.SHOPPING,
            PassbookExpenseCategorizer.categorize(swiggy, PassbookExpenseCategory.SHOPPING),
        )
        assertEquals(
            PassbookExpenseCategory.BILLS_AND_UTILITIES,
            PassbookExpenseCategorizer.categorize(transfer, PassbookExpenseCategory.BILLS_AND_UTILITIES),
        )
        assertEquals(
            PassbookExpenseCategory.OTHER,
            PassbookExpenseCategorizer.categorize(localMerchant, categoryOverride = null),
        )
    }

    @Test
    fun viewModel_categoryOverrideUpdatesFiltersSearchSummariesAndCsvExport() {
        val store = InMemoryPassbookCategoryOverrideStore()
        val vm = createViewModelWithLocalMerchant(store)

        val localTxn =
            vm.uiState.value.summary.settledActivity
                .first { it.sourceSmsId == "SMS-LOCAL-1" }
        val swiggyTxn =
            vm.uiState.value.summary.settledActivity
                .first { it.sourceSmsId == "SMS-SWIGGY-1" }

        // Baseline: local merchant is in OTHER (₹750), Swiggy is in FOOD_AND_DINING (₹450)
        assertEquals(75_000L, vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.OTHER])
        assertEquals(45_000L, vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.FOOD_AND_DINING])

        // Override local merchant to FOOD_AND_DINING
        vm.setCategoryOverride(localTxn.id, PassbookExpenseCategory.FOOD_AND_DINING)

        // Category totals update immediately
        assertNull(vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.OTHER])
        assertEquals(120_000L, vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.FOOD_AND_DINING])

        // Category filter includes overridden transaction
        vm.toggleCategoryFilter(PassbookExpenseCategory.FOOD_AND_DINING)
        assertEquals(
            setOf(localTxn.id, swiggyTxn.id),
            vm.uiState.value.filteredSettledActivity
                .map { it.id }
                .toSet(),
        )

        // Search by overridden category label matches; searching "Other" no longer matches
        vm.clearActivityFilters()
        vm.setSearchQuery("Food & Dining")
        assertEquals(
            setOf(localTxn.id, swiggyTxn.id),
            vm.uiState.value.filteredSettledActivity
                .map { it.id }
                .toSet(),
        )
        vm.setSearchQuery("Other")
        assertTrue(
            vm.uiState.value.filteredSettledActivity
                .isEmpty(),
        )

        // CSV export reflects overridden category
        vm.clearActivityFilters()
        val csvStream = ByteArrayOutputStream()
        vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { csvStream }
        composeRule.waitUntil(3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isExportingCsv && vm.uiState.value.csvExportFeedbackMessage != null
        }
        val csv = csvStream.toString(StandardCharsets.UTF_8.name())
        val localLine = csv.lines().first { it.contains("Sri Lakshmi Kirana") }
        assertTrue("Expected overridden category in CSV line: $localLine", localLine.contains(",Food & Dining,"))
        assertFalse("Old automatic category should not appear in CSV line: $localLine", localLine.contains(",Other,"))

        // Clearing override restores automatic categorization
        vm.clearCategoryOverride(localTxn.id)
        assertEquals(75_000L, vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.OTHER])
        assertEquals(45_000L, vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.FOOD_AND_DINING])
    }

    @Test
    fun detailSheetCategoryPicker_updatesImmediatelyAndPersistsViaDefaultRegistryWiring() {
        val sharedStore = PassbookCategoryOverrideStoreRegistry.getOrCreate(context)
        val vm = createViewModelWithLocalMerchant(sharedStore)

        // Intentionally omit onSetCategoryOverride to mirror FinancePassbookSection.kt in app/**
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
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                )
            }
        }
        composeRule.waitForIdle()

        // Open detail sheet for local UPI merchant
        composeRule.onNodeWithTag("txn_row_SMS-LOCAL-1").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Auto is selected initially
        composeRule.onNodeWithTag("category_chip_AUTO").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("category_chip_FOOD_AND_DINING").performScrollTo().assertIsNotSelected()

        // Tap Food & Dining -> updates immediately and persists in shared store
        composeRule.onNodeWithTag("category_chip_FOOD_AND_DINING").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("category_chip_FOOD_AND_DINING").assertIsSelected()
        composeRule.onNodeWithTag("category_chip_AUTO").assertIsNotSelected()

        val localTxnId =
            vm.uiState.value.summary.settledActivity
                .first { it.sourceSmsId == "SMS-LOCAL-1" }
                .id
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, sharedStore.getCategoryOverride(localTxnId))

        // Dismiss sheet -> transaction row shows overridden category badge and filter includes it
        composeRule.runOnIdle { vm.selectTransaction(null) }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("txn_category_badge_SMS-LOCAL-1", useUnmergedTree = true)
            .assertIsDisplayed()

        // Re-open and reset to Auto -> clears override and removes badge
        composeRule.onNodeWithTag("txn_row_SMS-LOCAL-1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("category_chip_AUTO").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("category_chip_AUTO").assertIsSelected()
        assertNull(sharedStore.getCategoryOverride(localTxnId))

        composeRule.runOnIdle { vm.selectTransaction(null) }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("txn_category_badge_SMS-LOCAL-1", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    private fun createViewModelWithLocalMerchant(store: PassbookCategoryOverrideStore): PassbookViewModel {
        val nov12 = 1_794_480_000_000L
        val nov14 = 1_794_652_800_000L
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-SWIGGY-1",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.450.00 on HDFC Bank A/c XX4821 at Swiggy on 12-11-2026 via UPI Ref 200001.",
                    timestampEpochMillis = nov12,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "SMS-LOCAL-1",
                    senderAddress = "AX-HDFCBK-S",
                    body =
                        "Spent Rs.750.00 on HDFC Bank A/c XX4821 at Sri Lakshmi Kirana on 14-11-2026 via UPI Ref 200002.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
            )
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                categoryOverrideStore = store,
            )
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = nov14 + 86_400_000L,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }

    private fun sampleTxn(
        id: String,
        merchant: String,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-1",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state = state,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = 75_000L,
            occurredAtEpochMillis = 1_794_652_800_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )
}
