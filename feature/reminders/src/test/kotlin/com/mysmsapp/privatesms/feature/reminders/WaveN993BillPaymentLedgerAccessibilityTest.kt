package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN993BillPaymentLedgerAccessibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun billPaymentLedgerDialog_exposesHeadingSemanticsOnTitleAndPaymentHistory() {
        val bill = sampleBillReminder()
        setDialogContent(bill)

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LEDGER_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Bill payments · ${bill.title}")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithText("Payment history")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun billPaymentLedgerDialog_exposesPoliteLiveRegionOnSummaryLineAndUpdatesLive() {
        var billState by mutableStateOf(sampleBillReminder())

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = billState,
                        onLogPayment = { amountPaise, _ ->
                            val updatedPaid = billState.paidAmountPaise + amountPaise
                            billState =
                                billState.copy(
                                    paidAmountPaise = updatedPaid,
                                    remainingAmountPaise = ((billState.amountPaise ?: 0L) - updatedPaid).coerceAtLeast(0L),
                                )
                        },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val initialSummary =
            "Paid ${InrCurrencyFormatter.formatRupeesFromPaise(350_000L)} of " +
                "${InrCurrencyFormatter.formatRupeesFromPaise(500_000L)} · " +
                "Remaining ${InrCurrencyFormatter.formatRupeesFromPaise(150_000L)}"
        composeRule
            .onNodeWithText(initialSummary)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performTextInput("1000")
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        val updatedSummary =
            "Paid ${InrCurrencyFormatter.formatRupeesFromPaise(450_000L)} of " +
                "${InrCurrencyFormatter.formatRupeesFromPaise(500_000L)} · " +
                "Remaining ${InrCurrencyFormatter.formatRupeesFromPaise(50_000L)}"
        composeRule
            .onNodeWithText(updatedSummary)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun billPaymentLedgerDialog_validatesAmountInlineWithoutErrorOnInitialOrResetState() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val expectedError = app.getString(R.string.reminder_bill_payment_amount_error)
        var loggedPaise: Long? = null

        setDialogContent(
            item = sampleBillReminder(),
            onLogPayment = { amountPaise, _ -> loggedPaise = amountPaise },
        )

        assertAmountErrorAbsent(expectedError)

        for (invalidInput in listOf("0", "-25", "abc")) {
            composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performTextClearance()
            composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performTextInput(invalidInput)
            composeRule
                .onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, expectedError))
            composeRule
                .onNode(hasText(expectedError), useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).assertIsNotEnabled()
        }

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performTextClearance()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performTextInput("500")
        assertAmountErrorAbsent(expectedError)
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).assertIsEnabled().performClick()

        assertEquals(50_000L, loggedPaise)
        assertAmountErrorAbsent(expectedError)
    }

    @Test
    fun billPaymentLedgerDialog_contextualizesDeletePaymentButtonsWithDistinctLabels() {
        var deletedPaymentId: String? = null
        setDialogContent(
            item = sampleBillReminder(),
            onDeletePayment = { deletedPaymentId = it },
        )

        val manualNode =
            composeRule
                .onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-manual"))
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val autoNode =
            composeRule
                .onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-auto"))
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()

        val manualCd = manualNode.config.getOrNull(SemanticsProperties.ContentDescription)
        val autoCd = autoNode.config.getOrNull(SemanticsProperties.ContentDescription)
        assertEquals(
            listOf("Delete payment, ${InrCurrencyFormatter.formatRupeesFromPaise(150_000L)}, Manual, Dec 18, 10:30 AM"),
            manualCd,
        )
        assertEquals(
            listOf(
                "Delete payment, ${InrCurrencyFormatter.formatRupeesFromPaise(200_000L)}, " +
                    "Auto-reconciled, Dec 19, 4:15 PM",
            ),
            autoCd,
        )
        assertNotEquals(manualCd, autoCd)

        composeRule.onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-manual")).performClick()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        assertNull(deletedPaymentId)
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_BUTTON).performClick()
        assertEquals("pay-manual", deletedPaymentId)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
    fun reminderCardHeader_exposesAccessibleProgressIndicatorWithClampedPercentage() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val partialBill =
            sampleBillReminder(
                reminderId = "bill-partial",
                title = "Partial Bill",
                amountPaise = 500_000L,
                paidAmountPaise = 200_000L,
            )
        val overpaidBill =
            sampleBillReminder(
                reminderId = "bill-overpaid",
                title = "Overpaid Bill",
                amountPaise = 500_000L,
                paidAmountPaise = 650_000L,
            )
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(activeReminders = listOf(partialBill, overpaidBill)),
                )
            }
        }
        composeRule.waitForIdle()

        val expectedPartialCd = app.getString(R.string.reminder_bill_payment_progress_cd_format, 40)
        val expectedClampedCd = app.getString(R.string.reminder_bill_payment_progress_cd_format, 100)

        composeRule.onNodeWithTag(RemindersTestTags.billPaymentProgress("bill-partial")).assertIsDisplayed()
        composeRule
            .onNode(hasContentDescription(expectedPartialCd))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag(RemindersTestTags.billPaymentProgress("bill-overpaid")).assertIsDisplayed()
        composeRule
            .onNode(hasContentDescription(expectedClampedCd))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertTrue(expectedPartialCd.contains("40%"))
        assertTrue(expectedClampedCd.contains("100%"))
    }

    @Test
    @Suppress("LongMethod")
    fun billPaymentDeleteConfirmDialog_exposesSpokenContentDescriptionWhenBalancesHiddenAndOmitsWhenVisible() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hiddenLabel = app.getString(R.string.reminder_bill_payment_amount_hidden_cd)
        val expectedManualSpoken =
            app.getString(R.string.reminder_bill_payment_delete_manual_confirm_body, hiddenLabel)
        val expectedAutoSpoken =
            app.getString(R.string.reminder_bill_payment_delete_auto_confirm_body, hiddenLabel)
        var hideBalances by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        hidePassbookBalances = hideBalances,
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Manual payment with hideBalances = true -> spoken contentDescription without bullet mask
        composeRule
            .onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-manual"))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNode(hasContentDescription(expectedManualSpoken)).assertIsDisplayed()
        assertFalse(expectedManualSpoken.contains("•"))
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        // 2. Auto-reconciled payment with hideBalances = true -> spoken contentDescription without bullet mask
        composeRule
            .onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-auto"))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNode(hasContentDescription(expectedAutoSpoken)).assertIsDisplayed()
        assertFalse(expectedAutoSpoken.contains("•"))
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        // 3. Manual payment with hideBalances = false -> omits ContentDescription override
        hideBalances = false
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-manual"))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        val visibleManualBody =
            app.getString(
                R.string.reminder_bill_payment_delete_manual_confirm_body,
                InrCurrencyFormatter.formatRupeesFromPaise(150_000L),
            )
        val visibleBodyNode = composeRule.onNodeWithText(visibleManualBody).assertIsDisplayed().fetchSemanticsNode()
        assertNull(
            "Visible balance delete dialog should not attach redundant ContentDescription override",
            visibleBodyNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
    }

    @Test
    fun billPaymentPassbookLinkSection_exposesPoliteLiveRegionOnEmptySearchState() {
        val candidates =
            (1..6).map { index ->
                PassbookDebitCandidateUiModel(
                    transactionId = "txn-$index",
                    merchantDisplayName = "Utility Merchant $index",
                    amountPaise = 100_000L * index,
                    formattedOccurredAt = "Dec 2$index, 9:00 AM",
                    accountLabel = "HDFC ••1234",
                    occurredAtEpochMillis = 1_766_100_000_000L + index,
                )
            }
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        passbookDebitCandidates = candidates,
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_SEARCH_INPUT)
            .performScrollTo()
            .performTextInput("zzzz-no-match")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_SEARCH_EMPTY_STATE)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun setDialogContent(
        item: ReminderCardUiModel,
        onLogPayment: (Long, String?) -> Unit = { _, _ -> },
        onDeletePayment: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = item,
                        onLogPayment = onLogPayment,
                        onDeletePayment = onDeletePayment,
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertAmountErrorAbsent(expectedError: String) {
        val inputNode =
            composeRule
                .onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT)
                .fetchSemanticsNode()
        assertNull(
            "Payment amount field should not expose error semantics when empty or valid",
            inputNode.config.getOrNull(SemanticsProperties.Error),
        )
        composeRule.onNode(hasText(expectedError), useUnmergedTree = true).assertDoesNotExist()
    }

    private fun sampleBillReminder(
        reminderId: String = "bill-hdfc",
        title: String = "HDFC Credit Card",
        amountPaise: Long = 500_000L,
        paidAmountPaise: Long = 350_000L,
    ): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = reminderId,
            reminderType = ReminderType.BILL,
            title = title,
            subtitle = "HDFC · Due tomorrow",
            scheduleSummary = "Tomorrow, 9:00 AM",
            providerName = "HDFC",
            amountPaise = amountPaise,
            paidAmountPaise = paidAmountPaise,
            remainingAmountPaise = (amountPaise - paidAmountPaise).coerceAtLeast(0L),
            payments =
                listOf(
                    ReminderPaymentUiModel(
                        paymentId = "pay-manual",
                        amountPaise = 150_000L,
                        paidAtEpochMillis = 1_766_053_800_000L,
                        formattedPaidAt = "Dec 18, 10:30 AM",
                        isAutoReconciled = false,
                        note = "UPI partial",
                    ),
                    ReminderPaymentUiModel(
                        paymentId = "pay-auto",
                        amountPaise = 200_000L,
                        paidAtEpochMillis = 1_766_160_900_000L,
                        formattedPaidAt = "Dec 19, 4:15 PM",
                        isAutoReconciled = true,
                    ),
                ),
        )
}
