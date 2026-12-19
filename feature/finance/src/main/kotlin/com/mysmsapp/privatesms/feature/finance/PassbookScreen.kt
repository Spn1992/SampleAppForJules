@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.TabularDisplayStyle
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import kotlin.math.roundToInt

@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
fun PassbookScreen(
    state: PassbookUiState,
    onToggleHideBalances: () -> Unit,
    onHeaderLockClick: () -> Unit,
    onUnlockWithBiometrics: () -> Unit,
    onUnlockWithPin: () -> Unit,
    onSelectTransaction: (String?) -> Unit,
    onApplyOverride: (String, FinancialTransactionState, String?) -> Unit,
    onOpenSourceSms: (String) -> Unit,
    onToggleAccountFilter: (String) -> Unit = {},
    onOpenOffersClick: () -> Unit = {},
    authFeedbackMessage: String? = null,
    modifier: Modifier = Modifier,
    onPreviousMonthClick: () -> Unit = {},
    onNextMonthClick: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onSelectDirectionFilter: (PassbookDirectionFilter) -> Unit = {},
    onToggleCategoryFilter: (PassbookExpenseCategory) -> Unit = {},
    onClearAllFilters: () -> Unit = {},
    onRequestExportCsv: (() -> Unit)? = null,
    onDismissExportCsvDialog: (() -> Unit)? = null,
    onConfirmExportCsvToStream: ((PassbookCsvExportScope, () -> OutputStream?) -> Unit)? = null,
    onRetryLoad: () -> Unit = {},
    onDismissCsvExportFeedback: (() -> Unit)? = null,
    onSetCategoryOverride: ((String, PassbookExpenseCategory?) -> Unit)? = null,
    onSaveBudget: ((PassbookExpenseCategory?, Long, Boolean) -> Unit)? = null,
    onClearBudget: ((PassbookExpenseCategory?, Boolean) -> Unit)? = null,
    onDismissBudgetAlert: ((String, String, BudgetAlertLevel) -> Unit)? = null,
    onSaveManualCashExpense: ((ManualCashExpense) -> Unit)? = null,
    onDeleteManualCashExpense: ((String) -> Unit)? = null,
    onSaveTransactionAnnotation: ((String, String, List<String>) -> Unit)? = null,
    onSetAccountHidden: ((String, Boolean) -> Unit)? = null,
    onRestoreAllHiddenAccounts: (() -> Unit)? = null,
    onSetAccountNickname: ((String, String) -> Unit)? = null,
) {
    FlagSecureScreenEffect(enabled = true)
    val context = LocalContext.current
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val effectiveOnSetCategoryOverride: (String, PassbookExpenseCategory?) -> Unit =
        onSetCategoryOverride ?: { txnId, category ->
            PassbookCategoryOverrideStoreRegistry.getOrCreate(context).setCategoryOverride(txnId, category)
        }
    val activeYearMonth = state.selectedYearMonth?.toString().orEmpty()
    val effectiveOnSaveBudget: (PassbookExpenseCategory?, Long, Boolean) -> Unit =
        onSaveBudget ?: { category, limitPaise, monthOnly ->
            val scopeKey =
                category?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.name) }
                    ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
            val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            PassbookBudgetStoreRegistry.getOrCreate(context).setBudget(scopeKey, ym, limitPaise)
        }
    val effectiveOnClearBudget: (PassbookExpenseCategory?, Boolean) -> Unit =
        onClearBudget ?: { category, monthOnly ->
            val scopeKey =
                category?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.name) }
                    ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
            val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            PassbookBudgetStoreRegistry.getOrCreate(context).clearBudget(scopeKey, ym)
        }
    val effectiveOnDismissBudgetAlert: (String, String, BudgetAlertLevel) -> Unit =
        onDismissBudgetAlert ?: { scopeKey, yearMonth, level ->
            PassbookBudgetStoreRegistry.getOrCreate(context).dismissAlert(scopeKey, yearMonth, level)
        }
    val effectiveOnSaveManualCashExpense: (ManualCashExpense) -> Unit =
        onSaveManualCashExpense ?: { expense ->
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).upsertManualCashExpense(expense)
        }
    val effectiveOnDeleteManualCashExpense: (String) -> Unit =
        onDeleteManualCashExpense ?: { expenseId ->
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).deleteManualCashExpense(expenseId)
        }
    val effectiveOnSaveTransactionAnnotation: (String, String, List<String>) -> Unit =
        onSaveTransactionAnnotation ?: { txnId, note, tags ->
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).setAnnotation(txnId, note, tags)
        }
    val effectiveOnSetAccountHidden: (String, Boolean) -> Unit =
        onSetAccountHidden ?: { accountId, hidden ->
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).setAccountHidden(accountId, hidden)
        }
    val effectiveOnRestoreAllHiddenAccounts: () -> Unit =
        onRestoreAllHiddenAccounts ?: {
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).restoreAllHiddenAccounts()
        }
    val effectiveOnSetAccountNickname: (String, String) -> Unit =
        onSetAccountNickname ?: { accountId, nickname ->
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).setAccountNickname(accountId, nickname)
        }
    var showBudgetEditor by remember { mutableStateOf(false) }
    var budgetEditorInitialCategory by remember { mutableStateOf<PassbookExpenseCategory?>(null) }
    var showManualCashEditor by remember { mutableStateOf(false) }
    var editingManualCashExpense by remember { mutableStateOf<ManualCashExpense?>(null) }
    var pendingDeleteManualCashExpense by remember { mutableStateOf<ManualCashExpense?>(null) }
    var showManageAccountsSheet by remember { mutableStateOf(false) }
    var showLocalExportDialog by remember { mutableStateOf(false) }
    var pendingCsvScope by remember { mutableStateOf<PassbookCsvExportScope?>(null) }
    var localCsvFeedback by remember { mutableStateOf<String?>(null) }
    val summary = state.summary
    val hideBalances = state.hideBalances
    val selectedAccount = remember(summary, state.selectedAccountId) { state.selectedAccount }
    val filteredSettledActivity =
        remember(
            summary,
            state.selectedAccountId,
            state.searchQuery,
            state.directionFilter,
            state.selectedCategory,
            state.categoryOverrides,
            state.manualCashExpenses,
            state.transactionAnnotations,
        ) { state.filteredSettledActivity }
    val createCsvDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/csv"),
        ) { targetUri: Uri? ->
            val scope = pendingCsvScope
            pendingCsvScope = null
            if (targetUri != null && scope != null) {
                val opener: () -> OutputStream? = { context.contentResolver.openOutputStream(targetUri) }
                if (onConfirmExportCsvToStream != null) {
                    onConfirmExportCsvToStream(scope, opener)
                } else {
                    val txns =
                        when (scope) {
                            PassbookCsvExportScope.ACTIVE_FILTERED -> filteredSettledActivity
                            PassbookCsvExportScope.FULL_SETTLED -> summary.settledActivity
                        }
                    coroutineScope.launch {
                        localCsvFeedback =
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    val out =
                                        opener()
                                            ?: error(resources.getString(R.string.passbook_csv_export_open_error))
                                    out.use { stream ->
                                        PassbookCsvExporter.writeTransactionsToStream(
                                            transactions = txns,
                                            outputStream = stream,
                                            categoryOverrides = state.categoryOverrides,
                                        )
                                    }
                                }
                            }.fold(
                                onSuccess = { count ->
                                    resources.getQuantityString(
                                        R.plurals.passbook_csv_export_success_plural,
                                        count,
                                        count,
                                        resources.getString(scope.labelResId),
                                    )
                                },
                                onFailure = {
                                    resources.getString(R.string.passbook_csv_export_failed)
                                },
                            )
                    }
                }
            }
        }
    val resolvedLoadErrorMessage =
        state.loadErrorMessageRes?.let { stringResource(it) } ?: state.loadErrorMessage
    val resolvedCsvFeedback =
        when (val feedback = state.csvExportFeedback) {
            is PassbookCsvExportFeedback.Success ->
                pluralStringResource(
                    R.plurals.passbook_csv_export_success_plural,
                    feedback.exportedCount,
                    feedback.exportedCount,
                    stringResource(feedback.scope.labelResId),
                )
            PassbookCsvExportFeedback.OpenFileError ->
                stringResource(R.string.passbook_csv_export_open_error)
            PassbookCsvExportFeedback.Failed ->
                stringResource(R.string.passbook_csv_export_failed)
            null -> state.csvExportFeedbackMessage
        }
    val effectiveCsvFeedback = resolvedCsvFeedback ?: localCsvFeedback
    val showExportCsvDialog = state.showExportCsvDialog || showLocalExportDialog
    val filteredMandateCaps =
        remember(
            summary,
            state.selectedAccountId,
            state.searchQuery,
            state.directionFilter,
            state.selectedCategory,
            state.categoryOverrides,
            state.manualCashExpenses,
            state.transactionAnnotations,
        ) { state.filteredMandateCaps }
    val combinedSettledActivity =
        remember(filteredSettledActivity, filteredMandateCaps) {
            if (filteredMandateCaps.isEmpty()) {
                filteredSettledActivity
            } else {
                filteredSettledActivity + filteredMandateCaps
            }
        }
    val selectedTxn = remember(summary, state.selectedTransactionId) { state.selectedTransaction }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
    ) {
        if (state.isFinanceLocked) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 16.dp),
            ) {
                PassbookHeader(
                    hideBalances = hideBalances,
                    isLocked = true,
                    isLockEnabled = state.isFinanceLockEnabled,
                    onToggleHideBalances = onToggleHideBalances,
                    onHeaderLockClick = onHeaderLockClick,
                    onOpenOffersClick = onOpenOffersClick,
                )

                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .padding(horizontal = 16.dp, vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LockedPassbookCard(
                        authFeedbackMessage = authFeedbackMessage,
                        onUnlockWithBiometrics = onUnlockWithBiometrics,
                        onUnlockWithPin = onUnlockWithPin,
                    )
                }
            }
        } else if (state.isLoading && summary.allTransactions.isEmpty() && summary.accounts.isEmpty()) {
            Column(modifier = Modifier.fillMaxSize()) {
                PassbookHeader(
                    hideBalances = hideBalances,
                    isLocked = false,
                    isLockEnabled = state.isFinanceLockEnabled,
                    onToggleHideBalances = onToggleHideBalances,
                    onHeaderLockClick = onHeaderLockClick,
                    onOpenOffersClick = onOpenOffersClick,
                )
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Loading,
                    message = stringResource(R.string.passbook_loading),
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("passbook_loading_state"),
                )
            }
        } else if (resolvedLoadErrorMessage != null && summary.allTransactions.isEmpty() && summary.accounts.isEmpty()) {
            Column(modifier = Modifier.fillMaxSize()) {
                PassbookHeader(
                    hideBalances = hideBalances,
                    isLocked = false,
                    isLockEnabled = state.isFinanceLockEnabled,
                    onToggleHideBalances = onToggleHideBalances,
                    onHeaderLockClick = onHeaderLockClick,
                    onOpenOffersClick = onOpenOffersClick,
                )
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Error,
                    message = resolvedLoadErrorMessage,
                    icon = Icons.Outlined.ErrorOutline,
                    actionLabel = stringResource(R.string.passbook_retry),
                    onActionClick = onRetryLoad,
                    actionTestTag = "passbook_retry_button",
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("passbook_error_state"),
                )
            }
        } else {
            val activeUpcomingMandates =
                remember(summary.openUpcomingMandates) {
                    summary.openUpcomingMandates.filter { it.mandateStatus == MandateLifecycleStatus.OPEN }
                }
            val hasUpcomingMandates = activeUpcomingMandates.isNotEmpty()
            val settledTopPadding = if (hasUpcomingMandates) 14.dp else 16.dp
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag("passbook_lazy_list"),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                item(key = "passbook_header") {
                    PassbookHeader(
                        hideBalances = hideBalances,
                        isLocked = false,
                        isLockEnabled = state.isFinanceLockEnabled,
                        onToggleHideBalances = onToggleHideBalances,
                        onHeaderLockClick = onHeaderLockClick,
                        onOpenOffersClick = onOpenOffersClick,
                    )
                }

                if (resolvedLoadErrorMessage != null) {
                    item(key = "passbook_load_error_banner") {
                        AccessibleStatusBanner(
                            message = resolvedLoadErrorMessage,
                            severity = AccessibleStatusBannerSeverity.Error,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .testTag("passbook_error_state"),
                            actionsContent = {
                                Button(
                                    onClick = onRetryLoad,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("passbook_retry_button"),
                                ) {
                                    Text(stringResource(R.string.passbook_retry))
                                }
                            },
                        )
                    }
                }

                if (state.isFinanceLockEnabled) {
                    item(key = "finance_lock_banner") {
                        FinanceLockActiveBanner(
                            modifier =
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = 12.dp),
                        )
                    }
                }

                if (!authFeedbackMessage.isNullOrBlank()) {
                    item(key = "auth_feedback") {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .testTag("passbook_auth_feedback"),
                        ) {
                            Text(
                                text = authFeedbackMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                if (state.isExportingCsv) {
                    item(key = "csv_exporting_banner") {
                        AccessibleStatusBanner(
                            message = stringResource(R.string.passbook_csv_exporting),
                            severity = AccessibleStatusBannerSeverity.Progress,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .testTag("passbook_csv_exporting_banner"),
                        )
                    }
                }

                if (!effectiveCsvFeedback.isNullOrBlank()) {
                    item(key = "csv_export_feedback") {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .testTag("passbook_csv_export_feedback"),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = effectiveCsvFeedback,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = {
                                        localCsvFeedback = null
                                        onDismissCsvExportFeedback?.invoke()
                                    },
                                    modifier =
                                        Modifier
                                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("passbook_csv_export_feedback_dismiss"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.passbook_dismiss),
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                val budgetSummary = state.budgetSummary
                if (budgetSummary.activeAlerts.isNotEmpty()) {
                    budgetSummary.activeAlerts.forEach { alert ->
                        item(key = "budget_alert_${alert.scopeKey}_${alert.yearMonth}") {
                            PassbookBudgetAlertBannerItem(
                                alert = alert,
                                hideBalances = hideBalances,
                                onDismiss = {
                                    effectiveOnDismissBudgetAlert(alert.scopeKey, alert.yearMonth, alert.alertLevel)
                                },
                                modifier =
                                    Modifier
                                        .padding(horizontal = 16.dp)
                                        .padding(bottom = 10.dp),
                            )
                        }
                    }
                }

                item(key = "net_spend_hero") {
                    Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                        NetSpendHeroCard(
                            monthLabel = summary.monthLabel,
                            netSpendPaise = summary.netSpendPaise,
                            excludedTransfersPaise = summary.excludedInternalTransferPaise,
                            excludedMandateCapsPaise = summary.excludedMandateCapPaise,
                            buckets = summary.spendChartBuckets,
                            hideBalances = hideBalances,
                            canNavigatePreviousMonth = state.canNavigatePreviousMonth,
                            canNavigateNextMonth = state.canNavigateNextMonth,
                            onPreviousMonthClick = onPreviousMonthClick,
                            onNextMonthClick = onNextMonthClick,
                            overallBudgetProgress = budgetSummary.overallProgress,
                            hasAnyBudget = budgetSummary.hasAnyBudget,
                            onOpenBudgetEditor = {
                                budgetEditorInitialCategory = null
                                showBudgetEditor = true
                            },
                        )
                    }
                }

                if (budgetSummary.categoryProgresses.isNotEmpty()) {
                    item(key = "category_budgets_card") {
                        PassbookCategoryBudgetsCard(
                            categoryProgresses = budgetSummary.categoryProgresses,
                            hideBalances = hideBalances,
                            onEditCategoryBudget = { category ->
                                budgetEditorInitialCategory = category
                                showBudgetEditor = true
                            },
                            modifier =
                                Modifier
                                    .padding(horizontal = 16.dp)
                                    .padding(top = 12.dp),
                        )
                    }
                }

                if (summary.accounts.isNotEmpty() || state.hiddenAccounts.isNotEmpty()) {
                    item(key = "account_and_card_grid") {
                        Box(modifier = Modifier.padding(top = 16.dp)) {
                            AccountAndCardGrid(
                                accounts = summary.accounts,
                                selectedAccountId = state.selectedAccountId,
                                hideBalances = hideBalances,
                                onToggleAccountFilter = onToggleAccountFilter,
                                hiddenAccounts = state.hiddenAccounts,
                                accountNicknames = state.accountNicknames,
                                onOpenManageAccounts = { showManageAccountsSheet = true },
                            )
                        }
                    }
                }

                if (hasUpcomingMandates) {
                    item(key = "upcoming_autopay") {
                        Box(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
                            UpcomingAutoPayBanner(
                                openMandates = activeUpcomingMandates,
                                hideBalances = hideBalances,
                                onRowClick = { onSelectTransaction(it.id) },
                            )
                        }
                    }
                }

                settledActivityItems(
                    combined = combinedSettledActivity,
                    selectedAccount = selectedAccount,
                    selectedAccountDisplayName =
                        selectedAccount?.let { resolveAccountDisplayName(it, state.accountNicknames) },
                    hideBalances = hideBalances,
                    topPadding = settledTopPadding,
                    searchQuery = state.searchQuery,
                    directionFilter = state.directionFilter,
                    selectedCategory = state.selectedCategory,
                    categoryOverrides = state.categoryOverrides,
                    transactionAnnotations = state.transactionAnnotations,
                    hasActiveFilters = state.hasActiveActivityFilters,
                    onSearchQueryChange = onSearchQueryChange,
                    onSelectDirectionFilter = onSelectDirectionFilter,
                    onToggleCategoryFilter = onToggleCategoryFilter,
                    onClearAccountFilter = {
                        state.selectedAccountId?.let(onToggleAccountFilter)
                    },
                    onClearAllFilters = onClearAllFilters,
                    onAddManualCashClick = {
                        editingManualCashExpense = null
                        showManualCashEditor = true
                    },
                    onExportCsvClick = {
                        if (onRequestExportCsv != null) {
                            onRequestExportCsv()
                        } else {
                            showLocalExportDialog = true
                        }
                    },
                    onRowClick = { onSelectTransaction(it.id) },
                )

                item(key = "category_spend_breakdown") {
                    PassbookCategorySpendBreakdownCard(
                        items = state.categorySpendBreakdown,
                        hideBalances = hideBalances,
                        onSelectCategory = onToggleCategoryFilter,
                        modifier =
                            Modifier
                                .padding(horizontal = 16.dp)
                                .padding(top = 16.dp),
                    )
                }

                item(key = "top_merchants_card") {
                    PassbookTopMerchantsCard(
                        items = state.topMerchantSpends,
                        hideBalances = hideBalances,
                        modifier =
                            Modifier
                                .padding(horizontal = 16.dp)
                                .padding(top = 12.dp),
                    )
                }

                item(key = "spend_trends_card") {
                    PassbookSpendTrendsCard(
                        trend = state.spendTrendComparison,
                        hideBalances = hideBalances,
                        modifier =
                            Modifier
                                .padding(horizontal = 16.dp)
                                .padding(top = 12.dp),
                    )
                }

                item(key = "recurring_bills_card") {
                    PassbookRecurringBillsCard(
                        summary = state.recurringBillsSummary,
                        hideBalances = hideBalances,
                        modifier =
                            Modifier
                                .padding(horizontal = 16.dp)
                                .padding(top = 12.dp),
                    )
                }
            }
        }

        if (showBudgetEditor && !state.isFinanceLocked) {
            PassbookBudgetEditorDialog(
                initialCategory = budgetEditorInitialCategory,
                monthLabel = summary.monthLabel,
                activeYearMonth = activeYearMonth,
                existingBudgets = state.budgetConfigs,
                hideBalances = hideBalances,
                onDismiss = { showBudgetEditor = false },
                onSave = effectiveOnSaveBudget,
                onClear = effectiveOnClearBudget,
            )
        }

        if (showExportCsvDialog && !state.isFinanceLocked) {
            PassbookCsvExportDialog(
                filteredCount = filteredSettledActivity.size,
                fullSettledCount = summary.settledActivity.size,
                onDismiss = {
                    showLocalExportDialog = false
                    onDismissExportCsvDialog?.invoke()
                },
                onConfirm = { scope ->
                    showLocalExportDialog = false
                    onDismissExportCsvDialog?.invoke()
                    pendingCsvScope = scope
                    createCsvDocumentLauncher.launch("privatesms-passbook.csv")
                },
            )
        }

        if (showManualCashEditor && !state.isFinanceLocked) {
            PassbookManualCashEditorSheet(
                existingExpense = editingManualCashExpense,
                defaultEpochMillis = state.referenceTimeMillis,
                hideBalances = hideBalances,
                onDismiss = {
                    showManualCashEditor = false
                    editingManualCashExpense = null
                },
                onSave = { expense ->
                    effectiveOnSaveManualCashExpense(expense)
                },
                onDelete =
                    editingManualCashExpense?.let {
                        { expenseId ->
                            effectiveOnDeleteManualCashExpense(expenseId)
                            if (state.selectedTransactionId == expenseId) {
                                onSelectTransaction(null)
                            }
                        }
                    },
            )
        }

        if (showManageAccountsSheet && !state.isFinanceLocked) {
            PassbookManageAccountsSheet(
                visibleAccounts = summary.accounts,
                hiddenAccounts = state.hiddenAccounts,
                accountNicknames = state.accountNicknames,
                onSetAccountHidden = effectiveOnSetAccountHidden,
                onRestoreAllHiddenAccounts = effectiveOnRestoreAllHiddenAccounts,
                onSetAccountNickname = effectiveOnSetAccountNickname,
                onDismiss = { showManageAccountsSheet = false },
            )
        }

        if (selectedTxn != null && !state.isFinanceLocked) {
            val selectedManualExpense =
                remember(state.manualCashExpenses, selectedTxn.id) {
                    state.manualCashExpenses.firstOrNull { it.id == selectedTxn.id }
                }
            TransactionDetailOverlay(
                transaction = selectedTxn,
                sourceSms = state.selectedSourceSms,
                currentCategoryOverride =
                    if (selectedManualExpense != null) {
                        selectedManualExpense.category
                    } else {
                        state.categoryOverrides[selectedTxn.id]
                    },
                annotation = state.transactionAnnotations[selectedTxn.id],
                manualCashExpense = selectedManualExpense,
                onSelectCategoryOverride = { category ->
                    if (selectedManualExpense != null) {
                        if (onSetCategoryOverride != null) {
                            onSetCategoryOverride(selectedTxn.id, category)
                        } else {
                            effectiveOnSaveManualCashExpense(selectedManualExpense.copy(category = category))
                            PassbookCategoryOverrideStoreRegistry.getOrCreate(context).setCategoryOverride(selectedTxn.id, null)
                        }
                    } else {
                        effectiveOnSetCategoryOverride(selectedTxn.id, category)
                    }
                },
                onSaveAnnotation = { note, tags ->
                    effectiveOnSaveTransactionAnnotation(selectedTxn.id, note, tags)
                },
                onEditManualCash =
                    selectedManualExpense?.let { _ ->
                        { expenseToEdit ->
                            onSelectTransaction(null)
                            editingManualCashExpense = expenseToEdit
                            showManualCashEditor = true
                        }
                    },
                onDeleteManualCash =
                    selectedManualExpense?.let { expense ->
                        {
                            pendingDeleteManualCashExpense = expense
                        }
                    },
                onDismiss = { onSelectTransaction(null) },
                onSaveOverride = { newState, newMerchant ->
                    onApplyOverride(selectedTxn.id, newState, newMerchant)
                    onSelectTransaction(null)
                },
                onOpenSourceSms = { smsId ->
                    onOpenSourceSms(smsId)
                },
            )
        }

        val expensePendingDelete = pendingDeleteManualCashExpense
        if (expensePendingDelete != null && !state.isFinanceLocked) {
            ManualCashDeleteConfirmDialog(
                expense = expensePendingDelete,
                hideBalances = hideBalances,
                onDismiss = { pendingDeleteManualCashExpense = null },
                onConfirmDelete = {
                    effectiveOnDeleteManualCashExpense(expensePendingDelete.id)
                    pendingDeleteManualCashExpense = null
                    if (state.selectedTransactionId == expensePendingDelete.id) {
                        onSelectTransaction(null)
                    }
                },
            )
        }
    }
}

