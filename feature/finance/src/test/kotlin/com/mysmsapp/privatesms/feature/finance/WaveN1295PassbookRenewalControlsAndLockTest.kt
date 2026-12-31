package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1295PassbookRenewalControlsAndLockTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun transactionVisibilityFilter_excludesMergedDuplicatesAndHiddenAccounts() {
        val visible = sampleTransaction(id = "txn-visible", accountId = "acct-1")
        val dropped = sampleTransaction(id = "txn-dropped", accountId = "acct-1")
        val hidden = sampleTransaction(id = "txn-hidden", accountId = "acct-hidden")

        val filtered =
            PassbookTransactionVisibilityFilter.filterVisibleTransactions(
                transactions = listOf(visible, dropped, hidden),
                criteria =
                    PassbookVisibilityCriteria(
                        mergedDuplicateLinks =
                            listOf(
                                PassbookDuplicateMergeLink(
                                    keptTransactionId = "txn-visible",
                                    droppedTransactionId = "txn-dropped",
                                    mergedAtEpochMillis = 1_000L,
                                ),
                            ),
                        hiddenAccountIds = setOf("acct-hidden"),
                    ),
            )

        assertEquals(listOf("txn-visible"), filtered.map { it.id })
    }

    @Test
    fun viewModel_enforcesFinanceLockGuardsAndInvokesReconcilerOnRenewalMutations() {
        val financeAuth =
            FinanceAuthSessionManager().apply {
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                lockSession()
            }
        val recurringStore = InMemoryPassbookRecurringCommitmentStore()
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = financeAuth,
                recurringCommitmentStore = recurringStore,
            )
        val reconcileCalls = mutableListOf<Boolean>()
        viewModel.setRecurringRenewalReconciler { cancelAll -> reconcileCalls += cancelAll }

        // While Finance Lock is active, all recurring reminder and global renewal mutations must be blocked.
        viewModel.setRecurringCommitmentReminderSettings("netflix", reminderEnabled = false, reminderLeadDays = 7)
        viewModel.setRecurringRenewalAlertsEnabled(false)
        viewModel.setRecurringRenewalDefaultLeadDays(7)

        assertTrue(recurringStore.overrides.value.isEmpty())
        assertTrue(recurringStore.renewalAlertNotificationsEnabled.value)
        assertEquals(
            PassbookRecurringRenewalAlertKeys.DEFAULT_REMINDER_LEAD_DAYS,
            recurringStore.renewalAlertDefaultLeadDays.value,
        )
        assertTrue("Reconciler must not fire while Finance Lock blocks mutations", reconcileCalls.isEmpty())

        // Unlock Finance Lock and verify mutations persist and trigger immediate reconciliation.
        financeAuth.unlockWithBiometricSuccess()
        ShadowLooper.idleMainLooper()
        viewModel.setRecurringCommitmentReminderSettings("netflix", reminderEnabled = true, reminderLeadDays = 1)
        viewModel.setRecurringRenewalDefaultLeadDays(7)
        viewModel.setRecurringRenewalAlertsEnabled(false)
        ShadowLooper.idleMainLooper()

        assertEquals(1, recurringStore.overrides.value["netflix"]?.reminderLeadDays)
        assertEquals(7, recurringStore.renewalAlertDefaultLeadDays.value)
        assertFalse(recurringStore.renewalAlertNotificationsEnabled.value)
        assertEquals(7, viewModel.uiState.value.recurringRenewalDefaultLeadDays)
        assertFalse(viewModel.uiState.value.recurringRenewalAlertsEnabled)
        assertEquals(listOf(false, false, true), reconcileCalls)
    }

    @Test
    fun recurringBillsCard_inlineAlertsDialog_updatesSettingsAndShowsPermissionBannerWhenDenied() {
        val enabledChanges = mutableListOf<Boolean>()
        val leadDayChanges = mutableListOf<Int>()

        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringBillsCard(
                    summary = PassbookRecurringBillsSummary(),
                    hideBalances = false,
                    recurringRenewalAlertsEnabled = true,
                    recurringRenewalDefaultLeadDays = 3,
                    onSetRecurringRenewalAlertsEnabled = { enabledChanges += it },
                    onSetRecurringRenewalDefaultLeadDays = { leadDayChanges += it },
                    onRequestNotificationPermission = { onResult -> onResult(false) },
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_SETTINGS_BUTTON)
            .assertIsDisplayed()
            .performClick()

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_SETTINGS_DIALOG)
            .assertIsDisplayed()

        // Select 7-day default lead time preset.
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.renewalAlertsDefaultLeadChip(7))
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf(7), leadDayChanges)

        // Toggle off global renewal alerts.
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_GLOBAL_TOGGLE)
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf(false), enabledChanges)

        // Toggle back on when permission is denied -> shows NotificationPermissionBlockedBanner.
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_GLOBAL_TOGGLE)
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_PERMISSION_BANNER)
            .assertIsDisplayed()
        assertEquals(listOf(false), enabledChanges)

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_DONE_BUTTON)
            .performClick()
    }

    private fun sampleTransaction(
        id: String,
        accountId: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            direction = TransactionDirection.DEBIT,
            amountPaise = 64_900L,
            merchantRaw = "Netflix",
            merchantNormalized = "netflix",
            merchantDisplayName = "Netflix",
            paymentRail = PaymentRail.UPI_AUTOPAY,
            occurredAtEpochMillis = 1_765_000_000_000L,
        )
}
