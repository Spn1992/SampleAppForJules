@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.MaskedAmountDisplay
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsChipFlowRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveTonalSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.theme.topOnly
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

internal enum class PassbookListContentType {
    HEADER,
    REFRESH_INDICATOR,
    LOAD_ERROR_BANNER,
    FINANCE_LOCK_BANNER,
    INTRUSION_ALERT_BANNER,
    AUTH_FEEDBACK_BANNER,
    CSV_EXPORTING_BANNER,
    CSV_EXPORT_FEEDBACK_BANNER,
    TAB_BAR,
    PERIOD_HEADER,
    ACCOUNT_FILTER_INDICATOR,
    TRACKERS_SCOPE_CAPTION,
    NET_SPEND_HERO,
    LIQUID_POSITION_SUMMARY,
    ACCOUNT_AND_CARD_GRID,
    CATEGORY_SPEND_BREAKDOWN,
    TOP_MERCHANTS_CARD,
    TAG_SPEND_BREAKDOWN,
    PAYMENT_RAIL_SPEND_BREAKDOWN,
    SPEND_TRENDS_CARD,
    CASHFLOW_TREND_CARD,
    IOU_LEDGER_CARD,
    NET_WORTH_SUMMARY_CARD,
    NET_WORTH_TREND_CARD,
    SETTLED_ACTIVITY_HEADER,
    DUPLICATE_REVIEW_BANNER,
    SETTLED_ACTIVITY_SAVED_PRESETS,
    SETTLED_ACTIVITY_ACTIVE_FILTERS,
    SETTLED_ACTIVITY_FILTERS,
    SETTLED_ACTIVITY_CALENDAR_GRID,
    SETTLED_ACTIVITY_CALENDAR_SELECTED_DAY_STRIP,
    SETTLED_ACTIVITY_EMPTY,
    SETTLED_ACTIVITY_ROW,
    MONTHLY_BUDGET_SUMMARY,
    BUDGET_ALERT_BANNER,
    CATEGORY_BUDGETS_CARD,
    MERCHANT_BUDGETS_CARD,
    UPCOMING_AUTOPAY_BANNER,
    DUE_RECURRING_PROMPT_CARD,
    SAVINGS_GOALS_CARD,
    RECURRING_BILLS_CARD,
}

object PassbookActivityFilterTestTags {
    const val FILTERS_BUTTON = "passbook_filters_button"
    const val FILTER_SHEET = "passbook_activity_filter_sheet"
    const val FILTER_SHEET_CLEAR_ALL_BUTTON = "passbook_filter_sheet_clear_all_btn"
    const val FILTER_SHEET_APPLY_BUTTON = "passbook_filter_sheet_apply_btn"
    const val FILTER_SHEET_CATEGORY_TOGGLE = "passbook_filter_sheet_category_toggle"
    const val ACTIVE_SORT_CHIP = "active_filter_chip_sort"
    const val HEADER_MORE_BUTTON = "passbook_activity_more_btn"
    const val HEADER_MORE_MENU = "passbook_activity_more_menu"
}

private const val PASSBOOK_FILTER_CATEGORY_COLLAPSED_LIMIT = 6

private val EmptySelectedTransactionIdsState: State<Set<String>> =
    object : State<Set<String>> {
        override val value: Set<String> = emptySet()
    }

internal val LocalSettledActivityRowCompositionObserver =
    staticCompositionLocalOf<((String) -> Unit)?> { null }

