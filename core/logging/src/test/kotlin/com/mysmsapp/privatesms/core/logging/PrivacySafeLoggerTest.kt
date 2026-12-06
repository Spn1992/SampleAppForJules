package com.mysmsapp.privatesms.core.logging

import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacySafeLoggerTest {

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
}
