package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookBulkSelectionComposeTest {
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

    @Test
    fun longPressEntry_singleTapToggle_bulkRecategorizeAndUndoRollback() {
        val viewModel = createSeededViewModel()
        val visible = viewModel.uiState.value.visibleActivityTransactions
        val firstTxn = visible[0]
        val secondTxn = visible[1]

        mountPassbookScreen(viewModel)

        // Long-pressing first row enters selection mode and displays PrivateSmsBulkSelectionBar
        composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.SELECTED_COUNT)
            .assertTextContains("1 selected")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Row exposes Checkbox role, selected state, and >= 48.dp touch height
        composeRule
            .onNodeWithTag("txn_row_${firstTxn.sourceSmsId}")
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertHeightIsAtLeast(48.dp)

        // Single tap on second row toggles selection instead of opening detail sheet
        composeRule.onNodeWithTag("txn_row_${secondTxn.sourceSmsId}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.SELECTED_COUNT)
            .assertTextContains("2 selected")

        // Open bulk Category picker sheet and select Travel
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.RECATEGORIZE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.CATEGORY_SHEET).assertIsDisplayed()

        // Bulk category chips must expose Role.Button with no ToggleableState (WCAG 2.2 SC 4.1.2)
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        listOf(
            PassbookBulkSelectionTestTags.CATEGORY_AUTO_OPTION,
            PassbookBulkSelectionTestTags.categoryOptionTag(travelKey),
        ).forEach { chipTag ->
            composeRule
                .onNodeWithTag(chipTag)
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        }

        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.categoryOptionTag(travelKey))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(travelKey, viewModel.uiState.value.categoryKeyOverrides[firstTxn.id])
        assertEquals(travelKey, viewModel.uiState.value.categoryKeyOverrides[secondTxn.id])
        assertFalse(viewModel.uiState.value.isActivitySelectionMode)
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertDoesNotExist()

        // Confirmation snackbar appears with Undo action that reverts both rows
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertNull(viewModel.uiState.value.categoryKeyOverrides[firstTxn.id])
        assertNull(viewModel.uiState.value.categoryKeyOverrides[secondTxn.id])
    }

    @Test
    fun headerSelectButton_bulkTagPreservesNotesAndSystemBackClearsSelectionFirst() {
        val viewModel = createSeededViewModel()
        val firstTxn = viewModel.uiState.value.visibleActivityTransactions[0]
        viewModel.setTransactionAnnotation(
            transactionId = firstTxn.id,
            note = "Keep this note",
            tags = listOf("existing"),
            excludedFromSpend = false,
            personalSharePaise = 25_000L,
        )
        viewModel.setSearchQuery(firstTxn.merchantDisplayName)
        val parentBackCount = AtomicInteger(0)

        mountPassbookScreen(viewModel, onParentBack = { parentBackCount.incrementAndGet() })

        // Accessible Select action inside More overflow enters selection mode with 0 selected and >= 48dp touch height
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.SELECT_TOGGLE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertIsDisplayed()

        // Select All selects only filtered visible rows
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECT_ALL_BUTTON).performClick()
        composeRule.waitForIdle()
        val filteredIds =
            viewModel.uiState.value.visibleActivityTransactions
                .map { it.id }
                .toSet()
        assertEquals(filteredIds, viewModel.uiState.value.selectedTransactionIds)

        // Pressing system Back clears selection FIRST without clearing search query or delegating to parent
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.isActivitySelectionMode)
        assertTrue(
            viewModel.uiState.value.selectedTransactionIds
                .isEmpty(),
        )
        assertEquals(firstTxn.merchantDisplayName, viewModel.uiState.value.searchQuery)
        assertEquals(0, parentBackCount.get())

        // Re-enter via More -> Select, select all, and apply bulk tag "goa-trip"
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECT_TOGGLE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECT_ALL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.ADD_TAG_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.TAG_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.TAG_INPUT).performTextInput("goa-trip")
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.TAG_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()

        val updated = viewModel.uiState.value.transactionAnnotations[firstTxn.id]!!
        assertEquals("Keep this note", updated.note)
        assertEquals(listOf("existing", "goa-trip"), updated.tags)
        assertEquals(25_000L, updated.personalSharePaise)
    }

    @Test
    fun privacyMode_masksSelectedRowsAndBulkSnackbarAnnouncementsWithoutLeakingAmounts() {
        val viewModel = createSeededViewModel()
        viewModel.toggleHideBalances()
        assertTrue(viewModel.uiState.value.hideBalances)

        val firstTxn =
            viewModel.uiState.value.visibleActivityTransactions
                .first { it.countsTowardMonthlySpend }
        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()

        // Selected row contentDescription must keep amounts masked and never contain currency digits
        val rowNode = composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").fetchSemanticsNode()
        val rowCd = rowNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Expected masked amount in TalkBack CD, got: $rowCd", rowCd.contains("hidden", ignoreCase = true))
        assertFalse("Expected no rupee symbol in masked row CD, got: $rowCd", rowCd.contains("₹"))

        // Exclude from spend via More overflow -> confirmation snackbar must not disclose rupee amounts
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.TOGGLE_EXCLUDE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val snackbarNode =
            composeRule
                .onNodeWithText("Excluded 1 transaction from spend")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val snackbarText = snackbarNode.config[SemanticsProperties.Text].joinToString(" ") { it.text }
        assertFalse("Expected no rupee symbol in bulk snackbar, got: $snackbarText", snackbarText.contains("₹"))
    }

    @Test
    fun bulkSelectionHeaderAndSheets_exposeAccessibleLabelInNameAndChipRoleSemantics() {
        val viewModel = createSeededViewModel()
        val firstTxn = viewModel.uiState.value.visibleActivityTransactions[0]
        viewModel.setTransactionAnnotation(
            transactionId = firstTxn.id,
            note = "",
            tags = listOf("existing"),
            excludedFromSpend = false,
            personalSharePaise = null,
        )
        mountPassbookScreen(viewModel)

        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.SELECT_TOGGLE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains("Select")
            .assertContentDescriptionEquals("Select, enter multi-select mode")
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.SELECT_TOGGLE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains("Done")
            .assertContentDescriptionEquals("Done, exit multi-select mode")

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECT_ALL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.ADD_TAG_BUTTON).performClick()
        composeRule.waitForIdle()

        // Quick-pick tag chips toggle selection state, so they retain FilterChip Checkbox/Selected semantics
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.quickTagChipTag("existing"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    @Test
    fun bulkTagSheet_quickPickHeaderExposesHeadingSemantics() {
        composeRule.setContent {
            MySmsTheme {
                PassbookBulkTagSheet(
                    selectedCount = 2,
                    availableTags = listOf("travel", "reimbursable"),
                    onApplyTags = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Existing tags")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun togglingSelectionWithMandateCaps_recomposesOnlyToggledRowAndSkipsUnselectedRows() {
        val viewModel = createSeededViewModel()
        val uiState = viewModel.uiState.value
        assertTrue("Expected multiple settled transactions", uiState.filteredSettledActivity.size >= 3)
        assertTrue("Expected mandate caps to exercise memoization", uiState.filteredMandateCaps.isNotEmpty())

        val firstTxn = uiState.visibleActivityTransactions[0]
        val secondTxn = uiState.visibleActivityTransactions[1]
        val compositionCounts = ConcurrentHashMap<String, AtomicInteger>()

        mountPassbookScreen(
            viewModel = viewModel,
            onRowComposed = { txnId ->
                compositionCounts.computeIfAbsent(txnId) { AtomicInteger(0) }.incrementAndGet()
            },
        )

        // Enter selection mode via long-press on the first row
        composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTED_COUNT).assertTextContains("1 selected")

        val composedRowIds = compositionCounts.keys.toSet()
        assertTrue(
            "Expected at least one unselected visible row to be composed, got: $composedRowIds",
            composedRowIds.any { it != firstTxn.id && it != secondTxn.id },
        )

        val beforeSelectCounts = composedRowIds.associateWith { compositionCounts[it]!!.get() }
        composeRule.onNodeWithTag("txn_row_${secondTxn.sourceSmsId}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTED_COUNT).assertTextContains("2 selected")

        val afterSelectCounts = composedRowIds.associateWith { compositionCounts[it]!!.get() }
        assertOnlyToggledRowRecomposed(
            composedRowIds = composedRowIds,
            toggledRowId = secondTxn.id,
            beforeCounts = beforeSelectCounts,
            afterCounts = afterSelectCounts,
            actionLabel = "select",
        )

        composeRule.onNodeWithTag("txn_row_${secondTxn.sourceSmsId}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTED_COUNT).assertTextContains("1 selected")

        val afterDeselectCounts = composedRowIds.associateWith { compositionCounts[it]!!.get() }
        assertOnlyToggledRowRecomposed(
            composedRowIds = composedRowIds,
            toggledRowId = secondTxn.id,
            beforeCounts = afterSelectCounts,
            afterCounts = afterDeselectCounts,
            actionLabel = "deselect",
        )
    }

    @Test
    fun pinnedBulkBar_staysVisibleAfterScrollingAndHidesOnTabSwitch() {
        val extraDebits =
            (1..20).map { index ->
                PassbookSmsRecord(
                    smsId = "SMS-SCROLL-$index",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "INR ${100 + index}.00 debited from HDFC Bank A/c XX1234 to Merchant$index " +
                            "via UPI. UPI Ref 63091000${1000 + index}. Avl Bal: INR 40,000.00.",
                    timestampEpochMillis =
                        SamplePassbookCorpus.istEpochMillis(2026, 11, (index % 25) + 1, 10, index),
                )
            }
        val viewModel =
            createSeededViewModel(
                messages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus() + extraDebits,
            )
        val visible = viewModel.uiState.value.visibleActivityTransactions
        assertTrue("Expected enough rows to scroll", visible.size >= 20)
        val firstTxn = visible.first()
        val lastTxn = visible.last()

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertIsDisplayed()

        // Scroll to the bottom of the Activity list; the pinned bulk bar must stay visible
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey(lastTxn.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertIsDisplayed()

        // Switching away from Activity tab hides the pinned bar immediately
        composeRule.runOnIdle {
            viewModel.selectTab(PassbookTab.OVERVIEW)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertDoesNotExist()
    }

    @Test
    fun excludeButton_disabledForNonDebitSelectionAndExcludesOnlyDebitsInMixedSelection() {
        val creditSms =
            PassbookSmsRecord(
                smsId = "SMS-CREDIT-UI",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 50,000.00 credited to HDFC Bank A/c XX1234 from Acme Payroll " +
                        "via NEFT. Avl Bal: INR 95,000.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 29, 23, 0),
            )
        val viewModel =
            createSeededViewModel(
                messages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus() + creditSms,
            )
        val visible = viewModel.uiState.value.visibleActivityTransactions
        val creditTxn = visible.first { it.sourceSmsId == "SMS-CREDIT-UI" }
        val debitTxn = visible.first { it.countsTowardMonthlySpend }
        assertFalse(creditTxn.countsTowardMonthlySpend)

        mountPassbookScreen(viewModel)

        // Select only the credit transaction -> Exclude must be disabled while Category/Tag remain enabled
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey(creditTxn.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_${creditTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTED_COUNT).assertTextContains("1 selected")
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.RECATEGORIZE_BUTTON).assertIsEnabled()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.ADD_TAG_BUTTON).assertIsEnabled()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.TOGGLE_EXCLUDE_BUTTON).assertIsNotEnabled()
        // Dismiss overflow menu before selecting the second row
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).performClick()
        composeRule.waitForIdle()

        // Add a spend-eligible debit -> Exclude becomes enabled and excludes only the debit
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey(debitTxn.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_${debitTxn.sourceSmsId}").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTED_COUNT).assertTextContains("2 selected")
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.TOGGLE_EXCLUDE_BUTTON)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.transactionAnnotations[debitTxn.id]
                ?.excludedFromSpend == true,
        )
        assertNull(viewModel.uiState.value.transactionAnnotations[creditTxn.id])
        assertFalse(viewModel.uiState.value.isActivitySelectionMode)
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertDoesNotExist()
        composeRule.onNodeWithText("Excluded 1 transaction from spend").assertIsDisplayed()
    }

    private fun assertOnlyToggledRowRecomposed(
        composedRowIds: Set<String>,
        toggledRowId: String,
        beforeCounts: Map<String, Int>,
        afterCounts: Map<String, Int>,
        actionLabel: String,
    ) {
        assertTrue(
            "Expected toggled row $toggledRowId to recompose on $actionLabel",
            afterCounts.getValue(toggledRowId) > beforeCounts.getValue(toggledRowId),
        )
        for (txnId in composedRowIds) {
            if (txnId != toggledRowId) {
                assertEquals(
                    "Row $txnId should record zero extra recompositions on $actionLabel of $toggledRowId",
                    beforeCounts.getValue(txnId),
                    afterCounts.getValue(txnId),
                )
            }
        }
    }

    private fun createSeededViewModel(
        messages: List<PassbookSmsRecord> = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
    ): PassbookViewModel =
        PassbookViewModel(
            financeAuthSessionManager = FinanceAuthSessionManager(),
            defaultDispatcher = Dispatchers.Main.immediate,
            ioDispatcher = Dispatchers.Main.immediate,
        ).apply {
            runBlocking {
                ingestMessages(
                    messages = messages,
                    referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                    monthLabelOverride = "Nov 2026",
                )
            }
            selectTab(PassbookTab.ACTIVITY)
        }

    private fun mountPassbookScreen(
        viewModel: PassbookViewModel,
        onParentBack: (() -> Unit)? = null,
        onRowComposed: ((String) -> Unit)? = null,
    ) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalSettledActivityRowCompositionObserver provides onRowComposed,
            ) {
                MySmsTheme {
                    if (onParentBack != null) {
                        BackHandler(onBack = onParentBack)
                    }
                    val uiState by viewModel.uiState.collectAsState()
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = viewModel::toggleHideBalances,
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = viewModel::selectTransaction,
                        onApplyOverride = viewModel::applyTransactionOverride,
                        onOpenSourceSms = {},
                        onSearchQueryChange = viewModel::setSearchQuery,
                        onClearAllFilters = viewModel::clearActivityFilters,
                        selectedTab = uiState.selectedTab,
                        onSelectTab = viewModel::selectTab,
                        onToggleActivitySelectionMode = viewModel::toggleActivitySelectionMode,
                        onToggleTransactionSelection = viewModel::toggleTransactionSelection,
                        onSelectAllVisibleActivity = viewModel::selectAllVisibleActivityTransactions,
                        onClearTransactionSelection = viewModel::clearTransactionSelection,
                        onBulkSetCategoryKeyOverride = viewModel::bulkSetCategoryKeyOverride,
                        onBulkAddTags = viewModel::bulkAddTags,
                        onBulkSetExcludedFromSpend = viewModel::bulkSetExcludedFromSpend,
                        onUndoBulkAction = viewModel::undoBulkAction,
                        onDismissBulkActionFeedback = viewModel::dismissBulkActionFeedback,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
