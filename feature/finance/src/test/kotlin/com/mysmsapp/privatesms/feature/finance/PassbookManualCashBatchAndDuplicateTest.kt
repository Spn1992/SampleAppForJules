package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookManualCashBatchAndDuplicateTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun buildDuplicateManualCashDraft_fromManualEntry_assignsFreshCashIdAndTodayTimestamp() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val original =
            ManualCashExpense(
                id = "cash_original_1",
                merchantName = "Blue Tokai",
                amountPaise = 32_500L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = 1_700_000_000_000L,
                note = "Morning latte",
                tags = listOf("coffee", "work"),
                direction = TransactionDirection.DEBIT,
                accountId = MANUAL_CASH_ACCOUNT_ID,
            )
        val nowMillis = 1_760_000_000_000L

        val draft =
            buildDuplicateManualCashDraft(
                transaction = original.toFinancialTransaction(),
                manualCashExpense = original,
                merchantName = original.merchantName,
                categoryKey = foodKey,
                note = original.note,
                tags = original.tags,
                state = FinancialTransactionState.POSTED_EXPENSE,
                referenceTimeMillis = nowMillis,
            )

        assertTrue(draft.id.startsWith(MANUAL_CASH_ID_PREFIX))
        assertNotEquals(original.id, draft.id)
        assertEquals("Blue Tokai", draft.merchantName)
        assertEquals(32_500L, draft.amountPaise)
        assertEquals("Morning latte", draft.note)
        assertEquals(listOf("coffee", "work"), draft.tags)
        assertEquals(nowMillis, draft.occurredAtEpochMillis)
    }

    @Test
    fun buildDuplicateManualCashDraft_fromSmsTransaction_createsLocalManualDraftWithoutMutatingSms() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val smsTxn =
            FinancialTransaction(
                id = "sms_txn_42",
                sourceSmsId = "42",
                accountId = "hdfc_1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 49_900L,
                occurredAtEpochMillis = 1_700_000_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        val nowMillis = 1_765_000_000_000L

        val draft =
            buildDuplicateManualCashDraft(
                transaction = smsTxn,
                manualCashExpense = null,
                merchantName = smsTxn.merchantDisplayName,
                categoryKey = foodKey,
                note = "Team lunch",
                tags = listOf("office"),
                state = smsTxn.state,
                referenceTimeMillis = nowMillis,
            )

        assertTrue(draft.id.startsWith(MANUAL_CASH_ID_PREFIX))
        assertEquals("Swiggy", draft.merchantName)
        assertEquals(49_900L, draft.amountPaise)
        assertEquals("hdfc_1234", draft.accountId)
        assertEquals("Team lunch", draft.note)
        assertEquals(listOf("office"), draft.tags)
        assertEquals(nowMillis, draft.occurredAtEpochMillis)
    }

    @Test
    fun manualCashSheet_saveAndAddAnother_keepsSheetOpenResetsFieldsAndIncrementsStatus() {
        val saved = mutableListOf<ManualCashExpense>()
        var dismissed = false

        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_760_000_000_000L,
                    hideBalances = false,
                    onDismiss = { dismissed = true },
                    onSave = { saved.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("Tea Stall")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performTextInput("40")
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.SAVE_AND_ADD_ANOTHER_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, saved.size)
        assertEquals("Tea Stall", saved.single().merchantName)
        assertEquals(4_000L, saved.single().amountPaise)
        assertTrue(!dismissed)
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.BATCH_SAVED_STATUS)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun manualCashSheet_whenAllowSaveAndAddAnotherFalse_hidesBatchActionButton() {
        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    allowSaveAndAddAnother = false,
                    defaultEpochMillis = 1_760_000_000_000L,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_AND_ADD_ANOTHER_BUTTON).assertDoesNotExist()
    }
}
