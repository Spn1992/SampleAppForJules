package com.mysmsapp.privatesms.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SettledPassbookModelsTest {

    @Test
    fun `extractSafeLast4 and requireMaskedLast4 strictly reject unmasked account and card numbers`() {
        assertEquals("1234", SettledMaskGuard.extractSafeLast4("50100099881234"))
        assertEquals("9012", SettledMaskGuard.extractSafeLast4("4321876509879012"))
        assertEquals("4411", SettledMaskGuard.requireMaskedLast4("4411"))

        assertThrows(IllegalArgumentException::class.java) {
            SettledMaskGuard.requireMaskedLast4("4321876509879012")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SettledMaskGuard.requireMaskedLast4("50100099881234")
        }
    }

    @Test
    fun `normalizeVpaHandle preserves 4-digit suffixes while scrubbing embedded full card PANs`() {
        assertEquals("sbicard.9012@sbi", SettledMaskGuard.normalizeVpaHandle("SBICARD.9012@SBI."))
        assertEquals("paytmaddmoney@paytm", SettledMaskGuard.normalizeVpaHandle("  PaytmAddMoney@Paytm "))
        assertEquals(
            "ccpay.xx9012@icici",
            SettledMaskGuard.normalizeVpaHandle("CCPAY.4321876509879012@ICICI"),
        )
    }

    @Test
    fun `PassbookTagRule enforces normalized VPA and strictly 4-digit card last4 constraints`() {
        val vpaRule = PassbookTagRule.createVpaRule(
            vpaHandle = "SBICARD.9012@SBI",
            action = PassbookTagRuleAction.MARK_AS_TRANSFER,
            nowEpochMillis = 1_764_000_000_000L,
        )
        assertEquals("vpa:sbicard.9012@sbi", vpaRule.ruleKey)
        assertEquals("sbicard.9012@sbi", vpaRule.normalizedPattern)

        val cardRule = PassbookTagRule.createCardLast4Rule(
            last4 = "9012",
            action = PassbookTagRuleAction.LINK_RUPAY_CARD,
            targetInstitutionLabel = "SBI RuPay Card",
            nowEpochMillis = 1_764_000_000_000L,
        )
        assertEquals("last4:9012", cardRule.ruleKey)

        assertThrows(IllegalArgumentException::class.java) {
            PassbookTagRule.createCardLast4Rule(
                last4 = "4321876509879012",
                action = PassbookTagRuleAction.LINK_RUPAY_CARD,
                nowEpochMillis = 1_764_000_000_000L,
            )
        }
    }
}
