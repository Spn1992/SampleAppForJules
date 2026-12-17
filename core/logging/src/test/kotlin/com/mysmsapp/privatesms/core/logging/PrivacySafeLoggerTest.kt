package com.mysmsapp.privatesms.core.logging

import android.util.Log
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PrivacySafeLoggerTest {
    private fun sampleDecision(
        ruleId: String,
        templateHash: String = "a3f5c8d90123456789abcdef0123456789abcdef0123456789abcdef01234567",
    ): ClassificationDecision =
        ClassificationDecision(
            messageId = "msg-$ruleId",
            category = SmsCategory.TRANSACTIONS,
            labels = setOf(MessageLabel.OTP),
            transactionScore = 0.92,
            promotionScore = 0.05,
            confidence = 0.94,
            traiHeader =
                TraiHeaderInfo(
                    rawSender = "AX-HDFCBK-S",
                    normalizedSender = "AX-HDFCBK-S",
                    operatorCirclePrefix = "AX",
                    principalEntityCode = "HDFCBK",
                    suffix = TraiSuffix.S,
                    senderKind = SenderKind.DLT_HEADER,
                ),
            verifiedAnchor = VerifiedAnchorType.OTP,
            anchorLocked = true,
            normalizedTemplateHash = templateHash,
            winningRuleId = ruleId,
            rulePackVersion = "1.0.0",
            whyIsThisHere =
                WhyIsThisHereInfo(
                    traiSuffix = TraiSuffix.S,
                    traiSignalSummary = "TRAI -S (Service) prior (+0.15)",
                    traiPriorWeight = 0.15,
                    winningRuleId = ruleId,
                    winningSignalSummary = "Verified OTP anchor (+0.95, locked)",
                    compactCardSummary = "Matched TRAI -S header + locked by OTP anchor",
                    passbookNote = "Not added to Passbook (OTP notice)",
                ),
        )

    @Test
    fun `diagnostic log records only rule IDs scores and hex template hashes without sensitive text`() {
        val logger = PrivacySafeLogger()
        val sensitiveOtp = "849201"
        val sensitiveAmount = "18,450.00"
        val sensitiveAccount = "XX4821"
        val validSha256 = "a3f5c8d90123456789abcdef0123456789abcdef0123456789abcdef01234567"

        val decision =
            ClassificationDecision(
                messageId = "msg-101",
                category = SmsCategory.TRANSACTIONS,
                labels = setOf(MessageLabel.OTP),
                transactionScore = 0.92,
                promotionScore = 0.05,
                confidence = 0.94,
                traiHeader =
                    TraiHeaderInfo(
                        rawSender = "AX-HDFCBK-S",
                        normalizedSender = "AX-HDFCBK-S",
                        operatorCirclePrefix = "AX",
                        principalEntityCode = "HDFCBK",
                        suffix = TraiSuffix.S,
                        senderKind = SenderKind.DLT_HEADER,
                    ),
                verifiedAnchor = VerifiedAnchorType.OTP,
                anchorLocked = true,
                normalizedTemplateHash = validSha256,
                winningRuleId = "anchor.otp.verification_code",
                rulePackVersion = "1.0.0",
                whyIsThisHere =
                    WhyIsThisHereInfo(
                        traiSuffix = TraiSuffix.S,
                        traiSignalSummary = "TRAI -S (Service) prior (+0.15)",
                        traiPriorWeight = 0.15,
                        winningRuleId = "anchor.otp.verification_code",
                        winningSignalSummary = "Verified OTP anchor (+0.95, locked)",
                        compactCardSummary = "Matched TRAI -S header + locked by OTP anchor",
                        passbookNote = "Not added to Passbook (OTP notice)",
                    ),
            )

        logger.recordClassification(decision, latencyMicros = 320L)
        val lines = logger.formattedLines()
        assertEquals(1, lines.size)
        val line = lines.single()

        assertTrue(line.contains("rule=anchor.otp.verification_code"))
        assertTrue(line.contains("tplHash=$validSha256"))
        assertFalse(line.contains(sensitiveOtp))
        assertFalse(line.contains(sensitiveAmount))
        assertFalse(line.contains(sensitiveAccount))
        assertFalse(line.contains("HDFCBK"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non-hex raw SMS text passed as template hash`() {
        ClassificationAuditLogEntry.sanitizeHexHash("Your OTP is 482910 for Rs 5000")
    }

    @Test
    fun `typed AppLogger formats allowlisted LogEvent and primitive or enum attributes and truncates tag to 23 chars`() {
        val logger = PrivacySafeLogger()
        mockkStatic(Log::class)
        try {
            val tagSlot = slot<String>()
            val msgSlot = slot<String>()
            every { Log.i(capture(tagSlot), capture(msgSlot)) } returns 0

            logger.info(
                tag = "PrivacySafeBackupWorkerExtraLongTag",
                event = LogEvent.BACKUP_COMPLETED,
                attributes =
                    linkedMapOf(
                        "archiveCount" to LogAttributeValue.of(3),
                        "verified" to LogAttributeValue.of(true),
                        "category" to LogAttributeValue.of(SmsCategory.TRANSACTIONS),
                        "ratio" to LogAttributeValue.of(0.875),
                    ),
            )

            assertEquals(23, tagSlot.captured.length)
            assertEquals("PrivacySafeBackupWorker", tagSlot.captured)
            assertEquals(
                "event=backup_completed archiveCount=3 verified=true category=TRANSACTIONS ratio=0.875",
                msgSlot.captured,
            )
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `error logs only throwable simpleName without leaking throwable message or stack trace`() {
        val logger = PrivacySafeLogger()
        val sensitiveThrowable =
            GeneralSecurityException(
                "Decrypt failed for 9876543210@ibl OTP 482910 key 0123-4567-89AB-CDEF-GHJK-MNPQ-RSTV-WXYZ-0123-4567-89AB-CDEF-G000 body=Secret SMS",
            )

        mockkStatic(Log::class)
        try {
            val tagSlot = slot<String>()
            val msgSlot = slot<String>()
            every { Log.e(capture(tagSlot), capture(msgSlot)) } returns 0
            every { Log.e(any(), any(), any()) } returns 0

            logger.error(
                tag = "BackupRestore",
                event = LogEvent.RESTORE_FAILED,
                throwable = sensitiveThrowable,
                attributes =
                    linkedMapOf(
                        "slotIndex" to LogAttributeValue.of(2L),
                        "otpAttempt" to LogAttributeValue.of(482910),
                    ),
            )

            verify(exactly = 0) { Log.e(any(), any(), any()) }
            assertEquals("BackupRestore", tagSlot.captured)
            val logged = msgSlot.captured
            assertTrue(logged.contains("event=restore_failed"))
            assertTrue(logged.contains("slotIndex=2"))
            assertTrue(logged.contains("otpAttempt=[REDACTED]"))
            assertTrue(logged.contains("exception=GeneralSecurityException"))
            assertFalse(logged.contains("9876543210"))
            assertFalse(logged.contains("@ibl"))
            assertFalse(logged.contains("482910"))
            assertFalse(logged.contains("0123-4567"))
            assertFalse(logged.contains("Secret SMS"))
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `classification ring buffer evicts oldest entries FIFO at capacity and scrubs formatted lines`() {
        val logger = PrivacySafeLogger(maxClassificationEntries = 3, maxStructuredEntries = 3)
        repeat(5) { idx ->
            logger.recordClassification(
                decision = sampleDecision(ruleId = "rule.item.$idx"),
                latencyMicros = idx.toLong(),
            )
        }

        val entries = logger.entries()
        assertEquals(3, entries.size)
        assertEquals(listOf("rule.item.2", "rule.item.3", "rule.item.4"), entries.map { it.winningRuleId })

        val lines = logger.formattedLines()
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("rule=rule.item.2"))
        assertTrue(lines[2].contains("rule=rule.item.4"))
        assertTrue(lines.none { it.contains("HDFCBK") })

        logger.clear()
        assertTrue(logger.entries().isEmpty())
    }

    @Test
    fun `structured ring buffer evicts oldest entries FIFO at capacity and redacts sensitive fields`() {
        val logger = PrivacySafeLogger(maxClassificationEntries = 2, maxStructuredEntries = 3)
        repeat(5) { idx ->
            logger.info(
                event = "sync_event_$idx from +919876543210 OTP 482910",
                attributes = mapOf("smsBody" to "Rs. 5000 debited", "insertedCount" to "$idx"),
            )
        }

        val recorded = logger.recordedEntries()
        assertEquals(3, recorded.size)
        assertTrue(recorded[0].event.startsWith("sync_event_2"))
        assertTrue(recorded[1].event.startsWith("sync_event_3"))
        assertTrue(recorded[2].event.startsWith("sync_event_4"))
        for (entry in recorded) {
            assertFalse(entry.event.contains("9876543210"))
            assertFalse(entry.event.contains("482910"))
            assertEquals("[REDACTED]", entry.attributes["smsBody"])
        }
    }

    @Test
    fun `concurrent classification and structured writes with snapshot reads stay thread-safe and bounded`() {
        val capacity = 50
        val logger = PrivacySafeLogger(maxClassificationEntries = capacity, maxStructuredEntries = capacity)
        val threads = 6
        val perThreadWrites = 200
        val startLatch = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(threads)
        try {
            val tasks =
                (0 until threads).map { worker ->
                    Callable {
                        startLatch.await(5, TimeUnit.SECONDS)
                        repeat(perThreadWrites) { step ->
                            logger.recordClassification(
                                decision = sampleDecision(ruleId = "w$worker.s$step"),
                                latencyMicros = step.toLong(),
                            )
                            logger.warn(
                                event = "worker_$worker step_$step otp 739104",
                                attributes = mapOf("statusCode" to "$step", "sender" to "AX-HDFCBK-S"),
                            )
                            if (step % 25 == 0) {
                                val lines = logger.formattedLines()
                                assertTrue(lines.size <= capacity)
                                assertTrue(logger.recordedEntries().size <= capacity)
                            }
                        }
                        true
                    }
                }
            startLatch.countDown()
            val results = executor.invokeAll(tasks).map { it.get(15, TimeUnit.SECONDS) }
            assertTrue(results.all { it })
            assertEquals(capacity, logger.entries().size)
            assertEquals(capacity, logger.formattedLines().size)
            assertEquals(capacity, logger.recordedEntries().size)
            assertTrue(logger.recordedEntries().all { it.attributes["sender"] == "[REDACTED]" })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `recordClassificationBatch records FIFO tail and maps empty templateHash to omitted sentinel`() {
        val logger = PrivacySafeLogger(maxClassificationEntries = 3)
        val smallBatch = listOf(sampleDecision("rule.a", templateHash = ""), sampleDecision("rule.b", templateHash = ""))
        logger.recordClassificationBatch(smallBatch, latencyMicrosPerItem = 45L)
        assertEquals(listOf("rule.a", "rule.b"), logger.entries().map { it.winningRuleId })
        assertTrue(logger.entries().all { it.normalizedTemplateHash == ClassificationAuditLogEntry.OMITTED_TEMPLATE_HASH })
        assertTrue(logger.formattedLines().all { it.contains("tplHash=omitted") && it.contains("txScore=0.92 promoScore=0.05") })

        val largeBatch = (1..5).map { idx -> sampleDecision("rule.batch.$idx", templateHash = "") }
        logger.recordClassificationBatch(largeBatch, latencyMicrosPerItem = 12L)
        assertEquals(listOf("rule.batch.3", "rule.batch.4", "rule.batch.5"), logger.entries().map { it.winningRuleId })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `sanitizeHexHash rejects omitted sentinel directly so raw text cannot bypass validation`() {
        ClassificationAuditLogEntry.sanitizeHexHash(ClassificationAuditLogEntry.OMITTED_TEMPLATE_HASH)
    }

    @Test
    fun `fast ASCII sanitizeId and score formatting match expected outputs`() {
        assertEquals("anchor.otp:v1_0-a", ClassificationAuditLogEntry.sanitizeId("anchor.otp:v1_0-a"))
        assertEquals("bad_id_here", ClassificationAuditLogEntry.sanitizeId("bad id/here"))
        assertEquals(64, ClassificationAuditLogEntry.sanitizeId("a".repeat(80)).length)
        assertEquals("0.00", ClassificationAuditLogEntry.formatScoreTwoDecimals(0.0))
        assertEquals("0.05", ClassificationAuditLogEntry.formatScoreTwoDecimals(0.05))
        assertEquals("0.92", ClassificationAuditLogEntry.formatScoreTwoDecimals(0.92))
        assertEquals("1.00", ClassificationAuditLogEntry.formatScoreTwoDecimals(1.0))
    }
}
