package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN53PassbookWindowedLedgerTest {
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
        engine: PassbookLedgerEngine = PassbookLedgerEngine(),
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        debounceMillis: Long = 50L,
    ): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = referenceTimeMillis,
            engine = engine,
            repository = repository,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            localMetadataStore = InMemoryPassbookLocalMetadataStore(),
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            budgetStore = InMemoryPassbookBudgetStore(),
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            ledgerDebounceMillis = debounceMillis,
        ).also(viewModelTeardown::track)

    @Test
    fun defaultMonthObservation_usesWindowedQueryNeverFullTableScan() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val countingDao = CountingPassbookDao(db.passbookDao())
            val repository = OfflinePassbookRepository(countingDao)
            seedMultiMonthHistory(db.passbookDao(), monthsBack = 18, txnsPerMonth = 10, anchorYearMonth = YearMonth.of(2025, 11))

            val vm = createViewModel(epochMillis(2025, 11, 20), repository)
            ShadowLooper.idleMainLooper()

            assertEquals("Must never call unbounded observeTransactions()", 0, countingDao.fullObserveCalls.get())
            assertTrue("Expected observeTransactionsInWindow to be called", countingDao.windowObserveCalls.get() > 0)
            assertTrue("Expected bounded window rows < 180", countingDao.lastWindowRowCount.get() in 55..70)
            assertEquals(18, vm.uiState.value.availableYearMonths.size)

            vm.previousMonth()
            ShadowLooper.idleMainLooper()
            vm.nextMonth()
            ShadowLooper.idleMainLooper()

            assertEquals(0, countingDao.fullObserveCalls.get())
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun periodScopeExpansion_quarterYearAndCustomRange_expandsWindowAndMatchesFullHistory() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val countingDao = CountingPassbookDao(db.passbookDao())
            val repository = OfflinePassbookRepository(countingDao)
            seedMultiMonthHistory(db.passbookDao(), monthsBack = 18, txnsPerMonth = 6, anchorYearMonth = YearMonth.of(2025, 11))

            val vm = createViewModel(epochMillis(2025, 11, 20), repository)
            ShadowLooper.idleMainLooper()
            assertEquals(36, countingDao.lastWindowRowCount.get())

            vm.setPeriodScope(PassbookPeriodScope.Quarter(year = 2025, quarter = 4))
            ShadowLooper.idleMainLooper()
            assertTrue(vm.uiState.value.activePeriodNetSpendPaise > 0L)

            vm.setPeriodScope(PassbookPeriodScope.Year(year = 2025))
            ShadowLooper.idleMainLooper()
            assertEquals(66, countingDao.lastWindowRowCount.get())
            assertTrue(vm.uiState.value.activePeriodNetSpendPaise > 0L)

            vm.setPeriodScope(PassbookPeriodScope.CustomRange(LocalDate.of(2024, 6, 1), LocalDate.of(2025, 11, 30)))
            ShadowLooper.idleMainLooper()
            assertEquals(108, countingDao.lastWindowRowCount.get())

            vm.setPeriodScope(PassbookPeriodScope.Month)
            vm.setReferenceTime(epochMillis(2024, 8, 15))
            ShadowLooper.idleMainLooper()
            assertEquals(YearMonth.of(2024, 8), vm.uiState.value.selectedYearMonth)
            assertTrue(vm.uiState.value.summary.netSpendPaise > 0L)
            assertEquals(0, countingDao.fullObserveCalls.get())
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun selectTransaction_outOfWindowId_resolvesViaGetTransactionByIdAndLoadsSourceSms() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val countingDao = CountingPassbookDao(db.passbookDao())
            val repository = OfflinePassbookRepository(countingDao)
            seedMultiMonthHistory(db.passbookDao(), monthsBack = 15, txnsPerMonth = 4, anchorYearMonth = YearMonth.of(2025, 11))

            val vm = createViewModel(epochMillis(2025, 11, 20), repository)
            ShadowLooper.idleMainLooper()

            val oldTxnId = "txn_2024-09_0"
            assertFalse(
                "Historical txn should not be in active 6-month window",
                vm.uiState.value.summary.allTransactions
                    .any { it.id == oldTxnId },
            )

            vm.selectTransaction(oldTxnId)
            ShadowLooper.idleMainLooper()

            val state = vm.uiState.value
            assertNotNull("Out-of-window txn must resolve via getTransactionById", state.selectedTransaction)
            assertEquals(oldTxnId, state.selectedTransaction?.id)
            assertEquals("sms_$oldTxnId", state.loadedSelectedSourceSms?.smsId)
            assertTrue(countingDao.getByIdCalls.get() >= 1)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun burstyMultiTableWrites_coalesceIntoSingleRecomputationPerDebounceWindow() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val dao = db.passbookDao()
            val countingEngine = CountingLedgerEngine()
            seedMultiMonthHistory(dao, monthsBack = 3, txnsPerMonth = 4, anchorYearMonth = YearMonth.of(2025, 11))

            val vm =
                createViewModel(
                    referenceTimeMillis = epochMillis(2025, 11, 20),
                    repository = OfflinePassbookRepository(dao),
                    engine = countingEngine,
                    dispatcher = Dispatchers.IO,
                    debounceMillis = 80L,
                )
            waitUntil { vm.uiState.value.summary.settledExpenseCount > 0 }
            val buildsAfterInit = countingEngine.persistedBuildCount.get()

            performMultiTableBurstWrites(dao, epochMillis(2025, 11, 21, 14, 0))

            waitUntil {
                vm.uiState.value.summary.allTransactions
                    .any { it.id == "txn_burst_3" } &&
                    vm.uiState.value.summary.accounts
                        .firstOrNull { it.accountId == "bank_hdfc_1234" }
                        ?.reportedBalancePaise == 9999000L
            }
            Thread.sleep(150L)

            val buildsDuringBurst = countingEngine.persistedBuildCount.get() - buildsAfterInit
            assertTrue("Expected burst of 6 writes to coalesce into 1-2 rebuilds, got $buildsDuringBurst", buildsDuringBurst in 1..2)
            assertEquals(
                "BurstEdited",
                vm.uiState.value.summary.allTransactions
                    .first { it.id == "txn_burst_1" }
                    .merchantDisplayName,
            )
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun fiveThousandHistoricalTransactions_parityAndBoundedWindowBenchmark() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val countingDao = CountingPassbookDao(db.passbookDao())
            val repository = OfflinePassbookRepository(countingDao)
            val countingEngine = CountingLedgerEngine()
            val anchorMonth = YearMonth.of(2025, 11)
            val refTimeMillis = epochMillis(2025, 11, 25, 15, 0)
            seedLargeParityDataset(db.passbookDao(), monthsBack = 36, txnsPerMonth = 140, anchorYearMonth = anchorMonth)

            val (expectedSummary, fullElapsedMs) = computeFullHistoryBaseline(db, repository, refTimeMillis)
            val windowedStartNanos = System.nanoTime()
            val vm = createViewModel(refTimeMillis, repository, countingEngine)
            ShadowLooper.idleMainLooper()
            val windowedElapsedMs = (System.nanoTime() - windowedStartNanos) / 1_000_000.0

            val state = vm.uiState.value
            val windowRowsLoaded = countingDao.lastWindowRowCount.get()
            assertEquals(0, countingDao.fullObserveCalls.get())
            assertTrue("Expected bounded window rows << 5041, got $windowRowsLoaded", windowRowsLoaded in 800..900)
            assertParityWithBaseline(expectedSummary, state, anchorMonth)

            println(
                "WAVE_N53_BENCHMARK totalRows=5041 windowRows=$windowRowsLoaded " +
                    "fullEngineMs=${"%.2f".format(fullElapsedMs)} windowedVmMs=${"%.2f".format(windowedElapsedMs)} " +
                    "rebuilds=${countingEngine.persistedBuildCount.get()}",
            )
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun fullSettledCsvExport_exportsAllHistoricalMonthsBeyondActiveWindowAndPopulatesCount() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val countingDao = CountingPassbookDao(db.passbookDao())
            val repository = OfflinePassbookRepository(countingDao)
            val anchorMonth = YearMonth.of(2025, 11)
            seedMultiMonthHistory(db.passbookDao(), monthsBack = 12, txnsPerMonth = 3, anchorYearMonth = anchorMonth)

            val vm = createViewModel(epochMillis(2025, 11, 20), repository)
            ShadowLooper.idleMainLooper()

            assertTrue(
                "Windowed settledActivity should be strictly smaller than full 36-row history",
                vm.uiState.value.summary.settledActivity.size < 36,
            )

            vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(36, vm.uiState.value.fullSettledExportCount)

            val fullOut = ByteArrayOutputStream()
            vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { fullOut }
            ShadowLooper.idleMainLooper()

            val fullCsvLines = fullOut.toString(Charsets.UTF_8).trim().lines()
            assertEquals(37, fullCsvLines.size)
            assertTrue("Expected oldest out-of-window month (2024-12) in CSV", fullCsvLines.any { it.contains("2024-12-") })
            assertTrue("Expected active anchor month (2025-11) in CSV", fullCsvLines.any { it.contains("2025-11-") })
            assertEquals(
                PassbookCsvExportFeedback.Success(36, PassbookCsvExportScope.FULL_SETTLED),
                vm.uiState.value.csvExportFeedback,
            )

            val filteredOut = ByteArrayOutputStream()
            val expectedFilteredCount = vm.uiState.value.filteredSettledActivity.size
            vm.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { filteredOut }
            ShadowLooper.idleMainLooper()
            assertEquals(
                expectedFilteredCount + 1,
                filteredOut
                    .toString(Charsets.UTF_8)
                    .trim()
                    .lines()
                    .size,
            )
            assertEquals("Must never call unbounded observeTransactions()", 0, countingDao.fullObserveCalls.get())
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun fullSettledCsvExport_appliesOverridesHiddenAccountsAndManualCashAcrossFullHistory() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val dao = db.passbookDao()
            val countingDao = CountingPassbookDao(dao)
            val repository = OfflinePassbookRepository(countingDao)
            seedMultiMonthHistory(dao, monthsBack = 12, txnsPerMonth = 2, anchorYearMonth = YearMonth.of(2025, 11))
            seedHiddenAccountAndOverrides(dao, epochMillis(2024, 12, 5, 11, 0))

            val metadataStore =
                InMemoryPassbookLocalMetadataStore(
                    initialHiddenAccountIds = setOf("card_hidden_9999"),
                    initialManualExpenses =
                        listOf(
                            ManualCashExpense(
                                id = "manual_cash_old_1",
                                merchantName = "HistoricalCashVendor",
                                amountPaise = 45000L,
                                occurredAtEpochMillis = epochMillis(2024, 12, 12, 16, 30),
                            ),
                        ),
                )
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = epochMillis(2025, 11, 20),
                    repository = repository,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    localMetadataStore = metadataStore,
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                ).also(viewModelTeardown::track)
            ShadowLooper.idleMainLooper()

            // 24 seeded bank txns - 1 overridden to UPCOMING_MANDATE + 1 manual cash (hidden account excluded) = 24
            vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(24, vm.uiState.value.fullSettledExportCount)

            val fullOut = ByteArrayOutputStream()
            vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { fullOut }
            ShadowLooper.idleMainLooper()

            val csv = fullOut.toString(Charsets.UTF_8)
            assertEquals(25, csv.trim().lines().size)
            assertTrue("Expected overridden out-of-window merchant in CSV", csv.contains("HistoricalOverrideMerchant"))
            assertTrue("Expected manual cash entry in CSV", csv.contains("HistoricalCashVendor"))
            assertFalse("Hidden account transaction must be excluded from CSV", csv.contains("HiddenAccountMerchant"))
            assertFalse("Transaction overridden to UPCOMING_MANDATE must be excluded", csv.contains("DemotedMandateMerchant"))
            assertEquals("Must never call unbounded observeTransactions()", 0, countingDao.fullObserveCalls.get())
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    @Test
    fun fullSettledCsvExport_abortsWithoutWritingIfFinanceLocksWhileSnapshotLoads() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val authManager = FinanceAuthSessionManager()
            val countingDao =
                CountingPassbookDao(
                    delegate = db.passbookDao(),
                    onGetTransactionsSnapshot = {
                        authManager.setFinanceLockEnabled(true)
                        authManager.lockSession()
                    },
                )
            val repository = OfflinePassbookRepository(countingDao)
            seedMultiMonthHistory(db.passbookDao(), monthsBack = 12, txnsPerMonth = 2, anchorYearMonth = YearMonth.of(2025, 11))

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = epochMillis(2025, 11, 20),
                    repository = repository,
                    financeAuthSessionManager = authManager,
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                ).also(viewModelTeardown::track)
            ShadowLooper.idleMainLooper()
            assertFalse(vm.uiState.value.isFinanceLocked)

            val openStreamCalls = AtomicInteger(0)
            val out = ByteArrayOutputStream()
            vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) {
                openStreamCalls.incrementAndGet()
                out
            }
            ShadowLooper.idleMainLooper()

            assertTrue(vm.uiState.value.isFinanceLocked)
            assertFalse("isExportingCsv must be cleared after abort", vm.uiState.value.isExportingCsv)
            assertEquals("Output stream must not be opened when finance locks mid-load", 0, openStreamCalls.get())
            assertEquals("No CSV bytes should be written when aborted", 0, out.size())
            assertEquals(0, countingDao.fullObserveCalls.get())
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            db.close()
        }
    }

    private fun computeFullHistoryBaseline(
        db: PrivateSmsDatabase,
        repository: OfflinePassbookRepository,
        refTimeMillis: Long,
    ): Pair<MonthlyPassbookSummary, Double> {
        val fullTransactions = runBlocking { db.passbookDao().getTransactionsSnapshot().map { it.toDomain() } }
        val fullAccounts = runBlocking { repository.observeAccounts().first() }
        val fullReminders = runBlocking { repository.observeReminders().first() }
        val fullOverrides = runBlocking { repository.observeUserOverrides().first() }
        assertEquals(5_041, fullTransactions.size)

        val startNanos = System.nanoTime()
        val expected =
            PassbookLedgerEngine().buildSummaryFromPersistedRows(
                transactions = fullTransactions,
                accounts = fullAccounts,
                reminders = fullReminders,
                userOverrides = fullOverrides,
                referenceTimeEpochMillis = refTimeMillis,
            )
        return expected to ((System.nanoTime() - startNanos) / 1_000_000.0)
    }

    private fun assertParityWithBaseline(
        expectedSummary: MonthlyPassbookSummary,
        state: PassbookUiState,
        anchorMonth: YearMonth,
    ) {
        val actual = state.summary
        assertEquals(expectedSummary.netSpendPaise, actual.netSpendPaise)
        assertEquals(expectedSummary.settledExpenseCount, actual.settledExpenseCount)
        assertEquals(expectedSummary.excludedInternalTransferPaise, actual.excludedInternalTransferPaise)
        assertEquals(expectedSummary.excludedMandateCapPaise, actual.excludedMandateCapPaise)
        assertEquals(expectedSummary.foreignCurrencySpendByCode, actual.foreignCurrencySpendByCode)
        assertEquals(expectedSummary.openUpcomingMandates.map { it.id }, actual.openUpcomingMandates.map { it.id })
        assertEquals(expectedSummary.syncedReminders.map { it.reminderId }, actual.syncedReminders.map { it.reminderId })
        assertEquals(expectedSummary.accounts, actual.accounts)
        assertEquals(36, state.availableYearMonths.size)

        val expectedSpendTrend =
            PassbookAnalyticsCalculator.computeSpendTrend(expectedSummary.settledActivity, anchorMonth, null)
        val expectedCashflowTrend =
            PassbookAnalyticsCalculator.computeCashflowTrend(expectedSummary.settledActivity, anchorMonth, null)
        assertEquals(expectedSpendTrend, state.spendTrendComparison)
        assertEquals(expectedCashflowTrend, state.cashflowTrendSummary)
    }

    private fun performMultiTableBurstWrites(
        dao: PassbookDao,
        burstTs: Long,
    ) = runBlocking {
        for (i in 1..3) {
            val smsId = "sms_burst_$i"
            dao.upsertSmsMessages(listOf(makeSmsEntity(smsId, "INR 500 debited at BurstMerchant$i", burstTs + i * 1_000L)))
            dao.upsertTransactions(
                listOf(
                    makeTxnEntity(
                        SeedTxnSpec(
                            id = "txn_burst_$i",
                            sourceSmsId = smsId,
                            merchant = "BurstMerchant$i",
                            amountPaise = 50000L,
                            occurredAt = burstTs + i * 1_000L,
                        ),
                    ),
                ),
            )
        }
        dao.upsertAccounts(listOf(makeBankAccountEntity(9999000L, burstTs, "sms_burst_3")))
        dao.upsertReminders(
            listOf(
                SmartReminderEntity(
                    reminderId = "rem_burst_1",
                    sourceSmsId = "sms_burst_1",
                    linkedTransactionId = "txn_burst_1",
                    title = "Burst Reminder",
                    provider = "BurstMerchant1",
                    amountPaise = 50000L,
                    dueAtEpochMillis = burstTs + 86_400_000L,
                    umnOrMandateRef = "umn_burst",
                    accountLast4 = "1234",
                    state = ReminderLifecycleState.ACTIVE,
                    createdAt = burstTs,
                    updatedAt = burstTs,
                ),
            ),
        )
        dao.upsertUserOverride(
            UserTransactionOverrideEntity(
                transactionId = "txn_burst_1",
                overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                overriddenMerchantName = "BurstEdited",
                updatedAtEpochMillis = burstTs,
            ),
        )
    }

    private fun seedMultiMonthHistory(
        dao: PassbookDao,
        monthsBack: Int,
        txnsPerMonth: Int,
        anchorYearMonth: YearMonth,
    ) = runBlocking {
        val smsList = mutableListOf<SmsMessageMetaEntity>()
        val txns = mutableListOf<FinancialTransactionEntity>()
        val now = epochMillis(anchorYearMonth.year, anchorYearMonth.monthValue, 20)

        for (offset in (monthsBack - 1) downTo 0) {
            val ym = anchorYearMonth.minusMonths(offset.toLong())
            for (i in 0 until txnsPerMonth) {
                val id = "txn_${ym}_$i"
                val smsId = "sms_$id"
                val ts = epochMillis(ym.year, ym.monthValue, (i % 25) + 1, 10 + (i % 10), 0)
                smsList += makeSmsEntity(smsId, "INR ${100 + i * 10} debited at Merchant$i", ts)
                txns += makeTxnEntity(SeedTxnSpec(id, smsId, "Merchant$i", (100L + i * 10L) * 100L, ts))
            }
        }
        dao.upsertSmsMessages(smsList)
        dao.upsertAccounts(listOf(makeBankAccountEntity(2500000L, now, smsList.last().smsId)))
        dao.upsertTransactions(txns)
    }

    private fun seedLargeParityDataset(
        dao: PassbookDao,
        monthsBack: Int,
        txnsPerMonth: Int,
        anchorYearMonth: YearMonth,
    ) = runBlocking {
        val smsList = ArrayList<SmsMessageMetaEntity>(monthsBack * txnsPerMonth + 1)
        val txns = ArrayList<FinancialTransactionEntity>(monthsBack * txnsPerMonth + 1)
        val now = epochMillis(anchorYearMonth.year, anchorYearMonth.monthValue, 25)

        val mandateYm = anchorYearMonth.minusMonths(18)
        val mandateTs = epochMillis(mandateYm.year, mandateYm.monthValue, 10, 9, 0)
        smsList += makeSmsEntity("sms_old_open_mandate", "AutoPay mandate scheduled for Netflix INR 649", mandateTs)
        txns +=
            makeTxnEntity(
                SeedTxnSpec(
                    id = "txn_old_open_mandate",
                    sourceSmsId = "sms_old_open_mandate",
                    merchant = "Netflix",
                    amountPaise = 64900L,
                    occurredAt = mandateTs,
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.OPEN,
                    scheduledDebitEpochMillis = now + 86_400_000L,
                ),
            )

        for (offset in (monthsBack - 1) downTo 0) {
            val ym = anchorYearMonth.minusMonths(offset.toLong())
            for (i in 0 until txnsPerMonth) {
                val (sms, txn) = buildParityRow(ym, i)
                smsList += sms
                txns += txn
            }
        }
        val totalRuPayCycleSpend =
            txns
                .asSequence()
                .filter { it.accountId == "card_icici_5678" && it.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND }
                .sumOf { it.amountPaise }
        dao.upsertSmsMessages(smsList)
        seedParityAccountsAndReminders(dao, now, mandateTs, smsList.last().smsId, totalRuPayCycleSpend)
        dao.upsertTransactions(txns)
    }

    private fun resolveParityMerchant(
        index: Int,
        currency: String,
    ): String =
        when {
            index == 1 -> "Acme Payroll"
            index == 2 -> "Self Transfer"
            currency != "INR" -> "CloudService"
            else -> "Merchant_${index % 12}"
        }

    private fun buildParityRow(
        ym: YearMonth,
        index: Int,
    ): Pair<SmsMessageMetaEntity, FinancialTransactionEntity> {
        val id = "txn_p_${ym}_$index"
        val smsId = "sms_$id"
        val ts = epochMillis(ym.year, ym.monthValue, (index % 27) + 1, 8 + (index % 12), index % 60)
        val currency =
            when {
                index % 20 != 0 -> "INR"
                index % 40 == 0 -> "USD"
                else -> "EUR"
            }
        val isRuPay = index % 15 == 3
        val state =
            when {
                index == 2 -> FinancialTransactionState.INTERNAL_TRANSFER
                isRuPay -> FinancialTransactionState.CREDIT_CARD_UPI_SPEND
                else -> FinancialTransactionState.POSTED_EXPENSE
            }
        val merchant = resolveParityMerchant(index, currency)
        val sms = makeSmsEntity(smsId, "$currency ${250 + index} at $merchant", ts)
        val txn =
            makeTxnEntity(
                SeedTxnSpec(
                    id = id,
                    sourceSmsId = smsId,
                    merchant = merchant,
                    amountPaise = if (index == 1) 8500000L else (250L + index) * 100L,
                    occurredAt = ts,
                    accountId = if (isRuPay) "card_icici_5678" else "bank_hdfc_1234",
                    accountKind = if (isRuPay) AccountKind.RUPAY_CREDIT_CARD else AccountKind.BANK_ACCOUNT,
                    last4 = if (isRuPay) "5678" else "1234",
                    currencyCode = currency,
                    state = state,
                    direction = if (index == 1) TransactionDirection.CREDIT else TransactionDirection.DEBIT,
                ),
            )
        return sms to txn
    }
}

