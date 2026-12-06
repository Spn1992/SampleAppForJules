package com.mysmsapp.privatesms.core.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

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
}