@Suppress("LongParameterList")
private fun LazyListScope.savedFilterPresetStripItem(
    savedFilterPresets: List<PassbookSavedFilterPreset>,
    activeSavedFilterPresetId: String?,
    hasSaveableFilters: Boolean,
    savedFilterPresetFeedback: PassbookSavedFilterPresetFeedback?,
    onApplySavedFilterPreset: ((PassbookSavedFilterPreset) -> Unit)?,
    onRequestRenameSavedFilterPreset: ((PassbookSavedFilterPreset) -> Unit)?,
    onOverwriteSavedFilterPreset: ((PassbookSavedFilterPreset) -> Unit)?,
    onRequestDeleteSavedFilterPreset: ((PassbookSavedFilterPreset) -> Unit)?,
    onDismissSavedFilterPresetFeedback: (() -> Unit)? = null,
) {
    if (onApplySavedFilterPreset == null) return
    if (savedFilterPresets.isEmpty() && savedFilterPresetFeedback == null) return
    item(
        key = "settled_activity_saved_presets",
        contentType = PassbookListContentType.SETTLED_ACTIVITY_SAVED_PRESETS,
    ) {
        PassbookSavedFilterPresetStrip(
            presets = savedFilterPresets,
            activePresetId = activeSavedFilterPresetId,
            hasSaveableFilters = hasSaveableFilters,
            feedback = savedFilterPresetFeedback,
            onApplyPreset = onApplySavedFilterPreset,
            onRequestRenamePreset = { onRequestRenameSavedFilterPreset?.invoke(it) },
            onOverwritePreset = { onOverwriteSavedFilterPreset?.invoke(it) },
            onRequestDeletePreset = { onRequestDeleteSavedFilterPreset?.invoke(it) },
            onDismissFeedback = onDismissSavedFilterPresetFeedback,
        )
    }
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
internal fun LazyListScope.settledActivityItems(
    combined: List<FinancialTransaction>,
    selectedAccount: FinancialAccountRef?,
    selectedAccountDisplayName: String? = selectedAccount?.displayName,
    hideBalances: Boolean,
    topPadding: Dp,
    searchQuery: String = "",
    directionFilter: PassbookDirectionFilter = PassbookDirectionFilter.ALL,
    reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
    activitySortOrder: PassbookActivitySortOrder = PassbookActivitySortOrder.NEWEST_FIRST,
    availableCurrencyCodes: List<String> = emptyList(),
    selectedCurrencyCode: String? = null,
    showMultiCurrencySortNote: Boolean =
        shouldShowPassbookMultiCurrencySortNote(
            activitySortOrder = activitySortOrder,
            selectedCurrencyCode = selectedCurrencyCode,
            visibleTransactions = combined,
        ),
    availableTags: List<String> = emptyList(),
    selectedTag: String? = null,
    availablePaymentRails: List<PaymentRail> = emptyList(),
    selectedPaymentRail: PaymentRail? = null,
    selectedCategory: PassbookExpenseCategory? = null,
    selectedCategoryKey: PassbookCategoryKey? = selectedCategory?.let(PassbookCategoryKey::of),
    selectedMerchantKey: String? = null,
    selectedMerchantLabel: String? = null,
    selectedTrendYearMonth: YearMonth? = null,
    selectedRecurringMerchantKey: String? = null,
    selectedRecurringMerchantLabel: String? = null,
    periodScope: PassbookPeriodScope = PassbookPeriodScope.Month,
    customCategories: List<PassbookCustomCategory> = emptyList(),
    categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    categoryKeyOverrides: Map<String, PassbookCategoryKey> =
        categoryOverrides.mapValues { (_, cat) -> PassbookCategoryKey.of(cat) },
    manualCashCategories: Map<String, PassbookExpenseCategory> = emptyMap(),
    merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    compiledMerchantRuleIndex: CompiledMerchantRuleIndex? = null,
    transactionAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    refundDisplayInfoByTxnId: Map<String, TransactionRefundDisplayInfo> = emptyMap(),
    minAmountPaise: Long? = null,
    maxAmountPaise: Long? = null,
    hasActiveFilters: Boolean = selectedAccount != null,
    hasNonCalendarFilters: Boolean = hasActiveFilters,
    activeFilterCount: Int? = null,
    onSearchQueryChange: (String) -> Unit = {},
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit = {},
    onSelectReconciliationFilter: (PassbookReconciliationFilter) -> Unit = {},
    onSelectActivitySortOrder: (PassbookActivitySortOrder) -> Unit = {},
    onToggleCurrencyFilter: (String) -> Unit = {},
    onClearCurrencyFilter: () -> Unit = {},
    onToggleTagFilter: (String) -> Unit = {},
    onClearTagFilter: () -> Unit = {},
    onTogglePaymentRailFilter: (PaymentRail) -> Unit = {},
    onClearPaymentRailFilter: () -> Unit = {},
    onToggleCategoryFilter: (PassbookExpenseCategory) -> Unit = {},
    onToggleCategoryKeyFilter: ((PassbookCategoryKey) -> Unit)? = null,
    onClearMerchantFilter: () -> Unit = {},
    onClearTrendMonthFilter: () -> Unit = {},
    onClearRecurringBillFilter: () -> Unit = {},
    onClearAmountFilter: () -> Unit = {},
    onClearDateRangeFilter: () -> Unit = {},
    onOpenAmountFilterClick: (() -> Unit)? = null,
    onClearAccountFilter: () -> Unit,
    onClearAllFilters: () -> Unit = onClearAccountFilter,
    onAddManualCashClick: (() -> Unit)? = null,
    onOpenMerchantRules: (() -> Unit)? = null,
    onImportCsvClick: (() -> Unit)? = null,
    onExportCsvClick: (() -> Unit)? = null,
    isSelectionMode: Boolean = false,
    selectedTransactionIdsState: State<Set<String>> = EmptySelectedTransactionIdsState,
    onToggleSelectionMode: (() -> Unit)? = null,
    onToggleTransactionSelection: ((String) -> Unit)? = null,
    activityViewMode: PassbookActivityViewMode = PassbookActivityViewMode.LIST,
    calendarMonth: PassbookActivityCalendarMonth? = null,
    onSelectActivityViewMode: ((PassbookActivityViewMode) -> Unit)? = null,
    onSelectCalendarDate: ((LocalDate) -> Unit)? = null,
    onClearCalendarDate: (() -> Unit)? = null,
    onNavigateCalendarMonth: ((Int) -> Unit)? = null,
    onReturnToMonthScope: (() -> Unit)? = null,
    onCalendarBillClick: ((PassbookCalendarBillItem) -> Unit)? = null,
    duplicateCandidateCount: Int = 0,
    mergedDuplicateCount: Int = 0,
    onReviewDuplicatesClick: (() -> Unit)? = null,
    onDismissDuplicateBannerClick: (() -> Unit)? = null,
    onToggleTransactionCleared: ((String) -> Unit)? = null,
    savedFilterPresets: List<PassbookSavedFilterPreset> = emptyList(),
    activeSavedFilterPresetId: String? = null,
    hasSaveableFilters: Boolean = false,
    savedFilterPresetFeedback: PassbookSavedFilterPresetFeedback? = null,
    onSaveFilterClick: (() -> Unit)? = null,
    onApplySavedFilterPreset: ((PassbookSavedFilterPreset) -> Unit)? = null,
    onRequestRenameSavedFilterPreset: ((PassbookSavedFilterPreset) -> Unit)? = null,
    onOverwriteSavedFilterPreset: ((PassbookSavedFilterPreset) -> Unit)? = null,
    onRequestDeleteSavedFilterPreset: ((PassbookSavedFilterPreset) -> Unit)? = null,
    onDismissSavedFilterPresetFeedback: (() -> Unit)? = null,
    onRowClick: (FinancialTransaction) -> Unit,
) {
    val toggleCategoryKey: (PassbookCategoryKey) -> Unit = { key ->
        if (onToggleCategoryKeyFilter != null) {
            onToggleCategoryKeyFilter(key)
        } else {
            key.builtInOrNull?.let(onToggleCategoryFilter)
        }
    }

    item(
        key = "settled_activity_header",
        contentType = PassbookListContentType.SETTLED_ACTIVITY_HEADER,
    ) {
        SettledActivityHeaderRow(
            topPadding = topPadding,
            isSelectionMode = isSelectionMode,
            hasSelectableItems = combined.isNotEmpty(),
            activityViewMode = activityViewMode,
            onSelectActivityViewMode = onSelectActivityViewMode,
            onToggleSelectionMode = onToggleSelectionMode,
            onAddManualCashClick = onAddManualCashClick,
            onOpenMerchantRules = onOpenMerchantRules,
            onImportCsvClick = onImportCsvClick,
            onExportCsvClick = onExportCsvClick,
        )
    }

    if (duplicateCandidateCount > 0 && onReviewDuplicatesClick != null && onDismissDuplicateBannerClick != null) {
        item(
            key = "settled_activity_duplicate_review_banner",
            contentType = PassbookListContentType.DUPLICATE_REVIEW_BANNER,
        ) {
            PassbookDuplicateReviewBanner(
                candidateCount = duplicateCandidateCount,
                onReviewClick = onReviewDuplicatesClick,
                onDismissClick = onDismissDuplicateBannerClick,
            )
        }
    } else if (mergedDuplicateCount > 0 && onReviewDuplicatesClick != null) {
        item(
            key = "settled_activity_merged_duplicates_banner",
            contentType = PassbookListContentType.DUPLICATE_REVIEW_BANNER,
        ) {
            PassbookMergedDuplicatesChipBanner(
                mergedCount = mergedDuplicateCount,
                onOpenMergedDuplicates = onReviewDuplicatesClick,
            )
        }
    }

    savedFilterPresetStripItem(
        savedFilterPresets = savedFilterPresets,
        activeSavedFilterPresetId = activeSavedFilterPresetId,
        hasSaveableFilters = hasSaveableFilters,
        savedFilterPresetFeedback = savedFilterPresetFeedback,
        onApplySavedFilterPreset = onApplySavedFilterPreset,
        onRequestRenameSavedFilterPreset = onRequestRenameSavedFilterPreset,
        onOverwriteSavedFilterPreset = onOverwriteSavedFilterPreset,
        onRequestDeleteSavedFilterPreset = onRequestDeleteSavedFilterPreset,
        onDismissSavedFilterPresetFeedback = onDismissSavedFilterPresetFeedback,
    )

    val resolvedActiveFilterCount =
        activeFilterCount
            ?: computeFallbackActiveFilterCount(
                searchQuery = searchQuery,
                directionFilter = directionFilter,
                reconciliationFilter = reconciliationFilter,
                selectedCurrencyCode = selectedCurrencyCode,
                selectedTag = selectedTag,
                selectedPaymentRail = selectedPaymentRail,
                selectedCategoryKey = selectedCategoryKey,
                minAmountPaise = minAmountPaise,
                maxAmountPaise = maxAmountPaise,
                hasAdditionalFilters =
                    selectedAccount != null ||
                        selectedMerchantKey != null ||
                        selectedTrendYearMonth != null ||
                        selectedRecurringMerchantKey != null ||
                        periodScope is PassbookPeriodScope.CustomRange ||
                        calendarMonth?.selectedDate != null,
            )
    val hasNonDefaultSort = activitySortOrder != PassbookActivitySortOrder.NEWEST_FIRST
    val clearAllWithSortReset: () -> Unit = {
        onClearAllFilters()
        if (hasNonDefaultSort) {
            onSelectActivitySortOrder(PassbookActivitySortOrder.NEWEST_FIRST)
        }
    }

    item(
        key = "settled_activity_filters",
        contentType = PassbookListContentType.SETTLED_ACTIVITY_FILTERS,
    ) {
        PassbookActivityFiltersBar(
            searchQuery = searchQuery,
            directionFilter = directionFilter,
            reconciliationFilter = reconciliationFilter,
            activitySortOrder = activitySortOrder,
            showMultiCurrencySortNote = showMultiCurrencySortNote,
            availableCurrencyCodes = availableCurrencyCodes,
            selectedCurrencyCode = selectedCurrencyCode,
            availableTags = availableTags,
            selectedTag = selectedTag,
            availablePaymentRails = availablePaymentRails,
            selectedPaymentRail = selectedPaymentRail,
            selectedCategoryKey = selectedCategoryKey,
            customCategories = customCategories,
            minAmountPaise = minAmountPaise,
            maxAmountPaise = maxAmountPaise,
            hideBalances = hideBalances,
            activeFilterCount = resolvedActiveFilterCount,
            onSearchQueryChange = onSearchQueryChange,
            onSelectDirectionFilter = onSelectDirectionFilter,
            onSelectReconciliationFilter = onSelectReconciliationFilter,
            onSelectActivitySortOrder = onSelectActivitySortOrder,
            onToggleCurrencyFilter = onToggleCurrencyFilter,
            onToggleTagFilter = onToggleTagFilter,
            onTogglePaymentRailFilter = onTogglePaymentRailFilter,
            onToggleCategoryKeyFilter = toggleCategoryKey,
            onOpenAmountFilterClick = onOpenAmountFilterClick,
            onClearAllFilters = clearAllWithSortReset,
        )
    }

    if (hasActiveFilters || hasNonDefaultSort) {
        item(
            key = "settled_activity_active_filters",
            contentType = PassbookListContentType.SETTLED_ACTIVITY_ACTIVE_FILTERS,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (hasActiveFilters) {
                    ActiveFiltersSummaryRow(
                        selectedAccountLabel = selectedAccountDisplayName,
                        selectedCategoryKey = selectedCategoryKey,
                        customCategories = customCategories,
                        selectedMerchantKey = selectedMerchantKey,
                        selectedMerchantLabel = selectedMerchantLabel,
                        selectedTrendYearMonth = selectedTrendYearMonth,
                        selectedRecurringMerchantKey = selectedRecurringMerchantKey,
                        selectedRecurringMerchantLabel = selectedRecurringMerchantLabel,
                        searchQuery = searchQuery,
                        directionFilter = directionFilter,
                        reconciliationFilter = reconciliationFilter,
                        selectedCurrencyCode = selectedCurrencyCode,
                        availableCurrencyCodes = availableCurrencyCodes,
                        selectedTag = selectedTag,
                        selectedPaymentRail = selectedPaymentRail,
                        minAmountPaise = minAmountPaise,
                        maxAmountPaise = maxAmountPaise,
                        periodScope = periodScope,
                        selectedCalendarDate = calendarMonth?.selectedDate,
                        hideBalances = hideBalances,
                        onClearAccountFilter = onClearAccountFilter,
                        onClearCategoryFilter = { selectedCategoryKey?.let(toggleCategoryKey) },
                        onClearMerchantFilter = onClearMerchantFilter,
                        onClearTrendMonthFilter = onClearTrendMonthFilter,
                        onClearRecurringBillFilter = onClearRecurringBillFilter,
                        onClearSearchQuery = { onSearchQueryChange("") },
                        onClearDirectionFilter = { onSelectDirectionFilter(PassbookDirectionFilter.ALL) },
                        onClearReconciliationFilter = { onSelectReconciliationFilter(PassbookReconciliationFilter.ALL) },
                        onClearCurrencyFilter = onClearCurrencyFilter,
                        onClearTagFilter = onClearTagFilter,
                        onClearPaymentRailFilter = onClearPaymentRailFilter,
                        onClearAmountFilter = onClearAmountFilter,
                        onClearDateRangeFilter = onClearDateRangeFilter,
                        onClearCalendarDateFilter = { onClearCalendarDate?.invoke() },
                        onSaveFilterClick = onSaveFilterClick?.takeIf { hasSaveableFilters },
                        onClearAllFilters = clearAllWithSortReset,
                    )
                }
                if (hasNonDefaultSort) {
                    ActiveSortSummaryRow(
                        activitySortOrder = activitySortOrder,
                        showClearAllButton = !hasActiveFilters,
                        onClearSort = { onSelectActivitySortOrder(PassbookActivitySortOrder.NEWEST_FIRST) },
                        onClearAll = clearAllWithSortReset,
                    )
                }
            }
        }
    }

    if (activityViewMode == PassbookActivityViewMode.CALENDAR && calendarMonth != null) {
        item(
            key = "settled_activity_calendar_grid",
            contentType = PassbookListContentType.SETTLED_ACTIVITY_CALENDAR_GRID,
        ) {
            PassbookActivityCalendarCard(
                calendarMonth = calendarMonth,
                hideBalances = hideBalances,
                onSelectDate = { date -> onSelectCalendarDate?.invoke(date) },
                onNavigateMonth = { delta -> onNavigateCalendarMonth?.invoke(delta) },
                onReturnToMonthScope = { onReturnToMonthScope?.invoke() },
                modifier =
                    Modifier
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 10.dp),
            )
        }
        val selectedDate = calendarMonth.selectedDate
        if (selectedDate != null) {
            item(
                key = "settled_activity_calendar_selected_day_strip",
                contentType = PassbookListContentType.SETTLED_ACTIVITY_CALENDAR_SELECTED_DAY_STRIP,
            ) {
                PassbookCalendarSelectedDayBillsStrip(
                    selectedDate = selectedDate,
                    bills = calendarMonth.selectedDateBills,
                    hideBalances = hideBalances,
                    onClearDate = { onClearCalendarDate?.invoke() },
                    onBillClick = { bill -> onCalendarBillClick?.invoke(bill) },
                    modifier =
                        Modifier
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 10.dp),
                )
            }
        }
    }

    if (combined.isEmpty()) {
        item(
            key = "settled_activity_empty",
            contentType = PassbookListContentType.SETTLED_ACTIVITY_EMPTY,
        ) {
            SettledActivityEmptyCard(
                selectedAccountLabel = selectedAccountDisplayName,
                hasActiveFilters = hasActiveFilters,
                hasNonCalendarFilters = hasNonCalendarFilters,
                selectedCalendarDate = calendarMonth?.selectedDate,
                onClearCalendarDate = onClearCalendarDate,
                onClearAllFilters = onClearAllFilters,
            )
        }
    } else {
        val totalCount = combined.size
        val customCategoriesById =
            if (customCategories.isEmpty()) emptyMap() else customCategories.associateBy { it.id }
        val resolvedRuleIndex =
            compiledMerchantRuleIndex
                ?: CompiledMerchantRuleIndex.compile(
                    exactRules = merchantCategoryRules,
                    patternRules = merchantPatternRules,
                )
        itemsIndexed(
            items = combined,
            key = { _, txn -> txn.id },
            contentType = { _, _ -> PassbookListContentType.SETTLED_ACTIVITY_ROW },
        ) { index, txn ->
            SettledActivityRowSelectionSlot(
                txn = txn,
                index = index,
                totalCount = totalCount,
                hideBalances = hideBalances,
                customCategoriesById = customCategoriesById,
                categoryOverrides = categoryOverrides,
                categoryKeyOverrides = categoryKeyOverrides,
                manualCashCategories = manualCashCategories,
                compiledMerchantRuleIndex = resolvedRuleIndex,
                annotation = transactionAnnotations[txn.id],
                refundDisplayInfo = refundDisplayInfoByTxnId[txn.id],
                selectedCategoryKey = selectedCategoryKey,
                isSelectionMode = isSelectionMode,
                selectedTransactionIdsState = selectedTransactionIdsState,
                onToggleTransactionSelection = onToggleTransactionSelection,
                onToggleTransactionCleared = onToggleTransactionCleared,
                onRowClick = onRowClick,
            )
        }
    }
}

