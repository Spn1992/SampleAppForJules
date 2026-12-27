package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class Trai1909CarrierAckMatcherTest {
    @Test
    fun `isTrai1909Sender matches 1909 short code and TRAI 1909 headers only`() {
        assertTrue(Trai1909CarrierAckParser.isTrai1909Sender("1909"))
        assertTrue(Trai1909CarrierAckParser.isTrai1909Sender(" 1909 "))
        assertTrue(Trai1909CarrierAckParser.isTrai1909Sender("VM-1909"))
        assertTrue(Trai1909CarrierAckParser.isTrai1909Sender("ad-1909-s"))

        assertFalse(Trai1909CarrierAckParser.isTrai1909Sender("+919819091234"))
        assertFalse(Trai1909CarrierAckParser.isTrai1909Sender("VM-HDFCBK-T"))
        assertFalse(Trai1909CarrierAckParser.isTrai1909Sender(""))
        assertFalse(Trai1909CarrierAckParser.isTrai1909Sender(null))
    }

    @Test
    fun `parseCarrierReply parses acknowledgements and classifies invalid-format replies as rejected`() {
        val headerReply =
            Trai1909CarrierAckParser.parseCarrierReply(
                "Your complaint against vm-spamco-p has been registered with Reference No. 1234567890.",
            ) as? ParsedTrai1909CarrierReply.Acknowledged
        assertNotNull(headerReply)
        assertEquals("1234567890", headerReply?.carrierReferenceId)
        assertTrue("VM-SPAMCO-P" in headerReply?.mentionedNormalizedSenders.orEmpty())

        val phoneReply =
            Trai1909CarrierAckParser.parseCarrierReply(
                "Thank you for reporting UCC against 9876543210. Complaint ID: TRAI-2026-998877.",
            ) as? ParsedTrai1909CarrierReply.Acknowledged
        assertNotNull(phoneReply)
        assertEquals("TRAI-2026-998877", phoneReply?.carrierReferenceId)
        assertTrue("+919876543210" in phoneReply?.mentionedNormalizedSenders.orEmpty())

        val invalidFormatReply =
            Trai1909CarrierAckParser.parseCarrierReply(
                "Invalid format. Please send SMS as <description>, <sender>, <dd/mm/yy> to 1909.",
            ) as? ParsedTrai1909CarrierReply.Rejected
        assertNotNull(invalidFormatReply)
        assertEquals("Invalid format", invalidFormatReply?.rejectionReason)

        val missingDateReply =
            Trai1909CarrierAckParser.parseCarrierReply(
                "Your complaint could not be registered because the date was missing.",
            ) as? ParsedTrai1909CarrierReply.Rejected
        assertNotNull(missingDateReply)
        assertEquals("Could not be registered", missingDateReply?.rejectionReason)
    }

    @Test
    fun `matchAndAcknowledge matches by normalized sender and updates QUEUED to ACKNOWLEDGED`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.trai1909ReportDao()
                dao.upsertAll(
                    listOf(
                        Trai1909ReportEntity(
                            reportId = "rep-a",
                            senderAddress = "9876543210",
                            normalizedSender = "+919876543210",
                            complaintExcerpt = "Fake lottery message",
                            dispatchedPayload = "Fake lottery message, 9876543210",
                            status = Trai1909ReportStatus.QUEUED.name,
                            createdAtEpochMillis = 10_000L,
                            updatedAtEpochMillis = 10_000L,
                        ),
                        Trai1909ReportEntity(
                            reportId = "rep-b",
                            senderAddress = "VM-SPAMCO-P",
                            normalizedSender = "VM-SPAMCO-P",
                            complaintExcerpt = "Spam loan offer",
                            dispatchedPayload = "Spam loan offer, VM-SPAMCO-P",
                            status = Trai1909ReportStatus.QUEUED.name,
                            createdAtEpochMillis = 20_000L,
                            updatedAtEpochMillis = 20_000L,
                        ),
                    ),
                )

                val result =
                    Trai1909CarrierAckMatcher.matchAndAcknowledge(
                        dao = dao,
                        senderAddress = "1909",
                        body = "Your DND complaint against +91 98765 43210 has been registered. Ref No: SR-987654321",
                        receivedAtEpochMillis = 60_000L,
                    )

                assertNotNull(result)
                assertEquals("rep-a", result?.reportId)
                assertEquals("SR-987654321", result?.carrierReferenceId)

                val updatedA = dao.getById("rep-a")
                val untouchedB = dao.getById("rep-b")
                assertEquals(Trai1909ReportStatus.ACKNOWLEDGED.name, updatedA?.status)
                assertEquals("SR-987654321", updatedA?.carrierReferenceId)
                assertEquals(60_000L, updatedA?.acknowledgedAtEpochMillis)
                assertEquals(Trai1909ReportStatus.QUEUED.name, untouchedB?.status)
            } finally {
                db.close()
            }
        }

    @Test
    fun `matchAndAcknowledge falls back to complaint window when sender is omitted and ignores conflicting senders`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.trai1909ReportDao()
                dao.upsert(
                    Trai1909ReportEntity(
                        reportId = "rep-only",
                        senderAddress = "AD-PROMO-P",
                        normalizedSender = "AD-PROMO-P",
                        complaintExcerpt = "Promotional SMS",
                        dispatchedPayload = "Promotional SMS, AD-PROMO-P",
                        status = Trai1909ReportStatus.QUEUED.name,
                        createdAtEpochMillis = 100_000L,
                        updatedAtEpochMillis = 100_000L,
                    ),
                )

                // Reply naming a DIFFERENT sender must NOT falsely acknowledge rep-only
                val conflicting =
                    Trai1909CarrierAckMatcher.matchAndAcknowledge(
                        dao = dao,
                        senderAddress = "1909",
                        body = "Your complaint against VM-OTHER-P has been registered. Ref No: REF999999",
                        receivedAtEpochMillis = 120_000L,
                    )
                assertNull(conflicting)
                assertEquals(Trai1909ReportStatus.QUEUED.name, dao.getById("rep-only")?.status)

                // Reply without sender but with Ref ID within complaint window matches rep-only
                val windowMatch =
                    Trai1909CarrierAckMatcher.matchAndAcknowledge(
                        dao = dao,
                        senderAddress = "1909",
                        body = "Your UCC complaint has been registered. Reference ID: DND-55667788.",
                        receivedAtEpochMillis = 130_000L,
                    )
                assertNotNull(windowMatch)
                assertEquals("rep-only", windowMatch?.reportId)
                assertEquals("DND-55667788", windowMatch?.carrierReferenceId)
                assertEquals(Trai1909ReportStatus.ACKNOWLEDGED.name, dao.getById("rep-only")?.status)
            } finally {
                db.close()
            }
        }

    @Test
    fun `parseCarrierReply returns Rejected with matched reason and mentioned senders for all rejection phrases`() {
        val phrases =
            listOf(
                "invalid format",
                "incorrect format",
                "wrong format",
                "unable to register",
                "could not be registered",
                "could not register",
                "not registered",
                "failed to register",
                "complaint rejected",
                "request rejected",
                "cannot be registered",
            )

        for (phrase in phrases) {
            val reply =
                Trai1909CarrierAckParser.parseCarrierReply(
                    "Dear customer, your complaint against VM-SPAMCO-P ($phrase). Please retry.",
                )
            assertTrue("Expected Rejected for phrase '$phrase', got $reply", reply is ParsedTrai1909CarrierReply.Rejected)
            val rejected = reply as ParsedTrai1909CarrierReply.Rejected
            assertTrue(
                "Expected rejectionReason '${rejected.rejectionReason}' to contain '$phrase'",
                rejected.rejectionReason.lowercase().contains(phrase),
            )
            assertTrue("VM-SPAMCO-P" in rejected.mentionedNormalizedSenders)
        }
    }

    @Test
    fun `matchAndAcknowledge transitions sender-matched QUEUED report to FAILED on rejection`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.trai1909ReportDao()
                dao.upsertAll(
                    listOf(
                        Trai1909ReportEntity(
                            reportId = "rep-sender-match",
                            senderAddress = "VM-LOANSP-P",
                            normalizedSender = "VM-LOANSP-P",
                            complaintExcerpt = "Instant loan spam",
                            dispatchedPayload = "Instant loan spam, VM-LOANSP-P, 25/12/26",
                            status = Trai1909ReportStatus.QUEUED.name,
                            createdAtEpochMillis = 100_000L,
                            updatedAtEpochMillis = 100_000L,
                        ),
                        Trai1909ReportEntity(
                            reportId = "rep-other",
                            senderAddress = "9876543210",
                            normalizedSender = "+919876543210",
                            complaintExcerpt = "Other spam",
                            dispatchedPayload = "Other spam, 9876543210, 25/12/26",
                            status = Trai1909ReportStatus.QUEUED.name,
                            createdAtEpochMillis = 200_000L,
                            updatedAtEpochMillis = 200_000L,
                        ),
                    ),
                )

                val senderRejection =
                    Trai1909CarrierAckMatcher.matchAndAcknowledge(
                        dao = dao,
                        senderAddress = "1909",
                        body = "Complaint rejected for VM-LOANSP-P due to incorrect format.",
                        receivedAtEpochMillis = 250_000L,
                    )
                assertNotNull(senderRejection)
                assertEquals("rep-sender-match", senderRejection?.reportId)
                assertEquals(Trai1909ReportStatus.FAILED, senderRejection?.status)
                assertFalse(senderRejection?.failureReason.isNullOrBlank())

                val failedRow = dao.getById("rep-sender-match")
                assertEquals(Trai1909ReportStatus.FAILED.name, failedRow?.status)
                assertFalse(failedRow?.failureReason.isNullOrBlank())
                assertEquals(250_000L, failedRow?.updatedAtEpochMillis)
                assertEquals(Trai1909ReportStatus.QUEUED.name, dao.getById("rep-other")?.status)
            } finally {
                db.close()
            }
        }

    @Test
    fun `matchAndAcknowledge falls back on generic rejection and ignores conflicting senders`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.trai1909ReportDao()
                dao.upsert(
                    Trai1909ReportEntity(
                        reportId = "rep-other",
                        senderAddress = "9876543210",
                        normalizedSender = "+919876543210",
                        complaintExcerpt = "Other spam",
                        dispatchedPayload = "Other spam, 9876543210, 25/12/26",
                        status = Trai1909ReportStatus.QUEUED.name,
                        createdAtEpochMillis = 200_000L,
                        updatedAtEpochMillis = 200_000L,
                    ),
                )

                val conflictingRejection =
                    Trai1909CarrierAckMatcher.matchAndAcknowledge(
                        dao = dao,
                        senderAddress = "VM-1909",
                        body = "Unable to register complaint against AD-UNKNOWN-P.",
                        receivedAtEpochMillis = 260_000L,
                    )
                assertNull(conflictingRejection)
                assertEquals(Trai1909ReportStatus.QUEUED.name, dao.getById("rep-other")?.status)

                val genericRejection =
                    Trai1909CarrierAckMatcher.matchAndAcknowledge(
                        dao = dao,
                        senderAddress = "1909",
                        body = "Invalid format. Please send SMS as <description>, <sender>, <dd/mm/yy> to 1909.",
                        receivedAtEpochMillis = 270_000L,
                    )
                assertNotNull(genericRejection)
                assertEquals("rep-other", genericRejection?.reportId)
                assertEquals(Trai1909ReportStatus.FAILED, genericRejection?.status)
                val updatedOther = dao.getById("rep-other")
                assertEquals(Trai1909ReportStatus.FAILED.name, updatedOther?.status)
                assertFalse(updatedOther?.failureReason.isNullOrBlank())
                assertEquals(270_000L, updatedOther?.updatedAtEpochMillis)
            } finally {
                db.close()
            }
        }
}
