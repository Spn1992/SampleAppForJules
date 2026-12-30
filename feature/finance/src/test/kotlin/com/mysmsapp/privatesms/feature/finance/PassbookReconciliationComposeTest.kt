package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookReconciliationComposeTest {
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
    }

    @Test
    fun activityRow_toggleClearedAndLockedReconciledIndicator() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createSeededViewModel(localStore)
        val visible = viewModel.uiState.value.visibleActivityTransactions
        val unlockedTxn = visible[0]
        val reconciledTxn = visible[1]
        localStore.batchSetReconciliationStatus(
            transactionIds = setOf(reconciledTxn.id),
            status = TransactionReconciliationStatus.RECONCILED,
            reconciledAtEpochMillis = 5000L,
        )

        mountPassbookScreen(viewModel)

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.rowStatusToggleTag(unlockedTxn.sourceSmsId))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(
            TransactionReconciliationStatus.CLEARED,
            viewModel.uiState.value.transactionAnnotations[unlockedTxn.id]
                ?.reconciliationStatus,
        )

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToKey(reconciledTxn.id)
        composeRule
            .onNodeWithTag(
                PassbookReconciliationTestTags.rowStatusToggleTag(reconciledTxn.sourceSmsId),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        viewModel.toggleTransactionClearedStatus(reconciledTxn.id)
        composeRule.waitForIdle()
        assertEquals(
            TransactionReconciliationStatus.RECONCILED,
            viewModel.uiState.value.transactionAnnotations[reconciledTxn.id]
                ?.reconciliationStatus,
        )
    }

    @Test
    fun activityReconciliationFilterDropdownAndActiveChipDismiss() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createSeededViewModel(localStore)
        val firstTxn =
            viewModel.uiState.value.visibleActivityTransactions
                .first()
        localStore.batchSetReconciliationStatus(setOf(firstTxn.id), TransactionReconciliationStatus.CLEARED)

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.FILTER_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.filterOptionTag(PassbookReconciliationFilter.CLEARED))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(PassbookReconciliationFilter.CLEARED, viewModel.uiState.value.reconciliationFilter)
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.RECONCILIATION_CHIP).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookReconciliationFilter.ALL, viewModel.uiState.value.reconciliationFilter)
    }

    @Test
    fun reconciledTransactionEditConfirmDialog_cancelBlocksAndConfirmProceeds() {
        var confirmed = false
        var dismissed = false
        composeRule.setContent {
            MySmsTheme {
                ReconciledTransactionEditConfirmDialog(
                    onConfirm = { confirmed = true },
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILED_EDIT_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILED_EDIT_CONFIRM_CANCEL).performClick()
        composeRule.waitForIdle()
        assertTrue(dismissed)
        assertFalse(confirmed)

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILED_EDIT_CONFIRM_PROCEED).performClick()
        composeRule.waitForIdle()
        assertTrue(confirmed)
    }

    @Test
    fun accountReconciliationSheet_showsBalancesDifferenceToggleLockAndAdjustment() {
        val toggledIds = mutableListOf<String>()
        var lockedStatementPaise: Long? = null
        var adjustmentDifferencePaise: Long? = null
        val summary = sampleReconciliationSummary()

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = false,
                    onToggleTransactionCleared = { toggledIds += it },
                    onLockReconciled = { lockedStatementPaise = it },
                    onCreateAdjustment = { adjustmentDifferencePaise = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_CLEARED_BALANCE).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("9500")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_DIFFERENCE).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.reconcileRowToggleTag("t1"))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("t1"), toggledIds)

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1_500_00L, adjustmentDifferencePaise)

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT)
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT)
            .performTextInput("8000")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_LOCK_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(8_000_00L, lockedStatementPaise)
    }

    @Test
    fun accountReconciliationSheet_respectsHideBalancesAndMaskedLast4Only() {
        val summary = sampleReconciliationSummary()

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = true,
                    onToggleTransactionCleared = {},
                    onLockReconciled = {},
                    onCreateAdjustment = {},
                    onDismiss = {},
                )
            }
        }

        val clearedSemantics =
            composeRule
                .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_CLEARED_BALANCE)
                .fetchSemanticsNode()
        val spoken =
            clearedSemantics.config
                .getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                .joinToString(" ")
        assertFalse("Masked TalkBack description must not leak amount", spoken.contains("8,000"))
        assertTrue(composeRule.onAllNodesWithText("8,000", substring = true).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("HDFC Bank ••1234", substring = true).assertIsDisplayed()
    }

    @Test
    fun bulkSelectionBar_markClearedEmitsPrivacySafeSnackbar() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createSeededViewModel(localStore)
        val firstTxn =
            viewModel.uiState.value.visibleActivityTransactions
                .first()

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(
            TransactionReconciliationStatus.CLEARED,
            viewModel.uiState.value.transactionAnnotations[firstTxn.id]
                ?.reconciliationStatus,
        )
        val feedback = viewModel.uiState.value.pendingBulkActionFeedback
        assertEquals(PassbookBulkActionKind.MarkedCleared(1), feedback?.kind)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val message = formatBulkActionSnackbarMessage(context.resources, feedback!!.kind)
        assertFalse("Snackbar must not contain currency symbol", message.contains("₹"))
        assertFalse("Snackbar must not contain digits of account last4", message.contains("1234"))
    }

    private fun sampleReconciliationSummary(): AccountReconciliationSummary {
        val account =
            FinancialAccountRef(
                accountId = "hdfc_1234",
                institution = "HDFC Bank",
                displayName = "HDFC Bank ••1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 10_000_00L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1000L,
                lastSmsId = "sms_acct_hdfc_1234",
            )
        val txn =
            FinancialTransaction(
                id = "t1",
                sourceSmsId = "sms_t1",
                accountId = "hdfc_1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "Coffee Shop",
                merchantNormalized = "coffee_shop",
                merchantDisplayName = "Coffee Shop",
                amountPaise = 2_000_00L,
                occurredAtEpochMillis = 2000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        return PassbookReconciliationCalculator.computeSummary(
            account = account,
            allTransactions = listOf(txn),
            annotations =
                mapOf(
                    "t1" to TransactionAnnotation("t1", reconciliationStatus = TransactionReconciliationStatus.CLEARED),
                ),
            checkpoint = AccountReconciliationCheckpoint("hdfc_1234", 1000L, 10_000_00L),
            cashWalletOpeningBalance = null,
        )
    }

    private fun createSeededViewModel(
        localMetadataStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
    ): PassbookViewModel =
        PassbookViewModel(
            financeAuthSessionManager = FinanceAuthSessionManager(),
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            localMetadataStore = localMetadataStore,
            defaultDispatcher = Dispatchers.Main.immediate,
            ioDispatcher = Dispatchers.Main.immediate,
        ).also(viewModelTeardown::track).apply {
            runBlocking {
                ingestMessages(
                    messages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
                    referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                    monthLabelOverride = "Nov 2026",
                )
            }
            selectTab(PassbookTab.ACTIVITY)
        }

    private fun mountPassbookScreen(viewModel: PassbookViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsState()
                CompositionLocalProvider(
                    LocalPassbookReconciliationCallbacks provides
                        PassbookReconciliationCallbacks(
                            onSelectReconciliationFilter = viewModel::setReconciliationFilter,
                            onToggleTransactionCleared = viewModel::toggleTransactionClearedStatus,
                            onBulkSetReconciliationStatus = viewModel::bulkSetReconciliationStatus,
                            onCompleteAccountReconciliation = viewModel::completeAccountReconciliation,
                            onCreateReconciliationAdjustment = viewModel::createReconciliationAdjustment,
                        ),
                ) {
                    PassbookScreen(
                        state = state,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        onSearchQueryChange = viewModel::setSearchQuery,
                        onClearAllFilters = viewModel::clearActivityFilters,
                        selectedTab = state.selectedTab,
                        onSelectTab = viewModel::selectTab,
                        onToggleActivitySelectionMode = viewModel::toggleActivitySelectionMode,
                        onToggleTransactionSelection = viewModel::toggleTransactionSelection,
                        onSelectAllVisibleActivity = viewModel::selectAllVisibleActivityTransactions,
                        onClearTransactionSelection = viewModel::clearTransactionSelection,
                        onUndoBulkAction = viewModel::undoBulkAction,
                        onDismissBulkActionFeedback = viewModel::dismissBulkActionFeedback,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