private suspend fun seedParityAccountsAndReminders(
    dao: PassbookDao,
    now: Long,
    mandateTs: Long,
    lastSmsId: String,
    totalRuPayCycleSpend: Long,
) {
    dao.upsertAccounts(
        listOf(
            makeBankAccountEntity(4250000L, now, lastSmsId),
            FinancialAccountEntity(
                accountId = "card_icici_5678",
                institution = "ICICI Bank",
                displayName = "ICICI RuPay",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                last4 = "5678",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 15000000L,
                cycleUpiSpendPaise = totalRuPayCycleSpend,
                lastSmsTimestampMillis = now,
                lastSmsId = lastSmsId,
                createdAt = now,
                updatedAt = now,
            ),
        ),
    )
    dao.upsertReminders(
        listOf(
            SmartReminderEntity(
                reminderId = "rem_old_open_mandate",
                sourceSmsId = "sms_old_open_mandate",
                linkedTransactionId = "txn_old_open_mandate",
                title = "Netflix AutoPay",
                provider = "Netflix",
                amountPaise = 64900L,
                dueAtEpochMillis = now + 86_400_000L,
                umnOrMandateRef = "umn_old_open",
                accountLast4 = "1234",
                state = ReminderLifecycleState.ACTIVE,
                createdAt = mandateTs,
                updatedAt = now,
            ),
        ),
    )
}

