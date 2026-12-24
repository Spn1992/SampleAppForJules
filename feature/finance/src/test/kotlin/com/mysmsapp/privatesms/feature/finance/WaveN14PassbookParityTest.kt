package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class WaveN14PassbookParityTest {
    private val testDispatcher = StandardTestDispatcher()
    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
        minute: Int = 0,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, minute)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun bankAccount(
        id: String = "hdfc_4321",
        institution: String = "HDFC Bank",
        last4: String = "4321",
    ) = FinancialAccountRef(
        accountId = id,
        institution = institution,
        displayName = "$institution XX$last4",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = last4,
        reportedBalancePaise = 85_000_00L,
        availableCreditLimitPaise = null,
        lastSmsTimestampMillis = istEpoch(2026, 3, 10),
        lastSmsId = "sms_acc_$id",
    )

    private fun creditCardAccount(
        id: String,
        institution: String,
        last4: String,
        kind: AccountKind = AccountKind.RUPAY_CREDIT_CARD,
    ) = FinancialAccountRef(
        accountId = id,
        institution = institution,
        displayName = "$institution RuPay Credit Card XX$last4",
        accountKind = kind,
        last4 = last4,
        reportedBalancePaise = null,
        availableCreditLimitPaise = 100_000_00L,
        lastSmsTimestampMillis = istEpoch(2026, 3, 10),
        lastSmsId = "sms_cc_$id",
    )

    @Suppress("LongParameterList")
    private fun txn(
        id: String,
        amountPaise: Long,
        direction: TransactionDirection = TransactionDirection.DEBIT,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        merchant: String = "Swiggy",
        epochMillis: Long = istEpoch(2026, 3, 10),
        account: FinancialAccountRef = bankAccount(),
        sourceSmsId: String = "sms_$id",
    ) = FinancialTransaction(
        id = id,
        sourceSmsId = sourceSmsId,
        accountId = account.accountId,
        institution = account.institution,
        accountKind = account.accountKind,
        last4 = account.last4,
        state = state,
        merchantRaw = merchant,
        merchantNormalized = merchant,
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = epochMillis,
        paymentRail = PaymentRail.UPI,
        direction = direction,
    )

    private fun fakeReminderDao(flow: MutableStateFlow<List<ReminderWithSchedules>>): ReminderScheduleDao =
        Proxy.newProxyInstance(
            ReminderScheduleDao::class.java.classLoader,
            arrayOf(ReminderScheduleDao::class.java),
        ) { _, method, _ ->
            if (method.name == "observeNonDismissedRemindersWithSchedules") {
                flow
            } else {
                throw UnsupportedOperationException("Unexpected call: ${method.name}")
            }
        } as ReminderScheduleDao

    @Suppress("LongParameterList")
    private fun billReminder(
        id: String,
        title: String,
        dueEpochMillis: Long,
        amountPaise: Long? = 14_500_00L,
        providerName: String? = "HDFC Bank",
        referenceCode: String? = "Card XX8812",
        status: ReminderStatus = ReminderStatus.ACTIVE,
        type: ReminderType = ReminderType.BILL,
        sourceMessageId: Long? = null,
    ) = ReminderWithSchedules(
        reminder =
            ReminderEntity(
                reminderId = id,
                sourceMessageId = sourceMessageId,
                reminderType = type.name,
                title = title,
                eventEpochMillis = dueEpochMillis,
                providerName = providerName,
                referenceCode = referenceCode,
                amountPaise = amountPaise,
                status = status.name,
                createdAtEpochMillis = dueEpochMillis - 86_400_000L,
                updatedAtEpochMillis = dueEpochMillis - 86_400_000L,
            ),
        schedules = emptyList(),
    )

    // --- 1. Effective spend & annotation store ---

    @Test
    fun effectiveSpendPaise_handlesNormalExcludedSplitClampedAndNonDebit() {
        val debit = txn(id = "d1", amountPaise = 100_000L)
        assertEquals(100_000L, effectiveSpendPaise(debit, null))
        assertEquals(100_000L, effectiveSpendPaise(debit, TransactionAnnotation(transactionId = "d1", note = "Dinner")))

        // Excluded returns 0L even if personalSharePaise was also set
        assertEquals(
            0L,
            effectiveSpendPaise(
                debit,
                TransactionAnnotation(transactionId = "d1", excludedFromSpend = true, personalSharePaise = 50_000L),
            ),
        )

        // Personal share inside range
        assertEquals(
            35_000L,
            effectiveSpendPaise(
                debit,
                TransactionAnnotation(transactionId = "d1", personalSharePaise = 35_000L),
            ),
        )

        // Personal share clamped to 1..amountPaise; non-positive falls back to full amount
        assertEquals(
            100_000L,
            effectiveSpendPaise(
                debit,
                TransactionAnnotation(transactionId = "d1", personalSharePaise = 250_000L),
            ),
        )
        assertEquals(
            1L,
            effectiveSpendPaise(
                debit,
                TransactionAnnotation(transactionId = "d1", personalSharePaise = 1L),
            ),
        )
        assertEquals(
            100_000L,
            effectiveSpendPaise(
                debit,
                TransactionAnnotation(transactionId = "d1", personalSharePaise = 0L),
            ),
        )

        // Non-debit / internal transfer returns 0L
        val credit = txn(id = "c1", amountPaise = 100_000L, direction = TransactionDirection.CREDIT)
        assertEquals(0L, effectiveSpendPaise(credit, null))

        val transfer = txn(id = "t1", amountPaise = 100_000L, state = FinancialTransactionState.INTERNAL_TRANSFER)
        assertEquals(0L, effectiveSpendPaise(transfer, null))
    }

    @Test
    fun annotationCodecAndInMemoryStore_persistExclusionAndPersonalShare() =
        runTest {
            val store = InMemoryPassbookLocalMetadataStore()
            store.setAnnotation(
                transactionId = "txn_1",
                note = "",
                tags = emptyList(),
                excludedFromSpend = true,
                personalSharePaise = null,
            )
            store.setAnnotation(
                transactionId = "txn_2",
                note = "Shared cab",
                tags = listOf("travel"),
                excludedFromSpend = false,
                personalSharePaise = 25_000L,
            )

            val saved = store.annotations.value
            assertEquals(2, saved.size)
            assertTrue(saved.getValue("txn_1").excludedFromSpend)
            assertNull(saved.getValue("txn_1").personalSharePaise)
            assertFalse(saved.getValue("txn_2").excludedFromSpend)
            assertEquals(25_000L, saved.getValue("txn_2").personalSharePaise)

            val encoded = PassbookLocalMetadataCodec.encodeAnnotations(saved)
            val decoded = PassbookLocalMetadataCodec.decodeAnnotations(encoded)
            assertEquals(saved.keys, decoded.keys)
            assertTrue(decoded.getValue("txn_1").excludedFromSpend)
            assertEquals(25_000L, decoded.getValue("txn_2").personalSharePaise)

            // Clearing exclusion + note + tags + share deletes the entry
            store.setAnnotation(
                transactionId = "txn_1",
                note = "",
                tags = emptyList(),
                excludedFromSpend = false,
                personalSharePaise = null,
            )
            assertFalse(store.annotations.value.containsKey("txn_1"))
        }

    // --- 2. Income, cashflow, spend exclusion/split across scopes & cache invalidation ---

    private fun sampleIncomeAndSpendSmsCorpus(): List<PassbookSmsRecord> =
        listOf(
            // Jan 2026: Income 80,000 + Spend 20,000
            PassbookSmsRecord(
                smsId = "s_jan_inc",
                senderAddress = "AX-HDFCBK",
                body = "Rs.80000.00 credited to HDFC Bank A/c XX4321 for ACME SALARY. Avl Bal Rs.120000.00",
                timestampEpochMillis = istEpoch(2026, 1, 5),
            ),
            PassbookSmsRecord(
                smsId = "s_jan_exp",
                senderAddress = "AX-HDFCBK",
                body = "Rs.20000.00 spent on HDFC Bank A/c XX4321 at Swiggy via UPI. Avl Bal Rs.100000.00",
                timestampEpochMillis = istEpoch(2026, 1, 15),
            ),
            // Mar 2026: Income 100,000 + Refund 2,000 (excluded from income) + Spend 30,000 + Spend 10,000
            PassbookSmsRecord(
                smsId = "s_mar_inc",
                senderAddress = "AX-HDFCBK",
                body = "Rs.100000.00 credited to HDFC Bank A/c XX4321 for ACME SALARY. Avl Bal Rs.180000.00",
                timestampEpochMillis = istEpoch(2026, 3, 2),
            ),
            PassbookSmsRecord(
                smsId = "s_mar_ref",
                senderAddress = "AX-HDFCBK",
                body = "INR 2,000.00 credited to HDFC Bank A/c XX4321 from AMAZON REFUND. Avl Bal: INR 1,82,000.00.",
                timestampEpochMillis = istEpoch(2026, 3, 4),
            ),
            PassbookSmsRecord(
                smsId = "s_mar_exp1",
                senderAddress = "AX-HDFCBK",
                body = "Rs.30000.00 spent on HDFC Bank A/c XX4321 at Swiggy via UPI. Avl Bal Rs.152000.00",
                timestampEpochMillis = istEpoch(2026, 3, 10),
            ),
            PassbookSmsRecord(
                smsId = "s_mar_exp2",
                senderAddress = "AX-HDFCBK",
                body = "Rs.10000.00 spent on HDFC Bank A/c XX4321 at Zomato via UPI. Avl Bal Rs.142000.00",
                timestampEpochMillis = istEpoch(2026, 3, 18),
            ),
        )

    private suspend fun createSeededPassbookViewModel(): PassbookViewModel {
        val budgetStore = InMemoryPassbookBudgetStore()
        budgetStore.setBudget("OVERALL", "2026-03", 35_000_00L)
        return PassbookViewModel(
            initialReferenceTimeMillis = istEpoch(2026, 3, 25),
            engine = PassbookLedgerEngine(),
            repository = null,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            budgetStore = budgetStore,
            localMetadataStore = InMemoryPassbookLocalMetadataStore(),
        )
    }

    @Test
    fun passbookViewModel_computesIncomeAndCashflowAcrossMonthQuarterYearCustom() =
        runTest {
            val vm = createSeededPassbookViewModel()
            vm.ingestMessages(sampleIncomeAndSpendSmsCorpus(), referenceTimeMillis = istEpoch(2026, 3, 25))
            advanceUntilIdle()

            val monthState = vm.uiState.value
            assertEquals(100_000_00L, monthState.activePeriodTotalIncomePaise)
            assertEquals(1, monthState.derivedCache.periodTotals(monthState).settledIncomeCount)
            assertEquals(40_000_00L, monthState.activePeriodNetSpendPaise)
            assertEquals(60_000_00L, monthState.activePeriodNetCashflowPaise)
            assertEquals(40_000_00L, monthState.budgetSummary.overallProgress?.spentPaise)
            assertEquals(2, monthState.cashflowTrendSummary.points.size)

            vm.setPeriodScope(PassbookPeriodScope.Quarter(year = 2026, quarter = 1))
            advanceUntilIdle()
            val quarterState = vm.uiState.value
            assertEquals(180_000_00L, quarterState.activePeriodTotalIncomePaise)
            assertEquals(60_000_00L, quarterState.activePeriodNetSpendPaise)
            assertEquals(120_000_00L, quarterState.activePeriodNetCashflowPaise)

            vm.setPeriodScope(PassbookPeriodScope.Year(year = 2026))
            advanceUntilIdle()
            val yearState = vm.uiState.value
            assertEquals(180_000_00L, yearState.activePeriodTotalIncomePaise)
            assertEquals(60_000_00L, yearState.activePeriodNetSpendPaise)

            vm.setCustomDateRange(
                startDate = LocalDate.of(2026, 3, 1),
                endDate = LocalDate.of(2026, 3, 12),
            )
            advanceUntilIdle()
            val customState = vm.uiState.value
            assertEquals(100_000_00L, customState.activePeriodTotalIncomePaise)
            assertEquals(30_000_00L, customState.activePeriodNetSpendPaise)
            assertEquals(70_000_00L, customState.activePeriodNetCashflowPaise)
        }

    @Test
    fun passbookViewModel_invalidatesCachesAndPreservesOriginalTxnOnSpendAnnotation() =
        runTest {
            val vm = createSeededPassbookViewModel()
            vm.ingestMessages(sampleIncomeAndSpendSmsCorpus(), referenceTimeMillis = istEpoch(2026, 3, 25))
            advanceUntilIdle()

            val swiggyTxn =
                vm.uiState.value.summary.settledActivity
                    .first { it.sourceSmsId == "s_mar_exp1" }
            val zomatoTxn =
                vm.uiState.value.summary.settledActivity
                    .first { it.sourceSmsId == "s_mar_exp2" }

            vm.setTransactionAnnotation(
                transactionId = swiggyTxn.id,
                note = "",
                tags = emptyList(),
                excludedFromSpend = true,
                personalSharePaise = null,
            )
            vm.setTransactionAnnotation(
                transactionId = zomatoTxn.id,
                note = "Split",
                tags = emptyList(),
                excludedFromSpend = false,
                personalSharePaise = 4_000_00L,
            )
            advanceUntilIdle()

            val updated = vm.uiState.value
            assertEquals(4_000_00L, updated.activePeriodNetSpendPaise)
            assertEquals(96_000_00L, updated.activePeriodNetCashflowPaise)
            assertEquals(4_000_00L, updated.budgetSummary.overallProgress?.spentPaise)
            assertEquals(4_000_00L, updated.categoryTotalsPaise.values.sum())
            assertEquals(4_000_00L, updated.categorySpendBreakdown.sumOf { it.amountPaise })
            assertEquals(4_000_00L, updated.topMerchantSpends.sumOf { it.amountPaise })
            val marCashflowPoint = updated.cashflowTrendSummary.points.first { it.yearMonth == YearMonth.of(2026, 3) }
            assertEquals(4_000_00L, marCashflowPoint.spendPaise)
            assertEquals(96_000_00L, marCashflowPoint.netCashflowPaise)

            val rawSwiggy = updated.summary.settledActivity.first { it.id == swiggyTxn.id }
            assertEquals(30_000_00L, rawSwiggy.amountPaise)
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, rawSwiggy.state)
        }

    @Test
    fun cashflowTrendCalculator_respectsAccountFilterAndAnnotations() {
        val accA = bankAccount("hdfc_1111", "HDFC Bank", "1111")
        val accB = bankAccount("icici_2222", "ICICI Bank", "2222")
        val txns =
            listOf(
                txn(
                    "inc_a",
                    50_000_00L,
                    TransactionDirection.CREDIT,
                    merchant = "SALARY",
                    epochMillis = istEpoch(2026, 2, 1),
                    account = accA,
                ),
                txn(
                    "exp_a",
                    15_000_00L,
                    TransactionDirection.DEBIT,
                    merchant = "Swiggy",
                    epochMillis = istEpoch(2026, 2, 10),
                    account = accA,
                ),
                txn(
                    "inc_b",
                    20_000_00L,
                    TransactionDirection.CREDIT,
                    merchant = "FREELANCE",
                    epochMillis = istEpoch(2026, 2, 12),
                    account = accB,
                ),
            )

        val accountATrend =
            PassbookAnalyticsCalculator.computeCashflowTrend(
                settledActivity = txns,
                selectedYearMonth = YearMonth.of(2026, 2),
                selectedAccountId = "hdfc_1111",
                annotations = mapOf("exp_a" to TransactionAnnotation(transactionId = "exp_a", personalSharePaise = 5_000_00L)),
            )
        assertEquals(1, accountATrend.points.size)
        val point = accountATrend.points.single()
        assertEquals(50_000_00L, point.incomePaise)
        assertEquals(5_000_00L, point.spendPaise)
        assertEquals(45_000_00L, point.netCashflowPaise)
    }

    // --- 3. Credit card bill due matching & ViewModel observation ---

    private fun sampleCardBillReminders(): List<ReminderWithSchedules> =
        listOf(
            billReminder(
                id = "rem_later",
                title = "HDFC Credit Card Bill XX8812",
                dueEpochMillis = istEpoch(2026, 3, 25),
                amountPaise = 22_000_00L,
                providerName = "HDFC Bank",
                referenceCode = "Card XX8812",
            ),
            billReminder(
                id = "rem_earlier",
                title = "HDFC Credit Card Bill XX8812 Min Due Rs. 1,250.50",
                dueEpochMillis = istEpoch(2026, 3, 14),
                amountPaise = 14_500_00L,
                providerName = "HDFC Bank",
                referenceCode = "Card XX8812",
            ),
            billReminder(
                id = "rem_icici",
                title = "ICICI Credit Card Statement Due",
                dueEpochMillis = istEpoch(2026, 3, 18),
                amountPaise = 8_200_00L,
                providerName = "ICICI Bank",
                referenceCode = null,
                status = ReminderStatus.SUGGESTED,
            ),
            billReminder(
                id = "rem_completed",
                title = "HDFC Credit Card Bill XX8812",
                dueEpochMillis = istEpoch(2026, 3, 11),
                amountPaise = 99_999_00L,
                status = ReminderStatus.COMPLETED,
            ),
            billReminder(
                id = "rem_dismissed",
                title = "ICICI Credit Card Bill XX3344",
                dueEpochMillis = istEpoch(2026, 3, 11),
                amountPaise = 99_999_00L,
                status = ReminderStatus.DISMISSED,
            ),
        )

    @Test
    fun cardBillDueMatcher_matchesByLast4IssuerFallbackTieBreaksAndExtractsMinDue() {
        val hdfcCard = creditCardAccount("cc_hdfc_8812", "HDFC Bank", "8812")
        val iciciCard = creditCardAccount("cc_icici_3344", "ICICI Bank", "3344")
        val bankAcc = bankAccount("bank_4321", "HDFC Bank", "4321")
        val now = istEpoch(2026, 3, 10)

        val matched =
            PassbookCardBillDueMatcher.matchCardBills(
                accounts = listOf(hdfcCard, iciciCard, bankAcc),
                reminders = sampleCardBillReminders(),
            )

        assertEquals(2, matched.size)
        assertNull(matched[bankAcc.accountId])

        val hdfcDue = matched[hdfcCard.accountId]
        assertNotNull(hdfcDue)
        assertEquals("rem_earlier", hdfcDue!!.reminderId)
        assertEquals(14_500_00L, hdfcDue.totalDuePaise)
        assertEquals(1_250_50L, hdfcDue.minimumDuePaise)
        assertEquals(4L, PassbookCardBillDueMatcher.computeDueDaysDelta(hdfcDue.dueEpochMillis, now, istZone))

        val iciciDue = matched[iciciCard.accountId]
        assertNotNull(iciciDue)
        assertEquals("rem_icici", iciciDue!!.reminderId)
        assertEquals(8_200_00L, iciciDue.totalDuePaise)
        assertNull(iciciDue.minimumDuePaise)
        assertEquals(8L, PassbookCardBillDueMatcher.computeDueDaysDelta(iciciDue.dueEpochMillis, now, istZone))

        assertEquals(0L, PassbookCardBillDueMatcher.computeDueDaysDelta(istEpoch(2026, 3, 10, 23, 59), now, istZone))
        assertEquals(-2L, PassbookCardBillDueMatcher.computeDueDaysDelta(istEpoch(2026, 3, 8), now, istZone))
    }

    @Test
    fun passbookViewModel_observesReminderScheduleDaoAndPopulatesCardBillDueMap() =
        runTest {
            val remindersFlow =
                MutableStateFlow(
                    listOf(
                        billReminder(
                            id = "rem_hdfc_cc",
                            title = "HDFC RuPay Credit Card Bill XX9012 Min Due Rs. 500",
                            dueEpochMillis = istEpoch(2026, 3, 20),
                            amountPaise = 12_000_00L,
                            providerName = "HDFC Bank",
                            referenceCode = "Card XX9012",
                        ),
                    ),
                )
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = istEpoch(2026, 3, 10),
                    engine = PassbookLedgerEngine(),
                    repository = null,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    reminderScheduleDao = fakeReminderDao(remindersFlow),
                )

            vm.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "s_cc_1",
                        senderAddress = "AX-HDFCBK",
                        body =
                            "INR 1,200.00 spent on HDFC RuPay Credit Card XX9012 via UPI at Swiggy on 05-03-2026. " +
                                "Avl Credit Limit INR 98,800.00",
                        timestampEpochMillis = istEpoch(2026, 3, 5),
                    ),
                ),
                referenceTimeMillis = istEpoch(2026, 3, 10),
            )
            advanceUntilIdle()

            val dueMap = vm.uiState.value.cardBillDueByAccountId
            assertEquals(1, dueMap.size)
            val due = dueMap.values.single()
            assertEquals("rem_hdfc_cc", due.reminderId)
            assertEquals(12_000_00L, due.totalDuePaise)
            assertEquals(500_00L, due.minimumDuePaise)
        }
}
