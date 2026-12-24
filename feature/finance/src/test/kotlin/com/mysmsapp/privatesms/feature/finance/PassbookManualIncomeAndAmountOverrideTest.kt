package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
class PassbookManualIncomeAndAmountOverrideTest {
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
    fun manualCashCredit_countsTowardMonthlyIncomeNetCashflowAndTrendSummary() {
        val novMillis = 1_763_000_000_000L
        val cashIncome =
            ManualCashExpense(
                id = "manual_cash_income_1",
                merchantName = "Freelance Design",
                amountPaise = 250_000L,
                category = null,
                occurredAtEpochMillis = novMillis,
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.CREDIT,
            )
        val cashExpense =
            ManualCashExpense(
                id = "manual_cash_expense_1",
                merchantName = "Auto Fare",
                amountPaise = 15_000L,
                category = PassbookExpenseCategory.TRAVEL,
                occurredAtEpochMillis = novMillis + 1_000L,
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.DEBIT,
            )
        val internalTransferCredit =
            ManualCashExpense(
                id = "manual_cash_transfer_1",
                merchantName = "Wallet Topup",
                amountPaise = 50_000L,
                category = null,
                occurredAtEpochMillis = novMillis + 2_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.CREDIT,
            )

        val incomeTxn = cashIncome.toFinancialTransaction()
        assertEquals(TransactionDirection.CREDIT, incomeTxn.direction)
        assertTrue(incomeTxn.countsTowardMonthlyIncome)
        assertFalse(incomeTxn.countsTowardMonthlySpend)

        val baseSummary = emptyMonthlySummary(monthLabel = "Nov 2025")
        val merged =
            mergeManualCashIntoSummary(
                baseSummary = baseSummary,
                manualExpenses = listOf(cashIncome, cashExpense, internalTransferCredit),
                referenceTimeMillis = novMillis + 10_000L,
                monthLabelOverride = "Nov 2025",
            )

        assertEquals(15_000L, merged.netSpendPaise)
        assertEquals(1, merged.settledExpenseCount)
        assertEquals(250_000L, merged.totalIncomePaise)
        assertEquals(1, merged.settledIncomeCount)
        assertEquals(235_000L, merged.netCashflowPaise)
        assertEquals(50_000L, merged.excludedInternalTransferPaise)

        val cashflowTrend =
            PassbookAnalyticsCalculator.computeCashflowTrend(
                settledActivity = merged.settledActivity,
                selectedYearMonth = null,
                selectedAccountId = null,
            )
        assertEquals(250_000L, cashflowTrend.totalIncomePaise)
        assertEquals(15_000L, cashflowTrend.totalSpendPaise)
    }

    @Test
    fun effectiveSpendPaise_clampsPersonalShareAgainstOverriddenAmount() {
        val overriddenDebit =
            sampleSmsDebit(id = "txn_clamp", amountPaise = 40_000L).copy(
                parsedAmountPaise = 100_000L,
            )
        val annotation =
            TransactionAnnotation(
                transactionId = overriddenDebit.id,
                personalSharePaise = 60_000L,
            )

        val effective = effectiveSpendPaise(overriddenDebit, annotation)
        assertEquals(40_000L, effective)
    }

