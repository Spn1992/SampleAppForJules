package com.mysmsapp.privatesms.core.database

import org.junit.Assert.assertEquals
import org.junit.Test

class WaveN1446PastCyclePaymentsTest {
    @Test
    fun `pastCyclePayments filters out current cycle and sorts descending by cycle, paidAt, createdAt, paymentId`() {
        val currentCycle = 1_800_000_000_000L
        val previousCycle = 1_797_408_000_000L
        val olderCycle = 1_794_816_000_000L

        val bundle =
            ReminderWithSchedules(
                reminder = sampleReminder(eventEpochMillis = currentCycle, amountPaise = 200_000L),
                schedules = emptyList(),
                payments =
                    listOf(
                        samplePayment("pay-old-1", olderCycle, 200_000L, olderCycle - 100L, olderCycle - 100L),
                        samplePayment("pay-prev-c", previousCycle, 60_000L, previousCycle - 500L, previousCycle - 300L),
                        samplePayment("pay-curr", currentCycle, 50_000L, currentCycle - 1_000L, currentCycle - 1_000L),
                        samplePayment("pay-prev-z", previousCycle, 60_000L, previousCycle - 500L, previousCycle - 300L),
                        samplePayment("pay-prev-b", previousCycle, 60_000L, previousCycle - 500L, previousCycle - 200L),
                        samplePayment("pay-prev-a", previousCycle, 80_000L, previousCycle - 100L, previousCycle - 100L),
                    ),
            )

        assertEquals(
            listOf("pay-prev-a", "pay-prev-b", "pay-prev-z", "pay-prev-c", "pay-old-1"),
            bundle.pastCyclePayments.map { it.paymentId },
        )
        assertEquals(listOf("pay-curr"), bundle.currentCyclePayments.map { it.paymentId })
        assertEquals(50_000L, bundle.paidAmountPaise)
        assertEquals(150_000L, bundle.remainingAmountPaise)
    }

    @Test
    fun `pastCyclePayments leaves active totals zero when current cycle has no payments`() {
        val currentCycle = 1_800_000_000_000L
        val previousCycle = 1_797_408_000_000L
        val bundle =
            ReminderWithSchedules(
                reminder = sampleReminder(eventEpochMillis = currentCycle, amountPaise = 150_000L),
                schedules = emptyList(),
                payments =
                    listOf(
                        samplePayment(
                            paymentId = "pay-prev-1",
                            cycleEventEpochMillis = previousCycle,
                            amountPaise = 150_000L,
                            paidAtEpochMillis = previousCycle,
                            createdAtEpochMillis = previousCycle,
                        ),
                    ),
            )

        assertEquals(0, bundle.currentCyclePayments.size)
        assertEquals(1, bundle.pastCyclePayments.size)
        assertEquals(0L, bundle.paidAmountPaise)
        assertEquals(150_000L, bundle.remainingAmountPaise)
    }

    private fun sampleReminder(
        eventEpochMillis: Long,
        amountPaise: Long,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = "bill-recurring-db",
            reminderType = "BILL",
            status = "ACTIVE",
            title = "BESCOM Electricity",
            providerName = "BESCOM",
            amountPaise = amountPaise,
            eventEpochMillis = eventEpochMillis,
            recurrenceRule = "FREQ=MONTHLY",
            createdAtEpochMillis = eventEpochMillis - 86_400_000L,
            updatedAtEpochMillis = eventEpochMillis - 86_400_000L,
        )

    private fun samplePayment(
        paymentId: String,
        cycleEventEpochMillis: Long,
        amountPaise: Long,
        paidAtEpochMillis: Long,
        createdAtEpochMillis: Long,
    ): ReminderPaymentEntity =
        ReminderPaymentEntity(
            paymentId = paymentId,
            reminderId = "bill-recurring-db",
            amountPaise = amountPaise,
            paidAtEpochMillis = paidAtEpochMillis,
            sourceType = ReminderPaymentSource.MANUAL,
            cycleEventEpochMillis = cycleEventEpochMillis,
            createdAtEpochMillis = createdAtEpochMillis,
        )
}
