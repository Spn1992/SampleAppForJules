package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class PassbookManualRecurringEngineAndForecastTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun istMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 10,
        minute: Int = 0,
    ): Long =
        ZonedDateTime
            .of(year, month, day, hour, minute, 0, 0, PassbookManualRecurringScheduleEngine.INDIA_ZONE)
            .toInstant()
            .toEpochMilli()

    @Suppress("LongParameterList")
    private fun sampleTemplate(
        id: String = "mrt_rent",
        merchantName: String = "House Rent",
        amountPaise: Long = 1_500_000L,
        direction: TransactionDirection = TransactionDirection.DEBIT,
        cadence: PassbookRecurringCadence = PassbookRecurringCadence.MONTHLY,
        startDate: LocalDate = LocalDate.of(2026, 1, 5),
        endDate: LocalDate? = null,
        remainingCount: Int? = null,
        postingMode: PassbookManualRecurringPostingMode = PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
        lifecycleState: PassbookCommitmentLifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
        categoryKey: PassbookCategoryKey? = null,
    ): ManualRecurringTemplate =
        ManualRecurringTemplate(
            id = id,
            direction = direction,
            merchantName = merchantName,
            amountPaise = amountPaise,
            cadence = cadence,
            startDate = startDate,
            endDate = endDate,
            remainingCount = remainingCount,
            postingMode = postingMode,
            lifecycleState = lifecycleState,
            categoryKey = categoryKey,
            note = "Monthly schedule",
            tags = listOf("fixed"),
        )

    private fun emptySummary(accounts: List<FinancialAccountRef> = emptyList()): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Mar 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = accounts,
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = emptyList(),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    @Test
    fun scheduleEngine_clampsMonthEndDatesAndRespectsEndDateAndRemainingCount() {
        val monthEndTemplate =
            sampleTemplate(
                id = "mrt_monthend",
                startDate = LocalDate.of(2026, 1, 31),
                endDate = LocalDate.of(2026, 4, 15),
                remainingCount = 3,
            )
        val dueDates =
            PassbookManualRecurringScheduleEngine.generateDueDatesUpTo(
                template = monthEndTemplate,
                processedKeys = emptySet(),
                upToDate = LocalDate.of(2026, 5, 1),
            )
        assertEquals(
            listOf(
                LocalDate.of(2026, 1, 31),
                LocalDate.of(2026, 2, 28),
                LocalDate.of(2026, 3, 31),
            ),
            dueDates,
        )
    }

    @Test
    fun scheduleEngine_supportsDailyAndWeeklyCadencesInIstTimezone() {
        val daily =
            sampleTemplate(
                id = "mrt_milk",
                cadence = PassbookRecurringCadence.DAILY,
                startDate = LocalDate.of(2026, 3, 10),
            )
        val weekly =
            sampleTemplate(
                id = "mrt_maid",
                cadence = PassbookRecurringCadence.WEEKLY,
                startDate = LocalDate.of(2026, 3, 1),
            )
        val evaluation =
            PassbookManualRecurringScheduleEngine.evaluateDueOccurrences(
                templates = listOf(daily, weekly),
                processedKeys = emptySet(),
                referenceTimeMillis = istMillis(2026, 3, 12, hour = 0, minute = 5),
            )
        val dailyDates = evaluation.confirmDue.filter { it.template.id == "mrt_milk" }.map { it.dueDate }
        val weeklyDates = evaluation.confirmDue.filter { it.template.id == "mrt_maid" }.map { it.dueDate }
        assertEquals(
            listOf(LocalDate.of(2026, 3, 10), LocalDate.of(2026, 3, 11), LocalDate.of(2026, 3, 12)),
            dailyDates,
        )
        assertEquals(listOf(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 8)), weeklyDates)
    }

    @Test
    fun viewModel_autoPostIsIdempotentAcrossRepeatedRefreshesAndClockSkew() {
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val manualRecurringStore =
            InMemoryPassbookManualRecurringStore(
                initialTemplates =
                    listOf(
                        sampleTemplate(
                            id = "mrt_auto",
                            merchantName = "Gym Cash",
                            amountPaise = 200_000L,
                            startDate = LocalDate.of(2026, 3, 1),
                            postingMode = PassbookManualRecurringPostingMode.AUTO_POST,
                        ),
                    ),
            )
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = istMillis(2026, 3, 5),
                defaultDispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                localMetadataStore = localMetadataStore,
                manualRecurringStore = manualRecurringStore,
            )

        assertEquals(1, localMetadataStore.manualCashExpenses.value.size)
        val posted = localMetadataStore.manualCashExpenses.value.first()
        assertEquals("cash_rec_mrt_auto_2026-03-01", posted.id)
        assertEquals("Gym Cash", posted.merchantName)
        assertEquals(200_000L, posted.amountPaise)
        assertTrue(
            vm.uiState.value.dueManualRecurringOccurrences
                .isEmpty(),
        )

        // Repeat refresh at same time and with backward clock skew — zero duplicates.
        vm.refreshDueManualRecurringOccurrences(istMillis(2026, 3, 5))
        vm.refreshDueManualRecurringOccurrences(istMillis(2026, 3, 1))
        vm.refreshDueManualRecurringOccurrences(istMillis(2026, 2, 20))
        assertEquals(1, localMetadataStore.manualCashExpenses.value.size)
        assertEquals(1, manualRecurringStore.occurrences.value.size)
    }

    @Test
    fun viewModel_confirmEditAndSkipFlowsPreserveHistoryOnTemplateDelete() {
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val manualRecurringStore = InMemoryPassbookManualRecurringStore()
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = istMillis(2026, 3, 10),
                defaultDispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                localMetadataStore = localMetadataStore,
                manualRecurringStore = manualRecurringStore,
            )

        val confirmTemplate =
            sampleTemplate(
                id = "mrt_rent",
                merchantName = "House Rent",
                amountPaise = 1_500_000L,
                startDate = LocalDate.of(2026, 3, 1),
                postingMode = PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
            )
        val skipTemplate =
            sampleTemplate(
                id = "mrt_milk",
                merchantName = "Milk Vendor",
                amountPaise = 12_000L,
                startDate = LocalDate.of(2026, 3, 5),
                postingMode = PassbookManualRecurringPostingMode.CONFIRM_ON_DUE,
            )
        vm.saveManualRecurringTemplate(confirmTemplate)
        vm.saveManualRecurringTemplate(skipTemplate)

        assertEquals(2, vm.uiState.value.dueManualRecurringOccurrences.size)

        val dueRent =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.template.id == "mrt_rent" }
        val dueMilk =
            vm.uiState.value.dueManualRecurringOccurrences
                .first { it.template.id == "mrt_milk" }

        vm.confirmDueManualRecurringOccurrence(dueRent)
        vm.skipDueManualRecurringOccurrence(dueMilk)

        assertTrue(
            vm.uiState.value.dueManualRecurringOccurrences
                .isEmpty(),
        )
        assertEquals(1, localMetadataStore.manualCashExpenses.value.size)
        assertEquals(
            PassbookManualRecurringOccurrenceStatus.SKIPPED,
            manualRecurringStore.occurrences.value[dueMilk.occurrenceKey]?.status,
        )

        // Deleting template stops future occurrences while preserving posted ManualCashExpense.
        vm.deleteManualRecurringTemplate("mrt_rent")
        assertEquals(1, localMetadataStore.manualCashExpenses.value.size)
        assertEquals(
            "House Rent",
            localMetadataStore.manualCashExpenses.value
                .first()
                .merchantName,
        )
    }

    @Test
    fun recurringCommitmentsEngine_mergesManualDebitsWithZeroSmsAndExcludesCreditsAndPausedFromTotals() {
        val activeDebit =
            sampleTemplate(
                id = "mrt_rent",
                merchantName = "House Rent",
                amountPaise = 1_500_000L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 3, 15),
            )
        val pausedDebit =
            sampleTemplate(
                id = "mrt_gym",
                merchantName = "Gym",
                amountPaise = 200_000L,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 3, 20),
                lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
            )
        val activeCredit =
            sampleTemplate(
                id = "mrt_salary",
                merchantName = "Consulting Retainer",
                amountPaise = 5_000_000L,
                direction = TransactionDirection.CREDIT,
                cadence = PassbookRecurringCadence.MONTHLY,
                startDate = LocalDate.of(2026, 3, 28),
            )

        val summary =
            PassbookRecurringCommitmentsEngine.computeSummary(
                summary = emptySummary(),
                periodBounds = null,
                selectedAccountId = null,
                categorizer = {
                    PassbookResolvedCategory(
                        key = PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
                        label = "Other",
                        isCustom = false,
                    )
                },
                manualRecurringTemplates = listOf(activeDebit, pausedDebit, activeCredit),
                processedOccurrenceKeys = emptySet(),
                referenceTimeMillis = istMillis(2026, 3, 10),
            )

        assertFalse(summary.isEmpty)
        assertEquals(2, summary.items.size)
        assertEquals(1, summary.activeCount)
        assertEquals(1, summary.pausedCount)
        assertEquals(1_500_000L, summary.totalMonthlyPaise)
        assertEquals(18_000_000L, summary.totalAnnualizedPaise)
        assertNotNull(summary.items.first { it.merchantDisplayName == "House Rent" }.manualTemplateId)
    }

    @Test
    fun calendar_projectsActiveManualDebitsAndExcludesPaused() {
        val refMillis = istMillis(2026, 3, 10)
        val templates =
            listOf(
                sampleTemplate(
                    id = "mrt_rent",
                    merchantName = "House Rent",
                    amountPaise = 1_500_000L,
                    startDate = LocalDate.of(2026, 3, 20),
                ),
                sampleTemplate(
                    id = "mrt_paused",
                    merchantName = "Paused Club",
                    amountPaise = 300_000L,
                    startDate = LocalDate.of(2026, 3, 22),
                    lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
                ),
            )

        val calendarIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = emptyList(),
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                manualRecurringTemplates = templates,
                processedOccurrenceKeys = emptySet(),
                referenceTimeMillis = refMillis,
            )
        val march20Bills = calendarIndex.billsByDate[LocalDate.of(2026, 3, 20)].orEmpty()
        assertEquals(1, march20Bills.size)
        assertEquals(PassbookCalendarBillSource.MANUAL_RECURRING, march20Bills.first().source)
        assertEquals("mrt_rent", march20Bills.first().manualTemplateId)
        assertTrue(calendarIndex.billsByDate[LocalDate.of(2026, 3, 22)].isNullOrEmpty())
    }

    private fun sampleBankAccount(refMillis: Long): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "acct_hdfc",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ••4321",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            reportedBalancePaise = 5_000_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = refMillis,
            lastSmsId = "sms_1",
        )

    @Test
    fun forwardCashflow_projectsManualDebitsAndCreditsRespectingLifecycle() {
        val refMillis = istMillis(2026, 3, 10)
        val bankAccount = sampleBankAccount(refMillis)
        val templates =
            listOf(
                sampleTemplate(
                    id = "mrt_rent",
                    merchantName = "House Rent",
                    amountPaise = 1_500_000L,
                    startDate = LocalDate.of(2026, 3, 20),
                ),
                sampleTemplate(
                    id = "mrt_paused",
                    merchantName = "Paused Club",
                    amountPaise = 300_000L,
                    startDate = LocalDate.of(2026, 3, 22),
                    lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
                ),
                sampleTemplate(
                    id = "mrt_income",
                    merchantName = "Monthly Stipend",
                    amountPaise = 2_000_000L,
                    direction = TransactionDirection.CREDIT,
                    startDate = LocalDate.of(2026, 3, 25),
                ),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = listOf(bankAccount),
                    hiddenAccountIds = emptySet(),
                    selectedAccountId = null,
                    openUpcomingMandates = emptyList(),
                    recurringBills = emptyList(),
                    cardBillDueByAccountId = emptyMap(),
                    settledActivity = emptyList(),
                    referenceTimeMillis = refMillis,
                    manualRecurringTemplates = templates,
                    processedOccurrenceKeys = emptySet(),
                ),
            )

        assertEquals(1_500_000L, forecast.billsOnly30d.totalProjectedBillsPaise)
        assertEquals(3_500_000L, forecast.billsOnly30d.endingLiquidBalancePaise)
        assertEquals(2_000_000L, forecast.inferredMonthlyIncomePaise)
        assertTrue(forecast.hasInferredIncomeBaseline)
        val withIncome30d = forecast.withIncomeByHorizon[PassbookForecastHorizon.DAYS_30]
        assertNotNull(withIncome30d)
        assertEquals(2_000_000L, withIncome30d?.totalProjectedIncomePaise)
        assertEquals(5_500_000L, withIncome30d?.endingLiquidBalancePaise)
    }

    @Test
    fun forwardCashflow_includesOverdueManualDebitsAndExcludesProcessedOrPaused() {
        val refMillis = istMillis(2026, 3, 10)
        val processedFebKey = PassbookManualRecurringScheduleEngine.occurrenceKey("mrt_rent", LocalDate.of(2026, 2, 5))
        val templates =
            listOf(
                sampleTemplate(
                    id = "mrt_rent",
                    merchantName = "House Rent",
                    amountPaise = 1_500_000L,
                    startDate = LocalDate.of(2026, 2, 5),
                ),
                sampleTemplate(
                    id = "mrt_paused",
                    merchantName = "Paused Club",
                    amountPaise = 400_000L,
                    startDate = LocalDate.of(2026, 3, 1),
                    lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
                ),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = listOf(sampleBankAccount(refMillis)),
                    referenceTimeMillis = refMillis,
                    manualRecurringTemplates = templates,
                    processedOccurrenceKeys = setOf(processedFebKey),
                ),
            )

        assertEquals(1, forecast.overdueBillCount)
        assertEquals(1_500_000L, forecast.overdueBillsPaise)
        assertEquals(3_000_000L, forecast.billsOnly30d.totalProjectedBillsPaise)
        assertEquals(2_000_000L, forecast.safeToSpend30dPaise)

        val bills30d = forecast.billsOnly30d.bills
        assertEquals(listOf(LocalDate.of(2026, 3, 5), LocalDate.of(2026, 4, 5)), bills30d.map { it.dueDate })
        assertTrue(bills30d.first().isOverdue)
        assertEquals(PassbookCalendarBillSource.MANUAL_RECURRING, bills30d.first().source)
        assertFalse(bills30d.last().isOverdue)
        assertTrue(bills30d.none { it.title == "Paused Club" })
        for (horizon in PassbookForecastHorizon.entries) {
            val horizonForecast = forecast.forecastFor(horizon, includeRecurringIncome = false)
            assertEquals(1, horizonForecast.overdueBillCount)
            assertEquals(1_500_000L, horizonForecast.overdueBillsPaise)
        }
    }

    @Test
    fun forwardCashflow_surfacesUnpaidPastOccurrencesWhenEndDateBeforeTodayUntilProcessed() {
        val refMillis = istMillis(2026, 3, 10)
        val janKey = PassbookManualRecurringScheduleEngine.occurrenceKey("mrt_ended", LocalDate.of(2026, 1, 15))
        val febKey = PassbookManualRecurringScheduleEngine.occurrenceKey("mrt_ended", LocalDate.of(2026, 2, 15))
        val endedTemplate =
            sampleTemplate(
                id = "mrt_ended",
                merchantName = "Short Course EMI",
                amountPaise = 250_000L,
                startDate = LocalDate.of(2026, 1, 15),
                endDate = LocalDate.of(2026, 2, 15),
            )

        val unpaidForecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = listOf(sampleBankAccount(refMillis)),
                    referenceTimeMillis = refMillis,
                    manualRecurringTemplates = listOf(endedTemplate),
                    processedOccurrenceKeys = setOf(janKey),
                ),
            )

        assertEquals(1, unpaidForecast.overdueBillCount)
        assertEquals(250_000L, unpaidForecast.overdueBillsPaise)
        assertEquals(4_750_000L, unpaidForecast.safeToSpend30dPaise)
        assertEquals(listOf(LocalDate.of(2026, 2, 15)), unpaidForecast.billsOnly30d.bills.map { it.dueDate })
        assertTrue(
            unpaidForecast.billsOnly30d.bills
                .single()
                .isOverdue,
        )

        val fullyProcessedForecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = listOf(sampleBankAccount(refMillis)),
                    referenceTimeMillis = refMillis,
                    manualRecurringTemplates = listOf(endedTemplate),
                    processedOccurrenceKeys = setOf(janKey, febKey),
                ),
            )

        assertEquals(0, fullyProcessedForecast.overdueBillCount)
        assertEquals(0L, fullyProcessedForecast.overdueBillsPaise)
        assertEquals(5_000_000L, fullyProcessedForecast.safeToSpend30dPaise)
        assertTrue(fullyProcessedForecast.billsOnly30d.bills.isEmpty())
    }

    private fun dailyAutoPostTemplate(
        id: String,
        merchantName: String,
        amountPaise: Long,
        categoryKey: PassbookCategoryKey,
    ): ManualRecurringTemplate =
        sampleTemplate(
            id = id,
            merchantName = merchantName,
            amountPaise = amountPaise,
            cadence = PassbookRecurringCadence.DAILY,
            startDate = LocalDate.of(2026, 3, 1),
            postingMode = PassbookManualRecurringPostingMode.AUTO_POST,
            categoryKey = categoryKey,
        )

    @Test
    fun viewModel_autoPostCatchUpBatchesMixedCategoriesAndPreservesUnrelatedOverrides() {
        val unrelatedTxId = "sms_unrelated_tx"
        val unrelatedKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val staleBuiltInId =
            PassbookManualRecurringScheduleEngine.deterministicExpenseId("mrt_builtin", LocalDate.of(2026, 3, 1))
        val customKey = PassbookCategoryKey.custom("pet_care")
        val builtInKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val metadataSpy = SpyPassbookLocalMetadataStore()
        val overrideSpy =
            SpyPassbookCategoryOverrideStore(
                InMemoryPassbookCategoryOverrideStore(
                    initialKeyOverrides =
                        mapOf(
                            unrelatedTxId to unrelatedKey,
                            staleBuiltInId to PassbookCategoryKey.custom("stale_override"),
                        ),
                ),
            )
        val recurringStore =
            InMemoryPassbookManualRecurringStore(
                initialTemplates =
                    listOf(
                        dailyAutoPostTemplate("mrt_builtin", "Daily Milk", 10_000L, builtInKey),
                        dailyAutoPostTemplate("mrt_custom", "Pet Walker", 25_000L, customKey),
                    ),
            )
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = istMillis(2026, 3, 5),
                defaultDispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                localMetadataStore = metadataSpy,
                categoryOverrideStore = overrideSpy,
                manualRecurringStore = recurringStore,
            )

        assertEquals(1, metadataSpy.batchUpsertCalls)
        assertEquals(0, metadataSpy.singleUpsertCalls)
        assertEquals(10, metadataSpy.lastBatchSize)
        assertEquals(1, overrideSpy.batchOverrideCalls)
        assertEquals(0, overrideSpy.singleOverrideCalls)
        val posted = metadataSpy.manualCashExpenses.value
        assertEquals(10, posted.size)
        assertEquals(10, recurringStore.occurrences.value.size)
        assertTrue(
            recurringStore.occurrences.value.values
                .all { it.postedExpenseId?.startsWith(MANUAL_CASH_ID_PREFIX) == true },
        )
        val builtInPosted = posted.filter { it.merchantName == "Daily Milk" }
        val customPosted = posted.filter { it.merchantName == "Pet Walker" }
        assertTrue(builtInPosted.size == 5 && builtInPosted.all { it.category == PassbookExpenseCategory.FOOD_AND_DINING })
        assertTrue(customPosted.size == 5 && customPosted.all { it.category == null && overrideSpy.keyOverrides.value[it.id] == customKey })
        assertNull(overrideSpy.keyOverrides.value[staleBuiltInId])
        assertEquals(unrelatedKey, overrideSpy.keyOverrides.value[unrelatedTxId])
        assertEquals(unrelatedKey, vm.uiState.value.categoryKeyOverrides[unrelatedTxId])
        assertEquals(10, vm.uiState.value.summary.allTransactions.size)
    }

    @Test
    fun viewModel_autoPostCatchUpWithOnlyBuiltInCategoriesSkipsOverrideWrites() {
        val metadataSpy = SpyPassbookLocalMetadataStore()
        val overrideSpy = SpyPassbookCategoryOverrideStore()
        val recurringStore =
            InMemoryPassbookManualRecurringStore(
                initialTemplates =
                    listOf(
                        dailyAutoPostTemplate(
                            id = "mrt_utilities",
                            merchantName = "Water Can",
                            amountPaise = 8_000L,
                            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.BILLS_AND_UTILITIES),
                        ),
                    ),
            )
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = istMillis(2026, 3, 6),
                defaultDispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                localMetadataStore = metadataSpy,
                categoryOverrideStore = overrideSpy,
                manualRecurringStore = recurringStore,
            )

        assertEquals(1, metadataSpy.batchUpsertCalls)
        assertEquals(0, metadataSpy.singleUpsertCalls)
        assertEquals(6, metadataSpy.lastBatchSize)
        assertEquals(0, overrideSpy.batchOverrideCalls)
        assertEquals(0, overrideSpy.singleOverrideCalls)
        assertEquals(6, metadataSpy.manualCashExpenses.value.size)
        assertTrue(metadataSpy.manualCashExpenses.value.all { it.category == PassbookExpenseCategory.BILLS_AND_UTILITIES })
        assertEquals(6, vm.uiState.value.summary.allTransactions.size)
    }
}

