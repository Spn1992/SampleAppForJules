package com.mysmsapp.privatesms.feature.finance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleSummary(): MonthlyPassbookSummary {
        val mandate =
            FinancialTransaction(
                id = "mandate-1",
                sourceSmsId = "SMS-M1",
                accountId = "acct-hdfc-1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.UPCOMING_MANDATE,
                mandateStatus = MandateLifecycleStatus.OPEN,
                umnOrMandateRef = "netflix@hdfcbank",
                merchantRaw = "NETFLIX INDIA",
                merchantNormalized = "netflix india",
                merchantDisplayName = "Netflix India",
                amountPaise = 64_900L,
                scheduledDebitEpochMillis = 1_764_586_400_000L,
                occurredAtEpochMillis = 1_764_500_000_000L,
                paymentRail = PaymentRail.UPI_AUTOPAY,
                direction = TransactionDirection.NOTICE,
            )
        val settled =
            FinancialTransaction(
                id = "txn-1",
                sourceSmsId = "SMS-T1",
                accountId = "acct-hdfc-1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 50_000L,
                occurredAtEpochMillis = 1_764_400_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        return MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 100_000L,
            settledExpenseCount = 1,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = emptyList(),
            openUpcomingMandates = listOf(mandate),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = listOf(settled),
            allTransactions = listOf(mandate, settled),
            syncedReminders = emptyList(),
            spendChartBuckets =
                listOf(
                    SpendBreakdownBucket("autopay_settled", "AutoPay Settled", 60_000L, 0.6f),
                    SpendBreakdownBucket("rupay_credit_upi", "RuPay Credit UPI", 40_000L, 0.4f),
                ),
        )
    }

    @Test
    fun passbookLockButton_updatesContentDescriptionAndStateDescriptionWhenLockedToggles() {
        composeRule.setContent {
            var isLocked by remember { mutableStateOf(false) }
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = sampleSummary(),
                            isFinanceLockEnabled = true,
                            isFinanceLocked = isLocked,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = { isLocked = !isLocked },
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        val unlockedNode = composeRule.onNodeWithTag("toggle_finance_lock").fetchSemanticsNode()
        val unlockedDesc = unlockedNode.config[SemanticsProperties.ContentDescription].joinToString()
        val unlockedState = unlockedNode.config[SemanticsProperties.StateDescription]
        assertTrue(unlockedDesc.isNotBlank())
        assertTrue(unlockedState.contains("Unlocked", ignoreCase = true))

        composeRule.onNodeWithTag("toggle_finance_lock").performClick()
        composeRule.waitForIdle()

        val lockedNode = composeRule.onNodeWithTag("toggle_finance_lock").fetchSemanticsNode()
        val lockedDesc = lockedNode.config[SemanticsProperties.ContentDescription].joinToString()
        val lockedState = lockedNode.config[SemanticsProperties.StateDescription]
        assertNotEquals(unlockedDesc, lockedDesc)
        assertNotEquals(unlockedState, lockedState)
        assertTrue(lockedDesc.contains("locked", ignoreCase = true))
        assertEquals("Locked", lockedState)
    }

    @Test
    fun passbookSpendBarRowsAndLedgerChips_exposeRequiredAccessibilitySemantics() {
        composeRule.setContent {
            var selectedTxnId by remember { mutableStateOf<String?>(null) }
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = sampleSummary(),
                            selectedTransactionId = selectedTxnId,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedTxnId = it },
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Spend breakdown bar contentDescription summarizes buckets, percentages, and amounts
        val barNode = composeRule.onNodeWithTag("spend_breakdown_bar").fetchSemanticsNode()
        val barDescription = barNode.config[SemanticsProperties.ContentDescription].joinToString()
        assertTrue("Spend bar description must include AutoPay Settled: $barDescription", barDescription.contains("AutoPay Settled"))
        assertTrue("Spend bar description must include 60%: $barDescription", barDescription.contains("60%"))
        assertTrue("Spend bar description must include ₹600: $barDescription", barDescription.contains("₹600"))
        assertTrue("Spend bar description must include RuPay Credit UPI: $barDescription", barDescription.contains("RuPay Credit UPI"))
        assertTrue("Spend bar description must include 40%: $barDescription", barDescription.contains("40%"))
        assertTrue("Spend bar description must include ₹400: $barDescription", barDescription.contains("₹400"))

        // Switch to Budgets & Bills tab: mandate row exposes Role.Button + onClickLabel
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        val mandateRow = composeRule.onNodeWithTag("mandate_row_SMS-M1")
        mandateRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(
            "Inspect upcoming AutoPay mandate",
            mandateRow.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )

        // Switch to Activity tab: transaction row exposes Role.Button + onClickLabel
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_SMS-T1"))
        val txnRow = composeRule.onNodeWithTag("txn_row_SMS-T1")
        txnRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(
            "Inspect transaction details",
            txnRow.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )

        // Open detail overlay and verify ledger state chips expose Role.RadioButton + Selected inside SelectableGroup
        txnRow.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        val groups =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
                ).fetchSemanticsNodes()
        assertTrue("Ledger state chips must be inside a SelectableGroup", groups.isNotEmpty())

        composeRule
            .onNodeWithTag("state_chip_POSTED_EXPENSE")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("state_chip_INTERNAL_TRANSFER")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        composeRule.onNodeWithTag("state_chip_INTERNAL_TRANSFER").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("state_chip_INTERNAL_TRANSFER").assertIsSelected()
        composeRule.onNodeWithTag("state_chip_POSTED_EXPENSE").assertIsNotSelected()
    }

    @Test
    fun netSpendHeroCard_omitsMiddotWhenMonthLabelIsBlankAndShowsItWhenPresent() {
        val monthLabelState = mutableStateOf("   ")
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = sampleSummary().copy(monthLabel = monthLabelState.value),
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
        composeRule.onNodeWithTag("net_spend_title").assertTextEquals("Net Spend")

        monthLabelState.value = "Nov 2026"
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("net_spend_title").assertTextEquals("Net Spend · Nov 2026")
    }

    @Test
    fun passbookUiState_memoizesComputedSelectors() {
        val account =
            FinancialAccountRef(
                accountId = "acct-hdfc-1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                displayName = "HDFC ··1234",
                reportedBalancePaise = 250_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1_764_400_000_000L,
                lastSmsId = "SMS-T1",
            )
        val summary = sampleSummary().copy(accounts = listOf(account))
        val sms =
            PassbookSmsRecord(
                smsId = "SMS-T1",
                senderAddress = "AX-HDFCBK-S",
                body = "Debited INR 500 at Swiggy",
                timestampEpochMillis = 1_764_400_000_000L,
                category = "TRANSACTIONS",
            )
        val state =
            PassbookUiState(
                messages = listOf(sms),
                summary = summary,
                selectedAccountId = "acct-hdfc-1234",
                selectedTransactionId = "txn-1",
            )

        assertSame(state.selectedAccount, state.selectedAccount)
        assertSame(state.filteredSettledActivity, state.filteredSettledActivity)
        assertSame(state.filteredMandateCaps, state.filteredMandateCaps)
        assertSame(state.selectedTransaction, state.selectedTransaction)
        assertSame(state.selectedSourceSms, state.selectedSourceSms)
        assertEquals("acct-hdfc-1234", state.selectedAccount?.accountId)
        assertEquals(1, state.filteredSettledActivity.size)
        assertEquals("SMS-T1", state.selectedSourceSms?.smsId)
    }

    @Test
    fun passbookScreen_virtualizesSettledActivityRowsInLazyColumn() {
        val manyTxns =
            (0 until 60).map { idx ->
                FinancialTransaction(
                    id = "txn-$idx",
                    sourceSmsId = "SMS-$idx",
                    accountId = "acct-hdfc-1234",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    merchantRaw = "MERCHANT $idx",
                    merchantNormalized = "merchant $idx",
                    merchantDisplayName = "Merchant $idx",
                    amountPaise = 10_000L + idx * 100L,
                    occurredAtEpochMillis = 1_764_400_000_000L - idx * 60_000L,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                )
            }
        val summary =
            sampleSummary().copy(
                openUpcomingMandates = emptyList(),
                settledActivity = manyTxns,
                allTransactions = manyTxns,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = PassbookUiState(messages = emptyList(), summary = summary),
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
            .performScrollToNode(hasTestTag("txn_row_SMS-0"))
        composeRule.onNodeWithTag("txn_row_SMS-0").assertIsDisplayed()
        // Far offscreen item is not eagerly composed in LazyColumn
        composeRule.onNodeWithTag("txn_row_SMS-59").assertDoesNotExist()

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_SMS-59"))
        composeRule.onNodeWithTag("txn_row_SMS-59").assertIsDisplayed()
    }

    @Test
    fun categoryOverrideSelector_keepsAddAndDeleteActionsOutsideSelectableGroup() {
        val petsCategory = PassbookCustomCategory(id = "custom-pets", label = "Pets")
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = sampleSummary(),
                            selectedTransactionId = "txn-1",
                            customCategories = listOf(petsCategory),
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

        val selectableGroupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)

        // Auto, built-in, and custom category chips sit inside SelectableGroup with Role.RadioButton
        listOf(
            "category_chip_AUTO",
            "category_chip_FOOD_AND_DINING",
            "category_chip_${petsCategory.key.rawKey}",
        ).forEach { tag ->
            composeRule
                .onNode(hasTestTag(tag) and hasAnyAncestor(selectableGroupMatcher))
                .performScrollTo()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        // + Custom category chip sits outside SelectableGroup with Role.Button
        composeRule
            .onNodeWithTag("category_add_custom_chip")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule
            .onNode(hasTestTag("category_add_custom_chip") and hasAnyAncestor(selectableGroupMatcher))
            .assertDoesNotExist()

        // Custom-category delete IconButton sits outside SelectableGroup with Role.Button
        composeRule
            .onNodeWithTag("category_delete_${petsCategory.id}")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule
            .onNode(hasTestTag("category_delete_${petsCategory.id}") and hasAnyAncestor(selectableGroupMatcher))
            .assertDoesNotExist()
    }
}
