package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.model.PaymentRail
import java.time.LocalDate
import java.time.YearMonth

/**
 * UI test tags for in-place Passbook refresh indicators.
 */
object PassbookRefreshTestTags {
    const val REFRESH_INDICATOR = "passbook_in_place_refresh_indicator"
}

/**
 * Quick-action rollback callbacks provided via [LocalPassbookQuickActionCallbacks] to avoid
 * expanding PassbookScreen's JVM signature.
 */
data class PassbookQuickActionCallbacks(
    val onRestoreActivityFilters: ((PassbookActivityFilterSnapshot) -> Unit)? = null,
)

val LocalPassbookQuickActionCallbacks =
    staticCompositionLocalOf { PassbookQuickActionCallbacks() }

@Composable
internal fun PassbookInPlaceRefreshIndicator(modifier: Modifier = Modifier) {
    AccessibleProgressIndicator(
        contentDescription = stringResource(R.string.passbook_refreshing),
        variant = AccessibleProgressIndicatorVariant.Linear,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag(PassbookRefreshTestTags.REFRESH_INDICATOR),
    )
}

internal fun wrapAccountHiddenWithUndo(
    isFinanceLocked: Boolean,
    hiddenMessage: String,
    setHidden: (String, Boolean) -> Unit,
    showUndoSnackbar: (String, () -> Unit) -> Unit,
): (String, Boolean) -> Unit =
    { accountId, hidden ->
        if (!isFinanceLocked) {
            setHidden(accountId, hidden)
            if (hidden) {
                showUndoSnackbar(hiddenMessage) {
                    setHidden(accountId, false)
                }
            }
        }
    }

/**
 * Immutable snapshot of all Activity filter facets, calendar date selection, period scope,
 * and sort order captured immediately before "Clear all filters" so an Undo snackbar can
 * restore the exact previous filter state offline.
 */
data class PassbookActivityFilterSnapshot(
    val selectedAccountId: String? = null,
    val searchQuery: String = "",
    val directionFilter: PassbookDirectionFilter = PassbookDirectionFilter.ALL,
    val reconciliationFilter: PassbookReconciliationFilter = PassbookReconciliationFilter.ALL,
    val activitySortOrder: PassbookActivitySortOrder = PassbookActivitySortOrder.NEWEST_FIRST,
    val selectedCurrencyCode: String? = null,
    val selectedTag: String? = null,
    val selectedPaymentRail: PaymentRail? = null,
    val selectedCategory: PassbookExpenseCategory? = null,
    val selectedCategoryKey: PassbookCategoryKey? = null,
    val selectedMerchantKey: String? = null,
    val selectedMerchantLabel: String? = null,
    val selectedTrendYearMonth: YearMonth? = null,
    val selectedRecurringMerchantKey: String? = null,
    val selectedRecurringMerchantLabel: String? = null,
    val minAmountPaise: Long? = null,
    val maxAmountPaise: Long? = null,
    val selectedCalendarDate: LocalDate? = null,
    val periodScope: PassbookPeriodScope = PassbookPeriodScope.Month,
) {
    fun hasAnyActiveFilterOrSort(): Boolean {
        val hasNullableFacet =
            listOfNotNull(
                selectedAccountId,
                selectedCurrencyCode,
                selectedTag,
                selectedPaymentRail,
                selectedCategory,
                selectedCategoryKey,
                selectedMerchantKey,
                selectedTrendYearMonth,
                selectedRecurringMerchantKey,
                minAmountPaise,
                maxAmountPaise,
                selectedCalendarDate,
            ).isNotEmpty()
        return hasNullableFacet ||
            searchQuery.isNotBlank() ||
            directionFilter != PassbookDirectionFilter.ALL ||
            reconciliationFilter != PassbookReconciliationFilter.ALL ||
            activitySortOrder != PassbookActivitySortOrder.NEWEST_FIRST ||
            periodScope is PassbookPeriodScope.CustomRange
    }
}