private class SpyPassbookLocalMetadataStore(
    private val delegate: InMemoryPassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
) : PassbookLocalMetadataStore by delegate {
    var singleUpsertCalls: Int = 0
        private set
    var batchUpsertCalls: Int = 0
        private set
    var lastBatchSize: Int = 0
        private set

    override fun upsertManualCashExpense(expense: ManualCashExpense) {
        singleUpsertCalls += 1
        delegate.upsertManualCashExpense(expense)
    }

    override fun upsertManualCashExpenses(expenses: List<ManualCashExpense>) {
        batchUpsertCalls += 1
        lastBatchSize = expenses.size
        delegate.upsertManualCashExpenses(expenses)
    }
}

private class SpyPassbookCategoryOverrideStore(
    private val delegate: InMemoryPassbookCategoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
) : PassbookCategoryOverrideStore by delegate {
    var singleOverrideCalls: Int = 0
        private set
    var batchOverrideCalls: Int = 0
        private set

    override fun setCategoryKeyOverride(
        transactionId: String,
        categoryKey: PassbookCategoryKey?,
    ) {
        singleOverrideCalls += 1
        delegate.setCategoryKeyOverride(transactionId, categoryKey)
    }

    override fun applyCategoryKeyOverrides(updates: Map<String, PassbookCategoryKey?>) {
        batchOverrideCalls += 1
        delegate.applyCategoryKeyOverrides(updates)
    }
}
