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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class PassbookActivityCalendarCacheTest {
    private val mainDispatcher = StandardTestDispatcher()
    private val indiaZone = ZoneId.of("Asia/Kolkata")

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun istNoon(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(12, 0)
            .atZone(indiaZone)
            .toInstant()
            .toEpochMilli()

    private fun makeDebit(
        id: String,
        merchant: String,
        amountPaise: Long,
        epochMillis: Long,
        accountId: String = "acct-hdfc",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = if (accountId == "acct-hdfc") "HDFC Bank" else "ICICI Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = if (accountId == "acct-hdfc") "1234" else "5678",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = epochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )

    private fun makeCredit(
        id: String,
        merchant: String,
        amountPaise: Long,
        epochMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = epochMillis,
            paymentRail = PaymentRail.NEFT,
            direction = TransactionDirection.CREDIT,
        )

    private fun makeMandateRegistration(
        id: String,
        merchant: String,
        capPaise: Long,
        epochMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.MANDATE_REGISTRATION,
            merchantRaw = merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = capPaise,
            maxMandateCapPaise = capPaise,
            occurredAtEpochMillis = epochMillis,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.DEBIT,
        )

    private fun makeOpenMandate(
        id: String,
        merchant: String,
        amountPaise: Long,
        dueMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            merchantRaw = merchant.uppercase(Locale.ROOT),
            merchantNormalized = merchant.lowercase(Locale.ROOT),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            scheduledDebitEpochMillis = dueMillis,
            occurredAtEpochMillis = dueMillis - 86_400_000L,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.DEBIT,
        )

    private fun sampleHdfcAccount(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "acct-hdfc",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ••1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 5_000_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = istNoon(2026, 3, 20),
            lastSmsId = "sms-s2",
        )

    private fun buildMultiMonthState(): PassbookUiState {
        val settled =
            listOf(
                makeDebit("n-1", "Netflix", 64_900L, istNoon(2026, 2, 10)).copy(matchedMandateId = "m-n-1"),
                makeDebit("n-2", "Netflix", 64_900L, istNoon(2026, 3, 10)).copy(matchedMandateId = "m-n-2"),
                makeDebit("s-1", "Swiggy", 50_000L, istNoon(2026, 3, 12)),
                makeDebit("s-2", "Uber", 120_000L, istNoon(2026, 3, 15)),
                makeCredit("c-1", "Acme Corp", 500_000L, istNoon(2026, 3, 1)),
            )
        val mandateCaps =
            listOf(
                makeMandateRegistration("cap-1", "Spotify", 150_000L, istNoon(2026, 3, 12)),
                makeMandateRegistration("cap-2", "Netflix", 150_000L, istNoon(2026, 3, 15)),
            )
        val upcomingMandates =
            listOf(makeOpenMandate("up-1", "Amazon Prime", 149_900L, istNoon(2026, 3, 22)))
        val summary =
            MonthlyPassbookSummary(
                monthLabel = SmsDateFormatter.formatMonthYear(istNoon(2026, 3, 10)),
                netSpendPaise = 234_900L,
                settledExpenseCount = 3,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 300_000L,
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
                accounts = listOf(sampleHdfcAccount()),
                openUpcomingMandates = upcomingMandates,
                expiredMandates = emptyList(),
                mandateRegistrations = mandateCaps,
                settledActivity = settled,
                allTransactions = settled + mandateCaps + upcomingMandates,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        return PassbookUiState(
            messages =
                listOf(
                    PassbookSmsRecord("sms-c-1", "HDFCBK", "Rs 5000 salary credited from Acme Corp", istNoon(2026, 3, 1)),
                ),
            summary = summary,
            selectedTab = PassbookTab.ACTIVITY,
            activityViewMode = PassbookActivityViewMode.CALENDAR,
            periodScope = PassbookPeriodScope.Quarter(year = 2026, quarter = 1),
            referenceTimeMillis = istNoon(2026, 3, 20),
        )
    }

    @Test
    fun `date taps selection mode toggles and month navigation reuse cached calendar base index`() {
        val initial = buildMultiMonthState()
        val cache = initial.derivedCache

        val marchInitial = initial.activityCalendarMonth
        assertEquals(YearMonth.of(2026, 3), marchInitial.displayedYearMonth)
        assertEquals(1, cache.calendarBaseIndexComputeCount.get())
        assertEquals(1, cache.calendarMonthProjectionComputeCount.get())

        // Selection-mode toggle and unrelated UI copies reuse both base index and month projection.
        val selectionOn = initial.copy(isActivitySelectionModeActive = true, selectedTransactionIds = setOf("s-1"))
        val selectionMonth = selectionOn.activityCalendarMonth
        assertSame(marchInitial, selectionMonth)
        assertEquals(1, cache.calendarBaseIndexComputeCount.get())
        assertEquals(1, cache.calendarMonthProjectionComputeCount.get())
        assertTrue(cache.calendarMonthProjectionCacheHitCount.get() >= 1)

        // Structural equality remains transparent to derivedCache.
        val equivalentFresh =
            PassbookUiState(
                messages = selectionOn.messages,
                summary = selectionOn.summary,
                selectedTab = selectionOn.selectedTab,
                activityViewMode = selectionOn.activityViewMode,
                periodScope = selectionOn.periodScope,
                referenceTimeMillis = selectionOn.referenceTimeMillis,
                isActivitySelectionModeActive = true,
                selectedTransactionIds = setOf("s-1"),
            )
        assertEquals(selectionOn, equivalentFresh)
        assertEquals(selectionOn.hashCode(), equivalentFresh.hashCode())

        // Date selection taps reuse cached base index with zero full re-aggregations.
        val tapDay12 = selectionOn.copy(selectedCalendarDate = LocalDate.of(2026, 3, 12))
        val day12Month = tapDay12.activityCalendarMonth
        assertEquals(LocalDate.of(2026, 3, 12), day12Month.selectedDate)
        assertEquals(1, cache.calendarBaseIndexComputeCount.get())
        assertEquals(1, cache.calendarBaseIndexCacheHitCount.get())
        assertEquals(2, cache.calendarMonthProjectionComputeCount.get())

        val tapDay15 = tapDay12.copy(selectedCalendarDate = LocalDate.of(2026, 3, 15))
        val day15Month = tapDay15.activityCalendarMonth
        assertEquals(LocalDate.of(2026, 3, 15), day15Month.selectedDate)
        assertEquals(1, cache.calendarBaseIndexComputeCount.get())
        assertEquals(2, cache.calendarBaseIndexCacheHitCount.get())
        assertEquals(3, cache.calendarMonthProjectionComputeCount.get())

        // Month navigation reuses cached base index with zero full re-aggregations.
        val febState = tapDay15.copy(calendarDisplayedYearMonth = YearMonth.of(2026, 2), selectedCalendarDate = null)
        val febMonth = febState.activityCalendarMonth
        assertEquals(YearMonth.of(2026, 2), febMonth.displayedYearMonth)
        assertEquals(64_900L, febMonth.days.first { it.date == LocalDate.of(2026, 2, 10) }.netSpendPaise)
        assertEquals(1, cache.calendarBaseIndexComputeCount.get())
        assertEquals(3, cache.calendarBaseIndexCacheHitCount.get())
        assertEquals(4, cache.calendarMonthProjectionComputeCount.get())
    }

    @Test
    fun `date filtered settled activity and mandate caps return identical list instances across repeated reads`() {
        val state = buildMultiMonthState().copy(selectedCalendarDate = LocalDate.of(2026, 3, 12))
        val cache = state.derivedCache

        val settled1 = state.filteredSettledActivity
        val caps1 = state.filteredMandateCaps
        assertEquals(listOf("s-1"), settled1.map { it.id })
        assertEquals(listOf("cap-1"), caps1.map { it.id })
        assertEquals(1, cache.filteredResultComputeCount.get())
        assertEquals(1, cache.dateFilteredResultComputeCount.get())
        assertEquals(1, cache.dateFilteredResultCacheHitCount.get())

        // Repeated reads on same state and across unrelated UI copies return identical list instances.
        val copied = state.copy(isActivitySelectionModeActive = true, hideBalances = true)
        assertSame(settled1, state.filteredSettledActivity)
        assertSame(caps1, state.filteredMandateCaps)
        assertSame(settled1, copied.filteredSettledActivity)
        assertSame(caps1, copied.filteredMandateCaps)
        assertEquals(1, cache.filteredResultComputeCount.get())
        assertEquals(1, cache.dateFilteredResultComputeCount.get())
        assertEquals(5, cache.dateFilteredResultCacheHitCount.get())

        // Selecting another date reuses base filteredResult and recomputes only dateFilteredResult.
        val day15State = copied.copy(selectedCalendarDate = LocalDate.of(2026, 3, 15))
        val settled15 = day15State.filteredSettledActivity
        val caps15 = day15State.filteredMandateCaps
        assertNotSame(settled1, settled15)
        assertEquals(listOf("s-2"), settled15.map { it.id })
        assertEquals(listOf("cap-2"), caps15.map { it.id })
        assertEquals(1, cache.filteredResultComputeCount.get())
        assertEquals(2, cache.dateFilteredResultComputeCount.get())
    }

    @Test
    fun `ledger and metadata mutations invalidate calendar base index accurately`() {
        val initial = buildMultiMonthState()
        val cache = initial.derivedCache
        val baseMonth = initial.activityCalendarMonth
        assertEquals(50_000L, baseMonth.days.first { it.date == LocalDate.of(2026, 3, 12) }.netSpendPaise)
        assertEquals(1, cache.calendarBaseIndexComputeCount.get())

        // Annotation edit invalidates calendar base index and updates spend.
        val withAnnotation =
            initial.copy(
                transactionAnnotations = mapOf("s-1" to TransactionAnnotation("s-1", excludedFromSpend = true)),
            )
        val afterAnnotation = withAnnotation.activityCalendarMonth
        assertEquals(0L, afterAnnotation.days.first { it.date == LocalDate.of(2026, 3, 12) }.netSpendPaise)
        assertEquals(2, cache.calendarBaseIndexComputeCount.get())

        // Card bill reminder update invalidates calendar base index and adds bill badge.
        val cardBill =
            CardBillDueSummary(
                accountId = "acct-card-9999",
                reminderId = "rem-1",
                totalDuePaise = 420_000L,
                dueEpochMillis = istNoon(2026, 3, 18),
                providerName = "SBI Card",
                maskedLast4 = "9999",
            )
        val withCardBill = withAnnotation.copy(cardBillDueByAccountId = mapOf(cardBill.accountId to cardBill))
        val afterCardBill = withCardBill.activityCalendarMonth
        assertEquals(
            1,
            afterCardBill.days
                .first { it.date == LocalDate.of(2026, 3, 18) }
                .bills.size,
        )
        assertEquals(3, cache.calendarBaseIndexComputeCount.get())
    }

    @Test
    fun `cold entry to activity calendar precomputes recurring bills and calendar month on defaultDispatcher`() =
        runTest(mainDispatcher) {
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = istNoon(2026, 3, 20),
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )
            vm.ingestMessages(
                listOf(
                    PassbookSmsRecord("sms-1", "AD-HDFCBK", "Rs 649.00 debited for NETFLIX on A/C *1234", istNoon(2026, 2, 10)),
                    PassbookSmsRecord("sms-2", "AD-HDFCBK", "Rs 649.00 debited for NETFLIX on A/C *1234", istNoon(2026, 3, 10)),
                    PassbookSmsRecord("sms-3", "AD-HDFCBK", "Rs 500.00 debited for SWIGGY on A/C *1234", istNoon(2026, 3, 12)),
                ),
                referenceTimeMillis = istNoon(2026, 3, 20),
            )
            advanceUntilIdle()

            val cache = vm.uiState.value.derivedCache
            assertEquals(0, cache.recurringBillsSummaryComputeCount.get())
            assertEquals(0, cache.calendarBaseIndexComputeCount.get())
            assertNull(
                vm.uiState.value.precomputedAnalytics
                    ?.activityCalendarMonth,
            )

            // Entering Activity in LIST mode does not compute recurring bills or calendar.
            vm.selectTab(PassbookTab.ACTIVITY)
            advanceUntilIdle()
            assertEquals(0, cache.recurringBillsSummaryComputeCount.get())
            assertEquals(0, cache.calendarBaseIndexComputeCount.get())
            assertNull(
                vm.uiState.value.precomputedAnalytics
                    ?.activityCalendarMonth,
            )

            // Cold entry into Activity CALENDAR mode schedules precompute on bgDispatcher.
            vm.setActivityViewMode(PassbookActivityViewMode.CALENDAR)
            // Before bgDispatcher runs, nothing was computed synchronously on main thread.
            assertEquals(0, cache.recurringBillsSummaryComputeCount.get())
            assertEquals(0, cache.calendarBaseIndexComputeCount.get())

            advanceUntilIdle()

            // After bgDispatcher completes, recurring bills and calendar month are precomputed and published.
            val stateAfterColdEntry = vm.uiState.value
            assertEquals(1, cache.recurringBillsSummaryComputeCount.get())
            assertEquals(1, cache.calendarBaseIndexComputeCount.get())
            assertEquals(1, cache.calendarMonthProjectionComputeCount.get())
            val precomputedCalendar = stateAfterColdEntry.precomputedAnalytics?.activityCalendarMonth
            assertNotNull(precomputedCalendar)
            assertNotNull(stateAfterColdEntry.precomputedAnalytics?.recurringBillsSummary)

            // Reading activityCalendarMonth on UI thread returns the precomputed snapshot with zero recomputes.
            assertSame(precomputedCalendar, stateAfterColdEntry.activityCalendarMonth)
            assertEquals(1, cache.calendarBaseIndexComputeCount.get())
            assertEquals(1, cache.calendarMonthProjectionComputeCount.get())
            assertTrue(cache.calendarMonthProjectionCacheHitCount.get() >= 1)

            // Tapping dates and toggling selection mode never re-aggregate the base index.
            vm.toggleCalendarDateSelection(LocalDate.of(2026, 3, 12))
            vm.toggleCalendarDateSelection(LocalDate.of(2026, 3, 10))
            vm.toggleActivitySelectionMode()
            advanceUntilIdle()

            assertEquals(1, cache.recurringBillsSummaryComputeCount.get())
            assertEquals(1, cache.calendarBaseIndexComputeCount.get())
            assertEquals(LocalDate.of(2026, 3, 10), vm.uiState.value.activityCalendarMonth.selectedDate)
        }

    private fun daySpendPaise(
        vm: PassbookViewModel,
        date: LocalDate,
    ): Long =
        vm.uiState.value.activityCalendarMonth.days
            .first { it.date == date }
            .netSpendPaise

    private fun setFoodShoppingSplits(
        vm: PassbookViewModel,
        transactionId: String,
        foodPaise: Long,
        shoppingPaise: Long,
    ) {
        vm.setTransactionAnnotation(
            transactionId = transactionId,
            note = "",
            tags = emptyList(),
            categorySplits =
                listOf(
                    TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), foodPaise),
                    TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), shoppingPaise),
                ),
        )
    }

    @Test
    fun `selecting category attributes matched split leg in calendar and invalidates cache when splits change`() =
        runTest(mainDispatcher) {
            val bgDispatcher = StandardTestDispatcher(testScheduler)
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = istNoon(2026, 3, 20),
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )
            vm.ingestMessages(
                listOf(
                    PassbookSmsRecord("sms-split", "AD-HDFCBK", "Rs 1000.00 debited for SUPERMART on A/C *1234", istNoon(2026, 3, 12)),
                ),
                referenceTimeMillis = istNoon(2026, 3, 20),
            )
            advanceUntilIdle()

            val splitTxnId =
                vm.uiState.value.summary.settledActivity
                    .single()
                    .id
            val targetDate = LocalDate.of(2026, 3, 12)

            setFoodShoppingSplits(vm, splitTxnId, foodPaise = 35_000L, shoppingPaise = 65_000L)
            vm.selectTab(PassbookTab.ACTIVITY)
            vm.setActivityViewMode(PassbookActivityViewMode.CALENDAR)
            advanceUntilIdle()

            val cache = vm.uiState.value.derivedCache
            assertEquals(100_000L, daySpendPaise(vm, targetDate))
            val computeCountBeforeCategory = cache.calendarBaseIndexComputeCount.get()

            vm.toggleCategoryFilter(PassbookExpenseCategory.FOOD_AND_DINING)
            advanceUntilIdle()
            assertEquals(35_000L, daySpendPaise(vm, targetDate))
            val computeCountAfterFood = cache.calendarBaseIndexComputeCount.get()
            assertTrue(computeCountAfterFood > computeCountBeforeCategory)

            setFoodShoppingSplits(vm, splitTxnId, foodPaise = 60_000L, shoppingPaise = 40_000L)
            advanceUntilIdle()
            assertEquals(60_000L, daySpendPaise(vm, targetDate))
            assertTrue(cache.calendarBaseIndexComputeCount.get() > computeCountAfterFood)

            vm.toggleCategoryFilter(PassbookExpenseCategory.FOOD_AND_DINING)
            advanceUntilIdle()
            assertEquals(100_000L, daySpendPaise(vm, targetDate))
        }

    private fun runLegacyUncachedCalendarTaps(
        state: PassbookUiState,
        targetDates: List<LocalDate>,
    ): Long {
        var checkSum = 0L
        val recurringItems = state.recurringBillsSummary.items
        val refundTotals = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(state.refundLinks)
        val linkedRefundCredits = PassbookRefundMatchRanker.linkedRefundCreditIds(state.refundLinks)
        val excludedSms = state.derivedCache.excludedIncomeSmsIds(state.messages)
        targetDates.forEach { date ->
            val baseIndex =
                PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                    settledTransactions = state.calendarBaseSettledActivity,
                    openUpcomingMandates = state.summary.openUpcomingMandates,
                    recurringBills = recurringItems,
                    cardBillDueByAccountId = state.cardBillDueByAccountId,
                    selectedAccount = state.selectedAccount,
                    annotations = state.transactionAnnotations,
                    refundTotalsByDebitId = refundTotals,
                    excludedIncomeSmsIds = excludedSms,
                    linkedRefundCreditIds = linkedRefundCredits,
                )
            val month =
                PassbookActivityCalendarCalculator.projectCalendarMonth(
                    baseIndex = baseIndex,
                    periodScope = state.periodScope,
                    selectedYearMonth = state.selectedYearMonth,
                    requestedDisplayedYearMonth = YearMonth.of(2026, 12),
                    selectedDate = date,
                    selectedCurrencyCode = state.selectedCurrencyCode,
                    selectedTrendYearMonth = state.selectedTrendYearMonth,
                    financialMonthStartDay = state.financialMonthStartDay,
                    referenceTimeMillis = state.referenceTimeMillis,
                )
            val filtered =
                state.calendarBaseSettledActivity.filter {
                    PassbookActivityCalendarCalculator.localDateOf(it.occurredAtEpochMillis) == date
                }
            checkSum += month.days.sumOf { it.netSpendPaise } + filtered.size
        }
        return checkSum
    }

    @Test
    fun `benchmark yearly ledger calendar taps month navigation and selection toggles confirms cache speedup`() {
        val state = buildSyntheticYearlyState(txnCount = 2_400)
        val targetDates = (1..15).map { day -> LocalDate.of(2026, 12, day) }

        val legacyStart = System.nanoTime()
        val legacyCheckSum = runLegacyUncachedCalendarTaps(state, targetDates)
        val legacyMs = (System.nanoTime() - legacyStart) / 1_000_000.0

        val cachedInitial = state.copy(derivedCache = PassbookDerivedCache())
        cachedInitial.activityCalendarMonth
        val cache = cachedInitial.derivedCache

        val cachedStart = System.nanoTime()
        var cachedCheckSum = 0L
        var current = cachedInitial
        targetDates.forEach { date ->
            current = current.copy(selectedCalendarDate = date, calendarDisplayedYearMonth = YearMonth.of(2026, 12))
            val month = current.activityCalendarMonth
            val filtered1 = current.filteredSettledActivity
            val filtered2 = current.filteredSettledActivity
            assertSame(filtered1, filtered2)
            cachedCheckSum += month.days.sumOf { it.netSpendPaise } + filtered1.size
        }
        repeat(10) { step ->
            current = current.copy(isActivitySelectionModeActive = step % 2 == 0)
            current.activityCalendarMonth
            current.filteredSettledActivity
        }
        (11 downTo 7).forEach { monthNum ->
            current = current.copy(calendarDisplayedYearMonth = YearMonth.of(2026, monthNum), selectedCalendarDate = null)
            current.activityCalendarMonth
        }
        val cachedMs = (System.nanoTime() - cachedStart) / 1_000_000.0

        println(
            "BENCHMARK PassbookActivityCalendar(2400 txns, 15 taps + 10 selection toggles + 5 month navs): " +
                "legacy_ms=${"%.2f".format(Locale.ROOT, legacyMs)}, cached_ms=${"%.2f".format(Locale.ROOT, cachedMs)}",
        )

        assertEquals(legacyCheckSum, cachedCheckSum)
        assertEquals(1, cache.calendarBaseIndexComputeCount.get())
        assertTrue(cache.calendarBaseIndexCacheHitCount.get() >= 20)
        assertTrue(cache.calendarMonthProjectionCacheHitCount.get() >= 10)
        assertTrue(cache.dateFilteredResultCacheHitCount.get() >= 25)
    }

    private fun buildSyntheticYearlyState(txnCount: Int): PassbookUiState {
        val merchants = listOf("Netflix", "Spotify", "Swiggy", "Zomato", "Uber", "Amazon", "BigBasket", "Airtel")
        val txns =
            List(txnCount) { idx ->
                val month = (idx % 12) + 1
                val day = ((idx / 12) % 28) + 1
                val merchant = merchants[idx % merchants.size]
                val epoch = istNoon(2026, month, day)
                if (idx % 15 == 0) {
                    makeCredit("yr-$idx", "Salary Corp", 150_000L, epoch)
                } else {
                    val debit =
                        makeDebit(
                            id = "yr-$idx",
                            merchant = merchant,
                            amountPaise = ((idx % 20) + 1) * 5_000L,
                            epochMillis = epoch,
                            accountId = if (idx % 2 == 0) "acct-hdfc" else "acct-icici",
                        )
                    if (merchant == "Netflix" || merchant == "Spotify") {
                        debit.copy(matchedMandateId = "mandate-yr-$idx")
                    } else {
                        debit
                    }
                }
            }
        val summary =
            MonthlyPassbookSummary(
                monthLabel = SmsDateFormatter.formatMonthYear(istNoon(2026, 12, 10)),
                netSpendPaise = 1_000_000L,
                settledExpenseCount = txnCount,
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
            selectedTab = PassbookTab.ACTIVITY,
            activityViewMode = PassbookActivityViewMode.CALENDAR,
            periodScope = PassbookPeriodScope.Year(2026),
            referenceTimeMillis = istNoon(2026, 12, 20),
        )
    }
}
