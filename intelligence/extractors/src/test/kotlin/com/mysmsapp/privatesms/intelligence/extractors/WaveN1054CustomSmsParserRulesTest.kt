package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionRejectionReason
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("LongMethod")
class WaveN1054CustomSmsParserRulesTest {
    private val engine = PassbookLedgerEngine()

    @Test
    fun `diagnostic mode returns typed rejection reasons for non-overridable guards and structural misses`() {
        val traiPromoPhishing =
            engine.diagnoseSms(
                PassbookSmsRecord(
                    smsId = "sms-promo-phish",
                    senderAddress = "AD-KOTAKB-P",
                    body = "Pre-approved loan Rs 50,000 debited offer today",
                    timestampEpochMillis = 1_700_000_000_000L,
                ),
            )
        assertFalse(traiPromoPhishing.isCaptured)
        assertTrue(
            "Expected PHISHING_FLAGGED or TRAI_PROMOTIONAL_SUFFIX, got ${traiPromoPhishing.rejectionReason}",
            traiPromoPhishing.rejectionReason == SmsExtractionRejectionReason.PHISHING_FLAGGED ||
                traiPromoPhishing.rejectionReason == SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX,
        )

        val traiPromo =
            engine.diagnoseSms(
                PassbookSmsRecord(
                    smsId = "sms-promo",
                    senderAddress = "AD-SHOPPR-P",
                    body = "Festival sale! Flat Rs 500 off on orders above Rs 2000 today",
                    timestampEpochMillis = 1_700_000_000_500L,
                ),
            )
        assertFalse(traiPromo.isCaptured)
        assertEquals(SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX, traiPromo.rejectionReason)

        val otpSms =
            engine.diagnoseSms(
                PassbookSmsRecord(
                    smsId = "sms-otp",
                    senderAddress = "VM-HDFCBK-S",
                    body = "123456 is your OTP for Rs 450.00 payment at ACME. Do not share.",
                    timestampEpochMillis = 1_700_000_001_000L,
                ),
            )
        assertFalse(otpSms.isCaptured)
        assertEquals(SmsExtractionRejectionReason.OTP_CHALLENGE, otpSms.rejectionReason)

        val emptyBody =
            engine.diagnoseSms(
                PassbookSmsRecord(
                    smsId = "sms-empty",
                    senderAddress = "VM-COOPBK-S",
                    body = "   ",
                    timestampEpochMillis = 1_700_000_002_000L,
                ),
            )
        assertFalse(emptyBody.isCaptured)
        assertEquals(SmsExtractionRejectionReason.EMPTY_BODY, emptyBody.rejectionReason)

        val missingCurrency =
            engine.diagnoseSms(
                PassbookSmsRecord(
                    smsId = "sms-nocurr",
                    senderAddress = "VM-COOPBK-S",
                    body = "A/c 4321 deducted 1250.00 at Local Kirana",
                    timestampEpochMillis = 1_700_000_003_000L,
                ),
            )
        assertFalse(missingCurrency.isCaptured)
        assertNotNull(missingCurrency.rejectionReason)
        assertTrue(missingCurrency.numericCandidates.isNotEmpty())
    }

    @Test
    fun `wildcard glob matching stays strictly linear on adversarial inputs without backtracking`() {
        val longText = "a".repeat(50_000) + "b"
        val adversarialPattern = "*a*a*a*a*a*a*a*a*a*a*c"

        val startNanos = System.nanoTime()
        val matched = CustomSmsSenderMatcher.matchesWildcardLinear(text = longText, pattern = adversarialPattern)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        assertFalse(matched)
        assertTrue("Expected linear wildcard matching under 50ms, took ${elapsedMs}ms", elapsedMs < 50L)

        assertTrue(CustomSmsSenderMatcher.matchesWildcardLinear(text = "VM-APCOOP-S", pattern = "VM-*COOP*"))
        assertTrue(CustomSmsSenderMatcher.matchesWildcardLinear(text = "AX-LOCALBANK-T", pattern = "*BANK*"))
        assertFalse(CustomSmsSenderMatcher.matchesWildcardLinear(text = "AX-ICICI-S", pattern = "VM-HDFC*"))
    }

