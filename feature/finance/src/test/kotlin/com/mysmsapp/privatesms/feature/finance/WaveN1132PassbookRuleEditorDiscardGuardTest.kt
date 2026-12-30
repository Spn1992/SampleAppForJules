package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN1132PassbookRuleEditorDiscardGuardTest {
    @Test
    fun `merchant rule dirty check returns false when editor is closed`() {
        val dirtyDraft =
            MerchantRuleDraftState(
                pattern = "Uber",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                renameTo = "Uber Rides",
                tagsInput = "Work",
                excludeFromSpend = true,
            )

        assertFalse(
            hasUnsavedMerchantRuleChanges(
                isEditorOpen = false,
                draft = dirtyDraft,
                editingOriginal = null,
            ),
        )
    }

    @Test
    fun `new merchant rule dirty check stays clean for defaults and detects each field change`() {
        assertFalse(
            hasUnsavedMerchantRuleChanges(
                isEditorOpen = true,
                draft = MerchantRuleDraftState(pattern = "   ", renameTo = "  ", tagsInput = " "),
                editingOriginal = null,
            ),
        )

        val dirtyVariants =
            listOf(
                MerchantRuleDraftState(pattern = "uber"),
                MerchantRuleDraftState(matchMode = PassbookMerchantRuleMatchMode.EXACT),
                MerchantRuleDraftState(categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)),
                MerchantRuleDraftState(renameTo = "Uber"),
                MerchantRuleDraftState(tagsInput = "Work"),
                MerchantRuleDraftState(excludeFromSpend = true),
            )

        dirtyVariants.forEach { draft ->
            assertTrue(
                "Expected draft $draft to be dirty",
                hasUnsavedMerchantRuleChanges(
                    isEditorOpen = true,
                    draft = draft,
                    editingOriginal = null,
                ),
            )
        }
    }

    @Test
    fun `existing merchant rule dirty check compares all fields and resets cleanly when reverted`() {
        val original =
            PassbookMerchantRuleEntry(
                pattern = "swiggyinstamart",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                displayLabel = "Swiggy Instamart",
                renameMerchantTo = "Swiggy",
                tagsToAdd = listOf("Home", "Essentials"),
                excludeFromSpend = false,
            )
        val cleanDraft =
            MerchantRuleDraftState(
                pattern = " Swiggy Instamart ",
                matchMode = PassbookMerchantRuleMatchMode.EXACT,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                renameTo = " Swiggy ",
                tagsInput = " Home, Essentials ",
                excludeFromSpend = false,
            )

        assertFalse(hasUnsavedMerchantRuleChanges(true, cleanDraft, original))

        val dirtyVariants =
            listOf(
                cleanDraft.copy(pattern = "Swiggy"),
                cleanDraft.copy(matchMode = PassbookMerchantRuleMatchMode.CONTAINS),
                cleanDraft.copy(categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)),
                cleanDraft.copy(renameTo = "Instamart"),
                cleanDraft.copy(tagsInput = "Home"),
                cleanDraft.copy(excludeFromSpend = true),
            )

        dirtyVariants.forEach { draft ->
            assertTrue(
                "Expected modified existing merchant draft $draft to be dirty",
                hasUnsavedMerchantRuleChanges(true, draft, original),
            )
        }
    }

    @Test
    fun `custom sms rule dirty check returns false when builder is closed`() {
        val dirtyDraft =
            CustomSmsRuleDraftState(
                senderPattern = "AX-KARNCO-S",
                matchMode = CustomSmsSenderMatchMode.EXACT,
                debitKeywords = "settled",
                creditKeywords = "refunded",
                currencyTokens = "PTS",
                amountTokenIndex = 1,
                accountKind = AccountKind.BANK_ACCOUNT,
                sampleSender = "AX-KARNCO-S",
                sampleBody = "Settled 100 PTS",
            )

        assertFalse(
            hasUnsavedCustomSmsRuleChanges(
                isBuilderOpen = false,
                draft = dirtyDraft,
                existingRule = null,
            ),
        )
    }

    @Test
    fun `new custom sms rule dirty check stays clean for defaults and detects each field change`() {
        assertFalse(
            hasUnsavedCustomSmsRuleChanges(
                isBuilderOpen = true,
                draft =
                    CustomSmsRuleDraftState(
                        senderPattern = "  ",
                        debitKeywords = " $DEFAULT_CUSTOM_SMS_DEBIT_KEYWORDS ",
                        creditKeywords = " $DEFAULT_CUSTOM_SMS_CREDIT_KEYWORDS ",
                        currencyTokens = " ",
                        sampleSender = " ",
                        sampleBody = " ",
                    ),
                existingRule = null,
            ),
        )

        val dirtyVariants =
            listOf(
                CustomSmsRuleDraftState(senderPattern = "AX-KARNCO-S"),
                CustomSmsRuleDraftState(matchMode = CustomSmsSenderMatchMode.EXACT),
                CustomSmsRuleDraftState(debitKeywords = "settled"),
                CustomSmsRuleDraftState(creditKeywords = "refunded"),
                CustomSmsRuleDraftState(currencyTokens = "PTS"),
                CustomSmsRuleDraftState(amountTokenIndex = 0),
                CustomSmsRuleDraftState(accountKind = AccountKind.CREDIT_CARD),
                CustomSmsRuleDraftState(sampleSender = "AX-KARNCO-S"),
                CustomSmsRuleDraftState(sampleBody = "Settled 100 PTS"),
            )

        dirtyVariants.forEach { draft ->
            assertTrue(
                "Expected new custom SMS draft $draft to be dirty",
                hasUnsavedCustomSmsRuleChanges(true, draft, null),
            )
        }
    }

    @Test
    fun `existing custom sms rule dirty check compares all nine fields`() {
        val existing =
            CustomSmsParserRule(
                ruleId = "rule-1",
                senderPattern = "AX-KARNCO-S",
                senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                debitKeywords = listOf("settled", "debited"),
                creditKeywords = listOf("credited"),
                customCurrencyTokens = listOf("PTS"),
                amountTokenIndex = 1,
                accountKind = AccountKind.BANK_ACCOUNT,
            )
        val cleanDraft =
            CustomSmsRuleDraftState(
                senderPattern = " AX-KARNCO-S ",
                matchMode = CustomSmsSenderMatchMode.EXACT,
                debitKeywords = "settled, debited",
                creditKeywords = "credited",
                currencyTokens = "PTS",
                amountTokenIndex = 1,
                accountKind = AccountKind.BANK_ACCOUNT,
                sampleSender = "AX-KARNCO-S",
                sampleBody = "",
            )

        assertFalse(hasUnsavedCustomSmsRuleChanges(true, cleanDraft, existing))

        val dirtyVariants =
            listOf(
                cleanDraft.copy(senderPattern = "AX-OTHER-S"),
                cleanDraft.copy(matchMode = CustomSmsSenderMatchMode.SUBSTRING),
                cleanDraft.copy(debitKeywords = "settled"),
                cleanDraft.copy(creditKeywords = "received"),
                cleanDraft.copy(currencyTokens = "INR"),
                cleanDraft.copy(amountTokenIndex = 0),
                cleanDraft.copy(accountKind = AccountKind.WALLET),
                cleanDraft.copy(sampleSender = "AX-DIFFERENT-S"),
                cleanDraft.copy(sampleBody = "Settled 500 PTS"),
            )

        dirtyVariants.forEach { draft ->
            assertTrue(
                "Expected modified custom SMS draft $draft to be dirty",
                hasUnsavedCustomSmsRuleChanges(true, draft, existing),
            )
        }
    }
}
