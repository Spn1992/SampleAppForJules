package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookFxReconciliationUnitTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    @Test
    fun calculator_singleCurrencyForeignUsd_computesNativeClearedBalanceWithoutFxRate() {
        val account = sampleAccount("usd_1234", "1234", 10_000_00L)
        val checkpoint =
            AccountReconciliationCheckpoint(
                accountId = "usd_1234",
                lastReconciledAtEpochMillis = 1000L,
                lastReconciledBalancePaise = 10_000_00L,
                currencyCode = "USD",
            )
        val clearedDebit =
            sampleTxn("u1", "usd_1234", 2_000_00L, TransactionDirection.DEBIT, 2000L).copy(currencyCode = "USD")
        val unclearedCredit =
            sampleTxn("u2", "usd_1234", 500_00L, TransactionDirection.CREDIT, 3000L).copy(currencyCode = "USD")
        val annotations =
            mapOf(
                "u1" to TransactionAnnotation("u1", reconciliationStatus = TransactionReconciliationStatus.CLEARED),
            )

        val summary =
            PassbookReconciliationCalculator.computeSummary(
                account = account,
                allTransactions = listOf(clearedDebit, unclearedCredit),
                annotations = annotations,
                checkpoint = checkpoint,
                offlineFxRates = emptyMap(),
            )

        assertEquals("USD", summary.currencyCode)
        assertTrue(summary.isNativeForeignMode)
        assertEquals(8_000_00L, summary.clearedBalancePaise)
        assertEquals(0, summary.unconvertedForeignCount)
        assertEquals(0, summary.clearedUnconvertedForeignCount)
        assertFalse(summary.hasBlockedClearedForeignTransactions)
        assertNull(summary.ignoredMismatchedCheckpoint)
        val byId = summary.unlockedTransactions.associateBy { it.transaction.id }
        assertEquals(ReconciliationFxStatus.NATIVE, byId["u1"]?.fxStatus)
        assertEquals(-2_000_00L, byId["u1"]?.signedDeltaPaise)
        assertEquals(-2_000_00L, byId["u1"]?.nativeSignedDeltaMinorUnits)
        assertEquals(500_00L, byId["u2"]?.signedDeltaPaise)
    }

    @Test
    fun calculator_checkpointCurrencyMismatch_ignoresStaleCheckpointWhenSwitchingToInr() {
        val account = sampleAccount("usd_5678", "5678", 1_000_00L)
        val staleUsdCheckpoint =
            AccountReconciliationCheckpoint(
                accountId = "usd_5678",
                lastReconciledAtEpochMillis = 1000L,
                lastReconciledBalancePaise = 1_000_00L,
                currencyCode = "USD",
            )
        val usdDebit =
            sampleTxn("u1", "usd_5678", 100_00L, TransactionDirection.DEBIT, 2000L).copy(currencyCode = "USD")
        val annotations =
            mapOf(
                "u1" to TransactionAnnotation("u1", reconciliationStatus = TransactionReconciliationStatus.CLEARED),
            )

        val summaryWithFx =
            PassbookReconciliationCalculator.computeSummary(
                account = account,
                allTransactions = listOf(usdDebit),
                annotations = annotations,
                checkpoint = staleUsdCheckpoint,
                offlineFxRates = mapOf("USD" to OfflineFxRate("USD", 83_500_000L)),
            )

        assertEquals("INR", summaryWithFx.currencyCode)
        assertNull(summaryWithFx.checkpoint)
        assertEquals(staleUsdCheckpoint, summaryWithFx.ignoredMismatchedCheckpoint)
        assertEquals(-8_350_00L, summaryWithFx.clearedBalancePaise)

        val inrCredit = sampleTxn("i1", "usd_5678", 20_000_00L, TransactionDirection.CREDIT, 3000L)
        val summaryWithInr =
            PassbookReconciliationCalculator.computeSummary(
                account = account,
                allTransactions = listOf(usdDebit, inrCredit),
                annotations =
                    mapOf(
                        "i1" to TransactionAnnotation("i1", reconciliationStatus = TransactionReconciliationStatus.CLEARED),
                    ),
                checkpoint = staleUsdCheckpoint,
                offlineFxRates = emptyMap(),
            )

        assertEquals("INR", summaryWithInr.currencyCode)
        assertNull(summaryWithInr.checkpoint)
        assertEquals(staleUsdCheckpoint, summaryWithInr.ignoredMismatchedCheckpoint)
        assertEquals(20_000_00L, summaryWithInr.clearedBalancePaise)
        assertEquals(1, summaryWithInr.unconvertedForeignCount)
        assertEquals(0, summaryWithInr.clearedUnconvertedForeignCount)
        assertEquals(listOf("USD"), summaryWithInr.unconvertedCurrencyCodes)
    }

    @Test
    fun viewModel_singleCurrencyJpyAccount_preservesZeroDecimalScaleOnAdjustmentAndCheckpoint() =
        runBlocking {
            val dao = database.appMetadataDao()
            val roomStore = RoomPassbookLocalMetadataStore(context, dao, Dispatchers.Unconfined)
            roomStore.awaitPendingWrites()

            val jpySms =
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms_jpy_1",
                        senderAddress = "HDFCBK",
                        body = "Spent JPY 2,500 on HDFC Bank Card XX9999 at TOKYO CAFE on 15-Nov-26.",
                        timestampEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 86_400_000L,
                    ),
                )
            val vm = createSeededViewModel(messages = jpySms, localMetadataStore = roomStore)
            val jpyAccount =
                vm.uiState.value.summary.accounts
                    .single()
            val jpyTxn =
                vm.uiState.value.summary.allTransactions
                    .single()
            assertEquals("JPY", jpyTxn.currencyCode)
            assertEquals(2_500L, jpyTxn.amountPaise)

            vm.toggleTransactionClearedStatus(jpyTxn.id)
            val adjustment = vm.createReconciliationAdjustment(jpyAccount.accountId, 10_000L)
            assertNotNull(adjustment)
            assertEquals(10_000L, adjustment?.amountPaise)
            assertEquals("JPY", adjustment?.currencyCode)
            assertEquals("JPY", adjustment?.toFinancialTransaction()?.currencyCode)
            assertEquals(TransactionDirection.CREDIT, adjustment?.direction)

            vm.completeAccountReconciliation(jpyAccount.accountId, 7_500L)
            roomStore.awaitPendingWrites()

            val reloaded = RoomPassbookLocalMetadataStore(context, dao, Dispatchers.Unconfined)
            reloaded.awaitPendingWrites()

            val persistedCheckpoint = reloaded.reconciliationCheckpoints.value[jpyAccount.accountId]
            assertEquals("JPY", persistedCheckpoint?.currencyCode)
            assertEquals(7_500L, persistedCheckpoint?.lastReconciledBalancePaise)

            val persistedAdj = reloaded.manualCashExpenses.value.single { it.id == adjustment?.id }
            assertEquals("JPY", persistedAdj.currencyCode)
            assertEquals(10_000L, persistedAdj.amountPaise)
        }

    @Test
    fun viewModelAndFallbacks_mixedCurrencyWithClearedUnratedForeignTxn_blocksAdjustmentAndLock() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val mixedSms =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms_inr_1",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.1,200.00 on HDFC Bank Card XX4321 at SWIGGY on 14-Nov-26.",
                    timestampEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 172_800_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms_eur_1",
                    senderAddress = "HDFCBK",
                    body = "Spent EUR 50.00 on HDFC Bank Card XX4321 at PARIS BISTRO on 15-Nov-26.",
                    timestampEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 86_400_000L,
                ),
            )
        val vm = createSeededViewModel(messages = mixedSms, localMetadataStore = localStore)
        val account =
            vm.uiState.value.summary.accounts
                .single()
        val eurTxn =
            vm.uiState.value.summary.allTransactions
                .single { it.currencyCode == "EUR" }

        vm.toggleTransactionClearedStatus(eurTxn.id)
        val blockedSummary =
            PassbookReconciliationCalculator.computeSummary(
                account = account,
                allTransactions = vm.uiState.value.summary.allTransactions,
                annotations = vm.uiState.value.transactionAnnotations,
                checkpoint = null,
                offlineFxRates = vm.uiState.value.offlineFxRates,
            )
        assertEquals("INR", blockedSummary.currencyCode)
        assertEquals(1, blockedSummary.unconvertedForeignCount)
        assertEquals(1, blockedSummary.clearedUnconvertedForeignCount)
        assertEquals(listOf("EUR"), blockedSummary.unconvertedCurrencyCodes)
        assertTrue(blockedSummary.hasBlockedClearedForeignTransactions)

        assertNull(vm.createReconciliationAdjustment(account.accountId, -500_00L))
        assertTrue(localStore.manualCashExpenses.value.isEmpty())

        vm.completeAccountReconciliation(account.accountId, 10_000_00L)
        assertNull(localStore.reconciliationCheckpoints.value[account.accountId])

        assertNull(
            executeCreateReconciliationAdjustmentFallback(
                context = context,
                state = vm.uiState.value,
                accountId = account.accountId,
                differencePaise = -500_00L,
                callback = null,
            ),
        )

        vm.setOfflineFxRate("EUR", 90_000_000L)
        val created = vm.createReconciliationAdjustment(account.accountId, -500_00L)
        assertNotNull(created)
        assertEquals("INR", created?.currencyCode)
    }

    @Test
    fun foreignManualCashExpense_isolatedFromInrSummariesAndCashWalletBalanceWithoutFxRate() {
        val usdExpense =
            ManualCashExpense(
                id = "${MANUAL_CASH_ID_PREFIX}usd_adj",
                merchantName = "Reconciliation Adjustment",
                amountPaise = 10_000L,
                category = null,
                occurredAtEpochMillis = 2000L,
                note = "USD diff",
                tags = emptyList(),
                updatedAtEpochMillis = 2000L,
                direction = TransactionDirection.DEBIT,
                currencyCode = "USD",
            )
        val opening = CashWalletOpeningBalance(500_000L, 1000L, 1000L)

        assertEquals(
            500_000L,
            calculateCashWalletRunningBalancePaise(opening, listOf(usdExpense), offlineFxRates = emptyMap()),
        )
        assertEquals(
            500_000L - 835_000L,
            calculateCashWalletRunningBalancePaise(
                opening,
                listOf(usdExpense),
                offlineFxRates = mapOf("USD" to OfflineFxRate("USD", 83_500_000L)),
            ),
        )

        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localMetadataStore = localStore)
        val baselineNetSpend = vm.uiState.value.summary.netSpendPaise
        localStore.upsertManualCashExpense(
            usdExpense.copy(occurredAtEpochMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 10_000L),
        )
        assertEquals(baselineNetSpend, vm.uiState.value.summary.netSpendPaise)
        assertEquals(10_000L, vm.uiState.value.summary.foreignCurrencySpendByCode["USD"])
    }

    private fun sampleAccount(
        accountId: String,
        last4: String,
        reportedBalancePaise: Long?,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "HDFC Bank",
            displayName = "HDFC Bank ••$last4",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            reportedBalancePaise = reportedBalancePaise,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1000L,
            lastSmsId = "sms_acct_$accountId",
        )

    private fun sampleTxn(
        id: String,
        accountId: String,
        amountPaise: Long,
        direction: TransactionDirection,
        timestampMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "Merchant $id",
            merchantNormalized = "merchant_$id",
            merchantDisplayName = "Merchant $id",
            amountPaise = amountPaise,
            occurredAtEpochMillis = timestampMillis,
            paymentRail = PaymentRail.UPI,
            direction = direction,
        )

    private fun createSeededViewModel(
        messages: List<PassbookSmsRecord> = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
        localMetadataStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
    ): PassbookViewModel =
        PassbookViewModel(
            financeAuthSessionManager = FinanceAuthSessionManager(),
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            localMetadataStore = localMetadataStore,
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
        ).also(viewModelTeardown::track).apply {
            runBlocking {
                ingestMessages(
                    messages = messages,
                    referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                    monthLabelOverride = "Nov 2026",
                )
            }
            selectTab(PassbookTab.ACTIVITY)
        }
}
