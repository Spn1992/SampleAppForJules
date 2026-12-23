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
                event = LogEvent.OUTBOUND_MMS_COMPLETED,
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
                "event=outbound_mms_completed archiveCount=3 verified=true category=TRANSACTIONS ratio=0.875",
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
                event = LogEvent.OUTBOUND_SMS_FAILED,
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
            assertTrue(logged.contains("event=outbound_sms_failed"))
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
    fun `runtime log ring buffer evicts FIFO redacts sensitive content across all overloads and exports snapshots`() {
        var nowMs = 1_764_000_000_000L
        val logger =
            PrivacySafeLogger(
                maxClassificationEntries = 3,
                maxStructuredEntries = 3,
                maxRuntimeLogEntries = 4,
                clockMillis = { nowMs++ },
            )

        logger.info("Tag1", LogEvent.INBOUND_SMS_PERSISTED, mapOf("statusCode" to LogAttributeValue.of(200)))
        logger.warn("Tag2", "Failed SMS from +919876543210 OTP 482910 body=Secret message")
        logger.error(
            tag = "Tag3",
            event = LogEvent.OUTBOUND_SMS_FAILED,
            throwable = GeneralSecurityException("Secret key 0123-4567-89AB-CDEF-GHJK-MNPQ-RSTV-WXYZ"),
            attributes = mapOf("otpCode" to LogAttributeValue.of(123456)),
        )
        logger.info(
            event = "sync_done for AX-HDFCBK-S Rs. 5000",
            attributes = mapOf("smsBody" to "Rs 5000 debited", "insertedCount" to "2"),
        )
        logger.error("Tag5", "Final event for 9876543210@ibl", throwableClass = "IOException")

        val entries = logger.runtimeLogEntries()
        assertEquals(4, entries.size)
        // First entry (Tag1) evicted FIFO
        assertEquals(listOf("Tag2", "Tag3", "MySMSApp", "Tag5"), entries.map { it.tag })

        val snapshotLines = logger.exportRedactedLogLines()
        assertEquals(4, snapshotLines.size)
        val snapshotText = logger.exportRedactedLogSnapshot()
        assertEquals(snapshotLines.joinToString("\n"), snapshotText)

        // Verify sensitive data never appears in exported snapshot
        assertFalse(snapshotText.contains("9876543210"))
        assertFalse(snapshotText.contains("482910"))
        assertFalse(snapshotText.contains("Secret message"))
        assertFalse(snapshotText.contains("0123-4567"))
        assertFalse(snapshotText.contains("123456"))
        assertFalse(snapshotText.contains("HDFCBK"))
        assertFalse(snapshotText.contains("5000"))
        assertFalse(snapshotText.contains("@ibl"))
        assertTrue(snapshotText.contains("event=outbound_sms_failed"))
        assertTrue(snapshotText.contains("exception=GeneralSecurityException"))
        assertTrue(snapshotText.contains("(exception=IOException)"))

        // Verify maxLines slicing returns most recent entries in chronological order
        val lastTwo = logger.exportRedactedLogLines(maxLines = 2)
        assertEquals(2, lastTwo.size)
        assertTrue(lastTwo[0].contains("MySMSApp"))
        assertTrue(lastTwo[1].contains("Tag5"))
        assertTrue(logger.exportRedactedLogLines(maxLines = 0).isEmpty())

        logger.clear()
        assertTrue(logger.runtimeLogEntries().isEmpty())
        assertEquals("", logger.exportRedactedLogSnapshot())
    }

    @Test
    fun `concurrent runtime log writes and snapshot exports stay thread-safe and bounded`() {
        val capacity = 40
        val logger = PrivacySafeLogger(maxRuntimeLogEntries = capacity)
        val threads = 6
        val perThreadWrites = 150
        val startLatch = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(threads)
        try {
            val tasks =
                (0 until threads).map { worker ->
                    Callable {
                        startLatch.await(5, TimeUnit.SECONDS)
                        repeat(perThreadWrites) { step ->
                            logger.info(
                                tag = "Worker$worker",
                                event = "step=$step phone=+919876543210 otp=849201",
                            )
                            if (step % 20 == 0) {
                                val exported = logger.exportRedactedLogLines()
                                assertTrue(exported.size <= capacity)
                                assertTrue(exported.none { it.contains("9876543210") || it.contains("849201") })
                            }
                        }
                        true
                    }
                }
            startLatch.countDown()
            val results = executor.invokeAll(tasks).map { it.get(15, TimeUnit.SECONDS) }
            assertTrue(results.all { it })
            assertEquals(capacity, logger.runtimeLogEntries().size)
            val snapshot = logger.exportRedactedLogSnapshot()
            assertFalse(snapshot.contains("9876543210"))
            assertFalse(snapshot.contains("849201"))
        } finally {
            executor.shutdownNow()
        }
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

    @Test
    fun `runtime log formatLine preserves 13-digit epoch timestamps`() {
        val timestamp = 1_765_000_123_456L
        val logger = PrivacySafeLogger(clockMillis = { timestamp })

        logger.info("SyncWorker", "event=inbox_sort_completed")
        val lines = logger.exportRedactedLogLines()
        assertEquals(1, lines.size)
        assertTrue(
            "Expected 13-digit epoch timestamp to be preserved, got: ${lines.single()}",
            lines.single().startsWith("$timestamp [INFO] SyncWorker: "),
        )
        assertFalse(lines.single().contains("[REDACTED_NUMBER]"))
    }

    @Test
    fun `tags named Message or Body do not trigger key-value redaction that wipes the log message`() {
        val timestamp = 1_765_000_987_654L
        val logger = PrivacySafeLogger(clockMillis = { timestamp })

        logger.info("Message", "event=inbound_sms_persisted count=1")
        logger.warn("Body", "event=mms_wap_push_rejected reason=invalid_pdu")

        val lines = logger.exportRedactedLogLines()
        assertEquals(2, lines.size)
        assertEquals(
            "$timestamp [INFO] Message: event=inbound_sms_persisted count=1",
            lines[0],
        )
        assertEquals(
            "$timestamp [WARN] Body: event=mms_wap_push_rejected reason=invalid_pdu",
            lines[1],
        )

        val directEntry =
            RuntimeLogEntry(
                timestampEpochMs = timestamp,
                level = SafeLogEntry.LogLevel.INFO,
                tag = "Message",
                message = "event=app_bootstrap",
            )
        assertEquals("$timestamp [INFO] Message: event=app_bootstrap", directEntry.formatLine())
    }

    @Test
    fun `multiline sensitive values are normalized before redaction without leaking trailing lines or injecting log lines`() {
        val timestamp = 1_765_000_555_000L
        val logger = PrivacySafeLogger(clockMillis = { timestamp })

        logger.warn(
            tag = "Sync\nInjectedTag",
            event = "body=First secret line\r\nSecond secret line\nThird secret line",
        )

        val lines = logger.exportRedactedLogLines()
        assertEquals(1, lines.size)
        val formatted = lines.single()
        assertFalse("Formatted line must not contain LF: $formatted", formatted.contains('\n'))
        assertFalse("Formatted line must not contain CR: $formatted", formatted.contains('\r'))
        assertFalse("First secret line leaked: $formatted", formatted.contains("First secret line"))
        assertFalse("Second secret line leaked: $formatted", formatted.contains("Second secret line"))
        assertFalse("Third secret line leaked: $formatted", formatted.contains("Third secret line"))
        assertTrue(formatted.startsWith("$timestamp [WARN] Sync InjectedTag: "))
        assertTrue(formatted.contains("body=[REDACTED_TEXT]"))

        val directMultilineEntry =
            RuntimeLogEntry(
                timestampEpochMs = timestamp,
                level = SafeLogEntry.LogLevel.ERROR,
                tag = "Body\r\nFake",
                message = "message=Top secret\nTrailing secret line\rFinal secret",
            )
        val directFormatted = directMultilineEntry.formatLine()
        assertFalse(directFormatted.contains('\n'))
        assertFalse(directFormatted.contains('\r'))
        assertFalse(directFormatted.contains("Top secret"))
        assertFalse(directFormatted.contains("Trailing secret line"))
        assertFalse(directFormatted.contains("Final secret"))
        assertTrue(directFormatted.startsWith("$timestamp [ERROR] Body Fake: "))
        assertTrue(directFormatted.contains("message=[REDACTED_TEXT]"))
    }
}
