package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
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
import org.junit.Assert.assertNull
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
@Config(sdk = [34], qualifiers = "w390dp-h780dp-xxhdpi")
class TransactionDetailUnsavedValidationTest {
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

    private fun smsFixture(): Pair<PassbookSmsRecord, FinancialTransaction> {
        val sms =
            PassbookSmsRecord(
                smsId = "sms-val-1",
                senderAddress = "AX-HDFCBK",
                body = "Rs.500.00 spent on HDFC Bank A/c XX4321 at Swiggy",
                timestampEpochMillis = 1_765_000_000_000L,
            )
        val txn =
            FinancialTransaction(
                id = "txn-val-1",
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
        return sms to txn
    }

    private fun manualCashFixture(): Pair<ManualCashExpense, FinancialTransaction> {
        val expense =
            ManualCashExpense(
                id = "cash-val-1",
                merchantName = "Metro Card",
                amountPaise = 50_000L,
                category = PassbookExpenseCategory.TRAVEL,
                occurredAtEpochMillis = 1_765_000_000_000L,
            )
        return expense to expense.toFinancialTransaction()
    }

    private fun summaryWith(vararg txns: FinancialTransaction): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Dec 2026",
            netSpendPaise = txns.first().amountPaise,
            settledExpenseCount = txns.size,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = txns.toList(),
            allTransactions = txns.toList(),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    @Test
    @Suppress("LongMethod")
    fun `invalid category splits disable Save, hide masked amounts, and recover across DISMISS and OPEN_SOURCE_SMS`() {
        val (sms, txn) = smsFixture()
        var selectedId by mutableStateOf<String?>(txn.id)
        var openedSmsId: String? = null
        var annotationSaves = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(sms),
                            summary = summaryWith(txn),
                            selectedTransactionId = selectedId,
                            hideBalances = true,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedId = it },
                    onApplyOverride = { _, _, _ -> },
                    onSaveTransactionCategorySplitsAnnotation = { _, _, _, _, _, _ -> annotationSaves++ },
                    onOpenSourceSms = { openedSmsId = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Enter invalid split total while hideBalances = true
        composeRule.onNodeWithTag("detail_split_categories_toggle_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_leg_amount_0").performScrollTo().performTextReplacement("100")
        composeRule.waitForIdle()

        // Expand More details and scroll down to tap Open in All Messages (OPEN_SOURCE_SMS exit path)
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Dialog blocks save, shows plain-language split issue, and does NOT reveal masked "500" amount
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_validation_issues").assertIsDisplayed()
        composeRule.onNodeWithText("Category splits:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("500", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").assertIsEnabled()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").assertIsEnabled()
        assertNull(openedSmsId)
        assertEquals(0, annotationSaves)

        // Tapping Keep editing closes dialog and scrolls invalid splits editor into view
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_category_splits_editor").assertIsDisplayed()
        assertNull(openedSmsId)
        assertEquals(txn.id, selectedId)

        // DISMISS exit path with invalid splits -> Discard drops edits and closes sheet
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        assertNull(selectedId)
        assertEquals(0, annotationSaves)

        // Re-open, enter invalid split, OPEN_SOURCE_SMS -> Discard navigates without saving
        selectedId = txn.id
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_categories_toggle_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_leg_amount_0").performScrollTo().performTextReplacement("100")
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        assertEquals(sms.smsId, openedSmsId)
        assertEquals(0, annotationSaves)
    }

    @Test
    @Suppress("LongMethod")
    fun `invalid category splits and personal share guard EDIT_MANUAL_CASH exit path`() {
        val (expense, txn) = manualCashFixture()
        var selectedId by mutableStateOf<String?>(txn.id)
        var annotationSaves = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summaryWith(txn),
                            manualCashExpenses = listOf(expense),
                            selectedTransactionId = selectedId,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedId = it },
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSaveTransactionCategorySplitsAnnotation = { _, _, _, _, _, _ -> annotationSaves++ },
                    onSaveManualCashExpense = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Make splits invalid and tap Edit cash
        composeRule.onNodeWithTag("detail_split_categories_toggle_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_leg_amount_0").performScrollTo().performTextReplacement("100")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_edit_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Category splits:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertDoesNotExist()

        // Keep editing keeps detail sheet open without launching cash editor
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertDoesNotExist()
        assertEquals(txn.id, selectedId)

        // Clear splits, enter invalid personal share, collapse More details, then tap Edit cash
        composeRule.onNodeWithTag("detail_category_splits_clear_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_personal_share_input").performScrollTo().performTextReplacement("999")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_edit_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Your share:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_content").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_personal_share_input").assertIsDisplayed()

