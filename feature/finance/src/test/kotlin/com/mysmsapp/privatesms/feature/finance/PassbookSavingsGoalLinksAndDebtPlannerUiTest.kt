package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookSavingsGoalLinksAndDebtPlannerUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val now = 1_796_500_000_000L

    @Test
    fun `savings goal editor allows selecting linked sources and emits link inputs on save`() {
        var savedLinks: List<PassbookSavingsGoalLinkInput> = emptyList()
        val smsAccount =
            FinancialAccountRef(
                accountId = "acct-hdfc",
                institution = "HDFC Bank",
                displayName = "HDFC Savings XX1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 5_000_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = now,
                lastSmsId = "sms-1",
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSavingsGoalEditorDialog(
                    existingGoal = null,
                    hideBalances = false,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onSave = { _, _, _, _ -> },
                    smsAccounts = listOf(smsAccount),
                    manualAccounts = emptyList(),
                    availableTags = listOf("emergency"),
                    onSaveWithLinks = { _, _, _, _, links -> savedLinks = links },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT).performTextInput("Emergency")
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT).performTextInput("100000")
        composeRule
            .onNodeWithTag(PassbookSavingsGoalLinksTestTags.smsAccountChip("acct-hdfc"))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, savedLinks.size)
        assertEquals(PassbookSavingsGoalLinkType.SMS_ACCOUNT, savedLinks.first().linkType)
        assertEquals("acct-hdfc", savedLinks.first().targetId)
    }

    @Test
    fun `manual account editor shows APR and min payment only for liabilities`() {
        var draft by mutableStateOf(ManualAccountEditorDraft(side = PassbookManualAccountSide.ASSET))
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                val balanceState = rememberPassbookPrivacyAmountState(savedPaise = null, hideBalances = false)
                val minPaymentState = rememberPassbookPrivacyAmountState(savedPaise = null, hideBalances = false)
                Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    PassbookManualAccountsSection(
                        manualAccounts = emptyList(),
                        hideBalances = false,
                        isEditorOpen = true,
                        draft = draft,
                        balanceState = balanceState,
                        minPaymentState = minPaymentState,
                        onOpenCreateEditor = {},
                        onOpenEditEditor = {},
                        onDraftChange = { draft = it },
                        onSaveDraft = {},
                        onCancelEditor = {},
                        onToggleHidden = { _, _ -> },
                        onRequestDelete = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.APR_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.MIN_PAYMENT_INPUT).assertDoesNotExist()

        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.SIDE_LIABILITY_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.APR_INPUT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.MIN_PAYMENT_INPUT).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `debt payoff planner toggles strategies, masks balances when hidden, and opens edit on incomplete liability`() {
        var hideBalances by mutableStateOf(false)
        var editedAccountId: String? = null
        val complete =
            PassbookManualAccount(
                accountId = "l-1",
                name = "Auto Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.CAR_LOAN,
                currentBalancePaise = 3_000_000L,
                aprBps = 1_200,
                minimumMonthlyPaymentPaise = 200_000L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val incomplete =
            PassbookManualAccount(
                accountId = "l-2",
                name = "Personal Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.PERSONAL_LOAN,
                currentBalancePaise = 1_000_000L,
                aprBps = null,
                minimumMonthlyPaymentPaise = null,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookDebtPayoffPlannerSheet(
                    manualAccounts = listOf(complete, incomplete),
                    cardBillDues = emptyMap(),
                    hideBalances = hideBalances,
                    referenceTimeMillis = now,
                    onDismiss = {},
                    onAddLiabilityClick = {},
                    onEditLiabilityClick = { editedAccountId = it.accountId },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.SUMMARY_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.STRATEGY_SNOWBALL).performClick()
        composeRule.onNodeWithTag(PassbookDebtPayoffPlannerTestTags.STRATEGY_AVALANCHE).performClick()

        composeRule.runOnIdle { hideBalances = true }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.TOTAL_INTEREST_VALUE, useUnmergedTree = true)
            .assertTextContains("••••", substring = true)

        composeRule
            .onNodeWithTag(PassbookDebtPayoffPlannerTestTags.incompleteEditButton("l-2"))
            .performScrollTo()
            .performClick()
        assertTrue(editedAccountId == "l-2")
    }
}
