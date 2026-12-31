package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1258PassbookIouShareAndPrivacyTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `PassbookIouCounterpartySheet shows inline error on Unavailable and SecurityDenied and clears on success`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val counterparty = sampleCounterparty()
        var nextResult: ActivityLaunchResult = ActivityLaunchResult.Unavailable

        composeRule.setContent {
            MySmsTheme {
                PassbookIouCounterpartySheet(
                    counterparty = counterparty,
                    hideBalances = false,
                    onDismiss = {},
                    onEditEntry = {},
                    onOpenSettlement = {},
                    onSettleAll = { _, _ -> },
                    onRemindViaSms = {},
                    onShareSummary = { nextResult },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_SUMMARY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_ERROR)
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.passbook_iou_share_error_unavailable))

        nextResult = ActivityLaunchResult.SecurityDenied
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_SUMMARY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_ERROR)
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.passbook_iou_share_error_security_denied))

        nextResult = ActivityLaunchResult.LaunchedPrimary
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_SUMMARY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_ERROR).assertDoesNotExist()
    }

    @Test
    fun `PassbookSplitBillSheet shows inline error on Unavailable and SecurityDenied`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (tx, summary) = sampleSplitFixture()
        var nextResult: ActivityLaunchResult = ActivityLaunchResult.Unavailable

        composeRule.setContent {
            MySmsTheme {
                PassbookSplitBillSheet(
                    transaction = tx,
                    existingLinkedIous = listOf(summary),
                    existingCounterpartyNames = listOf("Neha"),
                    hideBalances = false,
                    onDismiss = {},
                    onSaveSplit = { _, _, _, _ -> PassbookSplitBatchSaveResult.Invalid },
                    onClearSplit = { PassbookSplitBatchSaveResult.Invalid },
                    onShareSplitSummary = { nextResult },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SHARE_SPLIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookSplitBillTestTags.SHARE_ERROR)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.passbook_iou_share_error_unavailable))

        nextResult = ActivityLaunchResult.SecurityDenied
        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SHARE_SPLIT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookSplitBillTestTags.SHARE_ERROR)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.passbook_iou_share_error_security_denied))
    }

    @Test
    fun `PassbookTransactionIouSection shows inline error on Unavailable and SecurityDenied`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (_, summary) = sampleSplitFixture()
        var nextResult: ActivityLaunchResult = ActivityLaunchResult.Unavailable

        composeRule.setContent {
            MySmsTheme {
                PassbookTransactionIouSection(
                    linkedIouSummaries = listOf(summary),
                    isEffectivelyMasked = false,
                    onMarkOrEditIou = {},
                    onSplitBill = {},
                    onShareSplitSummary = { nextResult },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.DETAIL_SHARE_SPLIT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.DETAIL_SHARE_ERROR)
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.passbook_iou_share_error_unavailable))

        nextResult = ActivityLaunchResult.SecurityDenied
        composeRule.onNodeWithTag(PassbookIouTestTags.DETAIL_SHARE_SPLIT_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.DETAIL_SHARE_ERROR)
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.passbook_iou_share_error_security_denied))
    }

    @Test
    fun `PassbookIouCounterpartySheet shows inline privacy notice and hides Remind and Share when hideBalances is true`() {
        val counterparty = sampleCounterparty()

        composeRule.setContent {
            MySmsTheme {
                PassbookIouCounterpartySheet(
                    counterparty = counterparty,
                    hideBalances = true,
                    onDismiss = {},
                    onEditEntry = {},
                    onOpenSettlement = {},
                    onSettleAll = { _, _ -> },
                    onRemindViaSms = {},
                    onShareSummary = { ActivityLaunchResult.LaunchedPrimary },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_REMIND_SMS_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SHARE_SUMMARY_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_MASKED_ACTIONS_NOTICE).assertIsDisplayed()
    }

    @Test
    fun `PassbookSplitBillSheet shows inline privacy notice and hides Share when hideBalances is true`() {
        val (tx, summary) = sampleSplitFixture()

        composeRule.setContent {
            MySmsTheme {
                PassbookSplitBillSheet(
                    transaction = tx,
                    existingLinkedIous = listOf(summary),
                    existingCounterpartyNames = listOf("Neha"),
                    hideBalances = true,
                    onDismiss = {},
                    onSaveSplit = { _, _, _, _ -> PassbookSplitBatchSaveResult.Invalid },
                    onClearSplit = { PassbookSplitBatchSaveResult.Invalid },
                    onShareSplitSummary = { ActivityLaunchResult.LaunchedPrimary },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSplitBillTestTags.SHARE_SPLIT_BUTTON).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookSplitBillTestTags.SHARE_MASKED_NOTICE)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `PassbookTransactionIouSection shows inline privacy notice and hides Share when masked`() {
        val (_, summary) = sampleSplitFixture()

        composeRule.setContent {
            MySmsTheme {
                PassbookTransactionIouSection(
                    linkedIouSummaries = listOf(summary),
                    isEffectivelyMasked = true,
                    onMarkOrEditIou = {},
                    onSplitBill = {},
                    onShareSplitSummary = { ActivityLaunchResult.LaunchedPrimary },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookIouTestTags.DETAIL_SHARE_SPLIT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookIouTestTags.DETAIL_SHARE_MASKED_NOTICE).assertIsDisplayed()
    }

    @Test
    fun `PassbookIouTextFormatter uses string and plural resources while preserving account redaction`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val singleCounterparty = sampleCounterparty(note = "Trip acct 123456789012")
        val twoEntries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-p-1",
                    counterpartyName = "Aarav 987654321098",
                    normalizedCounterpartyKey = "aarav",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 60_000L,
                    currencyCode = "INR",
                    note = "Cab 111122223333",
                    splitMode = PassbookSplitMode.PERCENTAGE,
                ),
                PassbookIouEntry(
                    iouId = "iou-p-2",
                    counterpartyName = "Aarav 987654321098",
                    normalizedCounterpartyKey = "aarav",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 40_000L,
                    currencyCode = "INR",
                ),
            )
        val pluralCounterparty = PassbookIouCalculator.evaluateLedger(twoEntries, emptyList()).counterparties.single()

        val singleReminder = PassbookIouTextFormatter.formatCounterpartyReminderSms(resources, singleCounterparty)
        assertTrue(singleReminder.contains("1 open item"))
        assertFalse(singleReminder.contains("1 open items"))

        val pluralReminder = PassbookIouTextFormatter.formatCounterpartyReminderSms(resources, pluralCounterparty)
        assertTrue(pluralReminder.contains("2 open items"))
        assertFalse(pluralReminder.contains("987654321098"))

        val summaryText = PassbookIouTextFormatter.formatCounterpartySummaryText(resources, singleCounterparty)
        assertTrue(summaryText.contains(resources.getString(R.string.passbook_iou_direction_lent)))
        assertTrue(summaryText.contains(resources.getString(R.string.passbook_iou_status_open)))
        assertFalse(summaryText.contains("123456789012"))

        val splitText =
            PassbookIouTextFormatter.formatBillSplitSummaryText(
                resources = resources,
                merchantName = "Hotel 555566667777",
                totalAmountPaise = 150_000L,
                currencyCode = "INR",
                summaries = pluralCounterparty.entries,
            )
        assertTrue(splitText.contains(resources.getString(R.string.passbook_split_mode_percentage)))
        assertFalse(splitText.contains("555566667777"))
        assertFalse(splitText.contains("987654321098"))
        assertFalse(splitText.contains("111122223333"))
    }

    @Test
    fun `PassbookIouSettleAllConfirmDialog stays open after configuration recreation`() {
        val restorationTester = StateRestorationTester(composeRule)
        val counterparty = sampleCounterparty()

        restorationTester.setContent {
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

        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_DIALOG).assertIsDisplayed()
    }
}

private fun sampleCounterparty(note: String? = "Weekend trip"): PassbookIouCounterpartyBalance {
    val entry =
        PassbookIouEntry(
            iouId = "iou-n1258-1",
            counterpartyName = "Rahul Sharma",
            normalizedCounterpartyKey = "rahul sharma",
            direction = PassbookIouDirection.LENT,
            principalAmountPaise = 120_000L,
            currencyCode = "INR",
            note = note,
        )
    return PassbookIouCalculator.evaluateLedger(listOf(entry), emptyList()).counterparties.single()
}

private fun sampleSplitFixture(): Pair<FinancialTransaction, PassbookIouEntrySummary> {
    val tx =
        FinancialTransaction(
            id = "tx-n1258-split",
            sourceSmsId = "tx-n1258-split",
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
    val entry =
        PassbookIouEntry(
            iouId = "iou-n1258-split-1",
            counterpartyName = "Neha",
            normalizedCounterpartyKey = "neha",
            direction = PassbookIouDirection.LENT,
            principalAmountPaise = 50_000L,
            sourceTransactionId = tx.id,
            splitGroupId = "split-n1258-1",
            splitMode = PassbookSplitMode.EQUAL,
        )
    return tx to PassbookIouCalculator.evaluateEntry(entry, emptyList())
}