        // Discard launches manual cash editor without persisting invalid edits
        composeRule.onNodeWithTag("detail_edit_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()
        assertEquals(0, annotationSaves)
    }

    @Test
    @Suppress("LongMethod")
    fun `invalid personal share disables Save, expands More details on Keep editing, and discards cleanly`() {
        val (sms, txn) = smsFixture()
        var selectedId by mutableStateOf<String?>(txn.id)
        var openedSmsId: String? = null
        var annotationSaves = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(sms),
                            summary = summaryWith(txn),
                            selectedTransactionId = selectedId,
                            hideBalances = true,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedId = it },
                    onApplyOverride = { _, _, _ -> },
                    onSaveTransactionCategorySplitsAnnotation = { _, _, _, _, _, _ -> annotationSaves++ },
                    onOpenSourceSms = { openedSmsId = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Expand More details, enter personal share exceeding transaction amount, then collapse More details
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_personal_share_input").performScrollTo().performTextReplacement("999")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_content").assertDoesNotExist()

        // Tap Close -> dialog disables Save, names Your share, and hides masked transaction amount
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Your share:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("500", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()

        // Tap Keep editing -> expands More details and brings personal share field into view
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_more_details_content").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_personal_share_input").assertIsDisplayed()

        // Also verify invalid text ("abc") blocks OPEN_SOURCE_SMS and Discard navigates cleanly
        composeRule.onNodeWithTag("detail_personal_share_input").performScrollTo().performTextReplacement("abc")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Your share:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        assertNull(openedSmsId)

        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        assertEquals(sms.smsId, openedSmsId)
        assertEquals(0, annotationSaves)
    }

    @Test
    @Suppress("LongMethod")
    fun `invalid amount override disables Save, expands More details on Keep editing, and discards on DISMISS and OPEN_SOURCE_SMS`() {
        val (sms, txn) = smsFixture()
        var selectedId by mutableStateOf<String?>(txn.id)
        var openedSmsId: String? = null
        var overrideSaves = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(sms),
                            summary = summaryWith(txn),
                            selectedTransactionId = selectedId,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedId = it },
                    onApplyOverride = { _, _, _ -> overrideSaves++ },
                    onApplyOverrideWithAmount = { _, _, _, _ -> overrideSaves++ },
                    onOpenSourceSms = { openedSmsId = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Expand More details, enter invalid amount override ("0"), collapse More details
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_amount_override_input").performScrollTo().performTextReplacement("0")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_content").assertDoesNotExist()

        // Tap Close -> dialog disables Save and names Transaction amount
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Transaction amount:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()

        // Keep editing expands More details and brings amount override input into view
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_content").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_amount_override_input").assertIsDisplayed()

        // OPEN_SOURCE_SMS -> Save disabled, Discard navigates without persisting
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        assertEquals(sms.smsId, openedSmsId)
        assertEquals(0, overrideSaves)

        // DISMISS -> Discard closes sheet without persisting
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        assertNull(selectedId)
        assertEquals(0, overrideSaves)
    }

    @Test
    fun `valid override save before OPEN_SOURCE_SMS persists override and navigates without unexpectedly dismissing sheet`() {
        val (sms, txn) = smsFixture()
        var selectedId by mutableStateOf<String?>(txn.id)
        var dismissCalled = false
        var savedMerchant: String? = null
        var savedAmountPaise: Long? = null
        var openedSmsId: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(sms),
                            summary = summaryWith(txn),
                            selectedTransactionId = selectedId,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { id ->
                        if (id == null) dismissCalled = true
                        selectedId = id
                    },
                    onApplyOverride = { _, _, _ -> },
                    onApplyOverrideWithAmount = { _, _, merchant, amountPaise ->
                        savedMerchant = merchant
                        savedAmountPaise = amountPaise
                    },
                    onOpenSourceSms = { openedSmsId = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Edit merchant name and valid amount override, then tap Open in All Messages -> Save changes
        composeRule.onNodeWithTag("merchant_override_input").performScrollTo().performTextReplacement("Swiggy Dineout")
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_amount_override_input").performScrollTo().performTextReplacement("625")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_source_sms_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals("Swiggy Dineout", savedMerchant)
        assertEquals(62_500L, savedAmountPaise)
        assertEquals(sms.smsId, openedSmsId)
        assertFalse("commitBufferedChanges(false) should not call onSelectTransaction(null)", dismissCalled)
    }

    @Test
    @Suppress("LongMethod")
    fun `paired transaction navigation bypasses dialog when clean and guards Keep editing, Save, and Discard`() {
        val (debitSms, debitTxn) = smsFixture()
        val (refundSms, refundTxn, link) = pairedRefundFixture(debitTxn)
        var selectedId by mutableStateOf<String?>(debitTxn.id)
        var dismissCalled = false
        var savedNote: String? = null
        var annotationSaves = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(debitSms, refundSms),
                            summary = summaryWith(debitTxn, refundTxn),
                            refundLinks = listOf(link),
                            selectedTransactionId = selectedId,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { id ->
                        if (id == null) dismissCalled = true
                        selectedId = id
                    },
                    onApplyOverride = { _, _, _ -> },
                    onSaveTransactionCategorySplitsAnnotation = { _, note, _, _, _, _ ->
                        annotationSaves++
                        savedNote = note
                    },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Clean paired navigation jumps directly without prompting (More details auto-expands for linked refunds)
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.openPairedButton(refundTxn.id)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertDoesNotExist()
        assertEquals(refundTxn.id, selectedId)

        // Switch back to debit, make a valid edit, and verify Keep editing stays on debit with edits intact
        selectedId = debitTxn.id
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_note_input").performScrollTo().performTextReplacement("Refund expected")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.openPairedButton(refundTxn.id)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsEnabled()
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertDoesNotExist()
        assertEquals(debitTxn.id, selectedId)
        assertEquals(0, annotationSaves)

        // Tap paired button again -> Save and continue commits edits and navigates without dismissing
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.openPairedButton(refundTxn.id)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals("Refund expected", savedNote)
        assertEquals(1, annotationSaves)
        assertEquals(refundTxn.id, selectedId)
        assertFalse("commitBufferedChanges(false) should not call onSelectTransaction(null)", dismissCalled)

        // Switch back, edit note, tap paired button -> Discard navigates without saving
        selectedId = debitTxn.id
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_note_input").performScrollTo().performTextReplacement("Throwaway edit")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.openPairedButton(refundTxn.id)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        assertEquals(refundTxn.id, selectedId)
        assertEquals(1, annotationSaves)
        assertEquals("Refund expected", savedNote)
    }

    @Test
    fun `invalid edits disable Save on paired transaction navigation and recover via Keep editing or Discard`() {
        val (debitSms, debitTxn) = smsFixture()
        val (refundSms, refundTxn, link) = pairedRefundFixture(debitTxn)
        var selectedId by mutableStateOf<String?>(debitTxn.id)
        var annotationSaves = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = listOf(debitSms, refundSms),
                            summary = summaryWith(debitTxn, refundTxn),
                            refundLinks = listOf(link),
                            selectedTransactionId = selectedId,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedId = it },
                    onApplyOverride = { _, _, _ -> },
                    onSaveTransactionCategorySplitsAnnotation = { _, _, _, _, _, _ -> annotationSaves++ },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_split_categories_toggle_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_leg_amount_0").performScrollTo().performTextReplacement("100")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.openPairedButton(refundTxn.id)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_validation_issues").assertIsDisplayed()
        composeRule.onNodeWithText("Category splits:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        assertEquals(debitTxn.id, selectedId)

        // Keep editing closes dialog and scrolls back to invalid splits editor without navigating
        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_category_splits_editor").assertIsDisplayed()
        assertEquals(debitTxn.id, selectedId)

        // Discard navigates to paired transaction without saving invalid edits
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.openPairedButton(refundTxn.id)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()
        assertEquals(refundTxn.id, selectedId)
        assertEquals(0, annotationSaves)
    }
}

private fun pairedRefundFixture(debitTxn: FinancialTransaction): Triple<PassbookSmsRecord, FinancialTransaction, RefundLink> {
    val refundSms =
        PassbookSmsRecord(
            smsId = "sms-refund-1",
            senderAddress = "AX-HDFCBK",
            body = "Rs.200.00 credited to HDFC Bank A/c XX4321 refund from Swiggy",
            timestampEpochMillis = debitTxn.occurredAtEpochMillis + 3_600_000L,
        )
    val refundTxn =
        FinancialTransaction(
            id = "txn-refund-1",
            sourceSmsId = refundSms.smsId,
            accountId = debitTxn.accountId,
            institution = debitTxn.institution,
            last4 = debitTxn.last4,
            accountKind = debitTxn.accountKind,
            paymentRail = debitTxn.paymentRail,
            amountPaise = 20_000L,
            direction = TransactionDirection.CREDIT,
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "Swiggy Refund",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy Refund",
            occurredAtEpochMillis = refundSms.timestampEpochMillis,
        )
    val link =
        RefundLink(
            refundTransactionId = refundTxn.id,
            debitTransactionId = debitTxn.id,
            appliedAmountPaise = 20_000L,
        )
    return Triple(refundSms, refundTxn, link)
}
