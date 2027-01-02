package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class CreditCardLimitsAndCyclesComposeTest {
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

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, 12, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun standardCreditCard() =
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
            lastSmsTimestampMillis = istEpoch(2026, 4, 5),
            lastSmsId = "sms_cc_4821",
        )

    private fun bankAccount() =
        FinancialAccountRef(
            accountId = "bank_hdfc_1234",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··1234",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 5_000_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = istEpoch(2026, 4, 5),
            lastSmsId = "sms_bank_1234",
        )

    @Test
    fun `standard credit card tile displays Card Spend, Total Limit, utilization percentage, and billing cycle`() {
        val card = standardCreditCard()
        val refTime = istEpoch(2026, 4, 5)
        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = listOf(card),
                    selectedAccountId = null,
                    hideBalances = false,
                    onToggleAccountFilter = {},
                    referenceTimeMillis = refTime,
                )
            }
        }

        composeRule.onNodeWithText("Card Spend", substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardTotalLimit(card.accountId), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardUtilization(card.accountId), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("20% used", substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardBillingCycle(card.accountId), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Cycle 15 Mar – 14 Apr", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `hideBalances masks utilization percentage visually and in TalkBack contentDescription`() {
        val card = standardCreditCard()
        val refTime = istEpoch(2026, 4, 5)
        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = listOf(card),
                    selectedAccountId = null,
                    hideBalances = true,
                    onToggleAccountFilter = {},
                    referenceTimeMillis = refTime,
                )
            }
        }

        composeRule.onNodeWithText("Utilization hidden", substring = true, useUnmergedTree = true).assertIsDisplayed()
        val cardNode = composeRule.onNodeWithTag("account_card_${card.accountId}").fetchSemanticsNode()
        val cd = cardNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Expected Utilization hidden in TalkBack CD: $cd", cd.contains("Utilization hidden"))
        assertFalse("Must not leak utilization percentage in TalkBack CD: $cd", cd.contains("20%"))
        assertFalse("Must not leak total limit amount in TalkBack CD: $cd", cd.contains("1,50,000"))
    }

    @Test
    @Suppress("LongMethod")
    fun `Manage Accounts sheet edits, validates, saves, and clears credit card limit and billing cycle`() {
        val card = standardCreditCard()
        val bank = bankAccount()
        var savedAccountId: String? = null
        var savedLimit: Long? = -1L
        var savedCycleDay: Int? = -1

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = listOf(bank, card),
                    hiddenAccounts = emptyList(),
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onSetCreditCardConfig = { id, limit, cycle ->
                        savedAccountId = id
                        savedLimit = limit
                        savedCycleDay = cycle
                    },
                    onDismiss = {},
                )
            }
        }

        // Bank account must not expose Limit & cycle editor button in its overflow menu
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(bank.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(bank.accountId))
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountRenameButton(bank.accountId))
            .assertIsDisplayed()
            .performClick()

        // Open credit card Limit & cycle editor
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId))
            .performClick()

        // Invalid cycle day (29) shows validation error and does not invoke callback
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
        assertNull(savedAccountId)
        composeRule.onNodeWithText("Enter a day between 1 and 28", substring = true).assertIsDisplayed()

        // Valid values save properly
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitInput(card.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitInput(card.accountId))
            .performTextInput("200000")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performTextInput("22")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsSaveButton(card.accountId))
            .performScrollTo()
            .performClick()

        assertEquals(card.accountId, savedAccountId)
        assertEquals(20_000_000L, savedLimit)
        assertEquals(22, savedCycleDay)

        // Re-open, make an unsaved edit, and trigger Clear config -> requires confirmation dialog
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId))
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performTextInput("18")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsClearButton(card.accountId))
            .performScrollTo()
            .performClick()

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_DIALOG)
            .assertIsDisplayed()
        assertEquals(20_000_000L, savedLimit)
        assertEquals(22, savedCycleDay)

        // Dismissing keeps the parent sheet, editor, unsaved edits, and saved config intact
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_DISMISS_BUTTON)
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_DIALOG)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_SHEET)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .assertTextContains("18")
        assertEquals(20_000_000L, savedLimit)
        assertEquals(22, savedCycleDay)

        // Confirming clears the saved config and closes the inline editor
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsClearButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_BUTTON)
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_DIALOG)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .assertDoesNotExist()

        assertEquals(card.accountId, savedAccountId)
        assertNull(savedLimit)
        assertNull(savedCycleDay)
    }

    @Test
    @Suppress("LongMethod")
    fun `clearing credit card settings under hideBalances confirms without exposing raw limit`() {
        val card = standardCreditCard()
        var savedAccountId: String? = null
        var savedLimit: Long? = -1L
        var savedCycleDay: Int? = -1
        var dismissedCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = listOf(card),
                    hiddenAccounts = emptyList(),
                    accountNicknames = mapOf(card.accountId to "Travel Visa"),
                    hideBalances = true,
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onSetCreditCardConfig = { id, limit, cycle ->
                        savedAccountId = id
                        savedLimit = limit
                        savedCycleDay = cycle
                    },
                    onDismiss = { dismissedCount++ },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId))
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsClearButton(card.accountId))
            .performScrollTo()
            .performClick()

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_DIALOG)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("billing cycle day for Travel Visa", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("1,50,000", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("150000", substring = true).assertDoesNotExist()
        assertNull(savedAccountId)

        // Cancel preserves sheet and editor without clearing
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_DISMISS_BUTTON)
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_DIALOG)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_SHEET)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitPrivacyHint(card.accountId))
            .assertIsDisplayed()
        assertEquals(0, dismissedCount)
        assertNull(savedAccountId)

        // Confirm clears the config
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsClearButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.CARD_SETTINGS_CLEAR_CONFIRM_BUTTON)
            .performClick()

        assertEquals(card.accountId, savedAccountId)
        assertNull(savedLimit)
        assertNull(savedCycleDay)
        assertEquals(0, dismissedCount)
    }

    @Test
    @Suppress("LongMethod")
    fun `hideBalances masks ManageAccountRow summary and inline limit field with reveal toggle`() {
        val card = standardCreditCard()
        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = listOf(card),
                    hiddenAccounts = emptyList(),
                    hideBalances = true,
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onDismiss = {},
                )
            }
        }

        val summaryNode =
            composeRule
                .onNodeWithTag(PassbookAccountCardsTestTags.accountCardConfigSummary(card.accountId), useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val summaryText = summaryNode.config[SemanticsProperties.Text].joinToString(" ") { it.text }
        val summaryCd = summaryNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertFalse("Summary text must not leak plaintext limit: $summaryText", summaryText.contains("1,50,000"))
        assertFalse("Summary TalkBack CD must not leak plaintext limit: $summaryCd", summaryCd.contains("1,50,000"))
        assertTrue("Summary should retain billing cycle day: $summaryText", summaryText.contains("Cycle day 15"))

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId))
            .performClick()

        val limitInputNode =
            composeRule
                .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitInput(card.accountId))
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val editableText = limitInputNode.config[SemanticsProperties.EditableText].text
        assertEquals("Masked limit input must start empty", "", editableText)
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitPrivacyHint(card.accountId))
            .assertIsDisplayed()

        // Reveal toggle exposes saved value; tapping again hides it
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitRevealButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitInput(card.accountId))
            .assertTextContains("150000")

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitRevealButton(card.accountId))
            .performClick()
        val rehiddenText =
            composeRule
                .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitInput(card.accountId))
                .fetchSemanticsNode()
                .config[SemanticsProperties.EditableText]
                .text
        assertEquals("Re-hidden limit input must be empty", "", rehiddenText)
    }

    @Test
    fun `saving billing cycle day under hideBalances preserves hidden totalCreditLimitPaise`() {
        val card = standardCreditCard()
        var savedAccountId: String? = null
        var savedLimit: Long? = -1L
        var savedCycleDay: Int? = -1

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = listOf(card),
                    hiddenAccounts = emptyList(),
                    hideBalances = true,
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onSetCreditCardConfig = { id, limit, cycle ->
                        savedAccountId = id
                        savedLimit = limit
                        savedCycleDay = cycle
                    },
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId))
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performTextInput("20")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsSaveButton(card.accountId))
            .performScrollTo()
            .performClick()

        assertEquals(card.accountId, savedAccountId)
        assertEquals(card.totalCreditLimitPaise, savedLimit)
        assertEquals(20, savedCycleDay)
    }

    @Test
    @Suppress("LongMethod")
    fun `discard guard ignores untouched or reveal-toggled masked limit and prompts on dirty edit`() {
        val card = standardCreditCard()
        var dismissedCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = listOf(card),
                    hiddenAccounts = emptyList(),
                    hideBalances = true,
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onDismiss = { dismissedCount++ },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId))
            .performClick()

        // Untouched masked editor must not trigger discard dialog on Done
        composeRule.onNodeWithTag("passbook_manage_accounts_done_button").performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)

        // Reveal and re-hide without editing must still not trigger discard dialog
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitRevealButton(card.accountId))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitRevealButton(card.accountId))
            .performClick()
        composeRule.onNodeWithTag("passbook_manage_accounts_done_button").performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(2, dismissedCount)

        // Editing billing cycle day triggers discard guard
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performTextInput("24")
        composeRule.onNodeWithTag("passbook_manage_accounts_done_button").performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(2, dismissedCount)

        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        assertEquals(3, dismissedCount)
    }

    @Test
    fun `PassbookScreen plumbs hideBalances and onSetCreditCardConfig to PassbookManageAccountsSheet`() {
        val card = standardCreditCard()
        var savedAccountId: String? = null
        var savedLimit: Long? = -1L
        var savedCycleDay: Int? = -1
        val emptyState = PassbookUiState.empty()
        val uiState =
            emptyState.copy(
                isLoading = false,
                hideBalances = true,
                summary =
                    emptyState.summary.copy(
                        monthLabel = "Apr 2026",
                        netSpendPaise = 3_000_000L,
                        accounts = listOf(card),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSetCreditCardConfig = { id, limit, cycle ->
                        savedAccountId = id
                        savedLimit = limit
                        savedCycleDay = cycle
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(card.accountId)).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsButton(card.accountId)).performClick()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountTotalLimitPrivacyHint(card.accountId))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBillingCycleInput(card.accountId))
            .performTextInput("19")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountCardSettingsSaveButton(card.accountId))
            .performScrollTo()
            .performClick()

        assertEquals(card.accountId, savedAccountId)
        assertEquals(card.totalCreditLimitPaise, savedLimit)
        assertEquals(19, savedCycleDay)
    }
}