@Suppress("LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun SettledActivityRowSelectionSlot(
    txn: FinancialTransaction,
    index: Int,
    totalCount: Int,
    hideBalances: Boolean,
    customCategoriesById: Map<String, PassbookCustomCategory>,
    categoryOverrides: Map<String, PassbookExpenseCategory>,
    categoryKeyOverrides: Map<String, PassbookCategoryKey>,
    manualCashCategories: Map<String, PassbookExpenseCategory> = emptyMap(),
    compiledMerchantRuleIndex: CompiledMerchantRuleIndex,
    annotation: TransactionAnnotation?,
    refundDisplayInfo: TransactionRefundDisplayInfo?,
    selectedCategoryKey: PassbookCategoryKey?,
    isSelectionMode: Boolean,
    selectedTransactionIdsState: State<Set<String>>,
    onToggleTransactionSelection: ((String) -> Unit)?,
    onToggleTransactionCleared: ((String) -> Unit)? = null,
    onRowClick: (FinancialTransaction) -> Unit,
) {
    val isSelected by remember(txn.id, selectedTransactionIdsState) {
        derivedStateOf { txn.id in selectedTransactionIdsState.value }
    }
    val overlay =
        remember(txn, annotation, compiledMerchantRuleIndex) {
            resolveEffectiveTransactionOverlay(
                transaction = txn,
                annotation = annotation,
                compiledRuleIndex = compiledMerchantRuleIndex,
            )
        }
    val displayTxn =
        remember(txn, overlay.displayMerchantName, overlay.isRenamedByRule) {
            if (overlay.isRenamedByRule) {
                txn.copy(merchantDisplayName = overlay.displayMerchantName)
            } else {
                txn
            }
        }
    val effectiveAnnotation =
        remember(txn.id, annotation, overlay) {
            overlay.toEffectiveAnnotation(txn.id, annotation)
        }
    val explicitKey =
        remember(
            txn,
            categoryKeyOverrides,
            categoryOverrides,
            manualCashCategories,
            compiledMerchantRuleIndex,
            overlay.ruleCategoryKey,
        ) {
            categoryKeyOverrides[txn.id]
                ?: categoryOverrides[txn.id]?.let(PassbookCategoryKey::of)
                ?: manualCashCategories[txn.id]?.let(PassbookCategoryKey::of)
                ?: overlay.ruleCategoryKey
        }
    val resolvedExplicitCategory =
        remember(explicitKey, customCategoriesById) {
            explicitKey?.let { key -> resolvePassbookCategory(key, customCategoriesById) }
        }
    val customLabel =
        remember(explicitKey, resolvedExplicitCategory) {
            if (explicitKey != null && explicitKey.builtInOrNull == null) {
                resolvedExplicitCategory?.label
            } else {
                null
            }
        }
    val builtInOverride =
        remember(explicitKey) {
            explicitKey?.builtInOrNull
        }
    val splitAllocations =
        remember(
            txn,
            annotation,
            overlay.effectiveExcludedFromSpend,
            overlay.isExcludedByRule,
            explicitKey,
            compiledMerchantRuleIndex,
            customCategoriesById,
            refundDisplayInfo,
        ) {
            if (annotation?.categorySplits.orEmpty().isNotEmpty() && !overlay.effectiveExcludedFromSpend) {
                val fallbackKey =
                    explicitKey ?: PassbookExpenseCategorizer.categorizeKey(
                        txn = txn,
                        compiledRuleIndex = compiledMerchantRuleIndex,
                        validCustomCategoryIds = customCategoriesById.keys,
                    )
                resolveCategoryAllocationsPaise(
                    transaction = txn,
                    annotation = annotation,
                    fallbackCategory = resolvePassbookCategory(fallbackKey, customCategoriesById),
                    customCategoriesById = customCategoriesById,
                    linkedRefundPaise = refundDisplayInfo?.cappedRefundedPaise ?: 0L,
                    ruleExcludedFromSpend = overlay.isExcludedByRule,
                )
            } else {
                emptyList()
            }
        }
    val onClick =
        remember(txn, isSelectionMode, onToggleTransactionSelection, onRowClick) {
            {
                if (isSelectionMode && onToggleTransactionSelection != null) {
                    onToggleTransactionSelection(txn.id)
                } else {
                    onRowClick(txn)
                }
            }
        }
    val onLongClick: (() -> Unit)? =
        remember(txn.id, onToggleTransactionSelection) {
            onToggleTransactionSelection?.let { toggle -> { toggle(txn.id) } }
        }
    SettledActivityRowSurface(
        txn = displayTxn,
        index = index,
        totalCount = totalCount,
        hideBalances = hideBalances,
        categoryOverride = builtInOverride,
        customCategoryLabel = customLabel,
        categoryIconKey = resolvedExplicitCategory?.iconKey,
        categoryColorToken = resolvedExplicitCategory?.colorToken,
        annotation = effectiveAnnotation,
        refundDisplayInfo = refundDisplayInfo,
        splitAllocations = splitAllocations,
        selectedCategoryKey = selectedCategoryKey,
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        onToggleCleared = onToggleTransactionCleared?.let { toggle -> { toggle(txn.id) } },
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

@Suppress("LongParameterList")
private fun computeFallbackActiveFilterCount(
    searchQuery: String,
    directionFilter: PassbookDirectionFilter,
    reconciliationFilter: PassbookReconciliationFilter,
    selectedCurrencyCode: String?,
    selectedTag: String?,
    selectedPaymentRail: PaymentRail? = null,
    selectedCategoryKey: PassbookCategoryKey?,
    minAmountPaise: Long?,
    maxAmountPaise: Long?,
    hasAdditionalFilters: Boolean = false,
): Int =
    (if (searchQuery.isNotBlank()) 1 else 0) +
        (if (directionFilter != PassbookDirectionFilter.ALL) 1 else 0) +
        (if (reconciliationFilter != PassbookReconciliationFilter.ALL) 1 else 0) +
        (if (selectedCurrencyCode != null) 1 else 0) +
        (if (selectedTag != null) 1 else 0) +
        (if (selectedPaymentRail != null) 1 else 0) +
        (if (selectedCategoryKey != null) 1 else 0) +
        (if (minAmountPaise != null || maxAmountPaise != null) 1 else 0) +
        (if (hasAdditionalFilters) 1 else 0)

@Composable
private fun ActiveSortSummaryRow(
    activitySortOrder: PassbookActivitySortOrder,
    showClearAllButton: Boolean,
    onClearSort: () -> Unit,
    onClearAll: () -> Unit,
) {
    val sortLabel = stringResource(R.string.passbook_sort_chip_label, stringResource(activitySortOrder.labelResId))
    val removeSortCd = stringResource(R.string.passbook_active_filter_remove_cd, sortLabel)
    val rowModifier =
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .let { base ->
                if (showClearAllButton) base.testTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW) else base
            }
    FlowRow(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PrivateSmsInteractiveTonalSurface(
            shape = CircleShape,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClearSort)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = removeSortCd
                    }.testTag(PassbookActivityFilterTestTags.ACTIVE_SORT_CHIP),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = sortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        if (showClearAllButton) {
            TextButton(
                onClick = onClearAll,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.passbook_clear_filters),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun PassbookActivityFiltersBar(
    searchQuery: String,
    directionFilter: PassbookDirectionFilter,
    reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
    activitySortOrder: PassbookActivitySortOrder,
    availableCurrencyCodes: List<String>,
    selectedCurrencyCode: String?,
    showMultiCurrencySortNote: Boolean =
        activitySortOrder.isAmountSort && availableCurrencyCodes.size > 1 && selectedCurrencyCode == null,
    availableTags: List<String>,
    selectedTag: String?,
    availablePaymentRails: List<PaymentRail> = emptyList(),
    selectedPaymentRail: PaymentRail? = null,
    selectedCategoryKey: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
    minAmountPaise: Long?,
    maxAmountPaise: Long?,
    hideBalances: Boolean,
    activeFilterCount: Int =
        computeFallbackActiveFilterCount(
            searchQuery = searchQuery,
            directionFilter = directionFilter,
            reconciliationFilter = reconciliationFilter,
            selectedCurrencyCode = selectedCurrencyCode,
            selectedTag = selectedTag,
            selectedPaymentRail = selectedPaymentRail,
            selectedCategoryKey = selectedCategoryKey,
            minAmountPaise = minAmountPaise,
            maxAmountPaise = maxAmountPaise,
        ),
    onSearchQueryChange: (String) -> Unit,
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit,
    onSelectReconciliationFilter: (PassbookReconciliationFilter) -> Unit = {},
    onSelectActivitySortOrder: (PassbookActivitySortOrder) -> Unit,
    onToggleCurrencyFilter: (String) -> Unit,
    onToggleTagFilter: (String) -> Unit,
    onTogglePaymentRailFilter: (PaymentRail) -> Unit = {},
    onToggleCategoryKeyFilter: (PassbookCategoryKey) -> Unit,
    onOpenAmountFilterClick: (() -> Unit)?,
    onClearAllFilters: () -> Unit = {},
) {
    var showFilterSheet by remember { mutableStateOf(false) }
    val hasNonDefaultSort = activitySortOrder != PassbookActivitySortOrder.NEWEST_FIRST
    val isReflowScale = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isReflowScale) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrivateSmsSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = stringResource(R.string.passbook_search_label),
                    placeholder = stringResource(R.string.passbook_search_placeholder),
                    clearButtonContentDescription = stringResource(R.string.passbook_search_clear_cd),
                    clearButtonTestTag = "passbook_search_clear_btn",
                    shape = MaterialTheme.shapes.large,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("passbook_search_input"),
                )
                PassbookFiltersTriggerPill(
                    activeFilterCount = activeFilterCount,
                    hasNonDefaultSort = hasNonDefaultSort,
                    onClick = { showFilterSheet = true },
                )
            }
        } else {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = stringResource(R.string.passbook_search_label),
                    placeholder = stringResource(R.string.passbook_search_placeholder),
                    clearButtonContentDescription = stringResource(R.string.passbook_search_clear_cd),
                    clearButtonTestTag = "passbook_search_clear_btn",
                    shape = MaterialTheme.shapes.large,
                    singleLineLabelAndPlaceholder = true,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("passbook_search_input"),
                )
                PassbookFiltersTriggerPill(
                    activeFilterCount = activeFilterCount,
                    hasNonDefaultSort = hasNonDefaultSort,
                    onClick = { showFilterSheet = true },
                )
            }
        }
        if (showMultiCurrencySortNote) {
            Text(
                text = stringResource(R.string.passbook_sort_multi_currency_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(horizontal = 16.dp)
                        .testTag("passbook_sort_multi_currency_note"),
            )
        }
    }

    if (showFilterSheet) {
        PassbookActivityFilterSheet(
            directionFilter = directionFilter,
            reconciliationFilter = reconciliationFilter,
            activitySortOrder = activitySortOrder,
            availableCurrencyCodes = availableCurrencyCodes,
            selectedCurrencyCode = selectedCurrencyCode,
            showMultiCurrencySortNote = showMultiCurrencySortNote,
            availableTags = availableTags,
            selectedTag = selectedTag,
            availablePaymentRails = availablePaymentRails,
            selectedPaymentRail = selectedPaymentRail,
            selectedCategoryKey = selectedCategoryKey,
            customCategories = customCategories,
            minAmountPaise = minAmountPaise,
            maxAmountPaise = maxAmountPaise,
            hideBalances = hideBalances,
            hasClearableSelection = activeFilterCount > 0 || hasNonDefaultSort,
            onSelectDirectionFilter = onSelectDirectionFilter,
            onSelectReconciliationFilter = onSelectReconciliationFilter,
            onSelectActivitySortOrder = onSelectActivitySortOrder,
            onToggleCurrencyFilter = onToggleCurrencyFilter,
            onToggleTagFilter = onToggleTagFilter,
            onTogglePaymentRailFilter = onTogglePaymentRailFilter,
            onToggleCategoryKeyFilter = onToggleCategoryKeyFilter,
            onOpenAmountFilterClick = onOpenAmountFilterClick,
            onClearAll = {
                onClearAllFilters()
                if (hasNonDefaultSort) {
                    onSelectActivitySortOrder(PassbookActivitySortOrder.NEWEST_FIRST)
                }
            },
            onDismiss = { showFilterSheet = false },
        )
    }
}

