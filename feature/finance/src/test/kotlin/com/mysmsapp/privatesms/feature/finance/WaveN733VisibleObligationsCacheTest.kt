package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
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
import kotlinx.coroutines.CancellationException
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class WaveN733VisibleObligationsCacheTest {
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

    private fun buildRichState(
        selectedAccountId: String? = null,
        isFinanceLocked: Boolean = false,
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
            referenceTimeMillis = utcEpoch(2026, 3, 20),
            isFinanceLocked = isFinanceLocked,
        )
    }

    @Test
    fun `filtered liquidPositionSummary memoizes obligations and summary across unrelated copy updates`() {
        val initial = buildRichState(selectedAccountId = "bank_hdfc")
        val first = initial.liquidPositionSummary

        assertEquals(1, initial.derivedCache.visibleAccounts30dObligationsComputeCount.get())
        assertEquals(1, initial.derivedCache.liquidPositionSummaryComputeCount.get())
        assertTrue("Expected non-zero 30d obligations across all visible accounts", first.upcoming30dObligationsPaise > 0L)
        assertTrue("Expected multiple 30d obligation items", first.upcoming30dObligationCount > 0)

        val afterHide = initial.copy(hideBalances = true)
        val afterSearch = afterHide.copy(searchQuery = "netflix")
        val afterSelect = afterSearch.copy(selectedTransactionId = "n-2")

        assertSame(first, afterHide.liquidPositionSummary)
        assertSame(first, afterSearch.liquidPositionSummary)
        assertSame(first, afterSelect.liquidPositionSummary)
        assertEquals(1, afterSelect.derivedCache.visibleAccounts30dObligationsComputeCount.get())
        assertEquals(1, afterSelect.derivedCache.liquidPositionSummaryComputeCount.get())
    }

    @Test
    fun `switching from unfiltered Overview to filtered account reuses cached obligations with zero recomputation`() {
        val unfiltered = buildRichState(selectedAccountId = null)
        val unfilteredLiquid = unfiltered.liquidPositionSummary

        assertEquals(1, unfiltered.derivedCache.forwardCashflowSummaryComputeCount.get())
        assertEquals(0, unfiltered.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val filtered = unfiltered.copy(selectedAccountId = "bank_hdfc")
        val filteredLiquid = filtered.liquidPositionSummary

        assertEquals(0, filtered.derivedCache.visibleAccounts30dObligationsComputeCount.get())
        assertEquals(1, filtered.derivedCache.forwardCashflowSummaryComputeCount.get())
        assertSame(unfilteredLiquid, filteredLiquid)
        assertEquals(unfilteredLiquid.totalLiquidBalancePaise, filteredLiquid.totalLiquidBalancePaise)
        assertEquals(unfilteredLiquid.totalCardDuesPaise, filteredLiquid.totalCardDuesPaise)
        assertEquals(unfilteredLiquid.netLiquidPositionPaise, filteredLiquid.netLiquidPositionPaise)
        assertEquals(unfilteredLiquid.upcoming30dObligationsPaise, filteredLiquid.upcoming30dObligationsPaise)
        assertEquals(unfilteredLiquid.upcoming30dObligationCount, filteredLiquid.upcoming30dObligationCount)
        assertEquals(unfilteredLiquid.safeToSpend30dPaise, filteredLiquid.safeToSpend30dPaise)
    }

    @Test
    fun `toggling selectedAccountId back to null never reads stale filtered forwardCashflowSummary snapshot`() {
        val filtered = buildRichState(selectedAccountId = "bank_hdfc")
        val filteredForecast = filtered.derivedCache.forwardCashflowSummary(filtered)
        val withStaleFilteredSnapshot =
            filtered.copy(
                selectedAccountId = null,
                precomputedAnalytics = PassbookAnalyticsSnapshot(forwardCashflowSummary = filteredForecast),
            )

        val expectedUnfiltered = buildRichState(selectedAccountId = null).liquidPositionSummary
        val actual = withStaleFilteredSnapshot.liquidPositionSummary

        assertTrue(
            "Filtered forecast should have fewer obligations than all-visible accounts",
            filteredForecast.billsOnly30d.totalProjectedBillsPaise < expectedUnfiltered.upcoming30dObligationsPaise,
        )
        assertEquals(expectedUnfiltered, actual)
    }

    @Test
    fun `changing ForwardCashflowKey summary hidden accounts and card dues invalidates cache`() {
        val base = buildRichState(selectedAccountId = "bank_hdfc")
        val baseSummary = base.liquidPositionSummary
        assertEquals(1, base.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val extraMandate = makeMandate("m-extra", "Electricity", 150_000L, utcEpoch(2026, 3, 29), "bank_sbi")
        val afterSummaryChange =
            base.copy(
                summary = base.summary.copy(openUpcomingMandates = base.summary.openUpcomingMandates + extraMandate),
            )
        assertEquals(
            baseSummary.upcoming30dObligationsPaise + 150_000L,
            afterSummaryChange.liquidPositionSummary.upcoming30dObligationsPaise,
        )
        assertEquals(2, afterSummaryChange.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val afterHideAccount = afterSummaryChange.copy(hiddenAccountIds = setOf("card_hdfc"))
        assertEquals(
            afterSummaryChange.liquidPositionSummary.upcoming30dObligationsPaise - 400_000L,
            afterHideAccount.liquidPositionSummary.upcoming30dObligationsPaise,
        )
        assertEquals(3, afterHideAccount.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val afterCardDueChange = afterHideAccount.copy(cardBillDueByAccountId = emptyMap())
        afterCardDueChange.liquidPositionSummary
        assertEquals(4, afterCardDueChange.derivedCache.visibleAccounts30dObligationsComputeCount.get())
    }

    @Test
    fun `changing ForwardCashflowKey overrides refunds cadence history and calendar day invalidates cache`() {
        val base = buildRichState(selectedAccountId = "bank_hdfc")
        val baseObligations = base.liquidPositionSummary.upcoming30dObligationsPaise
        assertEquals(1, base.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val afterOverride =
            base.copy(
                recurringCommitmentOverrides =
                    mapOf(
                        "netflix" to
                            PassbookRecurringCommitmentOverride(
                                merchantKey = "netflix",
                                lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
                            ),
                    ),
            )
        assertTrue(afterOverride.liquidPositionSummary.upcoming30dObligationsPaise < baseObligations)
        assertEquals(2, afterOverride.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val afterRefundLink =
            afterOverride.copy(
                refundLinks = listOf(RefundLink("s-2", "credit-1", 19_900L, utcEpoch(2026, 3, 16))),
            )
        afterRefundLink.liquidPositionSummary
        assertEquals(3, afterRefundLink.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val afterCadenceHistory =
            afterRefundLink.copy(
                recurringCadenceHistory =
                    listOf(
                        RecurringCadenceDebitProjection(
                            merchantKey = "spotify",
                            accountId = "bank_sbi",
                            occurredAtEpochMillis = utcEpoch(2026, 1, 15),
                        ),
                    ),
            )
        afterCadenceHistory.liquidPositionSummary
        assertEquals(4, afterCadenceHistory.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val nextDay = afterCadenceHistory.copy(referenceTimeMillis = utcEpoch(2026, 3, 21))
        nextDay.liquidPositionSummary
        assertEquals(5, nextDay.derivedCache.visibleAccounts30dObligationsComputeCount.get())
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
    fun `precomputeAnalytics populates obligations off main thread retains across tabs and respects lock`() =
        runTest(mainDispatcher) {
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val authSession =
                FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    setFinanceLockEnabled(true)
                    lockSession()
                }
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = utcEpoch(2026, 3, 20),
                    financeAuthSessionManager = authSession,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )
            vm.ingestMessages(samplePassbookMessages(), referenceTimeMillis = utcEpoch(2026, 3, 20))
            advanceUntilIdle()

            val lockedState = vm.uiState.value
            assertTrue(lockedState.isFinanceLocked)
            assertNull(lockedState.precomputedAnalytics?.visibleAccounts30dObligations)
            assertEquals(0, lockedState.derivedCache.visibleAccounts30dObligationsComputeCount.get())
            assertEquals(0L, lockedState.liquidPositionSummary.upcoming30dObligationsPaise)

            authSession.unlockWithBiometricSuccess()
            advanceUntilIdle()

            val firstAccountId =
                vm.uiState.value.summary.accounts
                    .first()
                    .accountId
            vm.toggleAccountFilter(firstAccountId)
            advanceUntilIdle()

            val filteredState = vm.uiState.value
            assertEquals(firstAccountId, filteredState.selectedAccountId)
            assertNotNull(filteredState.precomputedAnalytics?.visibleAccounts30dObligations)

            val countBeforeMainRead = filteredState.derivedCache.visibleAccounts30dObligationsComputeCount.get()
            val liquid = filteredState.liquidPositionSummary
            assertEquals(countBeforeMainRead, filteredState.derivedCache.visibleAccounts30dObligationsComputeCount.get())
            assertEquals(
                filteredState.precomputedAnalytics?.visibleAccounts30dObligations,
                Passbook30dObligationsSummary(
                    totalObligationsPaise = liquid.upcoming30dObligationsPaise,
                    totalObligationCount = liquid.upcoming30dObligationCount,
                    overdueBillsPaise = liquid.overdueBillsPaise,
                    overdueBillCount = liquid.overdueBillCount,
                ),
            )

            vm.selectTab(PassbookTab.BUDGETS_AND_BILLS)
            advanceUntilIdle()
            assertEquals(
                filteredState.precomputedAnalytics?.visibleAccounts30dObligations,
                vm.uiState.value.precomputedAnalytics
                    ?.visibleAccounts30dObligations,
            )
            assertEquals(
                countBeforeMainRead,
                vm.uiState.value.derivedCache.visibleAccounts30dObligationsComputeCount
                    .get(),
            )
        }

    @Test
    fun `precomputeAnalytics invokes onBeforeSlice before visibleAccounts30dObligations for cooperative cancellation`() {
        val state = buildRichState(selectedAccountId = "bank_hdfc")
        var sliceCount = 0
        var cancelled = false
        try {
            state.derivedCache.precomputeAnalytics(
                state = state,
                onBeforeSlice = {
                    sliceCount++
                    if (sliceCount == 7) {
                        throw CancellationException("Cancelled before visibleAccounts30dObligations")
                    }
                },
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Expected cooperative cancellation before obligations slice", cancelled)
        assertEquals(0, state.derivedCache.visibleAccounts30dObligationsComputeCount.get())
    }

    @Test
    fun `locked state never computes or retains non-zero obligations`() {
        val unlocked = buildRichState(selectedAccountId = "bank_hdfc", isFinanceLocked = false)
        assertTrue(unlocked.liquidPositionSummary.upcoming30dObligationsPaise > 0L)
        assertEquals(1, unlocked.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        val locked = unlocked.copy(isFinanceLocked = true)
        assertEquals(Passbook30dObligationsSummary.EMPTY, locked.derivedCache.visibleAccounts30dObligations(locked))
        assertEquals(0L, locked.liquidPositionSummary.upcoming30dObligationsPaise)
        assertEquals(0, locked.liquidPositionSummary.upcoming30dObligationCount)
        assertEquals(0L, locked.liquidPositionSummary.overdueBillsPaise)
        assertEquals(0, locked.liquidPositionSummary.overdueBillCount)
        assertNull(locked.derivedCache.precomputeAnalytics(locked).visibleAccounts30dObligations)
        assertEquals(1, locked.derivedCache.visibleAccounts30dObligationsComputeCount.get())
        assertFalse(
            locked.derivedCache.isVisibleAccounts30dObligationsSnapshotValid(
                locked,
                Passbook30dObligationsSummary(
                    totalObligationsPaise = unlocked.liquidPositionSummary.upcoming30dObligationsPaise,
                    totalObligationCount = unlocked.liquidPositionSummary.upcoming30dObligationCount,
                    overdueBillsPaise = unlocked.liquidPositionSummary.overdueBillsPaise,
                    overdueBillCount = unlocked.liquidPositionSummary.overdueBillCount,
                ),
            ),
        )
    }

    @Test
    fun `benchmark filtered liquidPositionSummary repeated reads verifies cache hits and records latency`() {
        val base = buildRichState(selectedAccountId = "bank_hdfc")
        val iterations = 40
        val uncachedTimesNs = LongArray(iterations)
        val cachedTimesNs = LongArray(iterations)

        val expected = base.liquidPositionSummary
        assertEquals(1, base.derivedCache.visibleAccounts30dObligationsComputeCount.get())

        var uncachedComputeTotal = 0
        for (i in 0 until iterations) {
            val uncachedCopy = base.copy(hideBalances = i % 2 == 0, derivedCache = PassbookDerivedCache())
            val startUncached = System.nanoTime()
            val uncachedResult = uncachedCopy.liquidPositionSummary
            uncachedTimesNs[i] = System.nanoTime() - startUncached
            uncachedComputeTotal += uncachedCopy.derivedCache.visibleAccounts30dObligationsComputeCount.get()
            assertEquals(expected, uncachedResult)

            val cachedCopy = base.copy(hideBalances = i % 2 == 0)
            val startCached = System.nanoTime()
            val cachedResult = cachedCopy.liquidPositionSummary
            cachedTimesNs[i] = System.nanoTime() - startCached
            assertSame(expected, cachedResult)
        }

        val sortedUncached = uncachedTimesNs.sorted()
        val sortedCached = cachedTimesNs.sorted()
        val p95Index = ((iterations * 95) / 100).coerceAtMost(iterations - 1)
        val uncachedMedianMs = sortedUncached[iterations / 2] / 1_000_000.0
        val uncachedP95Ms = sortedUncached[p95Index] / 1_000_000.0
        val cachedMedianMs = sortedCached[iterations / 2] / 1_000_000.0
        val cachedP95Ms = sortedCached[p95Index] / 1_000_000.0

        println(
            "BENCHMARK filtered liquidPositionSummary($iterations copies): " +
                "uncached_median_ms=${"%.3f".format(Locale.ROOT, uncachedMedianMs)}, " +
                "uncached_p95_ms=${"%.3f".format(Locale.ROOT, uncachedP95Ms)}, " +
                "cached_median_ms=${"%.3f".format(Locale.ROOT, cachedMedianMs)}, " +
                "cached_p95_ms=${"%.3f".format(Locale.ROOT, cachedP95Ms)}",
        )

        assertEquals(iterations, uncachedComputeTotal)
        assertEquals(1, base.derivedCache.visibleAccounts30dObligationsComputeCount.get())
        assertEquals(1, base.derivedCache.liquidPositionSummaryComputeCount.get())
    }
}
