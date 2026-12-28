package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

@Suppress("LargeClass")
@OptIn(ExperimentalCoroutinesApi::class)
class WaveN705ForwardCashflowForecastTest {
    private val indiaZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 10,
        minute: Int = 0,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, minute)
            .atZone(indiaZone)
            .toInstant()
            .toEpochMilli()

    private fun account(
        id: String,
        kind: AccountKind,
        last4: String,
        balancePaise: Long?,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = id,
            institution = "Test Bank",
            displayName = "Test Bank ··$last4",
            accountKind = kind,
            last4 = last4,
            reportedBalancePaise = balancePaise,
            availableCreditLimitPaise = if (kind.isCreditCard) 10_000_000L else null,
            lastSmsTimestampMillis = istEpoch(2026, 11, 28),
            lastSmsId = "sms_$id",
        )

    @Suppress("LongParameterList")
    private fun mandate(
        id: String,
        merchant: String,
        amountPaise: Long,
        dueEpochMillis: Long,
        accountId: String = "bank_hdfc",
        last4: String = "4321",
        status: MandateLifecycleStatus = MandateLifecycleStatus.OPEN,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            state = FinancialTransactionState.UPCOMING_MANDATE,
            direction = TransactionDirection.DEBIT,
            amountPaise = amountPaise,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            occurredAtEpochMillis = dueEpochMillis - 86_400_000L,
            scheduledDebitEpochMillis = dueEpochMillis,
            mandateStatus = status,
        )

    @Suppress("LongParameterList")
    private fun recurringItem(
        merchantKey: String,
        merchantDisplay: String,
        amountPaise: Long,
        cadence: PassbookRecurringCadence,
        projectedNextEpochMillis: Long?,
        accountId: String = "bank_hdfc",
        accountLast4: String = "4321",
        lifecycleState: PassbookCommitmentLifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
        remainingInstallments: Int? = null,
    ): PassbookRecurringBillItem =
        PassbookRecurringBillItem(
            merchantKey = merchantKey,
            merchantDisplayName = merchantDisplay,
            amountPaise = amountPaise,
            category = PassbookExpenseCategory.SUBSCRIPTIONS,
            status = PassbookRecurringBillStatus.UPCOMING,
            dateEpochMillis = projectedNextEpochMillis ?: istEpoch(2026, 11, 1),
            accountLast4 = accountLast4,
            cadence = cadence,
            lifecycleState = lifecycleState,
            projectedNextDebitEpochMillis = projectedNextEpochMillis,
            remainingInstallments = remainingInstallments,
            accountId = accountId,
        )

    @Suppress("LongParameterList")
    private fun incomeCredit(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long,
        accountId: String = "bank_hdfc",
        last4: String = "4321",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            state = FinancialTransactionState.POSTED_EXPENSE,
            direction = TransactionDirection.CREDIT,
            amountPaise = amountPaise,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            paymentRail = PaymentRail.NEFT,
            occurredAtEpochMillis = occurredAtEpochMillis,
        )

    private fun cardDue(
        accountId: String,
        totalDuePaise: Long,
        dueEpochMillis: Long,
        last4: String = "9012",
    ): CardBillDueSummary =
        CardBillDueSummary(
            accountId = accountId,
            reminderId = "rem_$accountId",
            totalDuePaise = totalDuePaise,
            dueEpochMillis = dueEpochMillis,
            providerName = "HDFC Card",
            maskedLast4 = last4,
        )

    @Test
    fun `expands monthly quarterly annual and irregular commitments across 30d 60d and 90d horizons`() {
        val refTime = istEpoch(2026, 11, 30)
        val accounts = listOf(account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 5_000_000L))
        val recurring =
            listOf(
                // Monthly on 5th: Dec 5 (30d), Jan 5 (60d), Feb 5 (90d)
                recurringItem("netflix", "Netflix", 64_900L, PassbookRecurringCadence.MONTHLY, istEpoch(2026, 12, 5)),
                // Monthly EMI with only 2 remaining installments: Dec 10, Jan 10 (NOT Feb 10)
                recurringItem(
                    "car emi",
                    "Car EMI",
                    1_000_000L,
                    PassbookRecurringCadence.MONTHLY,
                    istEpoch(2026, 12, 10),
                    remainingInstallments = 2,
                ),
                // Quarterly due Jan 15 (falls in 60d & 90d, not 30d)
                recurringItem("insurance", "Insurance", 500_000L, PassbookRecurringCadence.QUARTERLY, istEpoch(2027, 1, 15)),
                // Annual due Feb 10 (falls in 90d only)
                recurringItem("domain", "Domain Renewal", 200_000L, PassbookRecurringCadence.ANNUAL, istEpoch(2027, 2, 10)),
                // Irregular due Dec 18 (single occurrence only)
                recurringItem("water", "Water Bill", 50_000L, PassbookRecurringCadence.IRREGULAR, istEpoch(2026, 12, 18)),
                // Paused commitment must be excluded
                recurringItem(
                    "gym",
                    "Gym",
                    300_000L,
                    PassbookRecurringCadence.MONTHLY,
                    istEpoch(2026, 12, 12),
                    lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
                ),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    recurringBills = recurring,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        val f30 = forecast.forecastFor(PassbookForecastHorizon.DAYS_30, includeRecurringIncome = false)
        val f60 = forecast.forecastFor(PassbookForecastHorizon.DAYS_60, includeRecurringIncome = false)
        val f90 = forecast.forecastFor(PassbookForecastHorizon.DAYS_90, includeRecurringIncome = false)

        // 30d: Netflix (64,900) + Car EMI (1,000,000) + Water (50,000) = 1,114,900
        assertEquals(3, f30.billCount)
        assertEquals(1_114_900L, f30.totalProjectedBillsPaise)
        assertEquals(5_000_000L - 1_114_900L, f30.endingLiquidBalancePaise)
        assertEquals(3_885_100L, forecast.safeToSpend30dPaise)

        // 60d: + Netflix Jan 5 (64,900) + Car EMI Jan 10 (1,000,000) + Insurance Jan 15 (500,000) = 2,679,800
        assertEquals(6, f60.billCount)
        assertEquals(2_679_800L, f60.totalProjectedBillsPaise)
        assertEquals(5_000_000L - 2_679_800L, f60.endingLiquidBalancePaise)

        // 90d: + Netflix Feb 5 (64,900) + Domain Feb 10 (200,000) (Car EMI capped at 2!) = 2,944,700
        assertEquals(8, f90.billCount)
        assertEquals(2_944_700L, f90.totalProjectedBillsPaise)
        assertEquals(5_000_000L - 2_944_700L, f90.endingLiquidBalancePaise)
        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2027, 1), YearMonth.of(2027, 2)), f90.monthlyPoints.map { it.yearMonth })
    }

    @Test
    fun `deduplicates recurring commitment against open AutoPay mandate on same due date while keeping future months`() {
        val refTime = istEpoch(2026, 11, 30)
        val dec5 = istEpoch(2026, 12, 5)
        val accounts = listOf(account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 2_000_000L))
        val openMandates =
            listOf(
                mandate(
                    id = "m_netflix",
                    merchant = "Netflix India",
                    amountPaise = 64_900L,
                    dueEpochMillis = dec5,
                ),
            )
        val recurring =
            listOf(
                recurringItem(
                    merchantKey = "netflix",
                    merchantDisplay = "Netflix",
                    amountPaise = 64_900L,
                    cadence = PassbookRecurringCadence.MONTHLY,
                    projectedNextEpochMillis = dec5,
                ),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    openUpcomingMandates = openMandates,
                    recurringBills = recurring,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        val f30 = forecast.forecastFor(PassbookForecastHorizon.DAYS_30, includeRecurringIncome = false)
        assertEquals(1, f30.billCount)
        assertEquals(PassbookCalendarBillSource.UPCOMING_MANDATE, f30.bills.single().source)
        assertEquals(64_900L, f30.totalProjectedBillsPaise)

        // 60d should keep the mandate on Dec 5 and expand the recurring commitment on Jan 5 (no double-count on Dec 5)
        val f60 = forecast.forecastFor(PassbookForecastHorizon.DAYS_60, includeRecurringIncome = false)
        assertEquals(2, f60.billCount)
        assertEquals(129_800L, f60.totalProjectedBillsPaise)
        assertEquals(
            listOf(LocalDate.of(2026, 12, 5), LocalDate.of(2027, 1, 5)),
            f60.bills.map { it.dueDate },
        )
    }

    @Test
    fun `detects 30-day safe-to-spend shortfall when card dues and mandates exceed liquid balance`() {
        val refTime = istEpoch(2026, 11, 30)
        val accounts =
            listOf(
                account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 1_000_000L),
                account("card_hdfc", AccountKind.CREDIT_CARD, "9012", null),
            )
        val dues = mapOf("card_hdfc" to cardDue("card_hdfc", 900_000L, istEpoch(2026, 12, 10)))
        val openMandates = listOf(mandate("m1", "Airtel", 350_000L, istEpoch(2026, 12, 15)))

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    openUpcomingMandates = openMandates,
                    cardBillDueByAccountId = dues,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        assertEquals(1_250_000L, forecast.upcoming30dObligationsPaise)
        assertEquals(-250_000L, forecast.safeToSpend30dPaise)
        assertTrue(forecast.hasSafeToSpendShortfall)
        assertTrue(forecast.billsOnly30d.hasShortfall)

        val liquidSummary =
            computeLiquidPositionSummary(
                accounts = accounts,
                hiddenAccountIds = emptySet(),
                cardBillDueByAccountId = dues,
                upcoming30dObligationsPaise = forecast.upcoming30dObligationsPaise,
                upcoming30dObligationCount = forecast.upcoming30dObligationCount,
            )
        assertEquals(-250_000L, liquidSummary.safeToSpend30dPaise)
        assertTrue(liquidSummary.hasSafeToSpendShortfall)
    }

    @Test
    fun `respects selectedAccountId and hiddenAccountIds for starting liquid balance and projected obligations`() {
        val refTime = istEpoch(2026, 11, 30)
        val accounts =
            listOf(
                account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 2_000_000L),
                account("bank_sbi", AccountKind.BANK_ACCOUNT, "7788", 1_500_000L),
                account("bank_hidden", AccountKind.BANK_ACCOUNT, "9999", 9_000_000L),
            )
        val mandates =
            listOf(
                mandate("m_hdfc", "Netflix", 100_000L, istEpoch(2026, 12, 5), accountId = "bank_hdfc", last4 = "4321"),
                mandate("m_sbi", "Spotify", 50_000L, istEpoch(2026, 12, 6), accountId = "bank_sbi", last4 = "7788"),
                mandate("m_hidden", "HiddenBill", 500_000L, istEpoch(2026, 12, 7), accountId = "bank_hidden", last4 = "9999"),
            )

        // All visible accounts (excludes bank_hidden)
        val allVisible =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    hiddenAccountIds = setOf("bank_hidden"),
                    openUpcomingMandates = mandates,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )
        assertEquals(3_500_000L, allVisible.startingLiquidBalancePaise)
        assertEquals(150_000L, allVisible.upcoming30dObligationsPaise)
        assertEquals(3_350_000L, allVisible.safeToSpend30dPaise)

        // Filtered to bank_sbi only
        val sbiOnly =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    hiddenAccountIds = setOf("bank_hidden"),
                    selectedAccountId = "bank_sbi",
                    openUpcomingMandates = mandates,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )
        assertEquals(1_500_000L, sbiOnly.startingLiquidBalancePaise)
        assertEquals(50_000L, sbiOnly.upcoming30dObligationsPaise)
        assertEquals(1_450_000L, sbiOnly.safeToSpend30dPaise)
    }

    @Test
    fun `infers recurring income baseline optionally while defaulting bills-only mode to zero income`() {
        val refTime = istEpoch(2026, 11, 30)
        val accounts = listOf(account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 1_000_000L))
        val settledIncome =
            listOf(
                incomeCredit("inc_sep", "Employer Salary", 8_000_000L, istEpoch(2026, 9, 30)),
                incomeCredit("inc_oct", "Employer Salary", 8_500_000L, istEpoch(2026, 10, 30)),
                incomeCredit("inc_nov", "Employer Salary", 8_200_000L, istEpoch(2026, 11, 29)),
                // Excluded refund credit must be ignored
                incomeCredit("inc_refund", "Refund Credit", 2_000_000L, istEpoch(2026, 11, 20)),
            )
        val recurring =
            listOf(
                recurringItem("rent", "House Rent", 2_500_000L, PassbookRecurringCadence.MONTHLY, istEpoch(2026, 12, 5)),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    recurringBills = recurring,
                    settledActivity = settledIncome,
                    excludedIncomeSmsIds = setOf("sms_inc_refund"),
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        // Median of [8_000_000, 8_200_000, 8_500_000] = 8_200_000
        assertTrue(forecast.hasInferredIncomeBaseline)
        assertEquals(8_200_000L, forecast.inferredMonthlyIncomePaise)
        assertEquals(3, forecast.inferredIncomeMonthCount)

        // Bills-only 30d ignores income
        val billsOnly30 = forecast.forecastFor(PassbookForecastHorizon.DAYS_30, includeRecurringIncome = false)
        assertEquals(0L, billsOnly30.totalProjectedIncomePaise)
        assertEquals(2_500_000L, billsOnly30.totalProjectedBillsPaise)
        assertEquals(-1_500_000L, billsOnly30.endingLiquidBalancePaise)
        assertTrue(billsOnly30.hasShortfall)

        // With-income 30d adds 1 month of inferred income (Dec 2026, since Nov already settled)
        val withIncome30 = forecast.forecastFor(PassbookForecastHorizon.DAYS_30, includeRecurringIncome = true)
        assertEquals(8_200_000L, withIncome30.totalProjectedIncomePaise)
        assertEquals(5_700_000L, withIncome30.netCashflowPaise)
        assertEquals(6_700_000L, withIncome30.endingLiquidBalancePaise)
        assertFalse(withIncome30.hasShortfall)

        // With-income 90d adds 3 months of inferred income
        val withIncome90 = forecast.forecastFor(PassbookForecastHorizon.DAYS_90, includeRecurringIncome = true)
        assertEquals(24_600_000L, withIncome90.totalProjectedIncomePaise)
        assertEquals(7_500_000L, withIncome90.totalProjectedBillsPaise)
        assertEquals(18_100_000L, withIncome90.endingLiquidBalancePaise)
    }

    @Test
    fun `PassbookViewModel caches forwardCashflowSummary and respects lock and tab gating`() =
        runTest(mainDispatcher) {
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val authSession =
                FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    setFinanceLockEnabled(true)
                    lockSession()
                }
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = istEpoch(2026, 3, 20),
                    financeAuthSessionManager = authSession,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )
            vm.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        "sms-1",
                        "AD-HDFCBK",
                        "Rs 649.00 debited for NETFLIX on HDFC Bank A/C *1234. Avl Bal Rs 25,000.00",
                        istEpoch(2026, 2, 10),
                    ),
                    PassbookSmsRecord(
                        "sms-2",
                        "AD-HDFCBK",
                        "Rs 649.00 debited for NETFLIX on HDFC Bank A/C *1234. Avl Bal Rs 24,351.00",
                        istEpoch(2026, 3, 10),
                    ),
                ),
                referenceTimeMillis = istEpoch(2026, 3, 20),
            )
            advanceUntilIdle()

            val cache = vm.uiState.value.derivedCache
            assertTrue(vm.uiState.value.isFinanceLocked)
            assertEquals(0, cache.forwardCashflowSummaryComputeCount.get())
            assertNull(
                vm.uiState.value.precomputedAnalytics
                    ?.forwardCashflowSummary,
            )

            authSession.unlockWithBiometricSuccess()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isFinanceLocked)
            val countAfterUnlock = cache.forwardCashflowSummaryComputeCount.get()
            assertTrue("Expected forwardCashflowSummary computed on Overview after unlock", countAfterUnlock >= 1)
            assertEquals(0, cache.recurringBillsSummaryComputeCount.get())

            // Toggling hideBalances must NOT recompute forwardCashflowSummary
            vm.toggleHideBalances()
            advanceUntilIdle()
            assertEquals(countAfterUnlock, cache.forwardCashflowSummaryComputeCount.get())

            // Switching to BUDGETS_AND_BILLS must NOT recompute forwardCashflowSummary
            vm.selectTab(PassbookTab.BUDGETS_AND_BILLS)
            advanceUntilIdle()
            assertEquals(countAfterUnlock, cache.forwardCashflowSummaryComputeCount.get())
        }

    @Test
    fun `includes overdue card bills in all horizons and keeps safe-to-spend at or below net liquid position`() {
        val refTime = istEpoch(2026, 12, 5)
        val accounts =
            listOf(
                account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 1_000_000L),
                account("card_overdue", AccountKind.CREDIT_CARD, "9012", null),
                account("card_far", AccountKind.CREDIT_CARD, "3456", null),
            )
        val dues =
            mapOf(
                "card_overdue" to cardDue("card_overdue", 400_000L, istEpoch(2026, 12, 1), last4 = "9012"),
                "card_far" to cardDue("card_far", 250_000L, istEpoch(2027, 3, 20), last4 = "3456"),
            )
        val mandates = listOf(mandate("m_upcoming", "Airtel", 150_000L, istEpoch(2026, 12, 15)))

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    openUpcomingMandates = mandates,
                    cardBillDueByAccountId = dues,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        for (horizon in PassbookForecastHorizon.entries) {
            val h = forecast.forecastFor(horizon, includeRecurringIncome = false)
            assertEquals(2, h.billCount)
            assertEquals(550_000L, h.totalProjectedBillsPaise)
            assertEquals(400_000L, h.overdueBillsPaise)
            assertEquals(1, h.overdueBillCount)
            assertTrue(h.hasOverdueBills)
            assertEquals(450_000L, h.endingLiquidBalancePaise)
        }
        assertEquals(400_000L, forecast.overdueBillsPaise)
        assertEquals(1, forecast.overdueBillCount)
        assertEquals(450_000L, forecast.safeToSpend30dPaise)

        val overdueOnlyAccounts = accounts.take(2)
        val overdueOnlyDues = mapOf("card_overdue" to dues.getValue("card_overdue"))
        val liquidSummary =
            computeLiquidPositionSummary(
                accounts = overdueOnlyAccounts,
                hiddenAccountIds = emptySet(),
                cardBillDueByAccountId = overdueOnlyDues,
                upcoming30dObligationsPaise = forecast.upcoming30dObligationsPaise,
                upcoming30dObligationCount = forecast.upcoming30dObligationCount,
                overdueBillsPaise = forecast.overdueBillsPaise,
                overdueBillCount = forecast.overdueBillCount,
            )
        assertEquals(600_000L, liquidSummary.netLiquidPositionPaise)
        assertEquals(450_000L, liquidSummary.safeToSpend30dPaise)
        assertEquals(400_000L, liquidSummary.overdueBillsPaise)
        assertEquals(1, liquidSummary.overdueBillCount)
        assertTrue(liquidSummary.safeToSpend30dPaise!! <= liquidSummary.netLiquidPositionPaise!!)
    }

    @Test
    fun `includes overdue open mandates while excluding non-open and beyond-90d mandates`() {
        val refTime = istEpoch(2026, 12, 5)
        val accounts = listOf(account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 1_000_000L))
        val mandates =
            listOf(
                mandate("m_open_overdue", "Netflix", 120_000L, istEpoch(2026, 12, 2), status = MandateLifecycleStatus.OPEN),
                mandate("m_superseded", "Spotify", 200_000L, istEpoch(2026, 12, 2), status = MandateLifecycleStatus.SUPERSEDED),
                mandate("m_expired", "Prime", 300_000L, istEpoch(2026, 12, 1), status = MandateLifecycleStatus.EXPIRED),
                mandate("m_far", "AnnualPlan", 400_000L, istEpoch(2027, 3, 25), status = MandateLifecycleStatus.OPEN),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    openUpcomingMandates = mandates,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        for (horizon in PassbookForecastHorizon.entries) {
            val h = forecast.forecastFor(horizon, includeRecurringIncome = false)
            assertEquals(1, h.billCount)
            assertEquals(120_000L, h.totalProjectedBillsPaise)
            assertEquals(120_000L, h.overdueBillsPaise)
            assertEquals(1, h.overdueBillCount)
            assertTrue(h.bills.single().isOverdue)
            assertFalse(h.isEmpty)
            assertTrue(h.monthlyPoints.isEmpty())
            assertEquals(880_000L, h.endingLiquidBalancePaise)
        }
        assertEquals(880_000L, forecast.safeToSpend30dPaise)
    }

    @Test
    fun `tracks prior-month overdue bills separately and deducts them before first monthly row`() {
        val refTime = istEpoch(2026, 12, 2)
        val accounts =
            listOf(
                account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 2_000_000L),
                account("card_hdfc", AccountKind.CREDIT_CARD, "9012", null),
            )
        val dues = mapOf("card_hdfc" to cardDue("card_hdfc", 300_000L, istEpoch(2026, 11, 25)))
        val mandates =
            listOf(
                mandate("m_prev_overdue", "Rent", 100_000L, istEpoch(2026, 11, 28)),
                mandate("m_curr_month", "Broadband", 50_000L, istEpoch(2026, 12, 10)),
                mandate("m_next_month", "Power", 75_000L, istEpoch(2027, 1, 5)),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    openUpcomingMandates = mandates,
                    cardBillDueByAccountId = dues,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        val f60 = forecast.forecastFor(PassbookForecastHorizon.DAYS_60, includeRecurringIncome = false)
        assertEquals(400_000L, f60.overdueBillsPaise)
        assertEquals(2, f60.overdueBillCount)
        assertEquals(525_000L, f60.totalProjectedBillsPaise)
        assertEquals(4, f60.billCount)
        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2027, 1)), f60.monthlyPoints.map { it.yearMonth })
        // Dec 2026 row holds only upcoming Dec bills (50,000), while running balance starts after 400,000 overdue deduction
        assertEquals(50_000L, f60.monthlyPoints[0].projectedBillsPaise)
        assertEquals(1, f60.monthlyPoints[0].billCount)
        assertEquals(1_550_000L, f60.monthlyPoints[0].endingLiquidBalancePaise)
        assertEquals(75_000L, f60.monthlyPoints[1].projectedBillsPaise)
        assertEquals(1_475_000L, f60.monthlyPoints[1].endingLiquidBalancePaise)
        assertEquals(1_475_000L, f60.endingLiquidBalancePaise)
        assertEquals(
            listOf(
                LocalDate.of(2026, 11, 25),
                LocalDate.of(2026, 11, 28),
                LocalDate.of(2026, 12, 10),
                LocalDate.of(2027, 1, 5),
            ),
            f60.bills.map { it.dueDate },
        )
        assertEquals(listOf(true, true, false, false), f60.bills.map { it.isOverdue })
    }

    @Test
    fun `matches net liquid position and safe-to-spend when only an overdue credit card bill exists`() {
        val refTime = istEpoch(2026, 12, 5)
        val accounts =
            listOf(
                account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 5_000_000L),
                account("card_hdfc", AccountKind.CREDIT_CARD, "9012", null),
            )
        val dues = mapOf("card_hdfc" to cardDue("card_hdfc", 2_000_000L, istEpoch(2026, 12, 2)))

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    cardBillDueByAccountId = dues,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        val f30 = forecast.billsOnly30d
        assertFalse(f30.isEmpty)
        assertTrue(f30.monthlyPoints.isEmpty())
        assertEquals(2_000_000L, f30.overdueBillsPaise)
        assertEquals(1, f30.overdueBillCount)
        assertEquals(2_000_000L, f30.totalProjectedBillsPaise)
        assertEquals(3_000_000L, f30.endingLiquidBalancePaise)

        val liquidSummary =
            computeLiquidPositionSummary(
                accounts = accounts,
                hiddenAccountIds = emptySet(),
                cardBillDueByAccountId = dues,
                upcoming30dObligationsPaise = forecast.upcoming30dObligationsPaise,
                upcoming30dObligationCount = forecast.upcoming30dObligationCount,
                overdueBillsPaise = forecast.overdueBillsPaise,
                overdueBillCount = forecast.overdueBillCount,
            )
        assertEquals(3_000_000L, liquidSummary.netLiquidPositionPaise)
        assertEquals(3_000_000L, liquidSummary.safeToSpend30dPaise)
        assertEquals(2_000_000L, liquidSummary.overdueBillsPaise)
        assertEquals(1, liquidSummary.overdueBillCount)
    }

    @Test
    fun `deduplicates early-morning IST recurring debit against open AutoPay mandate on same calendar day`() {
        val refTime = istEpoch(2026, 3, 25)
        val mar1EarlyIst = istEpoch(2026, 3, 1, hour = 0, minute = 30)
        val projectedApr1 =
            PassbookRecurringCommitmentsEngine.projectNextDebitEpochMillis(
                lastDebitEpochMillis = mar1EarlyIst,
                cadence = PassbookRecurringCadence.MONTHLY,
            )
        val apr1MandateDue = istEpoch(2026, 4, 1, hour = 1, minute = 0)
        val accounts = listOf(account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 2_000_000L))
        val openMandates =
            listOf(
                mandate(
                    id = "m_netflix_apr",
                    merchant = "Netflix",
                    amountPaise = 64_900L,
                    dueEpochMillis = apr1MandateDue,
                ),
            )
        val recurring =
            listOf(
                recurringItem(
                    merchantKey = "netflix",
                    merchantDisplay = "Netflix",
                    amountPaise = 64_900L,
                    cadence = PassbookRecurringCadence.MONTHLY,
                    projectedNextEpochMillis = projectedApr1,
                ),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = accounts,
                    openUpcomingMandates = openMandates,
                    recurringBills = recurring,
                    referenceTimeMillis = refTime,
                    zoneId = indiaZone,
                ),
            )

        val f30 = forecast.forecastFor(PassbookForecastHorizon.DAYS_30, includeRecurringIncome = false)
        assertEquals(1, f30.billCount)
        assertEquals(PassbookCalendarBillSource.UPCOMING_MANDATE, f30.bills.single().source)
        assertEquals(LocalDate.of(2026, 4, 1), f30.bills.single().dueDate)
        assertEquals(64_900L, f30.totalProjectedBillsPaise)

        val f60 = forecast.forecastFor(PassbookForecastHorizon.DAYS_60, includeRecurringIncome = false)
        assertEquals(2, f60.billCount)
        assertEquals(129_800L, f60.totalProjectedBillsPaise)
        assertEquals(
            listOf(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 5, 1)),
            f60.bills.map { it.dueDate },
        )
    }

    @Test
    fun `anchors month-end recurring expansion to firstDueDate so Jan 31 recovers on Mar 31`() {
        val dates =
            PassbookForwardCashflowCalculator.expandRecurringDatesInWindow(
                firstDueDate = LocalDate.of(2026, 1, 31),
                cadence = PassbookRecurringCadence.MONTHLY,
                remainingInstallments = null,
                today = LocalDate.of(2026, 1, 31),
                windowEnd = LocalDate.of(2026, 5, 1),
            )

        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 31),
                LocalDate.of(2026, 2, 28),
                LocalDate.of(2026, 3, 31),
                LocalDate.of(2026, 4, 30),
            ),
            dates,
        )
    }

    @Test
    fun `preserves finite remainingInstallments when firstDueDate precedes today and caps stale daily loops`() {
        val upcomingEmiDates =
            PassbookForwardCashflowCalculator.expandRecurringDatesInWindow(
                firstDueDate = LocalDate.of(2026, 1, 5),
                cadence = PassbookRecurringCadence.MONTHLY,
                remainingInstallments = 2,
                today = LocalDate.of(2026, 2, 1),
                windowEnd = LocalDate.of(2026, 5, 2),
            )
        assertEquals(
            listOf(LocalDate.of(2026, 2, 5), LocalDate.of(2026, 3, 5)),
            upcomingEmiDates,
        )

        val staleDailyDates =
            PassbookForwardCashflowCalculator.expandRecurringDatesInWindow(
                firstDueDate = LocalDate.of(2000, 1, 1),
                cadence = PassbookRecurringCadence.DAILY,
                remainingInstallments = null,
                today = LocalDate.of(2026, 12, 1),
                windowEnd = LocalDate.of(2027, 3, 1),
            )
        assertTrue(staleDailyDates.isEmpty())
    }
}
