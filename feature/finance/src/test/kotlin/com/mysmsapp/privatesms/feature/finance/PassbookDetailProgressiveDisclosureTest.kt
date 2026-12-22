package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookDetailProgressiveDisclosureTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun detailSheet_opensWithPlainLanguageCollapsedDrawerPinnedSaveAndMinTouchTargets() {
        val txn = sampleDebit(id = "txn_std")
        val sms = sampleSms(id = txn.sourceSmsId)
        renderDetailSheet(
            txn = txn,
            sms = sms,
            hideBalances = true,
        )

        composeRule.onNodeWithText("Transaction details").assertIsDisplayed()
        composeRule.onNodeWithText("Merchant or payee").assertIsDisplayed()
        composeRule.onNodeWithText("Category").assertIsDisplayed()
        composeRule.onNodeWithText("Personal Note (optional)").assertIsDisplayed()
        composeRule.onNodeWithText("More details and adjustments").assertIsDisplayed()
        composeRule.onNodeWithText("Save changes").assertIsDisplayed()

        composeRule.onNodeWithText("Transaction & Ledger State").assertDoesNotExist()
        composeRule.onNodeWithText("Save Local Override").assertDoesNotExist()

        composeRule.onNodeWithTag("detail_more_details_content").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_tags_input").assertDoesNotExist()
        composeRule.onNodeWithTag("open_source_sms_button").assertDoesNotExist()

        composeRule.onNodeWithTag("detail_more_details_toggle").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("detail_privacy_toggle_button").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("detail_close_button").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("save_override_button").assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_more_details_content").assertIsDisplayed()
        composeRule.onNodeWithText("How this counts in spend").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_tags_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_personal_share_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun detailSheet_collapsedSummaryReflectsSecondaryDataAndMasksShareWhenHidden() {
        val txn = sampleDebit(id = "txn_summary", amountPaise = 84_500L)
        val annotation =
            TransactionAnnotation(
                transactionId = txn.id,
                note = "Lunch",
                tags = listOf("team", "reimburse"),
                excludedFromSpend = false,
                personalSharePaise = 30_000L,
            )
        renderDetailSheet(
            txn = txn,
            annotation = annotation,
            hideBalances = false,
        )

        composeRule.onNodeWithTag("detail_more_details_content").assertDoesNotExist()
        composeRule
            .onNodeWithTag("detail_more_details_summary", useUnmergedTree = true)
            .assertTextContains("Your share ₹300 · 2 tags", substring = true)
    }

    @Test
    fun detailSheet_collapsedSummaryMasksCustomShareWhenHideBalancesTrue() {
        val txn = sampleDebit(id = "txn_summary_masked", amountPaise = 84_500L)
        val annotation =
            TransactionAnnotation(
                transactionId = txn.id,
                note = "",
                tags = listOf("work"),
                excludedFromSpend = false,
                personalSharePaise = 30_000L,
            )
        renderDetailSheet(
            txn = txn,
            annotation = annotation,
            hideBalances = true,
        )

        composeRule.onNodeWithTag("detail_more_details_content").assertDoesNotExist()
        composeRule
            .onNodeWithTag("detail_more_details_summary", useUnmergedTree = true)
            .assertTextContains("Custom share · 1 tag", substring = true)
    }

    @Test
    fun detailSheet_autoExpandsForActiveRefundLink() {
        val debit = sampleDebit(id = "txn_debit_refund")
        val refund =
            debit.copy(
                id = "txn_credit_refund",
                sourceSmsId = "sms_refund",
                direction = TransactionDirection.CREDIT,
            )
        val link =
            RefundLink(
                refundTransactionId = refund.id,
                debitTransactionId = debit.id,
                appliedAmountPaise = debit.amountPaise,
                updatedAtEpochMillis = 1_765_000_000_000L,
            )
        renderDetailSheet(
            txn = debit,
            extraTxns = listOf(refund),
            refundLinks = listOf(link),
        )

        composeRule.onNodeWithTag("detail_more_details_content").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.SECTION).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun detailSheet_autoExpandsForPairedInternalTransferRoute() {
        val transfer =
            sampleDebit(id = "txn_transfer").copy(
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                counterpartyLast4 = "9876",
            )
        renderDetailSheet(txn = transfer)

        composeRule.onNodeWithTag("detail_more_details_content").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_paired_transfer_route").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun detailSheet_autoExpandsForInvalidPersonalShare() {
        val txn = sampleDebit(id = "txn_invalid_share", amountPaise = 50_000L)
        val invalidAnnotation =
            TransactionAnnotation(
                transactionId = txn.id,
                note = "",
                tags = emptyList(),
                excludedFromSpend = false,
                personalSharePaise = 90_000L,
            )
        renderDetailSheet(
            txn = txn,
            annotation = invalidAnnotation,
        )

        composeRule.onNodeWithTag("detail_more_details_content").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_personal_share_error", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun detailSheet_editingPrimaryAndSecondaryFieldsAndTappingPinnedSaveCommitsAll() {
        val txn = sampleDebit(id = "txn_save_all")
        var savedState: FinancialTransactionState? = null
        var savedMerchant: String? = null
        var savedNote: String? = null
        var savedTags: List<String>? = null
        var dismissed = false

        renderDetailSheet(
            txn = txn,
            onApplyOverride = { _, state, merchant ->
                savedState = state
                savedMerchant = merchant
            },
            onSaveSpendAnnotation = { _, note, tags, _, _ ->
                savedNote = note
                savedTags = tags
            },
            onSelectTransaction = { if (it == null) dismissed = true },
        )

        composeRule.onNodeWithTag("merchant_override_input").performScrollTo().performTextReplacement("Swiggy Dineout")
        composeRule.onNodeWithTag("detail_note_input").performScrollTo().performTextInput("Client dinner")
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("state_chip_INTERNAL_TRANSFER").performScrollTo().performClick()
        composeRule.onNodeWithTag("detail_tags_input").performScrollTo().performTextInput("client, food")

        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, savedState)
        assertEquals("Swiggy Dineout", savedMerchant)
        assertEquals("Client dinner", savedNote)
        assertEquals(listOf("client", "food"), savedTags)
        assertEquals(true, dismissed)
    }

    @Suppress("LongParameterList")
    private fun renderDetailSheet(
        txn: FinancialTransaction,
        sms: PassbookSmsRecord? = null,
        extraTxns: List<FinancialTransaction> = emptyList(),
        annotation: TransactionAnnotation? = null,
        refundLinks: List<RefundLink> = emptyList(),
        hideBalances: Boolean = false,
        onSelectTransaction: (String?) -> Unit = {},
        onApplyOverride: (String, FinancialTransactionState, String?) -> Unit = { _, _, _ -> },
        onSaveSpendAnnotation: ((String, String, List<String>, Boolean, Long?) -> Unit)? = null,
    ) {
        val allTxns = listOf(txn) + extraTxns
        val summary =
            MonthlyPassbookSummary(
                monthLabel = "Nov 2026",
                netSpendPaise = txn.amountPaise,
                settledExpenseCount = 1,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = allTxns,
                allTransactions = allTxns,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        val state =
            PassbookUiState(
                messages = listOfNotNull(sms),
                summary = summary,
                hideBalances = hideBalances,
                selectedTransactionId = txn.id,
                transactionAnnotations = annotation?.let { mapOf(txn.id to it) } ?: emptyMap(),
                refundLinks = refundLinks,
            )
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = onSelectTransaction,
                    onApplyOverride = onApplyOverride,
                    onOpenSourceSms = {},
                    onSaveTransactionSpendAnnotation = onSaveSpendAnnotation,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun sampleDebit(
        id: String,
        amountPaise: Long = 64_500L,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = "hdfc_4821",
            institution = "HDFC Bank",
            last4 = "4821",
            accountKind = AccountKind.BANK_ACCOUNT,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            amountPaise = amountPaise,
            merchantRaw = "Swiggy",
            merchantDisplayName = "Swiggy",
            merchantNormalized = "swiggy",
            occurredAtEpochMillis = 1_765_000_000_000L,
        )

    private fun sampleSms(id: String): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = "AD-HDFCBK-T",
            body = "INR 645.00 debited from HDFC Bank A/c XX4821 to Swiggy on 15 Nov 2026.",
            timestampEpochMillis = 1_765_000_000_000L,
        )
}
