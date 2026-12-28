package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

class PassbookManualRecurringDoubleCountingTest {
    private val refMillis: Long = istMillis(2026, 3, 10)
    private val bankAccount: FinancialAccountRef =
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

    private fun istMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 10,
    ): Long =
        ZonedDateTime
            .of(year, month, day, hour, 0, 0, 0, PassbookManualRecurringScheduleEngine.INDIA_ZONE)
            .toInstant()
            .toEpochMilli()

    private fun sampleTemplate(
        id: String,
        merchantName: String,
        amountPaise: Long,
        direction: TransactionDirection = TransactionDirection.DEBIT,
        startDate: LocalDate = LocalDate.of(2026, 1, 20),
    ): ManualRecurringTemplate =
        ManualRecurringTemplate(
            id = id,
            direction = direction,
            merchantName = merchantName,
            amountPaise = amountPaise,
            cadence = PassbookRecurringCadence.MONTHLY,
            startDate = startDate,
        )

    private fun postedOccurrences(
        template: ManualRecurringTemplate,
        dates: List<LocalDate>,
    ): Pair<List<FinancialTransaction>, Set<String>> {
        val txns =
            dates.map { dueDate ->
                PassbookManualRecurringScheduleEngine
                    .buildManualCashExpenseForOccurrence(template, dueDate)
                    .toFinancialTransaction()
            }
        val keys =
            dates
                .map { PassbookManualRecurringScheduleEngine.occurrenceKey(template.id, it) }
                .toSet()
        return txns to keys
    }

    private fun computeCommitments(
        settledActivity: List<FinancialTransaction>,
        templates: List<ManualRecurringTemplate> = emptyList(),
        processedKeys: Set<String> = emptySet(),
    ): PassbookRecurringBillsSummary =
        PassbookRecurringCommitmentsEngine.computeSummary(
            summary =
                MonthlyPassbookSummary(
                    monthLabel = "Mar 2026",
                    netSpendPaise = 0L,
                    settledExpenseCount = settledActivity.count { it.direction == TransactionDirection.DEBIT },
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    expiredOptOutMandatePaise = 0L,
                    supersededNoticeCount = 0,
                    expiredNoticeCount = 0,
                    accounts = listOf(bankAccount),
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = settledActivity,
                    allTransactions = settledActivity,
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                ),
            periodBounds = null,
            selectedAccountId = null,
            categorizer = {
                PassbookResolvedCategory(
                    key = PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
                    label = "Other",
                    isCustom = false,
                )
            },
            manualRecurringTemplates = templates,
            processedOccurrenceKeys = processedKeys,
            referenceTimeMillis = refMillis,
        )

    private fun computeForecast(
        settledActivity: List<FinancialTransaction>,
        recurringBills: List<PassbookRecurringBillItem> = emptyList(),
        templates: List<ManualRecurringTemplate> = emptyList(),
        processedKeys: Set<String> = emptySet(),
    ): PassbookForwardCashflowSummary =
        PassbookForwardCashflowCalculator.computeForecast(
            PassbookForwardCashflowInput(
                accounts = listOf(bankAccount),
                hiddenAccountIds = emptySet(),
                selectedAccountId = null,
                openUpcomingMandates = emptyList(),
                recurringBills = recurringBills,
                cardBillDueByAccountId = emptyMap(),
                settledActivity = settledActivity,
                referenceTimeMillis = refMillis,
                manualRecurringTemplates = templates,
                processedOccurrenceKeys = processedKeys,
            ),
        )

    private fun buildCalendar(
        settledActivity: List<FinancialTransaction>,
        recurringBills: List<PassbookRecurringBillItem>,
        templates: List<ManualRecurringTemplate>,
        processedKeys: Set<String>,
    ) = PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
        settledTransactions = settledActivity,
        openUpcomingMandates = emptyList(),
        recurringBills = recurringBills,
        cardBillDueByAccountId = emptyMap(),
        manualRecurringTemplates = templates,
        processedOccurrenceKeys = processedKeys,
        referenceTimeMillis = refMillis,
    )

    @Test
    fun manualRecurringPostedPredicate_matchesOnlyTemplatePostedPrefix() {
        val postedId =
            PassbookManualRecurringScheduleEngine.deterministicExpenseId(
                templateId = "mrt_rent",
                dueDate = LocalDate.of(2026, 2, 5),
            )
        assertEquals("cash_rec_mrt_rent_2026-02-05", postedId)
        assertTrue(isManualRecurringPostedTransactionId(postedId))

        val postedTxn =
            ManualCashExpense(
                id = postedId,
                merchantName = "House Rent",
                amountPaise = 1_500_000L,
                occurredAtEpochMillis = istMillis(2026, 2, 5),
            ).toFinancialTransaction()
        assertTrue(isManualRecurringPostedTransaction(postedTxn))
        assertTrue(isManualCashTransaction(postedTxn))

        val adHocTxn =
            ManualCashExpense(
                id = "cash_550e8400-e29b-41d4-a716-446655440000",
                merchantName = "Coffee Shop",
                amountPaise = 25_000L,
                occurredAtEpochMillis = istMillis(2026, 2, 5),
            ).toFinancialTransaction()
        assertFalse(isManualRecurringPostedTransactionId(adHocTxn.id))
        assertFalse(isManualRecurringPostedTransaction(adHocTxn))
        assertTrue(isManualCashTransaction(adHocTxn))

        assertFalse(isManualRecurringPostedTransactionId("sms_12345"))
        assertFalse(isManualRecurringPostedTransactionId(""))
    }

    @Test
    fun postedManualRecurringDebits_doNotDoubleCountInCommitmentsForecastOrCalendar() {
        val rentTemplate = sampleTemplate(id = "mrt_rent", merchantName = "House Rent", amountPaise = 1_500_000L)
        val (postedDebits, processedKeys) =
            postedOccurrences(rentTemplate, listOf(LocalDate.of(2026, 1, 20), LocalDate.of(2026, 2, 20)))

        val commitments = computeCommitments(postedDebits, listOf(rentTemplate), processedKeys)
        assertEquals(1, commitments.items.size)
        assertEquals(1, commitments.activeCount)
        assertEquals(rentTemplate.id, commitments.items.first().manualTemplateId)
        assertEquals(1_500_000L, commitments.totalMonthlyPaise)
        assertEquals(18_000_000L, commitments.totalAnnualizedPaise)

        val forecast = computeForecast(postedDebits, commitments.items, listOf(rentTemplate), processedKeys)
        assertEquals(1, forecast.billsOnly30d.billCount)
        assertEquals(1_500_000L, forecast.billsOnly30d.totalProjectedBillsPaise)
        assertEquals(3_500_000L, forecast.billsOnly30d.endingLiquidBalancePaise)
        assertEquals(2, forecast.billsOnlyByHorizon[PassbookForecastHorizon.DAYS_60]?.billCount)
        assertEquals(3_000_000L, forecast.billsOnlyByHorizon[PassbookForecastHorizon.DAYS_60]?.totalProjectedBillsPaise)
        assertEquals(3, forecast.billsOnlyByHorizon[PassbookForecastHorizon.DAYS_90]?.billCount)
        assertEquals(4_500_000L, forecast.billsOnlyByHorizon[PassbookForecastHorizon.DAYS_90]?.totalProjectedBillsPaise)

        val calendar = buildCalendar(postedDebits, commitments.items, listOf(rentTemplate), processedKeys)
        val march20Bills = calendar.billsByDate[LocalDate.of(2026, 3, 20)].orEmpty()
        assertEquals(1, march20Bills.size)
        assertEquals(PassbookCalendarBillSource.MANUAL_RECURRING, march20Bills.first().source)
        assertEquals(rentTemplate.id, march20Bills.first().manualTemplateId)
    }

    @Test
    fun postedManualRecurringCredits_doNotInflateForecastIncomeWhileKeepingSettledIncome() {
        val incomeTemplate =
            sampleTemplate(
                id = "mrt_freelance",
                merchantName = "Freelance Retainer",
                amountPaise = 2_000_000L,
                direction = TransactionDirection.CREDIT,
                startDate = LocalDate.of(2026, 1, 25),
            )
        val (postedCredits, processedKeys) =
            postedOccurrences(incomeTemplate, listOf(LocalDate.of(2026, 1, 25), LocalDate.of(2026, 2, 25)))

        assertTrue(postedCredits.all { countsTowardPassbookIncome(it) })

        val forecast = computeForecast(postedCredits, emptyList(), listOf(incomeTemplate), processedKeys)
        assertEquals(2_000_000L, forecast.inferredMonthlyIncomePaise)
        assertEquals(0, forecast.inferredIncomeMonthCount)
        assertEquals(2_000_000L, forecast.withIncomeByHorizon[PassbookForecastHorizon.DAYS_30]?.totalProjectedIncomePaise)
        assertEquals(7_000_000L, forecast.withIncomeByHorizon[PassbookForecastHorizon.DAYS_30]?.endingLiquidBalancePaise)
        assertEquals(4_000_000L, forecast.withIncomeByHorizon[PassbookForecastHorizon.DAYS_60]?.totalProjectedIncomePaise)
        assertEquals(6_000_000L, forecast.withIncomeByHorizon[PassbookForecastHorizon.DAYS_90]?.totalProjectedIncomePaise)
    }

    @Test
    fun pausedOrCancelledManualRecurringTemplate_doesNotReinferFromPostedCashRecEntries() {
        val postedDates = listOf(LocalDate.of(2026, 1, 20), LocalDate.of(2026, 2, 20))
        val inactiveStates =
            listOf(
                PassbookCommitmentLifecycleState.PAUSED,
                PassbookCommitmentLifecycleState.CANCELLED,
            )

        for (inactiveState in inactiveStates) {
            val inactiveTemplate =
                sampleTemplate(
                    id = "mrt_club_${inactiveState.name.lowercase()}",
                    merchantName = "Fitness Club",
                    amountPaise = 400_000L,
                ).copy(lifecycleState = inactiveState)
            val (postedDebits, processedKeys) = postedOccurrences(inactiveTemplate, postedDates)

            val commitments = computeCommitments(postedDebits, listOf(inactiveTemplate), processedKeys)
            assertEquals(1, commitments.items.size)
            assertEquals(inactiveTemplate.id, commitments.items.first().manualTemplateId)
            assertEquals(0, commitments.activeCount)
            assertEquals(0L, commitments.totalMonthlyPaise)

            val forecast = computeForecast(postedDebits, commitments.items, listOf(inactiveTemplate), processedKeys)
            assertEquals(0, forecast.billsOnly30d.billCount)
            assertEquals(0L, forecast.billsOnly30d.totalProjectedBillsPaise)
            assertEquals(0, forecast.billsOnlyByHorizon[PassbookForecastHorizon.DAYS_90]?.billCount)

            val calendar = buildCalendar(postedDebits, commitments.items, listOf(inactiveTemplate), processedKeys)
            assertTrue(calendar.billsByDate[LocalDate.of(2026, 3, 20)].isNullOrEmpty())
        }
    }

    @Test
    fun adHocManualCashEntries_retainRecurringDetectionAndIncomeInference() {
        val settledActivity =
            listOf(
                ManualCashExpense(
                    id = "cash_11111111-1111-1111-1111-111111111111",
                    merchantName = "Local Newspaper",
                    amountPaise = 50_000L,
                    occurredAtEpochMillis = istMillis(2026, 1, 20),
                ).toFinancialTransaction(),
                ManualCashExpense(
                    id = "cash_22222222-2222-2222-2222-222222222222",
                    merchantName = "Local Newspaper",
                    amountPaise = 50_000L,
                    occurredAtEpochMillis = istMillis(2026, 2, 20),
                ).toFinancialTransaction(),
                ManualCashExpense(
                    id = "cash_33333333-3333-3333-3333-333333333333",
                    merchantName = "Tutoring Cash",
                    amountPaise = 1_000_000L,
                    occurredAtEpochMillis = istMillis(2026, 1, 25),
                    direction = TransactionDirection.CREDIT,
                ).toFinancialTransaction(),
                ManualCashExpense(
                    id = "cash_44444444-4444-4444-4444-444444444444",
                    merchantName = "Tutoring Cash",
                    amountPaise = 1_000_000L,
                    occurredAtEpochMillis = istMillis(2026, 2, 25),
                    direction = TransactionDirection.CREDIT,
                ).toFinancialTransaction(),
            )

        val commitments = computeCommitments(settledActivity)
        assertEquals(1, commitments.items.size)
        assertEquals(1, commitments.activeCount)
        assertNull(commitments.items.first().manualTemplateId)
        assertEquals(50_000L, commitments.totalMonthlyPaise)

        val forecast = computeForecast(settledActivity, commitments.items)
        assertEquals(1, forecast.billsOnly30d.billCount)
        assertEquals(50_000L, forecast.billsOnly30d.totalProjectedBillsPaise)
        assertEquals(1_000_000L, forecast.inferredMonthlyIncomePaise)
        assertEquals(2, forecast.inferredIncomeMonthCount)
        assertTrue(forecast.hasInferredIncomeBaseline)
        val withIncome30d = forecast.withIncomeByHorizon[PassbookForecastHorizon.DAYS_30]
        assertTrue((withIncome30d?.totalProjectedIncomePaise ?: 0L) > 0L)
    }
}
