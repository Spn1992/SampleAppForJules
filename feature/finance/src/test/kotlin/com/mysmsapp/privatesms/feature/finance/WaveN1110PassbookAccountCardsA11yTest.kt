package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN1110PassbookAccountCardsA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun bankAccountCarouselCard_reflowsLongNicknameAndLargeBalanceWithoutOverflow() {
        val longNickname = "Primary Family Emergency Reserve & Salary Savings Account"
        val account = sampleBankAccount()
        val originalLabel = formatAccountDisplayLabel(account)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    AccountAndCardGrid(
                        accounts = listOf(account),
                        selectedAccountId = null,
                        hideBalances = false,
                        onToggleAccountFilter = {},
                        accountNicknames = mapOf(account.accountId to longNickname),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val cardBounds =
            composeRule
                .onNodeWithTag("account_card_${account.accountId}")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected bank card within 320dp viewport ($cardBounds)", cardBounds.right <= 321.dp)

        assertNoTextOverflow(composeRule.onNodeWithText(longNickname, useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText(originalLabel, useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText("1,23,45,678.50", substring = true, useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText("as per last SMS", substring = true, useUnmergedTree = true))
    }

    @Test
    fun creditCardCarouselCard_reflowsNicknameSpendLimitAndDateWithoutOverflow() {
        val longNickname = "Corporate Travel & Dining Platinum RuPay Credit Card"
        val card = sampleCreditCard()
        val originalLabel = formatAccountDisplayLabel(card)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    AccountAndCardGrid(
                        accounts = listOf(card),
                        selectedAccountId = null,
                        hideBalances = false,
                        onToggleAccountFilter = {},
                        accountNicknames = mapOf(card.accountId to longNickname),
                        referenceTimeMillis = 1_770_000_000_000L,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val cardBounds =
            composeRule
                .onNodeWithTag("account_card_${card.accountId}")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected credit card within 320dp viewport ($cardBounds)", cardBounds.right <= 321.dp)

        assertNoTextOverflow(composeRule.onNodeWithText(longNickname, useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText(originalLabel, useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText("Card Spend", substring = true, useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText("Avl Limit", substring = true, useUnmergedTree = true))
        assertNoTextOverflow(composeRule.onNodeWithText("as per last SMS", substring = true, useUnmergedTree = true))
    }

    @Test
    fun offlineExchangeRatesSection_usesHeadingAndWrapsCleanlyAt200PercentScale() {
        var openedCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = listOf(sampleBankAccount()),
                    hiddenAccounts = emptyList(),
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onDismiss = {},
                    offlineFxRateCount = 0,
                    onOpenOfflineFxRates = { openedCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val headingNode =
            composeRule
                .onNodeWithText("Offline exchange rates")
                .performScrollTo()
                .assertIsDisplayed()
                .assert(isHeading())
        val headingBounds = headingNode.getUnclippedBoundsInRoot()
        assertTrue("Expected heading within 320dp ($headingBounds)", headingBounds.right <= 321.dp)
        assertNoTextOverflow(headingNode)

        val subtitleNode =
            composeRule
                .onNodeWithText("Set manual INR rates for foreign currencies (100% offline)")
                .performScrollTo()
                .assertIsDisplayed()
        assertTrue("Expected subtitle within 320dp", subtitleNode.getUnclippedBoundsInRoot().right <= 321.dp)
        assertNoTextOverflow(subtitleNode)

        val manageButton =
            composeRule
                .onNodeWithTag(PassbookOfflineFxTestTags.MANAGE_ENTRY_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        val buttonBounds = manageButton.getUnclippedBoundsInRoot()
        val headingBoundsAfterScroll = headingNode.getUnclippedBoundsInRoot()
        assertTrue("Expected Manage button within 320dp ($buttonBounds)", buttonBounds.right <= 321.dp)
        assertTrue(
            "Expected Manage button ($buttonBounds) not to overlap heading ($headingBoundsAfterScroll)",
            buttonBounds.top >= headingBoundsAfterScroll.bottom - 1.dp ||
                buttonBounds.left >= headingBoundsAfterScroll.right - 1.dp,
        )
        manageButton.performClick()
        assertEquals(1, openedCount)
    }

    @Test
    @Suppress("LongMethod")
    fun manageAccountRow_exposesPerAccountLabelInNameAndUpdatesHideRestoreSemantics() {
        val bank = sampleBankAccount()
        val card = sampleCreditCard()
        val cash = sampleCashWallet()
        val manual =
            PassbookManualAccount(
                accountId = "manual_fd_1",
                name = "Emergency FD",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.FIXED_DEPOSIT,
                currentBalancePaise = 25_000_000L,
                currencyCode = "INR",
                note = null,
                isHidden = false,
                createdAtEpochMillis = 1_700_000_000_000L,
                updatedAtEpochMillis = 1_700_000_000_000L,
            )
        val nicknames = mapOf(bank.accountId to "Salary Bank", card.accountId to "Travel Card")
        var bankHidden by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = if (bankHidden) listOf(card, cash) else listOf(bank, card, cash),
                    hiddenAccounts = if (bankHidden) listOf(bank) else emptyList(),
                    accountNicknames = nicknames,
                    onSetAccountHidden = { id, hidden -> if (id == bank.accountId) bankHidden = hidden },
                    onRestoreAllHiddenAccounts = {},
                    onDismiss = {},
                    manualAccounts = listOf(manual),
                    onOpenOfflineFxRates = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("SMS & Cash accounts")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(isHeading())
        composeRule
            .onNodeWithText("Manual Assets & Liabilities")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(isHeading())

        assertOptionsTriggerCd(
            PassbookAccountCardsTestTags.accountOptionsButton(cash.accountId),
            "More options for Cash Wallet",
        )
        assertOptionsTriggerCd(
            PassbookAccountCardsTestTags.accountOptionsButton(card.accountId),
            "More options for Travel Card",
        )
        assertOptionsTriggerCd(
            PassbookAccountCardsTestTags.accountOptionsButton(bank.accountId),
            "More options for Salary Bank",
        )
        assertOptionsTriggerCd(
            PassbookManualAccountsTestTags.optionsButton(manual.accountId),
            "More options for Emergency FD",
        )

        val sheetNodeBefore = composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_SHEET).fetchSemanticsNode()
        sheetNodeBefore.assertSubtreeVoiceLabelAndToggleSemantics()
        sheetNodeBefore.assertClickableNodesHaveRole()

        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(cash.accountId)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertMenuItemLabelAndCd(
            PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_BUTTON,
            "Opening balance",
            "Opening balance for Cash Wallet",
        )
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.CASH_OPENING_BALANCE_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertMenuItemLabelAndCd(
            PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId),
            "Limit & cycle",
            "Limit & cycle for Travel Card",
        )
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(bank.accountId)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertMenuItemLabelAndCd(PassbookAccountCardsTestTags.accountRenameButton(bank.accountId), "Rename", "Rename Salary Bank")
        assertMenuItemLabelAndCd(PassbookAccountCardsTestTags.accountToggle(bank.accountId), "Hide", "Hide Salary Bank")
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountToggle(bank.accountId)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(bank.accountId)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertMenuItemLabelAndCd(PassbookAccountCardsTestTags.accountToggle(bank.accountId), "Restore", "Restore Salary Bank")
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountToggle(bank.accountId)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualAccountsTestTags.optionsButton(manual.accountId)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertMenuItemLabelAndCd(PassbookManualAccountsTestTags.editButton(manual.accountId), "Edit", "Edit Emergency FD")
        assertMenuItemLabelAndCd(PassbookManualAccountsTestTags.hideToggleButton(manual.accountId), "Hide", "Hide Emergency FD")
        assertMenuItemLabelAndCd(PassbookManualAccountsTestTags.deleteButton(manual.accountId), "Delete", "Delete Emergency FD")

        val sheetNodeAfter = composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_SHEET).fetchSemanticsNode()
        sheetNodeAfter.assertSubtreeVoiceLabelAndToggleSemantics()
    }

    private fun assertOptionsTriggerCd(
        testTag: String,
        expectedContentDescription: String,
    ) {
        val node =
            composeRule
                .onNodeWithTag(testTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        val contentDescription =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertEquals(expectedContentDescription, contentDescription)
    }

    private fun assertMenuItemLabelAndCd(
        testTag: String,
        expectedVisibleLabel: String,
        expectedContentDescription: String,
    ) {
        val node =
            composeRule
                .onNodeWithTag(testTag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        val visibleText =
            node.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(separator = " ") { it.text.trim() }
                .orEmpty()
        val contentDescription =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertEquals(expectedVisibleLabel, visibleText)
        assertEquals(expectedContentDescription, contentDescription)
        assertTrue(
            "Expected contentDescription '$contentDescription' to start with visible label '$visibleText'",
            contentDescription.startsWith(visibleText),
        )
    }

    private fun assertNoTextOverflow(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        node
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for node", layouts.isNotEmpty())
        val layout = layouts.first()
        val maxLineRight = (0 until layout.lineCount).maxOfOrNull { layout.getLineRight(it) } ?: 0f
        val ellipsized = (0 until layout.lineCount).any { layout.isLineEllipsized(it) }
        val hasActualClipping = layout.didOverflowHeight || ellipsized || maxLineRight > layout.size.width + 1f
        assertFalse(
            "Expected zero text overflow (maxLineRight=$maxLineRight, width=${layout.size.width}, " +
                "hOverflow=${layout.didOverflowHeight}, ellipsized=$ellipsized)",
            hasActualClipping,
        )
    }

    private fun sampleBankAccount(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "hdfc_bank_4321",
            institution = "HDFC Bank",
            displayName = "HDFC Bank Savings ··4321",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            reportedBalancePaise = 1_234_567_850L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_770_000_000_000L,
            lastSmsId = "sms-bank-1",
        )

    private fun sampleCreditCard(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "icici_card_9876",
            institution = "ICICI Bank",
            displayName = "ICICI Platinum Credit Card ··9876",
            accountKind = AccountKind.RUPAY_CREDIT_CARD,
            last4 = "9876",
            reportedBalancePaise = null,
            availableCreditLimitPaise = 45_678_900L,
            totalCreditLimitPaise = 75_000_000L,
            billingCycleDay = 15,
            cycleTotalSpendPaise = 29_321_100L,
            cycleUpiSpendPaise = 12_345_600L,
            lastSmsTimestampMillis = 1_770_000_000_000L,
            lastSmsId = "sms-card-1",
        )

    private fun sampleCashWallet(): FinancialAccountRef =
        FinancialAccountRef(
            accountId = MANUAL_CASH_ACCOUNT_ID,
            institution = MANUAL_CASH_DISPLAY_NAME,
            displayName = MANUAL_CASH_DISPLAY_NAME,
            accountKind = AccountKind.WALLET,
            last4 = "0000",
            reportedBalancePaise = 500_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_770_000_000_000L,
            lastSmsId = "sms-cash-1",
        )
}
