package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.VerifiedAnchorType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@Serializable
data class GoldenSmsSample(
    val id: String,
    val sender: String,
    val body: String,
    val expectedCategory: SmsCategory,
    val expectedLabels: List<MessageLabel> = emptyList(),
    val expectedPassbook: Boolean,
    val expectedPhishing: Boolean,
)

class JointSmsScorerGoldenTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val logger = PrivacySafeLogger()
    private val scorer = JointSmsScorer(diagnosticLogger = logger)

    private fun loadGoldenSamples(): List<GoldenSmsSample> {
        val raw =
            javaClass.classLoader!!
                .getResourceAsStream("sms_samples/trai_dlt_golden_samples.json")!!
                .bufferedReader()
                .use { it.readText() }
        return json.decodeFromString(raw)
    }

    @Test
    fun `golden-file DLT dataset achieves over 95 percent transaction precision and recall under 20ms per message`() {
        val samples = loadGoldenSamples()
        assertTrue("Expected at least 40 golden samples", samples.size >= 40)

        // Warm up JVM classloading & regex JIT once before per-message latency measurement
        scorer.classify(
            IncomingSms(
                messageId = "warmup",
                sender = samples.first().sender,
                body = samples.first().body,
            ),
        )

        var truePositives = 0
        var falsePositives = 0
        var falseNegatives = 0
        val mismatches = mutableListOf<String>()

        for (sample in samples) {
            val t0 = System.nanoTime()
            val decision =
                scorer.classify(
                    IncomingSms(
                        messageId = sample.id,
                        sender = sample.sender,
                        body = sample.body,
                    ),
                )
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue(
                "Sample ${sample.id} exceeded 20ms budget: ${elapsedMs}ms",
                elapsedMs < 20.0,
            )

            val expectedTx = sample.expectedCategory == SmsCategory.TRANSACTIONS
            val predictedTx = decision.category == SmsCategory.TRANSACTIONS

            if (expectedTx && predictedTx) truePositives++
            if (!expectedTx && predictedTx) {
                falsePositives++
                mismatches.add("FP ${sample.id}: expected ${sample.expectedCategory}, got ${decision.category} (${decision.winningRuleId})")
            }
            if (expectedTx && !predictedTx) {
                falseNegatives++
                mismatches.add("FN ${sample.id}: expected TRANSACTIONS, got ${decision.category} (${decision.winningRuleId})")
            }

            assertEquals(
                "Category mismatch on ${sample.id} (${decision.winningRuleId})",
                sample.expectedCategory,
                decision.category,
            )
            for (expectedLabel in sample.expectedLabels) {
                assertTrue(
                    "Missing label $expectedLabel on ${sample.id}; got ${decision.labels}",
                    decision.labels.contains(expectedLabel),
                )
            }
            assertEquals(
                "Passbook eligibility mismatch on ${sample.id}",
                sample.expectedPassbook,
                decision.passbookEligible,
            )
            assertEquals(
                "Phishing banner mismatch on ${sample.id}",
                sample.expectedPhishing,
                decision.phishingBanner != null,
            )
            assertTrue("All Messages visibility must stay true", decision.visibleInAllMessages)
        }

        val precision = truePositives.toDouble() / (truePositives + falsePositives).coerceAtLeast(1)
        val recall = truePositives.toDouble() / (truePositives + falseNegatives).coerceAtLeast(1)

        assertTrue(
            "Transaction precision $precision below 0.95! Mismatches: $mismatches",
            precision >= 0.95,
        )
        assertTrue(
            "Transaction recall $recall below 0.95! Mismatches: $mismatches",
            recall >= 0.95,
        )
    }

    @Test
    fun `requirement 2 - promotional -P headers are capped to Promotions and emit phishing banner on OTP or debit text`() {
        val spoofedOtp =
            IncomingSms(
                messageId = "p-otp-1",
                sender = "AX-FAKEBK-P",
                body = "739104 is your OTP for NetBanking login.Rs 25,000 debited from A/c XX1234.",
            )
        val singleOverrideAttempt =
            mapOf(
                "p-otp-1" to
                    com.mysmsapp.privatesms.core.model.SingleMessageOverride(
                        messageId = "p-otp-1",
                        targetCategory = SmsCategory.TRANSACTIONS,
                    ),
            )
        val decision = scorer.classify(spoofedOtp, singleMessageOverrides = singleOverrideAttempt)

        assertEquals(TraiSuffix.P, decision.traiHeader.suffix)
        assertEquals(SmsCategory.PROMOTIONS, decision.category)
        assertNotNull(decision.phishingBanner)
        assertFalse(decision.passbookEligible)
    }

    @Test
    fun `requirement 3 - government -G headers boost Transactions and attach Government label`() {
        val govSms =
            IncomingSms(
                messageId = "gov-test-1",
                sender = "AD-MORTHG-G",
                body = "Important advisory: Highway toll lane maintenance at Plaza 4 on 06-Dec-2026.",
            )
        val decision = scorer.classify(govSms)

        assertEquals(TraiSuffix.G, decision.traiHeader.suffix)
        assertEquals(SmsCategory.TRANSACTIONS, decision.category)
        assertTrue(decision.labels.contains(MessageLabel.GOVERNMENT))
        assertFalse(decision.passbookEligible)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `requirements 8, 9, 10 - Move to Promotions rules from AX-HDFCBK-S loan offer protect OTPs, security, balance, debits, and mandates`() {
        val loanOffer =
            IncomingSms(
                messageId = "loan-seed",
                sender = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
            )
        val baselineLoan = scorer.classify(loanOffer)

        val similarRule =
            ScopedMoveRule(
                ruleId = "rule-similar-1",
                normalizedSender = "AX-HDFCBK-S",
                displaySender = "AX-HDFCBK-S",
                scope = RuleScope.SIMILAR_MESSAGES,
                targetCategory = SmsCategory.PROMOTIONS,
                normalizedTemplateHash = baselineLoan.normalizedTemplateHash,
                intentLabels = baselineLoan.labels,
            )

        val allNonOtpRule =
            ScopedMoveRule(
                ruleId = "rule-all-non-otp-1",
                normalizedSender = "AX-HDFCBK-S",
                displaySender = "AX-HDFCBK-S",
                scope = RuleScope.ALL_NON_OTP,
                targetCategory = SmsCategory.PROMOTIONS,
                normalizedTemplateHash = baselineLoan.normalizedTemplateHash,
                intentLabels = baselineLoan.labels,
            )

        // Variant of the same DLT loan template with different rupee amount, masked A/c, and URL path
        val nextWeekLoanVariant =
            IncomingSms(
                messageId = "loan-next-week",
                sender = "AX-HDFCBK-S",
                body = "Dear Customer, Pre-approved Personal Loan of Rs. 8,50,000 on A/c XX4821. Check eligibility: hdfcbk.io/pl2027",
            )
        val variantDecision = scorer.classify(nextWeekLoanVariant, scopedRules = listOf(similarRule))
        assertEquals(SmsCategory.PROMOTIONS, variantDecision.category)
        assertEquals("rule-similar-1", variantDecision.winningRuleId)

        // General non-critical service blurb from AX-HDFCBK-S:
        // stays in Transactions under SIMILAR_MESSAGES, moves to Promotions under ALL_NON_OTP
        val generalBlurb =
            IncomingSms(
                messageId = "general-1",
                sender = "AX-HDFCBK-S",
                body = "Your e-statement email preference has been updated on 05-Dec-2026.",
            )
        assertEquals(
            SmsCategory.TRANSACTIONS,
            scorer.classify(generalBlurb, scopedRules = listOf(similarRule)).category,
        )
        assertEquals(
            SmsCategory.PROMOTIONS,
            scorer.classify(generalBlurb, scopedRules = listOf(allNonOtpRule)).category,
        )

        // Critical alerts from AX-HDFCBK-S MUST remain in Transactions under BOTH SIMILAR_MESSAGES and ALL_NON_OTP!
        val criticalAlerts =
            listOf(
                IncomingSms(
                    messageId = "crit-otp",
                    sender = "AX-HDFCBK-S",
                    body = "918273 is your OTP for NetBanking login on 06-Dec-2026. Do not share.",
                ),
                IncomingSms(
                    messageId = "crit-security",
                    sender = "AX-HDFCBK-S",
                    body = "Alert: New device login detected on your NetBanking account on 06-Dec-2026.",
                ),
                IncomingSms(
                    messageId = "crit-balance",
                    sender = "AX-HDFCBK-S",
                    body = "Available balance in your A/c XX1902 as on 06-Dec-2026 is INR 64,210.00.",
                ),
                IncomingSms(
                    messageId = "crit-mandate",
                    sender = "AX-HDFCBK-S",
                    body = "Auto-debit mandate of Rs. 999.00 for PRIME VIDEO on A/c XX1902 will be executed on 10-Dec-2026.",
                ),
                IncomingSms(
                    messageId = "crit-debit",
                    sender = "AX-HDFCBK-S",
                    body =
                        "HDFC Bank Credit Card XX4821 used for INR 3,450.00 at ZOMATO. " +
                            "To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
                ),
            )

        for (rule in listOf(similarRule, allNonOtpRule)) {
            for (alert in criticalAlerts) {
                val res = scorer.classify(alert, scopedRules = listOf(rule))
                assertEquals(
                    "Critical alert ${alert.messageId} was silenced under ${rule.scope}!",
                    SmsCategory.TRANSACTIONS,
                    res.category,
                )
                assertNull(res.whyIsThisHere.appliedScopedRule)
            }
        }
    }

    @Test
    fun `constraint 2 - versioned rule pack contains zero hard-coded bank names`() {
        val rawRulePack =
            javaClass.classLoader!!
                .getResourceAsStream(RulePackLoader.DEFAULT_RESOURCE_PATH)!!
                .bufferedReader()
                .use { it.readText() }
                .lowercase()

        val forbiddenBankNames =
            listOf(
                "hdfc",
                "icici",
                "sbi",
                "axis",
                "kotak",
                "bajaj",
                "indusind",
                "yesbank",
                "rbl",
                "paytm",
                "phonepe",
            )
        for (bank in forbiddenBankNames) {
            assertFalse(
                "Rule pack must not hard-code sender/bank name '$bank'",
                rawRulePack.contains(bank),
            )
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `bank alerts and delivery updates with OTP disclaimers are not misclassified as OTP while genuine OTPs remain OTP`() {
        val bankAlertsWithOtpDisclaimer =
            listOf(
                Triple(
                    "credit-otp-disclaimer",
                    "Rs. 5000.00 credited to A/c XX1234 via UPI. Never share OTP with anyone.",
                    VerifiedAnchorType.CREDIT,
                ),
                Triple(
                    "debit-otp-disclaimer",
                    "A/c XX1234 debited by Rs. 1,250.00 on 06-Dec-2026 via UPI Ref 634011223344. Never share OTP with anyone.",
                    VerifiedAnchorType.DEBIT,
                ),
                Triple(
                    "card-spend-otp-disclaimer",
                    "INR 3,450.00 spent on Credit Card XX4821 at SWIGGY. Never share OTP with anyone.",
                    VerifiedAnchorType.DEBIT,
                ),
                Triple(
                    "upi-paid-otp-disclaimer",
                    "Paid Rs. 780.00 to ZOMATO via UPI Ref 634099881122. Never share OTP with anyone.",
                    VerifiedAnchorType.DEBIT,
                ),
                Triple(
                    "refund-otp-disclaimer",
                    "Refund of INR 1,499.00 from MYNTRA credited to Card XX4821. Never share OTP with anyone.",
                    VerifiedAnchorType.REFUND,
                ),
            )

        for ((id, body, expectedAnchor) in bankAlertsWithOtpDisclaimer) {
            val decision = scorer.classify(IncomingSms(messageId = id, sender = "AX-HDFCBK-S", body = body))
            assertEquals("Expected TRANSACTIONS for $id", SmsCategory.TRANSACTIONS, decision.category)
            assertEquals("Wrong anchor for $id", expectedAnchor, decision.verifiedAnchor)
            assertTrue("Expected passbookEligible=true for $id", decision.passbookEligible)
            assertFalse("Unexpected OTP label on $id: ${decision.labels}", MessageLabel.OTP in decision.labels)
        }

        val deliveryNotice =
            scorer.classify(
                IncomingSms(
                    messageId = "delivery-doorstep-otp",
                    sender = "VM-AMZINB-S",
                    body = "Your package is out for delivery. OTP required at doorstep.",
                ),
            )
        assertEquals(SmsCategory.TRANSACTIONS, deliveryNotice.category)
        assertEquals(VerifiedAnchorType.DELIVERY, deliveryNotice.verifiedAnchor)
        assertFalse(deliveryNotice.passbookEligible)
        assertFalse(MessageLabel.OTP in deliveryNotice.labels)

        val genuineOtps =
            listOf(
                "otp-numeric" to "Your OTP is 849201 for NetBanking login. Valid for 5 mins. Do not share.",
                "otp-alphanumeric" to "G7K9P2 is your verification code for account sign-in. Do not share with anyone.",
            )
        for ((id, body) in genuineOtps) {
            val decision = scorer.classify(IncomingSms(messageId = id, sender = "AX-HDFCBK-T", body = body))
            assertEquals(SmsCategory.TRANSACTIONS, decision.category)
            assertEquals("Expected OTP anchor for $id", VerifiedAnchorType.OTP, decision.verifiedAnchor)
            assertTrue("Expected OTP label for $id", MessageLabel.OTP in decision.labels)
            assertFalse("OTP $id must not be passbookEligible", decision.passbookEligible)
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `completed refund and reversal credits after failed payments stay passbook eligible while failures are rejected`() {
        val validReversals =
            listOf(
                "rev-failed-upi" to
                    "Rs. 500.00 credited to A/c XX1234 as reversal for failed UPI txn Ref 634011223344.",
                "rev-declined-card" to
                    "INR 1,200.00 has been refunded to your Card XX4821 towards declined transaction at SWIGGY.",
                "rev-unsuccessful-upi" to
                    "Refund of Rs. 899.00 for unsuccessful UPI payment Ref 634011223345 has been credited to A/c XX1234.",
                "rev-failed-reversal-of" to
                    "Reversal of INR 2,500.00 for failed UPI txn credited to your Bank A/c XX5678. Avl Bal: INR 42,500.00.",
                "rev-timed-out" to
                    "Rs. 650.00 reversed to A/c XX1234 against timed out UPI payment to ZOMATO. UPI Ref 634011223346.",
                "rev-debited-then-reversed" to
                    "Amount of INR 750.00 debited for failed UPI txn has been reversed to A/c XX1234.",
                "rev-rejected-purchase" to
                    "INR 499.00 for rejected UPI purchase has been credited back to your A/c XX1234.",
                "rev-auto-reversed" to
                    "Your failed UPI transaction of Rs. 350.00 has been auto-reversed to A/c XX1234. Avl Bal: INR 12,000.00.",
                "rev-not-processed" to
                    "UPI txn of Rs. 500.00 was not processed; Rs. 500.00 refunded to A/c XX1234.",
                "rev-could-not-be-processed" to
                    "Txn of Rs. 1,200.00 could not be processed. Amount of Rs. 1,200.00 has been reversed to A/c XX1234.",
                "rev-debited-credited-to" to
                    "Amount of Rs. 500.00 debited for failed UPI txn is credited to your A/c XX1234.",
            )

        for ((id, body) in validReversals) {
            val decision = scorer.classify(IncomingSms(messageId = id, sender = "AX-HDFCBK-T", body = body))
            assertEquals("Expected TRANSACTIONS for $id", SmsCategory.TRANSACTIONS, decision.category)
            assertTrue(
                "Expected REFUND or CREDIT anchor for $id, got ${decision.verifiedAnchor}",
                decision.verifiedAnchor == VerifiedAnchorType.REFUND ||
                    decision.verifiedAnchor == VerifiedAnchorType.CREDIT,
            )
            assertTrue("Expected passbookEligible=true for $id", decision.passbookEligible)
            assertFalse(
                "Did not expect SECURITY_ALERT label on $id: ${decision.labels}",
                MessageLabel.SECURITY_ALERT in decision.labels,
            )
        }

        val blockedFailures =
            listOf(
                "fail-debit-declined" to
                    "Txn of INR 4,500.00 on Card XX4821 at SWIGGY declined due to incorrect PIN.",
                "fail-debit-timed-out" to
                    "INR 650.00 debited attempt from A/c XX4321 could not be processed and timed out.",
                "fail-debit-rejected" to
                    "Card XX4821 used for INR 3,000.00 at AMAZON was rejected due to expired card.",
                "fail-future-refund-promise" to
                    "INR 500.00 debited from A/c XX1234 for UPI txn failed. Amount will be refunded in 3 working days.",
                "fail-future-reversal-promise" to
                    "Payment of Rs. 500.00 debited from A/c XX1234 was unsuccessful. Amount will be reversed in 3-5 days.",
                "fail-refund-failed" to
                    "Refund of Rs. 1,499.00 from MYNTRA to Card XX4821 has failed.",
                "fail-refund-not-processed" to
                    "Your refund of INR 500.00 could not be processed due to invalid account.",
                "fail-reversal-unsuccessful" to
                    "Reversal of Rs. 750.00 to A/c XX1234 was unsuccessful.",
                "fail-auto-reversal-declined" to
                    "Auto-reversal of INR 1,200.00 to A/c XX1234 was declined.",
                "fail-failed-refund-prefix" to
                    "Failed refund of Rs. 1,000.00 to A/c XX1234. Please retry.",
                "fail-could-not-be-credited" to
                    "Refund of Rs. 500.00 could not be credited to A/c XX1234.",
            )

        for ((id, body) in blockedFailures) {
            val decision = scorer.classify(IncomingSms(messageId = id, sender = "AX-HDFCBK-T", body = body))
            assertEquals("Expected SECURITY_ALERT anchor for $id", VerifiedAnchorType.SECURITY_ALERT, decision.verifiedAnchor)
            assertFalse("Expected passbookEligible=false for $id", decision.passbookEligible)
            assertTrue("Expected SECURITY_ALERT label for $id", MessageLabel.SECURITY_ALERT in decision.labels)
        }

        val unanchoredFailedCredit =
            scorer.classify(
                IncomingSms(
                    messageId = "fail-credit-rejected",
                    sender = "AX-HDFCBK-T",
                    body = "Credit of Rs. 2,000.00 to A/c XX1234 was rejected due to technical error.",
                ),
            )
        assertFalse(unanchoredFailedCredit.passbookEligible)
        assertTrue(
            unanchoredFailedCredit.verifiedAnchor == null ||
                unanchoredFailedCredit.verifiedAnchor == VerifiedAnchorType.SECURITY_ALERT,
        )
    }

    @Test
    @Suppress("LongMethod")
    fun `bank and 3DS OTP challenges with debit or credit wording lock to OTP anchor instead of Passbook ledger`() {
        val otpChallengesWithLedgerWording =
            listOf(
                "3ds-otp-txn-card" to
                    "849201 is your OTP for txn of Rs. 3,400.00 on your HDFC Bank Card XX1234 at AMAZON. " +
                    "Do not share OTP with anyone.",
                "bank-otp-debited-from" to
                    "Your OTP is 492817 for Rs. 5,000.00 debited from A/c XX1234 via NetBanking. Valid for 5 mins.",
                "3ds-security-code-card" to
                    "Use security code 738291 to authorize txn of Rs. 1,250.00 on your Axis Card XX4821.",
                "bank-auth-code-debited" to
                    "Auth code 559201 for Rs. 2,000.00 debited from A/c XX9912. Never share this code.",
                "bank-authentication-code-credited" to
                    "Authentication code 612345 to approve Rs. 1,500.00 credited to beneficiary A/c XX9912.",
                "bank-otp-refund-wording" to
                    "Use OTP 904321 to confirm refund of Rs. 799.00 to Card XX4821.",
            )

        for ((id, body) in otpChallengesWithLedgerWording) {
            val decision = scorer.classify(IncomingSms(messageId = id, sender = "AX-HDFCBK-T", body = body))
            assertEquals("Expected TRANSACTIONS for $id", SmsCategory.TRANSACTIONS, decision.category)
            assertEquals("Expected OTP anchor for $id", VerifiedAnchorType.OTP, decision.verifiedAnchor)
            assertTrue("Expected anchorLocked=true for $id", decision.anchorLocked)
            assertTrue("Expected MessageLabel.OTP for $id; got ${decision.labels}", MessageLabel.OTP in decision.labels)
            assertFalse("Expected passbookEligible=false for $id", decision.passbookEligible)
        }

        // Genuine completed debit and credit alerts ending with "Never share OTP" disclaimers
        // still lock as ledger anchors with passbookEligible = true.
        val completedAlertsWithDisclaimer =
            listOf(
                Triple(
                    "completed-debit-disclaimer",
                    "Rs. 3,400.00 debited from A/c XX1234 on 06-Dec-2026 via UPI Ref 634011223344. " +
                        "Never share OTP with anyone.",
                    VerifiedAnchorType.DEBIT,
                ),
                Triple(
                    "completed-card-txn-disclaimer",
                    "Txn of Rs. 1,250.00 on your HDFC Bank Card XX4821 at SWIGGY. Never share OTP with anyone.",
                    VerifiedAnchorType.DEBIT,
                ),
                Triple(
                    "completed-credit-disclaimer",
                    "Rs. 1,500.00 credited to A/c XX9912 via IMPS Ref 634011223345. Never share OTP with anyone.",
                    VerifiedAnchorType.CREDIT,
                ),
            )

        for ((id, body, expectedAnchor) in completedAlertsWithDisclaimer) {
            val decision = scorer.classify(IncomingSms(messageId = id, sender = "AX-HDFCBK-T", body = body))
            assertEquals("Expected TRANSACTIONS for $id", SmsCategory.TRANSACTIONS, decision.category)
            assertEquals("Wrong anchor for $id", expectedAnchor, decision.verifiedAnchor)
            assertTrue("Expected passbookEligible=true for $id", decision.passbookEligible)
            assertFalse("Did not expect OTP label for $id", MessageLabel.OTP in decision.labels)
        }
    }
}
