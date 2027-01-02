package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1456PassbookA11yUxReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun filterSheet_exposesButtonRolesSelectableGroupsTagsHeadingPoliteLiveRegionAndDoneCta() {
        var dismissed = false
        setFilterSheetContent(onDismiss = { dismissed = true })

        composeRule
            .onNodeWithText("Tags")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("passbook_amount_filter_chip")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        composeRule
            .onNodeWithTag("passbook_filter_sheet_sort_multi_currency_note")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        assertFilterSheetDropdownSemantics()

        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Done", substring = false)
            .performClick()
        composeRule.waitForIdle()

        assertTrue("Expected Done CTA to invoke onDismiss", dismissed)
    }

    private fun setFilterSheetContent(onDismiss: () -> Unit) {
        composeRule.setContent {
            MySmsTheme {
                PassbookActivityFilterSheet(
                    directionFilter = PassbookDirectionFilter.ALL,
                    reconciliationFilter = PassbookReconciliationFilter.ALL,
                    activitySortOrder = PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW,
                    availableCurrencyCodes = listOf("INR", "USD"),
                    selectedCurrencyCode = null,
                    showMultiCurrencySortNote = true,
                    availableTags = listOf("travel", "reimburse"),
                    selectedTag = null,
                    availablePaymentRails = listOf(PaymentRail.UPI),
                    selectedPaymentRail = null,
                    selectedCategoryKey = null,
                    customCategories = emptyList(),
                    minAmountPaise = null,
                    maxAmountPaise = null,
                    hideBalances = false,
                    onSelectDirectionFilter = {},
                    onSelectReconciliationFilter = {},
                    onSelectActivitySortOrder = {},
                    onToggleCurrencyFilter = {},
                    onToggleTagFilter = {},
                    onTogglePaymentRailFilter = {},
                    onToggleCategoryKeyFilter = {},
                    onOpenAmountFilterClick = {},
                    onClearAll = {},
                    onDismiss = onDismiss,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertFilterSheetDropdownSemantics() {
        val hasSelectableGroupAncestor =
            hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        val sortChip = composeRule.onNodeWithTag("passbook_activity_sort_chip")
        sortChip
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()

        sortChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule
            .onNodeWithTag("passbook_sort_option_${PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW.name}")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
            .assert(hasSelectableGroupAncestor)
        composeRule
            .onNodeWithTag("passbook_sort_option_${PassbookActivitySortOrder.NEWEST_FIRST.name}")
            .performClick()
        composeRule.waitForIdle()

        val reconciliationChip = composeRule.onNodeWithTag(PassbookReconciliationTestTags.FILTER_CHIP)
        reconciliationChip
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.filterOptionTag(PassbookReconciliationFilter.ALL))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
            .assert(hasSelectableGroupAncestor)
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.filterOptionTag(PassbookReconciliationFilter.CLEARED))
            .performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun periodHeaderScopeMenu_groupsRadioOptionsAndKeepsCycleStartDayOutsideSelectableGroup() {
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = sampleSummary(),
                            selectedTab = PassbookTab.ACTIVITY,
                            periodScope = PassbookPeriodScope.Month,
                            financialMonthStartDay = 5,
                        ),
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

        val scopeButton = composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON)
        scopeButton
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assertContentDescriptionContains("Month, period scope and cycle", substring = false)
            .performClick()
        composeRule.waitForIdle()

        scopeButton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        val hasSelectableGroupAncestor =
            hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        composeRule
            .onNodeWithTag("passbook_period_scope_${PassbookPeriodScopeKind.MONTH.name}")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
            .assert(hasSelectableGroupAncestor)
        composeRule
            .onNodeWithTag("passbook_period_scope_${PassbookPeriodScopeKind.YEAR.name}")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasSelectableGroupAncestor)

        // Cycle start day action stays outside SelectableGroup with Role.Button
        composeRule
            .onNodeWithTag("passbook_cycle_start_day_chip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(!hasSelectableGroupAncestor)
    }

    @Test
    fun filtersTriggerPill_displaysAndAnnouncesSortOnlyAndCountWithSortStates() {
        var activeCount by mutableStateOf(0)
        var sortOrder by mutableStateOf(PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW)

        composeRule.setContent {
            MySmsTheme {
                PassbookActivityFiltersBar(
                    searchQuery = "",
                    directionFilter = PassbookDirectionFilter.ALL,
                    activitySortOrder = sortOrder,
                    availableCurrencyCodes = listOf("INR"),
                    selectedCurrencyCode = null,
                    availableTags = emptyList(),
                    selectedTag = null,
                    selectedCategoryKey = null,
                    customCategories = emptyList(),
                    minAmountPaise = null,
                    maxAmountPaise = null,
                    hideBalances = false,
                    activeFilterCount = activeCount,
                    onSearchQueryChange = {},
                    onSelectDirectionFilter = {},
                    onSelectActivitySortOrder = {},
                    onToggleCurrencyFilter = {},
                    onToggleTagFilter = {},
                    onToggleCategoryKeyFilter = {},
                    onOpenAmountFilterClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Sort-only state: visible "Filters · Sorted" and label-first TalkBack description
        val pill = composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
        pill
            .assertIsDisplayed()
            .assertTextContains("Filters · Sorted", substring = false)
            .assertContentDescriptionContains("Filters · Sorted, custom sort order active", substring = false)

        // Combined count + non-default sort state: visible "Filters (2)" and label-first TalkBack description
        activeCount = 2
        composeRule.waitForIdle()
        pill
            .assertTextContains("Filters (2)", substring = false)
            .assertContentDescriptionContains("Filters (2), 2 active filters, custom sort active", substring = false)

        // Reset to default sort with 0 filters
        activeCount = 0
        sortOrder = PassbookActivitySortOrder.NEWEST_FIRST
        composeRule.waitForIdle()
        pill
            .assertTextContains("Filters", substring = false)
            .assertContentDescriptionContains("Filters", substring = false)
    }

    @Test
    fun filterSheetAndAmountDialogAndChosenCurrency_surviveRecreation_andResetOnFinanceLock() {
        val restorationTester = StateRestorationTester(composeRule)
        var locked by mutableStateOf(false)

        restorationTester.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = sampleSummary(currencies = listOf("INR", "USD")),
                            selectedTab = PassbookTab.ACTIVITY,
                            isFinanceLocked = locked,
                        ),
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

        // Open filter sheet and amount filter dialog, then select USD currency
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertIsDisplayed()

        composeRule.onNodeWithTag("passbook_amount_filter_chip").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_filter_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_amount_filter_currency_USD").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_filter_currency_USD").assertIsSelected()

        // Simulate configuration change (rotation)
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        // Filter sheet, amount dialog, and chosen currency all survive recreation
        composeRule.onNodeWithTag("passbook_amount_filter_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_amount_filter_currency_USD").assertIsSelected()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertIsDisplayed()

        // Activating finance lock closes both overlays and does not leak them after unlock
        locked = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_filter_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertDoesNotExist()

        locked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_filter_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun periodHeaderAndDetailSummary_reflowAt320dpStandardScaleWithoutOverflowOrEllipsis() {
        verifyPeriodHeaderAndDetailSummaryReflow()
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun periodHeaderAndDetailSummary_reflowAt320dpFont200WithoutOverflowOrEllipsis() {
        verifyPeriodHeaderAndDetailSummaryReflow()
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun analyticsMomDeltaBadge_wrapsAt320dpFont200WithoutOverflowOrEllipsis() {
        val items =
            listOf(
                PassbookCategorySpendBreakdownItem(
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                    amountPaise = 4_850_000L,
                    shareFraction = 0.64f,
                    sharePercent = 64,
                    transactionCount = 12,
                    priorPeriodAmountPaise = 2_400_000L,
                    momDeltaPaise = 2_450_000L,
                    momDeltaPercent = 102,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategorySpendBreakdownCard(
                        items = items,
                        hideBalances = false,
                        onSelectCategory = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val badgeTag =
            PassbookAnalyticsTestTags.categoryGroupMomBadge(PassbookExpenseCategory.FOOD_AND_DINING.defaultGroupId)
        val badgeNode = composeRule.onNodeWithTag(badgeTag, useUnmergedTree = true)
        badgeNode.performScrollTo().assertIsDisplayed()
        val badgeBounds = badgeNode.getUnclippedBoundsInRoot()
        assertTrue("Expected MoM delta badge within 320dp ($badgeBounds)", badgeBounds.right <= 321.dp)
        assertNoTextOverflow(composeRule.onNodeWithText("+₹24,500", substring = true, useUnmergedTree = true))
    }

    private fun verifyPeriodHeaderAndDetailSummaryReflow() {
        val txn = sampleTransaction(id = "txn_reflow_1", currencyCode = "INR")
        var selectedTxnId by mutableStateOf<String?>(null)
        setPeriodHeaderReflowContent(
            txn = txn,
            selectedTxnIdProvider = { selectedTxnId },
            onSelectTransaction = { selectedTxnId = it },
        )

        val periodLabel = composeRule.onNodeWithTag("passbook_period_header_label")
        periodLabel.assertIsDisplayed()
        val periodBounds = periodLabel.getUnclippedBoundsInRoot()
        assertTrue("Expected period label within 320dp ($periodBounds)", periodBounds.right <= 321.dp)
        assertNoTextOverflow(periodLabel)

        val scopeButtonBounds =
            composeRule
                .onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected period scope button within 320dp ($scopeButtonBounds)", scopeButtonBounds.right <= 321.dp)

        selectedTxnId = txn.id
        composeRule.waitForIdle()

        val summaryNode = composeRule.onNodeWithTag("detail_more_details_summary", useUnmergedTree = true)
        summaryNode.performScrollTo().assertIsDisplayed()
        val summaryBounds = summaryNode.getUnclippedBoundsInRoot()
        assertTrue("Expected detail summary within 320dp ($summaryBounds)", summaryBounds.right <= 321.dp)
        assertNoTextOverflow(summaryNode)
    }

    private fun setPeriodHeaderReflowContent(
        txn: FinancialTransaction,
        selectedTxnIdProvider: () -> String?,
        onSelectTransaction: (String?) -> Unit,
    ) {
        val customScope =
            PassbookPeriodScope.CustomRange(
                startDate = LocalDate.of(2026, 10, 1),
                endDate = LocalDate.of(2026, 11, 30),
            )
        val annotation =
            TransactionAnnotation(
                transactionId = txn.id,
                note = "Team offsite",
                tags = listOf("travel", "reimburse", "q4-audit"),
                excludedFromSpend = true,
                personalSharePaise = 12_500L,
            )
        val summaryWithTxn =
            MonthlyPassbookSummary(
                monthLabel = "Nov 2026",
                netSpendPaise = txn.amountPaise,
                settledExpenseCount = 1,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = listOf(txn),
                allTransactions = listOf(txn),
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summaryWithTxn,
                            selectedTab = PassbookTab.ACTIVITY,
                            periodScope = customScope,
                            selectedTransactionId = selectedTxnIdProvider(),
                            transactionAnnotations = mapOf(txn.id to annotation),
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = onSelectTransaction,
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertNoTextOverflow(node: SemanticsNodeInteraction) {
        val results = mutableListOf<TextLayoutResult>()
        val semanticsNode = node.fetchSemanticsNode()
        val action = semanticsNode.config[SemanticsActions.GetTextLayoutResult].action
        val invoked = action?.invoke(results) ?: false
        assertTrue("Expected GetTextLayoutResult to succeed for node", invoked && results.isNotEmpty())
        val layout = results.first()
        assertFalse(
            "Expected text '${layout.layoutInput.text}' not to overflow vertically (size=${layout.size})",
            layout.didOverflowHeight,
        )
        assertTrue(
            "Expected text '${layout.layoutInput.text}' width (${layout.size.width}) <= maxWidth (${layout.layoutInput.constraints.maxWidth})",
            layout.size.width <= layout.layoutInput.constraints.maxWidth,
        )
        assertTrue(
            "Expected adaptive reflow to relax maxLines (was ${layout.layoutInput.maxLines})",
            layout.layoutInput.maxLines == Int.MAX_VALUE,
        )
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line not to be ellipsized", layout.isLineEllipsized(line))
        }
    }

    private fun sampleSummary(currencies: List<String> = listOf("INR")): MonthlyPassbookSummary {
        val txns =
            currencies.mapIndexed { index, currency ->
                sampleTransaction(id = "txn_$index", currencyCode = currency)
            }
        return MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 45_000L,
            settledExpenseCount = txns.size,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = txns,
            allTransactions = txns,
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )
    }

    private fun sampleTransaction(
        id: String,
        currencyCode: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = "acct_hdfc",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            direction = TransactionDirection.DEBIT,
            amountPaise = 45_000L,
            currencyCode = currencyCode,
            merchantRaw = "SWIGGY",
            merchantDisplayName = "Swiggy",
            merchantNormalized = "swiggy",
            paymentRail = PaymentRail.UPI,
            state = FinancialTransactionState.POSTED_EXPENSE,
            occurredAtEpochMillis = 1_794_480_000_000L,
        )
}