    @Test
    fun `custom rule parses regional co-op bank SMS with custom currency token and multi-number amount index`() {
        val sms =
            PassbookSmsRecord(
                smsId = "sms-coop-1",
                senderAddress = "AX-KARNCO-S",
                body = "Chit #204 A/c xx8812 settled 1845.50 PTS at Dairy Co-op. Avl Bal 12450.00 PTS",
                timestampEpochMillis = 1_700_000_100_000L,
            )

        // Built-in parser does not recognize custom "PTS" currency or "settled" verb
        val beforeDiagnostic = engine.diagnoseSms(sms)
        assertFalse(beforeDiagnostic.isCaptured)
        assertTrue(
            "Expected at least 2 numeric candidates, found ${beforeDiagnostic.numericCandidates}",
            beforeDiagnostic.numericCandidates.size >= 2,
        )

        val amountIdx =
            beforeDiagnostic.numericCandidates.indexOfFirst { it.parsedMinorUnits == 184_550L }
        assertTrue("Expected 1845.50 candidate in ${beforeDiagnostic.numericCandidates}", amountIdx >= 0)

        val rule =
            CustomSmsParserRule(
                ruleId = "rule-karnco",
                senderPattern = "KARNCO",
                senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                debitKeywords = listOf("settled"),
                customCurrencyTokens = listOf("PTS"),
                amountTokenIndex = amountIdx,
                accountKind = AccountKind.BANK_ACCOUNT,
                enabled = true,
            )

        val afterDiagnostic = engine.diagnoseSms(sms, overrideCustomRules = listOf(rule))
        assertTrue("Expected custom rule capture: $afterDiagnostic", afterDiagnostic.isCaptured)
        assertEquals(ExtractionMatchSource.CUSTOM_RULE, afterDiagnostic.matchSource)
        assertEquals("rule-karnco", afterDiagnostic.matchedCustomRuleId)

        val txn = requireNotNull(afterDiagnostic.transaction)
        assertEquals(184_550L, txn.amountPaise)
        assertEquals(TransactionDirection.DEBIT, txn.direction)
        assertEquals("8812", txn.last4)
        assertEquals(AccountKind.BANK_ACCOUNT, txn.accountKind)
    }

    @Test
    fun `custom rules NEVER bypass TRAI -P, OTP, phishing, or strict 4-digit account mask guards`() {
        val broadRule =
            CustomSmsParserRule(
                ruleId = "rule-broad",
                senderPattern = "*",
                senderMatchMode = CustomSmsSenderMatchMode.WILDCARD_GLOB,
                debitKeywords = listOf("debited", "spent", "paid", "settled"),
                creditKeywords = listOf("credited", "received"),
                enabled = true,
            )

        // 1. TRAI -P promotional sender must NEVER be captured by custom rules
        val traiPromo =
            engine.diagnoseSms(
                PassbookSmsRecord(
                    smsId = "sms-guard-trai",
                    senderAddress = "AD-FINAPP-P",
                    body = "Spent Rs 999.00 on instant loan promo! Click now",
                    timestampEpochMillis = 1_700_000_200_000L,
                ),
                overrideCustomRules = listOf(broadRule),
            )
        assertFalse(traiPromo.isCaptured)
        assertEquals(SmsExtractionRejectionReason.TRAI_PROMOTIONAL_SUFFIX, traiPromo.rejectionReason)

        // 2. OTP message must NEVER be captured by custom rules
        val otp =
            engine.diagnoseSms(
                PassbookSmsRecord(
                    smsId = "sms-guard-otp",
                    senderAddress = "VM-LOCALB-S",
                    body = "Your OTP is 654321 to complete Rs 1200.00 paid to Merchant",
                    timestampEpochMillis = 1_700_000_201_000L,
                ),
                overrideCustomRules = listOf(broadRule),
            )
        assertFalse(otp.isCaptured)
        assertEquals(SmsExtractionRejectionReason.OTP_CHALLENGE, otp.rejectionReason)

        // 3. Unmasked long digit sequence must still yield valid 4-digit mask (never 16-digit PAN)
        val longDigitsSms =
            engine.diagnoseSms(
                PassbookSmsRecord(
                    smsId = "sms-guard-mask",
                    senderAddress = "VM-COOPBK-S",
                    body = "Card 4532123456789012 settled Rs 350.00 at Store",
                    timestampEpochMillis = 1_700_000_202_000L,
                ),
                overrideCustomRules = listOf(broadRule),
            )
        val txn = longDigitsSms.transaction
        if (txn != null) {
            assertTrue(
                "last4 must be 4 digits or fallback 0000, got ${txn.last4}",
                txn.last4.length == 4 && txn.last4.all { it.isDigit() },
            )
        }
    }

