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
import java.io.IOException
import java.security.GeneralSecurityException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivacySafeLoggerTest {

    @Test
    fun `redacts prohibited keys including phone numbers, bodies, attachment names, and URIs`() {
        val logger = PrivacySafeLogger(emitToLogcat = true)

        logger.i(
            tag = "MmsTest",
            event = "mms_dispatch",
            attributes = mapOf(
                "subId" to 2,
                "senderAddress" to "+919876543210",
                "recipientPhone" to "+1 (415) 555-0199",
                "bodyText" to "Your OTP is 849201 for bank login",
                "attachmentName" to "aadhaar_scan_2026.jpg",
                "contentUri" to "content://com.mysmsapp.privatesms.mmsprovider/mms_pdu_staging/send_123.pdu",
                "locationUrl" to "http://100.1.201.171:8002/mms/msg99",
                "sizeBytes" to 145_200
            )
        )

        val entries = logger.entriesSnapshot()
        assertEquals(1, entries.size)
        val entry = entries.single()

        assertEquals("2", entry.attributes["subId"])
        assertEquals("145200", entry.attributes["sizeBytes"])
        assertEquals(PrivacySafeLogger.REDACTED_TOKEN, entry.attributes["senderAddress"])
        assertEquals(PrivacySafeLogger.REDACTED_TOKEN, entry.attributes["recipientPhone"])
        assertEquals(PrivacySafeLogger.REDACTED_TOKEN, entry.attributes["bodyText"])
        assertEquals(PrivacySafeLogger.REDACTED_TOKEN, entry.attributes["attachmentName"])
        assertEquals(PrivacySafeLogger.REDACTED_TOKEN, entry.attributes["contentUri"])
        assertEquals(PrivacySafeLogger.REDACTED_TOKEN, entry.attributes["locationUrl"])

        val formatted = entry.formattedMessage()
        assertFalse(formatted.contains("9876543210"))
        assertFalse(formatted.contains("555-0199"))
        assertFalse(formatted.contains("849201"))
        assertFalse(formatted.contains("aadhaar_scan_2026.jpg"))
        assertFalse(formatted.contains("send_123.pdu"))
        assertFalse(formatted.contains("100.1.201.171"))
    }

    @Test
    fun `scrubs accidental phone numbers, file names, and schemes embedded in non-prohibited keys or throwables`() {
        val logger = PrivacySafeLogger(emitToLogcat = false)
        val sensitiveException = IOException("Failed reading content://mms/part/99 for +91 98201 12345 photo_id.png")

        logger.e(
            tag = "MmsTest",
            event = "failed processing file://sdcard/DCIM/family_photo.jpeg for +919820112345",
            attributes = mapOf(
                "detail" to "Peer +91-98201-12345 sent contact_card.vcf via mms://mmsc.local/abc",
                "resultCode" to 8,
                "httpStatus" to 404
            ),
            throwable = sensitiveException
        )

        val entry = logger.entriesSnapshot().single()
        val formatted = entry.formattedMessage()

        assertTrue(formatted.contains("errorType=IOException"))
        assertFalse(formatted.contains("98201"))
        assertFalse(formatted.contains("family_photo.jpeg"))
        assertFalse(formatted.contains("photo_id.png"))
        assertFalse(formatted.contains("contact_card.vcf"))
        assertFalse(formatted.contains("content://mms/part/99"))
        assertEquals("8", entry.attributes["resultCode"])
        assertEquals("404", entry.attributes["httpStatus"])
    }

    @Test
    fun `diagnostic log records only rule IDs scores and hex template hashes without sensitive text`() {
        val logger = PrivacySafeLogger()
        val sensitiveOtp = "849201"
        val sensitiveAmount = "18,450.00"
        val sensitiveAccount = "XX4821"
        val validSha256 = "a3f5c8d90123456789abcdef0123456789abcdef0123456789abcdef01234567"

        val decision = ClassificationDecision(
            messageId = "msg-101",
            category = SmsCategory.TRANSACTIONS,
            labels = setOf(MessageLabel.OTP),
            transactionScore = 0.92,
            promotionScore = 0.05,
            confidence = 0.94,
            traiHeader = TraiHeaderInfo(
                rawSender = "AX-HDFCBK-S",
                normalizedSender = "AX-HDFCBK-S",
                operatorCirclePrefix = "AX",
                principalEntityCode = "HDFCBK",
                suffix = TraiSuffix.S,
                senderKind = SenderKind.DLT_HEADER
            ),
            verifiedAnchor = VerifiedAnchorType.OTP,
            anchorLocked = true,
            normalizedTemplateHash = validSha256,
            winningRuleId = "anchor.otp.verification_code",
            rulePackVersion = "1.0.0",
            whyIsThisHere = WhyIsThisHereInfo(
                traiSuffix = TraiSuffix.S,
                traiSignalSummary = "TRAI -S (Service) prior (+0.15)",
                traiPriorWeight = 0.15,
                winningRuleId = "anchor.otp.verification_code",
                winningSignalSummary = "Verified OTP anchor (+0.95, locked)",
                compactCardSummary = "Matched TRAI -S header + locked by OTP anchor",
                passbookNote = "Not added to Passbook (OTP notice)"
            )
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
                attributes = linkedMapOf(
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
        val sensitiveThrowable = GeneralSecurityException(
            "Decrypt failed for 9876543210@ibl OTP 482910 key 0123-4567-89AB-CDEF-GHJK-MNPQ-RSTV-WXYZ-0123-4567-89AB-CDEF-G000 body=Secret SMS"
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
                attributes = linkedMapOf(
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
}
