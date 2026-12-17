package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class WaveAk3FinanceSecurityAndStateTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun csvExporter_neutralizesFormulaInjectionPrefixes_includingLeadingWhitespaceAndQuoting() {
        assertEquals("'=SUM(A1:A2)", PassbookCsvExporter.escapeCsvCell("=SUM(A1:A2)"))
        assertEquals("'+cmd|' /C calc'!A0", PassbookCsvExporter.escapeCsvCell("+cmd|' /C calc'!A0"))
        assertEquals("'-2+3", PassbookCsvExporter.escapeCsvCell("-2+3"))
        assertEquals("'@SUM(1+1)", PassbookCsvExporter.escapeCsvCell("@SUM(1+1)"))
        assertEquals("'\t=1+1", PassbookCsvExporter.escapeCsvCell("\t=1+1"))
        assertEquals("\"'\r=1+1\"", PassbookCsvExporter.escapeCsvCell("\r=1+1"))
        assertEquals(
            "\"'  =HYPERLINK(\"\"http://evil\"\",\"\"click\"\")\"",
            PassbookCsvExporter.escapeCsvCell("  =HYPERLINK(\"http://evil\",\"click\")"),
        )
        assertEquals("Swiggy", PassbookCsvExporter.escapeCsvCell("Swiggy"))
        assertEquals("\"Swiggy, Instamart\"", PassbookCsvExporter.escapeCsvCell("Swiggy, Instamart"))

        val maliciousTxn =
            FinancialTransaction(
                id = "txn-mal",
                sourceSmsId = "sms-mal",
                occurredAtEpochMillis = 1_700_000_000_000L,
                amountPaise = 25000L,
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "=cmd|' /C calc'!A0",
                merchantNormalized = "=cmd|' /c calc'!a0",
                merchantDisplayName = "=cmd|' /C calc'!A0",
                institution = " +HDFC Bank",
                accountId = "acct-1",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                paymentRail = PaymentRail.UPI,
                rrn = "@12345",
            )
        val csv = PassbookCsvExporter.formatTransactionsToCsv(listOf(maliciousTxn))
        val dataRow = csv.lineSequence().elementAt(1)
        assertTrue(dataRow.contains("'=cmd|' /C calc'!A0"))
        assertTrue(dataRow.contains("' +HDFC Bank"))
        assertTrue(dataRow.contains("'@12345"))
    }

    @Test
    fun passbookScreen_rendersLoadingAndErrorStates_andTriggersRetry() {
        var retryClicks = 0
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = PassbookUiState.empty(isLoading = true),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onRetryLoad = { retryClicks++ },
                )
            }
        }
        composeRule.onNodeWithTag("passbook_loading_state").assertIsDisplayed()
        assertEquals(0, retryClicks)
    }

    @Test
    fun passbookScreen_rendersErrorPlaceholder_andInvokesRetryOnClick() {
        var retryClicks = 0
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = PassbookUiState.empty(loadErrorMessage = "Database unavailable"),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onRetryLoad = { retryClicks++ },
                )
            }
        }
        composeRule.onNodeWithTag("passbook_error_state").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_retry_button").assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun passbookScreen_showsNotReportedForNullBalances_filtersExpiredMandates_andDismissesCsvFeedback() {
        var dismissedFeedback = false
        val summary = buildNullBalanceAndExpiredMandateSummary()

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summary,
                            csvExportFeedbackMessage = "Exported 1 transaction",
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onDismissCsvExportFeedback = { dismissedFeedback = true },
                )
            }
        }

        composeRule.onNodeWithTag("upcoming_autopay_banner").assertDoesNotExist()
        composeRule.onNodeWithText("Not reported").assertIsDisplayed()
        composeRule.onNodeWithText("Avl Limit Not reported").assertIsDisplayed()
        composeRule.onNodeWithText("₹0").assertDoesNotExist()

        composeRule.onNodeWithTag("passbook_csv_export_feedback_dismiss").assertIsDisplayed().performClick()
        assertTrue(dismissedFeedback)
        assertFalse(summary.accounts.isEmpty())
    }

    private fun buildNullBalanceAccounts(): List<FinancialAccountRef> =
        listOf(
            FinancialAccountRef(
                accountId = "bank-null",
                institution = "Axis Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "9999",
                displayName = "Axis Bank ··9999",
                reportedBalancePaise = null,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1_700_000_000_000L,
                lastSmsId = "sms-bank-null",
            ),
            FinancialAccountRef(
                accountId = "rupay-null",
                institution = "ICICI Bank",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                last4 = "8888",
                displayName = "ICICI Bank ··8888",
                reportedBalancePaise = null,
                availableCreditLimitPaise = null,
                cycleUpiSpendPaise = 50_000L,
                lastSmsTimestampMillis = 1_700_000_000_000L,
                lastSmsId = "sms-rupay-null",
            ),
        )

    private fun buildNullBalanceAndExpiredMandateSummary(): MonthlyPassbookSummary {
        val expiredMandate =
            FinancialTransaction(
                id = "mandate-exp",
                sourceSmsId = "sms-exp",
                occurredAtEpochMillis = 1_700_000_000_000L,
                amountPaise = 49_900L,
                direction = TransactionDirection.NOTICE,
                state = FinancialTransactionState.UPCOMING_MANDATE,
                merchantRaw = "Netflix",
                merchantNormalized = "netflix",
                merchantDisplayName = "Netflix",
                institution = "Axis Bank",
                accountId = "bank-null",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "9999",
                paymentRail = PaymentRail.UPI_AUTOPAY,
                mandateStatus = MandateLifecycleStatus.EXPIRED,
            )
        return MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 123_400L,
            settledExpenseCount = 1,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 49_900L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 1,
            accounts = buildNullBalanceAccounts(),
            openUpcomingMandates = emptyList(),
            expiredMandates = listOf(expiredMandate),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = listOf(expiredMandate),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )
    }
}