    @Test
    fun `findUncapturedSenderGroups groups unparsed transactional senders and excludes OTP and TRAI -P`() {
        val corpus =
            listOf(
                PassbookSmsRecord(
                    smsId = "u1",
                    senderAddress = "VM-LOCALCO-S",
                    body = "Wallet settled 420.00 units at Local Store",
                    timestampEpochMillis = 1_700_000_300_000L,
                ),
                PassbookSmsRecord(
                    smsId = "u2",
                    senderAddress = "VM-LOCALCO-S",
                    body = "Wallet settled 180.00 units at Bakery",
                    timestampEpochMillis = 1_700_000_310_000L,
                ),
                PassbookSmsRecord(
                    smsId = "u-otp",
                    senderAddress = "VM-OTPAPP-S",
                    body = "Your OTP is 987654 for Rs 500.00 payment",
                    timestampEpochMillis = 1_700_000_320_000L,
                ),
                PassbookSmsRecord(
                    smsId = "u-promo",
                    senderAddress = "AD-PROMO1-P",
                    body = "Rs 5000.00 cashback offer! Apply today",
                    timestampEpochMillis = 1_700_000_330_000L,
                ),
            )

        val groups = engine.findUncapturedSenderGroups(corpus)
        assertEquals(1, groups.size)
        assertEquals("VM-LOCALCO-S", groups.first().displaySender)
        assertEquals(2, groups.first().messageCount)
        assertEquals("u2", groups.first().sampleSms.smsId)
    }

    @Test
    fun `setCustomSmsRules invalidates extraction cache and enables corpus backfill`() {
        val sms =
            PassbookSmsRecord(
                smsId = "sms-cache-1",
                senderAddress = "VM-COOPBK-S",
                body = "A/c xx5511 deducted 750.00 TOK at Metro Pass",
                timestampEpochMillis = 1_700_000_400_000L,
            )

        // First pass: unparsed, cached as null
        val before = engine.processCorpus(listOf(sms))
        assertTrue(before.allTransactions.isEmpty())
        assertTrue(engine.extractionCacheSize() > 0)

        // Register custom rule -> must invalidate cache and parse on next pass
        engine.setCustomSmsRules(
            listOf(
                CustomSmsParserRule(
                    ruleId = "rule-coop-tok",
                    senderPattern = "VM-COOPBK-S",
                    senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                    debitKeywords = listOf("deducted"),
                    customCurrencyTokens = listOf("TOK"),
                    enabled = true,
                ),
            ),
        )
        assertEquals(0, engine.extractionCacheSize())

        val after = engine.processCorpus(listOf(sms))
        assertEquals(1, after.allTransactions.size)
        assertEquals(75_000L, after.allTransactions.first().amountPaise)
        assertNull(after.allTransactions.first().rrn)
    }

