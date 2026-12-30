package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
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
class PassbookReconciliationUnitTest {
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
    fun roomStore_persistsReconciliationStatusAndCheckpointsInAppMetadata() =
        runBlocking {
            val dao = database.appMetadataDao()
            val store =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            store.awaitPendingWrites()

            store.batchSetReconciliationStatus(
                transactionIds = setOf("txn_1", "txn_2"),
                status = TransactionReconciliationStatus.RECONCILED,
                reconciledAtEpochMillis = 1_764_500_000_000L,
            )
            store.setAccountReconciliationCheckpoint(
                accountId = "hdfc_1234",
                reconciledAtEpochMillis = 1_764_500_000_000L,
                reconciledBalancePaise = 4_500_000L,
            )
            store.awaitPendingWrites()

            assertNotNull(dao.getByKey(PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS))

            val reloaded =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            reloaded.awaitPendingWrites()

            assertEquals(
                TransactionReconciliationStatus.RECONCILED,
                reloaded.annotations.value["txn_1"]?.reconciliationStatus,
            )
            assertEquals(1_764_500_000_000L, reloaded.annotations.value["txn_1"]?.reconciledAtEpochMillis)
            val checkpoint = reloaded.reconciliationCheckpoints.value["hdfc_1234"]
            assertNotNull(checkpoint)
            assertEquals(1_764_500_000_000L, checkpoint?.lastReconciledAtEpochMillis)
            assertEquals(4_500_000L, checkpoint?.lastReconciledBalancePaise)

            reloaded.clearAccountReconciliationCheckpoint("hdfc_1234")
            reloaded.awaitPendingWrites()
            assertNull(reloaded.reconciliationCheckpoints.value["hdfc_1234"])
        }

    @Test
    fun calculator_computesClearedBalanceDifferenceAndAdjustmentDirection() {
        val account = sampleAccount("hdfc_1234", "1234", 10_000_00L)
        val checkpoint =
            AccountReconciliationCheckpoint(
                accountId = "hdfc_1234",
                lastReconciledAtEpochMillis = 1000L,
                lastReconciledBalancePaise = 10_000_00L,
            )
        val clearedDebit = sampleTxn("t1", "hdfc_1234", 2_000_00L, TransactionDirection.DEBIT, 2000L)
        val unclearedCredit = sampleTxn("t2", "hdfc_1234", 5_000_00L, TransactionDirection.CREDIT, 3000L)
        val reconciledOld = sampleTxn("t0", "hdfc_1234", 1_000_00L, TransactionDirection.DEBIT, 500L)
        val annotations =
            mapOf(
                "t0" to TransactionAnnotation("t0", reconciliationStatus = TransactionReconciliationStatus.RECONCILED),
                "t1" to TransactionAnnotation("t1", reconciliationStatus = TransactionReconciliationStatus.CLEARED),
            )

        val summary =
            PassbookReconciliationCalculator.computeSummary(
                account = account,
                allTransactions = listOf(reconciledOld, clearedDebit, unclearedCredit),
                annotations = annotations,
                checkpoint = checkpoint,
                cashWalletOpeningBalance = null,
            )

        assertEquals(8_000_00L, summary.clearedBalancePaise)
        assertEquals(2, summary.unlockedTransactions.size)
        assertEquals(1, summary.clearedCount)
        assertEquals(1, summary.reconciledCount)
        assertEquals(
            1_500_00L,
            PassbookReconciliationCalculator.computeDifferencePaise(9_500_00L, summary.clearedBalancePaise),
        )
        assertEquals(
            -500_00L,
            PassbookReconciliationCalculator.computeDifferencePaise(7_500_00L, summary.clearedBalancePaise),
        )
        assertEquals(9_500_50L, PassbookReconciliationCalculator.parseStatementBalancePaise("9,500.50"))
        assertEquals(-250_00L, PassbookReconciliationCalculator.parseStatementBalancePaise("-250"))
        assertNull(PassbookReconciliationCalculator.parseStatementBalancePaise("abc"))
    }

