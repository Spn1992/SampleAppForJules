package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class WaveN1396JointSmsScorerUnanchoredTest {
    @Test
    fun `allocation-free shouldExcludeFromPassbook matches classify across unanchored BFSI promo service and neutral SMS`() {
        val scorer = JointSmsScorer()
        for (sms in sampleUnanchoredMessages()) {
            val decision = scorer.classify(sms, includeTemplateHash = false)
            val expectedExcluded =
                decision.category == SmsCategory.PROMOTIONS ||
                    decision.category == SmsCategory.SPAM ||
                    decision.phishingBanner != null
            val header = TraiHeaderParser.parse(sms.sender)
            val lowerBody = sms.body.lowercase(Locale.ROOT)
            assertEquals(
                "Allocation-free gate mismatch for ${sms.messageId}",
                expectedExcluded,
                scorer.shouldExcludeFromPassbook(
                    rawBody = sms.body,
                    header = header,
                    lowerBody = lowerBody,
                    isSavedContact = sms.isSavedContact,
                ),
            )
            assertEquals(
                "IncomingSms gate mismatch for ${sms.messageId}",
                expectedExcluded,
                scorer.shouldExcludeFromPassbook(sms, header, lowerBody),
            )
        }
    }

    private fun sampleUnanchoredMessages(): List<IncomingSms> =
        listOf(
            IncomingSms(
                messageId = "bfsi-1",
                sender = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000. Check eligibility at hdfcbk.io/pl",
            ),
            IncomingSms(
                messageId = "promo-1",
                sender = "AX-MYSHOP-S",
                body = "Mega festive sale! Flat 50% off today. Use code SAVE50. Shop now! T&C Apply",
            ),
            IncomingSms(
                messageId = "service-1",
                sender = "AX-HDFCBK-S",
                body = "Your e-statement for A/c XX4821 has been sent to your registered email address.",
            ),
            IncomingSms(
                messageId = "neutral-1",
                sender = "+919876543210",
                body = "Are we still meeting at 6 PM today?",
            ),
            IncomingSms(
                messageId = "saved-contact-1",
                sender = "+919876543210",
                body = "Sent you the invoice details on email.",
                isSavedContact = true,
            ),
            IncomingSms(
                messageId = "conditional-offer-1",
                sender = "AX-HDFCBK-S",
                body = "Spend Rs. 5,000 on your card and get 10% cashback voucher! T&C Apply",
            ),
        )
}