@Composable
private fun PassbookHeader(
    hideBalances: Boolean,
    isLocked: Boolean,
    isLockEnabled: Boolean,
    onToggleHideBalances: () -> Unit,
    onHeaderLockClick: () -> Unit,
    onOpenOffersClick: () -> Unit = {},
) {
    ScreenTopBar(
        title = stringResource(R.string.passbook_title),
        titleStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
        titleColor = MaterialTheme.colorScheme.onSurface,
        subtitle = stringResource(R.string.passbook_subtitle),
        subtitleStyle = MaterialTheme.typography.bodySmall,
        subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant,
        trailingActionsSpacing = 6.dp,
        trailingActions = {
            IconButton(
                onClick = onOpenOffersClick,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("open_offers_from_finance"),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.LocalOffer,
                            contentDescription = stringResource(R.string.passbook_open_offers_cd),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            PassbookLockHeaderButton(
                isLocked = isLocked,
                isLockEnabled = isLockEnabled,
                onClick = onHeaderLockClick,
            )
            val balancesStateDescription =
                stringResource(
                    if (hideBalances) R.string.passbook_balances_state_hidden else R.string.passbook_balances_state_visible,
                )
            IconButton(
                onClick = onToggleHideBalances,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics {
                            stateDescription = balancesStateDescription
                        }.testTag("toggle_hide_balances"),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (hideBalances) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                            contentDescription =
                                if (hideBalances) {
                                    stringResource(R.string.passbook_show_balances_cd)
                                } else {
                                    stringResource(R.string.passbook_hide_balances_cd)
                                },
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        },
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
private fun FinanceLockActiveBanner(modifier: Modifier = Modifier) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                }.testTag("finance_lock_active_banner"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Fingerprint,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.passbook_lock_active_banner),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun LockedPassbookCard(
    authFeedbackMessage: String?,
    onUnlockWithBiometrics: () -> Unit,
    onUnlockWithPin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("locked_passbook_card"),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(28.dp),
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            SectionHeader(
                title = stringResource(R.string.passbook_locked_title),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Text(
                text = stringResource(R.string.passbook_locked_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            if (!authFeedbackMessage.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("passbook_auth_feedback"),
                ) {
                    Text(
                        text = authFeedbackMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val accentForeground = LocalPrivateSmsExtendedColors.current.accentForeground
                PrivateSmsPrimaryButton(
                    onClick = onUnlockWithBiometrics,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("passbook_unlock_biometrics_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Fingerprint,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.passbook_unlock_biometrics),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                OutlinedButton(
                    onClick = onUnlockWithPin,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, accentForeground),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            contentColor = accentForeground,
                        ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("passbook_unlock_pin_btn"),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_unlock_pin),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = stringResource(R.string.passbook_locked_footer),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun NetSpendMonthHeaderRow(
    monthLabel: String,
    canNavigatePreviousMonth: Boolean,
    canNavigateNextMonth: Boolean,
    onPreviousMonthClick: () -> Unit,
    onNextMonthClick: () -> Unit,
) {
    val netSpendTitle =
        if (monthLabel.isBlank()) {
            stringResource(R.string.passbook_net_spend_title)
        } else {
            stringResource(R.string.passbook_net_spend_month_title, monthLabel.trim())
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionHeader(
            title = netSpendTitle,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .weight(1f)
                    .testTag("net_spend_title"),
        )
        if (monthLabel.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onPreviousMonthClick,
                    enabled = canNavigatePreviousMonth,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("passbook_prev_month_btn"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                        contentDescription = stringResource(R.string.passbook_prev_month_cd),
                    )
                }
                IconButton(
                    onClick = onNextMonthClick,
                    enabled = canNavigateNextMonth,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("passbook_next_month_btn"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = stringResource(R.string.passbook_next_month_cd),
                    )
                }
            }
        }
    }
}

@Suppress("LongMethod")
@Composable
private fun NetSpendHeroCard(
    monthLabel: String,
    netSpendPaise: Long,
    excludedTransfersPaise: Long,
    excludedMandateCapsPaise: Long,
    buckets: List<SpendBreakdownBucket>,
    hideBalances: Boolean,
    canNavigatePreviousMonth: Boolean = false,
    canNavigateNextMonth: Boolean = false,
    onPreviousMonthClick: () -> Unit = {},
    onNextMonthClick: () -> Unit = {},
    overallBudgetProgress: PassbookBudgetProgress? = null,
    hasAnyBudget: Boolean = false,
    onOpenBudgetEditor: () -> Unit = {},
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("net_spend_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NetSpendMonthHeaderRow(
                monthLabel = monthLabel,
                canNavigatePreviousMonth = canNavigatePreviousMonth,
                canNavigateNextMonth = canNavigateNextMonth,
                onPreviousMonthClick = onPreviousMonthClick,
                onNextMonthClick = onNextMonthClick,
            )
            Text(
                text = InrCurrencyFormatter.formatMaskedOrValue(netSpendPaise, hideBalances),
                style = TabularDisplayStyle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("net_spend_value"),
            )
            Text(
                text =
                    stringResource(
                        R.string.passbook_net_spend_excludes,
                        InrCurrencyFormatter.formatMaskedOrValue(excludedTransfersPaise, hideBalances),
                        InrCurrencyFormatter.formatMaskedOrValue(excludedMandateCapsPaise, hideBalances),
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (netSpendPaise > 0L && !hideBalances) {
                NetSpendBreakdownSection(buckets = buckets)
            }

            PassbookBudgetHeroStrip(
                overallProgress = overallBudgetProgress,
                hasAnyBudget = hasAnyBudget,
                monthLabel = monthLabel,
                hideBalances = hideBalances,
                onOpenBudgetEditor = onOpenBudgetEditor,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun NetSpendBreakdownSection(buckets: List<SpendBreakdownBucket>) {
    val breakdownPrefix = stringResource(R.string.passbook_spend_breakdown_prefix)
    val localizedFullLabels =
        buckets.associate { bucket ->
            bucket.key to localizedSpendBucketFullLabel(bucket)
        }
    val localizedShortLabels =
        buckets.associate { bucket ->
            bucket.key to localizedSpendBucketShortLabel(bucket)
        }
    val breakdownDescription =
        remember(buckets, breakdownPrefix, localizedFullLabels) {
            val visibleBuckets =
                buckets
                    .filter { it.shareFraction > 0.005f || it.amountPaise > 0L }
                    .ifEmpty { buckets }
            buildString {
                append(breakdownPrefix)
                append(
                    visibleBuckets.joinToString(", ") { bucket ->
                        val percent = (bucket.shareFraction * 100f).roundToInt()
                        val formattedAmount = InrCurrencyFormatter.formatRupeesFromPaise(bucket.amountPaise)
                        val label = localizedFullLabels[bucket.key] ?: bucket.label
                        "$label $percent% ($formattedAmount)"
                    },
                )
            }
        }
    Spacer(modifier = Modifier.height(4.dp))
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .semantics(mergeDescendants = true) {
                    contentDescription = breakdownDescription
                }.testTag("spend_breakdown_bar"),
    ) {
        buckets.forEach { bucket ->
            if (bucket.shareFraction > 0.005f) {
                Box(
                    modifier =
                        Modifier
                            .weight(bucket.shareFraction)
                            .fillMaxHeight()
                            .background(spendBucketColor(bucket.key)),
                )
            }
        }
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        buckets.forEach { bucket ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(spendBucketColor(bucket.key)),
                )
                Text(
                    text =
                        "${localizedShortLabels[bucket.key] ?: bucket.label.substringBefore(
                            " ",
                        )} ${InrCurrencyFormatter.formatRupeesFromPaise(bucket.amountPaise)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun spendBucketColor(bucketKey: String): Color =
    when (bucketKey) {
        "autopay_settled" -> MaterialTheme.colorScheme.primary
        "rupay_credit_upi" -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.tertiary
    }

@Composable
private fun UpcomingAutoPayBanner(
    openMandates: List<FinancialTransaction>,
    hideBalances: Boolean,
    onRowClick: (FinancialTransaction) -> Unit,
) {
    val displayedNotices = openMandates.filter { it.mandateStatus == MandateLifecycleStatus.OPEN }
    if (displayedNotices.isEmpty()) return

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary),
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("upcoming_autopay_banner"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.NotificationsActive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                SectionHeader(
                    title = stringResource(R.string.passbook_upcoming_autopay_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }

            val inspectMandateLabel = stringResource(R.string.passbook_mandate_inspect_action)
            val defaultMandateRef = stringResource(R.string.passbook_mandate_default_ref)
            displayedNotices.forEach { notice ->
                val scheduledText =
                    notice.scheduledDebitEpochMillis
                        ?.let { PassbookDateFormatters.formatDayMonth(it) }
                        ?: PassbookDateFormatters.formatDayMonth(notice.occurredAtEpochMillis)
                val shortBank = notice.institution.substringBefore(" Bank")
                val umnLabel = notice.umnOrMandateRef?.substringBefore("@") ?: defaultMandateRef
                val statusDetail =
                    stringResource(R.string.passbook_mandate_open_detail, scheduledText, umnLabel)

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = inspectMandateLabel,
                                onClick = { onRowClick(notice) },
                            ).testTag("mandate_row_${notice.sourceSmsId}"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val accountText =
                            if (notice.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
                                shortBank
                            } else {
                                "$shortBank ··${notice.last4}"
                            }
                        Text(
                            text = "${notice.merchantDisplayName} · $accountText",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                        Text(
                            text = statusDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = InrCurrencyFormatter.formatMaskedOrValue(notice.amountPaise, hideBalances),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ActivityTransactionRow(
    txn: FinancialTransaction,
    hideBalances: Boolean,
    onClick: () -> Unit,
    categoryOverride: PassbookExpenseCategory? = null,
    annotation: TransactionAnnotation? = null,
) {
    val subtitle = formatActivityTransactionSubtitle(txn = txn, hideBalances = hideBalances)

    val isExpense = txn.countsTowardMonthlySpend
    val amountColor = if (isExpense) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant

    val inspectTxnLabel = stringResource(R.string.passbook_txn_inspect_action)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = inspectTxnLabel,
                    onClick = onClick,
                ).padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("txn_row_${txn.sourceSmsId}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = txn.merchantDisplayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                if (isManualCashTransaction(txn)) {
                    StateBadgePill(
                        text = stringResource(R.string.passbook_badge_cash),
                        backgroundColor = MaterialTheme.colorScheme.tertiaryContainer,
                        textColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.testTag("txn_cash_badge_${txn.id}"),
                    )
                }

                when {
                    txn.state == FinancialTransactionState.INTERNAL_TRANSFER -> {
                        StateBadgePill(
                            text = stringResource(R.string.passbook_badge_internal_transfer),
                            backgroundColor = MaterialTheme.colorScheme.surfaceContainer,
                            textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    txn.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> {
                        StateBadgePill(
                            text = stringResource(R.string.passbook_badge_rupay_credit_upi),
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    txn.isAutoPayMatched -> {
                        StateBadgePill(
                            text = stringResource(R.string.passbook_badge_autopay_matched),
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    txn.state == FinancialTransactionState.MANDATE_REGISTRATION -> {
                        StateBadgePill(
                            text = stringResource(R.string.passbook_badge_mandate_cap),
                            backgroundColor = MaterialTheme.colorScheme.surfaceContainer,
                            textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (txn.userOverridden) {
                    StateBadgePill(
                        text = stringResource(R.string.passbook_badge_edited),
                        backgroundColor = MaterialTheme.colorScheme.tertiaryContainer,
                        textColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }

                if (categoryOverride != null) {
                    StateBadgePill(
                        text = stringResource(categoryOverride.labelResId),
                        backgroundColor = MaterialTheme.colorScheme.primaryContainer,
                        textColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.testTag("txn_category_badge_${txn.sourceSmsId}"),
                    )
                }
            }

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            ActivityTransactionAnnotationSection(
                transactionId = txn.id,
                annotation = annotation,
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        Text(
            text =
                if (txn.state == FinancialTransactionState.MANDATE_REGISTRATION) {
                    stringResource(
                        R.string.passbook_cap_amount,
                        InrCurrencyFormatter.formatMaskedOrValue(txn.amountPaise, hideBalances),
                    )
                } else {
                    InrCurrencyFormatter.formatMaskedOrValue(
                        paise = txn.amountPaise,
                        hideBalances = hideBalances,
                        showNegativeSign = isExpense,
                    )
                },
            style = MaterialTheme.typography.titleMedium,
            color = amountColor,
        )
    }
}

@Composable
fun StateBadgePill(
    text: String,
    backgroundColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = backgroundColor,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

private enum class PendingDetailUnsavedAction {
    DISMISS,
    EDIT_MANUAL_CASH,
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun TransactionDetailOverlay(
    transaction: FinancialTransaction,
    sourceSms: PassbookSmsRecord?,
    currentCategoryOverride: PassbookExpenseCategory?,
    annotation: TransactionAnnotation? = null,
    manualCashExpense: ManualCashExpense? = null,
    onSelectCategoryOverride: (PassbookExpenseCategory?) -> Unit,
    onSaveAnnotation: (String, List<String>) -> Unit = { _, _ -> },
    onEditManualCash: ((ManualCashExpense) -> Unit)? = null,
    onDeleteManualCash: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onSaveOverride: (FinancialTransactionState, String?) -> Unit,
    onOpenSourceSms: (String) -> Unit,
) {
    var selectedState by remember(transaction.id) { mutableStateOf(transaction.state) }
    var merchantInput by remember(transaction.id) { mutableStateOf(transaction.merchantDisplayName) }
    var selectedCategoryOverride by remember(transaction.id, currentCategoryOverride) {
        mutableStateOf(currentCategoryOverride)
    }
    var noteInput by remember(transaction.id, annotation?.note) { mutableStateOf(annotation?.note.orEmpty()) }
    var tagsInput by remember(transaction.id, annotation?.tags) {
        mutableStateOf(annotation?.tags?.let(::formatTransactionTags).orEmpty())
    }
    var pendingUnsavedAction by remember(transaction.id) { mutableStateOf<PendingDetailUnsavedAction?>(null) }

    val parsedTags = remember(tagsInput) { parseTransactionTags(tagsInput) }
    val initialNote = annotation?.note.orEmpty()
    val initialTags = annotation?.tags.orEmpty()
    val categoryChanged = selectedCategoryOverride != currentCategoryOverride
    val annotationChanged = noteInput.trim() != initialNote.trim() || parsedTags != initialTags
    val overrideChanged =
        selectedState != transaction.state ||
            merchantInput.trim() != transaction.merchantDisplayName.trim()
    val hasUnsavedChanges = categoryChanged || annotationChanged || overrideChanged

    val commitBufferedChanges: (dismissAfter: Boolean) -> Unit = { dismissAfter ->
        if (categoryChanged) {
            onSelectCategoryOverride(selectedCategoryOverride)
        }
        if (annotationChanged) {
            onSaveAnnotation(noteInput, parsedTags)
        }
        if (overrideChanged) {
            onSaveOverride(selectedState, merchantInput)
        } else if (dismissAfter) {
            onDismiss()
        }
    }

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            pendingUnsavedAction = PendingDetailUnsavedAction.DISMISS
        } else {
            onDismiss()
        }
    }

    val requestEditManualCash: (() -> Unit)? =
        if (manualCashExpense != null && onEditManualCash != null) {
            {
                if (hasUnsavedChanges) {
                    pendingUnsavedAction = PendingDetailUnsavedAction.EDIT_MANUAL_CASH
                } else {
                    onEditManualCash(manualCashExpense)
                }
            }
        } else {
            null
        }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        allowScrimDismiss = true,
        contentWindowInsets = { WindowInsets.ime.union(BottomSheetDefaults.windowInsets) },
        testTag = "transaction_detail_sheet",
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    SectionHeader(
                        title = stringResource(R.string.passbook_detail_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val headerSubtitle =
                        if (isManualCashTransaction(transaction)) {
                            "${stringResource(
                                R.string.passbook_subtitle_manual_cash,
                                PassbookDateFormatters.formatDayMonth(transaction.occurredAtEpochMillis),
                            )} · ${InrCurrencyFormatter.formatRupeesFromPaise(transaction.amountPaise)}"
                        } else {
                            val accountLabel =
                                if (transaction.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
                                    transaction.institution
                                } else {
                                    "${transaction.institution} ··${transaction.last4}"
                                }
                            "$accountLabel · ${InrCurrencyFormatter.formatRupeesFromPaise(
                                transaction.amountPaise,
                            )}"
                        }
                    Text(
                        text = headerSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = requestDismiss,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("detail_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.passbook_detail_close_cd),
                    )
                }
            }

            if (manualCashExpense != null) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FlowRow(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_detail_cash_entry_header),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                        if (requestEditManualCash != null || onDeleteManualCash != null) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (requestEditManualCash != null) {
                                    TextButton(
                                        onClick = requestEditManualCash,
                                        modifier =
                                            Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("detail_edit_cash_button"),
                                    ) {
                                        Text(stringResource(R.string.passbook_detail_edit_cash_button))
                                    }
                                }
                                if (onDeleteManualCash != null) {
                                    TextButton(
                                        onClick = onDeleteManualCash,
                                        modifier =
                                            Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("detail_delete_cash_button"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.passbook_detail_delete_cash_button),
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Source SMS preview & link
            if (sourceSms != null) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.passbook_detail_source_sms_header, sourceSms.senderAddress),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = AccountMaskValidator.redactAccountRuns(sourceSms.body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = { onOpenSourceSms(sourceSms.smsId) },
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("open_source_sms_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Sms,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.passbook_detail_open_all_messages))
                        }
                    }
                }
            }

            // Merchant link override
            PrivateSmsLabeledTextField(
                value = merchantInput,
                onValueChange = { merchantInput = it },
                label = stringResource(R.string.passbook_detail_merchant_label),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("merchant_override_input"),
            )

            SectionHeader(
                title = stringResource(R.string.passbook_detail_reclassify_header),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FlowRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FinancialTransactionState.entries.forEach { option ->
                    val isSelected = option == selectedState
                    PrivateSmsFilterChip(
                        selected = isSelected,
                        onClick = { selectedState = option },
                        label = {
                            Text(
                                text = localizedTransactionStateLabel(option),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                        role = Role.RadioButton,
                        shape = CircleShape,
                        colors =
                            FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        modifier =
                            Modifier
                                .semantics {
                                    selected = isSelected
                                }.testTag("state_chip_${option.name}"),
                    )
                }
            }

            CategoryOverrideSelector(
                transaction = transaction,
                currentCategoryOverride = selectedCategoryOverride,
                onSelectCategoryOverride = { selectedCategoryOverride = it },
            )

            PrivateSmsLabeledTextField(
                value = noteInput,
                onValueChange = { noteInput = it },
                label = stringResource(R.string.passbook_detail_note_label),
                placeholder = stringResource(R.string.passbook_detail_note_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("detail_note_input"),
            )

            PrivateSmsLabeledTextField(
                value = tagsInput,
                onValueChange = { tagsInput = it },
                label = stringResource(R.string.passbook_detail_tags_label),
                placeholder = stringResource(R.string.passbook_detail_tags_placeholder),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("detail_tags_input"),
            )

            Button(
                onClick = { commitBufferedChanges(true) },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("save_override_button"),
            ) {
                Text(stringResource(R.string.passbook_save_override_button))
            }
        }
    }

    val activeUnsavedAction = pendingUnsavedAction
    if (activeUnsavedAction != null) {
        TransactionDetailUnsavedChangesDialog(
            onKeepEditing = { pendingUnsavedAction = null },
            onDiscard = {
                pendingUnsavedAction = null
                when (activeUnsavedAction) {
                    PendingDetailUnsavedAction.DISMISS -> onDismiss()
                    PendingDetailUnsavedAction.EDIT_MANUAL_CASH -> {
                        if (manualCashExpense != null && onEditManualCash != null) {
                            onEditManualCash(manualCashExpense)
                        } else {
                            onDismiss()
                        }
                    }
                }
            },
            onSaveAndContinue = {
                pendingUnsavedAction = null
                when (activeUnsavedAction) {
                    PendingDetailUnsavedAction.DISMISS -> commitBufferedChanges(true)
                    PendingDetailUnsavedAction.EDIT_MANUAL_CASH -> {
                        commitBufferedChanges(false)
                        if (manualCashExpense != null && onEditManualCash != null) {
                            val updatedExpense =
                                manualCashExpense.copy(
                                    merchantName = merchantInput.trim().ifBlank { manualCashExpense.merchantName },
                                    category = selectedCategoryOverride,
                                    note = noteInput.trim(),
                                    tags = parsedTags,
                                    state = selectedState,
                                )
                            onEditManualCash(updatedExpense)
                        } else {
                            onDismiss()
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun TransactionDetailUnsavedChangesDialog(
    onKeepEditing: () -> Unit,
    onDiscard: () -> Unit,
    onSaveAndContinue: () -> Unit,
) {
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag("detail_unsaved_changes_dialog"),
        onDismissRequest = onKeepEditing,
        title = stringResource(R.string.passbook_detail_unsaved_title),
        text = {
            Text(
                text = stringResource(R.string.passbook_detail_unsaved_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onSaveAndContinue,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("detail_unsaved_save_button"),
            ) {
                Text(stringResource(R.string.passbook_detail_unsaved_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDiscard,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("detail_unsaved_discard_button"),
            ) {
                Text(
                    text = stringResource(R.string.passbook_detail_unsaved_discard),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
    )
}

@Composable
private fun CategoryOverrideSelector(
    transaction: FinancialTransaction,
    currentCategoryOverride: PassbookExpenseCategory?,
    onSelectCategoryOverride: (PassbookExpenseCategory?) -> Unit,
) {
    val autoCategory = remember(transaction) { PassbookExpenseCategorizer.categorize(transaction) }
    SectionHeader(
        title = stringResource(R.string.passbook_detail_category_header),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val isAutoSelected = currentCategoryOverride == null
        CategoryOptionChip(
            label = stringResource(R.string.passbook_detail_category_auto, stringResource(autoCategory.labelResId)),
            isSelected = isAutoSelected,
            testTag = "category_chip_AUTO",
            onClick = { onSelectCategoryOverride(null) },
        )
        PassbookExpenseCategory.entries.forEach { category ->
            CategoryOptionChip(
                label = stringResource(category.labelResId),
                isSelected = currentCategoryOverride == category,
                testTag = "category_chip_${category.name}",
                onClick = { onSelectCategoryOverride(category) },
            )
        }
    }
}

@Composable
private fun CategoryOptionChip(
    label: String,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    PrivateSmsFilterChip(
        selected = isSelected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
            )
        },
        role = Role.RadioButton,
        shape = CircleShape,
        colors =
            FilterChipDefaults.filterChipColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
            ),
        modifier =
            Modifier
                .semantics {
                    selected = isSelected
                }.testTag(testTag),
    )
}

@Composable
private fun PassbookCsvExportDialog(
    filteredCount: Int,
    fullSettledCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (PassbookCsvExportScope) -> Unit,
) {
    var selectedScope by remember { mutableStateOf(PassbookCsvExportScope.ACTIVE_FILTERED) }
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag("passbook_export_csv_dialog"),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.passbook_export_csv_dialog_title),
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.passbook_export_csv_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Medium,
                )

                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val options =
                        listOf(
                            PassbookCsvExportScope.ACTIVE_FILTERED to
                                stringResource(R.string.passbook_export_csv_scope_filtered, filteredCount),
                            PassbookCsvExportScope.FULL_SETTLED to
                                stringResource(R.string.passbook_export_csv_scope_full, fullSettledCount),
                        )
                    options.forEach { (scope, label) ->
                        val isSelected = selectedScope == scope
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = { selectedScope = scope },
                                    ).testTag("passbook_export_scope_${scope.name.lowercase()}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = isSelected, onClick = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selectedScope) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("passbook_export_csv_confirm_btn"),
            ) {
                Text(stringResource(R.string.passbook_export_csv_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    )
}

@Composable
private fun PassbookLockHeaderButton(
    isLocked: Boolean,
    isLockEnabled: Boolean,
    onClick: () -> Unit,
) {
    val isLockActive = isLocked || isLockEnabled
    val lockContentDescription =
        when {
            isLocked -> stringResource(R.string.passbook_lock_cd_locked)
            isLockEnabled -> stringResource(R.string.passbook_lock_cd_enabled)
            else -> stringResource(R.string.passbook_lock_cd_disabled)
        }
    val lockStateDescription =
        when {
            isLocked -> stringResource(R.string.passbook_lock_state_locked)
            isLockEnabled -> stringResource(R.string.passbook_lock_state_enabled)
            else -> stringResource(R.string.passbook_lock_state_unlocked)
        }
    IconButton(
        onClick = onClick,
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .semantics {
                    contentDescription = lockContentDescription
                    stateDescription = lockStateDescription
                }.testTag("toggle_finance_lock"),
    ) {
        Surface(
            shape = CircleShape,
            color =
                if (isLockActive) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLowest
                },
            border = if (isLockActive) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.size(44.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isLockActive) Icons.Filled.Lock else Icons.Outlined.LockOpen,
                    contentDescription = null,
                    tint =
                        if (isLockActive) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun ActivityTransactionAnnotationSection(
    transactionId: String,
    annotation: TransactionAnnotation?,
) {
    if (annotation == null || annotation.isEmpty) return
    if (annotation.note.isNotBlank()) {
        Text(
            text = annotation.note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("txn_note_$transactionId"),
        )
    }
    if (annotation.tags.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            annotation.tags.forEach { tag ->
                StateBadgePill(
                    text = "#$tag",
                    backgroundColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("txn_tag_${transactionId}_$tag"),
                )
            }
        }
    }
}

@Composable
private fun localizedSpendBucketFullLabel(bucket: SpendBreakdownBucket): String =
    when (bucket.key) {
        "autopay_settled" -> stringResource(R.string.passbook_bucket_autopay_settled)
        "rupay_credit_upi" -> stringResource(R.string.passbook_bucket_rupay_credit_upi)
        "direct_spend" -> stringResource(R.string.passbook_bucket_direct_spend)
        "manual_cash" -> stringResource(R.string.passbook_badge_cash)
        else -> bucket.label
    }

@Composable
private fun localizedSpendBucketShortLabel(bucket: SpendBreakdownBucket): String =
    when (bucket.key) {
        "autopay_settled" -> stringResource(R.string.passbook_bucket_autopay_short)
        "rupay_credit_upi" -> stringResource(R.string.passbook_bucket_rupay_short)
        "direct_spend" -> stringResource(R.string.passbook_bucket_direct_short)
        "manual_cash" -> stringResource(R.string.passbook_badge_cash)
        else -> bucket.label.substringBefore(" ")
    }

@Composable
private fun localizedTransactionStateLabel(state: FinancialTransactionState): String =
    when (state) {
        FinancialTransactionState.POSTED_EXPENSE -> stringResource(R.string.passbook_state_posted_expense)
        FinancialTransactionState.UPCOMING_MANDATE -> stringResource(R.string.passbook_state_upcoming_mandate)
        FinancialTransactionState.MANDATE_REGISTRATION -> stringResource(R.string.passbook_badge_mandate_cap)
        FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> stringResource(R.string.passbook_badge_rupay_credit_upi)
        FinancialTransactionState.INTERNAL_TRANSFER -> stringResource(R.string.passbook_badge_internal_transfer)
    }
