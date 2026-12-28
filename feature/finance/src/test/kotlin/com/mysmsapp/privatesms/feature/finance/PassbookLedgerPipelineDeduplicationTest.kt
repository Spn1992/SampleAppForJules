package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.TransactionTimeBoundsProjection
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookLedgerPipelineDeduplicationTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
        minute: Int = 0,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(hour, minute)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    private fun createViewModel(
        referenceTimeMillis: Long,
        repository: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        debounceMillis: Long = 40L,
    ): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = referenceTimeMillis,
            engine = engine,
            repository = repository,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            localMetadataStore = InMemoryPassbookLocalMetadataStore(),
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            budgetStore = InMemoryPassbookBudgetStore(),
            defaultDispatcher = Dispatchers.IO,
            ioDispatcher = Dispatchers.IO,
            ledgerDebounceMillis = debounceMillis,
        ).also(viewModelTeardown::track)

    @Test
    fun identicalDaoEmissions_triggerSingleComputeBaseLedgerStateInvocation() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val refTime = epochMillis(2025, 11, 20)
            val streams = FakeLedgerDaoStreams(refTime)
            val controlledDao = ControlledLedgerPassbookDao(db.passbookDao(), streams)
            val countingEngine = DedupCountingLedgerEngine()

            val vm =
                createViewModel(
                    referenceTimeMillis = refTime,
                    repository = OfflinePassbookRepository(controlledDao),
                    engine = countingEngine,
                    debounceMillis = 25L,
                )

            runBlocking { streams.emitSnapshot() }
            waitUntil { !vm.uiState.value.isLoading && vm.uiState.value.summary.netSpendPaise == 120_000L }
            assertEquals("Expected exactly 1 initial computeBaseLedgerState call", 1, countingEngine.persistedBuildCount.get())

            runBlocking {
                repeat(6) {
                    streams.emitSnapshot()
                }
            }
            Thread.sleep(150L)

            assertEquals(
                "Repeated identical DAO emissions must not invoke computeBaseLedgerState again",
                1,
                countingEngine.persistedBuildCount.get(),
            )
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun visibleFieldChangesAndNavigationChanges_triggerAccurateUpdatesAndImmediateNavigation() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val refTime = epochMillis(2025, 11, 20)
            val streams = FakeLedgerDaoStreams(refTime)
            val controlledDao = ControlledLedgerPassbookDao(db.passbookDao(), streams)
            val countingEngine = DedupCountingLedgerEngine()

            val vm =
                createViewModel(
                    referenceTimeMillis = refTime,
                    repository = OfflinePassbookRepository(controlledDao),
                    engine = countingEngine,
                    debounceMillis = 30L,
                )

            runBlocking { streams.emitSnapshot() }
            waitUntil { !vm.uiState.value.isLoading && vm.uiState.value.summary.netSpendPaise == 120_000L }

            verifyVisibleDataMutationsPropagate(vm, streams)
            verifyNavigationBypassesDebounce(db, refTime)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    private fun verifyVisibleDataMutationsPropagate(
        vm: PassbookViewModel,
        streams: FakeLedgerDaoStreams,
    ) {
        val base = FakeLedgerSnapshotParams(txnAmountPaise = 240_000L)
        runBlocking { streams.emitSnapshot(base) }
        waitUntil { vm.uiState.value.summary.netSpendPaise == 240_000L }

        val withAccount = base.copy(accountBalancePaise = 8_888_000L)
        runBlocking { streams.emitSnapshot(withAccount) }
        waitUntil {
            vm.uiState.value.summary.accounts
                .firstOrNull { it.accountId == "bank_hdfc_1234" }
                ?.reportedBalancePaise == 8_888_000L
        }

        val withMandate = withAccount.copy(mandateAmountPaise = 79_900L)
        runBlocking { streams.emitSnapshot(withMandate) }
        waitUntil {
            vm.uiState.value.summary.openUpcomingMandates
                .firstOrNull()
                ?.amountPaise == 79_900L
        }

        val withReminder = withMandate.copy(includeMandate = false, reminderTitle = "Updated AutoPay Reminder")
        runBlocking { streams.emitSnapshot(withReminder) }
        waitUntil {
            vm.uiState.value.summary.syncedReminders
                .firstOrNull()
                ?.title == "Updated AutoPay Reminder"
        }

        val withOverride = withReminder.copy(overrideMerchant = "Renamed Merchant")
        runBlocking { streams.emitSnapshot(withOverride) }
        waitUntil {
            vm.uiState.value.summary.allTransactions
                .firstOrNull { it.id == "txn_nov_1" }
                ?.merchantDisplayName == "Renamed Merchant"
        }
    }

    private fun verifyNavigationBypassesDebounce(
        db: PrivateSmsDatabase,
        refTime: Long,
    ) {
        val streams = FakeLedgerDaoStreams(refTime)
        val controlledDao = ControlledLedgerPassbookDao(db.passbookDao(), streams)
        val countingEngine = DedupCountingLedgerEngine()
        val vm =
            createViewModel(
                referenceTimeMillis = refTime,
                repository = OfflinePassbookRepository(controlledDao),
                engine = countingEngine,
                debounceMillis = 5_000L,
            )

        runBlocking { streams.emitSnapshot() }
        waitUntil(timeoutMillis = 1_500L) { !vm.uiState.value.isLoading }

        val startNavNanos = System.nanoTime()
        vm.setReferenceTime(epochMillis(2025, 10, 15))
        waitUntil(timeoutMillis = 1_500L) { vm.uiState.value.selectedYearMonth == YearMonth.of(2025, 10) }

        vm.setPeriodScope(PassbookPeriodScope.Quarter(year = 2025, quarter = 4))
        waitUntil(timeoutMillis = 1_500L) { vm.uiState.value.periodScope == PassbookPeriodScope.Quarter(2025, 4) }

        vm.setFinancialMonthStartDay(15)
        waitUntil(timeoutMillis = 1_500L) { vm.uiState.value.financialMonthStartDay == 15 }

        val totalNavMs = (System.nanoTime() - startNavNanos) / 1_000_000.0
        assertTrue(
            "Navigation updates must bypass 5000ms debounce (elapsed=${totalNavMs}ms)",
            totalNavMs < 2_500.0,
        )
    }

    @Test
    fun outOfWindowWriteBurst_benchmarkEliminatesRedundantRecomputations() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val rawDao = db.passbookDao()
            val rawWindowEmissions = AtomicInteger(0)
            val observingDao =
                object : PassbookDao by rawDao {
                    override fun observeTransactionsInWindow(
                        startInclusiveMillis: Long,
                        endExclusiveMillis: Long,
                    ): Flow<List<FinancialTransactionEntity>> =
                        rawDao
                            .observeTransactionsInWindow(startInclusiveMillis, endExclusiveMillis)
                            .onEach { rawWindowEmissions.incrementAndGet() }
                }

            val anchorMonth = YearMonth.of(2025, 11)
            val refTime = epochMillis(2025, 11, 20)
            seedMultiMonthHistory(rawDao, monthsBack = 30, txnsPerMonth = 6, anchorYearMonth = anchorMonth)

            val countingEngine = DedupCountingLedgerEngine()
            val vm =
                createViewModel(
                    referenceTimeMillis = refTime,
                    repository = OfflinePassbookRepository(observingDao),
                    engine = countingEngine,
                    debounceMillis = 15L,
                )

            waitUntil { !vm.uiState.value.isLoading && vm.uiState.value.summary.settledExpenseCount > 0 }
            val buildsAfterInit = countingEngine.persistedBuildCount.get()
            val rawEmissionsBeforeBurst = rawWindowEmissions.get()

            // Insert 20 out-of-window transactions in an already-existing older month (2023-08,
            // 27 months prior to 2025-11 — outside both the 6-month ledger window and the
            // 25-month recurring cadence lookback window).
            val burstCount = 20
            val dedupStartNanos = System.nanoTime()
            insertOutOfWindowBurst(rawDao, burstCount, epochMillis(2023, 8, 10, 10, 0))
            waitUntil { rawWindowEmissions.get() > rawEmissionsBeforeBurst }
            Thread.sleep(120L)
            val dedupElapsedMs = (System.nanoTime() - dedupStartNanos) / 1_000_000.0

            val rawEmissionsDuringBurst = rawWindowEmissions.get() - rawEmissionsBeforeBurst
            val buildsDuringBurst = countingEngine.persistedBuildCount.get() - buildsAfterInit
            val baselineElapsedMs = measureBaselineRecomputations(vm.uiState.value, refTime, rawEmissionsDuringBurst)

            println(
                "PASSBOOK_DEDUP_BENCHMARK burstWrites=$burstCount " +
                    "rawDaoEmissions=$rawEmissionsDuringBurst " +
                    "baselineComputeCalls=$rawEmissionsDuringBurst " +
                    "dedupComputeCalls=$buildsDuringBurst " +
                    "baselineComputeMs=${"%.2f".format(Locale.ROOT, baselineElapsedMs)} " +
                    "dedupBurstTotalMs=${"%.2f".format(Locale.ROOT, dedupElapsedMs)}",
            )

            assertTrue(
                "Expected Room to emit raw DAO invalidations during out-of-window write burst, got $rawEmissionsDuringBurst",
                rawEmissionsDuringBurst > 0,
            )
            assertEquals(
                "Out-of-window writes must trigger 0 computeBaseLedgerState calls (reverted deduplication would fail here)",
                0,
                buildsDuringBurst,
            )
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    private fun insertOutOfWindowBurst(
        dao: PassbookDao,
        burstCount: Int,
        baseTs: Long,
    ) = runBlocking {
        for (i in 0 until burstCount) {
            val ts = baseTs + i * 60_000L
            val id = "txn_out_of_window_burst_$i"
            val smsId = "sms_$id"
            dao.upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = smsId,
                        senderAddress = "AD-HDFCBK-T",
                        previewBody = "INR 100.00 debited",
                        timestampEpochMillis = ts,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = ts,
                        updatedAt = ts,
                    ),
                ),
            )
            dao.upsertTransactions(listOf(makeTxnEntity(id = id, sourceSmsId = smsId, ts = ts, amountPaise = 10_000L + i * 500L)))
        }
    }

    private fun measureBaselineRecomputations(
        state: PassbookUiState,
        refTime: Long,
        count: Int,
    ): Double {
        val baselineEngine = PassbookLedgerEngine()
        val startNanos = System.nanoTime()
        repeat(count) {
            baselineEngine.buildSummaryFromPersistedRows(
                transactions = state.summary.allTransactions,
                accounts = state.summary.accounts,
                reminders = state.summary.syncedReminders,
                userOverrides = state.userOverrides,
                referenceTimeEpochMillis = refTime,
            )
        }
        return (System.nanoTime() - startNanos) / 1_000_000.0
    }

    private fun seedMultiMonthHistory(
        dao: PassbookDao,
        monthsBack: Int,
        txnsPerMonth: Int,
        anchorYearMonth: YearMonth,
    ) = runBlocking {
        val baseTs = epochMillis(anchorYearMonth.year, anchorYearMonth.monthValue, 15)
        dao.upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank ··1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 5_000_000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = baseTs,
                    lastSmsId = "sms_seed_latest",
                    createdAt = baseTs,
                    updatedAt = baseTs,
                ),
            ),
        )
        val smsList = mutableListOf<SmsMessageMetaEntity>()
        val txnList = mutableListOf<FinancialTransactionEntity>()
        for (m in 0 until monthsBack) {
            val ym = anchorYearMonth.minusMonths(m.toLong())
            for (i in 0 until txnsPerMonth) {
                val ts = epochMillis(ym.year, ym.monthValue, (i % 25) + 1, 11, i)
                val id = "txn_${ym}_$i"
                val smsId = "sms_$id"
                smsList +=
                    SmsMessageMetaEntity(
                        smsId = smsId,
                        senderAddress = "AD-HDFCBK-T",
                        previewBody = "INR 1000.00 debited",
                        timestampEpochMillis = ts,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = ts,
                        updatedAt = ts,
                    )
                txnList += makeTxnEntity(id = id, sourceSmsId = smsId, ts = ts, amountPaise = 100_000L + i * 1_000L)
            }
        }
        dao.upsertSmsMessages(smsList)
        dao.upsertTransactions(txnList)
    }

    private fun waitUntil(
        timeoutMillis: Long = 4_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!predicate()) {
            assertTrue("Timed out waiting for condition", System.currentTimeMillis() < deadline)
            Thread.sleep(15L)
        }
    }
}