@Composable
private fun PassbookFiltersTriggerPill(
    activeFilterCount: Int,
    hasNonDefaultSort: Boolean,
    onClick: () -> Unit,
) {
    val filtersLabel = stringResource(R.string.passbook_filters_button_label)
    val visibleLabel =
        if (activeFilterCount > 0) {
            stringResource(R.string.passbook_filters_button_count_label, activeFilterCount)
        } else {
            filtersLabel
        }
    val spokenLabel =
        if (activeFilterCount > 0) {
            pluralStringResource(
                R.plurals.passbook_tab_activity_with_filters_cd,
                activeFilterCount,
                filtersLabel,
                activeFilterCount,
            )
        } else {
            filtersLabel
        }
    PrivateSmsFilterChip(
        selected = activeFilterCount > 0 || hasNonDefaultSort,
        onClick = onClick,
        role = Role.Button,
        leadingIcon = {
            Icon(
                imageVector = Icons.Outlined.Tune,
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
        },
        label = { Text(visibleLabel) },
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .semantics {
                    contentDescription = spokenLabel
                }.testTag(PassbookActivityFilterTestTags.FILTERS_BUTTON),
    )
}

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun PassbookActivityFilterSheet(
    directionFilter: PassbookDirectionFilter,
    reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
    activitySortOrder: PassbookActivitySortOrder,
    availableCurrencyCodes: List<String>,
    selectedCurrencyCode: String?,
    showMultiCurrencySortNote: Boolean =
        activitySortOrder.isAmountSort && availableCurrencyCodes.size > 1 && selectedCurrencyCode == null,
    availableTags: List<String>,
    selectedTag: String?,
    availablePaymentRails: List<PaymentRail> = emptyList(),
    selectedPaymentRail: PaymentRail? = null,
    selectedCategoryKey: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
    minAmountPaise: Long?,
    maxAmountPaise: Long?,
    hideBalances: Boolean,
    hasClearableSelection: Boolean = true,
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit,
    onSelectReconciliationFilter: (PassbookReconciliationFilter) -> Unit = {},
    onSelectActivitySortOrder: (PassbookActivitySortOrder) -> Unit,
    onToggleCurrencyFilter: (String) -> Unit,
    onToggleTagFilter: (String) -> Unit,
    onTogglePaymentRailFilter: (PaymentRail) -> Unit = {},
    onToggleCategoryKeyFilter: (PassbookCategoryKey) -> Unit,
    onOpenAmountFilterClick: (() -> Unit)?,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = PassbookActivityFilterTestTags.FILTER_SHEET,
        scrollable = true,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_filters_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            PassbookFilterSheetPrimaryControls(
                directionFilter = directionFilter,
                availableCurrencyCodes = availableCurrencyCodes,
                selectedCurrencyCode = selectedCurrencyCode,
                selectedCategoryKey = selectedCategoryKey,
                customCategories = customCategories,
                minAmountPaise = minAmountPaise,
                maxAmountPaise = maxAmountPaise,
                hideBalances = hideBalances,
                onSelectDirectionFilter = onSelectDirectionFilter,
                onToggleCurrencyFilter = onToggleCurrencyFilter,
                onToggleCategoryKeyFilter = onToggleCategoryKeyFilter,
                onOpenAmountFilterClick = onOpenAmountFilterClick,
            )
            if (availablePaymentRails.isNotEmpty()) {
                PassbookFilterSheetPaymentRailsSection(
                    availablePaymentRails = availablePaymentRails,
                    selectedPaymentRail = selectedPaymentRail,
                    onTogglePaymentRailFilter = onTogglePaymentRailFilter,
                )
            }
            if (availableTags.isNotEmpty()) {
                PassbookFilterSheetTagsSection(
                    availableTags = availableTags,
                    selectedTag = selectedTag,
                    onToggleTagFilter = onToggleTagFilter,
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SectionHeader(
                    title = stringResource(R.string.passbook_filters_section_sort_and_reconciliation),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    PassbookDropdownFilterChip(
                        selectedOption = activitySortOrder,
                        defaultOption = PassbookActivitySortOrder.NEWEST_FIRST,
                        options = PassbookActivitySortOrder.entries,
                        chipLabelResId = R.string.passbook_sort_chip_label,
                        chipContextResId = R.string.passbook_sort_chip_cd,
                        chipTestTag = "passbook_activity_sort_chip",
                        optionLabel = { stringResource(it.labelResId) },
                        optionTestTag = { "passbook_sort_option_${it.name}" },
                        onSelectOption = onSelectActivitySortOrder,
                    )
                    PassbookDropdownFilterChip(
                        selectedOption = reconciliationFilter,
                        defaultOption = PassbookReconciliationFilter.ALL,
                        options = PassbookReconciliationFilter.entries,
                        chipLabelResId = R.string.passbook_reconciliation_filter_chip_label,
                        chipContextResId = R.string.passbook_reconciliation_filter_chip_cd,
                        chipTestTag = PassbookReconciliationTestTags.FILTER_CHIP,
                        optionLabel = { stringResource(it.labelResId) },
                        optionTestTag = PassbookReconciliationTestTags::filterOptionTag,
                        onSelectOption = onSelectReconciliationFilter,
                        menuTestTag = PassbookReconciliationTestTags.FILTER_MENU,
                    )
                }
            }
            if (showMultiCurrencySortNote) {
                Text(
                    text = stringResource(R.string.passbook_sort_multi_currency_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("passbook_filter_sheet_sort_multi_currency_note"),
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onClearAll,
                    enabled = hasClearableSelection,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookActivityFilterTestTags.FILTER_SHEET_CLEAR_ALL_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_filters_clear_all))
                }
                Button(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON),
                ) {
                    Text(stringResource(R.string.passbook_filters_done))
                }
            }
        }
    }
}

