package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN295PassbookScreenGatingComposeTest {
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

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long = Instant.parse("%04d-%02d-%02dT10:00:00Z".format(year, month, day)).toEpochMilli()

    private fun buildPopulatedState(
        isFinanceLocked: Boolean = false,
        isLoading: Boolean = false,
        selectedTab: PassbookTab = PassbookTab.OVERVIEW,
        showExportCsvDialog: Boolean = false,
        emptySummary: Boolean = false,
    ): PassbookUiState {
        val txns =
            if (emptySummary) {
                emptyList()
            } else {
                List(20) { idx ->
                    FinancialTransaction(
                        id = "compose-txn-$idx",
                        sourceSmsId = "sms-compose-$idx",
                        accountId = "acct-hdfc",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1234",
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        merchantRaw = "SWIGGY $idx",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy $idx",
                        amountPaise = 25_000L,
                        occurredAtEpochMillis = utcEpoch(2026, 3, (idx % 20) + 1),
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                    )
                }
            }
        val summary =
            MonthlyPassbookSummary(
                monthLabel = SmsDateFormatter.formatMonthYear(utcEpoch(2026, 3, 10)),
                netSpendPaise = txns.sumOf { it.amountPaise },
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
                settledActivity = txns,
                allTransactions = txns,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        return PassbookUiState(
            messages = emptyList(),
            summary = summary,
            isFinanceLockEnabled = isFinanceLocked,
            isFinanceLocked = isFinanceLocked,
            isLoading = isLoading,
            selectedTab = selectedTab,
            showExportCsvDialog = showExportCsvDialog,
            referenceTimeMillis = utcEpoch(2026, 3, 25),
            derivedCache = PassbookDerivedCache(),
        )
    }

    private fun renderScreen(state: PassbookUiState) {
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    selectedTab = state.selectedTab,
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
    }

    @Test
    fun lockedScreen_skipsFilteredActivityAndBudgetSummary() {
        val state = buildPopulatedState(isFinanceLocked = true)
        renderScreen(state)

        assertEquals(0, state.derivedCache.filteredResultComputeCount.get())
        assertEquals(0, state.derivedCache.budgetSummaryComputeCount.get())
    }

    @Test
    fun loadingScreen_skipsFilteredActivityAndBudgetSummary() {
        val state = buildPopulatedState(isLoading = true, emptySummary = true)
        renderScreen(state)

        assertEquals(0, state.derivedCache.filteredResultComputeCount.get())
        assertEquals(0, state.derivedCache.budgetSummaryComputeCount.get())
    }

    @Test
    fun overviewTab_skipsFilteredActivity() {
        val state = buildPopulatedState(selectedTab = PassbookTab.OVERVIEW)
        renderScreen(state)

        assertEquals(0, state.derivedCache.filteredResultComputeCount.get())
        assertTrue(state.derivedCache.budgetSummaryComputeCount.get() >= 1)
    }

    @Test
    fun budgetsAndBillsTab_skipsFilteredActivity() {
        val state = buildPopulatedState(selectedTab = PassbookTab.BUDGETS_AND_BILLS)
        renderScreen(state)

        assertEquals(0, state.derivedCache.filteredResultComputeCount.get())
        assertTrue(state.derivedCache.budgetSummaryComputeCount.get() >= 1)
    }

    @Test
    fun activityTab_skipsBudgetSummary_andEvaluatesFilteredActivity() {
        val state = buildPopulatedState(selectedTab = PassbookTab.ACTIVITY)
        renderScreen(state)

        assertEquals(0, state.derivedCache.budgetSummaryComputeCount.get())
        assertEquals(1, state.derivedCache.filteredResultComputeCount.get())
    }

    @Test
    fun trackersTab_skipsFilteredActivityAndBudgetSummary() {
        val state = buildPopulatedState(selectedTab = PassbookTab.TRACKERS)
        renderScreen(state)

        assertEquals(0, state.derivedCache.filteredResultComputeCount.get())
        assertEquals(0, state.derivedCache.budgetSummaryComputeCount.get())
    }

    @Test
    fun unlockedCsvExportDialog_onOverviewTab_computesFilteredActivityOnDemand() {
        val state = buildPopulatedState(selectedTab = PassbookTab.OVERVIEW, showExportCsvDialog = true)
        renderScreen(state)

        assertEquals(1, state.derivedCache.filteredResultComputeCount.get())
    }
}