private fun makeSmsEntity(
    smsId: String,
    body: String,
    timestampMillis: Long,
): SmsMessageMetaEntity =
    SmsMessageMetaEntity(
        smsId = smsId,
        senderAddress = "AD-HDFCBK-T",
        previewBody = body,
        timestampEpochMillis = timestampMillis,
        simSlot = 0,
        category = "Transactions",
        createdAt = timestampMillis,
        updatedAt = timestampMillis,
    )

private fun makeBankAccountEntity(
    balancePaise: Long,
    timestampMillis: Long,
    lastSmsId: String,
): FinancialAccountEntity =
    FinancialAccountEntity(
        accountId = "bank_hdfc_1234",
        institution = "HDFC Bank",
        displayName = "HDFC Savings",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        reportedBalancePaise = balancePaise,
        availableCreditLimitPaise = null,
        cycleUpiSpendPaise = 0L,
        lastSmsTimestampMillis = timestampMillis,
        lastSmsId = lastSmsId,
        createdAt = timestampMillis,
        updatedAt = timestampMillis,
    )

private data class SeedTxnSpec(
    val id: String,
    val sourceSmsId: String,
    val merchant: String,
    val amountPaise: Long,
    val occurredAt: Long,
    val accountId: String = "bank_hdfc_1234",
    val accountKind: AccountKind = AccountKind.BANK_ACCOUNT,
    val last4: String = "1234",
    val currencyCode: String = "INR",
    val state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
    val mandateStatus: MandateLifecycleStatus = MandateLifecycleStatus.NONE,
    val direction: TransactionDirection = TransactionDirection.DEBIT,
    val scheduledDebitEpochMillis: Long? = null,
)