private data class FakeLedgerSnapshotParams(
    val txnAmountPaise: Long = 120_000L,
    val accountBalancePaise: Long = 4_500_000L,
    val includeMandate: Boolean = true,
    val mandateAmountPaise: Long = 49_900L,
    val reminderTitle: String = "Netflix AutoPay",
    val overrideMerchant: String? = null,
)

private class FakeLedgerDaoStreams(
    private val refTime: Long,
) {
    val timeBoundsFlow = MutableSharedFlow<TransactionTimeBoundsProjection>(replay = 1)
    val yearMonthsFlow = MutableSharedFlow<List<String>>(replay = 1)
    val windowTxnsFlow = MutableSharedFlow<List<FinancialTransactionEntity>>(replay = 1)
    val cadenceFlow = MutableSharedFlow<List<RecurringCadenceDebitProjection>>(replay = 1)
    val cycleTxnsFlow = MutableSharedFlow<List<FinancialTransactionEntity>>(replay = 1)
    val mandatesFlow = MutableSharedFlow<List<FinancialTransactionEntity>>(replay = 1)
    val accountsFlow = MutableSharedFlow<List<FinancialAccountEntity>>(replay = 1)
    val remindersFlow = MutableSharedFlow<List<SmartReminderEntity>>(replay = 1)
    val overridesFlow = MutableSharedFlow<List<UserTransactionOverrideEntity>>(replay = 1)

    suspend fun emitSnapshot(params: FakeLedgerSnapshotParams = FakeLedgerSnapshotParams()) {
        timeBoundsFlow.emit(TransactionTimeBoundsProjection(minTimestampMillis = refTime - 86_400_000L * 60, maxTimestampMillis = refTime))
        yearMonthsFlow.emit(listOf("2025-10", "2025-11"))
        windowTxnsFlow.emit(
            listOf(makeTxnEntity(id = "txn_nov_1", sourceSmsId = "sms_nov_1", ts = refTime, amountPaise = params.txnAmountPaise)),
        )
        cadenceFlow.emit(emptyList())
        cycleTxnsFlow.emit(emptyList())
        mandatesFlow.emit(buildMandateEntities(params))
        accountsFlow.emit(listOf(buildAccountEntity(params.accountBalancePaise)))
        remindersFlow.emit(listOf(buildReminderEntity(params)))
        overridesFlow.emit(buildOverrideEntities(params.overrideMerchant))
    }

    private fun buildMandateEntities(params: FakeLedgerSnapshotParams): List<FinancialTransactionEntity> =
        if (params.includeMandate) {
            listOf(
                makeTxnEntity(
                    id = "mandate_nov_1",
                    sourceSmsId = "sms_mandate_1",
                    ts = refTime,
                    amountPaise = params.mandateAmountPaise,
                ).copy(
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.OPEN,
                    direction = TransactionDirection.NOTICE,
                    paymentRail = PaymentRail.UPI_AUTOPAY,
                    scheduledDebitEpochMillis = refTime + 86_400_000L,
                ),
            )
        } else {
            emptyList()
        }

    private fun buildAccountEntity(balancePaise: Long): FinancialAccountEntity =
        FinancialAccountEntity(
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = balancePaise,
            availableCreditLimitPaise = null,
            cycleUpiSpendPaise = 0L,
            lastSmsTimestampMillis = refTime,
            lastSmsId = "sms_nov_1",
            createdAt = refTime,
            updatedAt = refTime,
        )

    private fun buildReminderEntity(params: FakeLedgerSnapshotParams): SmartReminderEntity =
        SmartReminderEntity(
            reminderId = "rem_1",
            sourceSmsId = "sms_mandate_1",
            linkedTransactionId = "mandate_nov_1",
            title = params.reminderTitle,
            provider = "HDFC Bank ··1234",
            amountPaise = params.mandateAmountPaise,
            dueAtEpochMillis = refTime + 86_400_000L,
            umnOrMandateRef = "UMN123",
            accountLast4 = "1234",
            state = ReminderLifecycleState.ACTIVE,
            createdAt = refTime,
            updatedAt = refTime,
        )

    private fun buildOverrideEntities(overrideMerchant: String?): List<UserTransactionOverrideEntity> =
        if (overrideMerchant != null) {
            listOf(
                UserTransactionOverrideEntity(
                    transactionId = "txn_nov_1",
                    overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                    overriddenMerchantName = overrideMerchant,
                    updatedAtEpochMillis = refTime,
                ),
            )
        } else {
            emptyList()
        }
}

