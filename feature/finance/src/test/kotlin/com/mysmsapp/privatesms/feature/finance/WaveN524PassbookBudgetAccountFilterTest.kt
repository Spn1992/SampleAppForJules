package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN524PassbookBudgetAccountFilterTest {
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

    private fun createSeededViewModel(messages: List<PassbookSmsRecord>): PassbookViewModel {
        val budgetStore =
            RoomPassbookBudgetStore(
                dao = database.passbookMonthlyBudgetDao(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        PassbookBudgetStoreRegistry.register(context, budgetStore)
        val vm = PassbookViewModel(repository = repository, engine = engine, budgetStore = budgetStore).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = utcEpochN524(2026, 11, 20),
            )
        }
        return vm
    }

    private fun renderPassbook(vm: PassbookViewModel) {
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
                    onSetFinancialMonthStartDay = vm::setFinancialMonthStartDay,
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun multiAccountFilter_scopesOverallAndCategoryBudgetSpendAndRevertsWhenCleared() {
        val vm = createSeededViewModel(multiAccountCorpusN524())
        val diningKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 200_000L, monthOnly = false)
        vm.setBudgetForCategoryKey(categoryKey = diningKey, limitPaise = 150_000L, monthOnly = false)
        renderPassbook(vm)

        val hdfcId =
            vm.uiState.value.summary.accounts
                .first { it.last4 == "1234" }
                .accountId
        val iciciId =
            vm.uiState.value.summary.accounts
                .first { it.last4 == "5678" }
                .accountId

        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()

        val unfiltered = vm.uiState.value.budgetSummary
        assertEquals(220_000L, unfiltered.overallProgress?.spentPaise)
        assertEquals(BudgetAlertLevel.EXCEEDED_100, unfiltered.overallProgress?.alertLevel)
        assertEquals(160_000L, unfiltered.categoryProgresses.first { it.categoryKey == diningKey }.spentPaise)
        composeRule.onNodeWithText("₹2,200 of ₹2,000 · Over by ₹200", useUnmergedTree = true).assertIsDisplayed()

        vm.toggleAccountFilter(hdfcId)
        composeRule.waitForIdle()
        val hdfcBudget = vm.uiState.value.budgetSummary
        assertEquals(180_000L, hdfcBudget.overallProgress?.spentPaise)
        assertEquals(BudgetAlertLevel.WARNING_80, hdfcBudget.overallProgress?.alertLevel)
        assertEquals(120_000L, hdfcBudget.categoryProgresses.first { it.categoryKey == diningKey }.spentPaise)
        assertEquals(220_000L, vm.uiState.value.activePeriodNetSpendPaise)
        composeRule.onNodeWithText("₹1,800 of ₹2,000 · ₹200 left", useUnmergedTree = true).assertIsDisplayed()

        vm.toggleAccountFilter(iciciId)
        composeRule.waitForIdle()
        val iciciBudget = vm.uiState.value.budgetSummary
        assertEquals(40_000L, iciciBudget.overallProgress?.spentPaise)
        assertEquals(BudgetAlertLevel.NORMAL, iciciBudget.overallProgress?.alertLevel)
        assertEquals(40_000L, iciciBudget.categoryProgresses.first { it.categoryKey == diningKey }.spentPaise)
        composeRule.onNodeWithText("₹400 of ₹2,000 · ₹1,600 left", useUnmergedTree = true).assertIsDisplayed()

        vm.toggleAccountFilter(iciciId)
        composeRule.waitForIdle()
        assertNull(vm.uiState.value.selectedAccountId)
        assertEquals(
            220_000L,
            vm.uiState.value.budgetSummary.overallProgress
                ?.spentPaise,
        )
        assertEquals(
            BudgetAlertLevel.EXCEEDED_100,
            vm.uiState.value.budgetSummary.overallProgress
                ?.alertLevel,
        )
        composeRule.onNodeWithText("₹2,200 of ₹2,000 · Over by ₹200", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun zeroSpendAccountFilter_reportsZeroSpendAndNormalAlertLevel() {
        val vm = createSeededViewModel(multiAccountWithCreditOnlyAccountN524())
        vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 100_000L, monthOnly = false)

        val creditOnlyId =
            vm.uiState.value.summary.accounts
                .first { it.last4 == "9999" }
                .accountId
        assertEquals(
            180_000L,
            vm.uiState.value.budgetSummary.overallProgress
                ?.spentPaise,
        )
        assertEquals(
            BudgetAlertLevel.EXCEEDED_100,
            vm.uiState.value.budgetSummary.overallProgress
                ?.alertLevel,
        )

        vm.toggleAccountFilter(creditOnlyId)
        val filtered = vm.uiState.value.budgetSummary
        assertEquals(0L, filtered.overallProgress?.spentPaise)
        assertEquals(BudgetAlertLevel.NORMAL, filtered.overallProgress?.alertLevel)
        assertTrue(filtered.activeAlerts.isEmpty())
    }

    @Test
    fun linkedRefund_reducesAccountFilteredOverallAndCategoryBudgetSpend() {
        val vm = createSeededViewModel(multiAccountWithRefundCorpusN524())
        val diningKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 150_000L, monthOnly = false)
        vm.setBudgetForCategoryKey(categoryKey = diningKey, limitPaise = 100_000L, monthOnly = false)

        val txns = vm.uiState.value.summary.settledActivity
        val hdfcDebit = txns.first { it.sourceSmsId == "n524-hdfc-swiggy" }
        val hdfcRefund = txns.first { it.sourceSmsId == "n524-hdfc-refund" }
        val hdfcId = hdfcDebit.accountId
        val iciciId = txns.first { it.sourceSmsId == "n524-icici-swiggy" }.accountId

        vm.linkRefund(
            refundTransactionId = hdfcRefund.id,
            debitTransactionId = hdfcDebit.id,
            appliedAmountPaise = 30_000L,
        )

        vm.toggleAccountFilter(hdfcId)
        val hdfcBudget = vm.uiState.value.budgetSummary
        assertEquals(90_000L, hdfcBudget.overallProgress?.spentPaise)
        assertEquals(BudgetAlertLevel.NORMAL, hdfcBudget.overallProgress?.alertLevel)
        assertEquals(90_000L, hdfcBudget.categoryProgresses.first { it.categoryKey == diningKey }.spentPaise)

        vm.toggleAccountFilter(iciciId)
        assertEquals(
            50_000L,
            vm.uiState.value.budgetSummary.overallProgress
                ?.spentPaise,
        )

        vm.toggleAccountFilter(iciciId)
        assertEquals(
            140_000L,
            vm.uiState.value.budgetSummary.overallProgress
                ?.spentPaise,
        )
    }

    @Test
    fun excludedTransactionsAndInternalTransfers_notCountedInAccountFilteredBudget() {
        val hdfcExpense = sampleTxnN524("txn-hdfc-food", "acc-hdfc", 80_000L, "Swiggy")
        val hdfcExcluded = sampleTxnN524("txn-hdfc-excluded", "acc-hdfc", 60_000L, "Blinkit")
        val hdfcTransfer =
            sampleTxnN524(
                id = "txn-hdfc-transfer",
                accountId = "acc-hdfc",
                amountPaise = 500_000L,
                merchant = "HDFC Credit Card Bill",
                state = FinancialTransactionState.INTERNAL_TRANSFER,
            )
        val iciciExpense = sampleTxnN524("txn-icici-food", "acc-icici", 40_000L, "Zomato")
        val summary =
            sampleSummaryN524(
                netSpendPaise = 180_000L,
                settledActivity = listOf(hdfcExpense, hdfcExcluded, hdfcTransfer, iciciExpense),
            )
        val budget = PassbookBudgetConfig(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, "", 100_000L)
        val excludedAnnotation = TransactionAnnotation(transactionId = hdfcExcluded.id, excludedFromSpend = true)
        val hdfcState =
            PassbookUiState(
                messages = emptyList(),
                summary = summary,
                selectedAccountId = "acc-hdfc",
                budgetConfigs = listOf(budget),
                transactionAnnotations = mapOf(hdfcExcluded.id to excludedAnnotation),
            )

        assertEquals(80_000L, hdfcState.budgetSummary.overallProgress?.spentPaise)
        assertEquals(BudgetAlertLevel.WARNING_80, hdfcState.budgetSummary.overallProgress?.alertLevel)

        val allExcludedState =
            hdfcState.copy(
                transactionAnnotations =
                    hdfcState.transactionAnnotations +
                        (hdfcExpense.id to TransactionAnnotation(transactionId = hdfcExpense.id, excludedFromSpend = true)),
            )
        assertEquals(0L, allExcludedState.budgetSummary.overallProgress?.spentPaise)
        assertEquals(BudgetAlertLevel.NORMAL, allExcludedState.budgetSummary.overallProgress?.alertLevel)
    }

    @Test
    fun unfilteredSummaryOnlyState_preservesPeriodTotalsFallback() {
        val summaryOnly = sampleSummaryN524(netSpendPaise = 150_000L, settledActivity = emptyList())
        val budget =
            PassbookBudgetConfig(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "",
                limitPaise = 200_000L,
            )
        val unfiltered = PassbookUiState(messages = emptyList(), summary = summaryOnly, budgetConfigs = listOf(budget))
        assertNotNull(unfiltered.budgetSummary.overallProgress)
        assertEquals(150_000L, unfiltered.budgetSummary.overallProgress?.spentPaise)

        val filtered = unfiltered.copy(selectedAccountId = "acc-hdfc")
        assertEquals(0L, filtered.budgetSummary.overallProgress?.spentPaise)
        assertEquals(BudgetAlertLevel.NORMAL, filtered.budgetSummary.overallProgress?.alertLevel)
    }
}

