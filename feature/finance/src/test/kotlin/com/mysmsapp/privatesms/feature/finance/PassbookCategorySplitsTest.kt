package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class PassbookCategorySplitsTest {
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

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val createdViewModels = mutableListOf<PassbookViewModel>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun resolveCategoryAllocationsPaise_scalesProportionallyWithDeterministicLargestRemainderAndRemapsDeletedCustom() {
        val txn = sampleDebitTransaction(id = "txn_target", merchant = "Target", amountPaise = 100_000L)
        val householdCustom = PassbookCustomCategory(id = "household", label = "Household")
        val customById = mapOf(householdCustom.id to householdCustom)
        val deletedCustomKey = PassbookCategoryKey.custom("deleted_cat")
        val fallbackOther = PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.OTHER)

        // 1. Exact split matching effective spend (no refund, no personal share)
        val exactAnnotation =
            TransactionAnnotation(
                transactionId = txn.id,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 70_000L, "Home goods"),
                        TransactionCategorySplit(householdCustom.key, 30_000L, "Soap"),
                    ),
            )
        val exactAllocations =
            resolveCategoryAllocationsPaise(
                transaction = txn,
                annotation = exactAnnotation,
                fallbackCategory = fallbackOther,
                customCategoriesById = customById,
                linkedRefundPaise = 0L,
            )
        assertEquals(2, exactAllocations.size)
        assertEquals(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), exactAllocations[0].categoryKey)
        assertEquals(70_000L, exactAllocations[0].amountPaise)
        assertEquals("Home goods", exactAllocations[0].note)
        assertEquals(householdCustom.key, exactAllocations[1].categoryKey)
        assertEquals(30_000L, exactAllocations[1].amountPaise)
        assertEquals(100_000L, exactAllocations.sumOf { it.amountPaise })

        // 2. Proportional scaling with linked refund (effective spend = 60_000L)
        val refundedAllocations =
            resolveCategoryAllocationsPaise(
                transaction = txn,
                annotation = exactAnnotation,
                fallbackCategory = fallbackOther,
                customCategoriesById = customById,
                linkedRefundPaise = 40_000L,
            )
        assertEquals(42_000L, refundedAllocations[0].amountPaise)
        assertEquals(18_000L, refundedAllocations[1].amountPaise)
        assertEquals(60_000L, refundedAllocations.sumOf { it.amountPaise })

        // 3. Deterministic largest-remainder tie-breaking: 100 paise across 3 equal legs -> 34, 33, 33
        val smallTxn = sampleDebitTransaction(id = "txn_small", merchant = "Corner Store", amountPaise = 100L)
        val threeWayAnnotation =
            TransactionAnnotation(
                transactionId = smallTxn.id,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), 100L),
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 100L),
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL), 100L),
                    ),
            )
        val threeWay =
            resolveCategoryAllocationsPaise(
                transaction = smallTxn,
                annotation = threeWayAnnotation,
                fallbackCategory = fallbackOther,
                linkedRefundPaise = 0L,
            )
        assertEquals(listOf(34L, 33L, 33L), threeWay.map { it.amountPaise })
        assertEquals(100L, threeWay.sumOf { it.amountPaise })

        // 4. Personal share scaling + deleted custom category remapped to OTHER and merged with existing OTHER leg
        val deletedCustomAnnotation =
            TransactionAnnotation(
                transactionId = txn.id,
                personalSharePaise = 50_000L,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 50_000L),
                        TransactionCategorySplit(deletedCustomKey, 25_000L),
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.OTHER), 25_000L),
                    ),
            )
        val remapped =
            resolveCategoryAllocationsPaise(
                transaction = txn,
                annotation = deletedCustomAnnotation,
                fallbackCategory = fallbackOther,
                customCategoriesById = emptyMap(),
                linkedRefundPaise = 0L,
            )
        assertEquals(2, remapped.size)
        assertEquals(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), remapped[0].categoryKey)
        assertEquals(25_000L, remapped[0].amountPaise)
        assertEquals(PassbookCategoryKey.of(PassbookExpenseCategory.OTHER), remapped[1].categoryKey)
        assertEquals(25_000L, remapped[1].amountPaise)
        assertEquals(50_000L, remapped.sumOf { it.amountPaise })

        // 5. Excluded from spend returns empty allocations
        val excluded =
            resolveCategoryAllocationsPaise(
                transaction = txn,
                annotation = exactAnnotation.copy(excludedFromSpend = true),
                fallbackCategory = fallbackOther,
                customCategoriesById = customById,
                linkedRefundPaise = 0L,
            )
        assertTrue(excluded.isEmpty())
    }

    @Test
    fun categoryAggregationAndBudgets_distributeSplitLegsWithoutDoubleCountingOrChangingNetSpend() {
        val householdCustom = PassbookCustomCategory(id = "household", label = "Household")
        val targetTxn = sampleDebitTransaction(id = "txn_target", merchant = "Target", amountPaise = 100_000L)
        val swiggyTxn = sampleDebitTransaction(id = "txn_swiggy", merchant = "Swiggy", amountPaise = 50_000L)
        val annotations =
            mapOf(
                targetTxn.id to
                    TransactionAnnotation(
                        transactionId = targetTxn.id,
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 70_000L),
                                TransactionCategorySplit(householdCustom.key, 30_000L),
                            ),
                    ),
            )

        val aggregation =
            PassbookAnalyticsCalculator.computeCategoryAggregation(
                settledActivity = listOf(targetTxn, swiggyTxn),
                periodBounds = null,
                selectedAccountId = null,
                categorizer = { txn -> PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategorizer.categorize(txn)) },
                annotations = annotations,
                customCategories = listOf(householdCustom),
            )

        // Overall total spend is unchanged (100_000 + 50_000 = 150_000)
        assertEquals(150_000L, aggregation.totalsByKey.values.sum())
        assertEquals(70_000L, aggregation.totalsByKey[PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)])
        assertEquals(30_000L, aggregation.totalsByKey[householdCustom.key])
        assertEquals(50_000L, aggregation.totalsByKey[PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)])

        // Budgets consume the same split totals
        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING).rawKey,
                    yearMonth = "2026-11",
                    limitPaise = 100_000L,
                ),
                PassbookBudgetConfig(
                    scopeKey = householdCustom.key.rawKey,
                    yearMonth = "2026-11",
                    limitPaise = 50_000L,
                ),
            )
        val budgetSummary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-11",
                netSpendPaise = 150_000L,
                categoryTotalsByKeyPaise = aggregation.totalsByKey,
                budgets = budgets,
                customCategories = listOf(householdCustom),
            )
        val shoppingBudget =
            budgetSummary.categoryProgresses.first { it.categoryKey == PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING) }
        val householdBudget =
            budgetSummary.categoryProgresses.first { it.categoryKey == householdCustom.key }
        assertEquals(70_000L, shoppingBudget.spentPaise)
        assertEquals(30_000L, householdBudget.spentPaise)
    }

    @Test
    fun csvExporter_formatsSplitCategoriesWithProportionalAmountsAndKeepsSingleCategoryUnchanged() {
        val householdCustom = PassbookCustomCategory(id = "household", label = "Household")
        val targetTxn = sampleDebitTransaction(id = "txn_target", merchant = "Target", amountPaise = 100_000L)
        val swiggyTxn = sampleDebitTransaction(id = "txn_swiggy", merchant = "Swiggy", amountPaise = 50_000L)
        val annotations =
            mapOf(
                targetTxn.id to
                    TransactionAnnotation(
                        transactionId = targetTxn.id,
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 70_000L),
                                TransactionCategorySplit(householdCustom.key, 30_000L),
                            ),
                    ),
            )
        val refundLink =
            RefundLink(
                refundTransactionId = "txn_refund_1",
                debitTransactionId = targetTxn.id,
                appliedAmountPaise = 20_000L,
                updatedAtEpochMillis = 1_794_652_900_000L,
            )

        val out = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(
            transactions = listOf(targetTxn, swiggyTxn),
            outputStream = out,
            customCategories = listOf(householdCustom),
            annotations = annotations,
            refundLinks = listOf(refundLink),
        )
        val csv = out.toString(Charsets.UTF_8.name())
        val lines = csv.trim().lines()
        assertEquals(3, lines.size)
        // Refund reduced 1000.00 to 800.00 -> 560.00 Shopping | 240.00 Household
        assertTrue("Unexpected CSV line: ${lines[1]}", lines[1].contains("Shopping (560.00) | Household (240.00)"))
        // Single-category transaction remains unchanged
        assertTrue("Unexpected CSV line: ${lines[2]}", lines[2].contains(",Food & Dining,"))
    }

    @Test
    fun activityFilteringAndSearch_matchesAnySplitCategoryAndSplitNote() {
        val vm = createSeededViewModel()
        val debitTxn =
            vm.uiState.value.summary.settledActivity
                .first { it.direction == TransactionDirection.DEBIT }

        vm.setTransactionAnnotation(
            transactionId = debitTxn.id,
            note = "Big store trip",
            tags = emptyList(),
            categorySplits =
                listOf(
                    TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), 50_000L, "Fresh apples"),
                    TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 34_500L, "Lamp"),
                ),
        )

        // Filtering by Food & Dining includes the split transaction
        vm.toggleCategoryKeyFilter(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING))
        assertEquals(
            listOf(debitTxn.id),
            vm.uiState.value.filteredSettledActivity
                .map { it.id },
        )

        // Filtering by Shopping also includes the split transaction
        vm.toggleCategoryKeyFilter(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING))
        assertEquals(
            listOf(debitTxn.id),
            vm.uiState.value.filteredSettledActivity
                .map { it.id },
        )

        // Filtering by Travel excludes the split transaction
        vm.toggleCategoryKeyFilter(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL))
        assertTrue(
            vm.uiState.value.filteredSettledActivity
                .isEmpty(),
        )

        // Clearing category filter (toggle Travel off) and searching by split note finds the transaction
        vm.toggleCategoryKeyFilter(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL))
        vm.setSearchQuery("Fresh apples")
        assertEquals(
            listOf(debitTxn.id),
            vm.uiState.value.filteredSettledActivity
                .map { it.id },
        )
    }

    @Test
    @Suppress("LongMethod")
    fun detailSheetSplitEditor_validatesBalancesSavesClearsAndHidesOnCredits() {
        val vm = createSeededViewModel()
        val debitTxn =
            vm.uiState.value.summary.settledActivity
                .first { it.direction == TransactionDirection.DEBIT }

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onToggleCategoryKeyFilter = vm::toggleCategoryKeyFilter,
                    onSetCategoryKeyOverride = vm::setCategoryKeyOverride,
                    onSaveTransactionCategorySplitsAnnotation = vm::setTransactionAnnotation,
                    selectedTab = PassbookTab.ACTIVITY,
                )
            }
        }
        composeRule.waitForIdle()

        // Open debit transaction detail
        composeRule.runOnIdle { vm.selectTransaction(debitTxn.id) }
        composeRule.waitForIdle()

        // Click "Split categories"
        composeRule
            .onNodeWithTag("detail_split_categories_toggle_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Editor appears with 2 legs initialized to a balanced 50/50 split -> Save enabled
        composeRule.onNodeWithTag("detail_category_splits_editor").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("save_override_button").assertIsEnabled()

        // Enter 500 in leg 0 and 200 in leg 1 -> remaining ₹145.00, Save disabled
        composeRule.onNodeWithTag("detail_split_leg_amount_0").performScrollTo().performTextReplacement("500")
        composeRule.onNodeWithTag("detail_split_leg_amount_1").performScrollTo().performTextReplacement("200")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_category_splits_remaining_text").performScrollTo().assertTextContains("145", substring = true)
        composeRule.onNodeWithTag("save_override_button").assertIsNotEnabled()

        // Enter 345 in leg 1 -> total 845.00, balanced, Save enabled
        composeRule.onNodeWithTag("detail_split_leg_amount_1").performScrollTo().performTextReplacement("345")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(
                "detail_category_splits_remaining_text",
            ).performScrollTo()
            .assertTextContains("Fully allocated", substring = true)
        composeRule.onNodeWithTag("save_override_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        // Verify persisted splits in ViewModel
        val savedSplits =
            vm.uiState.value.transactionAnnotations[debitTxn.id]
                ?.categorySplits
                .orEmpty()
        assertEquals(2, savedSplits.size)
        assertEquals(50_000L, savedSplits[0].amountPaise)
        assertEquals(34_500L, savedSplits[1].amountPaise)

        // Activity row displays multi-category split indicator badge
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_${debitTxn.sourceSmsId}"))
        composeRule
            .onNodeWithTag("txn_category_split_badge_${debitTxn.id}", useUnmergedTree = true)
            .assertIsDisplayed()
            .onChild()
            .assertTextContains("Split · 2 categories", substring = true)

        // Filter by first split category -> badge shows category + allocated amount
        composeRule.runOnIdle { vm.toggleCategoryKeyFilter(savedSplits[0].categoryKey) }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_${debitTxn.sourceSmsId}"))
        composeRule
            .onNodeWithTag("txn_category_split_badge_${debitTxn.id}", useUnmergedTree = true)
            .assertIsDisplayed()
            .onChild()
            .assertTextContains("500", substring = true)

        // Re-open detail and click Clear split -> clears splits back to single category
        composeRule.runOnIdle {
            vm.toggleCategoryKeyFilter(savedSplits[0].categoryKey)
            vm.selectTransaction(debitTxn.id)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_category_splits_clear_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_override_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertTrue(
            vm.uiState.value.transactionAnnotations[debitTxn.id]
                ?.categorySplits
                .isNullOrEmpty(),
        )

        // Open credit transaction detail -> Split categories button is NOT shown
        val creditTxn =
            vm.uiState.value.summary.settledActivity
                .first { it.direction == TransactionDirection.CREDIT }
        composeRule.runOnIdle { vm.selectTransaction(creditTxn.id) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_categories_toggle_button").assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun hideBalances_masksSplitBadgeAndSplitEditorRemainingAndAmountsForVisualAndTalkBack() {
        val vm = createSeededViewModel()
        val debitTxn =
            vm.uiState.value.summary.settledActivity
                .first { it.direction == TransactionDirection.DEBIT }
        vm.setTransactionAnnotation(
            transactionId = debitTxn.id,
            note = "",
            tags = emptyList(),
            categorySplits =
                listOf(
                    TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), 50_000L),
                    TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 34_500L),
                ),
        )
        vm.toggleCategoryKeyFilter(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING))
        vm.toggleHideBalances()
        assertTrue(vm.uiState.value.hideBalances)

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onSaveTransactionCategorySplitsAnnotation = vm::setTransactionAnnotation,
                    selectedTab = PassbookTab.ACTIVITY,
                )
            }
        }
        composeRule.waitForIdle()

        // Filtered Activity row badge must mask ₹500 both visually and in TalkBack contentDescription
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_${debitTxn.sourceSmsId}"))
        val badgeTextNode =
            composeRule
                .onNodeWithTag("txn_category_split_badge_${debitTxn.id}", useUnmergedTree = true)
                .assertIsDisplayed()
                .onChild()
        badgeTextNode.assertTextContains("•••••", substring = true)
        val badgeDesc =
            badgeTextNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertFalse("TalkBack badge description leaked unmasked amount: $badgeDesc", badgeDesc.contains("500"))

        // Open detail sheet -> split editor shows existing splits masked; edit leg 1 to cause mismatch and verify remaining is masked
        composeRule.runOnIdle { vm.selectTransaction(debitTxn.id) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_leg_amount_1").performScrollTo().performTextReplacement("200")
        composeRule.waitForIdle()

        val remainingNode = composeRule.onNodeWithTag("detail_category_splits_remaining_text", useUnmergedTree = true)
        remainingNode.assertTextContains("•••••", substring = true)
        val remainingDesc =
            remainingNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertFalse("TalkBack remaining description leaked unmasked amount: $remainingDesc", remainingDesc.contains("145"))

        // Adding a 3rd leg while hideBalances is true keeps its amount masked until revealed and still saves initialLegPaise
        composeRule.onNodeWithTag("detail_category_splits_add_leg_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_leg_privacy_hint_2").performScrollTo().assertIsDisplayed()
        assertEquals(
            "",
            composeRule
                .onNodeWithTag("detail_split_leg_amount_2")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.EditableText)
                ?.text
                .orEmpty(),
        )

        // Revealing the added leg exposes the formatted remaining amount (145), and hiding masks it again
        composeRule.onNodeWithTag("detail_split_leg_reveal_2").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_leg_amount_2").assertTextContains("145", substring = true)
        composeRule.onNodeWithTag("detail_split_leg_reveal_2").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_split_leg_privacy_hint_2").performScrollTo().assertIsDisplayed()

        // Saving while leg 2 is masked still resolves initialLegPaise (14_500L)
        composeRule.onNodeWithTag("save_override_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        val savedSplits =
            vm.uiState.value.transactionAnnotations[debitTxn.id]
                ?.categorySplits
                .orEmpty()
        assertEquals(listOf(50_000L, 20_000L, 14_500L), savedSplits.map { it.amountPaise })
    }

    @Test
    fun bulkSetCategoryKeyOverride_clearsCategorySplitsAndUndoRestoresThem() {
        val vm = createSeededViewModel()
        val debitTxn =
            vm.uiState.value.summary.settledActivity
                .first { it.direction == TransactionDirection.DEBIT }
        val splits =
            listOf(
                TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), 50_000L, "Snacks"),
                TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 34_500L, "Household"),
            )
        vm.setTransactionAnnotation(debitTxn.id, note = "Big run", tags = listOf("home"), categorySplits = splits)
        assertEquals(
            splits,
            vm.uiState.value.transactionAnnotations[debitTxn.id]
                ?.categorySplits,
        )

        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        vm.bulkSetCategoryKeyOverride(setOf(debitTxn.id), travelKey, "Travel")
        val afterBulk = vm.uiState.value.transactionAnnotations[debitTxn.id]
        assertTrue(afterBulk?.categorySplits.isNullOrEmpty())
        assertEquals("Big run", afterBulk?.note)
        assertEquals(listOf("home"), afterBulk?.tags)
        assertEquals(travelKey, vm.uiState.value.categoryKeyOverrides[debitTxn.id])

        val undoAction =
            vm.uiState.value.pendingBulkActionFeedback!!
                .undoAction
        vm.undoBulkAction(undoAction)
        assertEquals(
            splits,
            vm.uiState.value.transactionAnnotations[debitTxn.id]
                ?.categorySplits,
        )
        assertEquals(null, vm.uiState.value.categoryKeyOverrides[debitTxn.id])

        // Splits-only annotation is removed on bulk recategorization and restored on undo
        vm.setTransactionAnnotation(debitTxn.id, note = "", tags = emptyList(), categorySplits = splits)
        vm.bulkSetCategoryKeyOverride(setOf(debitTxn.id), travelKey, "Travel")
        assertEquals(null, vm.uiState.value.transactionAnnotations[debitTxn.id])
        vm.undoBulkAction(
            vm.uiState.value.pendingBulkActionFeedback!!
                .undoAction,
        )
        assertEquals(
            splits,
            vm.uiState.value.transactionAnnotations[debitTxn.id]
                ?.categorySplits,
        )
    }

    private fun createSeededViewModel(): PassbookViewModel {
        val nov14 = 1_794_652_800_000L
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-split-debit-1",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Spent Rs.845.00 on HDFC Bank A/c XX4821 at Swiggy on 14-11-2026 via UPI Ref 506812345678. " +
                            "Avl Bal Rs.24,500.00.",
                    timestampEpochMillis = nov14,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "sms-split-credit-1",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Credited Rs.5,000.00 to HDFC Bank A/c XX4821 from ACME CORP on 14-11-2026 via IMPS Ref 506899999999. " +
                            "Avl Bal Rs.29,500.00.",
                    timestampEpochMillis = nov14 - 3_600_000L,
                    category = "TRANSACTIONS",
                ),
            )
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = InMemoryPassbookLocalMetadataStore(),
            ).also { createdViewModels.add(it) }
        runBlocking {
            vm.ingestMessages(
                messages = smsRecords,
                referenceTimeMillis = nov14 + 86_400_000L,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }
}

private fun sampleDebitTransaction(
    id: String,
    merchant: String,
    amountPaise: Long,
): FinancialTransaction =
    FinancialTransaction(
        id = id,
        sourceSmsId = "sms_$id",
        accountId = "hdfc_4821",
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "4821",
        state = FinancialTransactionState.POSTED_EXPENSE,
        merchantRaw = merchant,
        merchantNormalized = merchant.uppercase(),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = 1_794_652_800_000L,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
    )
