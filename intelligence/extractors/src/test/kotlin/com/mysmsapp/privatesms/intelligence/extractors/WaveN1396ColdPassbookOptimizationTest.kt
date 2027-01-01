package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN1396ColdPassbookOptimizationTest {
    private val extractor = IndianFinancialSmsExtractor()

    @Test
    fun `non-currency SMS short-circuits before JointSmsScorer unless a custom rule sender matches`() {
        val scorerCheckedIds = mutableListOf<String>()
        val engine =
            object : PassbookLedgerEngine() {
                override fun onScorerPassbookGateCheck(sms: PassbookSmsRecord) {
                    scorerCheckedIds += sms.smsId
                }
            }
        val baseTime = 1_765_000_000_000L
        val nonCurrencySms =
            PassbookSmsRecord(
                smsId = "sms:no-currency",
                senderAddress = "AX-HDFCBK-S",
                body = "Your e-statement email preference has been updated successfully.",
                timestampEpochMillis = baseTime,
            )
        val currencySms =
            PassbookSmsRecord(
                smsId = "sms:with-currency",
                senderAddress = "AD-HDFCBK-T",
                body = "INR 500.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI. Ref 634011223399.",
                timestampEpochMillis = baseTime + 1_000L,
            )

        val summary = engine.processCorpus(listOf(nonCurrencySms, currencySms), alreadyGated = false)
        assertFalse("Non-currency SMS should skip JointSmsScorer", nonCurrencySms.smsId in scorerCheckedIds)
        assertTrue("Currency SMS should still undergo JointSmsScorer", currencySms.smsId in scorerCheckedIds)
        assertEquals(1, summary.allTransactions.size)
        assertEquals(2, engine.extractionCacheSize())

        // With an active custom rule matching COOPBK, custom-currency SMS must still undergo scorer gate
        engine.setCustomSmsRules(
            listOf(
                CustomSmsParserRule(
                    ruleId = "rule-coop",
                    senderPattern = "COOPBK",
                    senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                    debitKeywords = listOf("settled"),
                    customCurrencyTokens = listOf("COOP"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                ),
            ),
        )
        scorerCheckedIds.clear()
        val customCurrencySms =
            PassbookSmsRecord(
                smsId = "sms:custom-coop",
                senderAddress = "VM-COOPBK-S",
                body = "A/c 4321 settled COOP 900.00 at Local Mart",
                timestampEpochMillis = baseTime + 2_000L,
            )
        val customSummary = engine.processCorpus(listOf(nonCurrencySms, customCurrencySms), alreadyGated = false)
        assertFalse("Unmatched non-currency SMS should still skip scorer", nonCurrencySms.smsId in scorerCheckedIds)
        assertTrue("Custom-rule sender SMS must still undergo scorer gate", customCurrencySms.smsId in scorerCheckedIds)
        assertEquals(1, customSummary.allTransactions.size)
    }

    @Test
    fun `single-pass bitmask scanner preserves ASCII word-boundary semantics`() {
        val baseTime = 1_765_100_000_000L
        // "undebited", "prepaid", "present", "accredited" must NOT trigger debit/credit word-boundary signals
        assertNull(
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "wb-undebited",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Your prepaid plan worth Rs. 299.00 is present and undebited on your profile.",
                    timestampEpochMillis = baseTime,
                ),
            ),
        )
        // "desktop" contains "otp" as substring but must NOT be rejected as an OTP challenge
        val desktopSpend =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "wb-desktop",
                    senderAddress = "AD-HDFCBK-T",
                    body = "INR 1,499.00 debited from HDFC Bank A/c XX4821 at Desktop World for order 482910.",
                    timestampEpochMillis = baseTime + 1_000L,
                ),
            )
        assertNotNull("Substring 'otp' inside 'desktop' must not trigger OTP rejection", desktopSpend)
        assertEquals(149_900L, desktopSpend!!.amountPaise)

        // "used for" phrase triggers debit verb whereas "unused for" does not
        val usedForSpend =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "wb-used-for",
                    senderAddress = "AD-HDFCBK-T",
                    body = "HDFC Bank Credit Card XX4821 used for INR 2,500.00 at Amazon India.",
                    timestampEpochMillis = baseTime + 2_000L,
                ),
            )
        assertNotNull(usedForSpend)
        assertEquals(250_000L, usedForSpend!!.amountPaise)

        assertNull(
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "wb-unused-for",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Voucher worth INR 500.00 remains unused for 30 days.",
                    timestampEpochMillis = baseTime + 3_000L,
                ),
            ),
        )
    }

    @Test
    fun `digit-free merchant candidates are accepted while card and account last4 destinations are filtered`() {
        val baseTime = 1_765_200_000_000L
        val digitFreeMerchant =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "merch-alpha",
                    senderAddress = "AD-HDFCBK-T",
                    body = "INR 850.00 debited from HDFC Bank A/c XX1234 to Blue Tokai Coffee via UPI. Ref 634011223401.",
                    timestampEpochMillis = baseTime,
                ),
            )
        assertNotNull(digitFreeMerchant)
        assertEquals("Blue Tokai Coffee", digitFreeMerchant!!.merchantRaw)

        val cardDestinationSkipped =
            extractor.extract(
                PassbookSmsRecord(
                    smsId = "merch-card-last4",
                    senderAddress = "AD-HDFCBK-T",
                    body = "INR 1,200.00 debited from HDFC Bank A/c XX1234 to card ending 9876; spent at Zomato Media",
                    timestampEpochMillis = baseTime + 1_000L,
                ),
            )
        assertNotNull(cardDestinationSkipped)
        assertEquals("Zomato Media", cardDestinationSkipped!!.merchantRaw)
    }
}