internal fun capturePassbookActivityFilterSnapshot(state: PassbookUiState): PassbookActivityFilterSnapshot =
    PassbookActivityFilterSnapshot(
        selectedAccountId = state.selectedAccountId,
        searchQuery = state.searchQuery,
        directionFilter = state.directionFilter,
        reconciliationFilter = state.reconciliationFilter,
        activitySortOrder = state.activitySortOrder,
        selectedCurrencyCode = state.selectedCurrencyCode,
        selectedTag = state.selectedTag,
        selectedPaymentRail = state.selectedPaymentRail,
        selectedCategory = state.selectedCategory,
        selectedCategoryKey = state.effectiveSelectedCategoryKey,
        selectedMerchantKey = state.selectedMerchantKey,
        selectedMerchantLabel = state.selectedMerchantLabel,
        selectedTrendYearMonth = state.selectedTrendYearMonth,
        selectedRecurringMerchantKey = state.selectedRecurringMerchantKey,
        selectedRecurringMerchantLabel = state.selectedRecurringMerchantLabel,
        minAmountPaise = state.minAmountPaise,
        maxAmountPaise = state.maxAmountPaise,
        selectedCalendarDate = state.selectedCalendarDate,
        periodScope = state.periodScope,
    )

private data class PendingQuickActionUndoRequest(
    val id: Long,
    val message: String,
    val onUndo: () -> Unit,
)

/**
 * Lock-guarded Undo snackbar launcher for Passbook quick actions (archive savings goal,
 * clear all filters, hide account).
 *
 * Dismisses any currently displayed snackbar before showing the new Undo snackbar,
 * automatically dismisses pending undo snackbars if Finance Lock activates, and executes
 * the rollback callback only when `result == SnackbarResult.ActionPerformed && !latestIsFinanceLocked`.
 */