private fun makeTxnEntity(spec: SeedTxnSpec): FinancialTransactionEntity =
    FinancialTransactionEntity(
        id = spec.id,
        sourceSmsId = spec.sourceSmsId,
        pairedSourceSmsId = null,
        accountId = spec.accountId,
        counterpartyAccountId = null,
        institution = if (spec.accountKind == AccountKind.RUPAY_CREDIT_CARD) "ICICI Bank" else "HDFC Bank",
        accountKind = spec.accountKind,
        last4 = spec.last4,
        counterpartyLast4 = null,
        state = spec.state,
        mandateStatus = spec.mandateStatus,
        supersededByTransactionId = null,
        matchedMandateId = null,
        umnOrMandateRef = if (spec.state == FinancialTransactionState.UPCOMING_MANDATE) "umn_${spec.id}" else null,
        rrn = "rrn_${spec.id}",
        merchantRaw = spec.merchant.uppercase(),
        merchantNormalized = spec.merchant.lowercase(),
        merchantDisplayName = spec.merchant,
        amountPaise = spec.amountPaise,
        currencyCode = spec.currencyCode,
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = spec.scheduledDebitEpochMillis,
        occurredAtEpochMillis = spec.occurredAt,
        paymentRail = if (spec.accountKind == AccountKind.RUPAY_CREDIT_CARD) PaymentRail.RUPAY_CREDIT_UPI else PaymentRail.UPI,
        direction = spec.direction,
        reportedBalanceAfterPaise = null,
        availableLimitAfterPaise = null,
        confidence = 0.95f,
        userOverridden = false,
        createdAt = spec.occurredAt,
        updatedAt = spec.occurredAt,
    )