private fun utcEpochN524(
    year: Int,
    month: Int,
    day: Int,
): Long =
    LocalDateTime
        .of(year, month, day, 12, 0)
        .toInstant(ZoneOffset.UTC)
        .toEpochMilli()

private fun multiAccountCorpusN524(): List<PassbookSmsRecord> =
    listOf(
        PassbookSmsRecord(
            smsId = "n524-hdfc-swiggy",
            senderAddress = "HDFCBK",
            body =
                "Rs.1,200.00 debited from A/c XX1234 to VPA swiggy@axisbank on 14-Nov-26. " +
                    "UPI Ref 631810009988. Avl Bal Rs.46,652.00.",
            timestampEpochMillis = utcEpochN524(2026, 11, 14),
        ),
        PassbookSmsRecord(
            smsId = "n524-hdfc-amazon",
            senderAddress = "HDFCBK",
            body =
                "Rs.600.00 debited from A/c XX1234 to VPA amazon@apl on 16-Nov-26. " +
                    "UPI Ref 632010007766. Avl Bal Rs.46,052.00.",
            timestampEpochMillis = utcEpochN524(2026, 11, 16),
        ),
        PassbookSmsRecord(
            smsId = "n524-icici-swiggy",
            senderAddress = "ICICIB",
            body =
                "Rs.400.00 debited from A/c XX5678 to VPA swiggy@axisbank on 18-Nov-26. " +
                    "UPI Ref 632210005544. Avl Bal Rs.22,000.00.",
            timestampEpochMillis = utcEpochN524(2026, 11, 18),
        ),
    )

