package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.CoroutineDispatcher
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class WaveN893DecoupleNetWorthObligationsTest {
    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 10,
    ): Long = Instant.parse("%04d-%02d-%02dT%02d:00:00Z".format(Locale.ROOT, year, month, day, hour)).toEpochMilli()

    private fun makeAccount(
        id: String,
        kind: AccountKind,
        last4: String,
        balancePaise: Long?,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = id,
            institution = if (id.contains("hdfc")) "HDFC Bank" else "SBI Bank",
            displayName = "Account ··$last4",
            accountKind = kind,
            last4 = last4,
            reportedBalancePaise = balancePaise,
            availableCreditLimitPaise = if (kind.isCreditCard) 10_000_000L else null,
            lastSmsTimestampMillis = utcEpoch(2026, 3, 18),
            lastSmsId = "sms_$id",
        )

    private fun makeDebit(
        id: String,
        merchant: String,
        amountPaise: Long,
        epochMillis: Long,
        accountId: String = "bank_hdfc",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = accountId,
            institution = if (accountId == "bank_hdfc") "HDFC Bank" else "SBI Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = if (accountId == "bank_hdfc") "1234" else "5678",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = epochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )

    private fun makeMandate(
        id: String,
        merchant: String,
        amountPaise: Long,
        dueEpochMillis: Long,
        accountId: String = "bank_sbi",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = accountId,
            institution = if (accountId == "bank_hdfc") "HDFC Bank" else "SBI Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = if (accountId == "bank_hdfc") "1234" else "5678",
            state = FinancialTransactionState.UPCOMING_MANDATE,
            merchantRaw = merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = dueEpochMillis - 86_400_000L,
            scheduledDebitEpochMillis = dueEpochMillis,
            mandateStatus = MandateLifecycleStatus.OPEN,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.DEBIT,
        )

    private fun sampleManualAccounts(): List<PassbookManualAccount> =
        listOf(
            PassbookManualAccount(
                accountId = "manual-fd",
                name = "SBI FD",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.FIXED_DEPOSIT,
                currentBalancePaise = 25_000_000L,
                createdAtEpochMillis = utcEpoch(2026, 1, 1),
                updatedAtEpochMillis = utcEpoch(2026, 3, 1),
            ),
            PassbookManualAccount(
                accountId = "manual-loan",
                name = "Car Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.CAR_LOAN,
                currentBalancePaise = 10_000_000L,
                createdAtEpochMillis = utcEpoch(2026, 1, 1),
                updatedAtEpochMillis = utcEpoch(2026, 3, 1),
            ),
            PassbookManualAccount(
                accountId = "manual-hidden",
                name = "Hidden Gold",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.GOLD,
                currentBalancePaise = 5_000_000L,
                isHidden = true,
                createdAtEpochMillis = utcEpoch(2026, 1, 1),
                updatedAtEpochMillis = utcEpoch(2026, 3, 1),
            ),
        )

    private fun buildRichState(
        selectedAccountId: String? = "bank_hdfc",
        isFinanceLocked: Boolean = false,
        manualAccounts: List<PassbookManualAccount> = sampleManualAccounts(),
    ): PassbookUiState {
        val accounts =
            listOf(
                makeAccount("bank_hdfc", AccountKind.BANK_ACCOUNT, "1234", 5_000_000L),
                makeAccount("bank_sbi", AccountKind.BANK_ACCOUNT, "5678", 3_000_000L),
                makeAccount("card_hdfc", AccountKind.CREDIT_CARD, "9012", null),
            )
        val settled =
            listOf(
                makeDebit("n-1", "Netflix", 64_900L, utcEpoch(2026, 2, 10), "bank_hdfc").copy(matchedMandateId = "m-n-1"),
                makeDebit("n-2", "Netflix", 64_900L, utcEpoch(2026, 3, 10), "bank_hdfc").copy(matchedMandateId = "m-n-2"),
                makeDebit("s-1", "Spotify", 19_900L, utcEpoch(2026, 2, 15), "bank_sbi").copy(matchedMandateId = "m-s-1"),
                makeDebit("s-2", "Spotify", 19_900L, utcEpoch(2026, 3, 15), "bank_sbi").copy(matchedMandateId = "m-s-2"),
            )
        val mandates =
            listOf(
                makeMandate("m-airtel", "Airtel", 99_900L, utcEpoch(2026, 3, 28), "bank_sbi"),
            )
        val cardDues =
            mapOf(
                "card_hdfc" to
                    CardBillDueSummary(
                        accountId = "card_hdfc",
                        reminderId = "rem_card_hdfc",
                        totalDuePaise = 400_000L,
                        dueEpochMillis = utcEpoch(2026, 4, 2),
                        providerName = "HDFC Card",
                        maskedLast4 = "9012",
                    ),
            )
        val summary =
            MonthlyPassbookSummary(
                monthLabel = SmsDateFormatter.formatMonthYear(utcEpoch(2026, 3, 20)),
                netSpendPaise = 84_800L,
                settledExpenseCount = 2,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
                accounts = accounts,
                openUpcomingMandates = mandates,
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = settled,
                allTransactions = settled + mandates,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        return PassbookUiState(
            messages = emptyList(),
            summary = summary,
            selectedAccountId = selectedAccountId,
            cardBillDueByAccountId = cardDues,
            manualAccounts = manualAccounts,
            referenceTimeMillis = utcEpoch(2026, 3, 20),
            isFinanceLocked = isFinanceLocked,
        )
    }

    private fun samplePassbookMessages(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                "sms-1",
                "AD-HDFCBK",
                "Rs 649.00 debited for NETFLIX on HDFC Bank A/C *1234. Avl Bal Rs 25,000.00",
                utcEpoch(2026, 2, 10),
            ),
            PassbookSmsRecord(
                "sms-2",
                "AD-HDFCBK",
                "Rs 649.00 debited for NETFLIX on HDFC Bank A/C *1234. Avl Bal Rs 24,351.00",
                utcEpoch(2026, 3, 10),
            ),
            PassbookSmsRecord(
                "sms-3",
                "AD-SBIINB",
                "Rs 199.00 debited for SPOTIFY on SBI A/C *5678. Avl Bal Rs 10,000.00",
                utcEpoch(2026, 3, 12),
            ),
        )

    @Test
    fun `computeLiquidBalanceSummary and computeNetWorthSummary overloads match liquidPositionSummary identically`() {
        val state = buildRichState(selectedAccountId = null)
        val balanceSummary =
            computeLiquidBalanceSummary(
                accounts = state.summary.accounts,
                hiddenAccountIds = state.hiddenAccountIds,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
            )
        val positionSummary =
            computeLiquidPositionSummary(
                accounts = state.summary.accounts,
                hiddenAccountIds = state.hiddenAccountIds,
                cardBillDueByAccountId = state.cardBillDueByAccountId,
                upcoming30dObligationsPaise = 500_000L,
                upcoming30dObligationCount = 2,
                overdueBillsPaise = 100_000L,
                overdueBillCount = 1,
            )

        assertEquals(positionSummary.totalLiquidBalancePaise, balanceSummary.totalLiquidBalancePaise)
        assertEquals(positionSummary.totalCardDuesPaise, balanceSummary.totalCardDuesPaise)
        assertEquals(positionSummary.netLiquidPositionPaise, balanceSummary.netLiquidPositionPaise)
        assertEquals(positionSummary.reportingLiquidAccountCount, balanceSummary.reportingLiquidAccountCount)
        assertEquals(positionSummary.totalLiquidAccountCount, balanceSummary.totalLiquidAccountCount)
        assertEquals(positionSummary.reportingCardDueCount, balanceSummary.reportingCardDueCount)
        assertEquals(positionSummary.oldestBalanceSmsTimestampMillis, balanceSummary.oldestBalanceSmsTimestampMillis)
        assertEquals(positionSummary.includesManualCash, balanceSummary.includesManualCash)
        assertEquals(positionSummary.hasLiquidBalance, balanceSummary.hasLiquidBalance)

        val fromBalance = computeNetWorthSummary(balanceSummary, state.manualAccounts)
        val fromPosition = computeNetWorthSummary(positionSummary, state.manualAccounts)
        assertEquals(fromPosition, fromBalance)
    }

    @Test
    fun `netWorthSummary and netWorthTrendSummary never invoke visibleAccounts30dObligations and memoize across copies`() {
        val initial = buildRichState(selectedAccountId = "bank_hdfc")
        val netWorth = initial.netWorthSummary
        val trend = initial.netWorthTrendSummary

        assertEquals(0, initial.derivedCache.visibleAccounts30dObligationsComputeCount.get())
        assertEquals(0, initial.derivedCache.forwardCashflowSummaryComputeCount.get())
        assertEquals(0, initial.derivedCache.liquidPositionSummaryComputeCount.get())
        assertEquals(1, initial.derivedCache.liquidBalanceSummaryComputeCount.get())
        assertEquals(1, initial.derivedCache.netWorthSummaryComputeCount.get())

        assertEquals(8_000_000L, netWorth.liquidAssetsPaise)
        assertEquals(25_000_000L, netWorth.manualAssetsPaise)
        assertEquals(400_000L, netWorth.cardDuesPaise)
        assertEquals(10_000_000L, netWorth.manualLiabilitiesPaise)
        assertEquals(22_600_000L, netWorth.totalNetWorthPaise)
        assertEquals(1, trend.points.size)
        assertEquals(22_600_000L, trend.points.single().netWorthPaise)

        // Unrelated _uiState copies must reuse the exact cached NetWorthSummary instance.
        val afterTab = initial.copy(selectedTab = PassbookTab.TRACKERS)
        val afterSearch = afterTab.copy(searchQuery = "netflix")
        val afterHide = afterSearch.copy(hideBalances = true)
        val afterFilter = afterHide.copy(directionFilter = PassbookDirectionFilter.DEBIT, selectedAccountId = null)

        assertSame(netWorth, afterTab.netWorthSummary)
        assertSame(netWorth, afterSearch.netWorthSummary)
        assertSame(netWorth, afterHide.netWorthSummary)
        assertSame(netWorth, afterFilter.netWorthSummary)
        assertEquals(0, afterFilter.derivedCache.visibleAccounts30dObligationsComputeCount.get())
        assertEquals(0, afterFilter.derivedCache.forwardCashflowSummaryComputeCount.get())
        assertEquals(1, afterFilter.derivedCache.liquidBalanceSummaryComputeCount.get())
        assertEquals(1, afterFilter.derivedCache.netWorthSummaryComputeCount.get())

        // Cross-check numeric parity against legacy liquidPositionSummary path on a separate cache.
        val parityCheck = buildRichState(selectedAccountId = "bank_hdfc")
        val expectedFromPosition = computeNetWorthSummary(parityCheck.liquidPositionSummary, parityCheck.manualAccounts)
        assertEquals(expectedFromPosition, netWorth)
    }

    @Test
    fun `netWorthSummary invalidates on net-worth inputs and respects finance lock`() {
        val base = buildRichState(selectedAccountId = "bank_hdfc")
        val first = base.netWorthSummary
        assertEquals(1, base.derivedCache.liquidBalanceSummaryComputeCount.get())
        assertEquals(1, base.derivedCache.netWorthSummaryComputeCount.get())

        // Mutating manual accounts invalidates netWorthSummary but reuses liquidBalanceSummary.
        val extraAsset =
            PassbookManualAccount(
                accountId = "manual-stocks",
                name = "Index Fund",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.STOCKS,
                currentBalancePaise = 10_000_000L,
                createdAtEpochMillis = utcEpoch(2026, 3, 1),
                updatedAtEpochMillis = utcEpoch(2026, 3, 2),
            )
        val afterManual = base.copy(manualAccounts = base.manualAccounts + extraAsset)
        assertEquals(first.totalNetWorthPaise + 10_000_000L, afterManual.netWorthSummary.totalNetWorthPaise)
        assertEquals(1, afterManual.derivedCache.liquidBalanceSummaryComputeCount.get())
        assertEquals(2, afterManual.derivedCache.netWorthSummaryComputeCount.get())

        // Mutating hiddenAccountIds invalidates both liquidBalanceSummary and netWorthSummary.
        val afterHideAccount = afterManual.copy(hiddenAccountIds = setOf("bank_sbi"))
        assertEquals(first.totalNetWorthPaise + 10_000_000L - 3_000_000L, afterHideAccount.netWorthSummary.totalNetWorthPaise)
        assertEquals(2, afterHideAccount.derivedCache.liquidBalanceSummaryComputeCount.get())
        assertEquals(3, afterHideAccount.derivedCache.netWorthSummaryComputeCount.get())

        // Locked state returns EMPTY without computing anything.
        val locked = afterHideAccount.copy(isFinanceLocked = true)
        assertEquals(PassbookNetWorthSummary.EMPTY, locked.netWorthSummary)
        assertEquals(PassbookNetWorthTrendSummary.EMPTY, locked.netWorthTrendSummary)
        assertEquals(PassbookLiquidBalanceSummary.EMPTY, locked.derivedCache.liquidBalanceSummary(locked))
        assertEquals(PassbookNetWorthSummary.EMPTY, locked.derivedCache.netWorthSummary(locked))
        assertEquals(2, locked.derivedCache.liquidBalanceSummaryComputeCount.get())
        assertEquals(3, locked.derivedCache.netWorthSummaryComputeCount.get())
        assertEquals(0, locked.derivedCache.visibleAccounts30dObligationsComputeCount.get())
    }

    private suspend fun createTrackersViewModel(
        bgDispatcher: CoroutineDispatcher,
        netWorthStore: InMemoryPassbookNetWorthStore = InMemoryPassbookNetWorthStore(),
        lockedInitially: Boolean = false,
    ): Pair<PassbookViewModel, FinanceAuthSessionManager> {
        val authSession =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                if (lockedInitially) {
                    setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                }
            }
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = utcEpoch(2026, 3, 20),
                financeAuthSessionManager = authSession,
                netWorthStore = netWorthStore,
                defaultDispatcher = bgDispatcher,
                ioDispatcher = bgDispatcher,
            )
        vm.selectTab(PassbookTab.TRACKERS)
        vm.ingestMessages(samplePassbookMessages(), referenceTimeMillis = utcEpoch(2026, 3, 20))
        return vm to authSession
    }

    private fun assertNo30dObligationsComputed(vm: PassbookViewModel) {
        val cache = vm.uiState.value.derivedCache
        assertEquals(0, cache.visibleAccounts30dObligationsComputeCount.get())
        assertEquals(0, cache.forwardCashflowSummaryComputeCount.get())
    }

    @Test
    fun `unlocking switching tabs and filtering never runs 30d obligations or redundant net worth syncs`() =
        runTest(mainDispatcher) {
            val netWorthStore = InMemoryPassbookNetWorthStore()
            val (vm, authSession) =
                createTrackersViewModel(
                    bgDispatcher = StandardTestDispatcher(testScheduler),
                    netWorthStore = netWorthStore,
                    lockedInitially = true,
                )
            advanceUntilIdle()

            assertTrue(vm.uiState.value.isFinanceLocked)
            assertTrue(netWorthStore.snapshots.value.isEmpty())
            assertNo30dObligationsComputed(vm)

            // Unlock on TRACKERS tab: observeNetWorthStore computes netWorthSummary without 30d obligations.
            authSession.unlockWithBiometricSuccess()
            advanceUntilIdle()
            val cache = vm.uiState.value.derivedCache
            assertFalse(vm.uiState.value.isFinanceLocked)
            assertNo30dObligationsComputed(vm)
            assertEquals(3_435_100L, vm.uiState.value.netWorthSummary.liquidAssetsPaise)
            assertEquals(1, netWorthStore.snapshots.value.size)

            val buildCountAfterUnlock = vm.netWorthSnapshotSyncActionBuildCount.get()
            val netWorthComputeAfterUnlock = cache.netWorthSummaryComputeCount.get()
            val liquidBalanceComputeAfterUnlock = cache.liquidBalanceSummaryComputeCount.get()

            // Tab switches, search edits, filter toggles, and account filter must not trigger 30d obligations or net worth recomputes.
            val firstAccountId =
                vm.uiState.value.summary.accounts
                    .first()
                    .accountId
            vm.selectTab(PassbookTab.ACTIVITY)
            vm.setSearchQuery("netflix")
            vm.setDirectionFilter(PassbookDirectionFilter.DEBIT)
            vm.toggleHideBalances()
            vm.toggleAccountFilter(firstAccountId)
            vm.selectTab(PassbookTab.BUDGETS_AND_BILLS)
            vm.selectTab(PassbookTab.TRACKERS)
            advanceUntilIdle()

            assertEquals(3_435_100L, vm.uiState.value.netWorthSummary.totalNetWorthPaise)
            assertEquals(1, vm.uiState.value.netWorthTrendSummary.points.size)
            assertNo30dObligationsComputed(vm)
            assertEquals(buildCountAfterUnlock, vm.netWorthSnapshotSyncActionBuildCount.get())
            assertEquals(netWorthComputeAfterUnlock, cache.netWorthSummaryComputeCount.get())
            assertEquals(liquidBalanceComputeAfterUnlock, cache.liquidBalanceSummaryComputeCount.get())
        }

    @Test
    fun `manual account CRUD stays obligations-free while Overview preserves 30d obligations precomputation`() =
        runTest(mainDispatcher) {
            val netWorthStore = InMemoryPassbookNetWorthStore()
            val (vm, _) =
                createTrackersViewModel(
                    bgDispatcher = StandardTestDispatcher(testScheduler),
                    netWorthStore = netWorthStore,
                )
            advanceUntilIdle()

            val created =
                requireNotNull(
                    vm.createManualAccount(
                        name = "PPF Account",
                        side = PassbookManualAccountSide.ASSET,
                        category = PassbookManualAccountCategory.EPF_PPF,
                        currentBalancePaise = 10_000_000L,
                    ),
                )
            assertEquals(13_435_100L, vm.uiState.value.netWorthSummary.totalNetWorthPaise)
            assertEquals(
                13_435_100L,
                netWorthStore.snapshots.value
                    .single()
                    .netWorthPaise,
            )
            assertNo30dObligationsComputed(vm)

            assertTrue(
                vm.updateManualAccount(
                    accountId = created.accountId,
                    name = "PPF Updated",
                    side = PassbookManualAccountSide.ASSET,
                    category = PassbookManualAccountCategory.EPF_PPF,
                    currentBalancePaise = 12_000_000L,
                ),
            )
            assertEquals(15_435_100L, vm.uiState.value.netWorthSummary.totalNetWorthPaise)
            assertTrue(vm.setManualAccountHidden(created.accountId, hidden = true))
            assertEquals(3_435_100L, vm.uiState.value.netWorthSummary.totalNetWorthPaise)
            assertTrue(vm.deleteManualAccount(created.accountId))
            advanceUntilIdle()

            assertEquals(3_435_100L, vm.uiState.value.netWorthSummary.totalNetWorthPaise)
            assertNo30dObligationsComputed(vm)

            // Switching to OVERVIEW preserves existing 30d obligations precomputation semantics.
            vm.selectTab(PassbookTab.OVERVIEW)
            advanceUntilIdle()
            assertNotNull(
                vm.uiState.value.precomputedAnalytics
                    ?.visibleAccounts30dObligations,
            )
            assertTrue(vm.uiState.value.liquidPositionSummary.upcoming30dObligationsPaise > 0L)
        }

    private fun runNetWorthCopyBenchmark(
        base: PassbookUiState,
        iterations: Int,
    ): Triple<LongArray, LongArray, Int> {
        val baselineTimesNs = LongArray(iterations)
        val optimizedTimesNs = LongArray(iterations)
        val expectedNetWorth = base.netWorthSummary
        var baselineObligationsComputeTotal = 0
        for (i in 0 until iterations) {
            val baselineCopy = base.copy(searchQuery = "q-$i", derivedCache = PassbookDerivedCache())
            val startBaseline = System.nanoTime()
            val baselineResult = computeNetWorthSummary(baselineCopy.liquidPositionSummary, baselineCopy.manualAccounts)
            baselineTimesNs[i] = System.nanoTime() - startBaseline
            baselineObligationsComputeTotal += baselineCopy.derivedCache.visibleAccounts30dObligationsComputeCount.get()
            assertEquals(expectedNetWorth, baselineResult)

            val optimizedCopy = base.copy(searchQuery = "q-$i")
            val startOptimized = System.nanoTime()
            val optimizedResult = optimizedCopy.netWorthSummary
            optimizedTimesNs[i] = System.nanoTime() - startOptimized
            assertSame(expectedNetWorth, optimizedResult)
        }
        return Triple(baselineTimesNs, optimizedTimesNs, baselineObligationsComputeTotal)
    }

    @Test
    fun `benchmark netWorthSummary and observeNetWorthStore before vs after decoupling 30d obligations`() =
        runTest(mainDispatcher) {
            val base = buildRichState(selectedAccountId = "bank_hdfc")
            val iterations = 40
            val (baselineTimesNs, optimizedTimesNs, baselineObligationsComputeTotal) =
                runNetWorthCopyBenchmark(base, iterations)

            val (vm, _) = createTrackersViewModel(bgDispatcher = StandardTestDispatcher(testScheduler))
            advanceUntilIdle()

            val initialSyncBuilds = vm.netWorthSnapshotSyncActionBuildCount.get()
            val startVmMutations = System.nanoTime()
            for (i in 0 until iterations) {
                vm.setSearchQuery("query-$i")
                vm.toggleHideBalances()
            }
            advanceUntilIdle()
            val vmMutationsMs = (System.nanoTime() - startVmMutations) / 1_000_000.0

            val sortedBaseline = baselineTimesNs.sorted()
            val sortedOptimized = optimizedTimesNs.sorted()
            val p95Index = ((iterations * 95) / 100).coerceAtMost(iterations - 1)
            println(
                "BENCHMARK WaveN893 netWorthSummary($iterations copies): " +
                    "baseline_median_ms=${"%.3f".format(Locale.ROOT, sortedBaseline[iterations / 2] / 1_000_000.0)}, " +
                    "baseline_p95_ms=${"%.3f".format(Locale.ROOT, sortedBaseline[p95Index] / 1_000_000.0)}, " +
                    "optimized_median_ms=${"%.3f".format(Locale.ROOT, sortedOptimized[iterations / 2] / 1_000_000.0)}, " +
                    "optimized_p95_ms=${"%.3f".format(Locale.ROOT, sortedOptimized[p95Index] / 1_000_000.0)}, " +
                    "vm_unrelated_mutations_ms=${"%.3f".format(Locale.ROOT, vmMutationsMs)}",
            )

            assertEquals(iterations, baselineObligationsComputeTotal)
            assertEquals(0, base.derivedCache.visibleAccounts30dObligationsComputeCount.get())
            assertEquals(1, base.derivedCache.netWorthSummaryComputeCount.get())
            assertEquals(
                0,
                vm.uiState.value.derivedCache.visibleAccounts30dObligationsComputeCount
                    .get(),
            )
            assertEquals(initialSyncBuilds, vm.netWorthSnapshotSyncActionBuildCount.get())
        }
}
