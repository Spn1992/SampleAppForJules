package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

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

        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.FILTER_CHIP).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.filterOptionTag(PassbookReconciliationFilter.CLEARED))
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performScrollTo().performClick()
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
        assertNull("Adjustment must not write before dialog confirmation", adjustmentDifferencePaise)
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_PROCEED).performClick()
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
    fun accountReconciliationSheet_typingSkipsVisibleRowsAndLazyLoadsOffscreenRows() {
        val summary = sampleReconciliationSummary(transactionCount = 60)
        val compositionCounts = ConcurrentHashMap<String, AtomicInteger>()

        composeRule.setContent {
            CompositionLocalProvider(
                LocalReconciliationCandidateRowCompositionObserver provides { txnId ->
                    compositionCounts.computeIfAbsent(txnId) { AtomicInteger(0) }.incrementAndGet()
                },
            ) {
                MySmsTheme {
                    PassbookAccountReconciliationSheet(
                        summary = summary,
                        accountDisplayName = "HDFC Bank ••1234",
                        hideBalances = false,
                        onToggleTransactionCleared = {},
                        onLockReconciled = {},
                        onCreateAdjustment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val initialComposedIds = compositionCounts.keys.toSet()
        assertTrue("Expected visible unlocked rows to compose initially", initialComposedIds.isNotEmpty())
        val farOffscreenId =
            summary.unlockedTransactions
                .last()
                .transaction.id
        assertFalse(
            "Off-screen row $farOffscreenId must not compose eagerly before scrolling",
            farOffscreenId in initialComposedIds,
        )

        val countsBeforeTyping = initialComposedIds.associateWith { compositionCounts[it]!!.get() }
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT)
            .performTextInput("9500")
        composeRule.waitForIdle()

        for (txnId in initialComposedIds) {
            assertEquals(
                "Typing in statement input must not recompose visible candidate row $txnId",
                countsBeforeTyping[txnId],
                compositionCounts[txnId]?.get(),
            )
        }

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_TRANSACTION_LIST)
            .performScrollToKey(farOffscreenId)
        composeRule.waitForIdle()

        assertTrue(
            "Scrolling must compose off-screen row $farOffscreenId on demand",
            (compositionCounts[farOffscreenId]?.get() ?: 0) >= 1,
        )
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.reconcileRowToggleTag(farOffscreenId))
            .assertIsDisplayed()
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
            .onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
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

    @Test
    fun candidateRow_exposesToggleableCheckboxStateAndFullPrivacySafeDescription() {
        val summary = sampleReconciliationSummary(transactionCount = 2)
        val clearedCandidate = summary.unlockedTransactions.first { it.transaction.id == "t1" }
        val unclearedCandidate = summary.unlockedTransactions.first { it.transaction.id == "t2" }
        val expectedDate = PassbookDateFormatters.formatCashDate(clearedCandidate.transaction.occurredAtEpochMillis)

        composeRule.setContent {
            MySmsTheme {
                Column {
                    ReconciliationCandidateRow(candidate = clearedCandidate, hideBalances = false, onToggle = {})
                    ReconciliationCandidateRow(candidate = unclearedCandidate, hideBalances = true, onToggle = {})
                }
            }
        }

        val clearedNode = composeRule.onNodeWithTag(PassbookReconciliationTestTags.reconcileRowToggleTag("t1")).fetchSemanticsNode()
        assertEquals(Role.Checkbox, clearedNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.On, clearedNode.config.getOrNull(SemanticsProperties.ToggleableState))
        val clearedCd = clearedNode.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
        assertTrue("Expected merchant in spoken row: $clearedCd", clearedCd.contains("Coffee Shop"))
        assertTrue("Expected date $expectedDate in spoken row: $clearedCd", clearedCd.contains(expectedDate))
        assertTrue("Expected amount in spoken row: $clearedCd", clearedCd.contains("2,000"))
        assertTrue("Expected status in spoken row: $clearedCd", clearedCd.contains("Cleared"))

        val maskedNode = composeRule.onNodeWithTag(PassbookReconciliationTestTags.reconcileRowToggleTag("t2")).fetchSemanticsNode()
        assertEquals(Role.Checkbox, maskedNode.config.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.Off, maskedNode.config.getOrNull(SemanticsProperties.ToggleableState))
        val maskedCd = maskedNode.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
        assertTrue("Expected merchant in masked row: $maskedCd", maskedCd.contains("Coffee Shop 2"))
        assertTrue("Expected hidden amount label in masked row: $maskedCd", maskedCd.contains("Amount hidden"))
        assertFalse("Masked row must not leak digits", maskedCd.contains("100"))
        assertFalse("Masked row must not leak currency symbol", maskedCd.contains("₹"))
    }

    @Test
    fun balanceCardAndInlineNotices_announcePoliteLiveStatusSafely() {
        val summary = sampleReconciliationSummary(transactionCount = 0)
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

        val liveNodeBefore = composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_BALANCE_LIVE_STATUS).fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, liveNodeBefore.config.getOrNull(SemanticsProperties.LiveRegion))
        assertNull(liveNodeBefore.config.getOrNull(SemanticsActions.OnClick))
        val spokenBefore = liveNodeBefore.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
        assertTrue("Expected hidden balance in live status: $spokenBefore", spokenBefore.contains("Amount hidden"))
        assertFalse("Live status must not leak masked amount", spokenBefore.contains("10,000") || spokenBefore.contains("₹"))

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("10000")
        composeRule.waitForIdle()
        val liveNodeBalanced = composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_BALANCE_LIVE_STATUS).fetchSemanticsNode()
        val spokenBalanced = liveNodeBalanced.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
        assertTrue("Expected Balanced in live status: $spokenBalanced", spokenBalanced.contains("Balanced"))

        val emptyNode = composeRule.onNodeWithText("All transactions in this account are already reconciled.").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, emptyNode.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun activityControl_exposesMerchantScopedLabelsAndToggleableSemantics() {
        var toggled = 0
        val cases =
            listOf(
                Triple("sms_u", TransactionReconciliationStatus.UNCLEARED, "Blue Tokai Coffee"),
                Triple("sms_c", TransactionReconciliationStatus.CLEARED, "Swiggy Instamart"),
                Triple("sms_r", TransactionReconciliationStatus.RECONCILED, "HDFC Rent Transfer"),
            )
        composeRule.setContent {
            MySmsTheme {
                Column {
                    cases.forEach { (smsId, status, merchant) ->
                        ActivityReconciliationStatusControl(
                            sourceSmsId = smsId,
                            status = status,
                            onToggleCleared = { toggled++ },
                            merchantDisplayName = merchant,
                        )
                    }
                }
            }
        }

        val uncleared = composeRule.onNodeWithTag(PassbookReconciliationTestTags.rowStatusToggleTag("sms_u")).fetchSemanticsNode().config
        assertEquals(Role.Checkbox, uncleared.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.Off, uncleared.getOrNull(SemanticsProperties.ToggleableState))
        assertTrue(
            uncleared
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
                .contains("Blue Tokai Coffee"),
        )

        val cleared = composeRule.onNodeWithTag(PassbookReconciliationTestTags.rowStatusToggleTag("sms_c")).fetchSemanticsNode().config
        assertEquals(Role.Checkbox, cleared.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.On, cleared.getOrNull(SemanticsProperties.ToggleableState))
        assertTrue(
            cleared
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
                .contains("Swiggy Instamart"),
        )

        val lockedTag = PassbookReconciliationTestTags.rowStatusToggleTag("sms_r")
        val locked = composeRule.onNodeWithTag(lockedTag, useUnmergedTree = true).fetchSemanticsNode().config
        assertNull("Reconciled control must not expose checkbox role", locked.getOrNull(SemanticsProperties.Role))
        assertNull("Reconciled control must not expose toggleable state", locked.getOrNull(SemanticsProperties.ToggleableState))
        assertTrue(
            locked
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
                .contains("HDFC Rent Transfer"),
        )

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.rowStatusToggleTag("sms_u")).performClick()
        assertEquals(1, toggled)
    }

    @Test
    fun reconciliationRows_reflowAt200PercentFontScaleAndMeetThemeContrast() {
        val longMerchant = "International Specialty Coffee Roasters & Bakery Pvt Ltd"
        val baseSummary = sampleReconciliationSummary(transactionCount = 1)
        val longCandidate =
            baseSummary.unlockedTransactions.first().let { item ->
                item.copy(transaction = item.transaction.copy(merchantDisplayName = longMerchant))
            }
        val schemes = linkedMapOf<ThemePreference, ColorScheme>()

        composeRule.setContent {
            for (pref in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = pref) { schemes[pref] = MaterialTheme.colorScheme }
            }
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 2f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        Column {
                            ReconciliationBalanceCard(clearedBalancePaise = 800_000L, differencePaise = 150_000L, hideBalances = false)
                            ReconciliationCandidateRow(candidate = longCandidate, hideBalances = false, onToggle = {})
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val rowNode = composeRule.onNodeWithTag(PassbookReconciliationTestTags.reconcileRowToggleTag("t1"))
        val rowBounds = rowNode.getUnclippedBoundsInRoot()
        assertTrue("Candidate row must fit within 320dp width, right=${rowBounds.right}", rowBounds.right <= 321.dp)
        assertTrue("Candidate row must keep >= 48dp touch target, height=${rowBounds.height}", rowBounds.height >= 48.dp)
        val balanceBounds = composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_CLEARED_BALANCE).getUnclippedBoundsInRoot()
        assertTrue("Balance row must fit within 320dp width, right=${balanceBounds.right}", balanceBounds.right <= 321.dp)
        composeRule.onNodeWithText(longMerchant, useUnmergedTree = true).assertIsDisplayed()

        for ((pref, scheme) in schemes) {
            val unclearedTint = reconciliationStatusTint(TransactionReconciliationStatus.UNCLEARED, scheme)
            assertEquals("UNCLEARED icon must be opaque in $pref", 1f, unclearedTint.alpha)
            for (surface in listOf(scheme.surfaceContainerLowest, scheme.surfaceContainerLow)) {
                val fg = if (unclearedTint.alpha < 1f) unclearedTint.compositeOver(surface) else unclearedTint
                val l1 = fg.luminance().toDouble()
                val l2 = surface.luminance().toDouble()
                val ratio = (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
                assertTrue("Expected UNCLEARED icon contrast >= 3.0 in $pref, got $ratio", ratio >= 3.0)
            }
        }
    }

    @Test
    fun foreignCandidateRow_rendersNativeCurrencySymbolInsteadOfInr() {
        val nativeSummary =
            sampleReconciliationSummary(
                transactionCount = 1,
                currencyCode = "USD",
                offlineFxRates = emptyMap(),
            )
        composeRule.setContent {
            MySmsTheme {
                PassbookAccountReconciliationSheet(
                    summary = nativeSummary,
                    accountDisplayName = "HDFC Bank ••1234",
                    hideBalances = false,
                    onToggleTransactionCleared = {},
                    onLockReconciled = {},
                    onCreateAdjustment = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val row =
            composeRule
                .onNodeWithTag(
                    PassbookReconciliationTestTags.reconcileRowToggleTag("t1"),
                ).performScrollTo()
                .fetchSemanticsNode()
        val cd = row.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
        assertTrue("Expected native USD symbol in row: $cd", cd.contains("$2,000.00"))
        assertFalse("Native foreign candidate row must not render INR symbol: $cd", cd.contains("₹"))
        composeRule.onNodeWithText("-$2,000.00", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun sampleReconciliationSummary(
        transactionCount: Int = 1,
        currencyCode: String = "INR",
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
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
            offlineFxRates = offlineFxRates,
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
