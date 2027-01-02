package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveU6FinanceGuardsTest {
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
    fun `PassbookBudgetEditorDialog guards Clear with DestructiveActionConfirmDialog and guards dirty Cancel with discard dialog`() {
        var clearedCount = 0
        var dismissedCount = 0
        val existingBudget =
            PassbookBudgetConfig(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 500_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = listOf(existingBudget),
                    hideBalances = false,
                    onDismiss = { dismissedCount++ },
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> clearedCount++ },
                )
            }
        }

        composeRule.waitForIdle()

        // 1. Clear confirmation: Cancel keeps budget intact
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_DIALOG).assertDoesNotExist()
        assertEquals(0, clearedCount)
        assertEquals(0, dismissedCount)

        // 2. Dirty Cancel prompts discard dialog; Keep editing keeps editor open; Discard closes
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("9")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(0, dismissedCount)

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissedCount)

        // 3. Confirming Clear invokes onClear and onDismiss
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, clearedCount)
        assertEquals(2, dismissedCount)
    }

    @Test
    @Suppress("LongMethod")
    fun `TransactionDetailOverlay guards Open in All Messages on unsaved edits with Keep editing, Discard, and Save`() {
        val sms =
            PassbookSmsRecord(
                smsId = "sms-guard-1",
                senderAddress = "AX-HDFCBK",
                body = "Rs.500.00 spent on HDFC Bank A/c XX4321 at Swiggy",
                timestampEpochMillis = 1_765_000_000_000L,
            )
        val txn =
            FinancialTransaction(
                id = "txn-guard-1",
                sourceSmsId = sms.smsId,
                accountId = "hdfc_4321",
                institution = "HDFC Bank",
                last4 = "4321",
                accountKind = AccountKind.BANK_ACCOUNT,
                paymentRail = PaymentRail.UPI,
                amountPaise = 50_000L,
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "Swiggy",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                occurredAtEpochMillis = sms.timestampEpochMillis,
            )
        val state =
            PassbookUiState(
                messages = listOf(sms),
                summary =
                    MonthlyPassbookSummary(
                        monthLabel = "Dec 2026",
                        netSpendPaise = 50_000L,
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
                    ),
                selectedTransactionId = txn.id,
            )

        var openedSmsId: String? = null
        var savedMerchant: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, merchant -> savedMerchant = merchant },
                    onOpenSourceSms = { openedSmsId = it },
                )
            }
        }

        composeRule.waitForIdle()

        // Make a dirty edit to merchant name
        composeRule.onNodeWithTag("merchant_override_input").performScrollTo().performTextReplacement("Swiggy Instamart")
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Unsaved changes dialog must appear with explicit Keep editing button
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").assertIsDisplayed()
        assertNull(openedSmsId)

        // Tap Keep editing -> stays in sheet, does not navigate
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertDoesNotExist()
        assertNull(openedSmsId)

        // Tap Open in All Messages -> Discard -> navigates without saving override
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        assertEquals("sms-guard-1", openedSmsId)
        assertNull(savedMerchant)

        // Tap Open in All Messages -> Save changes -> saves override AND navigates
        openedSmsId = null
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals("sms-guard-1", openedSmsId)
        assertEquals("Swiggy Instamart", savedMerchant)
    }

    @Test
    fun `PassbookManualCashEditorSheet guards dirty Cancel and allows clean Cancel including privacy reveal toggle`() {
        var dismissedCount = 0
        val existing =
            ManualCashExpense(
                id = "manual_cash_1",
                merchantName = "Tea Stall",
                amountPaise = 4_000L,
                occurredAtEpochMillis = 1_765_000_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = existing,
                    defaultEpochMillis = 1_765_000_000_000L,
                    hideBalances = true,
                    onDismiss = { dismissedCount++ },
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()

        // Toggling reveal/hide without editing must NOT mark dirty
        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_REVEAL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)

        // Editing note marks dirty -> Cancel opens discard dialog -> Keep editing preserves -> Discard dismisses
        composeRule.onNodeWithTag(PassbookManualCashTestTags.NOTE_INPUT).performScrollTo().performTextInput("Evening chai")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)

        composeRule.onNodeWithTag(PassbookManualCashTestTags.CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissedCount)
    }

    @Test
    fun `PassbookManageAccountsSheet guards dirty inline nickname draft on Done`() {
        var dismissedCount = 0
        var savedNickname by mutableStateOf<String?>(null)
        val account =
            FinancialAccountRef(
                accountId = "hdfc_4321",
                institution = "HDFC Bank",
                last4 = "4321",
                accountKind = AccountKind.BANK_ACCOUNT,
                displayName = "HDFC Bank ··4321",
                reportedBalancePaise = null,
                availableCreditLimitPaise = null,
                lastSmsId = "sms-1",
                lastSmsTimestampMillis = 1_765_000_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = listOf(account),
                    hiddenAccounts = emptyList(),
                    accountNicknames = emptyMap(),
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onSetAccountNickname = { _, nick -> savedNickname = nick },
                    onDismiss = { dismissedCount++ },
                )
            }
        }

        composeRule.waitForIdle()

        // Clean Done dismisses immediately
        composeRule.onNodeWithTag("passbook_manage_accounts_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissedCount)

        // Start renaming and type draft without saving -> Done prompts discard dialog
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(account.accountId)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountRenameButton(account.accountId)).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountNicknameInput(account.accountId))
            .performTextInput("Salary")
        composeRule.onNodeWithTag("passbook_manage_accounts_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(1, dismissedCount)

        // Keep editing keeps sheet & draft open
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)

        // Discard dismisses without saving nickname
        composeRule.onNodeWithTag("passbook_manage_accounts_done_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, dismissedCount)
        assertNull(savedNickname)
    }

    @Test
    @Suppress("LongMethod")
    fun `PassbookBudgetEditorDialog under hideBalances reveals, hides without dirtying, and preserves limit on month-only save`() {
        var dismissedCount = 0
        var savedLimitPaise: Long? = null
        var savedMonthOnly: Boolean? = null
        val existingBudget =
            PassbookBudgetConfig(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 500_000L,
            )

        var existingBudgets by mutableStateOf(listOf(existingBudget))

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = existingBudgets,
                    hideBalances = true,
                    onDismiss = { dismissedCount++ },
                    onSave = { category, limitPaise, monthOnly ->
                        savedLimitPaise = limitPaise
                        savedMonthOnly = monthOnly
                        val scopeKey =
                            category?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.name) }
                                ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
                        val yearMonth =
                            if (monthOnly) "2026-12" else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                        existingBudgets =
                            existingBudgets.filterNot { it.scopeKey == scopeKey && it.yearMonth == yearMonth } +
                            PassbookBudgetConfig(scopeKey = scopeKey, yearMonth = yearMonth, limitPaise = limitPaise)
                    },
                    onClear = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        // No plaintext limit leaked; hint and 48dp reveal button visible
        composeRule.onNodeWithText("5000", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_PRIVACY_HINT).assertIsDisplayed()

        val hiddenMatcher =
            SemanticsMatcher("stateDescription is Hidden") { node ->
                node.config.getOrElse(SemanticsProperties.StateDescription) { "" } == "Hidden"
            }
        val revealedMatcher =
            SemanticsMatcher("stateDescription is Revealed in this sheet") { node ->
                node.config.getOrElse(SemanticsProperties.StateDescription) { "" } == "Revealed in this sheet"
            }

        val revealBtn = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_REVEAL_BUTTON)
        revealBtn.assertIsDisplayed().assert(hiddenMatcher)
        val bounds = revealBtn.getUnclippedBoundsInRoot()
        assertTrue("Expected budget reveal toggle height >= 48dp", (bounds.bottom - bounds.top) >= 48.dp)

        // Reveal -> shows "5000"; Hide -> clears back to hidden hint; Cancel does NOT trigger discard dialog
        revealBtn.performClick()
        composeRule.waitForIdle()
        revealBtn.assert(revealedMatcher)
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("5000", substring = true)

        revealBtn.performClick()
        composeRule.waitForIdle()
        revealBtn.assert(hiddenMatcher)
        composeRule.onNodeWithText("5000", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_PRIVACY_HINT).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)

        // Toggle month-only and tap Save -> preserves existing 500_000L limit without validation error
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MONTH_ONLY_CHECKBOX).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_ERROR).assertDoesNotExist()
        assertEquals(500_000L, savedLimitPaise)
        assertEquals(true, savedMonthOnly)
        assertEquals(2, dismissedCount)

        // Switching scope to a category without a saved budget resets privacy reveal and hint
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.CATEGORY))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeChip(PassbookExpenseCategory.FOOD_AND_DINING))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_REVEAL_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_PRIVACY_HINT).assertDoesNotExist()
    }

    @Test
    fun `PassbookBudgetEditorDialog allows clean cancel after read-only category browsing`() {
        var dismissedCount = 0
        val overallBudget =
            PassbookBudgetConfig(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 500_000L,
            )
        val foodMonthOverride =
            PassbookBudgetConfig(
                scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                yearMonth = "2026-12",
                limitPaise = 200_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = listOf(overallBudget, foodMonthOverride),
                    hideBalances = false,
                    onDismiss = { dismissedCount++ },
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        // Browse to a category with a month-only override -> Cancel closes cleanly without discard dialog
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.CATEGORY))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeChip(PassbookExpenseCategory.FOOD_AND_DINING))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("2000", substring = true)

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)
    }

    @Test
    fun `PassbookBudgetEditorDialog guards dirty category switch and ignores active chip taps`() {
        var dismissedCount = 0
        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 500_000L,
                ),
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 200_000L,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = budgets,
                    hideBalances = false,
                    onDismiss = { dismissedCount++ },
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        // Dirty amount edit on Overall; tapping active Overall chip is a no-op
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextReplacement("7500")
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.OVERALL))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("7500", substring = true)

        // Tapping Category type opens discard dialog; Keep editing preserves edits
        val categoryTypeTag = PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.CATEGORY)
        composeRule.onNodeWithTag(categoryTypeTag).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("7500", substring = true)
        assertEquals(0, dismissedCount)

        // Confirming Discard switches to Category (Food & Dining) without dismissing editor; subsequent Cancel exits cleanly
        composeRule.onNodeWithTag(categoryTypeTag).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("2000", substring = true)
        assertEquals(0, dismissedCount)

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, dismissedCount)
    }
}
