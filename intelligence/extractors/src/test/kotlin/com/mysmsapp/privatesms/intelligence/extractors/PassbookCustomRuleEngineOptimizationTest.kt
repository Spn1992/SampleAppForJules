package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("LongMethod")
class PassbookCustomRuleEngineOptimizationTest {
    private class SpyPassbookLedgerEngine : PassbookLedgerEngine() {
        val scorerCheckedSmsIds = mutableListOf<String>()
        var clearExtractionCacheCalls: Int = 0
            private set

        override fun onScorerPassbookGateCheck(sms: PassbookSmsRecord) {
            scorerCheckedSmsIds += sms.smsId
        }

        override fun clearExtractionCache() {
            clearExtractionCacheCalls += 1
            super.clearExtractionCache()
        }
    }

    @Test
    fun `findUncapturedSenderGroups produces identical results for pre-sorted and unsorted inputs`() {
        val engine = PassbookLedgerEngine()
        val baseTime = 1_763_000_000_000L
        val messagesDesc =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms:10",
                    senderAddress = "VM-LOCALB-S",
                    body = "A/c 4321 settled 1200.00 at Local Mart",
                    timestampEpochMillis = baseTime + 10_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms:9",
                    senderAddress = "VM-COOPBK-S",
                    body = "A/c 9012 settled 850.00 at Bakery",
                    timestampEpochMillis = baseTime + 9_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms:8",
                    senderAddress = "VM-LOCALB-S",
                    body = "A/c 4321 settled 450.00 at Pharmacy",
                    timestampEpochMillis = baseTime + 8_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms:7",
                    senderAddress = "AD-HDFCBK-T",
                    body = "INR 500.00 debited from A/c XX1234 at Coffee Shop",
                    timestampEpochMillis = baseTime + 7_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms:6",
                    senderAddress = "VM-OLDCOOP-S",
                    body = "A/c 7788 settled 2100.00 at Grocer",
                    timestampEpochMillis = baseTime + 6_000L,
                ),
            )
        val unsorted = listOf(messagesDesc[2], messagesDesc[4], messagesDesc[0], messagesDesc[3], messagesDesc[1])

        val fromUnsorted =
            engine.findUncapturedSenderGroups(
                messages = unsorted,
                limit = 10,
                maxScanMessages = 4,
                isPreSortedDescending = false,
            )
        val fromPreSorted =
            engine.findUncapturedSenderGroups(
                messages = messagesDesc,
                limit = 10,
                maxScanMessages = 4,
                isPreSortedDescending = true,
            )

        assertEquals(fromUnsorted, fromPreSorted)
        assertTrue(fromPreSorted.isNotEmpty())
        assertEquals("LOCALB", fromPreSorted.first().senderKey)
        assertEquals(2, fromPreSorted.first().messageCount)
    }

    @Test
    fun `alreadyGatedSmsIds skips scorer for financial messages while still gating custom-rule candidates`() {
        val engine = SpyPassbookLedgerEngine()
        val rule =
            CustomSmsParserRule(
                ruleId = "rule-localb",
                senderPattern = "LOCALB",
                senderMatchMode = CustomSmsSenderMatchMode.SUBSTRING,
                debitKeywords = listOf("settled"),
                customCurrencyTokens = listOf("INR"),
                accountKind = AccountKind.BANK_ACCOUNT,
                enabled = true,
            )
        engine.setCustomSmsRules(listOf(rule))
        val baseTime = 1_763_100_000_000L

        val financialMsg =
            PassbookSmsRecord(
                smsId = "sms:fin-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs. 500.00 debited from HDFC Bank A/c XX1234 on 15-Nov-26 at Metro Store",
                timestampEpochMillis = baseTime + 1_000L,
            )
        val customCandidate =
            PassbookSmsRecord(
                smsId = "sms:custom-1",
                senderAddress = "VM-LOCALB-S",
                body = "A/c XX4321 settled INR 1,250.00 at Local Grocer",
                timestampEpochMillis = baseTime + 2_000L,
            )
        val customTraiPromo =
            PassbookSmsRecord(
                smsId = "sms:custom-promo",
                senderAddress = "VM-LOCALB-P",
                body = "A/c XX4321 settled INR 999.00 offer",
                timestampEpochMillis = baseTime + 3_000L,
            )
        val customOtp =
            PassbookSmsRecord(
                smsId = "sms:custom-otp",
                senderAddress = "VM-LOCALB-S",
                body = "Your OTP is 482910 to approve settled INR 400.00. Do not share.",
                timestampEpochMillis = baseTime + 4_000L,
            )

        val summary =
            engine.processCorpus(
                messages = listOf(financialMsg, customCandidate, customTraiPromo, customOtp),
                alreadyGated = false,
                alreadyGatedSmsIds = setOf(financialMsg.smsId),
            )

        assertFalse(
            "Pre-gated financial SMS must not be re-scored",
            financialMsg.smsId in engine.scorerCheckedSmsIds,
        )
        assertEquals(
            setOf(customCandidate.smsId, customTraiPromo.smsId, customOtp.smsId),
            engine.scorerCheckedSmsIds.toSet(),
        )
        assertEquals(3, engine.scorerCheckedSmsIds.size)
        val extractedSourceIds = summary.allTransactions.map { it.sourceSmsId }.toSet()
        assertTrue(financialMsg.smsId in extractedSourceIds)
        assertTrue(customCandidate.smsId in extractedSourceIds)
        assertFalse("TRAI -P promotional SMS must remain excluded", customTraiPromo.smsId in extractedSourceIds)
        assertFalse("OTP SMS must remain excluded", customOtp.smsId in extractedSourceIds)
    }

    @Test
    fun `extractionCache isolates alreadyGated=true and alreadyGated=false entries`() {
        val engine = SpyPassbookLedgerEngine()
        val otpLikeFinancialSms =
            PassbookSmsRecord(
                smsId = "sms:ambiguous-1",
                senderAddress = "AD-HDFCBK-P",
                body = "Rs. 750.00 debited from HDFC Bank A/c XX1234 at Store",
                timestampEpochMillis = 1_763_200_000_000L,
            )

        val ungatedSummary =
            engine.processCorpus(
                messages = listOf(otpLikeFinancialSms),
                alreadyGated = false,
            )
        val gatedSummary =
            engine.processCorpus(
                messages = listOf(otpLikeFinancialSms),
                alreadyGated = false,
                alreadyGatedSmsIds = setOf(otpLikeFinancialSms.smsId),
            )

        assertTrue(ungatedSummary.allTransactions.isEmpty())
        assertEquals(2, engine.extractionCacheSize())
        assertTrue(gatedSummary.allTransactions.isEmpty())
    }

    @Test
    fun `setCustomSmsRules is idempotent and skips cache clear when effective enabled rules are unchanged`() {
        val engine = SpyPassbookLedgerEngine()
        val sampleSms =
            PassbookSmsRecord(
                smsId = "sms:cache-1",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs. 300.00 debited from HDFC Bank A/c XX1234 at Cafe",
                timestampEpochMillis = 1_763_300_000_000L,
            )
        engine.processCorpus(listOf(sampleSms), alreadyGated = true)
        assertEquals(1, engine.extractionCacheSize())

        // Empty -> empty is a no-op
        engine.setCustomSmsRules(emptyList())
        assertEquals(0, engine.clearExtractionCacheCalls)
        assertEquals(1, engine.extractionCacheSize())

        // Adding only a disabled rule is a no-op
        val disabledRule =
            CustomSmsParserRule(
                ruleId = "rule-disabled",
                senderPattern = "COOPBK",
                senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                debitKeywords = listOf("settled"),
                enabled = false,
            )
        engine.setCustomSmsRules(listOf(disabledRule))
        assertEquals(0, engine.clearExtractionCacheCalls)
        assertEquals(1, engine.extractionCacheSize())

        // Adding an enabled rule clears cache exactly once
        val enabledRuleV1 =
            CustomSmsParserRule(
                ruleId = "rule-1",
                senderPattern = "LOCALB",
                senderMatchMode = CustomSmsSenderMatchMode.SUBSTRING,
                debitKeywords = listOf("settled"),
                enabled = true,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            )
        engine.setCustomSmsRules(listOf(enabledRuleV1))
        assertEquals(1, engine.clearExtractionCacheCalls)
        assertEquals(0, engine.extractionCacheSize())

        // Re-populate cache, then re-deliver identical enabled rule with different timestamps + extra disabled rule
        engine.processCorpus(listOf(sampleSms), alreadyGated = true)
        assertEquals(1, engine.extractionCacheSize())
        engine.setCustomSmsRules(
            listOf(
                enabledRuleV1.copy(
                    senderPattern = "  localb  ",
                    debitKeywords = listOf("SETTLED"),
                    createdAtEpochMillis = 9_999L,
                    updatedAtEpochMillis = 9_999L,
                ),
                disabledRule,
            ),
        )
        assertEquals(1, engine.clearExtractionCacheCalls)
        assertEquals(1, engine.extractionCacheSize())

        // Mutating an extraction field clears cache again
        engine.setCustomSmsRules(
            listOf(enabledRuleV1.copy(debitKeywords = listOf("settled", "paid"))),
        )
        assertEquals(2, engine.clearExtractionCacheCalls)
        assertEquals(0, engine.extractionCacheSize())
    }
}