private fun waitUntil(
    timeoutMillis: Long = 3_000L,
    predicate: () -> Boolean,
) {
    val deadline = System.currentTimeMillis() + timeoutMillis
    while (System.currentTimeMillis() < deadline) {
        ShadowLooper.idleMainLooper()
        if (predicate()) return
        Thread.sleep(15L)
    }
    assertTrue("Condition not met within ${timeoutMillis}ms", predicate())
}

private fun seedHiddenAccountAndOverrides(
    dao: PassbookDao,
    oldMonthTs: Long,
) = runBlocking {
    dao.upsertSmsMessages(
        listOf(
            SmsMessageMetaEntity(
                smsId = "sms_hidden_old_1",
                senderAddress = "AD-HDFCBK-T",
                previewBody = "INR 900 debited at HiddenAccountMerchant",
                timestampEpochMillis = oldMonthTs,
                simSlot = 0,
                category = "Transactions",
                createdAt = oldMonthTs,
                updatedAt = oldMonthTs,
            ),
        ),
    )
    dao.upsertAccounts(listOf(makeHiddenCardAccountEntity(oldMonthTs)))
    dao.upsertTransactions(listOf(makeHiddenCardTxnEntity(oldMonthTs)))
    dao.upsertUserOverride(
        UserTransactionOverrideEntity(
            transactionId = "txn_2024-12_0",
            overriddenState = FinancialTransactionState.POSTED_EXPENSE,
            overriddenMerchantName = "HistoricalOverrideMerchant",
            updatedAtEpochMillis = oldMonthTs + 60_000L,
        ),
    )
    dao.upsertUserOverride(
        UserTransactionOverrideEntity(
            transactionId = "txn_2024-12_1",
            overriddenState = FinancialTransactionState.UPCOMING_MANDATE,
            overriddenMerchantName = "DemotedMandateMerchant",
            updatedAtEpochMillis = oldMonthTs + 120_000L,
        ),
    )
}