private data class PassbookFilterCategoryChipItem(
    val key: PassbookCategoryKey,
    val label: String,
    val colorToken: String,
    val testTag: String,
)

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun PassbookFilterSheetPrimaryControls(
    directionFilter: PassbookDirectionFilter,
    availableCurrencyCodes: List<String>,
    selectedCurrencyCode: String?,
    selectedCategoryKey: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
    minAmountPaise: Long?,
    maxAmountPaise: Long?,
    hideBalances: Boolean,
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit,
    onToggleCurrencyFilter: (String) -> Unit,
    onToggleCategoryKeyFilter: (PassbookCategoryKey) -> Unit,
    onOpenAmountFilterClick: (() -> Unit)?,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("passbook_filter_chips_row"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_filters_section_direction),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp,
            ) {
                PassbookDirectionFilter.entries.forEach { dir ->
                    val isSelected = directionFilter == dir
                    RadioChip(
                        selected = isSelected,
                        onClick = { onSelectDirectionFilter(dir) },
                        label = { Text(stringResource(dir.labelResId)) },
                        modifier = Modifier.testTag("passbook_direction_${dir.name}"),
                    )
                }
            }
        }
        if (availableCurrencyCodes.size > 1 || onOpenAmountFilterClick != null) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SectionHeader(
                    title = stringResource(R.string.passbook_filters_section_currency_and_amount),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PrivateSmsChipFlowRow(
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 8.dp,
                ) {
                    if (availableCurrencyCodes.size > 1) {
                        availableCurrencyCodes.forEach { code ->
                            val isSelected = selectedCurrencyCode.equals(code, ignoreCase = true)
                            val chipCd = stringResource(R.string.passbook_currency_filter_chip_cd, code)
                            PrivateSmsFilterChip(
                                selected = isSelected,
                                onClick = { onToggleCurrencyFilter(code) },
                                label = { Text(code) },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics {
                                            contentDescription = chipCd
                                        }.testTag("passbook_currency_filter_$code"),
                            )
                        }
                    }
                    if (onOpenAmountFilterClick != null) {
                        val hasAmountFilter = minAmountPaise != null || maxAmountPaise != null
                        val amountFilterCurrencyCode =
                            resolvePassbookAmountFilterCurrencyCode(
                                selectedCurrencyCode = selectedCurrencyCode,
                                availableCurrencyCodes = availableCurrencyCodes,
                            )
                        val labels =
                            passbookAmountFilterChipLabels(
                                minAmountPaise = minAmountPaise,
                                maxAmountPaise = maxAmountPaise,
                                hideBalances = hideBalances,
                                currencyCode = amountFilterCurrencyCode,
                            )
                        val amountChipCd = stringResource(R.string.passbook_amount_filter_chip_cd)
                        PrivateSmsFilterChip(
                            selected = hasAmountFilter,
                            onClick = onOpenAmountFilterClick,
                            label = { Text(labels.visualLabel) },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics {
                                        contentDescription = "$amountChipCd: ${labels.spokenLabel}"
                                    }.testTag("passbook_amount_filter_chip"),
                        )
                    }
                }
            }
        }
        PassbookFilterSheetCategorySection(
            selectedCategoryKey = selectedCategoryKey,
            customCategories = customCategories,
            onToggleCategoryKeyFilter = onToggleCategoryKeyFilter,
        )
    }
}

