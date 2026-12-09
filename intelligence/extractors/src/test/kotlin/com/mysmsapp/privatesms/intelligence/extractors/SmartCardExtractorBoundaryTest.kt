package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.GeneralSmartReminderCategory
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligencePluginKind
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SmartCardExtractorBoundaryTest {
    private val scorer = JointSmsScorer()
    private val otpPlugin = OtpRulePackExtractorPlugin(OtpRulePackExtractorPlugin.loadConfig())
    private val reminderPlugin = SmartReminderRulePackExtractorPlugin(SmartReminderRulePackExtractorPlugin.loadConfig())
    private val passbookPlugin = PassbookExtractorPlugin()

    @Test
    fun `otp plugin extracts numeric and alphanumeric OTPs with zero false positives on amounts dates phones accounts and PNRs`() {
        assertEquals(IntelligencePluginKind.OTP_EXTRACTOR, otpPlugin.kind)
        assertEquals("2.4.0", otpPlugin.rulePackVersion)

        val validOtps = listOf(
            Triple("AX-HDFCBK-S", "482910 is your HDFC Bank OTP for UPI txn. Do not share with anyone.", "482910"),
            Triple("AD-AIRTEL-S", "Your OTP is 849201 for Airtel account login. Valid for 10 mins.", "849201"),
            Triple("VM-AMAZON-T", "Use code A7K92M to verify your Amazon login. Do not share.", "A7K92M"),
        )
        for ((index, sample) in validOtps.withIndex()) {
            val sms = IncomingSms("otp-$index", sample.first, sample.second, 1_765_000_000_000L)
            val result = otpPlugin.extract(sms, scorer.classify(sms))
            assertNotNull(result.otpCard, "Expected OTP for ${sample.second}")
            assertEquals(sample.third, result.otpCard?.code)
            assertEquals("2.4.0", result.otpCard?.rulePackVersion)
        }

        val falsePositiveCases = listOf(
            // Amount
            IncomingSms("fp-amt", "AX-HDFCBK-S", "Debited INR 1450.00 via UPI to Swiggy on A/c XX4821.", 1_765_000_000_000L),
            // Date
            IncomingSms("fp-date", "VM-BESCOM-S", "Your electricity bill is due on 15/12/2026 for consumer 982314.", 1_765_000_000_000L),
            // Phone number
            IncomingSms("fp-phone", "Priya", "Call me on +91 98201 44120 after 6 PM today.", 1_765_000_000_000L),
            // Account digits
            IncomingSms("fp-acct", "VM-SBIINB-T", "Your SBI A/c XX7890 balance is Rs. 24500.50 as on 09-Dec-2026.", 1_765_000_000_000L),
            // PNR
            IncomingSms("fp-pnr", "JD-IRCTCE-T", "PNR 4521893012 confirmed: 12952 Rajdhani Exp Coach B2 Seat 14.", 1_765_000_000_000L),
            // Promo code
            IncomingSms("fp-promo", "AD-MYNTRA-P", "Use promo code 5000 off on orders above Rs 2999. T&C apply.", 1_765_000_000_000L),
        )
        for (sms in falsePositiveCases) {
            val result = otpPlugin.extract(sms, scorer.classify(sms))
            assertNull(result.otpCard, "Unexpected false-positive OTP for ${sms.messageId}: ${result.otpCard?.code}")
        }
    }

    @Test
    fun `smart reminder plugin extracts bills trains flights deliveries and appointments deterministically`() {
        assertEquals(IntelligencePluginKind.REMINDER_EXTRACTOR, reminderPlugin.kind)
        assertEquals("2.4.0", reminderPlugin.rulePackVersion)

        val cases = listOf(
            Triple(
                IncomingSms("rem-train", "JD-IRCTCE-T", "PNR 4521893012 confirmed: 12952 Rajdhani Exp on 14-Dec-2026 Coach B2 Seat 14", 1_765_000_000_000L),
                GeneralSmartReminderCategory.TRAIN_PNR,
                "4521893012",
            ),
            Triple(
                IncomingSms("rem-flight", "AX-INDIGO-T", "IndiGo Flight 6E-204 DEL-BLR confirmed. PNR K8M9P2 departs 16-Dec-2026 06:30 AM.", 1_765_000_000_000L),
                GeneralSmartReminderCategory.FLIGHT,
                "K8M9P2",
            ),
            Triple(
                IncomingSms("rem-bill", "VM-BESCOM-S", "Your BESCOM electricity bill of Rs. 2,340.00 is due on 18-Dec-2026 for consumer ID 884512.", 1_765_000_000_000L),
                GeneralSmartReminderCategory.BILL,
                "884512",
            ),
            Triple(
                IncomingSms("rem-del", "JD-AMAZON-T", "Your Amazon package Order ID AMZ998877 is out for delivery today.", 1_765_000_000_000L),
                GeneralSmartReminderCategory.DELIVERY,
                "AMZ998877",
            ),
            Triple(
                IncomingSms("rem-appt", "VM-APOLLO-S", "Your appointment with Dr. Mehta at Apollo Clinic is confirmed for 12-Dec-2026 at 10:30 AM. Ref AP4412.", 1_765_000_000_000L),
                GeneralSmartReminderCategory.APPOINTMENT,
                "AP4412",
            ),
        )

        // Warm up JVM/regex before measuring steady-state latency
        reminderPlugin.extract(cases.first().first, scorer.classify(cases.first().first))
        val startNs = System.nanoTime()
        for ((sms, expectedCategory, expectedRef) in cases) {
            val out = reminderPlugin.extract(sms, scorer.classify(sms))
            assertEquals(1, out.reminders.size, "Expected 1 reminder for ${sms.messageId}")
            val reminder = out.reminders.first()
            assertEquals(expectedCategory, reminder.category)
            assertEquals(expectedRef, reminder.pnrOrRef)
            assertEquals("2.4.0", reminder.rulePackVersion)
        }
        val avgMs = ((System.nanoTime() - startNs) / 1_000_000.0) / cases.size
        assertTrue(avgMs < 20.0, "Average reminder extraction took ${avgMs}ms (> 20ms)")

        // Promo message must NOT create a reminder
        val promo = IncomingSms("rem-promo", "AD-HDFCBK-P", "Pre-approved loan offer! Apply now for flat 20% off processing fee. T&C apply.", 1_765_000_000_000L)
        assertTrue(reminderPlugin.extract(promo, scorer.classify(promo)).reminders.isEmpty())
    }

    @Test
    fun `passbook plugin exposes versioned metadata and extracts settled debits`() {
        assertEquals(IntelligencePluginKind.PASSBOOK_EXTRACTOR, passbookPlugin.kind)
        val sms = IncomingSms(
            messageId = "pb-1",
            sender = "AX-HDFCBK-S",
            body = "Debited INR 1,450.00 from A/c XX4821 via UPI to Swiggy. Avl Bal INR 48,910.00",
            timestampEpochMs = 1_765_000_000_000L,
        )
        val out = passbookPlugin.extract(sms, scorer.classify(sms))
        assertNotNull(out.passbookEntry)
        assertEquals("4821", out.passbookEntry?.accountOrCardLast4)
    }
}