    @Test
    fun manualCashEditorSheet_defaultsToExpenseAndSavesIncomeDirection() {
        var savedExpense: ManualCashExpense? = null
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_765_000_000_000L,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { savedExpense = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIRECTION_EXPENSE_CHIP).assertIsSelected()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIRECTION_INCOME_CHIP).performClick()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIRECTION_INCOME_CHIP).assertIsSelected()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performTextInput("1250")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performTextInput("Tutoring")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        val saved = savedExpense
        assertNotNull(saved)
        assertEquals(TransactionDirection.CREDIT, saved?.direction)
        assertEquals(125_000L, saved?.amountPaise)
        assertEquals("Tutoring", saved?.merchantName)
    }

    @Test
    fun detailOverlay_editsSmsAmountAndRevertsToParsedAmount() {
        val overriddenTxn =
            sampleSmsDebit(id = "txn_override_ui", amountPaise = 50_000L).copy(
                parsedAmountPaise = 64_500L,
            )
        var capturedOverride: QuadrupleOverride? = null

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(sampleSms(overriddenTxn.sourceSmsId)),
                            summary =
                                emptyMonthlySummary("Nov 2026").copy(
                                    netSpendPaise = overriddenTxn.amountPaise,
                                    settledExpenseCount = 1,
                                    settledActivity = listOf(overriddenTxn),
                                    allTransactions = listOf(overriddenTxn),
                                ),
                            hideBalances = false,
                            selectedTransactionId = overriddenTxn.id,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onApplyOverrideWithAmount = { id, state, merchant, amount ->
                        capturedOverride = QuadrupleOverride(id, state, merchant, amount)
                    },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_amount_override_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_amount_parsed_label").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_amount_revert_button").performScrollTo().assertHeightIsAtLeast(48.dp)

        // Edit amount and save
        composeRule.onNodeWithTag("detail_amount_override_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("detail_amount_override_input").performTextInput("425.50")
        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        assertEquals(42_550L, capturedOverride?.overriddenAmountPaise)

        // Tap Revert to parsed -> stages parsed amount locally without committing until Save
        capturedOverride = null
        composeRule.onNodeWithTag("detail_amount_revert_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertNull(capturedOverride)
        composeRule.onNodeWithTag("detail_amount_override_input").performScrollTo().assertTextContains("645")

        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        assertNotNull(capturedOverride)
        assertEquals(overriddenTxn.id, capturedOverride?.id)
        assertNull(capturedOverride?.overriddenAmountPaise)
    }

    @Test
    fun detailOverlay_discardAfterRevertToParsed_doesNotCommitUnsavedEdits() {
        val overriddenTxn =
            sampleSmsDebit(id = "txn_discard_revert", amountPaise = 100_000L).copy(
                parsedAmountPaise = 50_000L,
            )
        val annotation =
            TransactionAnnotation(
                transactionId = overriddenTxn.id,
                personalSharePaise = 75_000L,
            )
        var saveCallCount = 0
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(sampleSms(overriddenTxn.sourceSmsId)),
                            summary =
                                emptyMonthlySummary("Nov 2026").copy(
                                    netSpendPaise = overriddenTxn.amountPaise,
                                    settledExpenseCount = 1,
                                    settledActivity = listOf(overriddenTxn),
                                    allTransactions = listOf(overriddenTxn),
                                ),
                            transactionAnnotations = mapOf(overriddenTxn.id to annotation),
                            hideBalances = false,
                            selectedTransactionId = overriddenTxn.id,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { if (it == null) dismissCount++ },
                    onApplyOverride = { _, _, _ -> saveCallCount++ },
                    onApplyOverrideWithAmount = { _, _, _, _ -> saveCallCount++ },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("merchant_override_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("merchant_override_input").performTextInput("Zomato")
        composeRule.onNodeWithTag("detail_amount_revert_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, saveCallCount)
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("save_override_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()

        assertEquals(0, saveCallCount)
        assertEquals(1, dismissCount)
    }

    @Test
    fun detailOverlay_revertToParsedWhenHideBalancesTrue_keepsMaskedAndCommitsOnSave() {
        val overriddenTxn =
            sampleSmsDebit(id = "txn_hidden_revert", amountPaise = 50_000L).copy(
                parsedAmountPaise = 64_500L,
            )
        var capturedOverride: QuadrupleOverride? = null
        var saveCallCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(sampleSms(overriddenTxn.sourceSmsId)),
                            summary =
                                emptyMonthlySummary("Nov 2026").copy(
                                    netSpendPaise = overriddenTxn.amountPaise,
                                    settledExpenseCount = 1,
                                    settledActivity = listOf(overriddenTxn),
                                    allTransactions = listOf(overriddenTxn),
                                ),
                            hideBalances = true,
                            selectedTransactionId = overriddenTxn.id,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> saveCallCount++ },
                    onApplyOverrideWithAmount = { id, state, merchant, amount ->
                        saveCallCount++
                        capturedOverride = QuadrupleOverride(id, state, merchant, amount)
                    },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_amount_override_privacy_hint").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_amount_revert_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, saveCallCount)
        assertNull(capturedOverride)
        composeRule.onNodeWithTag("detail_amount_override_privacy_hint").performScrollTo().assertIsDisplayed()
        val maskedEditableText =
            composeRule
                .onNodeWithTag("detail_amount_override_input")
                .performScrollTo()
                .fetchSemanticsNode()
                .config[SemanticsProperties.EditableText]
                .text
        assertEquals("", maskedEditableText)

        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1, saveCallCount)
        assertEquals(overriddenTxn.id, capturedOverride?.id)
        assertNull(capturedOverride?.overriddenAmountPaise)
    }

    @Test
    fun detailOverlay_masksSmsAmountEditorWhenHideBalancesTrue() {
        val txn = sampleSmsDebit(id = "txn_hidden_amount", amountPaise = 64_500L)
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(sampleSms(txn.sourceSmsId)),
                            summary =
                                emptyMonthlySummary("Nov 2026").copy(
                                    netSpendPaise = txn.amountPaise,
                                    settledExpenseCount = 1,
                                    settledActivity = listOf(txn),
                                    allTransactions = listOf(txn),
                                ),
                            hideBalances = true,
                            selectedTransactionId = txn.id,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_amount_override_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detail_amount_override_privacy_hint").performScrollTo().assertIsDisplayed()
    }

    private data class QuadrupleOverride(
        val id: String,
        val state: FinancialTransactionState,
        val merchant: String?,
        val overriddenAmountPaise: Long?,
    )

    private fun emptyMonthlySummary(monthLabel: String): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = monthLabel,
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = emptyList(),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    private fun sampleSmsDebit(
        id: String,
        amountPaise: Long,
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
