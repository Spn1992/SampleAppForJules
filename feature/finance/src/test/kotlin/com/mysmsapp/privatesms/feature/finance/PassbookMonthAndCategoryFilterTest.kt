package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookMonthAndCategoryFilterTest {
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

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    @Test
    fun categorizer_mapsMerchantsDeterministicallyAcrossAllCategories() {
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, PassbookExpenseCategorizer.categorize(txn("Swiggy")))
        assertEquals(PassbookExpenseCategory.BILLS_AND_UTILITIES, PassbookExpenseCategorizer.categorize(txn("BESCOM Electricity")))
        assertEquals(PassbookExpenseCategory.SHOPPING, PassbookExpenseCategorizer.categorize(txn("Amazon Pay")))
        assertEquals(PassbookExpenseCategory.TRAVEL, PassbookExpenseCategorizer.categorize(txn("IRCTC Rail")))
        assertEquals(PassbookExpenseCategory.SUBSCRIPTIONS, PassbookExpenseCategorizer.categorize(txn("Netflix")))
        assertEquals(
            PassbookExpenseCategory.TRANSFERS,
            PassbookExpenseCategorizer.categorize(txn("Self Transfer", state = FinancialTransactionState.INTERNAL_TRANSFER)),
        )
        assertEquals(PassbookExpenseCategory.OTHER, PassbookExpenseCategorizer.categorize(txn("Municipal Parking Fee")))
    }

    @Test
    fun monthNavigation_scopesSettledActivityAndDisablesAtBounds() {
        val vm = createMultiMonthViewModel()
        val initial = vm.uiState.value
        assertEquals(2, initial.availableMonths.size)
        assertTrue(initial.canNavigatePreviousMonth)
        assertFalse(initial.canNavigateNextMonth)
        assertEquals(listOf("SMS-NOV-1", "SMS-NOV-2"), initial.filteredSettledActivity.map { it.sourceSmsId }.sorted())

        val expectedOctLabel = initial.availableMonths.first()
        vm.previousMonth()
        composeRule.waitUntil(3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val state = vm.uiState.value
            state.summary.monthLabel == expectedOctLabel && state.availableMonths.size == 2
        }
        val octState = vm.uiState.value
        assertFalse(octState.canNavigatePreviousMonth)
        assertTrue(octState.canNavigateNextMonth)
        assertEquals(listOf("SMS-OCT-1"), octState.filteredSettledActivity.map { it.sourceSmsId })

        vm.nextMonth()
        composeRule.waitUntil(3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val state = vm.uiState.value
            state.summary.monthLabel == initial.summary.monthLabel && state.availableMonths.size == 2
        }
        assertEquals(initial.summary.monthLabel, vm.uiState.value.summary.monthLabel)
    }

    @Test
    fun searchDirectionAndCategoryFilters_composeAndClearFiltersRestoresResults() {
        val vm = createMultiMonthViewModel()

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
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onPreviousMonthClick = vm::previousMonth,
                    onNextMonthClick = vm::nextMonth,
                    onSearchQueryChange = vm::setSearchQuery,
                    onSelectDirectionFilter = vm::setDirectionFilter,
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_next_month_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_category_FOOD_AND_DINING").performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf("SMS-NOV-1"),
            vm.uiState.value.filteredSettledActivity
                .map { it.sourceSmsId },
        )

        composeRule.onNodeWithTag("passbook_search_input").performTextInput("NoSuchMerchantXYZ")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settled_activity_empty_card").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_clear_filters_button").performClick()
        composeRule.waitForIdle()

        assertEquals(2, vm.uiState.value.filteredSettledActivity.size)
        composeRule.onNodeWithText("Swiggy", substring = true).assertIsDisplayed()
    }

    private fun createMultiMonthViewModel(): PassbookViewModel {
        val oct15 = 1_792_060_800_000L // 2026-10-15T10:40:00Z
        val nov12 = 1_794_480_000_000L // 2026-11-12T10:40:00Z
        val nov18 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-OCT-1",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.1200.00 on HDFC Bank A/c XX4821 at Amazon India on 15-10-2026 via UPI Ref 100001.",
                    timestampEpochMillis = oct15,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "SMS-NOV-1",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.450.00 on HDFC Bank A/c XX4821 at Swiggy on 12-11-2026 via UPI Ref 100002.",
                    timestampEpochMillis = nov12,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "SMS-NOV-2",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.1840.00 on HDFC Bank A/c XX4821 at BESCOM Electricity on 18-11-2026 via UPI Ref 100003.",
                    timestampEpochMillis = nov18,
                    category = "TRANSACTIONS",
                ),
            )
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(messages = messages, referenceTimeMillis = nov18 + 86_400_000L)
        }
        return vm
    }

    private fun txn(
        merchant: String,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
    ): FinancialTransaction =
        FinancialTransaction(
            id = "id-$merchant",
            sourceSmsId = "sms-$merchant",
            accountId = "acct-1",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state = state,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = 50_000L,
            occurredAtEpochMillis = 1_794_480_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )
}