private fun multiAccountWithCreditOnlyAccountN524(): List<PassbookSmsRecord> =
    listOf(
        PassbookSmsRecord(
            smsId = "n524-hdfc-expense",
            senderAddress = "HDFCBK",
            body =
                "Rs.1,800.00 debited from A/c XX1234 to VPA swiggy@axisbank on 14-Nov-26. " +
                    "UPI Ref 631810001122. Avl Bal Rs.46,000.00.",
            timestampEpochMillis = utcEpochN524(2026, 11, 14),
        ),
        PassbookSmsRecord(
            smsId = "n524-sbi-credit",
            senderAddress = "SBIINB",
            body =
                "Rs.5,000.00 credited to A/c XX9999 on 15-Nov-26 by NEFT salary. " +
                    "Avl Bal Rs.55,000.00.",
            timestampEpochMillis = utcEpochN524(2026, 11, 15),
        ),
    )

private fun multiAccountWithRefundCorpusN524(): List<PassbookSmsRecord> =
    listOf(
        PassbookSmsRecord(
            smsId = "n524-hdfc-swiggy",
            senderAddress = "HDFCBK",
            body =
                "Rs.1,200.00 debited from A/c XX1234 to VPA swiggy@axisbank on 14-Nov-26. " +
                    "UPI Ref 631810009911. Avl Bal Rs.46,652.00.",
            timestampEpochMillis = utcEpochN524(2026, 11, 14),
        ),
        PassbookSmsRecord(
            smsId = "n524-hdfc-refund",
            senderAddress = "HDFCBK",
            body =
                "Rs.300.00 credited to A/c XX1234 from VPA swiggy@axisbank on 15-Nov-26. " +
                    "UPI Ref 631910009922. Avl Bal Rs.46,952.00.",
            timestampEpochMillis = utcEpochN524(2026, 11, 15),
        ),
        PassbookSmsRecord(
            smsId = "n524-icici-swiggy",
            senderAddress = "ICICIB",
            body =
                "Rs.500.00 debited from A/c XX5678 to VPA swiggy@axisbank on 18-Nov-26. " +
                    "UPI Ref 632210009933. Avl Bal Rs.21,500.00.",
            timestampEpochMillis = utcEpochN524(2026, 11, 18),
        ),
    )

private fun sampleSummaryN524(
    netSpendPaise: Long,
    settledActivity: List<FinancialTransaction>,
): MonthlyPassbookSummary =
    MonthlyPassbookSummary(
        monthLabel = "Nov 2026",
        netSpendPaise = netSpendPaise,
        settledExpenseCount = settledActivity.count { it.countsTowardMonthlySpend },
        excludedInternalTransferPaise = 0L,
        excludedMandateCapPaise = 0L,
        expiredOptOutMandatePaise = 0L,
        supersededNoticeCount = 0,
        expiredNoticeCount = 0,
        accounts = emptyList(),
        openUpcomingMandates = emptyList(),
        expiredMandates = emptyList(),
        mandateRegistrations = emptyList(),
        settledActivity = settledActivity,
        allTransactions = settledActivity,
        syncedReminders = emptyList(),
        spendChartBuckets = emptyList(),
    )

private fun sampleTxnN524(
    id: String,
    accountId: String,
    amountPaise: Long,
    merchant: String,
    state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
): FinancialTransaction =
    FinancialTransaction(
        id = id,
        sourceSmsId = "sms-$id",
        accountId = accountId,
        institution = if (accountId == "acc-hdfc") "HDFC Bank" else "ICICI Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = if (accountId == "acc-hdfc") "1234" else "5678",
        state = state,
        merchantRaw = merchant,
        merchantNormalized = merchant.lowercase(),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = utcEpochN524(2026, 11, 15),
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
    )