@Composable
private fun PassbookFilterSheetCategorySection(
    selectedCategoryKey: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
    onToggleCategoryKeyFilter: (PassbookCategoryKey) -> Unit,
) {
    val builtInItems =
        PassbookExpenseCategory.entries.map { category ->
            PassbookFilterCategoryChipItem(
                key = PassbookCategoryKey.of(category),
                label = stringResource(category.labelResId),
                colorToken = category.defaultColorToken,
                testTag = "passbook_category_${category.name}",
            )
        }
    val customItems =
        customCategories.map { custom ->
            PassbookFilterCategoryChipItem(
                key = custom.key,
                label = custom.label,
                colorToken = custom.effectiveColorToken,
                testTag = "passbook_category_${custom.key.rawKey}",
            )
        }
    val allItems = builtInItems + customItems
    val hasOverflow = allItems.size > PASSBOOK_FILTER_CATEGORY_COLLAPSED_LIMIT
    var showAllCategories by remember { mutableStateOf(false) }
    val visibleItems =
        if (!hasOverflow || showAllCategories) {
            allItems
        } else {
            val baseItems = allItems.take(PASSBOOK_FILTER_CATEGORY_COLLAPSED_LIMIT)
            val selectedOverflowItem =
                selectedCategoryKey?.let { key ->
                    allItems.firstOrNull { it.key == key && baseItems.none { base -> base.key == key } }
                }
            if (selectedOverflowItem != null) baseItems + selectedOverflowItem else baseItems
        }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_filters_section_category),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsChipFlowRow(
            horizontalSpacing = 6.dp,
            verticalSpacing = 8.dp,
        ) {
            visibleItems.forEach { item ->
                val isSelected = selectedCategoryKey == item.key
                val badgeColors = PassbookCategoryVisualPalette.resolveColors(item.colorToken)
                PassbookCategoryFilterChip(
                    label = item.label,
                    isSelected = isSelected,
                    accentColor = badgeColors.accent,
                    testTag = item.testTag,
                    onClick = { onToggleCategoryKeyFilter(item.key) },
                )
            }
        }
        if (hasOverflow) {
            TextButton(
                onClick = { showAllCategories = !showAllCategories },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .disclosureState(showAllCategories)
                        .testTag(PassbookActivityFilterTestTags.FILTER_SHEET_CATEGORY_TOGGLE),
            ) {
                Text(
                    text =
                        if (showAllCategories) {
                            stringResource(R.string.passbook_filters_categories_show_fewer)
                        } else {
                            stringResource(R.string.passbook_filters_categories_show_all, allItems.size)
                        },
                )
            }
        }
    }
}

@Composable
private fun PassbookCategoryFilterChip(
    label: String,
    isSelected: Boolean,
    accentColor: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    PrivateSmsFilterChip(
        selected = isSelected,
        onClick = onClick,
        label = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(
                                if (isSelected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    accentColor
                                },
                            ),
                )
                Text(label)
            }
        },
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
private fun PassbookFilterSheetTagsSection(
    availableTags: List<String>,
    selectedTag: String?,
    onToggleTagFilter: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_bulk_tag_input_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsChipFlowRow(
            modifier = Modifier.testTag("passbook_tag_filter_row"),
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            availableTags.forEach { tag ->
                val isSelected = selectedTag.equals(tag, ignoreCase = true)
                val chipCd = stringResource(R.string.passbook_tag_filter_chip_cd, tag)
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onToggleTagFilter(tag) },
                    label = { Text("#$tag") },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = chipCd
                            }.testTag("passbook_tag_filter_${tag.lowercase(Locale.ROOT)}"),
                )
            }
        }
    }
}

@Composable
private fun PassbookFilterSheetPaymentRailsSection(
    availablePaymentRails: List<PaymentRail>,
    selectedPaymentRail: PaymentRail?,
    onTogglePaymentRailFilter: (PaymentRail) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_filters_section_payment_rail),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsChipFlowRow(
            modifier = Modifier.testTag("passbook_payment_rail_filter_row"),
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            availablePaymentRails.forEach { rail ->
                val isSelected = selectedPaymentRail == rail
                val railLabel = stringResource(rail.labelResId)
                val chipCd = stringResource(R.string.passbook_payment_rail_filter_chip_cd, railLabel)
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onTogglePaymentRailFilter(rail) },
                    label = { Text(railLabel) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = chipCd
                            }.testTag("passbook_payment_rail_filter_${rail.name}"),
                )
            }
        }
    }
}

@Composable
private fun <T> PassbookDropdownFilterChip(
    selectedOption: T,
    defaultOption: T,
    options: List<T>,
    @StringRes chipLabelResId: Int,
    @StringRes chipContextResId: Int,
    chipTestTag: String,
    optionLabel: @Composable (T) -> String,
    optionTestTag: (T) -> String,
    onSelectOption: (T) -> Unit,
    menuTestTag: String? = null,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val currentLabel = optionLabel(selectedOption)
    val chipLabel = stringResource(chipLabelResId, currentLabel)
    val chipContext = stringResource(chipContextResId)
    Box {
        PrivateSmsFilterChip(
            selected = selectedOption != defaultOption,
            onClick = { menuExpanded = true },
            label = { Text(chipLabel) },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Outlined.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .accessibleLabelWithContext(
                        visibleLabel = chipLabel,
                        supplementalContext = chipContext,
                    ).disclosureState(menuExpanded)
                    .testTag(chipTestTag),
        )
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier =
                if (menuTestTag != null) {
                    Modifier.testTag(menuTestTag)
                } else {
                    Modifier
                },
        ) {
            options.forEach { option ->
                val isSelected = option == selectedOption
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    leadingIcon =
                        if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                                )
                            }
                        } else {
                            null
                        },
                    onClick = {
                        menuExpanded = false
                        onSelectOption(option)
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                role = Role.RadioButton
                                selected = isSelected
                            }.testTag(optionTestTag(option)),
                )
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun PassbookAmountFilterDialog(
    initialMinPaise: Long?,
    initialMaxPaise: Long?,
    onDismiss: () -> Unit,
    onApply: (minPaise: Long?, maxPaise: Long?) -> Unit,
    hideBalances: Boolean = false,
    selectedCurrencyCode: String? = null,
    availableCurrencyCodes: List<String> = emptyList(),
    onApplyWithCurrency: ((minPaise: Long?, maxPaise: Long?, currencyCode: String?) -> Unit)? = null,
) {
    val normalizedSelectedCurrency = normalizeOptionalCurrencyCode(selectedCurrencyCode)
    val normalizedAvailableCurrencies =
        remember(availableCurrencyCodes) {
            availableCurrencyCodes.mapNotNull(::normalizeOptionalCurrencyCode).distinct()
        }
    val requiresCurrencySelection = normalizedSelectedCurrency == null && normalizedAvailableCurrencies.size > 1
    val initialCurrencyCode =
        normalizedSelectedCurrency
            ?: normalizedAvailableCurrencies.firstOrNull()
            ?: InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
    var chosenCurrencyCode by remember(initialCurrencyCode, normalizedSelectedCurrency, normalizedAvailableCurrencies) {
        mutableStateOf(initialCurrencyCode)
    }
    val activeCurrencyCode = normalizedSelectedCurrency ?: chosenCurrencyCode
    val currencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(activeCurrencyCode).trim()

    val minState =
        rememberPassbookPrivacyAmountState(
            savedPaise = initialMinPaise,
            hideBalances = hideBalances,
            currencyCode = activeCurrencyCode,
        )
    val maxState =
        rememberPassbookPrivacyAmountState(
            savedPaise = initialMaxPaise,
            hideBalances = hideBalances,
            currencyCode = activeCurrencyCode,
        )
    var errorResId by remember(initialMinPaise, initialMaxPaise, hideBalances, activeCurrencyCode) {
        mutableStateOf<Int?>(null)
    }

    val applySelection: (Long?, Long?, String?) -> Unit = { minPaise, maxPaise, currencyCode ->
        if (onApplyWithCurrency != null) {
            onApplyWithCurrency(minPaise, maxPaise, currencyCode)
        } else {
            onApply(minPaise, maxPaise)
        }
    }
    val showClearAction =
        hasClearableAmountFilterInput(
            initialMinPaise = initialMinPaise,
            initialMaxPaise = initialMaxPaise,
            minText = minState.text,
            maxText = maxState.text,
        )

    PrivateSmsAlertDialog(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .testTag("passbook_amount_filter_dialog"),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.passbook_amount_filter_dialog_title),
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (requiresCurrencySelection) {
                    AmountFilterCurrencySelector(
                        currencyCodes = normalizedAvailableCurrencies,
                        selectedCurrencyCode = activeCurrencyCode,
                        onSelectCurrencyCode = { code ->
                            chosenCurrencyCode = code
                            errorResId = null
                        },
                    )
                }
                PassbookPrivacyAmountField(
                    state = minState,
                    label = stringResource(R.string.passbook_amount_filter_min_label, currencyLabel),
                    placeholder = stringResource(R.string.passbook_amount_filter_min_placeholder),
                    privacyHint = stringResource(R.string.passbook_amount_filter_min_privacy_hint),
                    revealContentDescription = stringResource(R.string.passbook_amount_filter_min_privacy_reveal_cd),
                    hideContentDescription = stringResource(R.string.passbook_amount_filter_min_privacy_hide_cd),
                    onUserValueChange = { errorResId = null },
                    inputTestTag = "passbook_amount_min_input",
                    revealButtonTestTag = "passbook_amount_min_reveal_button",
                    hintTestTag = "passbook_amount_min_privacy_hint",
                    modifier = Modifier.fillMaxWidth(),
                )
                PassbookPrivacyAmountField(
                    state = maxState,
                    label = stringResource(R.string.passbook_amount_filter_max_label, currencyLabel),
                    placeholder = stringResource(R.string.passbook_amount_filter_max_placeholder),
                    privacyHint = stringResource(R.string.passbook_amount_filter_max_privacy_hint),
                    revealContentDescription = stringResource(R.string.passbook_amount_filter_max_privacy_reveal_cd),
                    hideContentDescription = stringResource(R.string.passbook_amount_filter_max_privacy_hide_cd),
                    onUserValueChange = { errorResId = null },
                    inputTestTag = "passbook_amount_max_input",
                    revealButtonTestTag = "passbook_amount_max_reveal_button",
                    hintTestTag = "passbook_amount_max_privacy_hint",
                    modifier = Modifier.fillMaxWidth(),
                )
                errorResId?.let { activeErrorRes ->
                    Text(
                        text = amountFilterErrorText(activeErrorRes, activeCurrencyCode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("passbook_amount_filter_error"),
                    )
                }
            }
        },
        neutralButton =
            if (showClearAction) {
                {
                    TextButton(
                        onClick = {
                            applySelection(null, null, null)
                            onDismiss()
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("passbook_amount_filter_clear_button"),
                    ) {
                        Text(stringResource(R.string.passbook_amount_filter_clear))
                    }
                }
            } else {
                null
            },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("passbook_amount_filter_cancel_button"),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val result = AmountFilterValidationResult.resolve(minState, maxState)
                    if (result.errorResId != null) {
                        errorResId = result.errorResId
                    } else {
                        val hasBounds = result.minPaise != null || result.maxPaise != null
                        val currencyToApply = if (requiresCurrencySelection && hasBounds) activeCurrencyCode else null
                        applySelection(result.minPaise, result.maxPaise, currencyToApply)
                        onDismiss()
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("passbook_amount_filter_apply_button"),
            ) {
                Text(stringResource(R.string.passbook_amount_filter_apply))
            }
        },
    )
}

