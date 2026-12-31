package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1151PassbookIouActionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `PassbookIouCounterpartySheet confirmation-gates Settle All and invokes Remind and Share callbacks`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-ui-1",
                    counterpartyName = "Rahul Sharma",
                    normalizedCounterpartyKey = "rahul sharma",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 120_000L,
                    currencyCode = "INR",
                    note = "Trip split 123456789012",
                ),
            )
        val counterparty = PassbookIouCalculator.evaluateLedger(entries, emptyList()).counterparties.single()
        var settledPair: Pair<String, String>? = null
        var reminderDraft: String? = null
        var sharedSummary: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookIouCounterpartySheet(
                    counterparty = counterparty,
                    hideBalances = false,
                    onDismiss = {},
                    onEditEntry = {},
                    onOpenSettlement = {},
                    onSettleAll = { key, currency -> settledPair = key to currency },
                    onRemindViaSms = { draft -> reminderDraft = draft },
                    onShareSummary = { text ->
                        sharedSummary = text
                        ActivityLaunchResult.LaunchedPrimary
                    },
                )
            }
        }

        // Open Settle All dialog, cancel first -> callback must not fire
        composeRule
            .onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_BUTTON)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertNull(settledPair)

        // Open Settle All dialog and confirm -> callback fires with (key, currency)
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("rahul sharma" to "INR", settledPair)

        // Remind via SMS emits pre-filled redacted draft body
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_REMIND_SMS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertNotNull(reminderDraft)
        assertTrue(reminderDraft!!.contains("Rahul Sharma"))
        assertTrue(reminderDraft!!.contains("₹1,200"))

        // Share summary emits redacted plain-text summary
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_SUMMARY_BUTTON).performClick()
        composeRule.waitForIdle()
        assertNotNull(sharedSummary)
        assertTrue(sharedSummary!!.contains("₹1,200"))
        assertFalse(sharedSummary!!.contains("123456789012"))
    }

    @Test
    fun `PassbookIouCounterpartySheet disables Settle All when no open entries remain`() {
        val settledEntry =
            PassbookIouEntry(
                iouId = "iou-ui-settled",
                counterpartyName = "Priya",
                normalizedCounterpartyKey = "priya",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 50_000L,
                settlementStatus = PassbookIouStatus.SETTLED,
            )
        val counterparty = PassbookIouCalculator.evaluateLedger(listOf(settledEntry), emptyList()).counterparties.single()

        composeRule.setContent {
            MySmsTheme {
                PassbookIouCounterpartySheet(
                    counterparty = counterparty,
                    hideBalances = false,
                    onDismiss = {},
                    onEditEntry = {},
                    onOpenSettlement = {},
                    onSettleAll = { _, _ -> },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_BUTTON)
            .assertIsNotEnabled()
    }

    @Test
    fun `PassbookTransactionIouSection and PassbookSplitBillSheet invoke Share split summary callbacks`() {
        val entry =
            PassbookIouEntry(
                iouId = "iou-split-1",
                counterpartyName = "Aarav",
                normalizedCounterpartyKey = "aarav",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 50_000L,
                splitGroupId = "split-1",
                splitMode = PassbookSplitMode.EQUAL,
            )
        val summary = PassbookIouCalculator.evaluateEntry(entry, emptyList())
        var detailShareClicked = false

        composeRule.setContent {
            MySmsTheme {
                PassbookTransactionIouSection(
                    linkedIouSummaries = listOf(summary),
                    isEffectivelyMasked = false,
                    onMarkOrEditIou = {},
                    onSplitBill = {},
                    onShareSplitSummary = {
                        detailShareClicked = true
                        ActivityLaunchResult.LaunchedPrimary
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookIouTestTags.DETAIL_SHARE_SPLIT_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(detailShareClicked)
    }

    @Test
    fun `PassbookSplitBillSheet invokes onShareSplitSummary with formatted breakdown`() {
        val tx =
            FinancialTransaction(
                id = "tx-split-share-1",
                sourceSmsId = "tx-split-share-1",
                merchantRaw = "Bistro 55",
                merchantDisplayName = "Bistro 55",
                merchantNormalized = "bistro 55",
                amountPaise = 100_000L,
                currencyCode = "INR",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "acct-1",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "1234",
                paymentRail = PaymentRail.UPI,
                occurredAtEpochMillis = 1_796_000_000_000L,
            )
        val existingEntry =
            PassbookIouEntry(
                iouId = "iou-split-sheet-1",
                counterpartyName = "Neha",
                normalizedCounterpartyKey = "neha",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 50_000L,
                sourceTransactionId = tx.id,
                splitGroupId = "split-sheet-1",
                splitMode = PassbookSplitMode.EQUAL,
            )
        val existingSummary = PassbookIouCalculator.evaluateEntry(existingEntry, emptyList())
        var sharedSplitText: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookSplitBillSheet(
                    transaction = tx,
                    existingLinkedIous = listOf(existingSummary),
                    existingCounterpartyNames = listOf("Neha"),
                    hideBalances = false,
                    onDismiss = {},
                    onSaveSplit = { _, _, _, _ -> PassbookSplitBatchSaveResult.Invalid },
                    onClearSplit = { PassbookSplitBatchSaveResult.Invalid },
                    onShareSplitSummary = { text ->
                        sharedSplitText = text
                        ActivityLaunchResult.LaunchedPrimary
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookSplitBillTestTags.SHARE_SPLIT_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertNotNull(sharedSplitText)
        assertTrue(sharedSplitText!!.contains("Bistro 55"))
        assertTrue(sharedSplitText!!.contains("Neha"))
        assertTrue(sharedSplitText!!.contains("₹500"))
    }

    @Test
    fun `PassbookIouCounterpartySheet hides Remind and Share actions when hideBalances is true while keeping Settle All`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-masked-1",
                    counterpartyName = "Rahul Sharma",
                    normalizedCounterpartyKey = "rahul sharma",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 1_250_000L,
                    currencyCode = "INR",
                    note = "Weekend trip",
                ),
            )
        val counterparty = PassbookIouCalculator.evaluateLedger(entries, emptyList()).counterparties.single()
        var settledPair: Pair<String, String>? = null
        var reminderDraft: String? = null
        var sharedSummary: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookIouCounterpartySheet(
                    counterparty = counterparty,
                    hideBalances = true,
                    onDismiss = {},
                    onEditEntry = {},
                    onOpenSettlement = {},
                    onSettleAll = { key, currency -> settledPair = key to currency },
                    onRemindViaSms = { draft -> reminderDraft = draft },
                    onShareSummary = { text ->
                        sharedSummary = text
                        ActivityLaunchResult.LaunchedPrimary
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_REMIND_SMS_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_SUMMARY_BUTTON).assertDoesNotExist()
        assertNull(reminderDraft)
        assertNull(sharedSummary)

        composeRule
            .onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_BUTTON)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("rahul sharma" to "INR", settledPair)
    }

    @Test
    fun `PassbookTransactionIouSection hides Share split summary when isEffectivelyMasked is true`() {
        val entry =
            PassbookIouEntry(
                iouId = "iou-split-masked-1",
                counterpartyName = "Aarav",
                normalizedCounterpartyKey = "aarav",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
                splitGroupId = "split-masked-1",
                splitMode = PassbookSplitMode.EQUAL,
            )
        val summary = PassbookIouCalculator.evaluateEntry(entry, emptyList())
        var detailShareClicked = false

        composeRule.setContent {
            MySmsTheme {
                PassbookTransactionIouSection(
                    linkedIouSummaries = listOf(summary),
                    isEffectivelyMasked = true,
                    onMarkOrEditIou = {},
                    onSplitBill = {},
                    onShareSplitSummary = {
                        detailShareClicked = true
                        ActivityLaunchResult.LaunchedPrimary
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.DETAIL_SHARE_SPLIT_BUTTON).assertDoesNotExist()
        assertFalse(detailShareClicked)
    }

    @Test
    fun `PassbookSplitBillSheet hides Share split summary when hideBalances is true`() {
        val tx =
            FinancialTransaction(
                id = "tx-split-masked-1",
                sourceSmsId = "tx-split-masked-1",
                merchantRaw = "Bistro 55",
                merchantDisplayName = "Bistro 55",
                merchantNormalized = "bistro 55",
                amountPaise = 100_000L,
                currencyCode = "INR",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "acct-1",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "1234",
                paymentRail = PaymentRail.UPI,
                occurredAtEpochMillis = 1_796_000_000_000L,
            )
        val existingEntry =
            PassbookIouEntry(
                iouId = "iou-split-sheet-masked-1",
                counterpartyName = "Neha",
                normalizedCounterpartyKey = "neha",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 50_000L,
                sourceTransactionId = tx.id,
                splitGroupId = "split-sheet-masked-1",
                splitMode = PassbookSplitMode.EQUAL,
            )
        val existingSummary = PassbookIouCalculator.evaluateEntry(existingEntry, emptyList())
        var sharedSplitText: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookSplitBillSheet(
                    transaction = tx,
                    existingLinkedIous = listOf(existingSummary),
                    existingCounterpartyNames = listOf("Neha"),
                    hideBalances = true,
                    onDismiss = {},
                    onSaveSplit = { _, _, _, _ -> PassbookSplitBatchSaveResult.Invalid },
                    onClearSplit = { PassbookSplitBatchSaveResult.Invalid },
                    onShareSplitSummary = { text ->
                        sharedSplitText = text
                        ActivityLaunchResult.LaunchedPrimary
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SHARE_SPLIT_BUTTON).assertDoesNotExist()
        assertNull(sharedSplitText)
    }
}
