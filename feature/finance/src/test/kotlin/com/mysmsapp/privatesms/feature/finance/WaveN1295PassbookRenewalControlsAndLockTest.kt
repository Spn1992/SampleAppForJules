package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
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

    @Test
    fun renewalReminderControls_separatesSwitchFromRadioSelectableGroup() {
        composeRule.setContent {
            MySmsTheme {
                PassbookRenewalReminderControls(
                    reminderEnabled = true,
                    onToggleReminderEnabled = {},
                    selectedLeadDays = 3,
                    onSelectLeadDays = {},
                    toggleTestTag = "renewal_switch_test",
                    leadDaysChipTestTag = { days -> "renewal_lead_$days" },
                )
            }
        }
        composeRule.waitForIdle()

        val switchNode = composeRule.onNodeWithTag("renewal_switch_test").assertIsDisplayed().fetchSemanticsNode()
        assertEquals(Role.Switch, switchNode.config.getOrNull(SemanticsProperties.Role))
        assertFalse(
            "Switch must not be a descendant of a selectableGroup()",
            generateSequence(switchNode.parent) { it.parent }.any {
                it.config.contains(SemanticsProperties.SelectableGroup)
            },
        )

        val leadParents =
            PassbookRecurringRenewalAlertKeys.REMINDER_LEAD_DAYS_PRESETS
                .map { days ->
                    val chipNode = composeRule.onNodeWithTag("renewal_lead_$days").assertIsDisplayed().fetchSemanticsNode()
                    assertEquals(Role.RadioButton, chipNode.config.getOrNull(SemanticsProperties.Role))
                    val groupParent =
                        generateSequence(chipNode.parent) { it.parent }.firstOrNull {
                            it.config.contains(SemanticsProperties.SelectableGroup)
                        }
                    assertTrue("Lead-time chip $days must be inside a selectableGroup()", groupParent != null)
                    groupParent!!.id
                }.toSet()
        assertEquals("All 4 lead-time radio chips must share one selectableGroup()", 1, leadParents.size)
    }

    @Test
    fun renewalReminderControls_omitsSelectableGroupWhenDisabled() {
        composeRule.setContent {
            MySmsTheme {
                PassbookRenewalReminderControls(
                    reminderEnabled = false,
                    onToggleReminderEnabled = {},
                    selectedLeadDays = 3,
                    onSelectLeadDays = {},
                    toggleTestTag = "renewal_switch_disabled_test",
                    leadDaysChipTestTag = { days -> "renewal_lead_disabled_$days" },
                )
            }
        }
        composeRule.waitForIdle()

        val switchNode =
            composeRule
                .onNodeWithTag("renewal_switch_disabled_test")
                .assertIsDisplayed()
                .assertIsNotSelected()
                .fetchSemanticsNode()
        assertEquals(Role.Switch, switchNode.config.getOrNull(SemanticsProperties.Role))
        PassbookRecurringRenewalAlertKeys.REMINDER_LEAD_DAYS_PRESETS.forEach { days ->
            composeRule.onNodeWithTag("renewal_lead_disabled_$days").assertDoesNotExist()
        }
        val selectableGroups =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                .fetchSemanticsNodes()
        assertTrue("Disabled reminder controls must not render an empty selectableGroup()", selectableGroups.isEmpty())
    }

    @Test
    fun recurringAlertsDialog_exposesHeadingSemanticsAndScrollableBodyAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    PassbookRecurringRenewalAlertSettingsDialog(
                        alertsEnabled = true,
                        defaultLeadDays = 3,
                        onSetAlertsEnabled = {},
                        onSetDefaultLeadDays = {},
                        onRequestNotificationPermission = null,
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Renewal alerts")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val scrollableNodes =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                .fetchSemanticsNodes()
        assertTrue("Dialog body must expose vertical scroll semantics", scrollableNodes.isNotEmpty())
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_DONE_BUTTON)
            .assertIsDisplayed()
    }

    @Test
    fun recurringAlertsDialog_retainsLocalStateAcrossConfigurationChange() {
        val restorationTester = StateRestorationTester(composeRule)
        var externalAlertsEnabled by mutableStateOf(true)
        var externalDefaultLeadDays by mutableStateOf(3)

        restorationTester.setContent {
            MySmsTheme {
                PassbookRecurringRenewalAlertSettingsDialog(
                    alertsEnabled = externalAlertsEnabled,
                    defaultLeadDays = externalDefaultLeadDays,
                    onSetAlertsEnabled = {},
                    onSetDefaultLeadDays = {},
                    onRequestNotificationPermission = { onResult -> onResult(false) },
                    onDismiss = {},
                )
            }
        }

        // Select 7-day preset and verify localDefaultLeadDays survives configuration change.
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.renewalAlertsDefaultLeadChip(7))
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.renewalAlertsDefaultLeadChip(7))
            .assertIsSelected()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.renewalAlertsDefaultLeadChip(7))
            .assertIsSelected()

        // Toggle off, then attempt toggle on with denied permission and verify both states survive restoration.
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_GLOBAL_TOGGLE)
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_GLOBAL_TOGGLE)
            .performClick()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_PERMISSION_BANNER)
            .assertIsDisplayed()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_GLOBAL_TOGGLE)
            .assertIsNotSelected()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_PERMISSION_BANNER)
            .assertIsDisplayed()

        // External state updates still synchronize local state.
        externalAlertsEnabled = false
        externalDefaultLeadDays = 1
        composeRule.waitForIdle()
        externalAlertsEnabled = true
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_GLOBAL_TOGGLE)
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.renewalAlertsDefaultLeadChip(1))
            .assertIsSelected()
    }

    @Test
    fun recurringBillsCard_headerReflowsCleanlyAt320dpAnd200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        PassbookRecurringBillsCard(
                            summary = PassbookRecurringBillsSummary(),
                            hideBalances = false,
                            recurringRenewalAlertsEnabled = true,
                            recurringRenewalDefaultLeadDays = 3,
                            onSetRecurringRenewalAlertsEnabled = {},
                            onSetRecurringRenewalDefaultLeadDays = {},
                            onAddManualRecurring = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val cardBounds =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.RECURRING_BILLS_CARD)
                .assertIsDisplayed()
                .getBoundsInRoot()
        val titleBounds =
            composeRule
                .onNodeWithText("Recurring Commitments")
                .assertIsDisplayed()
                .getBoundsInRoot()
        val alertsBounds =
            composeRule
                .onNodeWithTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_SETTINGS_BUTTON)
                .assertIsDisplayed()
                .getBoundsInRoot()
        val addBounds =
            composeRule
                .onNodeWithTag(PassbookManualRecurringTestTags.ADD_BUTTON)
                .assertIsDisplayed()
                .getBoundsInRoot()
        val noOverlap: (DpRect, DpRect) -> Boolean = { a, b ->
            a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top
        }
        assertTrue("Alerts button height >= 48dp", alertsBounds.height >= 48.dp)
        assertTrue("Add button height >= 48dp", addBounds.height >= 48.dp)
        assertTrue("Title stays inside card bounds", titleBounds.left >= cardBounds.left && titleBounds.right <= cardBounds.right)
        assertTrue("Alerts button stays inside card bounds", alertsBounds.left >= cardBounds.left && alertsBounds.right <= cardBounds.right)
        assertTrue("Add button stays inside card bounds", addBounds.left >= cardBounds.left && addBounds.right <= cardBounds.right)
        assertTrue("Title and Alerts button must not overlap", noOverlap(titleBounds, alertsBounds))
        assertTrue("Title and Add button must not overlap", noOverlap(titleBounds, addBounds))
        assertTrue("Alerts and Add buttons must not overlap", noOverlap(alertsBounds, addBounds))
        assertTrue("Actions reflow below title at 320dp and 200% fontScale", alertsBounds.top >= titleBounds.bottom)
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
