package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessageEnrichmentPipelineTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var pipeline: MessageEnrichmentPipeline
    private lateinit var scopedInboxRepository: ScopedInboxRepository

    private val anchorMillis = 1_765_881_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookRepository = OfflinePassbookRepository(database.passbookDao())
        pipeline =
            MessageEnrichmentPipeline(
                classificationAuditDao = database.classificationAuditDao(),
                extractedOfferDao = database.extractedOfferDao(),
                passbookRepository = passbookRepository,
                scamDetector = DeterministicScamDetector(),
                otpExtractor = DeterministicOtpExtractor(),
            )
        scopedInboxRepository =
            ScopedInboxRepository(
                database = database,
                passbookRepository = passbookRepository,
                enrichmentPipeline = pipeline,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `enrichDecision attaches OTP label for legitimate OTP and withholds OTP when phishing banner is present`() {
        val legitOtpSms =
            IncomingSms(
                messageId = "sms:otp-1",
                sender = "AD-HDFCBK-S",
                body = "Your OTP is 482910 for HDFC Bank login. Valid for 5 minutes.",
                timestampEpochMs = anchorMillis,
                formattedTime = "10:30 AM",
            )
        val legitResult = pipeline.enrichDecision(legitOtpSms, baseDecision(legitOtpSms.messageId))
        assertNull(legitResult.phishingBanner)
        assertTrue(MessageLabel.OTP in legitResult.labels)

        val phishingOtpSms =
            IncomingSms(
                messageId = "sms:phish-otp-1",
                sender = "+919820144120",
                body = "URGENT: Your bank KYC is suspended! Share OTP 482910 at http://bit.ly/fake-kyc immediately to avoid block.",
                timestampEpochMs = anchorMillis + 1_000L,
                formattedTime = "10:31 AM",
            )
        val phishingResult = pipeline.enrichDecision(phishingOtpSms, baseDecision(phishingOtpSms.messageId))
        assertNotNull(phishingResult.phishingBanner)
        assertFalse("PR #246 guard: OTP label must NOT be added when phishingBanner is non-null", MessageLabel.OTP in phishingResult.labels)
        assertFalse("Phishing message must be blocked from Passbook", phishingResult.passbookEligible)
        assertEquals(MessageEnrichmentPipeline.PASSBOOK_BLOCKED_PHISHING_NOTE, phishingResult.whyIsThisHere.passbookNote)
    }

    @Test
    fun `enrichDecision skips OTP label when JointSmsScorer locked a non-OTP verified anchor`() {
        val protectedAnchors =
            listOf(
                VerifiedAnchorType.SECURITY_ALERT,
                VerifiedAnchorType.MANDATE,
                VerifiedAnchorType.BALANCE_UPDATE,
                VerifiedAnchorType.DELIVERY,
                VerifiedAnchorType.PNR_TRAVEL,
                VerifiedAnchorType.DEBIT,
                VerifiedAnchorType.CREDIT,
                VerifiedAnchorType.REFUND,
            )

        for (anchor in protectedAnchors) {
            val sms =
                IncomingSms(
                    messageId = "sms:locked-${anchor.name}",
                    sender = "AD-HDFCBK-S",
                    body = "Your OTP is 482910 for alert verification.",
                    timestampEpochMs = anchorMillis,
                    formattedTime = "10:30 AM",
                )
            val lockedDecision =
                baseDecision(sms.messageId).copy(
                    category = SmsCategory.TRANSACTIONS,
                    verifiedAnchor = anchor,
                    anchorLocked = true,
                )
            val enriched = pipeline.enrichDecision(sms, lockedDecision)
            assertFalse(
                "Locked ${anchor.name} decision must not receive MessageLabel.OTP",
                MessageLabel.OTP in enriched.labels,
            )
        }

        val lockedOtpSms =
            IncomingSms(
                messageId = "sms:locked-otp",
                sender = "AD-HDFCBK-T",
                body = "Your OTP is 482910 for NetBanking login.",
                timestampEpochMs = anchorMillis,
                formattedTime = "10:31 AM",
            )
        val lockedOtpDecision =
            baseDecision(lockedOtpSms.messageId).copy(
                category = SmsCategory.TRANSACTIONS,
                verifiedAnchor = VerifiedAnchorType.OTP,
                anchorLocked = true,
            )
        val enrichedOtp = pipeline.enrichDecision(lockedOtpSms, lockedOtpDecision)
        assertTrue(MessageLabel.OTP in enrichedOtp.labels)
    }

    @Test
    fun `enrichDecision preserves passbookEligible and OTP label for legitimate 160-series and legacy DLT bank alerts`() {
        val service160Sms =
            IncomingSms(
                messageId = "sms:160-otp-1",
                sender = "1600123456",
                body = "Dear HDFC Bank customer, your OTP is 651204 to update your KYC today and avoid suspension.",
                timestampEpochMs = anchorMillis,
                formattedTime = "10:32 AM",
            )
        val service160Result = pipeline.enrichDecision(service160Sms, baseDecision(service160Sms.messageId))
        assertNull("Expected no phishing banner for 160-series bank alert", service160Result.phishingBanner)
        assertTrue("Expected passbookEligible to remain true for 160-series bank alert", service160Result.passbookEligible)
        assertTrue("Expected OTP label for 160-series bank alert", MessageLabel.OTP in service160Result.labels)

        val legacyDltSms =
            IncomingSms(
                messageId = "sms:legacy-dlt-otp-1",
                sender = "AX-HDFCBK",
                body = "Urgent action required: use OTP 904182 to verify your HDFC Bank KYC now to avoid account suspension.",
                timestampEpochMs = anchorMillis + 1_000L,
                formattedTime = "10:33 AM",
            )
        val legacyDltResult = pipeline.enrichDecision(legacyDltSms, baseDecision(legacyDltSms.messageId))
        assertNull("Expected no phishing banner for legacy DLT bank alert", legacyDltResult.phishingBanner)
        assertTrue("Expected passbookEligible to remain true for legacy DLT bank alert", legacyDltResult.passbookEligible)
        assertTrue("Expected OTP label for legacy DLT bank alert", MessageLabel.OTP in legacyDltResult.labels)
    }

    @Test
    fun `sanitizeOutboundDecision strips phishing banner and OTP label from outbound messages`() {
        val original =
            baseDecision("sms:out-1").copy(
                phishingBanner = PhishingBanner(ruleId = "SCAM", title = "Warn", description = "Suspicious"),
                labels = setOf(MessageLabel.OTP, MessageLabel.OFFER),
            )
        val sanitized = pipeline.sanitizeOutboundDecision(original)
        assertNull(sanitized.phishingBanner)
        assertFalse(MessageLabel.OTP in sanitized.labels)
        assertTrue(MessageLabel.OFFER in sanitized.labels)
    }

    @Test
    fun `persistEnrichedEvaluationArtifacts persists audit records and prunes scam offers and passbook rows`() =
        runTest {
            val smsId = "sms:scam-offer-1"
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = smsId,
                        senderAddress = "+919820144120",
                        previewBody = "Claim Rs 5000 reward via http://bit.ly/scam",
                        timestampEpochMillis = anchorMillis,
                        simSlot = 0,
                        category = "Promotions",
                        createdAt = anchorMillis,
                        updatedAt = anchorMillis,
                    ),
                ),
            )
            database.extractedOfferDao().upsertAll(
                listOf(
                    ExtractedOfferEntity(
                        offerId = "off-scam-1",
                        sourceSmsId = smsId,
                        senderAddress = "+919820144120",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        couponCode = "SCAM500",
                        discountSummary = "Rs 500 off",
                        expiryEpochMillis = null,
                        confidence = 0.9f,
                        status = ExtractedOfferStatus.ACTIVE,
                        sourceBodyPreview = "Claim reward",
                        receivedAtEpochMillis = anchorMillis,
                        createdAtEpochMillis = anchorMillis,
                        updatedAtEpochMillis = anchorMillis,
                    ),
                ),
            )

            val scamDecision =
                baseDecision(smsId).copy(
                    phishingBanner = PhishingBanner(ruleId = "SCAM_URL", title = "Suspicious", description = "Scam"),
                    passbookEligible = false,
                )
            pipeline.persistEnrichedEvaluationArtifacts(
                enrichedDecisions = listOf(scamDecision),
                scamFlaggedIds = listOf(smsId),
                nowEpochMs = anchorMillis + 5_000L,
            )

            val audit = database.classificationAuditDao().getByMessageIds(listOf(smsId)).single()
            assertTrue(audit.phishingFlagged)
            assertEquals(anchorMillis + 5_000L, audit.evaluatedAtEpochMs)
            assertTrue(database.extractedOfferDao().getAllOffersSnapshot().isEmpty())
        }

    @Test
    fun `evaluateBatchWithPersistedRules forwards nowEpochMs and enriches inbound vs outbound decisions`() =
        runTest {
            val inboundPhishing =
                IncomingSms(
                    messageId = "sms:batch-in-1",
                    sender = "+919820144120",
                    body = "URGENT: Your KYC is suspended! Click http://bit.ly/fake-kyc now.",
                    timestampEpochMs = anchorMillis,
                    formattedTime = "10:30 AM",
                )
            val outboundMsg =
                IncomingSms(
                    messageId = "sms:batch-out-1",
                    sender = "+919820144120",
                    body = "Your OTP is 773311 click http://bit.ly/fake-kyc",
                    timestampEpochMs = anchorMillis + 1_000L,
                    formattedTime = "10:31 AM",
                )

            val fixedNow = anchorMillis + 42_000L
            val results =
                scopedInboxRepository.evaluateBatchWithPersistedRules(
                    messages = listOf(inboundPhishing, outboundMsg),
                    outboundMessageIds = setOf("sms:batch-out-1"),
                    nowEpochMs = fixedNow,
                )
            assertNotNull(results.getValue("sms:batch-in-1").phishingBanner)
            assertNull(results.getValue("sms:batch-out-1").phishingBanner)
            assertFalse(MessageLabel.OTP in results.getValue("sms:batch-out-1").labels)

            val audits = database.classificationAuditDao().getByMessageIds(listOf("sms:batch-in-1", "sms:batch-out-1"))
            assertEquals(2, audits.size)
            assertTrue(audits.all { it.evaluatedAtEpochMs == fixedNow })
        }

    private fun baseDecision(messageId: String): ClassificationDecision =
        ClassificationDecision(
            messageId = messageId,
            category = SmsCategory.PERSONAL,
            customFolderName = null,
            labels = emptySet(),
            transactionScore = 0.0,
            promotionScore = 0.0,
            confidence = 0.8,
            traiHeader =
                TraiHeaderInfo(
                    rawSender = "TEST",
                    normalizedSender = "TEST",
                    suffix = TraiSuffix.NONE,
                    senderKind = SenderKind.PERSONAL_NUMBER,
                ),
            phishingBanner = null,
            passbookEligible = true,
            normalizedTemplateHash = "hash-$messageId",
            winningRuleId = "test-rule",
            rulePackVersion = "test-v1",
            whyIsThisHere =
                WhyIsThisHereInfo(
                    traiSuffix = TraiSuffix.NONE,
                    traiSignalSummary = "None",
                    traiPriorWeight = 0.0,
                    winningRuleId = "test-rule",
                    winningSignalSummary = "Test",
                    compactCardSummary = "Test",
                    passbookNote = "Eligible",
                ),
            visibleInAllMessages = true,
        )
}
