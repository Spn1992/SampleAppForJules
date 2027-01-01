package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.os.Build
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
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
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN131FinancialMonthStartDayTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val indiaZone = ZoneId.of("Asia/Kolkata")
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var originalLocale: Locale
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        app = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
        Locale.setDefault(originalLocale)
    }

    private fun istNoon(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(12, 0)
            .atZone(indiaZone)
            .toInstant()
            .toEpochMilli()

    private fun debitSms(
        id: String,
        amountRupees: String,
        merchant: String,
        occurredAtMillis: Long,
        rrn: String,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = "VM-HDFCBK",
            body = "Rs.$amountRupees debited from A/c XX4321 to $merchant via UPI. Ref $rrn. Avl Bal Rs.50,000.00.",
            timestampEpochMillis = occurredAtMillis,
        )

    private fun creditSms(
        id: String,
        amountRupees: String,
        sender: String,
        occurredAtMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = "VM-HDFCBK",
            body = "Rs.$amountRupees credited to A/c XX4321 from $sender via NEFT. Avl Bal Rs.1,50,000.00.",
            timestampEpochMillis = occurredAtMillis,
        )

    @Test
    fun roomLocalMetadataStore_persistsHydratesOnRestoreAndResetsTo1OnDataErasure() =
        runBlocking {
            val dao = database.appMetadataDao()
            val store1 = RoomPassbookLocalMetadataStore(app, dao, ioDispatcher = Dispatchers.Unconfined)
            assertEquals(1, store1.financialMonthStartDay.value)

            store1.setFinancialMonthStartDay(25)
            assertEquals(25, store1.financialMonthStartDay.value)
            assertEquals(
                "25",
                dao.getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY)?.metadataValue,
            )

            // Simulate backup restore / cold restart with a fresh store instance reading SQLCipher app_metadata
            val store2 = RoomPassbookLocalMetadataStore(app, dao, ioDispatcher = Dispatchers.Unconfined)
            assertEquals(25, store2.financialMonthStartDay.value)

            // Full data erasure clears key and resets to day 1
            store2.clearAll()
            assertEquals(1, store2.financialMonthStartDay.value)
            assertNull(dao.getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY))

            // Erasure notifier broadcast also resets live in-memory StateFlow
            store2.setFinancialMonthStartDay(15)
            assertEquals(15, store2.financialMonthStartDay.value)
            dao.deleteByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY)
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertEquals(1, store2.financialMonthStartDay.value)
        }

    @Suppress("LongMethod")
    @Test
    fun passbookViewModel_groupsCustomCycleTotalsAnalyticsBudgetsAndKeepsCalendarScopesUnchanged() =
        runBlocking {
            val localMetadataStore = InMemoryPassbookLocalMetadataStore()
            val budgetStore = InMemoryPassbookBudgetStore()
            val authManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) }
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = istNoon(2026, 12, 5),
                    financeAuthSessionManager = authManager,
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                    budgetStore = budgetStore,
                    localMetadataStore = localMetadataStore,
                ).also(viewModelTeardown::track)

            val messages =
                listOf(
                    // Previous cycle (25 Oct – 24 Nov 2026)
                    debitSms("sms_nov20", "500.00", "SWIGGY", istNoon(2026, 11, 20), "111122223331"),
                    // Active cycle (25 Nov – 24 Dec 2026)
                    creditSms("sms_nov25_sal", "50,000.00", "ACME SALARY", istNoon(2026, 11, 25)),
                    debitSms("sms_nov25", "1,200.00", "SWIGGY", istNoon(2026, 11, 25), "111122223332"),
                    debitSms("sms_dec05", "800.00", "ZOMATO", istNoon(2026, 12, 5), "111122223333"),
                )
            vm.ingestMessages(messages, referenceTimeMillis = istNoon(2026, 12, 5))

            // Default start day = 1: exact calendar month parity (Dec 2026 has only Rs.800)
            assertEquals(1, vm.uiState.value.financialMonthStartDay)
            assertNull(vm.uiState.value.activeFinancialCycleDateRange)
            assertEquals(YearMonth.of(2026, 12), vm.uiState.value.selectedYearMonth)
            assertEquals(80_000L, vm.uiState.value.activePeriodNetSpendPaise)
            assertEquals(
                "passbook_budget_alert_notified:2026-12:OVERALL",
                PassbookBudgetAlertKeys.notifiedLevelKey("2026-12", PassbookMonthlyBudgetEntity.SCOPE_OVERALL, 1),
            )

            // Switch to start day = 25: 25 Nov + 5 Dec land together in cycle 2026-11 (25 Nov – 24 Dec 2026)
            vm.setFinancialMonthStartDay(25)
            val cycleState = vm.uiState.value
            assertEquals(25, cycleState.financialMonthStartDay)
            assertEquals(YearMonth.of(2026, 11), cycleState.selectedYearMonth)
            assertEquals("25 Nov – 24 Dec 2026", cycleState.activeFinancialCycleDateRange)
            assertEquals(200_000L, cycleState.activePeriodNetSpendPaise) // ₹1,200 + ₹800
            assertEquals(5_000_000L, cycleState.activePeriodTotalIncomePaise) // ₹50,000 salary on Nov 25
            assertEquals(4_800_000L, cycleState.activePeriodNetCashflowPaise)

            // Spend trend & cashflow trend bucket by custom cycle (2026-10: ₹500, 2026-11: ₹2,000)
            val spendPoints = cycleState.spendTrendComparison.points.associateBy { it.yearMonth }
            assertEquals(50_000L, spendPoints[YearMonth.of(2026, 10)]?.spendPaise)
            assertEquals(200_000L, spendPoints[YearMonth.of(2026, 11)]?.spendPaise)

            val cashflowPoints = cycleState.cashflowTrendSummary.points.associateBy { it.yearMonth }
            assertEquals(5_000_000L, cashflowPoints[YearMonth.of(2026, 11)]?.incomePaise)
            assertEquals(200_000L, cashflowPoints[YearMonth.of(2026, 11)]?.spendPaise)

            // Recurring bill spread: ad-hoc SWIGGY orders 5 days apart (Nov 20 & Nov 25) have IRREGULAR cadence
            // and are excluded from recurring bills even when they span two custom cycles
            assertFalse(
                cycleState.recurringBillsSummary.items.any {
                    it.merchantKey == "swiggy"
                },
            )

            // Monthly budget evaluates against cycle 2026-11 spend (₹2,000 of ₹2,500 -> 80% WARNING_80)
            budgetStore.setBudget(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 250_000L,
            )
            val budgetProgress = vm.uiState.value.budgetSummary.overallProgress!!
            assertEquals(200_000L, budgetProgress.spentPaise)
            assertEquals(BudgetAlertLevel.WARNING_80, budgetProgress.alertLevel)
            assertEquals(
                "passbook_budget_alert_notified:2026-11:d25:OVERALL",
                PassbookBudgetAlertKeys.notifiedLevelKey("2026-11", PassbookMonthlyBudgetEntity.SCOPE_OVERALL, 25),
            )

            // Adjacent cycle navigation: previousMonth moves to 2026-10 (25 Oct – 24 Nov 2026, ₹500)
            assertTrue(vm.uiState.value.canNavigatePreviousMonth)
            vm.previousMonth()
            assertEquals(YearMonth.of(2026, 10), vm.uiState.value.selectedYearMonth)
            assertEquals("25 Oct – 24 Nov 2026", vm.uiState.value.activeFinancialCycleDateRange)
            assertEquals(50_000L, vm.uiState.value.activePeriodNetSpendPaise)

            // Quarter, Year, and CustomRange remain calendar-based
            vm.setPeriodScope(PassbookPeriodScope.Quarter(year = 2026, quarter = 4))
            assertEquals(250_000L, vm.uiState.value.activePeriodNetSpendPaise) // All Q4 (Nov 20 + Nov 25 + Dec 5)
            val q4Bounds = vm.uiState.value.activePeriodBounds
            assertEquals(
                LocalDate
                    .of(2026, 10, 1)
                    .atStartOfDay(indiaZone)
                    .toInstant()
                    .toEpochMilli() to
                    LocalDate
                        .of(2027, 1, 1)
                        .atStartOfDay(indiaZone)
                        .toInstant()
                        .toEpochMilli(),
                q4Bounds,
            )

            vm.setPeriodScope(PassbookPeriodScope.Year(year = 2026))
            assertEquals(250_000L, vm.uiState.value.activePeriodNetSpendPaise)
            vm.setCustomDateRange(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31))
            assertEquals(80_000L, vm.uiState.value.activePeriodNetSpendPaise)
        }

    @Test
    fun passbookScreen_userChangesStartDayTo25SeesCycleRangeAndNavigatesAdjacentCycle() {
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val authManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) }
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = istNoon(2026, 12, 5),
                financeAuthSessionManager = authManager,
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
                localMetadataStore = localMetadataStore,
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages =
                    listOf(
                        debitSms("sms_nov20", "500.00", "SWIGGY", istNoon(2026, 11, 20), "211122223331"),
                        debitSms("sms_nov25", "1,200.00", "SWIGGY", istNoon(2026, 11, 25), "211122223332"),
                        debitSms("sms_dec05", "800.00", "ZOMATO", istNoon(2026, 12, 5), "211122223333"),
                    ),
                referenceTimeMillis = istNoon(2026, 12, 5),
            )
        }

        composeRule.setContent {
            val uiState by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onPreviousMonthClick = vm::previousMonth,
                    onNextMonthClick = vm::nextMonth,
                    onSetFinancialMonthStartDay = vm::setFinancialMonthStartDay,
                )
            }
        }

        // Default start day = 1 shows calendar month header
        composeRule.onNodeWithTag("net_spend_title").assertTextContains("Dec 2026", substring = true)
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_cycle_start_day_chip").assertIsDisplayed().performClick()

        // Picker dialog opens; choose day 25 and apply
        composeRule.onNodeWithTag("passbook_cycle_start_day_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_cycle_day_25").performScrollTo().performClick()
        composeRule.onNodeWithTag("passbook_cycle_start_day_apply_btn").performClick()

        // Header updates to custom cycle range 25 Nov – 24 Dec 2026
        composeRule.onNodeWithTag("net_spend_title").assertTextContains("25 Nov – 24 Dec 2026", substring = true)

        // Navigate to previous cycle -> 25 Oct – 24 Nov 2026
        composeRule.onNodeWithTag("passbook_prev_month_btn").performClick()
        composeRule.onNodeWithTag("net_spend_title").assertTextContains("25 Oct – 24 Nov 2026", substring = true)
    }
}
