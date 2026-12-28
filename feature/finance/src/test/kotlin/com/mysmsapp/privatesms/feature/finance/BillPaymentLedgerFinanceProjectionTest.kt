package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BillPaymentLedgerFinanceProjectionTest {
    private val zoneId = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 6, 10)
    private val todayEpochMillis = today.atStartOfDay(zoneId).toInstant().toEpochMilli()
    private val dueDate = today.plusDays(5)
    private val dueEpochMillis = dueDate.atStartOfDay(zoneId).toInstant().toEpochMilli()

    @Test
    fun `SmartReminderItem remainingAmountPaise clamps at zero`() {
        val partial =
            SmartReminderItem(
                reminderId = "sr-1",
                sourceSmsId = "sms:1",
                linkedTransactionId = "txn-1",
                title = "HDFC Card Bill",
                provider = "HDFC Bank",
                amountPaise = 500_000L,
                paidAmountPaise = 200_000L,
                dueAtEpochMillis = dueEpochMillis,
                umnOrMandateRef = null,
                accountLast4 = "4821",
                state = ReminderLifecycleState.ACTIVE,
            )
        assertEquals(300_000L, partial.remainingAmountPaise)

        val overpaid = partial.copy(paidAmountPaise = 650_000L)
        assertEquals(0L, overpaid.remainingAmountPaise)
    }

    @Test
    @Suppress("LongMethod")
    fun `PassbookCardBillDueMatcher, liquid summary, calendar, and cashflow all use remaining unpaid balance`() {
        val card =
            FinancialAccountRef(
                accountId = "hdfc_4821",
                institution = "HDFC Bank",
                displayName = "HDFC Bank Card",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "4821",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 1_500_000L,
                totalCreditLimitPaise = 2_000_000L,
                lastSmsTimestampMillis = todayEpochMillis,
                lastSmsId = "sms-card-1",
            )
        val bank =
            FinancialAccountRef(
                accountId = "hdfc_9012",
                institution = "HDFC Bank",
                displayName = "HDFC Savings",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "9012",
                reportedBalancePaise = 1_000_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = todayEpochMillis,
                lastSmsId = "sms-bank-1",
            )

        val bundle =
            ReminderWithSchedules(
                reminder =
                    ReminderEntity(
                        reminderId = "rem-cc-4821",
                        reminderType = ReminderType.BILL.name,
                        status = ReminderStatus.ACTIVE.name,
                        title = "HDFC Credit Card Bill",
                        providerName = "HDFC Bank",
                        amountPaise = 500_000L,
                        eventEpochMillis = dueEpochMillis,
                        sourceMessageId = null,
                        referenceCode = "Card XX4821",
                        recurrenceRule = null,
                        createdAtEpochMillis = todayEpochMillis - 86_400_000L,
                        updatedAtEpochMillis = todayEpochMillis - 86_400_000L,
                    ),
                schedules = emptyList(),
                payments =
                    listOf(
                        ReminderPaymentEntity(
                            paymentId = "pay-1",
                            reminderId = "rem-cc-4821",
                            amountPaise = 200_000L,
                            paidAtEpochMillis = todayEpochMillis,
                            sourceType = ReminderPaymentSource.MANUAL,
                            note = "Part payment",
                            linkedTransactionId = null,
                            cycleEventEpochMillis = dueEpochMillis,
                            createdAtEpochMillis = todayEpochMillis,
                        ),
                    ),
            )

        val matched =
            PassbookCardBillDueMatcher.matchCardBills(
                accounts = listOf(card, bank),
                reminders = listOf(bundle),
            )
        val cardBill = matched["hdfc_4821"]!!
        assertEquals(500_000L, cardBill.originalTotalDuePaise)
        assertEquals(200_000L, cardBill.paidAmountPaise)
        assertEquals(300_000L, cardBill.remainingDuePaise)
        assertEquals(300_000L, cardBill.totalDuePaise)

        // Liquid balance summary deducts only remaining unpaid Rs 3,000 (300_000 paise)
        val liquidSummary =
            computeLiquidBalanceSummary(
                accounts = listOf(card, bank),
                hiddenAccountIds = emptySet(),
                cardBillDueByAccountId = matched,
            )
        assertEquals(1_000_000L, liquidSummary.totalLiquidBalancePaise)
        assertEquals(300_000L, liquidSummary.totalCardDuesPaise)
        assertEquals(700_000L, liquidSummary.netLiquidPositionPaise)

        // Activity calendar projects remaining unpaid balance
        val calendarIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = emptyList(),
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = matched,
                zoneId = zoneId,
                referenceTimeMillis = todayEpochMillis,
            )
        val dueDateBills = calendarIndex.billsByDate[dueDate].orEmpty()
        assertEquals(1, dueDateBills.size)
        assertEquals(300_000L, dueDateBills.single().amountPaise)

        // Forward cashflow calculator projects remaining unpaid balance
        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = listOf(card, bank),
                    hiddenAccountIds = emptySet(),
                    cardBillDueByAccountId = matched,
                    settledActivity = emptyList(),
                    openUpcomingMandates = emptyList(),
                    recurringBills = emptyList(),
                    referenceTimeMillis = todayEpochMillis,
                    zoneId = zoneId,
                ),
            )
        val horizon30 = forecast.billsOnlyByHorizon[PassbookForecastHorizon.DAYS_30]!!
        assertEquals(300_000L, horizon30.totalProjectedBillsPaise)

        // Fully paid bill (remaining == 0) is omitted from calendar and cashflow
        val fullyPaidMap = mapOf("hdfc_4821" to cardBill.copy(paidAmountPaise = 500_000L, totalDuePaise = 0L))
        val emptyCalendar =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = emptyList(),
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = fullyPaidMap,
                zoneId = zoneId,
                referenceTimeMillis = todayEpochMillis,
            )
        assertTrue(emptyCalendar.billsByDate[dueDate].isNullOrEmpty())

        val emptyForecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = listOf(card, bank),
                    hiddenAccountIds = emptySet(),
                    cardBillDueByAccountId = fullyPaidMap,
                    settledActivity = emptyList(),
                    openUpcomingMandates = emptyList(),
                    recurringBills = emptyList(),
                    referenceTimeMillis = todayEpochMillis,
                    zoneId = zoneId,
                ),
            )
        assertEquals(0L, emptyForecast.billsOnlyByHorizon[PassbookForecastHorizon.DAYS_30]!!.totalProjectedBillsPaise)
    }
}