@Composable
internal fun rememberPassbookQuickActionUndoLauncher(
    isFinanceLocked: Boolean,
    snackbarHostState: SnackbarHostState,
): (message: String, onUndo: () -> Unit) -> Unit {
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    var nextRequestId by remember { mutableLongStateOf(0L) }
    var pendingRequest by remember { mutableStateOf<PendingQuickActionUndoRequest?>(null) }
    val latestIsFinanceLocked by rememberUpdatedState(isFinanceLocked)

    LaunchedEffect(pendingRequest?.id) {
        val request = pendingRequest ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val undoLabel = resources.getString(R.string.passbook_bulk_undo_action)
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = request.message,
                actionLabel = undoLabel,
            )
        if (result == SnackbarResult.ActionPerformed && !latestIsFinanceLocked) {
            request.onUndo()
        }
        if (pendingRequest?.id == request.id) {
            pendingRequest = null
        }
    }

    LaunchedEffect(isFinanceLocked) {
        if (isFinanceLocked) {
            pendingRequest = null
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    return remember {
        { message, onUndo ->
            if (!latestIsFinanceLocked) {
                nextRequestId += 1L
                pendingRequest =
                    PendingQuickActionUndoRequest(
                        id = nextRequestId,
                        message = message,
                        onUndo = onUndo,
                    )
            }
        }
    }
}

@Suppress("LongParameterList")
internal fun restoreActivityFiltersFallback(
    snapshot: PassbookActivityFilterSnapshot,
    onSearchQueryChange: (String) -> Unit,
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit,
    onSelectReconciliationFilter: (PassbookReconciliationFilter) -> Unit,
    onSelectActivitySortOrder: (PassbookActivitySortOrder) -> Unit,
    onToggleAccountFilter: (String) -> Unit,
    onToggleCategoryKeyFilter: (PassbookCategoryKey) -> Unit,
    onToggleCurrencyFilter: (String) -> Unit,
    onToggleTagFilter: (String) -> Unit,
    onTogglePaymentRailFilter: (PaymentRail) -> Unit,
    onToggleMerchantFilter: (String, String?) -> Unit,
    onToggleTrendMonthFilter: (YearMonth) -> Unit,
    onToggleRecurringBillFilter: (String, String?) -> Unit,
    onSetAmountRangeFilter: (Long?, Long?) -> Unit,
    onSelectPeriodScope: (PassbookPeriodScope) -> Unit,
    onToggleCalendarDate: (LocalDate) -> Unit,
) {
    restoreCoreActivityFiltersFallback(
        snapshot = snapshot,
        onSearchQueryChange = onSearchQueryChange,
        onSelectDirectionFilter = onSelectDirectionFilter,
        onSelectReconciliationFilter = onSelectReconciliationFilter,
        onSelectActivitySortOrder = onSelectActivitySortOrder,
        onSelectPeriodScope = onSelectPeriodScope,
        onSetAmountRangeFilter = onSetAmountRangeFilter,
    )
    restoreFacetActivityFiltersFallback(
        snapshot = snapshot,
        onToggleAccountFilter = onToggleAccountFilter,
        onToggleCategoryKeyFilter = onToggleCategoryKeyFilter,
        onToggleCurrencyFilter = onToggleCurrencyFilter,
        onToggleTagFilter = onToggleTagFilter,
        onTogglePaymentRailFilter = onTogglePaymentRailFilter,
        onToggleMerchantFilter = onToggleMerchantFilter,
        onToggleTrendMonthFilter = onToggleTrendMonthFilter,
        onToggleRecurringBillFilter = onToggleRecurringBillFilter,
        onToggleCalendarDate = onToggleCalendarDate,
    )
}

@Suppress("LongParameterList")
private fun restoreCoreActivityFiltersFallback(
    snapshot: PassbookActivityFilterSnapshot,
    onSearchQueryChange: (String) -> Unit,
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit,
    onSelectReconciliationFilter: (PassbookReconciliationFilter) -> Unit,
    onSelectActivitySortOrder: (PassbookActivitySortOrder) -> Unit,
    onSelectPeriodScope: (PassbookPeriodScope) -> Unit,
    onSetAmountRangeFilter: (Long?, Long?) -> Unit,
) {
    if (snapshot.periodScope is PassbookPeriodScope.CustomRange) {
        onSelectPeriodScope(snapshot.periodScope)
    }
    if (snapshot.searchQuery.isNotBlank()) {
        onSearchQueryChange(snapshot.searchQuery)
    }
    if (snapshot.directionFilter != PassbookDirectionFilter.ALL) {
        onSelectDirectionFilter(snapshot.directionFilter)
    }
    if (snapshot.reconciliationFilter != PassbookReconciliationFilter.ALL) {
        onSelectReconciliationFilter(snapshot.reconciliationFilter)
    }
    if (snapshot.activitySortOrder != PassbookActivitySortOrder.NEWEST_FIRST) {
        onSelectActivitySortOrder(snapshot.activitySortOrder)
    }
    if (snapshot.minAmountPaise != null || snapshot.maxAmountPaise != null) {
        onSetAmountRangeFilter(snapshot.minAmountPaise, snapshot.maxAmountPaise)
    }
}

@Suppress("LongParameterList")
private fun restoreFacetActivityFiltersFallback(
    snapshot: PassbookActivityFilterSnapshot,
    onToggleAccountFilter: (String) -> Unit,
    onToggleCategoryKeyFilter: (PassbookCategoryKey) -> Unit,
    onToggleCurrencyFilter: (String) -> Unit,
    onToggleTagFilter: (String) -> Unit,
    onTogglePaymentRailFilter: (PaymentRail) -> Unit,
    onToggleMerchantFilter: (String, String?) -> Unit,
    onToggleTrendMonthFilter: (YearMonth) -> Unit,
    onToggleRecurringBillFilter: (String, String?) -> Unit,
    onToggleCalendarDate: (LocalDate) -> Unit,
) {
    snapshot.selectedAccountId?.let(onToggleAccountFilter)
    snapshot.selectedCategoryKey?.let(onToggleCategoryKeyFilter)
    snapshot.selectedCurrencyCode?.let(onToggleCurrencyFilter)
    snapshot.selectedTag?.let(onToggleTagFilter)
    snapshot.selectedPaymentRail?.let(onTogglePaymentRailFilter)
    snapshot.selectedMerchantKey?.let { key ->
        onToggleMerchantFilter(key, snapshot.selectedMerchantLabel)
    }
    snapshot.selectedTrendYearMonth?.let(onToggleTrendMonthFilter)
    snapshot.selectedRecurringMerchantKey?.let { key ->
        onToggleRecurringBillFilter(key, snapshot.selectedRecurringMerchantLabel)
    }
    snapshot.selectedCalendarDate?.let(onToggleCalendarDate)
}
