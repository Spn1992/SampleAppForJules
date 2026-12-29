package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN982ManualAccountTransferTest {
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

    private val sampleBankAccount =
        FinancialAccountRef(
            accountId = "bank_hdfc_4321",
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··4321",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            reportedBalancePaise = 2_500_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_765_000_000_000L,
            lastSmsId = "sms_1",
        )

    private val sampleFixedDeposit =
        PassbookManualAccount(
            accountId = "manual_fd_1",
            name = "SBI Fixed Deposit",
            side = PassbookManualAccountSide.ASSET,
            category = PassbookManualAccountCategory.FIXED_DEPOSIT,
            currentBalancePaise = 5_000_000L,
            createdAtEpochMillis = 1_760_000_000_000L,
            updatedAtEpochMillis = 1_760_000_000_000L,
        )

    private val sampleHomeLoan =
        PassbookManualAccount(
            accountId = "manual_loan_1",
            name = "Home Loan",
            side = PassbookManualAccountSide.LIABILITY,
            category = PassbookManualAccountCategory.HOME_LOAN,
            currentBalancePaise = 20_000_000L,
            createdAtEpochMillis = 1_760_000_000_000L,
            updatedAtEpochMillis = 1_760_000_000_000L,
        )

    @Test
    fun manualTransfer_mapsToInternalTransferNeutralWithZeroSpendAndIncomeImpact() {
        val transfer =
            ManualCashExpense(
                id = "cash_transfer_atm",
                merchantName = "ATM Withdrawal",
                amountPaise = 500_000L,
                category = null,
                occurredAtEpochMillis = 1_765_200_000_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountId = sampleBankAccount.accountId,
                institution = sampleBankAccount.institution,
                accountKind = sampleBankAccount.accountKind,
                last4 = sampleBankAccount.last4,
                counterpartyAccountId = MANUAL_CASH_ACCOUNT_ID,
            )

        assertTrue(transfer.isTransfer)
        assertFalse(transfer.isCashWalletEntry)
        assertTrue(transfer.involvesCashWallet)

        val txn = transfer.toFinancialTransaction()
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, txn.state)
        assertEquals(TransactionDirection.NEUTRAL, txn.direction)
        assertEquals(sampleBankAccount.accountId, txn.accountId)
        assertEquals(MANUAL_CASH_ACCOUNT_ID, txn.counterpartyAccountId)
        assertEquals(sampleBankAccount.institution, txn.institution)
        assertEquals(AccountKind.BANK_ACCOUNT, txn.accountKind)
        assertEquals("4321", txn.last4)
        assertEquals(PaymentRail.UPI, txn.paymentRail)
        assertFalse(txn.countsTowardMonthlySpend)
        assertFalse(txn.countsTowardMonthlyIncome)
    }

    @Test
    fun localMetadataCodec_roundTripsAccountAndTransferFieldsAndDecodesLegacyCashJson() {
        val legacyJson =
            """
            [
              {
                "id": "cash_old_1",
                "merchantName": "Chai",
                "amountPaise": 2500,
                "occurredAtEpochMillis": 1765000000000
              }
            ]
            """.trimIndent()
        val legacyDecoded = PassbookLocalMetadataCodec.decodeManualExpenses(legacyJson)
        assertEquals(1, legacyDecoded.size)
        assertEquals(MANUAL_CASH_ACCOUNT_ID, legacyDecoded.single().accountId)
        assertEquals(MANUAL_CASH_INSTITUTION, legacyDecoded.single().institution)
        assertEquals(AccountKind.WALLET, legacyDecoded.single().accountKind)
        assertEquals(MANUAL_CASH_LAST4, legacyDecoded.single().last4)
        assertNull(legacyDecoded.single().counterpartyAccountId)
        assertFalse(legacyDecoded.single().adjustsManualNetWorthBalance)

        val transfer =
            ManualCashExpense(
                id = "cash_tx_1",
                merchantName = "Bank to Cash",
                amountPaise = 100_000L,
                category = PassbookExpenseCategory.OTHER,
                occurredAtEpochMillis = 1_765_300_000_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountId = "bank_hdfc_4321",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                counterpartyAccountId = MANUAL_CASH_ACCOUNT_ID,
                adjustsManualNetWorthBalance = true,
            )
        val encoded = PassbookLocalMetadataCodec.encodeManualExpenses(listOf(transfer))
        val decoded = PassbookLocalMetadataCodec.decodeManualExpenses(encoded).single()
        assertEquals("bank_hdfc_4321", decoded.accountId)
        assertEquals("HDFC Bank", decoded.institution)
        assertEquals(AccountKind.BANK_ACCOUNT, decoded.accountKind)
        assertEquals("4321", decoded.last4)
        assertEquals(MANUAL_CASH_ACCOUNT_ID, decoded.counterpartyAccountId)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, decoded.state)
        assertEquals(TransactionDirection.NEUTRAL, decoded.direction)
        assertNull(decoded.category)
        assertTrue(decoded.adjustsManualNetWorthBalance)
    }

    @Test
    fun store_rejectsSelfTransferAndMasksUnmaskedLast4() {
        val store = InMemoryPassbookLocalMetadataStore(clockMillis = { 1_765_400_000_000L })
        store.upsertManualCashExpense(
            ManualCashExpense(
                id = "cash_self",
                merchantName = "Invalid Self Transfer",
                amountPaise = 50_000L,
                occurredAtEpochMillis = 1_765_400_000_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountId = "bank_hdfc_4321",
                counterpartyAccountId = "bank_hdfc_4321",
            ),
        )
        assertTrue(store.manualCashExpenses.value.isEmpty())

        store.upsertManualCashExpense(
            ManualCashExpense(
                id = "cash_valid",
                merchantName = "Card Coffee",
                amountPaise = 20_000L,
                occurredAtEpochMillis = 1_765_400_000_000L,
                accountId = "card_icici_9988",
                institution = "ICICI",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "4532015112839988",
            ),
        )
        assertEquals(1, store.manualCashExpenses.value.size)
        assertEquals(
            "9988",
            store.manualCashExpenses.value
                .single()
                .last4,
        )
    }

    @Test
    fun calculateCashWalletRunningBalance_creditsDestinationDebitsSourceAndIgnoresOtherAccounts() {
        val effectiveDate = 1_765_000_000_000L
        val opening = CashWalletOpeningBalance(openingBalancePaise = 300_000L, effectiveDateEpochMillis = effectiveDate)

        val entries =
            listOf(
                // Bank -> Cash transfer: +200,000
                ManualCashExpense(
                    id = "cash_in",
                    merchantName = "ATM Withdrawal",
                    amountPaise = 200_000L,
                    occurredAtEpochMillis = effectiveDate + 1_000L,
                    state = FinancialTransactionState.INTERNAL_TRANSFER,
                    direction = TransactionDirection.NEUTRAL,
                    accountId = sampleBankAccount.accountId,
                    institution = sampleBankAccount.institution,
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4321",
                    counterpartyAccountId = MANUAL_CASH_ACCOUNT_ID,
                ),
                // Cash -> Bank transfer: -75,000
                ManualCashExpense(
                    id = "cash_out",
                    merchantName = "Cash Deposit",
                    amountPaise = 75_000L,
                    occurredAtEpochMillis = effectiveDate + 2_000L,
                    state = FinancialTransactionState.INTERNAL_TRANSFER,
                    direction = TransactionDirection.NEUTRAL,
                    accountId = MANUAL_CASH_ACCOUNT_ID,
                    counterpartyAccountId = sampleBankAccount.accountId,
                ),
                // Bank -> FD transfer: 0 impact on Cash Wallet
                ManualCashExpense(
                    id = "cash_other_transfer",
                    merchantName = "FD Topup",
                    amountPaise = 1_000_000L,
                    occurredAtEpochMillis = effectiveDate + 3_000L,
                    state = FinancialTransactionState.INTERNAL_TRANSFER,
                    direction = TransactionDirection.NEUTRAL,
                    accountId = sampleBankAccount.accountId,
                    counterpartyAccountId = sampleFixedDeposit.accountId,
                ),
                // Direct bank expense: 0 impact on Cash Wallet
                ManualCashExpense(
                    id = "cash_bank_debit",
                    merchantName = "Bank Debit",
                    amountPaise = 40_000L,
                    occurredAtEpochMillis = effectiveDate + 4_000L,
                    direction = TransactionDirection.DEBIT,
                    accountId = sampleBankAccount.accountId,
                ),
                // Direct Cash expense: -25,000
                ManualCashExpense(
                    id = "cash_expense",
                    merchantName = "Snacks",
                    amountPaise = 25_000L,
                    occurredAtEpochMillis = effectiveDate + 5_000L,
                    direction = TransactionDirection.DEBIT,
                ),
            )

        // 300,000 + 200,000 - 75,000 - 25,000 = 400,000
        assertEquals(400_000L, calculateCashWalletRunningBalancePaise(opening, entries))
        assertEquals(400_000L, computeCashWalletRunningBalancePaise(opening, entries))
    }

    @Test
    fun manualNetWorthBalanceAdjustment_handlesAssetAndLiabilityAndOptOut() {
        val transferToFd =
            ManualCashExpense(
                id = "cash_fd_topup",
                merchantName = "FD Deposit",
                amountPaise = 250_000L,
                occurredAtEpochMillis = 1_765_500_000_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountId = sampleBankAccount.accountId,
                counterpartyAccountId = sampleFixedDeposit.accountId,
            )
        assertEquals(250_000L, computeManualAccountBalanceDeltaPaise(sampleFixedDeposit, transferToFd))

        val adjustedAsset =
            applyManualEntryBalanceAdjustments(
                manualAccounts = listOf(sampleFixedDeposit, sampleHomeLoan),
                entry = transferToFd,
                applyAdjustment = true,
            )
        assertEquals(5_250_000L, adjustedAsset[0].currentBalancePaise)
        assertEquals(20_000_000L, adjustedAsset[1].currentBalancePaise)

        // Opt-out leaves balances unchanged
        val unadjusted =
            applyManualEntryBalanceAdjustments(
                manualAccounts = listOf(sampleFixedDeposit),
                entry = transferToFd,
                applyAdjustment = false,
            )
        assertEquals(5_000_000L, unadjusted.single().currentBalancePaise)

        // Paying a manual liability decreases its owed balance
        val payLoan =
            ManualCashExpense(
                id = "cash_loan_pay",
                merchantName = "Home Loan EMI",
                amountPaise = 300_000L,
                occurredAtEpochMillis = 1_765_600_000_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountId = sampleBankAccount.accountId,
                counterpartyAccountId = sampleHomeLoan.accountId,
            )
        assertEquals(-300_000L, computeManualAccountBalanceDeltaPaise(sampleHomeLoan, payLoan))
        val adjustedLoan =
            applyManualEntryBalanceAdjustments(
                manualAccounts = listOf(sampleHomeLoan),
                entry = payLoan,
                applyAdjustment = true,
            )
        assertEquals(19_700_000L, adjustedLoan.single().currentBalancePaise)
    }

    @Test
    @Suppress("LongMethod")
    fun editorSheet_transferModeHidesCategoryRejectsSameAccountAndPersistsNetWorthAdjustmentFlag() {
        var savedEntry: ManualCashExpense? = null

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_765_500_000_000L,
                    availableAccounts = listOf(sampleBankAccount),
                    manualAccounts = listOf(sampleFixedDeposit),
                    onDismiss = {},
                    onSave = { savedEntry = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Switch to Transfer mode -> category selector disappears, From/To pickers appear
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIRECTION_TRANSFER_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.CATEGORY_AUTO_CHIP).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SOURCE_ACCOUNT_PICKER_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DESTINATION_ACCOUNT_PICKER_BUTTON).assertIsDisplayed()

        // Pick HDFC Bank as source and HDFC Bank as destination -> same-account error blocks save
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SOURCE_ACCOUNT_PICKER_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.ACCOUNT_PICKER_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.accountPickerOption(sampleBankAccount.accountId)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DESTINATION_ACCOUNT_PICKER_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.accountPickerOption(sampleBankAccount.accountId)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performScrollTo().performTextInput("1500")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAME_ACCOUNT_ERROR).performScrollTo().assertIsDisplayed()
        assertNull(savedEntry)

        // Change destination to SBI Fixed Deposit (manual Net Worth asset) -> toggle appears, save persists flag
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.DESTINATION_ACCOUNT_PICKER_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.accountPickerOption(sampleFixedDeposit.accountId)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.ADJUST_NET_WORTH_BALANCE_TOGGLE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        val saved = requireNotNull(savedEntry)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, saved.state)
        assertEquals(TransactionDirection.NEUTRAL, saved.direction)
        assertNull(saved.category)
        assertEquals(sampleBankAccount.accountId, saved.accountId)
        assertEquals(sampleFixedDeposit.accountId, saved.counterpartyAccountId)
        assertEquals(150_000L, saved.amountPaise)
        assertTrue(saved.adjustsManualNetWorthBalance)
    }

    @Test
    fun editorSheet_editingUnadjustedNetWorthEntryInitializesToggleOff() {
        val existingUnadjusted =
            ManualCashExpense(
                id = "cash_unadjusted_fd",
                merchantName = "FD Topup",
                amountPaise = 100_000L,
                occurredAtEpochMillis = 1_765_500_000_000L,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
                direction = TransactionDirection.NEUTRAL,
                accountId = sampleBankAccount.accountId,
                institution = sampleBankAccount.institution,
                accountKind = sampleBankAccount.accountKind,
                last4 = sampleBankAccount.last4,
                counterpartyAccountId = sampleFixedDeposit.accountId,
                adjustsManualNetWorthBalance = false,
            )
        var savedEntry: ManualCashExpense? = null

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManualCashEditorSheet(
                    existingExpense = existingUnadjusted,
                    defaultEpochMillis = 1_765_500_000_000L,
                    availableAccounts = listOf(sampleBankAccount),
                    manualAccounts = listOf(sampleFixedDeposit),
                    onDismiss = {},
                    onSave = { savedEntry = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.ADJUST_NET_WORTH_BALANCE_TOGGLE)
            .performScrollTo()
            .assertIsNotSelected()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertFalse(requireNotNull(savedEntry).adjustsManualNetWorthBalance)
    }

    @Test
    fun passbookScreen_manualEditorDisplaysCashSmsWithNicknameAndManualNetWorthAccounts() {
        val summary =
            MonthlyPassbookSummary(
                monthLabel = "December 2026",
                netSpendPaise = 0L,
                settledExpenseCount = 0,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                accounts = listOf(sampleBankAccount),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = emptyList(),
                allTransactions = emptyList(),
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        val uiState =
            PassbookUiState(
                isLoading = false,
                referenceTimeMillis = 1_765_500_000_000L,
                messages = emptyList(),
                summary = summary,
                manualAccounts = listOf(sampleFixedDeposit),
                accountNicknames = mapOf(sampleBankAccount.accountId to "Primary Salary Bank"),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = uiState,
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
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookManualCashTestTags.ADD_CASH_BUTTON))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.ADD_CASH_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.ACCOUNT_PICKER_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.accountPickerOption(MANUAL_CASH_ACCOUNT_ID)).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.accountPickerOption(sampleBankAccount.accountId)).assertIsDisplayed()
        composeRule.onNodeWithText("Primary Salary Bank").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.accountPickerOption(sampleFixedDeposit.accountId)).assertIsDisplayed()
    }

    @Test
    fun editorSheet_accountSelectorsExposeLabeledContentDescriptionAndPoliteSameAccountError() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_765_500_000_000L,
                    availableAccounts = listOf(sampleBankAccount),
                    manualAccounts = listOf(sampleFixedDeposit),
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        composeRule.waitForIdle()

        val accountNode = composeRule.onNodeWithTag(PassbookManualCashTestTags.ACCOUNT_PICKER_BUTTON).fetchSemanticsNode()
        assertEquals(
            listOf("Account: $MANUAL_CASH_DISPLAY_NAME"),
            accountNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(accountNode.config.getOrNull(SemanticsProperties.StateDescription))
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIRECTION_TRANSFER_CHIP).performClick()
        composeRule.waitForIdle()

        val sourceNode = composeRule.onNodeWithTag(PassbookManualCashTestTags.SOURCE_ACCOUNT_PICKER_BUTTON).fetchSemanticsNode()
        assertEquals(
            listOf("From account: $MANUAL_CASH_DISPLAY_NAME"),
            sourceNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(sourceNode.config.getOrNull(SemanticsProperties.StateDescription))

        val destNode = composeRule.onNodeWithTag(PassbookManualCashTestTags.DESTINATION_ACCOUNT_PICKER_BUTTON).fetchSemanticsNode()
        assertEquals(
            listOf("To account: ${sampleBankAccount.displayName}"),
            destNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(destNode.config.getOrNull(SemanticsProperties.StateDescription))
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DESTINATION_ACCOUNT_PICKER_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.accountPickerOption(MANUAL_CASH_ACCOUNT_ID)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.SAME_ACCOUNT_ERROR)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun editorSheet_transferDestinationPlaceholderExposesFieldLabelInContentDescription() {
        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_765_500_000_000L,
                    availableAccounts = emptyList(),
                    manualAccounts = emptyList(),
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIRECTION_TRANSFER_CHIP).performClick()
        composeRule.waitForIdle()

        val destNode =
            composeRule
                .onNodeWithTag(PassbookManualCashTestTags.DESTINATION_ACCOUNT_PICKER_BUTTON)
                .fetchSemanticsNode()
        assertEquals(
            listOf("To account: Select account"),
            destNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(destNode.config.getOrNull(SemanticsProperties.StateDescription))
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET)
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
    }
}
