package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.ReminderConfirmationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartReminderExtractorTest {

    private val extractor = SmartReminderExtractor()
    private val now = 1_765_000_000_000L

    @Test
    fun `extracts utility bill with high confidence AUTO_CREATED`() {
        val sms = PassbookSmsRecord(
            smsId = "bill-1",
            senderAddress = "AD-BESCOM-S",
            body = "BESCOM Electricity Bill of Rs. 2,340.00 for Consumer No 8899123 is due by 18 Dec 2026.",
            timestampEpochMillis = now,
        )
        val reminder = extractor.extract(sms)
        assertNotNull(reminder)
        assertEquals(ReminderCategory.BILL, reminder!!.category)
        assertEquals(234_000L, reminder.amountPaise)
        assertEquals(ReminderConfirmationStatus.AUTO_CREATED, reminder.confirmationStatus)
        assertTrue(reminder.confidence >= 0.80f)
    }

    @Test
    fun `extracts Indian Railways train PNR reminder`() {
        val sms = PassbookSmsRecord(
            smsId = "train-1",
            senderAddress = "AD-IRCTCI-S",
            body = "PNR: 4829104829 Train 12951 Mumbai Rajdhani DOJ 20-12-2026 Coach B2 Seat 34 Confirmed.",
            timestampEpochMillis = now,
        )
        val reminder = extractor.extract(sms)
        assertNotNull(reminder)
        assertEquals(ReminderCategory.TRAIN, reminder!!.category)
        assertEquals("PNR 4829104829", reminder.referenceCode)
        assertEquals(ReminderConfirmationStatus.AUTO_CREATED, reminder.confirmationStatus)
    }

    @Test
    fun `extracts flight reminder`() {
        val sms = PassbookSmsRecord(
            smsId = "flight-1",
            senderAddress = "AD-INDIGO-S",
            body = "IndiGo Flight 6E-204 BLR to DEL on 22 Dec 2026. PNR AB12CD. Web check-in open.",
            timestampEpochMillis = now,
        )
        val reminder = extractor.extract(sms)
        assertNotNull(reminder)
        assertEquals(ReminderCategory.FLIGHT, reminder!!.category)
        assertTrue(reminder.title.contains("6E-204"))
        assertEquals(ReminderConfirmationStatus.AUTO_CREATED, reminder.confirmationStatus)
    }

    @Test
    fun `extracts package delivery reminder`() {
        val sms = PassbookSmsRecord(
            smsId = "deliv-1",
            senderAddress = "AX-AMAZON-S",
            body = "Your Amazon package AWB 1234567890 is out for delivery today. Share code at doorstep.",
            timestampEpochMillis = now,
        )
        val reminder = extractor.extract(sms)
        assertNotNull(reminder)
        assertEquals(ReminderCategory.DELIVERY, reminder!!.category)
        assertEquals(ReminderConfirmationStatus.AUTO_CREATED, reminder.confirmationStatus)
    }

    @Test
    fun `extracts doctor appointment reminder and flags uncertain mentions as NEEDS_CONFIRMATION`() {
        val confirmedAppt = PassbookSmsRecord(
            smsId = "appt-1",
            senderAddress = "AD-APOLLO-S",
            body = "Your appointment with Dr. Mehta at Apollo Clinic is confirmed for 19 Dec 2026 at 10:30 AM.",
            timestampEpochMillis = now,
        )
        val extracted = extractor.extract(confirmedAppt)
        assertNotNull(extracted)
        assertEquals(ReminderCategory.APPOINTMENT, extracted!!.category)
        assertEquals(ReminderConfirmationStatus.AUTO_CREATED, extracted.confirmationStatus)

        val vagueBill = PassbookSmsRecord(
            smsId = "bill-vague",
            senderAddress = "AD-LOCALB-S",
            body = "Reminder: monthly broadband bill payment due soon.",
            timestampEpochMillis = now,
        )
        val uncertain = extractor.extract(vagueBill)
        assertNotNull(uncertain)
        assertEquals(ReminderConfirmationStatus.NEEDS_CONFIRMATION, uncertain!!.confirmationStatus)
    }

    @Test
    fun `ignores promotional -P spam messages`() {
        val promo = PassbookSmsRecord(
            smsId = "promo-1",
            senderAddress = "AD-OFFERS-P",
            body = "Book your flight BLR to DEL and get Rs 1000 off! Limited time offer.",
            timestampEpochMillis = now,
        )
        assertNull(extractor.extract(promo))
    }
}
