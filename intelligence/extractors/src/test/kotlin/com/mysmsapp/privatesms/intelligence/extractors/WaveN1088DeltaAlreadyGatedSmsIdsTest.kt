package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN1088DeltaAlreadyGatedSmsIdsTest {
    @Test
    fun `extractDeltaCandidates honors per-ID alreadyGatedSmsIds and enforces safety guards on custom-rule candidates`() {
        val gateCheckedSmsIds = mutableListOf<String>()
        val engine =
            object : PassbookLedgerEngine() {
                override fun onScorerPassbookGateCheck(sms: PassbookSmsRecord) {
                    gateCheckedSmsIds += sms.smsId
                }
            }
        engine.setCustomSmsRules(
            listOf(
                CustomSmsParserRule(
                    ruleId = "rule-regional-coop",
                    senderPattern = "COOPBK",
                    senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                    debitKeywords = listOf("deducted"),
                    customCurrencyTokens = listOf("COOP"),
                    accountKind = AccountKind.BANK_ACCOUNT,
                    enabled = true,
                ),
            ),
        )

        val extraction =
            engine.extractDeltaCandidates(
                newMessages = buildSampleRecords(baseTime = 1_795_000_000_000L),
                alreadyGated = false,
                alreadyGatedSmsIds = setOf("sms:builtin-1"),
            )

        assertFalse("Built-in gated SMS must skip redundant scorer gate", "sms:builtin-1" in gateCheckedSmsIds)
        assertTrue("Custom-rule candidate must undergo scorer gate", "sms:custom-valid" in gateCheckedSmsIds)
        assertTrue("Custom-rule OTP candidate must undergo scorer gate", "sms:custom-otp" in gateCheckedSmsIds)
        assertTrue("Custom-rule promo candidate must undergo scorer gate", "sms:custom-promo" in gateCheckedSmsIds)
        assertTrue("Custom-rule phishing candidate must undergo scorer gate", "sms:custom-phish" in gateCheckedSmsIds)

        assertEquals(
            setOf("sms:builtin-1", "sms:custom-valid"),
            extraction.extractedTransactions.map { it.sourceSmsId }.toSet(),
        )
    }

    private fun buildSampleRecords(baseTime: Long): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "sms:builtin-1",
                senderAddress = "AX-HDFCBK-S",
                body = "INR 500.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. UPI Ref 634011229101.",
                timestampEpochMillis = baseTime + 1_000L,
            ),
            PassbookSmsRecord(
                smsId = "sms:custom-valid",
                senderAddress = "VM-COOPBK-S",
                body = "A/c 4321 deducted COOP 1250.00 at Local Kirana on 01-Nov",
                timestampEpochMillis = baseTime + 2_000L,
            ),
            PassbookSmsRecord(
                smsId = "sms:custom-otp",
                senderAddress = "VM-COOPBK-S",
                body = "482910 is your OTP to authorize A/c 4321 deducted COOP 1250.00. Do not share.",
                timestampEpochMillis = baseTime + 3_000L,
            ),
            PassbookSmsRecord(
                smsId = "sms:custom-promo",
                senderAddress = "AD-COOPBK-P",
                body = "A/c 4321 deducted COOP 999.00 festive cashback offer!",
                timestampEpochMillis = baseTime + 4_000L,
            ),
            PassbookSmsRecord(
                smsId = "sms:custom-phish",
                senderAddress = "AD-COOPBK-P",
                body = "739104 is your OTP. A/c 4321 deducted COOP 800.00. Rs 25,000 debited from A/c XX1234.",
                timestampEpochMillis = baseTime + 5_000L,
            ),
        )
}
