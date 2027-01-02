package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookReconciliationGuardAndCurrencyComposeTest {
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<android.app.Application>()
                val shadowPm = Shadows.shadowOf(app.packageManager)
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                shadowPm.addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
    }

    @Test
    fun accountReconciliationSheet_adjustmentDialogShowsDirectionAmountAndCancelBlocksWrite() {
        var adjustmentDifferencePaise: Long? = null
        val summary = sampleReconciliationSummary()

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = false,
                    onToggleTransactionCleared = {},
                    onLockReconciled = {},
                    onCreateAdjustment = { adjustmentDifferencePaise = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("7500")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Add a cleared debit adjustment of ₹500 to HDFC Bank ••1234?", substring = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_CANCEL).performClick()
        composeRule.waitForIdle()
        assertNull("Cancelling adjustment dialog must not invoke callback", adjustmentDifferencePaise)
        assertTrue(
            composeRule
                .onAllNodesWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_DIALOG)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun accountReconciliationSheet_privacyModeDisablesCreateAdjustmentAndShowsHelper() {
        var adjustmentDifferencePaise: Long? = null
        val summary = sampleReconciliationSummary()

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = true,
                    onToggleTransactionCleared = {},
                    onLockReconciled = {},
                    onCreateAdjustment = { adjustmentDifferencePaise = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("9500")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_BUTTON)
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_PRIVACY_HELPER)
            .performScrollTo()
            .assertIsDisplayed()
        assertNull(adjustmentDifferencePaise)
    }

    @Test
    fun accountReconciliationSheet_signToggleEntersNegativeStatementBalanceWithAccessibleTarget() {
        var lockedStatementPaise: Long? = null
        val account =
            FinancialAccountRef(
                accountId = "hdfc_overdraft",
                institution = "HDFC Bank",
                displayName = "HDFC Bank ••5678",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "5678",
                reportedBalancePaise = -500_00L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1000L,
                lastSmsId = "sms_overdraft",
            )
        val summary =
            PassbookReconciliationCalculator.computeSummary(
                account = account,
                allTransactions = emptyList(),
                annotations = emptyMap(),
                checkpoint = AccountReconciliationCheckpoint("hdfc_overdraft", 1000L, -500_00L),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = summary,
                    accountDisplayName = "HDFC Bank ••5678",
                    hideBalances = false,
                    onToggleTransactionCleared = {},
                    onLockReconciled = { lockedStatementPaise = it },
                    onCreateAdjustment = {},
                    onDismiss = {},
                )
            }
        }

        val toggleNode = composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE)
        val bounds = toggleNode.getUnclippedBoundsInRoot()
        assertTrue("Sign toggle width must be >= 48dp, got ${bounds.width}", bounds.width >= 48.dp)
        assertTrue("Sign toggle height must be >= 48dp, got ${bounds.height}", bounds.height >= 48.dp)
        val initialSemantics = toggleNode.fetchSemanticsNode().config
        assertEquals("Positive balance", initialSemantics.getOrNull(SemanticsProperties.StateDescription))

        toggleNode.performClick()
        composeRule.waitForIdle()
        val negativeSemantics = toggleNode.fetchSemanticsNode().config
        assertEquals("Negative balance", negativeSemantics.getOrNull(SemanticsProperties.StateDescription))

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("500")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_LOCK_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(-500_00L, lockedStatementPaise)
    }

    @Test
    fun accountReconciliationSheet_formatsUsdAndJpyBalancesAndMatchedZero() {
        val usdSummary = sampleReconciliationSummary(transactionCount = 1, currencyCode = "USD")
        val jpySummary = sampleReconciliationSummary(transactionCount = 1, currencyCode = "JPY")

        composeRule.setContent {
            MySmsTheme {
                Column {
                    ReconciliationBalanceCard(
                        clearedBalancePaise = usdSummary.clearedBalancePaise,
                        differencePaise = 0L,
                        hideBalances = false,
                        currencyCode = usdSummary.currencyCode,
                    )
                    ReconciliationCandidateRow(
                        candidate = usdSummary.unlockedTransactions.first(),
                        hideBalances = false,
                        onToggle = {},
                        currencyCode = usdSummary.currencyCode,
                    )
                    ReconciliationBalanceCard(
                        clearedBalancePaise = jpySummary.clearedBalancePaise,
                        differencePaise = 0L,
                        hideBalances = false,
                        currencyCode = jpySummary.currencyCode,
                    )
                }
            }
        }

        composeRule.onNodeWithText("$8,000.00", substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Balanced ($0.00)", substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("-$2,000.00", substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Balanced (¥0)", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun bulkSelectionBar_reconciledOnlySelectionExitsSelectionModeAndEmitsSkipFeedback() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createSeededViewModel(localStore)
        val firstTxn =
            viewModel.uiState.value.visibleActivityTransactions
                .first()
        localStore.batchSetReconciliationStatus(
            transactionIds = setOf(firstTxn.id),
            status = TransactionReconciliationStatus.RECONCILED,
            reconciledAtEpochMillis = 9000L,
        )

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertFalse(viewModel.uiState.value.isActivitySelectionModeActive)
        assertTrue(
            viewModel.uiState.value.selectedTransactionIds
                .isEmpty(),
        )
        assertEquals(
            TransactionReconciliationStatus.RECONCILED,
            viewModel.uiState.value.transactionAnnotations[firstTxn.id]
                ?.reconciliationStatus,
        )
        composeRule.onNodeWithText("Skipped 1 locked reconciled transaction", substring = true).assertIsDisplayed()
    }

    @Test
    fun passbookScreen_adjustmentUndoSnackbarDeletesCreatedAdjustmentAndRestoresBalance() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createSeededViewModel(localStore)
        viewModel.selectTab(PassbookTab.OVERVIEW)

        mountPassbookScreen(viewModel)

        val account =
            viewModel.uiState.value.summary.accounts
                .first()
        val initialManualCount = localStore.manualCashExpenses.value.size

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON))
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(account.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountReconcileButton(account.accountId))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("999999")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_PROCEED).performClick()
        composeRule.waitForIdle()

        assertEquals(initialManualCount + 1, localStore.manualCashExpenses.value.size)
        val created = localStore.manualCashExpenses.value.single()
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(context.getString(R.string.passbook_reconcile_adjustment_merchant), created.merchantName)
        assertEquals(context.getString(R.string.passbook_reconcile_adjustment_note), created.note)

        composeRule.onNodeWithText("Local reconciliation adjustment entry created").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(initialManualCount, localStore.manualCashExpenses.value.size)
    }

    private fun sampleReconciliationSummary(
        transactionCount: Int = 1,
        currencyCode: String = "INR",
    ): AccountReconciliationSummary {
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
        val transactions =
            (1..transactionCount).map { index ->
                FinancialTransaction(
                    id = "t$index",
                    sourceSmsId = "sms_t$index",
                    accountId = "hdfc_1234",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    merchantRaw = "Coffee Shop $index",
                    merchantNormalized = "coffee_shop_$index",
                    merchantDisplayName = if (index == 1) "Coffee Shop" else "Coffee Shop $index",
                    amountPaise = if (index == 1) 2_000_00L else 100_00L,
                    occurredAtEpochMillis = 2000L + (transactionCount - index) * 1000L,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    currencyCode = currencyCode,
                )
            }
        return PassbookReconciliationCalculator.computeSummary(
            account = account,
            allTransactions = transactions,
            annotations =
                mapOf(
                    "t1" to TransactionAnnotation("t1", reconciliationStatus = TransactionReconciliationStatus.CLEARED),
                ),
            checkpoint =
                AccountReconciliationCheckpoint(
                    accountId = "hdfc_1234",
                    lastReconciledAtEpochMillis = 1000L,
                    lastReconciledBalancePaise = 10_000_00L,
                    currencyCode = currencyCode,
                ),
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
        val context = ApplicationProvider.getApplicationContext<Context>()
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
                            onCreateReconciliationAdjustment = { accountId, differencePaise ->
                                viewModel
                                    .createReconciliationAdjustment(
                                        accountId = accountId,
                                        differencePaise = differencePaise,
                                        merchantName = context.getString(R.string.passbook_reconcile_adjustment_merchant),
                                        note = context.getString(R.string.passbook_reconcile_adjustment_note),
                                    )?.id
                            },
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
                        onDeleteManualCashExpense = viewModel::deleteManualCashExpense,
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