private fun makeHiddenCardAccountEntity(timestampMillis: Long): FinancialAccountEntity =
    FinancialAccountEntity(
        accountId = "card_hidden_9999",
        institution = "Axis Bank",
        displayName = "Axis Hidden Card",
        accountKind = AccountKind.CREDIT_CARD,
        last4 = "9999",
        reportedBalancePaise = null,
        availableCreditLimitPaise = 5000000L,
        cycleUpiSpendPaise = 0L,
        lastSmsTimestampMillis = timestampMillis,
        lastSmsId = "sms_hidden_old_1",
        createdAt = timestampMillis,
        updatedAt = timestampMillis,
    )

private fun makeHiddenCardTxnEntity(timestampMillis: Long): FinancialTransactionEntity =
    FinancialTransactionEntity(
        id = "txn_hidden_old_1",
        sourceSmsId = "sms_hidden_old_1",
        pairedSourceSmsId = null,
        accountId = "card_hidden_9999",
        counterpartyAccountId = null,
        institution = "Axis Bank",
        accountKind = AccountKind.CREDIT_CARD,
        last4 = "9999",
        counterpartyLast4 = null,
        state = FinancialTransactionState.POSTED_EXPENSE,
        mandateStatus = MandateLifecycleStatus.NONE,
        supersededByTransactionId = null,
        matchedMandateId = null,
        umnOrMandateRef = null,
        rrn = "rrn_txn_hidden_old_1",
        merchantRaw = "HIDDENACCOUNTMERCHANT",
        merchantNormalized = "hiddenaccountmerchant",
        merchantDisplayName = "HiddenAccountMerchant",
        amountPaise = 90000L,
        currencyCode = "INR",
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = null,
        occurredAtEpochMillis = timestampMillis,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise = null,
        availableLimitAfterPaise = null,
        confidence = 0.95f,
        userOverridden = false,
        createdAt = timestampMillis,
        updatedAt = timestampMillis,
    )

private class CountingPassbookDao(
    private val delegate: PassbookDao,
    private val onGetTransactionsSnapshot: (() -> Unit)? = null,
) : PassbookDao by delegate {
    val fullObserveCalls = AtomicInteger(0)
    val windowObserveCalls = AtomicInteger(0)
    val lastWindowRowCount = AtomicInteger(0)
    val getByIdCalls = AtomicInteger(0)

    override fun observeTransactions(): Flow<List<FinancialTransactionEntity>> {
        fullObserveCalls.incrementAndGet()
        return delegate.observeTransactions()
    }

    override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
        onGetTransactionsSnapshot?.invoke()
        return delegate.getTransactionsSnapshot()
    }

    override fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<FinancialTransactionEntity>> {
        windowObserveCalls.incrementAndGet()
        return delegate
            .observeTransactionsInWindow(startInclusiveMillis, endExclusiveMillis)
            .onEach { rows -> lastWindowRowCount.set(rows.size) }
    }

    override suspend fun getTransactionById(transactionId: String): FinancialTransactionEntity? {
        getByIdCalls.incrementAndGet()
        return delegate.getTransactionById(transactionId)
    }
}

private class CountingLedgerEngine : PassbookLedgerEngine() {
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