private fun hasClearableAmountFilterInput(
    initialMinPaise: Long?,
    initialMaxPaise: Long?,
    minText: String,
    maxText: String,
): Boolean = initialMinPaise != null || initialMaxPaise != null || minText.isNotBlank() || maxText.isNotBlank()

private fun normalizeOptionalCurrencyCode(currencyCode: String?): String? =
    currencyCode
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let(InrCurrencyFormatter::normalizeCurrencyCode)

@Composable
private fun amountFilterErrorText(
    errorResId: Int,
    activeCurrencyCode: String,
): String =
    if (errorResId == R.string.passbook_amount_filter_error_invalid) {
        stringResource(errorResId, activeCurrencyCode)
    } else {
        stringResource(errorResId)
    }

@Composable
private fun AmountFilterCurrencySelector(
    currencyCodes: List<String>,
    selectedCurrencyCode: String,
    onSelectCurrencyCode: (String) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("passbook_amount_filter_currency_selector"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.passbook_amount_filter_currency_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
        ) {
            currencyCodes.forEach { code ->
                val isSelected = selectedCurrencyCode.equals(code, ignoreCase = true)
                val chipCd = stringResource(R.string.passbook_amount_filter_currency_option_cd, code)
                RadioChip(
                    selected = isSelected,
                    onClick = { onSelectCurrencyCode(code) },
                    label = { Text(code) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = chipCd
                            }.testTag("passbook_amount_filter_currency_$code"),
                )
            }
        }
    }
}

private data class AmountFilterValidationResult(
    val minPaise: Long? = null,
    val maxPaise: Long? = null,
    val errorResId: Int? = null,
) {
    companion object {
        fun resolve(
            minState: PassbookPrivacyAmountState,
            maxState: PassbookPrivacyAmountState,
        ): AmountFilterValidationResult {
            val minResolution = minState.resolveOptionalPaise()
            val maxResolution = maxState.resolveOptionalPaise()
            if (minResolution is PassbookOptionalAmountResolution.Invalid ||
                maxResolution is PassbookOptionalAmountResolution.Invalid
            ) {
                return AmountFilterValidationResult(errorResId = R.string.passbook_amount_filter_error_invalid)
            }
            val parsedMin = (minResolution as PassbookOptionalAmountResolution.Valid).paise
            val parsedMax = (maxResolution as PassbookOptionalAmountResolution.Valid).paise
            val errorRes =
                if (parsedMin != null && parsedMax != null && parsedMin > parsedMax) {
                    R.string.passbook_amount_filter_error_order
                } else {
                    null
                }
            return AmountFilterValidationResult(minPaise = parsedMin, maxPaise = parsedMax, errorResId = errorRes)
        }
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun SettledActivityHeaderRow(
    topPadding: Dp,
    isSelectionMode: Boolean = false,
    hasSelectableItems: Boolean = false,
    activityViewMode: PassbookActivityViewMode = PassbookActivityViewMode.LIST,
    onSelectActivityViewMode: ((PassbookActivityViewMode) -> Unit)? = null,
    onToggleSelectionMode: (() -> Unit)? = null,
    onAddManualCashClick: (() -> Unit)? = null,
    onOpenMerchantRules: (() -> Unit)? = null,
    onImportCsvClick: (() -> Unit)? = null,
    onExportCsvClick: (() -> Unit)? = null,
) {
    val showSelectInOverflow = onToggleSelectionMode != null && hasSelectableItems && !isSelectionMode
    val hasOverflowActions =
        showSelectInOverflow ||
            onOpenMerchantRules != null ||
            onImportCsvClick != null ||
            onExportCsvClick != null

    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        SectionHeader(
            title = stringResource(R.string.passbook_settled_activity_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (onSelectActivityViewMode != null) {
                PassbookActivityViewModeToggle(
                    selectedMode = activityViewMode,
                    onSelectMode = onSelectActivityViewMode,
                )
            }
            if (isSelectionMode && onToggleSelectionMode != null) {
                val exitSelectCd = stringResource(R.string.passbook_activity_select_exit_cd)
                TextButton(
                    onClick = onToggleSelectionMode,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = exitSelectCd }
                            .testTag(PassbookBulkSelectionTestTags.SELECT_TOGGLE_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.passbook_activity_done_button),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            } else if (onAddManualCashClick != null) {
                TextButton(
                    onClick = onAddManualCashClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookManualCashTestTags.ADD_CASH_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.passbook_add_cash_button),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
            if (hasOverflowActions) {
                SettledActivityOverflowMenu(
                    showSelectAction = showSelectInOverflow,
                    onToggleSelectionMode = onToggleSelectionMode,
                    onOpenMerchantRules = onOpenMerchantRules,
                    onImportCsvClick = onImportCsvClick,
                    onExportCsvClick = onExportCsvClick,
                )
            }
        }
    }
}

@Composable
private fun SettledActivityOverflowMenu(
    showSelectAction: Boolean,
    onToggleSelectionMode: (() -> Unit)?,
    onOpenMerchantRules: (() -> Unit)?,
    onImportCsvClick: (() -> Unit)?,
    onExportCsvClick: (() -> Unit)?,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { menuExpanded = true },
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .disclosureState(menuExpanded)
                    .testTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = stringResource(R.string.passbook_activity_more_actions_cd),
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier.testTag(PassbookActivityFilterTestTags.HEADER_MORE_MENU),
        ) {
            if (showSelectAction && onToggleSelectionMode != null) {
                val selectEnterCd = stringResource(R.string.passbook_activity_select_enter_cd)
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.passbook_activity_select_button)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Checklist,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onToggleSelectionMode()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = selectEnterCd }
                            .testTag(PassbookBulkSelectionTestTags.SELECT_TOGGLE_BUTTON),
                )
            }
            if (onOpenMerchantRules != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.passbook_merchant_rules_open_button)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onOpenMerchantRules()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookMerchantRulesTestTags.OPEN_BUTTON),
                )
            }
            if (onImportCsvClick != null) {
                val importLabel = stringResource(R.string.passbook_import_button)
                val importCd = stringResource(R.string.passbook_import_button_cd)
                DropdownMenuItem(
                    text = { Text(importLabel) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.UploadFile,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onImportCsvClick()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .accessibleLabelWithContext(
                                visibleLabel = importLabel,
                                supplementalContext = importCd,
                            ).testTag("passbook_import_csv_btn"),
                )
            }
            if (onExportCsvClick != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.passbook_export_button)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onExportCsvClick()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("passbook_export_csv_btn"),
                )
            }
        }
    }
}

