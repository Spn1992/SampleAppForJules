package com.mysmsapp.privatesms.feature.backup.ui

import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveViewerClipboardPolicyTest {
    @Test
    fun standardInboxMessage_isNonSensitiveWithZeroAutoClear() {
        val message = sampleMessage(scope = ArchiveMessageScope.INBOX, body = "Meet at 221B Baker Street")

        val policyWithZero = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = 0)
        val policyWithThirty = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = 30)

        assertFalse(policyWithZero.isSensitive)
        assertEquals(0, policyWithZero.autoClearDelaySeconds)
        assertFalse(policyWithThirty.isSensitive)
        assertEquals(0, policyWithThirty.autoClearDelaySeconds)
    }

    @Test
    fun otpInboxMessage_isSensitiveAndHonorsPreferenceWithZeroFloor() {
        val message = sampleMessage(scope = ArchiveMessageScope.INBOX, body = "Your OTP is 482910")

        val policyZero = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = 0)
        val policyPositive = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = 30)
        val policyNegative = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = -15)

        assertTrue(policyZero.isSensitive)
        assertEquals(0, policyZero.autoClearDelaySeconds)
        assertTrue(policyPositive.isSensitive)
        assertEquals(30, policyPositive.autoClearDelaySeconds)
        assertTrue(policyNegative.isSensitive)
        assertEquals(0, policyNegative.autoClearDelaySeconds)
    }

    @Test
    fun vaultMessage_isSensitiveAndUsesPreferenceOr60sFallback() {
        val message = sampleMessage(scope = ArchiveMessageScope.VAULT, body = "Vault note without code")

        val policyZero = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = 0)
        val policyPositive = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = 45)
        val policyNegative = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = -5)

        assertTrue(policyZero.isSensitive)
        assertEquals(60, policyZero.autoClearDelaySeconds)
        assertTrue(policyPositive.isSensitive)
        assertEquals(45, policyPositive.autoClearDelaySeconds)
        assertTrue(policyNegative.isSensitive)
        assertEquals(60, policyNegative.autoClearDelaySeconds)
    }

    @Test
    fun trashMessage_isSensitiveAndUsesPreferenceOr60sFallback() {
        val message = sampleMessage(scope = ArchiveMessageScope.TRASH, body = "Trashed note without code")

        val policyZero = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = 0)
        val policyPositive = ArchiveViewerClipboardPolicy(message, message.body, otpClipboardAutoClearSeconds = 90)

        assertTrue(policyZero.isSensitive)
        assertEquals(60, policyZero.autoClearDelaySeconds)
        assertTrue(policyPositive.isSensitive)
        assertEquals(90, policyPositive.autoClearDelaySeconds)
    }
}

private fun sampleMessage(
    scope: ArchiveMessageScope,
    body: String,
): ArchiveViewerMessage =
    ArchiveViewerMessage(
        id = 1L,
        conversationKey = "+15551234567",
        senderLabel = "Alice Smith",
        senderAddress = "+15551234567",
        timestampEpochMs = 1_700_000_000_000L,
        isIncoming = true,
        protocol = ArchiveMessageProtocol.SMS,
        body = body,
        storageScope = scope,
    )
