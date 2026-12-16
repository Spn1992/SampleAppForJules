package com.mysmsapp.privatesms.intelligence.classifier

import com.mysmsapp.privatesms.core.model.IncomingSms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeterministicMessageClassifierTest {
    private val classifier = DeterministicMessageClassifier()

    @Test
    fun `combines JointSmsScorer with scam detector while upholding visibleInAllMessages invariant`() {
        assertEquals(ClassificationStage.DETERMINISTIC_RULES_V1, classifier.moduleStatus)

        val decision =
            classifier.classify(
                sms =
                    IncomingSms(
                        messageId = "sms-scam-1",
                        sender = "+919876543210",
                        body = "Dear HDFC customer, your account will be suspended today! Update KYC at https://bit.ly/hdfc-kyc",
                        timestampEpochMs = 1_765_000_000_000L,
                    ),
            )
        assertTrue("Golden Rule: message must remain reachable in All Messages", decision.visibleInAllMessages)
        assertNotNull("Expected phishing banner on scam SMS", decision.phishingBanner)
        assertFalse("Scam SMS must not be passbookEligible", decision.passbookEligible)
    }
}
