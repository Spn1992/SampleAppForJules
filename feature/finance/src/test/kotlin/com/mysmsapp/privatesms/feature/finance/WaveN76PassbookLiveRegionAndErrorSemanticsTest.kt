package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN76PassbookLiveRegionAndErrorSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun categoryOverrideSelector_bindsFieldErrorAndPoliteLiveRegionOnCustomCategoryValidationError() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = samplePassbookState(),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onAddCustomCategory = {
                        PassbookCustomCategoryCreateResult.Invalid(
                            PassbookCustomCategoryValidationError.EMPTY,
                        )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("category_add_custom_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("custom_category_create_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("custom_category_name_input")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))

        composeRule
            .onNodeWithTag("custom_category_name_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun recurringCommitmentSheet_emiInputExposesErrorSemanticsAndPoliteLiveRegionOnInvalidSave() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val expectedError = context.getString(R.string.passbook_recurring_sheet_emi_error)
        val emiItem =
            PassbookRecurringBillItem(
                merchantKey = "hdfc-emi",
                merchantDisplayName = "HDFC Home Loan",
                amountPaise = 1_250_000L,
                category = PassbookExpenseCategory.EMI_AND_LOANS,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = 1_764_500_000_000L,
                accountLast4 = "4321",
                cadence = PassbookRecurringCadence.MONTHLY,
                commitmentKind = PassbookCommitmentKind.EMI,
                lifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
                remainingInstallments = 14,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookRecurringCommitmentSheet(
                    item = emiItem,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _ -> },
                    onReset = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT).performTextInput("601")
        composeRule.onNodeWithTag(PassbookRecurringSheetTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.EMI_INPUT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, expectedError))
        composeRule
            .onNodeWithTag(PassbookRecurringSheetTestTags.EMI_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun creditCardSettingsEditorRow_exposesErrorSemanticsAndPoliteLiveRegionOnLimitAndBillingCycleInputs() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val expectedLimitError = context.getString(R.string.passbook_accounts_total_limit_error)
        val expectedCycleError = context.getString(R.string.passbook_accounts_billing_cycle_error)
        val card = sampleCreditCard()

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManageAccountsSheet(
                    visibleAccounts = listOf(card),
                    hiddenAccounts = emptyList(),
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onSetCreditCardConfig = { _, _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId))
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitInput(card.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitInput(card.accountId))
            .performTextInput("0")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performTextInput("29")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsSaveButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertFieldErrorAndPoliteLiveRegion(
            inputTag = PassbookAccountCardsTestTags.accountTotalLimitInput(card.accountId),
            errorTag = PassbookAccountCardsTestTags.accountTotalLimitError(card.accountId),
            expectedError = expectedLimitError,
        )
        assertFieldErrorAndPoliteLiveRegion(
            inputTag = PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId),
            errorTag = PassbookAccountCardsTestTags.accountBillingCycleError(card.accountId),
            expectedError = expectedCycleError,
        )
    }

    private fun assertFieldErrorAndPoliteLiveRegion(
        inputTag: String,
        errorTag: String,
        expectedError: String,
    ) {
        composeRule
            .onNodeWithTag(inputTag)
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, expectedError))
        composeRule
            .onNodeWithTag(errorTag, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun sampleCreditCard(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "credit_card_hdfc_4821",
            institution = "HDFC Credit Card",
            displayName = "HDFC Credit Card ··4821",
            accountKind = AccountKind.CREDIT_CARD,
            last4 = "4821",
            reportedBalancePaise = null,
            availableCreditLimitPaise = 12_000_000L,
            totalCreditLimitPaise = 15_000_000L,
            cycleUpiSpendPaise = 0L,
            cycleTotalSpendPaise = 3_000_000L,
            billingCycleDay = 15,
            lastSmsTimestampMillis = 1_764_500_000_000L,
            lastSmsId = "sms_cc_4821",
        )

    @Test
    fun financialMonthStartDayDialog_attachesPoliteLiveRegionAndUpdatesCyclePreviewText() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state =
                        samplePassbookState().copy(
                            selectedTransactionId = null,
                            financialMonthStartDay = 1,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSetFinancialMonthStartDay = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_cycle_start_day_chip").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val initialPreviewText =
            composeRule
                .onNodeWithTag("passbook_cycle_start_day_preview")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }

        composeRule.onNodeWithTag("passbook_cycle_day_25").performScrollTo().performClick()
        composeRule.waitForIdle()

        val updatedPreviewText =
            composeRule
                .onNodeWithTag("passbook_cycle_start_day_preview")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertTextContains("25", substring = true)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }

        assertNotEquals(initialPreviewText, updatedPreviewText)
    }

    private fun samplePassbookState(): PassbookUiState {
        val txn =
            FinancialTransaction(
                id = "txn-n76",
                sourceSmsId = "sms-n76",
                accountId = "acct-hdfc-1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 42_500L,
                occurredAtEpochMillis = 1_764_500_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        val summary =
            MonthlyPassbookSummary(
                monthLabel = "Nov 2026",
                netSpendPaise = 42_500L,
                settledExpenseCount = 1,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = listOf(txn),
                allTransactions = listOf(txn),
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        return PassbookUiState(
            messages = emptyList(),
            summary = summary,
            hideBalances = false,
            isFinanceLocked = false,
            selectedTransactionId = txn.id,
        )
    }
}