private class ControlledLedgerPassbookDao(
    delegate: PassbookDao,
    private val streams: FakeLedgerDaoStreams,
) : PassbookDao by delegate {
    override fun observeTransactionTimeBounds(): Flow<TransactionTimeBoundsProjection> = streams.timeBoundsFlow

    override fun observeDistinctTransactionYearMonths(): Flow<List<String>> = streams.yearMonthsFlow

    override fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransactionEntity>> = streams.windowTxnsFlow

    override fun observeRecurringCadenceHistoryInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<RecurringCadenceDebitProjection>> = streams.cadenceFlow

    override fun observeCreditCardCycleTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransactionEntity>> = streams.cycleTxnsFlow

    override fun observeActiveMandates(): Flow<List<FinancialTransactionEntity>> = streams.mandatesFlow

    override fun observeAccounts(): Flow<List<FinancialAccountEntity>> = streams.accountsFlow

    override fun observeReminders(): Flow<List<SmartReminderEntity>> = streams.remindersFlow

    override fun observeUserOverrides(): Flow<List<UserTransactionOverrideEntity>> = streams.overridesFlow
}

private class DedupCountingLedgerEngine : PassbookLedgerEngine() {
    val persistedBuildCount = AtomicInteger(0)

    override fun buildSummaryFromPersistedRows(
        transactions: List<FinancialTransaction>,
        accounts: List<FinancialAccountRef>,
        reminders: List<SmartReminderItem>,
        userOverrides: Map<String, UserTransactionOverride>,
        referenceTimeEpochMillis: Long?,
        monthLabelOverride: String?,
    ): MonthlyPassbookSummary {
        persistedBuildCount.incrementAndGet()
        return super.buildSummaryFromPersistedRows(
            transactions = transactions,
            accounts = accounts,
            reminders = reminders,
            userOverrides = userOverrides,
            referenceTimeEpochMillis = referenceTimeEpochMillis,
            monthLabelOverride = monthLabelOverride,
        )
    }
}

private fun makeTxnEntity(
    id: String,
    sourceSmsId: String,
    ts: Long,
    amountPaise: Long,
): FinancialTransactionEntity =
    FinancialTransactionEntity(
        id = id,
        sourceSmsId = sourceSmsId,
        pairedSourceSmsId = null,
        accountId = "bank_hdfc_1234",
        counterpartyAccountId = null,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        counterpartyLast4 = null,
        state = FinancialTransactionState.POSTED_EXPENSE,
        mandateStatus = MandateLifecycleStatus.NONE,
        supersededByTransactionId = null,
        matchedMandateId = null,
        umnOrMandateRef = null,
        rrn = "rrn_$id",
        merchantRaw = "SWIGGY",
        merchantNormalized = "swiggy",
        merchantDisplayName = "Swiggy",
        amountPaise = amountPaise,
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = null,
        occurredAtEpochMillis = ts,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise = 4_500_000L,
        availableLimitAfterPaise = null,
        confidence = 0.95f,
        userOverridden = false,
        createdAt = ts,
        updatedAt = ts,
    )