@Composable
private fun SettledActivityEmptyCard(
    selectedAccountLabel: String?,
    hasActiveFilters: Boolean,
    hasNonCalendarFilters: Boolean = hasActiveFilters,
    selectedCalendarDate: LocalDate? = null,
    onClearCalendarDate: (() -> Unit)? = null,
    onClearAllFilters: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val formattedCalendarDate =
        remember(selectedCalendarDate, locale) {
            selectedCalendarDate?.let { PassbookDateFormatters.formatLocalDate(it, locale = locale) }
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("settled_activity_empty_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text =
                    when {
                        formattedCalendarDate != null && hasNonCalendarFilters ->
                            stringResource(R.string.passbook_empty_calendar_day_filters, formattedCalendarDate)
                        formattedCalendarDate != null ->
                            stringResource(R.string.passbook_empty_calendar_day, formattedCalendarDate)
                        hasActiveFilters -> stringResource(R.string.passbook_empty_filters)
                        selectedAccountLabel != null -> stringResource(R.string.passbook_empty_account, selectedAccountLabel)
                        else -> stringResource(R.string.passbook_empty_default)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            SettledActivityEmptyActions(
                hasSelectedCalendarDate = selectedCalendarDate != null,
                hasActiveFilters = hasActiveFilters,
                hasNonCalendarFilters = hasNonCalendarFilters,
                onClearCalendarDate = onClearCalendarDate,
                onClearAllFilters = onClearAllFilters,
            )
        }
    }
}

@Composable
private fun SettledActivityEmptyActions(
    hasSelectedCalendarDate: Boolean,
    hasActiveFilters: Boolean,
    hasNonCalendarFilters: Boolean,
    onClearCalendarDate: (() -> Unit)?,
    onClearAllFilters: () -> Unit,
) {
    when {
        hasSelectedCalendarDate && hasNonCalendarFilters -> {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onClearCalendarDate != null) {
                    OutlinedButton(
                        onClick = onClearCalendarDate,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("passbook_empty_show_all_days_button"),
                    ) {
                        Text(stringResource(R.string.passbook_calendar_show_all_days))
                    }
                }
                TextButton(
                    onClick = onClearAllFilters,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("passbook_clear_filters_button"),
                ) {
                    Text(stringResource(R.string.passbook_clear_filters))
                }
            }
        }
        hasSelectedCalendarDate -> {
            if (onClearCalendarDate != null) {
                OutlinedButton(
                    onClick = onClearCalendarDate,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("passbook_empty_show_all_days_button"),
                ) {
                    Text(stringResource(R.string.passbook_calendar_show_all_days))
                }
            }
        }
        hasActiveFilters -> {
            OutlinedButton(
                onClick = onClearAllFilters,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("passbook_clear_filters_button"),
            ) {
                Text(stringResource(R.string.passbook_clear_filters))
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SettledActivityRowSurface(
    txn: FinancialTransaction,
    index: Int,
    totalCount: Int,
    hideBalances: Boolean,
    categoryOverride: PassbookExpenseCategory? = null,
    customCategoryLabel: String? = null,
    categoryIconKey: String? = null,
    categoryColorToken: String? = null,
    annotation: TransactionAnnotation? = null,
    refundDisplayInfo: TransactionRefundDisplayInfo? = null,
    splitAllocations: List<PassbookCategoryAllocation> = emptyList(),
    selectedCategoryKey: PassbookCategoryKey? = null,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleCleared: (() -> Unit)? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    LocalSettledActivityRowCompositionObserver.current?.invoke(txn.id)
    val isFirst = index == 0
    val isLast = index == totalCount - 1
    val rowShape =
        when {
            isFirst && isLast -> MaterialTheme.shapes.medium
            isFirst -> MaterialTheme.shapes.medium.topOnly()
            isLast -> MaterialTheme.shapes.medium.copy(topStart = ZeroCornerSize, topEnd = ZeroCornerSize)
            else -> RectangleShape
        }
    val borderColor = MaterialTheme.colorScheme.outline
    val surfaceColor =
        if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        }
    Surface(
        shape = rowShape,
        color = surfaceColor,
        border = if (isFirst && isLast) BorderStroke(1.dp, borderColor) else null,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .then(
                    if (isFirst && isLast) {
                        Modifier
                    } else {
                        Modifier
                            .clip(rowShape)
                            .settledActivitySegmentBorder(
                                isFirst = isFirst,
                                isLast = isLast,
                                borderColor = borderColor,
                            )
                    },
                ),
    ) {
        Column {
            if (index > 0) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outline,
                    thickness = 1.dp,
                )
            }
            ActivityTransactionRow(
                txn = txn,
                hideBalances = hideBalances,
                categoryOverride = categoryOverride,
                customCategoryLabel = customCategoryLabel,
                categoryIconKey = categoryIconKey,
                categoryColorToken = categoryColorToken,
                annotation = annotation,
                refundDisplayInfo = refundDisplayInfo,
                splitAllocations = splitAllocations,
                selectedCategoryKey = selectedCategoryKey,
                isSelectionMode = isSelectionMode,
                isSelected = isSelected,
                onToggleCleared = onToggleCleared,
                onClick = onClick,
                onLongClick = onLongClick,
            )
        }
    }
}

private fun Modifier.settledActivitySegmentBorder(
    isFirst: Boolean,
    isLast: Boolean,
    borderColor: Color,
): Modifier =
    drawWithContent {
        drawContent()
        val strokePx = 1.dp.toPx()
        val half = strokePx / 2f
        val radiusPx = 12.dp.toPx() - half
        val width = size.width
        val height = size.height
        val stroke = Stroke(width = strokePx)
        when {
            isFirst -> drawPath(topSegmentBorderPath(width, height, half, radiusPx), color = borderColor, style = stroke)
            isLast -> drawPath(bottomSegmentBorderPath(width, height, half, radiusPx), color = borderColor, style = stroke)
            else -> {
                drawLine(borderColor, Offset(half, 0f), Offset(half, height), strokeWidth = strokePx)
                drawLine(borderColor, Offset(width - half, 0f), Offset(width - half, height), strokeWidth = strokePx)
            }
        }
    }

private fun topSegmentBorderPath(
    width: Float,
    height: Float,
    half: Float,
    radiusPx: Float,
): Path =
    Path().apply {
        moveTo(half, height)
        lineTo(half, half + radiusPx)
        arcTo(
            rect = Rect(half, half, half + 2f * radiusPx, half + 2f * radiusPx),
            startAngleDegrees = 180f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        lineTo(width - half - radiusPx, half)
        arcTo(
            rect = Rect(width - half - 2f * radiusPx, half, width - half, half + 2f * radiusPx),
            startAngleDegrees = 270f,
            sweepAngleDegrees = 90f,
            forceMoveTo = false,
        )
        lineTo(width - half, height)
    }

private fun bottomSegmentBorderPath(
    width: Float,
    height: Float,
    half: Float,
    radiusPx: Float,
): Path =
    Path().apply {
        moveTo(half, 0f)
        lineTo(half, height - half - radiusPx)
        arcTo(
            rect = Rect(half, height - half - 2f * radiusPx, half + 2f * radiusPx, height - half),
            startAngleDegrees = 180f,
            sweepAngleDegrees = -90f,
            forceMoveTo = false,
        )
        lineTo(width - half - radiusPx, height - half)
        arcTo(
            rect =
                Rect(
                    width - half - 2f * radiusPx,
                    height - half - 2f * radiusPx,
                    width - half,
                    height - half,
                ),
            startAngleDegrees = 90f,
            sweepAngleDegrees = -90f,
            forceMoveTo = false,
        )
        lineTo(width - half, 0f)
    }

@Composable
internal fun formatActivityTransactionSubtitleDisplay(
    txn: FinancialTransaction,
    hideBalances: Boolean,
): MaskedAmountDisplay {
    if (isManualCashTransaction(txn)) {
        val text =
            stringResource(
                R.string.passbook_subtitle_manual_cash,
                PassbookDateFormatters.formatDayMonth(txn.occurredAtEpochMillis),
            )
        return MaskedAmountDisplay(visualText = text, spokenText = text)
    }
    val shortInst =
        txn.institution
            .replace(" Bank", "")
            .replace(" Credit Card", "")
            .replace(" Card", "")

    return when (txn.state) {
        FinancialTransactionState.INTERNAL_TRANSFER -> {
            val text =
                if (txn.counterpartyLast4 != null) {
                    stringResource(
                        R.string.passbook_subtitle_transfer_to,
                        shortInst,
                        txn.last4,
                        txn.counterpartyLast4!!,
                    )
                } else {
                    stringResource(
                        R.string.passbook_subtitle_excluded_from_spend,
                        shortInst,
                        txn.last4,
                    )
                }
            MaskedAmountDisplay(visualText = text, spokenText = text)
        }
        FinancialTransactionState.MANDATE_REGISTRATION -> {
            val capDisplay =
                passbookMaskedAmountDisplay(
                    paise = txn.maxMandateCapPaise ?: txn.amountPaise,
                    hideBalances = hideBalances,
                    currencyCode = txn.currencyCode,
                )
            MaskedAmountDisplay(
                visualText =
                    stringResource(
                        R.string.passbook_subtitle_mandate_cap,
                        shortInst,
                        txn.last4,
                        capDisplay.visualText,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_subtitle_mandate_cap,
                        shortInst,
                        txn.last4,
                        capDisplay.spokenText,
                    ),
            )
        }
        FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> {
            val text =
                if (txn.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) shortInst else "$shortInst ··${txn.last4}"
            MaskedAmountDisplay(visualText = text, spokenText = text)
        }
        else -> {
            val instLabel =
                if (txn.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) shortInst else "$shortInst ··${txn.last4}"
            val text =
                if (txn.rrn != null && !txn.isAutoPayMatched) {
                    if (txn.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
                        stringResource(
                            R.string.passbook_subtitle_upi_ref_unknown_last4,
                            instLabel,
                            txn.rrn!!,
                        )
                    } else {
                        stringResource(
                            R.string.passbook_subtitle_upi_ref,
                            shortInst,
                            txn.last4,
                            txn.rrn!!,
                        )
                    }
                } else {
                    instLabel
                }
            MaskedAmountDisplay(visualText = text, spokenText = text)
        }
    }
}
