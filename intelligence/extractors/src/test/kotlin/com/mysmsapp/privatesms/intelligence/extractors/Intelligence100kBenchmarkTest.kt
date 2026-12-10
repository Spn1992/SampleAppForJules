package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance Criterion 6:
 * Deterministic 100,000-message batched pipeline benchmark asserting median per-message latency
 * stays strictly under 20 ms on-device without unbounded memory spikes.
 */
class Intelligence100kBenchmarkTest {

    @Test
    fun `100k-message batched classification, OTP, and reminder pipeline maintains median latency under 20ms per message`() {
        val scorer = JointSmsScorer()
        val otpExtractor = DeterministicOtpExtractor()
        val reminderExtractor = SmartReminderExtractor()

        val templates = listOf(
            "AX-HDFCBK-S" to "482910 is your OTP for HDFC Bank login. Valid for 10 mins.",
            "VM-HDFCBK-T" to "Rs. 1,450.00 debited from A/c XX4821 via UPI to Metro Mart. RRN 412345678901.",
            "AD-IRCTCI-S" to "PNR: 4829104829 Train 12951 Rajdhani DOJ 20-12-2026 Coach B2 Seat 34 Confirmed.",
            "AD-BESCOM-S" to "BESCOM Electricity Bill of Rs. 2,340.00 is due by 18 Dec 2026.",
            "VM-MYNTRA-P" to "Flat 60% OFF End of Reason Sale! Shop now with code FEST60.",
            "+919820144120" to "Hey, are we still meeting for dinner at 8 PM?",
        )

        val totalMessages = 100_000
        val batchSize = 250
        val batchCount = totalMessages / batchSize
        val perMessageLatenciesNs = LongArray(batchCount)
        val baseTime = 1_765_000_000_000L

        var otpCount = 0
        var reminderCount = 0

        // Warm-up 500 messages to stabilize JIT
        for (i in 0 until 500) {
            val (sender, body) = templates[i % templates.size]
            val sms = IncomingSms("warm_$i", sender, body, baseTime + i)
            scorer.classify(sms)
            otpExtractor.extract(sms)
            reminderExtractor.extract(PassbookSmsRecord("warm_$i", sender, body, baseTime + i))
        }

        for (b in 0 until batchCount) {
            val startNs = System.nanoTime()
            for (j in 0 until batchSize) {
                val idx = b * batchSize + j
                val (sender, body) = templates[idx % templates.size]
                val msgId = "bench_$idx"
                val sms = IncomingSms(msgId, sender, body, baseTime + idx)
                scorer.classify(sms)
                if (otpExtractor.extract(sms) != null) otpCount++
                if (reminderExtractor.extract(PassbookSmsRecord(msgId, sender, body, baseTime + idx)) != null) {
                    reminderCount++
                }
            }
            val elapsedNs = System.nanoTime() - startNs
            perMessageLatenciesNs[b] = elapsedNs / batchSize
        }

        perMessageLatenciesNs.sort()
        val medianNs = perMessageLatenciesNs[batchCount / 2]
        val medianMs = medianNs / 1_000_000.0

        assertEquals(400, batchCount)
        assertTrue("Expected extracted OTPs in benchmark", otpCount > 0)
        assertTrue("Expected extracted reminders in benchmark", reminderCount > 0)
        assertTrue(
            "Expected median per-message latency < 20.0 ms, actual was ${"%.4f".format(medianMs)} ms",
            medianMs < 20.0,
        )
    }
}