    @Test
    fun viewModel_toggleClearedStatus_updatesUnclearedAndClearedButSkipsReconciled() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localMetadataStore = localStore)
        val firstTxn =
            vm.uiState.value.visibleActivityTransactions
                .first()

        vm.toggleTransactionClearedStatus(firstTxn.id)
        assertEquals(
            TransactionReconciliationStatus.CLEARED,
            vm.uiState.value.transactionAnnotations[firstTxn.id]
                ?.reconciliationStatus,
        )

        vm.toggleTransactionClearedStatus(firstTxn.id)
        assertNull(vm.uiState.value.transactionAnnotations[firstTxn.id])

        localStore.batchSetReconciliationStatus(
            transactionIds = setOf(firstTxn.id),
            status = TransactionReconciliationStatus.RECONCILED,
            reconciledAtEpochMillis = 9999L,
        )
        vm.toggleTransactionClearedStatus(firstTxn.id)
        assertEquals(
            TransactionReconciliationStatus.RECONCILED,
            vm.uiState.value.transactionAnnotations[firstTxn.id]
                ?.reconciliationStatus,
        )
    }

    @Test
    fun viewModel_reconciliationFilter_filtersActivityAndResetsWithClearFilters() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localMetadataStore = localStore)
        val allVisible = vm.uiState.value.visibleActivityTransactions
        assertTrue(allVisible.size >= 3)
        val clearedId = allVisible[0].id
        val reconciledId = allVisible[1].id

        localStore.batchSetReconciliationStatus(setOf(clearedId), TransactionReconciliationStatus.CLEARED)
        localStore.batchSetReconciliationStatus(setOf(reconciledId), TransactionReconciliationStatus.RECONCILED, 5000L)

        vm.setReconciliationFilter(PassbookReconciliationFilter.CLEARED)
        assertEquals(
            listOf(clearedId),
            vm.uiState.value.visibleActivityTransactions
                .map { it.id },
        )
        assertEquals(1, vm.uiState.value.activeNonCalendarActivityFilterCount)

        vm.setReconciliationFilter(PassbookReconciliationFilter.RECONCILED)
        assertEquals(
            listOf(reconciledId),
            vm.uiState.value.visibleActivityTransactions
                .map { it.id },
        )

        vm.setReconciliationFilter(PassbookReconciliationFilter.UNCLEARED)
        val unclearedIds =
            vm.uiState.value.visibleActivityTransactions
                .map { it.id }
        assertFalse(clearedId in unclearedIds)
        assertFalse(reconciledId in unclearedIds)

        vm.clearActivityFilters()
        assertEquals(PassbookReconciliationFilter.ALL, vm.uiState.value.reconciliationFilter)
        assertEquals(allVisible.size, vm.uiState.value.visibleActivityTransactions.size)
    }

    @Test
    fun viewModel_bulkMarkClearedAndUncleared_skipsReconciledAndSupportsUndo() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localMetadataStore = localStore)
        val txns =
            vm.uiState.value.visibleActivityTransactions
                .take(3)
        val unlocked1 = txns[0].id
        val unlocked2 = txns[1].id
        val lockedId = txns[2].id

        localStore.batchSetReconciliationStatus(setOf(lockedId), TransactionReconciliationStatus.RECONCILED, 7000L)

        vm.bulkSetReconciliationStatus(
            transactionIds = setOf(unlocked1, unlocked2, lockedId),
            targetStatus = TransactionReconciliationStatus.CLEARED,
        )

        val afterCleared = vm.uiState.value
        assertEquals(
            TransactionReconciliationStatus.CLEARED,
            afterCleared.transactionAnnotations[unlocked1]?.reconciliationStatus,
        )
        assertEquals(
            TransactionReconciliationStatus.CLEARED,
            afterCleared.transactionAnnotations[unlocked2]?.reconciliationStatus,
        )
        assertEquals(
            TransactionReconciliationStatus.RECONCILED,
            afterCleared.transactionAnnotations[lockedId]?.reconciliationStatus,
        )
        val feedback = afterCleared.pendingBulkActionFeedback
        assertNotNull(feedback)
        assertEquals(PassbookBulkActionKind.MarkedCleared(affectedCount = 2, skippedReconciledCount = 1), feedback?.kind)

        vm.undoBulkAction(feedback!!.undoAction)
        val afterUndo = vm.uiState.value
        assertNull(afterUndo.transactionAnnotations[unlocked1])
        assertNull(afterUndo.transactionAnnotations[unlocked2])
        assertEquals(
            TransactionReconciliationStatus.RECONCILED,
            afterUndo.transactionAnnotations[lockedId]?.reconciliationStatus,
        )
    }

    @Test
    fun viewModel_completeAccountReconciliation_locksClearedRowsAndSavesCheckpoint() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localMetadataStore = localStore)
        val targetAccount =
            vm.uiState.value.summary.accounts
                .first()
        val accountTxns =
            vm.uiState.value.summary.allTransactions.filter {
                it.accountId == targetAccount.accountId && it.state == FinancialTransactionState.POSTED_EXPENSE
            }
        assertTrue(accountTxns.size >= 2)
        val clearedTxn = accountTxns[0]
        val unclearedTxn = accountTxns[1]

        vm.toggleTransactionClearedStatus(clearedTxn.id)
        vm.completeAccountReconciliation(
            accountId = targetAccount.accountId,
            statementBalancePaise = 50_000_00L,
        )

        val after = vm.uiState.value
        assertEquals(
            TransactionReconciliationStatus.RECONCILED,
            after.transactionAnnotations[clearedTxn.id]?.reconciliationStatus,
        )
        assertNotNull(after.transactionAnnotations[clearedTxn.id]?.reconciledAtEpochMillis)
        assertNull(after.transactionAnnotations[unclearedTxn.id])
        val checkpoint = after.reconciliationCheckpoints[targetAccount.accountId]
        assertNotNull(checkpoint)
        assertEquals(50_000_00L, checkpoint?.lastReconciledBalancePaise)
    }

    @Test
    fun viewModel_createReconciliationAdjustment_createsClearedManualCashWithoutMutatingSms() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val smsCorpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val vm = createSeededViewModel(messages = smsCorpus, localMetadataStore = localStore)
        val targetAccount =
            vm.uiState.value.summary.accounts
                .first()
        val smsTxnsBefore =
            vm.uiState.value.summary.allTransactions
                .filter { !isManualCashTransaction(it) }
                .map { it.id to it.amountPaise }

        vm.createReconciliationAdjustment(
            accountId = targetAccount.accountId,
            differencePaise = -450_00L,
        )

        val manualExpenses = localStore.manualCashExpenses.value
        assertEquals(1, manualExpenses.size)
        val adjustment = manualExpenses.single()
        assertEquals(450_00L, adjustment.amountPaise)
        assertEquals(TransactionDirection.DEBIT, adjustment.direction)
        assertEquals(targetAccount.accountId, adjustment.accountId)
        assertEquals(
            TransactionReconciliationStatus.CLEARED,
            localStore.annotations.value[adjustment.id]?.reconciliationStatus,
        )
        val smsTxnsAfter =
            vm.uiState.value.summary.allTransactions
                .filter { !isManualCashTransaction(it) }
                .map { it.id to it.amountPaise }
        assertEquals(smsTxnsBefore, smsTxnsAfter)
    }

    @Test
    fun duplicateMerge_preservesReconciliationStatusAndTimestamp() {
        val kept =
            TransactionAnnotation(
                transactionId = "txn_kept",
                note = "Kept",
                reconciliationStatus = TransactionReconciliationStatus.CLEARED,
            )
        val dropped =
            TransactionAnnotation(
                transactionId = "txn_dropped",
                note = "Dropped",
                reconciliationStatus = TransactionReconciliationStatus.RECONCILED,
                reconciledAtEpochMillis = 123456L,
            )

        val merged =
            PassbookDuplicateMatcher.mergeTransactionAnnotations(
                keptTransactionId = "txn_kept",
                keptAnnotation = kept,
                droppedAnnotation = dropped,
                droppedManualExpense = null,
                nowMillis = 200000L,
            )
        assertNotNull(merged)
        assertEquals(TransactionReconciliationStatus.RECONCILED, merged?.reconciliationStatus)
        assertEquals(123456L, merged?.reconciledAtEpochMillis)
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
