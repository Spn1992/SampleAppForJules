package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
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
