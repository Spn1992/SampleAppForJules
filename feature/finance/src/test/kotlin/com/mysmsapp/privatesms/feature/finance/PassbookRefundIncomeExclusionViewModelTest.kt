package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PassbookRefundIncomeExclusionViewModelTest {
    private val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS

    @Test
    fun `month with only refund and reimbursement credits reports zero income without fallback`() =
        runBlocking {
            val viewModel = newInMemoryViewModel()
            val refundSms =
                PassbookSmsRecord(
                    smsId = "sms-only-refund",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Rs.1500.00 credited to A/c XX4821 on 10 Nov 26 as refund from Swiggy.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 12, 0),
                )
            val reimbursementSms =
                PassbookSmsRecord(
                    smsId = "sms-only-reimb",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Rs.2200.00 credited to A/c XX4821 on 11 Nov 26 towards travel reimbursement from Acme.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 11, 12, 0),
                )

            viewModel.ingestMessages(
                messages = listOf(refundSms, reimbursementSms),
                referenceTimeMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
            ShadowLooper.idleMainLooper()

            val state = viewModel.uiState.value
            assertEquals(0L, state.summary.totalIncomePaise)
            assertEquals(0, state.summary.settledIncomeCount)
            assertEquals(0L, state.activePeriodTotalIncomePaise)
            assertEquals(0, state.derivedCache.periodTotals(state).settledIncomeCount)
        }

    @Test
    fun `synthetic summary with empty settledActivity preserves fallback income totals`() {
        val summary =
            PassbookUiState
                .empty(referenceTimeMillis = refTime)
                .summary
                .copy(
                    monthLabel = "Nov 2026",
                    netSpendPaise = 40_000L,
                    settledExpenseCount = 1,
                    totalIncomePaise = 500_000L,
                    settledIncomeCount = 2,
                    netCashflowPaise = 460_000L,
                )
        val state = PassbookUiState(messages = emptyList(), summary = summary, referenceTimeMillis = refTime)

        assertEquals(500_000L, state.activePeriodTotalIncomePaise)
        assertEquals(2, state.derivedCache.periodTotals(state).settledIncomeCount)
    }

    @Test
    fun `unmodified month periodTotals does not fall back to stale summary income when all credits are excluded`() {
        val excludedCredit =
            settledRow(
                id = "txn-excluded-only",
                merchant = "Acme Travel",
                amountPaise = 150_000L,
                occurredAtEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 10, 0),
            )
        val staleSummary =
            PassbookUiState
                .empty(referenceTimeMillis = refTime)
                .summary
                .copy(
                    monthLabel = "Nov 2026",
                    settledActivity = listOf(excludedCredit),
                    allTransactions = listOf(excludedCredit),
                    totalIncomePaise = 150_000L,
                    settledIncomeCount = 1,
                    netCashflowPaise = 150_000L,
                )
        val state =
            PassbookUiState(
                messages = emptyList(),
                summary = staleSummary,
                referenceTimeMillis = refTime,
                persistedExcludedIncomeSmsIds = setOf(excludedCredit.sourceSmsId),
            )

        assertEquals(0L, state.activePeriodTotalIncomePaise)
        assertEquals(0, state.derivedCache.periodTotals(state).settledIncomeCount)
    }

    @Test
    fun `renaming a refund credit keeps it excluded from monthly income totals`() =
        runBlocking {
            val viewModel = newInMemoryViewModel()
            val refundSms =
                PassbookSmsRecord(
                    smsId = "sms-rename-refund",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Rs.999.00 credited to A/c XX4821 on 12 Nov 26 as refund from Flipkart.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 10, 0),
                )
            val salarySms =
                PassbookSmsRecord(
                    smsId = "sms-rename-salary",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Rs.45000.00 credited to A/c XX4821 on 13 Nov 26 by NEFT from Acme Salary.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 13, 10, 0),
                )

            viewModel.ingestMessages(
                messages = listOf(refundSms, salarySms),
                referenceTimeMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
            ShadowLooper.idleMainLooper()
            val refundTxn =
                viewModel.uiState.value.summary.settledActivity
                    .first { it.sourceSmsId == "sms-rename-refund" }

            viewModel.applyTransactionOverride(
                transactionId = refundTxn.id,
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = "Flipkart",
            )
            ShadowLooper.idleMainLooper()

            val updated = viewModel.uiState.value
            val renamedTxn = updated.summary.settledActivity.first { it.id == refundTxn.id }
            assertEquals("Flipkart", renamedTxn.merchantDisplayName)
            assertEquals(4_500_000L, updated.summary.totalIncomePaise)
            assertEquals(1, updated.summary.settledIncomeCount)
            assertEquals(4_500_000L, updated.activePeriodTotalIncomePaise)
        }

    @Test
    fun `room backed mode excludes refund and reimbursement credits even when state messages is empty`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = PrivateSmsDatabase.buildInMemoryForTest(context)
            val viewModelTeardown = PassbookViewModelTeardownTracker()
            try {
                val repository = OfflinePassbookRepository(database.passbookDao())
                val refundSmsId = seedRoomReimbursementAndSalary(repository)
                val viewModel = newRoomViewModel(repository).also(viewModelTeardown::track)
                viewModel.setReferenceTime(refTime, monthLabelOverride = "Nov 2026")
                val state =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { it.summary.settledActivity.size == 2 && !it.isLoading }
                    }

                assertTrue(state.messages.isEmpty())
                assertTrue(refundSmsId in state.persistedExcludedIncomeSmsIds)
                assertEquals(3_000_000L, state.summary.totalIncomePaise)
                assertEquals(1, state.summary.settledIncomeCount)
                assertEquals(3_000_000L, state.activePeriodTotalIncomePaise)
                assertEquals(1, state.derivedCache.periodTotals(state).settledIncomeCount)
            } finally {
                viewModelTeardown.cancelAndJoinAll()
                database.close()
            }
        }

    @Test
    fun `applyLocalAdjustmentsToSummary excludes smsExcluded and linkedRefund credits from summary income`() {
        val debit =
            settledRow(
                id = "txn-debit-1",
                merchant = "Amazon",
                amountPaise = 100_000L,
                occurredAtEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 9, 0),
                direction = TransactionDirection.DEBIT,
            )
        val linkedCredit =
            settledRow(
                id = "txn-linked-refund",
                merchant = "Amazon",
                amountPaise = 100_000L,
                occurredAtEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 11, 9, 0),
            )
        val smsExcludedCredit =
            settledRow(
                id = "txn-sms-excluded",
                merchant = "Acme",
                amountPaise = 50_000L,
                occurredAtEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 9, 0),
            )
        val base =
            PassbookLedgerEngine().buildSummaryFromPersistedRows(
                transactions = listOf(debit, linkedCredit, smsExcludedCredit),
                accounts = emptyList(),
                reminders = emptyList(),
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
        val link =
            RefundLink(
                refundTransactionId = linkedCredit.id,
                debitTransactionId = debit.id,
                appliedAmountPaise = 100_000L,
                updatedAtEpochMillis = refTime,
            )

        val (adjusted, _) =
            applyLocalAdjustmentsToSummary(
                baseSummary = base,
                manualExpenses = emptyList(),
                hiddenAccountIds = emptySet(),
                referenceTimeMillis = refTime,
                monthLabelOverride = "Nov 2026",
                excludedIncomeSmsIds = setOf(smsExcludedCredit.sourceSmsId),
                linkedRefundCreditIds = setOf(link.refundTransactionId),
            )

        assertEquals(0L, adjusted.totalIncomePaise)
        assertEquals(0, adjusted.settledIncomeCount)
        assertEquals(-adjusted.netSpendPaise, adjusted.netCashflowPaise)
    }

    private suspend fun seedRoomReimbursementAndSalary(repository: OfflinePassbookRepository): String {
        val refundSms =
            PassbookSmsRecord(
                smsId = "sms-room-reimb-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.1250.00 credited to A/c XX4821 on 14 Nov 26 towards hotel reimbursement.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 14, 10, 0),
            )
        val salarySms =
            PassbookSmsRecord(
                smsId = "sms-room-salary-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs.30000.00 credited to A/c XX4821 on 15 Nov 26 by NEFT from Acme Payroll.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 15, 10, 0),
            )
        val strippedReimbTxn =
            settledRow(
                id = "txn-room-reimb-1",
                merchant = "Acme Travel",
                amountPaise = 125_000L,
                occurredAtEpochMillis = refundSms.timestampEpochMillis,
            ).copy(sourceSmsId = refundSms.smsId)
        val salaryTxn =
            settledRow(
                id = "txn-room-salary-1",
                merchant = "Acme Payroll",
                amountPaise = 3_000_000L,
                occurredAtEpochMillis = salarySms.timestampEpochMillis,
            ).copy(sourceSmsId = salarySms.smsId)
        val persistedSummary =
            PassbookLedgerEngine().buildSummaryFromPersistedRows(
                transactions = listOf(strippedReimbTxn, salaryTxn),
                accounts = emptyList(),
                reminders = emptyList(),
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
        repository.persistComputedLedger(
            messages = listOf(refundSms, salarySms),
            summary = persistedSummary,
            nowMillis = refTime,
            clearExistingDerived = true,
        )
        return refundSms.smsId
    }

    private fun newInMemoryViewModel(): PassbookViewModel = newRoomViewModel(repository = null)

    private fun newRoomViewModel(repository: OfflinePassbookRepository?): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = refTime,
            repository = repository,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            localMetadataStore = InMemoryPassbookLocalMetadataStore(),
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            budgetStore = InMemoryPassbookBudgetStore(),
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
        )

    private fun settledRow(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long,
        direction: TransactionDirection = TransactionDirection.CREDIT,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "hdfc_4821",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.NEFT,
            direction = direction,
        )
}
