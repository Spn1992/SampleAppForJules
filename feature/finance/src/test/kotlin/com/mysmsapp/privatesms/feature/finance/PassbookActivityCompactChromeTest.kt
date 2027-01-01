package com.mysmsapp.privatesms.feature.finance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class PassbookActivityCompactChromeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun activityTab_on360x800Viewport_showsFirstTransactionAboveTheFold_withCompactChrome() {
        val summary = sampleSummary()

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summary,
                            selectedTab = PassbookTab.ACTIVITY,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onRequestExportCsv = {},
                    onOpenCsvImportSheet = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Compact single-row period bar
        val periodCardBounds = composeRule.onNodeWithTag("passbook_period_header_card").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected compact single-row period bar height <= 72.dp, was ${periodCardBounds.bottom - periodCardBounds.top}",
            (periodCardBounds.bottom - periodCardBounds.top) <= 72.dp,
        )

        // Inline header keeps Add Cash + More overflow; secondary actions are inside overflow menu
        composeRule.onNodeWithTag(PassbookManualCashTestTags.ADD_CASH_BUTTON).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("passbook_export_csv_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_import_csv_btn").assertDoesNotExist()

        // Compact filter bar shows only search + Filters pill when no filters are active
        composeRule.onNodeWithTag("passbook_search_input").assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains("Filters", substring = false)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule.onNodeWithTag("passbook_direction_ALL").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()

        // First settled transaction row is visible above the 800dp fold without scrolling
        val firstRowNode = composeRule.onNodeWithText("Swiggy", substring = true)
        firstRowNode.assertIsDisplayed()
        val firstRowBounds = firstRowNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected first transaction row bottom (${firstRowBounds.bottom}) to be above 800.dp fold",
            firstRowBounds.bottom <= 800.dp,
        )
    }

    @Test
    @Suppress("LongMethod")
    fun filterSheet_updatesBadgeAndTalkBackCount_rendersSummaryBelowSearch_andSupportsClearAllAndApply() {
        val summary = sampleSummary()

        composeRule.setContent {
            var direction by remember { mutableStateOf(PassbookDirectionFilter.ALL) }
            var category by remember { mutableStateOf<PassbookExpenseCategory?>(null) }
            var sortOrder by remember { mutableStateOf(PassbookActivitySortOrder.NEWEST_FIRST) }
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summary,
                            selectedTab = PassbookTab.ACTIVITY,
                            directionFilter = direction,
                            selectedCategory = category,
                            activitySortOrder = sortOrder,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSelectDirectionFilter = { direction = it },
                    onToggleCategoryFilter = { category = if (category == it) null else it },
                    onSelectActivitySortOrder = { sortOrder = it },
                    onClearAllFilters = {
                        direction = PassbookDirectionFilter.ALL
                        category = null
                        sortOrder = PassbookActivitySortOrder.NEWEST_FIRST
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Open filter sheet, apply direction + category, and close via Apply
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_direction_DEBIT").performClick()
        composeRule.onNodeWithTag("passbook_category_FOOD_AND_DINING").performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertDoesNotExist()

        // Filters pill displays count (2) and announces active filter count for TalkBack
        val filtersPill = composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
        filtersPill
            .assertIsDisplayed()
            .assertTextContains("Filters (2)", substring = true)
            .assertContentDescriptionContains("2", substring = true)

        // Active filter summary strip renders BELOW the search/filters row
        val filtersBarBounds = composeRule.onNodeWithTag("passbook_search_input").getUnclippedBoundsInRoot()
        val activeFiltersBounds =
            composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected active filters strip (${activeFiltersBounds.top}) below search row (${filtersBarBounds.bottom})",
            activeFiltersBounds.top >= filtersBarBounds.bottom - 4.dp,
        )

        // Clear all inside filter sheet resets filters and removes summary strip
        filtersPill.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_CLEAR_ALL_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()
        val pillText =
            composeRule
                .onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString("") { it.text }
                .orEmpty()
        assertTrue("Expected Filters pill without count badge, got '$pillText'", pillText == "Filters")
    }

    private fun sampleSummary(): MonthlyPassbookSummary {
        val txn =
            FinancialTransaction(
                id = "txn_swiggy_1",
                sourceSmsId = "sms_1",
                accountId = "acct_hdfc",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4821",
                direction = TransactionDirection.DEBIT,
                amountPaise = 45_000L,
                merchantRaw = "SWIGGY",
                merchantDisplayName = "Swiggy",
                merchantNormalized = "swiggy",
                paymentRail = PaymentRail.UPI,
                state = FinancialTransactionState.POSTED_EXPENSE,
                occurredAtEpochMillis = 1_794_480_000_000L,
            )
        return MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 45_000L,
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
    }
}