    @Test
    fun `numeric scanner extracts currency-attached and colon-prefixed amounts`() {
        val inrAttached = NumericCandidateScanner.scan("Debited INR500 at Local Mart")
        assertEquals(1, inrAttached.size)
        assertEquals("500", inrAttached.first().rawText)
        assertEquals("inr", inrAttached.first().currencyToken)
        assertEquals("INR", inrAttached.first().currencyCode)
        assertEquals(50_000L, inrAttached.first().parsedMinorUnits)

        val rsAttached = NumericCandidateScanner.scan("Paid Rs1200 to Kirana")
        assertEquals(1, rsAttached.size)
        assertEquals("1200", rsAttached.first().rawText)
        assertEquals("rs", rsAttached.first().currencyToken)
        assertEquals("INR", rsAttached.first().currencyCode)
        assertEquals(120_000L, rsAttached.first().parsedMinorUnits)

        val usdAttached = NumericCandidateScanner.scan("Charged USD45.50 at CloudHost")
        assertEquals(1, usdAttached.size)
        assertEquals("45.50", usdAttached.first().rawText)
        assertEquals("usd", usdAttached.first().currencyToken)
        assertEquals("USD", usdAttached.first().currencyCode)
        assertEquals(4_550L, usdAttached.first().parsedMinorUnits)

        val inrColon = NumericCandidateScanner.scan("Spent INR:500 at Cafe")
        assertEquals(1, inrColon.size)
        assertEquals("500", inrColon.first().rawText)
        assertEquals("inr", inrColon.first().currencyToken)
        assertEquals("INR", inrColon.first().currencyCode)
        assertEquals(50_000L, inrColon.first().parsedMinorUnits)

        val amtColon = NumericCandidateScanner.scan("Amt:500 debited from wallet")
        assertEquals(1, amtColon.size)
        assertEquals("500", amtColon.first().rawText)
        assertNull(amtColon.first().currencyToken)
        assertNull(amtColon.first().currencyCode)
        assertEquals(50_000L, amtColon.first().parsedMinorUnits)

        val suffixAttached = NumericCandidateScanner.scan("Settled 500INR at Store")
        assertEquals(1, suffixAttached.size)
        assertEquals("500", suffixAttached.first().rawText)
        assertEquals("inr", suffixAttached.first().currencyToken)
        assertEquals("INR", suffixAttached.first().currencyCode)
        assertEquals(50_000L, suffixAttached.first().parsedMinorUnits)
    }

    @Test
    fun `numeric scanner and custom rules support custom attached currency tokens`() {
        val prefixCustom = NumericCandidateScanner.scan("Settled PTS500 at Dairy Co-op", listOf("PTS"))
        assertEquals(1, prefixCustom.size)
        assertEquals("500", prefixCustom.first().rawText)
        assertEquals("pts", prefixCustom.first().currencyToken)
        assertEquals("PTS", prefixCustom.first().currencyCode)
        assertEquals(50_000L, prefixCustom.first().parsedMinorUnits)

        val suffixCustom = NumericCandidateScanner.scan("Settled 750.50TOK at Metro Pass", listOf("TOK"))
        assertEquals(1, suffixCustom.size)
        assertEquals("750.50", suffixCustom.first().rawText)
        assertEquals("tok", suffixCustom.first().currencyToken)
        assertEquals("TOK", suffixCustom.first().currencyCode)
        assertEquals(75_050L, suffixCustom.first().parsedMinorUnits)

        val sms =
            PassbookSmsRecord(
                smsId = "sms-attached-custom",
                senderAddress = "AX-KARNCO-S",
                body = "A/c XX1234 settled PTS:500 at Dairy Co-op at 14:30",
                timestampEpochMillis = 1_700_000_500_000L,
            )
        val rule =
            CustomSmsParserRule(
                ruleId = "rule-karnco-attached",
                senderPattern = "KARNCO",
                senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                debitKeywords = listOf("settled"),
                customCurrencyTokens = listOf("PTS"),
                accountKind = AccountKind.BANK_ACCOUNT,
                enabled = true,
            )

        val diagnostic = engine.diagnoseSms(sms, overrideCustomRules = listOf(rule))
        assertTrue("Expected custom rule capture: $diagnostic", diagnostic.isCaptured)
        assertEquals(ExtractionMatchSource.CUSTOM_RULE, diagnostic.matchSource)
        assertEquals(1, diagnostic.numericCandidates.size)
        val txn = requireNotNull(diagnostic.transaction)
        assertEquals(50_000L, txn.amountPaise)
        assertEquals("PTS", txn.currencyCode)
        assertEquals(TransactionDirection.DEBIT, txn.direction)
    }

    @Test
    fun `numeric scanner still skips timestamps masked accounts and alphanumeric or mixed tokens`() {
        val rejectedSamples =
            listOf(
                "14:30",
                "09:45:12",
                "XX1234",
                "TXN1234",
                "1234ABC",
                "Rs 1234ABC",
                "TXN1234 INR",
                "INR500ABC",
                "ORDERS1234",
            )
        for (sample in rejectedSamples) {
            val candidates = NumericCandidateScanner.scan("Alert $sample at Store")
            assertTrue("Expected no numeric candidates for '$sample', found $candidates", candidates.isEmpty())
        }
    }
}
