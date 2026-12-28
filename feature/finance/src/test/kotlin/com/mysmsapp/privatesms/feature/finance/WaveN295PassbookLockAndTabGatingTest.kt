package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.TransactionTimeBoundsProjection
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WaveN295PassbookLockAndTabGatingTest {
    private val mainDispatcher = StandardTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll { mainDispatcher.scheduler.runCurrent() }
        Dispatchers.resetMain()
        database.close()
    }

    private class SpyPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val ledgerSubscriptionCount = AtomicInteger(0)

        override fun observeTransactionTimeBounds(): Flow<TransactionTimeBoundsProjection> =
            delegate.observeTransactionTimeBounds().onStart { ledgerSubscriptionCount.incrementAndGet() }

        override fun observeDistinctTransactionYearMonths(): Flow<List<String>> =
            delegate.observeDistinctTransactionYearMonths().onStart { ledgerSubscriptionCount.incrementAndGet() }

        override fun observeTransactionsInWindow(
            startInclusiveMillis: Long,
            endExclusiveMillis: Long,
        ): Flow<List<FinancialTransactionEntity>> =
            delegate
                .observeTransactionsInWindow(startInclusiveMillis, endExclusiveMillis)
                .onStart { ledgerSubscriptionCount.incrementAndGet() }

        override fun observeRecurringCadenceHistoryInWindow(
            startInclusiveMillis: Long,
            endExclusiveMillis: Long,
        ): Flow<List<RecurringCadenceDebitProjection>> =
            delegate
                .observeRecurringCadenceHistoryInWindow(startInclusiveMillis, endExclusiveMillis)
                .onStart { ledgerSubscriptionCount.incrementAndGet() }

        override fun observeActiveMandates(): Flow<List<FinancialTransactionEntity>> =
            delegate.observeActiveMandates().onStart { ledgerSubscriptionCount.incrementAndGet() }

        override fun observeAccounts(): Flow<List<FinancialAccountEntity>> =
            delegate.observeAccounts().onStart { ledgerSubscriptionCount.incrementAndGet() }

        override fun observeReminders(): Flow<List<SmartReminderEntity>> =
            delegate.observeReminders().onStart { ledgerSubscriptionCount.incrementAndGet() }

        override fun observeUserOverrides(): Flow<List<UserTransactionOverrideEntity>> =
            delegate.observeUserOverrides().onStart { ledgerSubscriptionCount.incrementAndGet() }
    }

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 10,
    ): Long = Instant.parse("%04d-%02d-%02dT%02d:00:00Z".format(year, month, day, hour)).toEpochMilli()

    private fun createLockedAuthSession(): FinanceAuthSessionManager {
        val pinStore = InMemoryFinancePinStore()
        val session = FinanceAuthSessionManager(pinStore = pinStore, pbkdf2Iterations = 10_000)
        session.configureFinancePin("1234".toCharArray())
        session.setFinanceLockEnabled(true)
        session.lockSession()
        return session
    }

    private fun sampleMessages(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord("sms-1", "AD-HDFCBK", "Rs 649.00 debited for NETFLIX on HDFC Bank A/C *1234", utcEpoch(2026, 2, 10)),
            PassbookSmsRecord("sms-2", "AD-HDFCBK", "Rs 649.00 debited for NETFLIX on HDFC Bank A/C *1234", utcEpoch(2026, 3, 10)),
            PassbookSmsRecord("sms-3", "AD-HDFCBK", "Rs 500.00 debited for SWIGGY on HDFC Bank A/C *1234", utcEpoch(2026, 3, 12)),
            PassbookSmsRecord("sms-4", "AD-ICICIB", "Rs 1200.00 debited for UBER on ICICI Bank A/C *5678", utcEpoch(2026, 3, 15)),
        )

    private fun assertZeroAnalyticsComputes(cache: PassbookDerivedCache) {
        assertEquals(0, cache.categoryTotalsComputeCount.get())
        assertEquals(0, cache.topMerchantSpendsComputeCount.get())
        assertEquals(0, cache.spendTrendComparisonComputeCount.get())
        assertEquals(0, cache.cashflowTrendSummaryComputeCount.get())
        assertEquals(0, cache.recurringBillsSummaryComputeCount.get())
    }

    private fun seedPersistedCorpus(
        repo: OfflinePassbookRepository,
        engine: PassbookLedgerEngine,
        refTime: Long,
    ) {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val persistedSummary = engine.processCorpus(corpus, referenceTimeEpochMillis = refTime, monthLabelOverride = "Nov 2026")
        runBlocking {
            repo.persistComputedLedger(
                messages = corpus,
                summary = persistedSummary,
                nowMillis = refTime,
                clearExistingDerived = true,
            )
        }
    }

    @Test
    fun `locked PassbookViewModel performs zero analytics computes and zero ledger subscriptions until unlock`() =
        runTest(mainDispatcher) {
            val spyDao = SpyPassbookDao(database.passbookDao())
            val repo = OfflinePassbookRepository(spyDao)
            val engine = PassbookLedgerEngine()
            val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS
            seedPersistedCorpus(repo, engine, refTime)

            val authSession = createLockedAuthSession()
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val localMetadataStore = InMemoryPassbookLocalMetadataStore()
            val categoryOverrideStore = InMemoryPassbookCategoryOverrideStore()
            val recurringStore = InMemoryPassbookRecurringCommitmentStore()
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = refTime,
                    engine = engine,
                    repository = repo,
                    financeAuthSessionManager = authSession,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                    categoryOverrideStore = categoryOverrideStore,
                    localMetadataStore = localMetadataStore,
                    recurringCommitmentStore = recurringStore,
                ).also(viewModelTeardown::track)
            advanceUntilIdle()

            val cache = vm.uiState.value.derivedCache
            assertTrue(vm.uiState.value.isFinanceLocked)
            assertEquals(0, spyDao.ledgerSubscriptionCount.get())
            assertZeroAnalyticsComputes(cache)

            localMetadataStore.upsertManualCashExpense(
                ManualCashExpense(
                    id = "manual-locked-1",
                    merchantName = "Tea Stall",
                    amountPaise = 5_000L,
                    occurredAtEpochMillis = refTime,
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                ),
            )
            categoryOverrideStore.setCategoryOverride("txn-1", PassbookExpenseCategory.SHOPPING)
            recurringStore.setLifecycleState("netflix", PassbookCommitmentLifecycleState.PAUSED)
            vm.selectTab(PassbookTab.BUDGETS_AND_BILLS)
            vm.selectTab(PassbookTab.OVERVIEW)
            advanceUntilIdle()

            assertEquals(0, spyDao.ledgerSubscriptionCount.get())
            assertZeroAnalyticsComputes(cache)

            authSession.unlockWithBiometricSuccess()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isFinanceLocked)
            assertTrue("Expected repository ledger subscriptions after unlock", spyDao.ledgerSubscriptionCount.get() > 0)
            assertTrue(cache.categoryTotalsComputeCount.get() > 0)
            assertTrue(cache.topMerchantSpendsComputeCount.get() > 0)
            assertTrue(cache.spendTrendComparisonComputeCount.get() > 0)
            assertTrue(cache.cashflowTrendSummaryComputeCount.get() > 0)
            assertEquals(0, cache.recurringBillsSummaryComputeCount.get())
            assertNull(
                vm.uiState.value.precomputedAnalytics
                    ?.recurringBillsSummary,
            )
        }

    private fun assertOverviewCountsUnchanged(
        cache: PassbookDerivedCache,
        expected: List<Int>,
    ) {
        assertEquals(expected[0], cache.categoryTotalsComputeCount.get())
        assertEquals(expected[1], cache.topMerchantSpendsComputeCount.get())
        assertEquals(expected[2], cache.spendTrendComparisonComputeCount.get())
        assertEquals(expected[3], cache.cashflowTrendSummaryComputeCount.get())
    }

    @Test
    fun `unlocked PassbookViewModel scopes analytics strictly by active tab`() =
        runTest(mainDispatcher) {
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = utcEpoch(2026, 3, 20),
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                ).also(viewModelTeardown::track)
            vm.ingestMessages(sampleMessages(), referenceTimeMillis = utcEpoch(2026, 3, 20))
            advanceUntilIdle()

            val cache = vm.uiState.value.derivedCache
            val hdfcId =
                vm.uiState.value.summary.accounts
                    .first { it.last4 == "1234" }
                    .accountId

            // OVERVIEW: 4 Overview slices computed, recurringBillsSummary skipped (0)
            assertTrue(cache.categoryTotalsComputeCount.get() >= 1)
            assertEquals(0, cache.recurringBillsSummaryComputeCount.get())
            assertNull(
                vm.uiState.value.precomputedAnalytics
                    ?.recurringBillsSummary,
            )

            // Updating account filter on OVERVIEW recomputes Overview slices only
            val catBeforeEdit = cache.categoryTotalsComputeCount.get()
            vm.toggleAccountFilter(hdfcId)
            advanceUntilIdle()
            assertEquals(catBeforeEdit + 1, cache.categoryTotalsComputeCount.get())
            assertEquals(0, cache.recurringBillsSummaryComputeCount.get())

            // BUDGETS_AND_BILLS: computes only recurringBillsSummary; Overview slices retained
            val overviewBefore =
                listOf(
                    cache.categoryTotalsComputeCount.get(),
                    cache.topMerchantSpendsComputeCount.get(),
                    cache.spendTrendComparisonComputeCount.get(),
                    cache.cashflowTrendSummaryComputeCount.get(),
                )
            vm.selectTab(PassbookTab.BUDGETS_AND_BILLS)
            advanceUntilIdle()
            assertOverviewCountsUnchanged(cache, overviewBefore)
            assertEquals(1, cache.recurringBillsSummaryComputeCount.get())
            assertNotNull(
                vm.uiState.value.precomputedAnalytics
                    ?.recurringBillsSummary,
            )
            assertNotNull(
                vm.uiState.value.precomputedAnalytics
                    ?.categorySpendBreakdown,
            )
        }

    @Test
    fun `filter edits on BUDGETS_AND_BILLS and ACTIVITY invalidate stale analytics slices`() =
        runTest(mainDispatcher) {
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = utcEpoch(2026, 3, 20),
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                ).also(viewModelTeardown::track)
            vm.ingestMessages(sampleMessages(), referenceTimeMillis = utcEpoch(2026, 3, 20))
            advanceUntilIdle()

            val cache = vm.uiState.value.derivedCache
            val hdfcId =
                vm.uiState.value.summary.accounts
                    .first { it.last4 == "1234" }
                    .accountId

            vm.selectTab(PassbookTab.BUDGETS_AND_BILLS)
            advanceUntilIdle()
            val overviewBefore =
                listOf(
                    cache.categoryTotalsComputeCount.get(),
                    cache.topMerchantSpendsComputeCount.get(),
                    cache.spendTrendComparisonComputeCount.get(),
                    cache.cashflowTrendSummaryComputeCount.get(),
                )

            // Filter change on BUDGETS_AND_BILLS recomputes only recurring and invalidates Overview slices
            vm.toggleAccountFilter(hdfcId)
            advanceUntilIdle()
            assertOverviewCountsUnchanged(cache, overviewBefore)
            assertEquals(2, cache.recurringBillsSummaryComputeCount.get())
            val afterBudgetsFilter = vm.uiState.value.precomputedAnalytics
            assertNull(afterBudgetsFilter?.categorySpendBreakdown)
            assertNull(afterBudgetsFilter?.topMerchantSpends)
            assertNull(afterBudgetsFilter?.spendTrendComparison)
            assertNull(afterBudgetsFilter?.cashflowTrendSummary)

            // ACTIVITY: filter edits compute 0 slices and invalidate stale recurring slice
            vm.selectTab(PassbookTab.ACTIVITY)
            advanceUntilIdle()
            vm.toggleAccountFilter(hdfcId)
            vm.setPeriodScope(PassbookPeriodScope.Year(2026))
            advanceUntilIdle()
            assertOverviewCountsUnchanged(cache, overviewBefore)
            assertEquals(2, cache.recurringBillsSummaryComputeCount.get())
            assertNull(
                vm.uiState.value.precomputedAnalytics
                    ?.recurringBillsSummary,
            )
        }

    @Test
    fun `synthetic 3000-transaction ledger verifies post-fix lock and tab compute counts`() {
        val syntheticState = buildSynthetic3000State()

        // 1. Locked state precompute: 0 slices
        val lockedState = syntheticState.copy(isFinanceLocked = true, derivedCache = PassbookDerivedCache())
        lockedState.derivedCache.precomputeAnalytics(lockedState)
        assertEquals(0, lockedState.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(0, lockedState.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(0, lockedState.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(0, lockedState.derivedCache.cashflowTrendSummaryComputeCount.get())
        assertEquals(0, lockedState.derivedCache.recurringBillsSummaryComputeCount.get())

        // 2. OVERVIEW precompute: 4 slices, recurring = 0
        val overviewState = syntheticState.copy(selectedTab = PassbookTab.OVERVIEW, derivedCache = PassbookDerivedCache())
        overviewState.derivedCache.precomputeAnalytics(overviewState)
        assertEquals(1, overviewState.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(1, overviewState.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(1, overviewState.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(1, overviewState.derivedCache.cashflowTrendSummaryComputeCount.get())
        assertEquals(0, overviewState.derivedCache.recurringBillsSummaryComputeCount.get())

        // 3. BUDGETS_AND_BILLS precompute: 1 slice (recurring), 4 overview slices = 0
        val budgetsState = syntheticState.copy(selectedTab = PassbookTab.BUDGETS_AND_BILLS, derivedCache = PassbookDerivedCache())
        budgetsState.derivedCache.precomputeAnalytics(budgetsState)
        assertEquals(0, budgetsState.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(0, budgetsState.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(0, budgetsState.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(0, budgetsState.derivedCache.cashflowTrendSummaryComputeCount.get())
        assertEquals(1, budgetsState.derivedCache.recurringBillsSummaryComputeCount.get())

        // 4. ACTIVITY precompute: 0 slices
        val activityState = syntheticState.copy(selectedTab = PassbookTab.ACTIVITY, derivedCache = PassbookDerivedCache())
        activityState.derivedCache.precomputeAnalytics(activityState)
        assertEquals(0, activityState.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(0, activityState.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(0, activityState.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(0, activityState.derivedCache.cashflowTrendSummaryComputeCount.get())
        assertEquals(0, activityState.derivedCache.recurringBillsSummaryComputeCount.get())

        // 5. TRACKERS precompute: 0 slices
        val trackersState = syntheticState.copy(selectedTab = PassbookTab.TRACKERS, derivedCache = PassbookDerivedCache())
        trackersState.derivedCache.precomputeAnalytics(trackersState)
        assertEquals(0, trackersState.derivedCache.categoryTotalsComputeCount.get())
        assertEquals(0, trackersState.derivedCache.topMerchantSpendsComputeCount.get())
        assertEquals(0, trackersState.derivedCache.spendTrendComparisonComputeCount.get())
        assertEquals(0, trackersState.derivedCache.cashflowTrendSummaryComputeCount.get())
        assertEquals(0, trackersState.derivedCache.recurringBillsSummaryComputeCount.get())

        println(
            "WaveN295 3000-txn precompute counts: " +
                "locked=0/5, overview=4/5 (recurring=0), budgets_and_bills=1/5 (recurring=1), activity=0/5",
        )
    }

    private fun buildSynthetic3000State(): PassbookUiState {
        val merchants = listOf("Netflix", "Spotify", "Swiggy", "Zomato", "Uber", "Amazon", "BigBasket", "Airtel")
        val txns =
            List(3_000) { idx ->
                val month = (idx % 12) + 1
                val day = ((idx / 12) % 28) + 1
                val merchant = merchants[idx % merchants.size]
                val epoch = utcEpoch(2026, month, day)
                FinancialTransaction(
                    id = "n295-$idx",
                    sourceSmsId = "sms-n295-$idx",
                    accountId = if (idx % 2 == 0) "acct-hdfc" else "acct-icici",
                    institution = if (idx % 2 == 0) "HDFC Bank" else "ICICI Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = if (idx % 2 == 0) "1234" else "5678",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    merchantRaw = merchant.uppercase(),
                    merchantNormalized = merchant.lowercase(),
                    merchantDisplayName = merchant,
                    amountPaise = ((idx % 20) + 1) * 5_000L,
                    occurredAtEpochMillis = epoch,
                    paymentRail = PaymentRail.UPI,
                    direction = if (idx % 15 == 0) TransactionDirection.CREDIT else TransactionDirection.DEBIT,
                )
            }
        val summary =
            MonthlyPassbookSummary(
                monthLabel = SmsDateFormatter.formatMonthYear(utcEpoch(2026, 12, 10)),
                netSpendPaise = 1_000_000L,
                settledExpenseCount = 2_800,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = txns,
                allTransactions = txns,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        return PassbookUiState(
            messages = emptyList(),
            summary = summary,
            referenceTimeMillis = utcEpoch(2026, 12, 20),
        )
    }
}
