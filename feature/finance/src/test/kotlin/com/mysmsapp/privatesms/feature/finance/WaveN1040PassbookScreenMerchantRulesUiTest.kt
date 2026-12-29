package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1040PassbookScreenMerchantRulesUiTest {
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
    fun passbookScreen_rendersExactMultiActionRuleOverlayOnSettledActivityRow() {
        val state = buildSettledUiState()

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    selectedTab = PassbookTab.ACTIVITY,
                )
            }
        }

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasText("Swiggy Renamed", substring = true))
        composeRule.onNodeWithText("Swiggy Renamed", substring = true).assertIsDisplayed()
        composeRule
            .onAllNodesWithText("#office", substring = true)
            .onFirst()
            .assertIsDisplayed()
    }

    private fun buildSettledUiState(): PassbookUiState {
        val epochMs =
            LocalDate
                .of(2026, 4, 12)
                .atStartOfDay(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        val txn =
            FinancialTransaction(
                id = "txn_exact_ui_1",
                sourceSmsId = "sms_exact_ui_1",
                accountId = "acct_hdfc_1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                amountPaise = 45_000L,
                merchantDisplayName = "Swiggy Raw",
                merchantRaw = "SWIGGY*RAW991",
                merchantNormalized = "swiggy raw991",
                paymentRail = PaymentRail.UPI,
                occurredAtEpochMillis = epochMs,
            )
        val exactKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(txn)
        return PassbookUiState(
            isLoading = false,
            messages = emptyList(),
            selectedTab = PassbookTab.ACTIVITY,
            summary =
                MonthlyPassbookSummary(
                    monthLabel = "Apr 2026",
                    netSpendPaise = 0L,
                    settledExpenseCount = 1,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    accounts = emptyList(),
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    allTransactions = listOf(txn),
                    settledActivity = listOf(txn),
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                ),
            exactMerchantRuleActions =
                mapOf(
                    exactKey to
                        PassbookMerchantRuleActions(
                            renameMerchantTo = "Swiggy Renamed",
                            tagsToAdd = listOf("office"),
                            excludeFromSpend = true,
                        ),
                ),
        )
    }
}
