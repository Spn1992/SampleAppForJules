@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.MaskedAmountDisplay
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SearchFilterBackHandler
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipGroupScope
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.TabularDisplayStyle
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlin.math.roundToInt

object PassbookCustomCategoryDeleteTestTags {
    const val DIALOG = "custom_category_delete_confirm_dialog"
    const val CONFIRM_BUTTON = "custom_category_delete_confirm_button"
    const val CANCEL_BUTTON = "custom_category_delete_cancel_button"
}

object PassbookMerchantRuleClearTestTags {
    const val DIALOG = "merchant_rule_clear_confirm_dialog"
    const val CONFIRM_BUTTON = "merchant_rule_clear_confirm_button"
    const val CANCEL_BUTTON = "merchant_rule_clear_cancel_button"
}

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
    onSelectActivitySortOrder: (PassbookActivitySortOrder) -> Unit = {},
    onToggleCategoryFilter: (PassbookExpenseCategory) -> Unit = {},
    onClearAllFilters: () -> Unit = {},
    onRequestExportCsv: (() -> Unit)? = null,
    onDismissExportCsvDialog: (() -> Unit)? = null,
    onConfirmExportToStream: ((PassbookCsvExportScope, PassbookExportFormat, () -> OutputStream?) -> Unit)? = null,
    onRetryLoad: () -> Unit = {},
    onDismissCsvExportFeedback: (() -> Unit)? = null,
    onReportCsvExportPickerUnavailable: (() -> Unit)? = null,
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
    onSetCreditCardConfig: ((String, Long?, Int?) -> Unit)? = null,
    onSetCashWalletOpeningBalance: ((Long, Long) -> Unit)? = null,
    onClearCashWalletOpeningBalance: (() -> Unit)? = null,
    onToggleCategoryKeyFilter: ((PassbookCategoryKey) -> Unit)? = null,
    onSetCategoryKeyOverride: ((String, PassbookCategoryKey?) -> Unit)? = null,
    onSetMerchantCategoryRule: ((String, PassbookCategoryKey?) -> Unit)? = null,
    onAddCustomCategory: ((String) -> PassbookCustomCategoryCreateResult)? = null,
    onAddCustomCategoryWithVisuals: ((String, String, String, String) -> PassbookCustomCategoryCreateResult)? = null,
    onDeleteCustomCategory: ((String) -> Unit)? = null,
    onAddCategoryGroup: ((String, String, String) -> PassbookCategoryGroupSaveResult)? = null,
    onRenameCategoryGroup: ((String, String, String?, String?) -> PassbookCategoryGroupSaveResult)? = null,
    onDeleteCategoryGroup: ((String) -> Boolean)? = null,
    onSaveBudgetForKey: ((PassbookCategoryKey?, Long, Boolean) -> Unit)? = null,
    onSaveBudgetWithRollover: ((PassbookCategoryKey?, Long, Boolean, BudgetRolloverPolicy, String?) -> Unit)? = null,
    onSaveBudgetForScope: ((String, Long, Boolean, BudgetRolloverPolicy, String?) -> Unit)? = null,
    onSetBudgetWarningThreshold: ((String, Int?) -> Unit)? = null,
    loadHistoricalBudgetSpend: (() -> Map<String, PassbookMonthlySpendSnapshot>)? = null,
    loadRolloverHistory: (() -> RolloverHistoryResult)? = null,
    onClearBudgetForKey: ((PassbookCategoryKey?, Boolean) -> Unit)? = null,
    onClearBudgetForScope: ((String, Boolean) -> Unit)? = null,
    onSaveManualCashWithCategoryKey: ((ManualCashExpense, PassbookCategoryKey?) -> Unit)? = null,
    onSelectPeriodScope: ((PassbookPeriodScope) -> Unit)? = null,
    onPreviousPeriodClick: (() -> Unit)? = null,
    onNextPeriodClick: (() -> Unit)? = null,
    onSetAmountRangeFilter: ((Long?, Long?) -> Unit)? = null,
    onToggleMerchantFilter: ((String, String?) -> Unit)? = null,
    onToggleTrendMonthFilter: ((YearMonth) -> Unit)? = null,
    onToggleRecurringBillFilter: ((String, String?) -> Unit)? = null,
    onSaveTransactionSpendAnnotation: ((String, String, List<String>, Boolean, Long?) -> Unit)? = null,
    onSaveTransactionCategorySplitsAnnotation: (
        (String, String, List<String>, Boolean, Long?, List<TransactionCategorySplit>) -> Unit
    )? = null,
    onOpenBillReminder: (String) -> Unit = {},
    onLinkRefund: ((String, String, Long) -> Unit)? = null,
    onUnlinkRefund: ((String, String) -> Unit)? = null,
    onToggleCurrencyFilter: ((String) -> Unit)? = null,
    onToggleTagFilter: ((String) -> Unit)? = null,
    onTogglePaymentRailFilter: ((PaymentRail) -> Unit)? = null,
    onSetBudgetAlertNotificationsEnabled: ((Boolean) -> Unit)? = null,
    onSetFinancialMonthStartDay: ((Int) -> Unit)? = null,
    onSetRecurringCommitmentLifecycleState: ((String, PassbookCommitmentLifecycleState) -> Unit)? = null,
    onSetRecurringCommitmentRemainingInstallments: ((String, Int?) -> Unit)? = null,
    onSetRecurringCommitmentCadenceOverride: ((String, PassbookRecurringCadence?) -> Unit)? = null,
    onUpdateRecurringCommitmentOverride: ((String, PassbookCommitmentLifecycleState, Int?) -> Unit)? = null,
    onClearRecurringCommitmentOverride: ((String) -> Unit)? = null,
    selectedTab: PassbookTab? = null,
    onSelectTab: ((PassbookTab) -> Unit)? = null,
    unacknowledgedIntrusionCount: Int = 0,
    intrusionAuditEntries: List<PinIntrusionAuditEntry> = emptyList(),
    onDismissIntrusionAlert: () -> Unit = {},
    onClearIntrusionHistory: () -> Unit = {},
    formatIntrusionTimestamp: ((Long) -> String)? = null,
    onToggleActivitySelectionMode: (() -> Unit)? = null,
    onToggleTransactionSelection: ((String) -> Unit)? = null,
    onSelectAllVisibleActivity: (() -> Unit)? = null,
    onClearTransactionSelection: (() -> Unit)? = null,
    onBulkSetCategoryKeyOverride: ((Set<String>, PassbookCategoryKey?, String?) -> Unit)? = null,
    onBulkAddTags: ((Set<String>, List<String>) -> Unit)? = null,
    onBulkSetExcludedFromSpend: ((Set<String>, Boolean) -> Unit)? = null,
    onUndoBulkAction: ((PassbookBulkUndoAction) -> Unit)? = null,
    onDismissBulkActionFeedback: ((Long) -> Unit)? = null,
    onMergeDuplicateTransactions: ((String, String) -> Unit)? = null,
    onDismissDuplicatePair: ((String, String) -> Unit)? = null,
    onUnmergeDuplicateLink: ((String) -> Unit)? = null,
    onDismissDuplicateMergeError: ((Long) -> Unit)? = null,
    onApplyOverrideWithAmount: ((String, FinancialTransactionState, String?, Long?) -> Unit)? = null,
    onSelectActivityViewMode: ((PassbookActivityViewMode) -> Unit)? = null,
    onToggleCalendarDate: ((LocalDate) -> Unit)? = null,
    onClearCalendarDate: (() -> Unit)? = null,
    onNavigateCalendarMonth: ((Int) -> Unit)? = null,
    onCreateSavingsGoal: ((String, Long, Long?, String?, String) -> Unit)? = null,
    onUpdateSavingsGoal: ((String, String, Long, Long?, String?, String) -> Unit)? = null,
    onSetSavingsGoalArchived: ((String, Boolean) -> Unit)? = null,
    onDeleteSavingsGoal: ((String) -> Unit)? = null,
    onLogSavingsGoalContribution: ((String, Long, String?) -> Unit)? = null,
    onDeleteSavingsGoalContribution: ((String) -> Unit)? = null,
    onCreateIouEntry: ((String, PassbookIouDirection, Long, String?, Long?, String?, String) -> Unit)? = null,
    onUpdateIouEntry: ((String, String, PassbookIouDirection, Long, Long?, String?, String) -> Unit)? = null,
    onDeleteIouEntry: ((String) -> Unit)? = null,
    onRecordIouSettlement: ((String, Long, String?, String?) -> Unit)? = null,
    onDeleteIouSettlement: ((String) -> Unit)? = null,
    onSettleAllCounterpartyIous: ((String, String, String?) -> Unit)? = null,
    onDraftIouReminderSms: ((String) -> Unit)? = null,
    onShareIouSummary: ((String) -> ActivityLaunchResult)? = null,
    onSaveTransactionBillSplit: (
        (
            String,
            Long,
            PassbookSplitMode,
            String,
            List<PassbookSplitBatchParticipant>,
            String?,
            Set<String>,
        ) -> PassbookSplitBatchSaveResult
    )? = null,
    onClearTransactionBillSplit: ((String, Set<String>) -> PassbookSplitBatchSaveResult)? = null,
    onCreateManualAccount: ((String, PassbookManualAccountSide, PassbookManualAccountCategory, Long, String?) -> Unit)? = null,
    onUpdateManualAccount: ((String, String, PassbookManualAccountSide, PassbookManualAccountCategory, Long, String?) -> Unit)? = null,
    onSetManualAccountHidden: ((String, Boolean) -> Unit)? = null,
    onDeleteManualAccount: ((String) -> Unit)? = null,
    onOpenCsvImportSheet: (() -> Unit)? = null,
    onDismissCsvImportSheet: (() -> Unit)? = null,
    onLoadCsvForImport: ((String, () -> InputStream?) -> Unit)? = null,
    onUpdateCsvColumnMapping: ((CsvColumnMapping) -> Unit)? = null,
    onProceedToCsvImportPreview: (() -> Unit)? = null,
    onReturnToCsvColumnMapping: (() -> Unit)? = null,
    onToggleCsvDuplicateInclusion: ((Int, Boolean) -> Unit)? = null,
    onConfirmCsvImportCommit: (() -> Unit)? = null,
    onUndoCsvImportBatch: ((String) -> Unit)? = null,
    onExportCsvStarterTemplate: ((() -> OutputStream?) -> Unit)? = null,
    onExportCsvErrorReport: ((() -> OutputStream?) -> Unit)? = null,
    onDismissCsvImportFeedback: (() -> Unit)? = null,
    onSaveManualRecurringTemplate: ((ManualRecurringTemplate) -> Unit)? = null,
    onDeleteManualRecurringTemplate: ((String) -> Unit)? = null,
    onConfirmDueManualRecurringOccurrence: ((DueManualRecurringOccurrence) -> Unit)? = null,
    onConfirmEditedDueManualRecurringOccurrence: (
        (DueManualRecurringOccurrence, ManualCashExpense, PassbookCategoryKey?) -> Unit
    )? = null,
    onSkipDueManualRecurringOccurrence: ((DueManualRecurringOccurrence) -> Unit)? = null,
    onUndoSkipDueManualRecurringOccurrence: ((DueManualRecurringOccurrence) -> Unit)? = null,
    onSaveOfflineFxRate: ((String, Long) -> Unit)? = null,
    onRemoveOfflineFxRate: ((String) -> Unit)? = null,
    onSaveTransactionBilledInrOverride: ((String, Long?) -> Unit)? = null,
    onSaveMerchantRule: (
        (
            pattern: String,
            matchMode: PassbookMerchantRuleMatchMode,
            categoryKey: PassbookCategoryKey,
            replacingPattern: String?,
            replacingMatchMode: PassbookMerchantRuleMatchMode?,
        ) -> PassbookMerchantRuleSaveResult
    )? = null,
    onDeleteMerchantRule: ((String, PassbookMerchantRuleMatchMode) -> Boolean)? = null,
    onApplyMerchantRuleRetroactively: ((String, PassbookMerchantRuleMatchMode, PassbookCategoryKey) -> Int)? = null,
    onSaveMultiActionMerchantRule: (
        (
            pattern: String,
            matchMode: PassbookMerchantRuleMatchMode,
            actions: PassbookMerchantRuleActions,
            replacingPattern: String?,
            replacingMatchMode: PassbookMerchantRuleMatchMode?,
        ) -> PassbookMerchantRuleSaveResult
    )? = null,
    onApplyMultiActionMerchantRuleRetroactively: (
        (
            pattern: String,
            matchMode: PassbookMerchantRuleMatchMode,
            actions: PassbookMerchantRuleActions,
        ) -> Int
    )? = null,
    onLoadAccountHistoryTransactions: (suspend (String) -> List<FinancialTransaction>)? = null,
    openManualCashEditorRequested: Boolean = false,
    onOpenManualCashEditorConsumed: () -> Unit = {},
) {
    FlagSecureScreenEffect(enabled = true)
    val savedFilterPresetController = rememberPassbookSavedFilterPresetUiController(state.isFinanceLocked)
    val context = LocalContext.current
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var showBulkCategorySheet by rememberSaveable { mutableStateOf(false) }
    var showBulkTagSheet by rememberSaveable { mutableStateOf(false) }
    var dismissedDuplicateBannerPairKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var localSelectedTransactionIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var localSelectionModeActive by rememberSaveable { mutableStateOf(false) }
    var localBulkFeedback by remember { mutableStateOf<PassbookBulkActionFeedback?>(null) }
    var localBulkFeedbackSeq by remember { mutableLongStateOf(0L) }
    var localFilteredDismissedBudgetAlerts by remember {
        mutableStateOf<Set<FilteredBudgetAlertDismissalKey>>(emptySet())
    }
    val effectiveOnSetCategoryOverride: (String, PassbookExpenseCategory?) -> Unit =
        onSetCategoryOverride ?: { txnId, category ->
            PassbookCategoryOverrideStoreRegistry.getOrCreate(context).setCategoryOverride(txnId, category)
        }
    val effectiveOnSetCategoryKeyOverride: (String, PassbookCategoryKey?) -> Unit =
        onSetCategoryKeyOverride ?: { txnId, categoryKey ->
            PassbookCategoryOverrideStoreRegistry.getOrCreate(context).setCategoryKeyOverride(txnId, categoryKey)
        }
    val effectiveOnSetMerchantCategoryRule: (String, PassbookCategoryKey?) -> Unit =
        onSetMerchantCategoryRule ?: { merchantNormalized, categoryKey ->
            PassbookCustomCategoryStoreRegistry
                .getOrCreate(context)
                .setMerchantCategoryRule(merchantNormalized, categoryKey)
        }
    val effectiveOnAddCustomCategory: (String) -> PassbookCustomCategoryCreateResult =
        onAddCustomCategory ?: { label ->
            PassbookCustomCategoryStoreRegistry.getOrCreate(context).addCustomCategory(label)
        }
    val effectiveOnAddCustomCategoryWithVisuals: (String, String, String, String) -> PassbookCustomCategoryCreateResult =
        onAddCustomCategoryWithVisuals
            ?: onAddCustomCategory?.let { legacyAdd -> { label, _, _, _ -> legacyAdd(label) } }
            ?: { label, groupId, iconKey, colorToken ->
                PassbookCustomCategoryStoreRegistry
                    .getOrCreate(context)
                    .addCustomCategory(label, groupId, iconKey, colorToken)
            }
    val effectiveOnAddCategoryGroup: (String, String, String) -> PassbookCategoryGroupSaveResult =
        onAddCategoryGroup ?: { label, iconKey, colorToken ->
            PassbookCustomCategoryStoreRegistry
                .getOrCreate(context)
                .addCategoryGroup(label, iconKey, colorToken)
        }
    val effectiveOnRenameCategoryGroup: (String, String, String?, String?) -> PassbookCategoryGroupSaveResult =
        onRenameCategoryGroup ?: { groupId, label, iconKey, colorToken ->
            PassbookCustomCategoryStoreRegistry
                .getOrCreate(context)
                .renameCategoryGroup(groupId, label, iconKey, colorToken)
        }
    val effectiveOnDeleteCategoryGroup: (String) -> Boolean =
        onDeleteCategoryGroup ?: { groupId ->
            PassbookCustomCategoryStoreRegistry
                .getOrCreate(context)
                .deleteCategoryGroup(groupId)
        }
    val effectiveOnDeleteCustomCategory: (String) -> Unit =
        onDeleteCustomCategory ?: { categoryId ->
            val deletedKey = PassbookCategoryKey.custom(categoryId)
            PassbookCustomCategoryStoreRegistry.getOrCreate(context).deleteCustomCategory(categoryId)
            PassbookCategoryOverrideStoreRegistry.getOrCreate(context).clearCategoryKeyOverridesForCategory(deletedKey)
            PassbookBudgetStoreRegistry.getOrCreate(context).clearBudgetsForScope(
                PassbookMonthlyBudgetEntity.categoryScopeKey(deletedKey.rawKey),
            )
        }
    val activeYearMonth = state.selectedYearMonth?.toString().orEmpty()
    val effectiveOnSaveBudget: (PassbookExpenseCategory?, Long, Boolean) -> Unit =
        onSaveBudget ?: { category, limitPaise, monthOnly ->
            val scopeKey =
                category?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.name) }
                    ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
            val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            PassbookBudgetStoreRegistry.getOrCreate(context).setBudget(scopeKey, ym, limitPaise)
            if (onDismissBudgetAlert == null && localFilteredDismissedBudgetAlerts.isNotEmpty()) {
                localFilteredDismissedBudgetAlerts =
                    localFilteredDismissedBudgetAlerts.filterNot { it.scopeKey == scopeKey && it.yearMonth == ym }.toSet()
            }
        }
    val effectiveOnClearBudget: (PassbookExpenseCategory?, Boolean) -> Unit =
        onClearBudget ?: { category, monthOnly ->
            val scopeKey =
                category?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.name) }
                    ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
            val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            PassbookBudgetStoreRegistry.getOrCreate(context).clearBudget(scopeKey, ym)
            if (onDismissBudgetAlert == null && localFilteredDismissedBudgetAlerts.isNotEmpty()) {
                localFilteredDismissedBudgetAlerts =
                    localFilteredDismissedBudgetAlerts.filterNot { it.scopeKey == scopeKey && it.yearMonth == ym }.toSet()
            }
        }
    val effectiveOnSaveBudgetForKey: (PassbookCategoryKey?, Long, Boolean) -> Unit =
        onSaveBudgetForKey ?: { categoryKey, limitPaise, monthOnly ->
            if (categoryKey == null || categoryKey.builtInOrNull != null) {
                effectiveOnSaveBudget(categoryKey?.builtInOrNull, limitPaise, monthOnly)
            } else {
                val scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(categoryKey.rawKey)
                val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                PassbookBudgetStoreRegistry.getOrCreate(context).setBudget(scopeKey, ym, limitPaise)
                if (onDismissBudgetAlert == null && localFilteredDismissedBudgetAlerts.isNotEmpty()) {
                    localFilteredDismissedBudgetAlerts =
                        localFilteredDismissedBudgetAlerts
                            .filterNot { it.scopeKey == scopeKey && it.yearMonth == ym }
                            .toSet()
                }
            }
        }
    val effectiveOnSaveBudgetWithRollover: (PassbookCategoryKey?, Long, Boolean, BudgetRolloverPolicy, String?) -> Unit =
        onSaveBudgetWithRollover ?: { categoryKey, limitPaise, monthOnly, rolloverPolicy, rolloverStartYearMonth ->
            val isBuiltInOrOverall = categoryKey == null || categoryKey.builtInOrNull != null
            if (!rolloverPolicy.isEnabled && onSaveBudgetForKey != null) {
                onSaveBudgetForKey(categoryKey, limitPaise, monthOnly)
            } else if (!rolloverPolicy.isEnabled && onSaveBudget != null && isBuiltInOrOverall) {
                onSaveBudget(categoryKey?.builtInOrNull, limitPaise, monthOnly)
            } else {
                val scopeKey =
                    categoryKey?.let { PassbookMonthlyBudgetEntity.categoryScopeKey(it.rawKey) }
                        ?: PassbookMonthlyBudgetEntity.SCOPE_OVERALL
                val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                PassbookBudgetStoreRegistry.getOrCreate(context).setBudget(
                    scopeKey = scopeKey,
                    yearMonth = ym,
                    limitPaise = limitPaise,
                    rolloverPolicy = rolloverPolicy,
                    rolloverStartYearMonth = rolloverStartYearMonth,
                )
                if (onDismissBudgetAlert == null && localFilteredDismissedBudgetAlerts.isNotEmpty()) {
                    localFilteredDismissedBudgetAlerts =
                        localFilteredDismissedBudgetAlerts
                            .filterNot { it.scopeKey == scopeKey && it.yearMonth == ym }
                            .toSet()
                }
            }
        }
    val effectiveOnSaveBudgetForScope: (String, Long, Boolean, BudgetRolloverPolicy, String?) -> Unit =
        onSaveBudgetForScope ?: { scopeKey, limitPaise, monthOnly, rolloverPolicy, rolloverStartYearMonth ->
            val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            PassbookBudgetStoreRegistry.getOrCreate(context).setBudget(
                scopeKey = scopeKey,
                yearMonth = ym,
                limitPaise = limitPaise,
                rolloverPolicy = rolloverPolicy,
                rolloverStartYearMonth = rolloverStartYearMonth,
            )
            if (onDismissBudgetAlert == null && localFilteredDismissedBudgetAlerts.isNotEmpty()) {
                localFilteredDismissedBudgetAlerts =
                    localFilteredDismissedBudgetAlerts
                        .filterNot { it.scopeKey == scopeKey && it.yearMonth == ym }
                        .toSet()
            }
        }
    val effectiveOnSetBudgetWarningThreshold: (String, Int?) -> Unit =
        onSetBudgetWarningThreshold ?: { scopeKey, thresholdPercent ->
            PassbookBudgetStoreRegistry.getOrCreate(context).setWarningThresholdPercent(scopeKey, thresholdPercent)
        }
    val effectiveOnClearBudgetForKey: (PassbookCategoryKey?, Boolean) -> Unit =
        onClearBudgetForKey ?: { categoryKey, monthOnly ->
            if (categoryKey == null || categoryKey.builtInOrNull != null) {
                effectiveOnClearBudget(categoryKey?.builtInOrNull, monthOnly)
            } else {
                val scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(categoryKey.rawKey)
                val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                PassbookBudgetStoreRegistry.getOrCreate(context).clearBudget(scopeKey, ym)
                if (onDismissBudgetAlert == null && localFilteredDismissedBudgetAlerts.isNotEmpty()) {
                    localFilteredDismissedBudgetAlerts =
                        localFilteredDismissedBudgetAlerts
                            .filterNot { it.scopeKey == scopeKey && it.yearMonth == ym }
                            .toSet()
                }
            }
        }
    val effectiveOnClearBudgetForScope: (String, Boolean) -> Unit =
        onClearBudgetForScope ?: { scopeKey, monthOnly ->
            val ym = if (monthOnly) activeYearMonth else PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            PassbookBudgetStoreRegistry.getOrCreate(context).clearBudget(scopeKey, ym)
            if (onDismissBudgetAlert == null && localFilteredDismissedBudgetAlerts.isNotEmpty()) {
                localFilteredDismissedBudgetAlerts =
                    localFilteredDismissedBudgetAlerts
                        .filterNot { it.scopeKey == scopeKey && it.yearMonth == ym }
                        .toSet()
            }
        }
    val effectiveOnDismissBudgetAlert: (String, String, BudgetAlertLevel) -> Unit =
        onDismissBudgetAlert ?: { scopeKey, yearMonth, level ->
            val resolvedDismissedYearMonth =
                yearMonth.takeIf { it.isNotBlank() } ?: activeYearMonth.takeIf { it.isNotBlank() }
            val activeAccountId = state.selectedAccountId
            if (activeAccountId != null) {
                localFilteredDismissedBudgetAlerts =
                    localFilteredDismissedBudgetAlerts +
                    FilteredBudgetAlertDismissalKey(
                        accountId = activeAccountId,
                        scopeKey = scopeKey,
                        yearMonth = yearMonth,
                        alertLevel = level,
                        dismissedYearMonth = resolvedDismissedYearMonth.orEmpty(),
                    )
            } else {
                PassbookBudgetStoreRegistry.getOrCreate(context).dismissAlert(
                    scopeKey = scopeKey,
                    yearMonth = yearMonth,
                    level = level,
                    dismissedYearMonth = resolvedDismissedYearMonth,
                )
            }
        }
    val effectiveOnSetBudgetAlertNotificationsEnabled: (Boolean) -> Unit =
        onSetBudgetAlertNotificationsEnabled ?: { enabled ->
            PassbookBudgetStoreRegistry.getOrCreate(context).setBudgetAlertNotificationsEnabled(enabled)
        }
    val effectiveOnSetRecurringLifecycleState: (String, PassbookCommitmentLifecycleState) -> Unit =
        onSetRecurringCommitmentLifecycleState ?: { merchantKey, lifecycleState ->
            PassbookRecurringCommitmentStoreRegistry
                .getOrCreate(context)
                .setLifecycleState(merchantKey, lifecycleState)
        }
    val effectiveOnSetRecurringRemainingInstallments: (String, Int?) -> Unit =
        onSetRecurringCommitmentRemainingInstallments ?: { merchantKey, remaining ->
            PassbookRecurringCommitmentStoreRegistry
                .getOrCreate(context)
                .setRemainingInstallments(merchantKey, remaining)
        }
    val effectiveOnSetRecurringCadenceOverride: (String, PassbookRecurringCadence?) -> Unit =
        onSetRecurringCommitmentCadenceOverride ?: { merchantKey, cadenceOverride ->
            PassbookRecurringCommitmentStoreRegistry
                .getOrCreate(context)
                .setCadenceOverride(merchantKey, cadenceOverride)
        }
    val hasCustomRecurringCallback =
        listOf<Any?>(
            onUpdateRecurringCommitmentOverride,
            onSetRecurringCommitmentLifecycleState,
            onSetRecurringCommitmentRemainingInstallments,
            onSetRecurringCommitmentCadenceOverride,
        ).any { it != null }
    val effectiveOnUpdateRecurringCommitmentOverride:
        (String, PassbookCommitmentLifecycleState, Int?, PassbookRecurringCadence?) -> Unit =
        if (hasCustomRecurringCallback) {
            { merchantKey, lifecycleState, remaining, cadenceOverride ->
                if (onUpdateRecurringCommitmentOverride != null) {
                    onUpdateRecurringCommitmentOverride(merchantKey, lifecycleState, remaining)
                } else {
                    effectiveOnSetRecurringLifecycleState(merchantKey, lifecycleState)
                    effectiveOnSetRecurringRemainingInstallments(merchantKey, remaining)
                }
                effectiveOnSetRecurringCadenceOverride(merchantKey, cadenceOverride)
            }
        } else {
            { merchantKey, lifecycleState, remaining, cadenceOverride ->
                PassbookRecurringCommitmentStoreRegistry
                    .getOrCreate(context)
                    .updateCommitmentOverride(merchantKey, lifecycleState, remaining, cadenceOverride)
            }
        }
    val effectiveOnClearRecurringOverride: (String) -> Unit =
        onClearRecurringCommitmentOverride ?: { merchantKey ->
            PassbookRecurringCommitmentStoreRegistry
                .getOrCreate(context)
                .clearOverride(merchantKey)
        }
    val effectiveOnSaveManualRecurringTemplate: (ManualRecurringTemplate) -> Unit =
        onSaveManualRecurringTemplate ?: { template ->
            PassbookManualRecurringStoreRegistry.getOrCreate(context).upsertTemplate(template)
        }
    val effectiveOnDeleteManualRecurringTemplate: (String) -> Unit =
        onDeleteManualRecurringTemplate ?: { templateId ->
            PassbookManualRecurringStoreRegistry.getOrCreate(context).deleteTemplate(templateId)
        }
    val effectiveOnConfirmDueManualRecurringOccurrence: (DueManualRecurringOccurrence) -> Unit =
        onConfirmDueManualRecurringOccurrence ?: { due ->
            val expense =
                PassbookManualRecurringScheduleEngine.buildManualCashExpenseForOccurrence(
                    template = due.template,
                    dueDate = due.dueDate,
                )
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).upsertManualCashExpense(expense)
            PassbookManualRecurringStoreRegistry.getOrCreate(context).recordOccurrenceProcessed(
                ProcessedManualRecurringEntry(
                    templateId = due.template.id,
                    dueDate = due.dueDate,
                    status = PassbookManualRecurringOccurrenceStatus.POSTED,
                    postedExpenseId = expense.id,
                ),
            )
        }
    val effectiveOnConfirmEditedDueManualRecurringOccurrence:
        (DueManualRecurringOccurrence, ManualCashExpense, PassbookCategoryKey?) -> Unit =
        onConfirmEditedDueManualRecurringOccurrence ?: { due, editedExpense, categoryKey ->
            val nowMillis = state.referenceTimeMillis
            val deterministicId =
                PassbookManualRecurringScheduleEngine.deterministicExpenseId(
                    templateId = due.template.id,
                    dueDate = due.dueDate,
                )
            val expenseToSave = editedExpense.copy(id = deterministicId, updatedAtEpochMillis = nowMillis)
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).upsertManualCashExpense(
                expenseToSave.copy(category = categoryKey?.builtInOrNull),
            )
            if (categoryKey != null && categoryKey.isCustom) {
                PassbookCategoryOverrideStoreRegistry
                    .getOrCreate(context)
                    .setCategoryKeyOverride(deterministicId, categoryKey)
            }
            PassbookManualRecurringStoreRegistry.getOrCreate(context).recordOccurrenceProcessed(
                ProcessedManualRecurringEntry(
                    templateId = due.template.id,
                    dueDate = due.dueDate,
                    status = PassbookManualRecurringOccurrenceStatus.POSTED,
                    postedExpenseId = deterministicId,
                ),
            )
        }
    val effectiveOnSkipDueManualRecurringOccurrence: (DueManualRecurringOccurrence) -> Unit =
        onSkipDueManualRecurringOccurrence ?: { due ->
            PassbookManualRecurringStoreRegistry.getOrCreate(context).recordOccurrenceProcessed(
                ProcessedManualRecurringEntry(
                    templateId = due.template.id,
                    dueDate = due.dueDate,
                    status = PassbookManualRecurringOccurrenceStatus.SKIPPED,
                    postedExpenseId = null,
                ),
            )
        }
    val effectiveOnUndoSkipDueManualRecurringOccurrence: (DueManualRecurringOccurrence) -> Unit =
        onUndoSkipDueManualRecurringOccurrence ?: { due ->
            if (!state.isFinanceLocked) {
                PassbookManualRecurringStoreRegistry.getOrCreate(context).unskipOccurrence(
                    templateId = due.template.id,
                    dueDate = due.dueDate,
                )
            }
        }
    val effectiveOnSaveManualCashExpense: (ManualCashExpense) -> Unit =
        onSaveManualCashExpense ?: { expense ->
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).upsertManualCashExpense(expense)
        }
    val effectiveOnSaveManualCashWithCategoryKey: (ManualCashExpense, PassbookCategoryKey?) -> Unit =
        onSaveManualCashWithCategoryKey ?: { expense, categoryKey ->
            val normalizedId =
                expense.id.trim().let { rawId ->
                    when {
                        rawId.isEmpty() -> "$MANUAL_CASH_ID_PREFIX${java.util.UUID.randomUUID()}"
                        rawId.startsWith(MANUAL_CASH_ID_PREFIX) -> rawId
                        else -> "$MANUAL_CASH_ID_PREFIX$rawId"
                    }
                }
            val normalizedExpense = expense.copy(id = normalizedId)
            if (categoryKey != null && categoryKey.isCustom) {
                effectiveOnSaveManualCashExpense(normalizedExpense.copy(category = null))
                effectiveOnSetCategoryKeyOverride(normalizedId, categoryKey)
            } else {
                effectiveOnSetCategoryKeyOverride(normalizedId, null)
                effectiveOnSaveManualCashExpense(normalizedExpense.copy(category = categoryKey?.builtInOrNull))
            }
        }
    val effectiveOnDeleteManualCashExpense: (String) -> Unit =
        onDeleteManualCashExpense ?: { expenseId ->
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).deleteManualCashExpense(expenseId)
        }
    val effectiveOnSaveTransactionAnnotation: (String, String, List<String>) -> Unit =
        onSaveTransactionAnnotation ?: { txnId, note, tags ->
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).setAnnotation(txnId, note, tags)
        }
    val effectiveOnSaveTransactionSpendAnnotation: (String, String, List<String>, Boolean, Long?) -> Unit =
        onSaveTransactionSpendAnnotation ?: { txnId, note, tags, excludedFromSpend, personalSharePaise ->
            if (onSaveTransactionAnnotation != null && !excludedFromSpend && personalSharePaise == null) {
                onSaveTransactionAnnotation(txnId, note, tags)
            } else {
                PassbookLocalMetadataStoreRegistry
                    .getOrCreate(context)
                    .setAnnotation(
                        transactionId = txnId,
                        note = note,
                        tags = tags,
                        excludedFromSpend = excludedFromSpend,
                        personalSharePaise = personalSharePaise,
                    )
                if (onSaveTransactionAnnotation != null) {
                    onSaveTransactionAnnotation(txnId, note, tags)
                }
            }
        }
    val effectiveOnSaveTransactionCategorySplitsAnnotation: (
        String,
        String,
        List<String>,
        Boolean,
        Long?,
        List<TransactionCategorySplit>,
    ) -> Unit =
        onSaveTransactionCategorySplitsAnnotation ?: {
            txnId,
            note,
            tags,
            excludedFromSpend,
            personalSharePaise,
            categorySplits,
            ->
            val canUseLegacyAnnotationCallback =
                categorySplits.isEmpty() && !excludedFromSpend && personalSharePaise == null
            if (categorySplits.isEmpty() && onSaveTransactionSpendAnnotation != null) {
                onSaveTransactionSpendAnnotation(txnId, note, tags, excludedFromSpend, personalSharePaise)
            } else if (canUseLegacyAnnotationCallback && onSaveTransactionAnnotation != null) {
                onSaveTransactionAnnotation(txnId, note, tags)
            } else {
                PassbookLocalMetadataStoreRegistry
                    .getOrCreate(context)
                    .setAnnotation(
                        transactionId = txnId,
                        note = note,
                        tags = tags,
                        excludedFromSpend = excludedFromSpend,
                        personalSharePaise = personalSharePaise,
                        categorySplits = categorySplits,
                    )
                if (onSaveTransactionSpendAnnotation != null) {
                    onSaveTransactionSpendAnnotation(txnId, note, tags, excludedFromSpend, personalSharePaise)
                } else if (onSaveTransactionAnnotation != null) {
                    onSaveTransactionAnnotation(txnId, note, tags)
                }
            }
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
    val effectiveOnSetCreditCardConfig: (String, Long?, Int?) -> Unit =
        onSetCreditCardConfig ?: { _, _, _ -> }
    val effectiveOnSetCashWalletOpeningBalance: (Long, Long) -> Unit =
        onSetCashWalletOpeningBalance ?: { openingBalancePaise, effectiveDateEpochMillis ->
            PassbookLocalMetadataStoreRegistry
                .getOrCreate(context)
                .setCashWalletOpeningBalance(
                    openingBalancePaise = openingBalancePaise,
                    effectiveDateEpochMillis = effectiveDateEpochMillis,
                )
        }
    val effectiveOnClearCashWalletOpeningBalance: () -> Unit =
        onClearCashWalletOpeningBalance ?: {
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).clearCashWalletOpeningBalance()
        }
    val effectiveOnLinkRefund: (String, String, Long) -> Unit =
        onLinkRefund ?: { refundTxnId, debitTxnId, appliedAmountPaise ->
            PassbookLocalMetadataStoreRegistry
                .getOrCreate(context)
                .linkRefund(
                    refundTransactionId = refundTxnId,
                    debitTransactionId = debitTxnId,
                    appliedAmountPaise = appliedAmountPaise,
                )
        }
    val effectiveOnUnlinkRefund: (String, String) -> Unit =
        onUnlinkRefund ?: { refundTxnId, debitTxnId ->
            PassbookLocalMetadataStoreRegistry
                .getOrCreate(context)
                .unlinkRefund(
                    refundTransactionId = refundTxnId,
                    debitTransactionId = debitTxnId,
                )
        }
    val effectiveOnSaveOfflineFxRate: (String, Long) -> Unit =
        onSaveOfflineFxRate ?: { currencyCode, rateMicroInrPerUnit ->
            PassbookLocalMetadataStoreRegistry
                .getOrCreate(context)
                .setOfflineFxRate(
                    currencyCode = currencyCode,
                    rateMicroInrPerUnit = rateMicroInrPerUnit,
                )
        }
    val effectiveOnRemoveOfflineFxRate: (String) -> Unit =
        onRemoveOfflineFxRate ?: { currencyCode ->
            PassbookLocalMetadataStoreRegistry
                .getOrCreate(context)
                .removeOfflineFxRate(currencyCode = currencyCode)
        }
    val effectiveOnSaveTransactionBilledInrOverride: (String, Long?) -> Unit =
        onSaveTransactionBilledInrOverride ?: { txnId, billedInrOverridePaise ->
            PassbookLocalMetadataStoreRegistry
                .getOrCreate(context)
                .setBilledInrOverride(
                    transactionId = txnId,
                    billedInrOverridePaise = billedInrOverridePaise,
                )
        }
    var showBudgetEditor by remember { mutableStateOf(false) }
    var budgetEditorInitialCategoryKey by remember { mutableStateOf<PassbookCategoryKey?>(null) }
    var budgetEditorInitialMerchantKey by remember { mutableStateOf<String?>(null) }
    var budgetEditorInitialMerchantDisplayName by remember { mutableStateOf<String?>(null) }
    var showManualCashEditor by remember { mutableStateOf(false) }
    var editingManualCashExpense by remember { mutableStateOf<ManualCashExpense?>(null) }
    var duplicateManualCashDraft by remember { mutableStateOf<ManualCashExpense?>(null) }
    var duplicateManualCashCategoryKey by remember { mutableStateOf<PassbookCategoryKey?>(null) }
    val latestOpenManualCashEditorRequested by rememberUpdatedState(openManualCashEditorRequested)
    val latestOnOpenManualCashEditorConsumed by rememberUpdatedState(onOpenManualCashEditorConsumed)
    LaunchedEffect(openManualCashEditorRequested, state.isFinanceLocked) {
        if (openManualCashEditorRequested && !state.isFinanceLocked) {
            editingManualCashExpense = null
            duplicateManualCashDraft = null
            duplicateManualCashCategoryKey = null
            showManualCashEditor = true
            latestOnOpenManualCashEditorConsumed()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (latestOpenManualCashEditorRequested) {
                latestOnOpenManualCashEditorConsumed()
            }
        }
    }
    var pendingDeleteManualCashExpense by remember { mutableStateOf<ManualCashExpense?>(null) }
    var showManageAccountsSheet by remember { mutableStateOf(false) }
    val accountsFxModalState = rememberPassbookAccountsFxModalState(isFinanceLocked = state.isFinanceLocked)
    var openManageAccountsInCashEditMode by remember { mutableStateOf(false) }
    var openManageAccountsInManualAddMode by remember { mutableStateOf(false) }
    var openManageAccountsInitialSide by remember { mutableStateOf(PassbookManualAccountSide.ASSET) }
    var openManageAccountsEditManualAccountId by remember { mutableStateOf<String?>(null) }
    var showDebtPayoffPlannerSheet by remember { mutableStateOf(false) }
    var debtPlannerDraftState by remember { mutableStateOf(PassbookDebtPlannerDraftState()) }
    var returnToDebtPlannerOnManageAccountsDismiss by remember { mutableStateOf(false) }
    var showMerchantRulesSheet by remember { mutableStateOf(false) }
    var merchantRulesInitialPattern by remember { mutableStateOf("") }
    var historySheetAccountId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.isFinanceLocked) {
        if (state.isFinanceLocked) {
            showManualCashEditor = false
            editingManualCashExpense = null
            duplicateManualCashDraft = null
            duplicateManualCashCategoryKey = null
            showMerchantRulesSheet = false
            merchantRulesInitialPattern = ""
            historySheetAccountId = null
        }
    }
    var showLocalExportDialog by remember { mutableStateOf(false) }
    var pendingCsvScopeName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportFormatName by rememberSaveable { mutableStateOf<String?>(null) }
    var localCsvExportFeedbackKey by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.isFinanceLocked) {
        if (state.isFinanceLocked) {
            showLocalExportDialog = false
            pendingCsvScopeName = null
            pendingExportFormatName = null
            localCsvExportFeedbackKey = null
        }
    }
    var showCustomRangeDialog by remember { mutableStateOf(false) }
    var showAmountFilterDialog by remember { mutableStateOf(false) }
    var localFinancialMonthStartDay by remember(state.financialMonthStartDay) { mutableStateOf<Int?>(null) }
    var showFinancialMonthStartDayDialog by remember { mutableStateOf(false) }
    var managingRecurringCommitment by remember { mutableStateOf<PassbookRecurringBillItem?>(null) }
    var showManualRecurringSheet by remember { mutableStateOf(false) }
    var editingManualRecurringTemplate by remember { mutableStateOf<ManualRecurringTemplate?>(null) }
    var editingDueManualOccurrence by remember { mutableStateOf<DueManualRecurringOccurrence?>(null) }
    var showSavingsGoalEditor by remember { mutableStateOf(false) }
    var editingSavingsGoal by remember { mutableStateOf<PassbookSavingsGoal?>(null) }
    var contributingGoalId by remember { mutableStateOf<String?>(null) }
    val effectiveOnSetSavingsGoalArchived: (String, Boolean) -> Unit =
        onSetSavingsGoalArchived ?: { goalId, archived ->
            PassbookSavingsGoalStoreRegistry.getOrCreate(context).setGoalArchived(goalId, archived)
        }
    val effectiveOnDeleteSavingsGoal: (String) -> Unit =
        onDeleteSavingsGoal ?: { goalId ->
            PassbookSavingsGoalStoreRegistry.getOrCreate(context).deleteGoal(goalId)
        }
    val effectiveOnLogSavingsGoalContribution: (String, Long, String?) -> Unit =
        onLogSavingsGoalContribution ?: { goalId, amountPaise, note ->
            PassbookSavingsGoalStoreRegistry.getOrCreate(context).logContribution(
                goalId = goalId,
                amountPaise = amountPaise,
                note = note,
            )
        }
    val effectiveOnDeleteSavingsGoalContribution: (String) -> Unit =
        onDeleteSavingsGoalContribution ?: { contributionId ->
            PassbookSavingsGoalStoreRegistry.getOrCreate(context).deleteContribution(contributionId)
        }
    var showIouEditor by remember { mutableStateOf(false) }
    var editingIouEntry by remember { mutableStateOf<PassbookIouEntry?>(null) }
    var iouEditorSourceTransaction by remember { mutableStateOf<FinancialTransaction?>(null) }
    var splitBillSourceTransaction by remember { mutableStateOf<FinancialTransaction?>(null) }
    var activeIouSheet by remember { mutableStateOf<PassbookIouSheetState?>(null) }
    val effectiveOnCreateIouEntry: (String, PassbookIouDirection, Long, String?, Long?, String?, String) -> Unit =
        onCreateIouEntry ?: { counterpartyName, direction, principalPaise, sourceTransactionId, dueDateMillis, note, currencyCode ->
            PassbookIouStoreRegistry.getOrCreate(context).createEntry(
                counterpartyName = counterpartyName,
                direction = direction,
                principalAmountPaise = principalPaise,
                currencyCode = currencyCode,
                sourceTransactionId = sourceTransactionId,
                dueDateEpochMillis = dueDateMillis,
                note = note,
            )
        }
    val effectiveOnUpdateIouEntry: (String, String, PassbookIouDirection, Long, Long?, String?, String) -> Unit =
        onUpdateIouEntry ?: { iouId, counterpartyName, direction, principalPaise, dueDateMillis, note, currencyCode ->
            PassbookIouStoreRegistry.getOrCreate(context).updateEntry(
                iouId = iouId,
                counterpartyName = counterpartyName,
                direction = direction,
                principalAmountPaise = principalPaise,
                currencyCode = currencyCode,
                dueDateEpochMillis = dueDateMillis,
                note = note,
            )
        }
    val effectiveOnDeleteIouEntry: (String) -> Unit =
        onDeleteIouEntry ?: { iouId ->
            PassbookIouStoreRegistry.getOrCreate(context).deleteEntry(iouId)
        }
    val effectiveOnSetManualAccountHidden: (String, Boolean) -> Unit =
        onSetManualAccountHidden ?: { accountId, hidden ->
            PassbookNetWorthStoreRegistry.getOrCreate(context).setManualAccountHidden(accountId, hidden)
        }
    val effectiveOnDeleteManualAccount: (String) -> Unit =
        onDeleteManualAccount ?: { accountId ->
            PassbookNetWorthStoreRegistry.getOrCreate(context).deleteManualAccount(accountId)
        }
    val effectiveOnRecordIouSettlement: (String, Long, String?, String?) -> Unit =
        onRecordIouSettlement ?: { iouId, amountPaise, repaymentTransactionId, note ->
            val linkedCurrencyCode =
                repaymentTransactionId?.let { txId ->
                    state.summary.allTransactions
                        .firstOrNull { it.id == txId }
                        ?.currencyCode
                }
            PassbookIouStoreRegistry.getOrCreate(context).recordSettlement(
                iouId = iouId,
                amountPaise = amountPaise,
                repaymentTransactionId = repaymentTransactionId,
                note = note,
                repaymentCurrencyCode = linkedCurrencyCode,
            )
        }
    val effectiveOnDeleteIouSettlement: (String) -> Unit =
        onDeleteIouSettlement ?: { settlementId ->
            PassbookIouStoreRegistry.getOrCreate(context).deleteSettlement(settlementId)
        }
    val effectiveOnSettleAllCounterpartyIous: (String, String, String?) -> Unit =
        onSettleAllCounterpartyIous ?: { normalizedCounterpartyKey, currencyCode, note ->
            PassbookIouStoreRegistry.getOrCreate(context).settleAllForCounterparty(
                normalizedCounterpartyKey = normalizedCounterpartyKey,
                currencyCode = currencyCode,
                note = note,
            )
        }
    val effectiveOnSaveTransactionBillSplit: (
        String,
        Long,
        PassbookSplitMode,
        String,
        List<PassbookSplitBatchParticipant>,
        String?,
        Set<String>,
    ) -> PassbookSplitBatchSaveResult =
        onSaveTransactionBillSplit
            ?: { transactionId, transactionAmountPaise, splitMode, currencyCode, participants, note, allowDeleteSettledIouIds ->
                val result =
                    PassbookIouStoreRegistry.getOrCreate(context).saveSplitBatch(
                        sourceTransactionId = transactionId,
                        splitMode = splitMode,
                        currencyCode = currencyCode,
                        participants = participants,
                        note = note,
                        allowDeleteSettledIouIds = allowDeleteSettledIouIds,
                    )
                if (result is PassbookSplitBatchSaveResult.Saved) {
                    val selfSharePaise =
                        PassbookBillSplitCalculator.computeSelfSharePaise(
                            totalAmountPaise = transactionAmountPaise,
                            counterpartyEntries = result.entries,
                        )
                    val existingAnnotation = PassbookLocalMetadataStoreRegistry.getOrCreate(context).annotations.value[transactionId]
                    val excludedFromSpend = selfSharePaise <= 0L
                    val nextPersonalSharePaise =
                        if (excludedFromSpend || selfSharePaise >= transactionAmountPaise) {
                            null
                        } else {
                            selfSharePaise
                        }
                    val linkedRefundPaise =
                        state.refundLinks
                            .filter { it.debitTransactionId == transactionId && it.appliedAmountPaise > 0L }
                            .sumOf { it.appliedAmountPaise }
                    val targetEffectiveSpendPaise =
                        computeTargetEffectiveSpendPaise(
                            transactionAmountPaise = transactionAmountPaise,
                            excludedFromSpend = excludedFromSpend,
                            personalSharePaise = nextPersonalSharePaise,
                            linkedRefundPaise = linkedRefundPaise,
                        )
                    val reconciledCategorySplits =
                        reconcileCategorySplitsForEffectiveSpend(
                            existingCategorySplits = existingAnnotation?.categorySplits.orEmpty(),
                            targetEffectiveSpendPaise = targetEffectiveSpendPaise,
                        ).categorySplits
                    effectiveOnSaveTransactionCategorySplitsAnnotation(
                        transactionId,
                        existingAnnotation?.note.orEmpty(),
                        existingAnnotation?.tags.orEmpty(),
                        excludedFromSpend,
                        nextPersonalSharePaise,
                        reconciledCategorySplits,
                    )
                }
                result
            }
    val effectiveOnClearTransactionBillSplit: (String, Set<String>) -> PassbookSplitBatchSaveResult =
        onClearTransactionBillSplit ?: { transactionId, allowDeleteSettledIouIds ->
            val result =
                PassbookIouStoreRegistry.getOrCreate(context).clearSplitBatch(
                    sourceTransactionId = transactionId,
                    allowDeleteSettledIouIds = allowDeleteSettledIouIds,
                )
            if (result is PassbookSplitBatchSaveResult.Cleared) {
                val existingAnnotation = PassbookLocalMetadataStoreRegistry.getOrCreate(context).annotations.value[transactionId]
                if (existingAnnotation != null && (existingAnnotation.personalSharePaise != null || existingAnnotation.excludedFromSpend)) {
                    val sourceTransaction =
                        state.summary.allTransactions.firstOrNull { it.id == transactionId }
                    val reconciledCategorySplits =
                        if (sourceTransaction != null) {
                            val linkedRefundPaise =
                                state.refundLinks
                                    .filter { it.debitTransactionId == transactionId && it.appliedAmountPaise > 0L }
                                    .sumOf { it.appliedAmountPaise }
                            val targetEffectiveSpendPaise =
                                computeTargetEffectiveSpendPaise(
                                    transactionAmountPaise = sourceTransaction.amountPaise,
                                    excludedFromSpend = false,
                                    personalSharePaise = null,
                                    linkedRefundPaise = linkedRefundPaise,
                                )
                            reconcileCategorySplitsForEffectiveSpend(
                                existingCategorySplits = existingAnnotation.categorySplits,
                                targetEffectiveSpendPaise = targetEffectiveSpendPaise,
                            ).categorySplits
                        } else {
                            existingAnnotation.categorySplits
                        }
                    effectiveOnSaveTransactionCategorySplitsAnnotation(
                        transactionId,
                        existingAnnotation.note,
                        existingAnnotation.tags,
                        false,
                        null,
                        reconciledCategorySplits,
                    )
                }
            }
            result
        }
    var localSelectedTab by rememberSaveable { mutableStateOf(state.selectedTab) }
    var localActivityViewMode by rememberSaveable { mutableStateOf(state.activityViewMode) }
    var localSelectedCalendarDate by remember { mutableStateOf<LocalDate?>(null) }
    var localCalendarDisplayedYearMonth by remember { mutableStateOf<YearMonth?>(null) }
    val effectiveSelectedTab = selectedTab ?: localSelectedTab
    val effectiveActivityViewMode =
        if (onSelectActivityViewMode != null) state.activityViewMode else localActivityViewMode
    val effectiveSelectedCalendarDate =
        if (onToggleCalendarDate != null) state.selectedCalendarDate else localSelectedCalendarDate
    val effectiveCalendarDisplayedYearMonth =
        if (onNavigateCalendarMonth != null) state.calendarDisplayedYearMonth else localCalendarDisplayedYearMonth
    val effectiveOnSelectTab: (PassbookTab) -> Unit = { tab ->
        if (onSelectTab != null) {
            onSelectTab(tab)
        } else {
            localSelectedTab = tab
        }
    }
    val effectiveOnSelectActivityViewMode: (PassbookActivityViewMode) -> Unit = { mode ->
        if (onSelectActivityViewMode != null) {
            onSelectActivityViewMode(mode)
        } else {
            localActivityViewMode = mode
            if (mode == PassbookActivityViewMode.LIST) {
                localSelectedCalendarDate = null
            }
        }
    }
    val effectiveOnToggleCalendarDate: (LocalDate) -> Unit = { date ->
        if (onToggleCalendarDate != null) {
            onToggleCalendarDate(date)
        } else {
            localSelectedCalendarDate = if (localSelectedCalendarDate == date) null else date
        }
    }
    val effectiveOnClearCalendarDate: () -> Unit = {
        if (onClearCalendarDate != null) {
            onClearCalendarDate()
        } else {
            localSelectedCalendarDate = null
        }
    }
    val effectiveFinancialMonthStartDay =
        SmsDateFormatter.normalizeFinancialMonthStartDay(
            if (onSetFinancialMonthStartDay != null) {
                state.financialMonthStartDay
            } else {
                localFinancialMonthStartDay ?: state.financialMonthStartDay
            },
        )
    val effectiveOnSetFinancialMonthStartDay: (Int) -> Unit = { startDay ->
        val normalized = SmsDateFormatter.normalizeFinancialMonthStartDay(startDay)
        if (onSetFinancialMonthStartDay != null) {
            onSetFinancialMonthStartDay(normalized)
        } else {
            localFinancialMonthStartDay = normalized
            PassbookLocalMetadataStoreRegistry.getOrCreate(context).setFinancialMonthStartDay(normalized)
        }
    }
    val effectiveFilteredDismissedBudgetAlerts =
        if (onDismissBudgetAlert == null && localFilteredDismissedBudgetAlerts.isNotEmpty()) {
            state.filteredDismissedBudgetAlerts + localFilteredDismissedBudgetAlerts
        } else {
            state.filteredDismissedBudgetAlerts
        }
    val effectiveState =
        remember(
            state,
            effectiveFinancialMonthStartDay,
            effectiveActivityViewMode,
            effectiveSelectedCalendarDate,
            effectiveCalendarDisplayedYearMonth,
            effectiveFilteredDismissedBudgetAlerts,
        ) {
            val matchesBaseConfig =
                effectiveFinancialMonthStartDay == state.financialMonthStartDay &&
                    effectiveActivityViewMode == state.activityViewMode &&
                    effectiveFilteredDismissedBudgetAlerts == state.filteredDismissedBudgetAlerts
            val matchesCalendarSelection =
                effectiveSelectedCalendarDate == state.selectedCalendarDate &&
                    effectiveCalendarDisplayedYearMonth == state.calendarDisplayedYearMonth
            if (matchesBaseConfig && matchesCalendarSelection) {
                state
            } else {
                state.copy(
                    financialMonthStartDay = effectiveFinancialMonthStartDay,
                    activityViewMode = effectiveActivityViewMode,
                    selectedCalendarDate = effectiveSelectedCalendarDate,
                    calendarDisplayedYearMonth = effectiveCalendarDisplayedYearMonth,
                    filteredDismissedBudgetAlerts = effectiveFilteredDismissedBudgetAlerts,
                )
            }
        }
    val effectiveOnNavigateCalendarMonth: (Int) -> Unit = { delta ->
        if (onNavigateCalendarMonth != null) {
            onNavigateCalendarMonth(delta)
        } else {
            val calendar = effectiveState.activityCalendarMonth
            val months = calendar.navigableYearMonths
            val currentIdx = months.indexOf(calendar.displayedYearMonth)
            if (currentIdx >= 0) {
                val targetMonth = months[(currentIdx + delta).coerceIn(0, months.lastIndex)]
                localCalendarDisplayedYearMonth = targetMonth
                if (localSelectedCalendarDate != null && YearMonth.from(localSelectedCalendarDate) != targetMonth) {
                    localSelectedCalendarDate = null
                }
            }
        }
    }
    val effectiveOnSelectPeriodScope: (PassbookPeriodScope) -> Unit = { scope ->
        onSelectPeriodScope?.invoke(scope)
    }
    val effectiveOnSelectPeriodScopeKind: (PassbookPeriodScopeKind) -> Unit = { kind ->
        val anchorYm =
            effectiveState.selectedYearMonth
                ?: effectiveState.availableYearMonths.lastOrNull()
                ?: SmsDateFormatter.yearMonthOf(effectiveState.referenceTimeMillis)
        when (kind) {
            PassbookPeriodScopeKind.MONTH -> effectiveOnSelectPeriodScope(PassbookPeriodScope.Month)
            PassbookPeriodScopeKind.QUARTER ->
                effectiveOnSelectPeriodScope(
                    PassbookPeriodScope.Quarter(
                        year = anchorYm.year,
                        quarter = PassbookDateFormatters.quarterOf(anchorYm),
                    ),
                )
            PassbookPeriodScopeKind.YEAR ->
                effectiveOnSelectPeriodScope(PassbookPeriodScope.Year(year = anchorYm.year))
            PassbookPeriodScopeKind.CUSTOM -> showCustomRangeDialog = true
        }
    }
    val effectiveOnPreviousPeriodClick: () -> Unit = {
        if (onPreviousPeriodClick != null) {
            onPreviousPeriodClick()
        } else {
            when (val scope = effectiveState.periodScope) {
                PassbookPeriodScope.Month -> onPreviousMonthClick()
                is PassbookPeriodScope.Quarter -> {
                    val idx = effectiveState.availableQuarters.indexOf(scope.year to scope.quarter)
                    if (idx > 0) {
                        val (year, quarter) = effectiveState.availableQuarters[idx - 1]
                        effectiveOnSelectPeriodScope(PassbookPeriodScope.Quarter(year, quarter))
                    }
                }
                is PassbookPeriodScope.Year -> {
                    val idx = effectiveState.availableYears.indexOf(scope.year)
                    if (idx > 0) {
                        effectiveOnSelectPeriodScope(PassbookPeriodScope.Year(effectiveState.availableYears[idx - 1]))
                    }
                }
                is PassbookPeriodScope.CustomRange -> Unit
            }
        }
    }
    val effectiveOnNextPeriodClick: () -> Unit = {
        if (onNextPeriodClick != null) {
            onNextPeriodClick()
        } else {
            when (val scope = effectiveState.periodScope) {
                PassbookPeriodScope.Month -> onNextMonthClick()
                is PassbookPeriodScope.Quarter -> {
                    val idx = effectiveState.availableQuarters.indexOf(scope.year to scope.quarter)
                    if (idx in 0 until effectiveState.availableQuarters.lastIndex) {
                        val (year, quarter) = effectiveState.availableQuarters[idx + 1]
                        effectiveOnSelectPeriodScope(PassbookPeriodScope.Quarter(year, quarter))
                    }
                }
                is PassbookPeriodScope.Year -> {
                    val idx = effectiveState.availableYears.indexOf(scope.year)
                    if (idx in 0 until effectiveState.availableYears.lastIndex) {
                        effectiveOnSelectPeriodScope(PassbookPeriodScope.Year(effectiveState.availableYears[idx + 1]))
                    }
                }
                is PassbookPeriodScope.CustomRange -> Unit
            }
        }
    }
    val effectiveOnSetAmountRangeFilter: (Long?, Long?) -> Unit = { minPaise, maxPaise ->
        onSetAmountRangeFilter?.invoke(minPaise, maxPaise)
    }
    val effectiveOnToggleCategoryKeyFilter: (PassbookCategoryKey) -> Unit = { key ->
        val builtIn = key.builtInOrNull
        if (onToggleCategoryKeyFilter != null) {
            onToggleCategoryKeyFilter(key)
        } else if (builtIn != null) {
            onToggleCategoryFilter(builtIn)
        }
    }
    val effectiveOnToggleCurrencyFilter: (String) -> Unit = { code ->
        val normalized = code.trim().uppercase()
        if (normalized.isNotEmpty()) {
            onToggleCurrencyFilter?.invoke(normalized)
        }
    }
    val effectiveOnToggleTagFilter: (String) -> Unit = { tag ->
        val trimmed = tag.trim()
        if (trimmed.isNotEmpty()) {
            onToggleTagFilter?.invoke(trimmed)
        }
    }
    val effectiveOnTogglePaymentRailFilter: (PaymentRail) -> Unit = { rail ->
        onTogglePaymentRailFilter?.invoke(rail)
    }
    val effectiveOnToggleMerchantFilter: (String, String?) -> Unit = { merchantKey, merchantLabel ->
        onToggleMerchantFilter?.invoke(merchantKey, merchantLabel)
    }
    val effectiveOnToggleTrendMonthFilter: (YearMonth) -> Unit = { yearMonth ->
        onToggleTrendMonthFilter?.invoke(yearMonth)
    }
    val effectiveOnToggleRecurringBillFilter: (String, String?) -> Unit = { merchantKey, merchantLabel ->
        onToggleRecurringBillFilter?.invoke(merchantKey, merchantLabel)
    }

    val useExternalSelectionState =
        onToggleTransactionSelection != null ||
            onToggleActivitySelectionMode != null ||
            onClearTransactionSelection != null ||
            effectiveState.isActivitySelectionMode
    val effectiveSelectedTransactionIds =
        if (useExternalSelectionState) effectiveState.selectedTransactionIds else localSelectedTransactionIds
    val effectiveIsSelectionMode =
        if (useExternalSelectionState) {
            effectiveState.isActivitySelectionMode
        } else {
            localSelectionModeActive || localSelectedTransactionIds.isNotEmpty()
        }
    val effectiveOnToggleSelectionMode: () -> Unit = {
        if (onToggleActivitySelectionMode != null) {
            onToggleActivitySelectionMode()
        } else if (effectiveIsSelectionMode) {
            localSelectedTransactionIds = emptySet()
            localSelectionModeActive = false
        } else {
            onSelectTransaction(null)
            localSelectionModeActive = true
        }
    }
    val effectiveOnToggleTransactionSelection: (String) -> Unit = { txnId ->
        if (onToggleTransactionSelection != null) {
            onToggleTransactionSelection(txnId)
        } else {
            localSelectedTransactionIds =
                if (txnId in localSelectedTransactionIds) {
                    localSelectedTransactionIds - txnId
                } else {
                    localSelectedTransactionIds + txnId
                }
            localSelectionModeActive = true
        }
    }
    val effectiveOnSelectAllVisible: () -> Unit = {
        if (onSelectAllVisibleActivity != null) {
            onSelectAllVisibleActivity()
        } else {
            val visibleIds = effectiveState.visibleActivityTransactions.mapTo(LinkedHashSet()) { it.id }
            localSelectedTransactionIds = visibleIds
            localSelectionModeActive = visibleIds.isNotEmpty() || localSelectionModeActive
        }
    }
    val duplicateMergeController =
        rememberPassbookDuplicateMergeController(
            isFinanceLocked = state.isFinanceLocked,
            effectiveState = effectiveState,
            snackbarHostState = snackbarHostState,
            localBulkFeedback = localBulkFeedback,
            onSetLocalBulkFeedback = { localBulkFeedback = it },
            onNextLocalFeedbackId = {
                localBulkFeedbackSeq += 1L
                localBulkFeedbackSeq
            },
            onClearLocalSelection = {
                localSelectedTransactionIds = emptySet()
                localSelectionModeActive = false
            },
            onMergeDuplicateTransactions = onMergeDuplicateTransactions,
            onDismissDuplicatePair = onDismissDuplicatePair,
            onUnmergeDuplicateLink = onUnmergeDuplicateLink,
            onUndoBulkAction = onUndoBulkAction,
            onDismissBulkActionFeedback = onDismissBulkActionFeedback,
            onDismissDuplicateMergeError = onDismissDuplicateMergeError,
            effectiveOnSaveManualCashExpense = effectiveOnSaveManualCashExpense,
            effectiveOnDeleteManualCashExpense = effectiveOnDeleteManualCashExpense,
        )
    val effectiveOnClearTransactionSelection: () -> Unit = {
        showBulkCategorySheet = false
        showBulkTagSheet = false
        duplicateMergeController.dismissBulkMergePreview()
        if (onClearTransactionSelection != null) {
            onClearTransactionSelection()
        } else {
            localSelectedTransactionIds = emptySet()
            localSelectionModeActive = false
        }
    }
    val handleSkipDueManualRecurringOccurrence =
        rememberPassbookManualRecurringSkipHandler(
            isFinanceLocked = state.isFinanceLocked,
            snackbarHostState = snackbarHostState,
            onSkipOccurrence = effectiveOnSkipDueManualRecurringOccurrence,
            onUndoSkipOccurrence = effectiveOnUndoSkipDueManualRecurringOccurrence,
        )
    val showQuickActionUndoSnackbar =
        rememberPassbookQuickActionUndoLauncher(
            isFinanceLocked = state.isFinanceLocked,
            snackbarHostState = snackbarHostState,
        )
    val quickActionCallbacks = LocalPassbookQuickActionCallbacks.current
    LaunchedEffect(state.isFinanceLocked) {
        if (state.isFinanceLocked) {
            showBulkCategorySheet = false
            showBulkTagSheet = false
            localSelectedTransactionIds = emptySet()
            localSelectionModeActive = false
            activeIouSheet = null
        }
    }

    SearchFilterBackHandler(
        hasActiveQuery = effectiveState.searchQuery.isNotBlank(),
        hasActiveFilters = effectiveState.hasActiveActivityFilters,
        onClearQuery = { onSearchQueryChange("") },
        onClearFilters = onClearAllFilters,
    )
    BackHandler(enabled = effectiveIsSelectionMode && !state.isFinanceLocked) {
        effectiveOnClearTransactionSelection()
    }

    val summary = effectiveState.summary
    val hideBalances = effectiveState.hideBalances
    val selectedAccount = remember(summary, effectiveState.selectedAccountId) { effectiveState.selectedAccount }
    val reportPickerUnavailable: () -> Unit = {
        pendingCsvScopeName = null
        pendingExportFormatName = null
        if (!state.isFinanceLocked) {
            if (onReportCsvExportPickerUnavailable != null) {
                onReportCsvExportPickerUnavailable()
            } else {
                localCsvExportFeedbackKey = LOCAL_CSV_EXPORT_FEEDBACK_PICKER_UNAVAILABLE
            }
        }
    }
    val createCsvDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = CreatePassbookExportDocumentContract(),
        ) { targetUri: Uri? ->
            val scope =
                pendingCsvScopeName?.let { savedName ->
                    PassbookCsvExportScope.entries.firstOrNull { it.name == savedName }
                }
            val format =
                pendingExportFormatName?.let { savedName ->
                    PassbookExportFormat.entries.firstOrNull { it.name == savedName }
                } ?: PassbookExportFormat.CSV
            pendingCsvScopeName = null
            pendingExportFormatName = null
            if (targetUri != null && !state.isFinanceLocked) {
                if (scope != null) {
                    val opener: () -> OutputStream? = {
                        runSuspendCatching {
                            context.contentResolver.openOutputStream(targetUri)
                        }.getOrNull()
                    }
                    onConfirmExportToStream?.invoke(scope, format, opener)
                } else {
                    localCsvExportFeedbackKey =
                        if (format == PassbookExportFormat.PDF) {
                            LOCAL_CSV_EXPORT_FEEDBACK_PDF_FAILED
                        } else {
                            LOCAL_CSV_EXPORT_FEEDBACK_FAILED
                        }
                }
            }
        }
    val openCsvImportDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { sourceUri: Uri? ->
            if (sourceUri != null && !state.isFinanceLocked) {
                val resolvedFileName =
                    runSuspendCatching {
                        context.contentResolver
                            .query(sourceUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                                } else {
                                    null
                                }
                            }
                    }.getOrNull() ?: "statement.csv"
                val opener: () -> InputStream? = {
                    runSuspendCatching {
                        context.contentResolver.openInputStream(sourceUri)
                    }.getOrNull()
                }
                onLoadCsvForImport?.invoke(resolvedFileName, opener)
            }
        }
    val createCsvTemplateLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/csv"),
        ) { targetUri: Uri? ->
            if (targetUri != null && !state.isFinanceLocked) {
                val opener: () -> OutputStream? = {
                    runSuspendCatching {
                        context.contentResolver.openOutputStream(targetUri)
                    }.getOrNull()
                }
                onExportCsvStarterTemplate?.invoke(opener)
            }
        }
    val createCsvErrorReportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/csv"),
        ) { targetUri: Uri? ->
            if (targetUri != null && !state.isFinanceLocked) {
                val opener: () -> OutputStream? = {
                    runSuspendCatching {
                        context.contentResolver.openOutputStream(targetUri)
                    }.getOrNull()
                }
                onExportCsvErrorReport?.invoke(opener)
            }
        }
    val resolvedLoadErrorMessage =
        state.loadErrorMessageRes?.let { stringResource(it) } ?: state.loadErrorMessage
    val effectiveCsvExportFeedback =
        state.csvExportFeedback ?: resolveLocalCsvExportFeedback(localCsvExportFeedbackKey)
    val resolvedCsvFeedback =
        when (val feedback = effectiveCsvExportFeedback) {
            is PassbookCsvExportFeedback.Success ->
                pluralStringResource(
                    if (feedback.format == PassbookExportFormat.PDF) {
                        R.plurals.passbook_pdf_export_success_plural
                    } else {
                        R.plurals.passbook_csv_export_success_plural
                    },
                    feedback.exportedCount,
                    feedback.exportedCount,
                    stringResource(feedback.scope.labelResId),
                )
            PassbookCsvExportFeedback.OpenFileError ->
                stringResource(R.string.passbook_csv_export_open_error)
            PassbookCsvExportFeedback.Failed ->
                stringResource(R.string.passbook_csv_export_failed)
            PassbookCsvExportFeedback.PdfOpenFileError ->
                stringResource(R.string.passbook_pdf_export_open_error)
            PassbookCsvExportFeedback.PdfFailed ->
                stringResource(R.string.passbook_pdf_export_failed)
            PassbookCsvExportFeedback.EmptySelection ->
                stringResource(R.string.passbook_export_empty_selection_error)
            PassbookCsvExportFeedback.PickerUnavailable ->
                stringResource(R.string.passbook_picker_unavailable_error)
            null -> state.csvExportFeedbackMessage
        }
    val effectiveCsvFeedback = resolvedCsvFeedback
    val showExportCsvDialog = state.showExportCsvDialog || showLocalExportDialog
    val selectedTxn = remember(summary, state.selectedTransactionId) { state.selectedTransaction }
    val selectedAccountDisplayName =
        selectedAccount?.let { resolveAccountDisplayName(it, state.accountNicknames) }
    val canShowFinanceIntrusionAudit = state.isFinanceLockEnabled && !state.isFinanceLocked
    var showIntrusionLogSheet by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(canShowFinanceIntrusionAudit, intrusionAuditEntries.isEmpty()) {
        if (!canShowFinanceIntrusionAudit || intrusionAuditEntries.isEmpty()) {
            showIntrusionLogSheet = false
        }
    }
    val receiptCallbacks = LocalPassbookReceiptHostCallbacks.current
    val receiptPickerGraceCallbacks = LocalPassbookReceiptPickerGraceCallbacks.current
    var expiredReceiptPickerFeedback by rememberSaveable { mutableStateOf<String?>(null) }
    val receiptPickerLaunchers =
        rememberPassbookReceiptPickerLaunchers(
            context = context,
            isFinanceLocked = state.isFinanceLocked || receiptCallbacks?.isFinanceLocked == true,
            onAttachReceipt = receiptCallbacks?.onAttachReceipt,
            onBeforeLaunchPicker = {
                expiredReceiptPickerFeedback = null
                receiptPickerGraceCallbacks?.onBeforeLaunchPicker?.invoke()
            },
            onPickerReturned = receiptPickerGraceCallbacks?.onPickerReturned,
            onPickerBlockedWhileLocked = { message ->
                expiredReceiptPickerFeedback = message
            },
        )
    val effectiveAuthFeedbackMessage = authFeedbackMessage ?: expiredReceiptPickerFeedback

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
                        authFeedbackMessage = effectiveAuthFeedbackMessage,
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
            val listState = rememberLazyListState()
            val navigateToActivityTab: () -> Unit = {
                effectiveOnSelectTab(PassbookTab.ACTIVITY)
                coroutineScope.launch {
                    listState.scrollToItem(0)
                }
            }
            val activePrecomputedAnalytics =
                if (effectiveState === state) effectiveState.precomputedAnalytics else null
            val combinedSettledActivity =
                if (effectiveSelectedTab == PassbookTab.ACTIVITY) {
                    effectiveState.visibleActivityTransactions
                } else {
                    emptyList()
                }
            val showMultiCurrencySortNote =
                remember(
                    effectiveState.activitySortOrder,
                    effectiveState.selectedCurrencyCode,
                    combinedSettledActivity,
                    effectiveState.transactionAnnotations,
                    effectiveState.offlineFxRates,
                ) {
                    shouldShowPassbookMultiCurrencySortNote(
                        activitySortOrder = effectiveState.activitySortOrder,
                        selectedCurrencyCode = effectiveState.selectedCurrencyCode,
                        visibleTransactions = combinedSettledActivity,
                        transactionAnnotations = effectiveState.transactionAnnotations,
                        offlineFxRates = effectiveState.offlineFxRates,
                    )
                }
            val activeCalendarMonth =
                if (effectiveSelectedTab == PassbookTab.ACTIVITY &&
                    effectiveActivityViewMode == PassbookActivityViewMode.CALENDAR
                ) {
                    effectiveState.activityCalendarMonth
                } else {
                    null
                }
            val selectedTransactionIdsState = rememberUpdatedState(effectiveSelectedTransactionIds)
            val spendEligibleTransactionIds =
                remember(summary.allTransactions) {
                    summary.allTransactions
                        .asSequence()
                        .filter { it.countsTowardMonthlySpend }
                        .mapTo(HashSet()) { it.id }
                }
            val onSettledActivityRowClick =
                remember(onSelectTransaction) {
                    { txn: FinancialTransaction -> onSelectTransaction(txn.id) }
                }
            Column(modifier = Modifier.fillMaxSize()) {
                if (effectiveSelectedTab == PassbookTab.ACTIVITY && effectiveIsSelectionMode) {
                    val eligibleExcludeIds =
                        remember(effectiveSelectedTransactionIds, spendEligibleTransactionIds) {
                            effectiveSelectedTransactionIds.filterTo(LinkedHashSet()) {
                                it in spendEligibleTransactionIds
                            }
                        }
                    val allSelectedExcludedFromSpend =
                        eligibleExcludeIds.isNotEmpty() &&
                            eligibleExcludeIds.all { txnId ->
                                effectiveState.transactionAnnotations[txnId]?.excludedFromSpend == true
                            }
                    val selectedPairForMerge =
                        remember(effectiveSelectedTransactionIds, summary.allTransactions, state.isFinanceLocked) {
                            resolveBulkMergePreviewPair(
                                selectedTransactionIds = effectiveSelectedTransactionIds,
                                allTransactions = summary.allTransactions,
                                isFinanceLocked = state.isFinanceLocked,
                            )
                        }
                    val bulkReconciliationCallback =
                        LocalPassbookReconciliationCallbacks.current.onBulkSetReconciliationStatus
                    val reconciliationVisibility =
                        remember(effectiveSelectedTransactionIds, effectiveState.transactionAnnotations) {
                            resolveBulkReconciliationMenuVisibility(
                                selectedTransactionIds = effectiveSelectedTransactionIds,
                                annotations = effectiveState.transactionAnnotations,
                            )
                        }
                    PassbookActivityBulkSelectionBar(
                        selectedCount = effectiveSelectedTransactionIds.size,
                        allSelectedExcludedFromSpend = allSelectedExcludedFromSpend,
                        excludeSpendEnabled = eligibleExcludeIds.isNotEmpty() && !state.isFinanceLocked,
                        reconciliationActionsEnabled = effectiveSelectedTransactionIds.isNotEmpty() && !state.isFinanceLocked,
                        mergeEnabled = selectedPairForMerge != null && !state.isFinanceLocked,
                        onSelectAllVisible = effectiveOnSelectAllVisible,
                        onClearSelection = effectiveOnClearTransactionSelection,
                        onRecategorizeClick = { showBulkCategorySheet = true },
                        onAddTagClick = { showBulkTagSheet = true },
                        onMarkClearedClick =
                            if (reconciliationVisibility.showMarkCleared) {
                                {
                                    executeBulkReconciliationAction(
                                        context = context,
                                        selectedIds = selectedTransactionIdsState.value,
                                        targetStatus = TransactionReconciliationStatus.CLEARED,
                                        onBulkSetReconciliationStatus = bulkReconciliationCallback,
                                        onLocalFeedback = { kind, undoAction ->
                                            localBulkFeedbackSeq += 1L
                                            localSelectedTransactionIds = emptySet()
                                            localSelectionModeActive = false
                                            localBulkFeedback = PassbookBulkActionFeedback(localBulkFeedbackSeq, kind, undoAction)
                                        },
                                    )
                                }
                            } else {
                                null
                            },
                        onMarkUnclearedClick =
                            if (reconciliationVisibility.showMarkUncleared) {
                                {
                                    executeBulkReconciliationAction(
                                        context = context,
                                        selectedIds = selectedTransactionIdsState.value,
                                        targetStatus = TransactionReconciliationStatus.UNCLEARED,
                                        onBulkSetReconciliationStatus = bulkReconciliationCallback,
                                        onLocalFeedback = { kind, undoAction ->
                                            localBulkFeedbackSeq += 1L
                                            localSelectedTransactionIds = emptySet()
                                            localSelectionModeActive = false
                                            localBulkFeedback = PassbookBulkActionFeedback(localBulkFeedbackSeq, kind, undoAction)
                                        },
                                    )
                                }
                            } else {
                                null
                            },
                        onMergeClick = {
                            selectedPairForMerge?.let { pair ->
                                duplicateMergeController.openMergePreviewPair(
                                    pair.keptTransaction.id,
                                    pair.droppedTransaction.id,
                                )
                            }
                        },
                        onToggleExcludeSpendClick = {
                            val eligibleIds =
                                selectedTransactionIdsState.value.filterTo(LinkedHashSet()) {
                                    it in spendEligibleTransactionIds
                                }
                            if (eligibleIds.isNotEmpty()) {
                                val allExcluded =
                                    eligibleIds.all { txnId ->
                                        effectiveState.transactionAnnotations[txnId]?.excludedFromSpend == true
                                    }
                                val nextExcluded = !allExcluded
                                if (onBulkSetExcludedFromSpend != null) {
                                    onBulkSetExcludedFromSpend(eligibleIds, nextExcluded)
                                } else {
                                    val store = PassbookLocalMetadataStoreRegistry.getOrCreate(context)
                                    val prior = eligibleIds.associateWith { store.annotations.value[it] }
                                    store.batchUpdateAnnotations(
                                        transactionIds = eligibleIds,
                                        excludedFromSpend = nextExcluded,
                                    )
                                    localSelectedTransactionIds = emptySet()
                                    localSelectionModeActive = false
                                    localBulkFeedbackSeq += 1L
                                    localBulkFeedback =
                                        PassbookBulkActionFeedback(
                                            id = localBulkFeedbackSeq,
                                            kind =
                                                if (nextExcluded) {
                                                    PassbookBulkActionKind.ExcludedFromSpend(eligibleIds.size)
                                                } else {
                                                    PassbookBulkActionKind.IncludedInSpend(eligibleIds.size)
                                                },
                                            undoAction = PassbookBulkUndoAction.Annotations(prior),
                                        )
                                }
                            }
                        },
                        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                    )
                }
                val compiledMerchantRuleIndex =
                    remember(
                        effectiveState.merchantCategoryRules,
                        effectiveState.merchantPatternRules,
                        effectiveState.exactMerchantRuleActions,
                    ) {
                        CompiledMerchantRuleIndex.compile(
                            exactRules = effectiveState.merchantCategoryRules,
                            patternRules = effectiveState.merchantPatternRules,
                            exactRuleActions = effectiveState.exactMerchantRuleActions,
                        )
                    }
                val activityReconciliationCallbacks = LocalPassbookReconciliationCallbacks.current
                LazyColumn(
                    state = listState,
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("passbook_lazy_list"),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    passbookTopHeaderAndBannerItems(
                        flags =
                            PassbookTopBannerFlags(
                                isRefreshing = state.isLoading,
                                hasLoadError = resolvedLoadErrorMessage != null,
                                isFinanceLockEnabled = state.isFinanceLockEnabled,
                                hasIntrusionAlert = canShowFinanceIntrusionAudit && unacknowledgedIntrusionCount > 0,
                                hasAuthFeedback = !effectiveAuthFeedbackMessage.isNullOrBlank(),
                                isExportingCsv = state.isExportingCsv,
                                hasCsvFeedback = !effectiveCsvFeedback.isNullOrBlank(),
                                showPeriodHeader = effectiveSelectedTab != PassbookTab.TRACKERS,
                                showAccountFilterIndicator =
                                    selectedAccountDisplayName != null &&
                                        effectiveSelectedTab != PassbookTab.ACTIVITY &&
                                        effectiveSelectedTab != PassbookTab.TRACKERS,
                            ),
                        slots =
                            PassbookTopBannerSlots(
                                header = {
                                    PassbookHeader(
                                        hideBalances = hideBalances,
                                        isLocked = false,
                                        isLockEnabled = state.isFinanceLockEnabled,
                                        onToggleHideBalances = onToggleHideBalances,
                                        onHeaderLockClick = onHeaderLockClick,
                                        onOpenOffersClick = onOpenOffersClick,
                                    )
                                },
                                refreshIndicator = { PassbookInPlaceRefreshIndicator() },
                                loadErrorBanner = {
                                    AccessibleStatusBanner(
                                        message = checkNotNull(resolvedLoadErrorMessage),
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
                                },
                                financeLockBanner = {
                                    FinanceLockActiveBanner(
                                        intrusionAuditCount =
                                            if (canShowFinanceIntrusionAudit) intrusionAuditEntries.size else 0,
                                        onOpenIntrusionLog =
                                            if (canShowFinanceIntrusionAudit && intrusionAuditEntries.isNotEmpty()) {
                                                { showIntrusionLogSheet = true }
                                            } else {
                                                null
                                            },
                                        modifier =
                                            Modifier
                                                .padding(horizontal = 16.dp)
                                                .padding(bottom = 12.dp),
                                    )
                                },
                                intrusionAlertBanner = {
                                    FinanceIntrusionAlertBannerSection(
                                        isAuthenticated = true,
                                        unacknowledgedCount = unacknowledgedIntrusionCount,
                                        onDismiss = onDismissIntrusionAlert,
                                        onReviewLog =
                                            if (intrusionAuditEntries.isNotEmpty()) {
                                                { showIntrusionLogSheet = true }
                                            } else {
                                                null
                                            },
                                        modifier =
                                            Modifier
                                                .padding(horizontal = 16.dp)
                                                .padding(bottom = 12.dp),
                                    )
                                },
                                authFeedbackBanner = {
                                    PassbookAuthFeedbackBanner(
                                        message = checkNotNull(effectiveAuthFeedbackMessage),
                                        onDismiss =
                                            if (authFeedbackMessage.isNullOrBlank() &&
                                                !expiredReceiptPickerFeedback.isNullOrBlank()
                                            ) {
                                                { expiredReceiptPickerFeedback = null }
                                            } else {
                                                null
                                            },
                                    )
                                },
                                csvExportingBanner = {
                                    AccessibleStatusBanner(
                                        message =
                                            stringResource(
                                                if (state.activeExportFormat == PassbookExportFormat.PDF) {
                                                    R.string.passbook_pdf_exporting
                                                } else {
                                                    R.string.passbook_csv_exporting
                                                },
                                            ),
                                        severity = AccessibleStatusBannerSeverity.Progress,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                                .testTag("passbook_csv_exporting_banner"),
                                    )
                                },
                                csvExportFeedbackBanner = {
                                    PassbookCsvExportFeedbackBanner(
                                        feedback = effectiveCsvExportFeedback,
                                        message = checkNotNull(effectiveCsvFeedback),
                                        isFinanceLocked = state.isFinanceLocked,
                                        onDismiss = {
                                            localCsvExportFeedbackKey = null
                                            onDismissCsvExportFeedback?.invoke()
                                        },
                                        onRetry = {
                                            if (!state.isFinanceLocked) {
                                                localCsvExportFeedbackKey = null
                                                onDismissCsvExportFeedback?.invoke()
                                                if (onRequestExportCsv != null) {
                                                    onRequestExportCsv()
                                                } else {
                                                    showLocalExportDialog = true
                                                }
                                            }
                                        },
                                    )
                                },
                                tabBar = {
                                    PassbookTabBar(
                                        selectedTab = effectiveSelectedTab,
                                        activeFilterCount = effectiveState.activeActivityFilterCount,
                                        onSelectTab = effectiveOnSelectTab,
                                        modifier =
                                            Modifier
                                                .padding(horizontal = 16.dp)
                                                .padding(bottom = 12.dp),
                                    )
                                },
                                periodHeader = {
                                    PassbookPeriodHeaderCard(
                                        monthLabel = summary.monthLabel,
                                        financialCycleDateRange = effectiveState.activeFinancialCycleDateRange,
                                        financialMonthStartDay = effectiveState.financialMonthStartDay,
                                        periodScope = effectiveState.periodScope,
                                        canNavigatePreviousPeriod = effectiveState.canNavigatePreviousPeriod,
                                        canNavigateNextPeriod = effectiveState.canNavigateNextPeriod,
                                        onPreviousPeriodClick = effectiveOnPreviousPeriodClick,
                                        onNextPeriodClick = effectiveOnNextPeriodClick,
                                        onSelectPeriodScopeKind = effectiveOnSelectPeriodScopeKind,
                                        onEditCustomRangeClick = { showCustomRangeDialog = true },
                                        onOpenCycleStartDayPicker = { showFinancialMonthStartDayDialog = true },
                                        modifier =
                                            Modifier
                                                .padding(horizontal = 16.dp)
                                                .padding(bottom = 12.dp),
                                    )
                                },
                                accountFilterIndicator = {
                                    PassbookAccountFilterIndicator(
                                        accountLabel = checkNotNull(selectedAccountDisplayName),
                                        onClearAccountFilter = {
                                            effectiveState.selectedAccountId?.let(onToggleAccountFilter)
                                        },
                                        modifier =
                                            Modifier
                                                .padding(horizontal = 16.dp)
                                                .padding(bottom = 10.dp),
                                    )
                                },
                            ),
                    )

                    when (effectiveSelectedTab) {
                        PassbookTab.OVERVIEW -> {
                            val budgetSummary = activePrecomputedAnalytics?.budgetSummary ?: effectiveState.budgetSummary
                            val liquidPositionSummary = effectiveState.liquidPositionSummary
                            val overviewCategoryBreakdown =
                                activePrecomputedAnalytics?.categorySpendBreakdown ?: effectiveState.categorySpendBreakdown
                            val overviewTopMerchants =
                                activePrecomputedAnalytics?.topMerchantSpends ?: effectiveState.topMerchantSpends
                            val overviewTagBreakdown =
                                activePrecomputedAnalytics?.tagSpendBreakdown ?: effectiveState.tagSpendBreakdown
                            val overviewPaymentRailBreakdown =
                                activePrecomputedAnalytics?.paymentRailSpendBreakdown ?: effectiveState.paymentRailSpendBreakdown
                            val overviewSpendTrend =
                                activePrecomputedAnalytics?.spendTrendComparison ?: effectiveState.spendTrendComparison
                            val overviewCashflowTrend =
                                activePrecomputedAnalytics?.cashflowTrendSummary ?: effectiveState.cashflowTrendSummary
                            val overviewForwardCashflow =
                                activePrecomputedAnalytics?.forwardCashflowSummary ?: effectiveState.forwardCashflowSummary
                            val isOverviewAnalyticsEmpty =
                                PassbookOverviewAnalyticsData(
                                    categorySpendBreakdown = overviewCategoryBreakdown,
                                    topMerchantSpends = overviewTopMerchants,
                                    tagSpendBreakdown = overviewTagBreakdown,
                                    paymentRailSpendBreakdown = overviewPaymentRailBreakdown,
                                    spendTrendComparison = overviewSpendTrend,
                                    cashflowTrendSummary = overviewCashflowTrend,
                                    forwardCashflowSummary = overviewForwardCashflow,
                                ).isAllEmpty
                            passbookOverviewTabItems(
                                showLiquidPositionSummary = liquidPositionSummary.shouldDisplay,
                                showAccountAndCardGrid = summary.accounts.isNotEmpty() || state.hiddenAccounts.isNotEmpty(),
                                showEmptyAnalyticsState = isOverviewAnalyticsEmpty,
                                slots =
                                    PassbookOverviewTabSlots(
                                        netSpendHero = {
                                            Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                                                NetSpendHeroCard(
                                                    monthLabel = summary.monthLabel,
                                                    financialCycleDateRange = effectiveState.activeFinancialCycleDateRange,
                                                    periodScope = effectiveState.periodScope,
                                                    netSpendPaise = effectiveState.activePeriodNetSpendPaise,
                                                    totalIncomePaise = effectiveState.activePeriodTotalIncomePaise,
                                                    netCashflowPaise = effectiveState.activePeriodNetCashflowPaise,
                                                    excludedTransfersPaise = effectiveState.activePeriodExcludedInternalTransferPaise,
                                                    excludedMandateCapsPaise = effectiveState.activePeriodExcludedMandateCapPaise,
                                                    buckets = effectiveState.activePeriodSpendChartBuckets,
                                                    hideBalances = hideBalances,
                                                    isMonthlyBudgetScope = effectiveState.isMonthlyBudgetScope,
                                                    overallBudgetProgress = budgetSummary.overallProgress,
                                                    hasAnyBudget = budgetSummary.hasAnyBudget,
                                                    onOpenBudgetEditor = {
                                                        budgetEditorInitialCategoryKey = null
                                                        budgetEditorInitialMerchantKey = null
                                                        budgetEditorInitialMerchantDisplayName = null
                                                        showBudgetEditor = true
                                                    },
                                                    selectedAccountDisplayName = selectedAccountDisplayName,
                                                    foreignCurrencySpendByCode = effectiveState.activePeriodForeignCurrencySpendByCode,
                                                    convertedForeignCurrencySpendByCode =
                                                        effectiveState.activePeriodConvertedForeignCurrencySpendByCode,
                                                    selectedCurrencyCode = effectiveState.selectedCurrencyCode,
                                                    onToggleCurrencyFilter = { code ->
                                                        val wasSelected =
                                                            effectiveState.selectedCurrencyCode.equals(code.trim(), ignoreCase = true)
                                                        effectiveOnToggleCurrencyFilter(code)
                                                        if (!wasSelected && onToggleCurrencyFilter != null) {
                                                            navigateToActivityTab()
                                                        }
                                                    },
                                                    onOpenOfflineFxRates = { code ->
                                                        accountsFxModalState.openOfflineFxRates(code)
                                                    },
                                                )
                                            }
                                        },
                                        liquidPositionSummary = {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 16.dp),
                                            ) {
                                                LiquidPositionSummaryCard(
                                                    summary = liquidPositionSummary,
                                                    hideBalances = hideBalances,
                                                )
                                            }
                                        },
                                        accountAndCardGrid = {
                                            Box(modifier = Modifier.padding(top = 16.dp)) {
                                                AccountAndCardGrid(
                                                    accounts = summary.accounts,
                                                    selectedAccountId = state.selectedAccountId,
                                                    hideBalances = hideBalances,
                                                    onToggleAccountFilter = onToggleAccountFilter,
                                                    hiddenAccounts = state.hiddenAccounts,
                                                    accountNicknames = state.accountNicknames,
                                                    onOpenManageAccounts = {
                                                        openManageAccountsInCashEditMode = false
                                                        openManageAccountsInManualAddMode = false
                                                        openManageAccountsInitialSide = PassbookManualAccountSide.ASSET
                                                        returnToDebtPlannerOnManageAccountsDismiss = false
                                                        showManageAccountsSheet = true
                                                    },
                                                    onOpenCashOpeningBalanceSetup = {
                                                        if (!state.isFinanceLocked) {
                                                            openManageAccountsInCashEditMode = true
                                                            openManageAccountsInManualAddMode = false
                                                            openManageAccountsInitialSide = PassbookManualAccountSide.ASSET
                                                            returnToDebtPlannerOnManageAccountsDismiss = false
                                                            showManageAccountsSheet = true
                                                        }
                                                    },
                                                    cardBillDueByAccountId = effectiveState.cardBillDueByAccountId,
                                                    referenceTimeMillis = effectiveState.referenceTimeMillis,
                                                    onOpenBillReminder = onOpenBillReminder,
                                                    onOpenAccountHistory = { account ->
                                                        if (!state.isFinanceLocked) {
                                                            historySheetAccountId = account.accountId
                                                        }
                                                    },
                                                )
                                            }
                                        },
                                        categorySpendBreakdown = {
                                            PassbookCategorySpendBreakdownCard(
                                                items = overviewCategoryBreakdown,
                                                hideBalances = hideBalances,
                                                selectedCategoryKey = state.effectiveSelectedCategoryKey,
                                                onSelectCategory = { category ->
                                                    onToggleCategoryFilter(category)
                                                    navigateToActivityTab()
                                                },
                                                onSelectCategoryKey = { key ->
                                                    effectiveOnToggleCategoryKeyFilter(key)
                                                    navigateToActivityTab()
                                                },
                                                customCategoryGroups = effectiveState.customCategoryGroups,
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 16.dp),
                                            )
                                        },
                                        topMerchantsCard = {
                                            val budgetedMerchantKeys =
                                                remember(budgetSummary.merchantProgresses) {
                                                    budgetSummary.merchantProgresses
                                                        .mapNotNull { it.merchantKey }
                                                        .toSet()
                                                }
                                            PassbookTopMerchantsCard(
                                                items = overviewTopMerchants,
                                                hideBalances = hideBalances,
                                                selectedMerchantKey = effectiveState.selectedMerchantKey,
                                                onSelectMerchant = { item ->
                                                    effectiveOnToggleMerchantFilter(item.merchantKey, item.merchantDisplayName)
                                                    navigateToActivityTab()
                                                },
                                                budgetedMerchantKeys = budgetedMerchantKeys,
                                                onSetMerchantBudget = { item ->
                                                    budgetEditorInitialCategoryKey = null
                                                    budgetEditorInitialMerchantKey = item.merchantKey
                                                    budgetEditorInitialMerchantDisplayName = item.merchantDisplayName
                                                    showBudgetEditor = true
                                                },
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 12.dp),
                                            )
                                        },
                                        tagSpendBreakdown = {
                                            PassbookTagSpendBreakdownCard(
                                                items = overviewTagBreakdown,
                                                hideBalances = hideBalances,
                                                selectedTag = effectiveState.selectedTag,
                                                onSelectTag = { item ->
                                                    effectiveOnToggleTagFilter(item.tagLabel)
                                                    navigateToActivityTab()
                                                },
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 12.dp),
                                            )
                                        },
                                        paymentRailSpendBreakdown = {
                                            PassbookPaymentRailSpendBreakdownCard(
                                                items = overviewPaymentRailBreakdown,
                                                hideBalances = hideBalances,
                                                selectedPaymentRail = effectiveState.selectedPaymentRail,
                                                onSelectPaymentRail = { item ->
                                                    effectiveOnTogglePaymentRailFilter(item.paymentRail)
                                                    navigateToActivityTab()
                                                },
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 12.dp),
                                            )
                                        },
                                        spendTrendsCard = {
                                            PassbookSpendTrendsCard(
                                                trend = overviewSpendTrend,
                                                hideBalances = hideBalances,
                                                selectedTrendYearMonth = effectiveState.selectedTrendYearMonth,
                                                onSelectTrendMonth = { point ->
                                                    effectiveOnToggleTrendMonthFilter(point.yearMonth)
                                                    navigateToActivityTab()
                                                },
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 12.dp),
                                            )
                                        },
                                        cashflowTrendCard = {
                                            PassbookCashflowTrendCard(
                                                trend = overviewCashflowTrend,
                                                forecast = overviewForwardCashflow,
                                                hideBalances = hideBalances,
                                                onIncomeSourceClick = { merchantKey ->
                                                    val displayName =
                                                        overviewCashflowTrend.incomeSources
                                                            .firstOrNull { it.merchantKey == merchantKey }
                                                            ?.merchantDisplayName
                                                    if (effectiveState.selectedMerchantKey != merchantKey) {
                                                        effectiveOnToggleMerchantFilter(merchantKey, displayName)
                                                    }
                                                    onSelectDirectionFilter(PassbookDirectionFilter.CREDIT)
                                                    navigateToActivityTab()
                                                },
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 12.dp),
                                            )
                                        },
                                        emptyAnalyticsCard = {
                                            PassbookOverviewEmptyAnalyticsCard(
                                                actions =
                                                    PassbookOverviewEmptyActions(
                                                        onAddCashClick = {
                                                            if (!state.isFinanceLocked) {
                                                                editingManualCashExpense = null
                                                                duplicateManualCashDraft = null
                                                                duplicateManualCashCategoryKey = null
                                                                showManualCashEditor = true
                                                            }
                                                        },
                                                        onImportCsvClick =
                                                            onOpenCsvImportSheet?.let { openImport ->
                                                                {
                                                                    if (!state.isFinanceLocked) {
                                                                        openImport()
                                                                    }
                                                                }
                                                            },
                                                        onPreviousPeriodClick = {
                                                            if (!state.isFinanceLocked) {
                                                                effectiveOnPreviousPeriodClick()
                                                            }
                                                        },
                                                        canNavigatePreviousPeriod = effectiveState.canNavigatePreviousPeriod,
                                                    ),
                                                isFinanceLocked = state.isFinanceLocked,
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 16.dp),
                                            )
                                        },
                                    ),
                            )
                        }

                        PassbookTab.ACTIVITY -> {
                            val visibleDuplicateBannerCount =
                                if (!state.isFinanceLocked &&
                                    effectiveState.duplicateCandidatePairs.any {
                                        it.pairKey !in dismissedDuplicateBannerPairKeys
                                    }
                                ) {
                                    effectiveState.duplicateCandidatePairs.size
                                } else {
                                    0
                                }
                            settledActivityItems(
                                combined = combinedSettledActivity,
                                selectedAccount = selectedAccount,
                                selectedAccountDisplayName = selectedAccountDisplayName,
                                hideBalances = hideBalances,
                                topPadding = 4.dp,
                                duplicateCandidateCount = visibleDuplicateBannerCount,
                                mergedDuplicateCount =
                                    if (!state.isFinanceLocked) {
                                        duplicateMergeController.effectiveMergedDuplicateEntries.size
                                    } else {
                                        0
                                    },
                                onReviewDuplicatesClick = duplicateMergeController.openDuplicateReviewSheet,
                                onDismissDuplicateBannerClick = {
                                    dismissedDuplicateBannerPairKeys =
                                        dismissedDuplicateBannerPairKeys +
                                        effectiveState.duplicateCandidatePairs.map { it.pairKey }
                                },
                                searchQuery = state.searchQuery,
                                directionFilter = state.directionFilter,
                                reconciliationFilter = effectiveState.reconciliationFilter,
                                activitySortOrder = effectiveState.activitySortOrder,
                                showMultiCurrencySortNote = showMultiCurrencySortNote,
                                availableCurrencyCodes = effectiveState.availableCurrencyCodes,
                                selectedCurrencyCode = effectiveState.selectedCurrencyCode,
                                availableTags = effectiveState.availableTags,
                                selectedTag = effectiveState.selectedTag,
                                availablePaymentRails = effectiveState.availablePaymentRails,
                                selectedPaymentRail = effectiveState.selectedPaymentRail,
                                selectedCategory = state.selectedCategory,
                                selectedCategoryKey = state.effectiveSelectedCategoryKey,
                                selectedMerchantKey = effectiveState.selectedMerchantKey,
                                selectedMerchantLabel = effectiveState.selectedMerchantLabel,
                                selectedTrendYearMonth = effectiveState.selectedTrendYearMonth,
                                selectedRecurringMerchantKey = effectiveState.selectedRecurringMerchantKey,
                                selectedRecurringMerchantLabel = effectiveState.selectedRecurringMerchantLabel,
                                periodScope = effectiveState.periodScope,
                                customCategories = state.customCategories,
                                categoryOverrides = state.categoryOverrides,
                                categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
                                manualCashCategories = state.manualCashCategories,
                                merchantCategoryRules = effectiveState.merchantCategoryRules,
                                merchantPatternRules = effectiveState.merchantPatternRules,
                                compiledMerchantRuleIndex = compiledMerchantRuleIndex,
                                transactionAnnotations = effectiveState.transactionAnnotations,
                                refundDisplayInfoByTxnId = effectiveState.refundDisplayInfoByTxnId,
                                minAmountPaise = effectiveState.minAmountPaise,
                                maxAmountPaise = effectiveState.maxAmountPaise,
                                hasActiveFilters = effectiveState.hasActiveActivityFilters,
                                hasNonCalendarFilters = effectiveState.hasNonCalendarActivityFilters,
                                activeFilterCount = effectiveState.activeActivityFilterCount,
                                onSearchQueryChange = onSearchQueryChange,
                                onSelectDirectionFilter = onSelectDirectionFilter,
                                onSelectReconciliationFilter =
                                    activityReconciliationCallbacks.onSelectReconciliationFilter,
                                onSelectActivitySortOrder = onSelectActivitySortOrder,
                                onToggleTransactionCleared =
                                    activityReconciliationCallbacks.onToggleTransactionCleared,
                                onToggleCurrencyFilter = effectiveOnToggleCurrencyFilter,
                                onClearCurrencyFilter = {
                                    effectiveState.selectedCurrencyCode?.let(effectiveOnToggleCurrencyFilter)
                                },
                                onToggleTagFilter = effectiveOnToggleTagFilter,
                                onClearTagFilter = {
                                    effectiveState.selectedTag?.let(effectiveOnToggleTagFilter)
                                },
                                onTogglePaymentRailFilter = effectiveOnTogglePaymentRailFilter,
                                onClearPaymentRailFilter = {
                                    effectiveState.selectedPaymentRail?.let(effectiveOnTogglePaymentRailFilter)
                                },
                                onToggleCategoryFilter = onToggleCategoryFilter,
                                onToggleCategoryKeyFilter = effectiveOnToggleCategoryKeyFilter,
                                onClearMerchantFilter = {
                                    effectiveState.selectedMerchantKey?.let { key ->
                                        effectiveOnToggleMerchantFilter(key, effectiveState.selectedMerchantLabel)
                                    }
                                },
                                onClearTrendMonthFilter = {
                                    effectiveState.selectedTrendYearMonth?.let(effectiveOnToggleTrendMonthFilter)
                                },
                                onClearRecurringBillFilter = {
                                    effectiveState.selectedRecurringMerchantKey?.let { key ->
                                        effectiveOnToggleRecurringBillFilter(key, effectiveState.selectedRecurringMerchantLabel)
                                    }
                                },
                                onClearAmountFilter = { effectiveOnSetAmountRangeFilter(null, null) },
                                onClearDateRangeFilter = { effectiveOnSelectPeriodScope(PassbookPeriodScope.Month) },
                                onOpenAmountFilterClick = { showAmountFilterDialog = true },
                                onClearAccountFilter = {
                                    effectiveState.selectedAccountId?.let(onToggleAccountFilter)
                                },
                                onClearAllFilters = {
                                    val filterSnapshot = capturePassbookActivityFilterSnapshot(effectiveState)
                                    effectiveOnClearCalendarDate()
                                    onClearAllFilters()
                                    if (filterSnapshot.hasAnyActiveFilterOrSort()) {
                                        showQuickActionUndoSnackbar(
                                            resources.getString(R.string.passbook_filters_cleared_snackbar),
                                        ) {
                                            val restoreCallback = quickActionCallbacks.onRestoreActivityFilters
                                            if (restoreCallback != null) {
                                                if (onToggleCalendarDate == null) {
                                                    localSelectedCalendarDate = filterSnapshot.selectedCalendarDate
                                                }
                                                restoreCallback(filterSnapshot)
                                            } else {
                                                restoreActivityFiltersFallback(
                                                    snapshot = filterSnapshot,
                                                    onSearchQueryChange = onSearchQueryChange,
                                                    onSelectDirectionFilter = onSelectDirectionFilter,
                                                    onSelectReconciliationFilter =
                                                        activityReconciliationCallbacks.onSelectReconciliationFilter,
                                                    onSelectActivitySortOrder = onSelectActivitySortOrder,
                                                    onToggleAccountFilter = onToggleAccountFilter,
                                                    onToggleCategoryKeyFilter = effectiveOnToggleCategoryKeyFilter,
                                                    onToggleCurrencyFilter = effectiveOnToggleCurrencyFilter,
                                                    onToggleTagFilter = effectiveOnToggleTagFilter,
                                                    onTogglePaymentRailFilter = effectiveOnTogglePaymentRailFilter,
                                                    onToggleMerchantFilter = effectiveOnToggleMerchantFilter,
                                                    onToggleTrendMonthFilter = effectiveOnToggleTrendMonthFilter,
                                                    onToggleRecurringBillFilter = effectiveOnToggleRecurringBillFilter,
                                                    onSetAmountRangeFilter = effectiveOnSetAmountRangeFilter,
                                                    onSelectPeriodScope = effectiveOnSelectPeriodScope,
                                                    onToggleCalendarDate = effectiveOnToggleCalendarDate,
                                                )
                                            }
                                        }
                                    }
                                },
                                savedFilterPresets =
                                    if (!state.isFinanceLocked) {
                                        effectiveState.savedFilterPresets
                                    } else {
                                        emptyList()
                                    },
                                activeSavedFilterPresetId =
                                    if (!state.isFinanceLocked) {
                                        effectiveState.savedFilterPresets
                                            .firstOrNull { it.matchesUiState(effectiveState) }
                                            ?.id
                                    } else {
                                        null
                                    },
                                hasSaveableFilters = !state.isFinanceLocked && effectiveState.hasSaveableFilterFacets(),
                                savedFilterPresetFeedback =
                                    if (!state.isFinanceLocked) {
                                        effectiveState.savedFilterPresetFeedback
                                    } else {
                                        null
                                    },
                                onSaveFilterClick =
                                    if (!state.isFinanceLocked && savedFilterPresetController.callbacks.onSaveCurrentFilters != null) {
                                        savedFilterPresetController::openSaveDialog
                                    } else {
                                        null
                                    },
                                onApplySavedFilterPreset =
                                    if (!state.isFinanceLocked && savedFilterPresetController.callbacks.onApplyPreset != null) {
                                        { preset -> savedFilterPresetController.callbacks.onApplyPreset?.invoke(preset.id) }
                                    } else {
                                        null
                                    },
                                onRequestRenameSavedFilterPreset =
                                    if (!state.isFinanceLocked && savedFilterPresetController.callbacks.onRenamePreset != null) {
                                        savedFilterPresetController::openRenameDialog
                                    } else {
                                        null
                                    },
                                onOverwriteSavedFilterPreset =
                                    if (!state.isFinanceLocked && savedFilterPresetController.callbacks.onOverwritePreset != null) {
                                        { preset ->
                                            handleOverwriteSavedFilterPreset(
                                                preset = preset,
                                                callbacks = savedFilterPresetController.callbacks,
                                                coroutineScope = coroutineScope,
                                                snackbarHostState = snackbarHostState,
                                                accessibilityManager = accessibilityManager,
                                                resources = resources,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                onRequestDeleteSavedFilterPreset =
                                    if (!state.isFinanceLocked && savedFilterPresetController.callbacks.onDeletePreset != null) {
                                        savedFilterPresetController::openDeleteDialog
                                    } else {
                                        null
                                    },
                                onDismissSavedFilterPresetFeedback =
                                    if (!state.isFinanceLocked) {
                                        savedFilterPresetController.callbacks.onDismissFeedback
                                    } else {
                                        null
                                    },
                                onAddManualCashClick = {
                                    editingManualCashExpense = null
                                    duplicateManualCashDraft = null
                                    duplicateManualCashCategoryKey = null
                                    showManualCashEditor = true
                                },
                                onOpenMerchantRules =
                                    if (!state.isFinanceLocked) {
                                        {
                                            merchantRulesInitialPattern = ""
                                            showMerchantRulesSheet = true
                                        }
                                    } else {
                                        null
                                    },
                                onImportCsvClick =
                                    onOpenCsvImportSheet?.let { openImport ->
                                        {
                                            if (!state.isFinanceLocked) {
                                                openImport()
                                            }
                                        }
                                    },
                                onExportCsvClick = {
                                    if (!state.isFinanceLocked) {
                                        if (onRequestExportCsv != null) {
                                            onRequestExportCsv()
                                        } else {
                                            showLocalExportDialog = true
                                        }
                                    }
                                },
                                isSelectionMode = effectiveIsSelectionMode,
                                selectedTransactionIdsState = selectedTransactionIdsState,
                                onToggleSelectionMode = effectiveOnToggleSelectionMode,
                                onToggleTransactionSelection = effectiveOnToggleTransactionSelection,
                                activityViewMode = effectiveActivityViewMode,
                                calendarMonth = activeCalendarMonth,
                                onSelectActivityViewMode = effectiveOnSelectActivityViewMode,
                                onSelectCalendarDate = effectiveOnToggleCalendarDate,
                                onClearCalendarDate = effectiveOnClearCalendarDate,
                                onNavigateCalendarMonth = effectiveOnNavigateCalendarMonth,
                                onReturnToMonthScope = {
                                    effectiveOnSelectPeriodScopeKind(PassbookPeriodScopeKind.MONTH)
                                },
                                onCalendarBillClick = { bill ->
                                    when (bill.source) {
                                        PassbookCalendarBillSource.UPCOMING_MANDATE ->
                                            bill.transactionId?.let(onSelectTransaction)
                                        PassbookCalendarBillSource.RECURRING_COMMITMENT ->
                                            bill.recurringItem?.let { managingRecurringCommitment = it }
                                        PassbookCalendarBillSource.CARD_BILL_DUE ->
                                            bill.reminderId?.let(onOpenBillReminder)
                                        PassbookCalendarBillSource.MANUAL_RECURRING -> {
                                            val template =
                                                bill.manualTemplateId?.let { id ->
                                                    effectiveState.manualRecurringTemplates.firstOrNull { it.id == id }
                                                }
                                            if (template != null) {
                                                editingManualRecurringTemplate = template
                                                showManualRecurringSheet = true
                                            }
                                        }
                                    }
                                },
                                onRowClick = onSettledActivityRowClick,
                            )
                        }

                        PassbookTab.BUDGETS_AND_BILLS -> {
                            val budgetSummary = activePrecomputedAnalytics?.budgetSummary ?: effectiveState.budgetSummary
                            passbookBudgetsAndBillsTabItems(
                                activeAlerts =
                                    if (effectiveState.isMonthlyBudgetScope) budgetSummary.activeAlerts else emptyList(),
                                showCategoryBudgets =
                                    effectiveState.isMonthlyBudgetScope && budgetSummary.categoryProgresses.isNotEmpty(),
                                showMerchantBudgets =
                                    effectiveState.isMonthlyBudgetScope && budgetSummary.merchantProgresses.isNotEmpty(),
                                hasUpcomingMandates = hasUpcomingMandates,
                                slots =
                                    PassbookBudgetsAndBillsTabSlots(
                                        monthlyBudgetSummary = {
                                            PassbookMonthlyBudgetSummaryCard(
                                                isMonthlyBudgetScope = effectiveState.isMonthlyBudgetScope,
                                                overallProgress = budgetSummary.overallProgress,
                                                hasAnyBudget = budgetSummary.hasAnyBudget,
                                                monthLabel = summary.monthLabel,
                                                hideBalances = hideBalances,
                                                onOpenBudgetEditor = {
                                                    budgetEditorInitialCategoryKey = null
                                                    budgetEditorInitialMerchantKey = null
                                                    budgetEditorInitialMerchantDisplayName = null
                                                    showBudgetEditor = true
                                                },
                                                onSwitchToMonth = {
                                                    effectiveOnSelectPeriodScopeKind(PassbookPeriodScopeKind.MONTH)
                                                },
                                                selectedAccountDisplayName = selectedAccountDisplayName,
                                                monthlyIncomePaise = budgetSummary.monthlyIncomePaise,
                                                totalCategoryBudgetedPaise = budgetSummary.totalCategoryBudgetedPaise,
                                                leftToBudgetPaise = budgetSummary.leftToBudgetPaise,
                                                isOverAllocated = budgetSummary.isOverAllocated,
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(bottom = 12.dp),
                                            )
                                        },
                                        budgetAlertBanner = { alert ->
                                            PassbookBudgetAlertBannerItem(
                                                alert = alert,
                                                hideBalances = hideBalances,
                                                onDismiss = {
                                                    effectiveOnDismissBudgetAlert(alert.scopeKey, alert.yearMonth, alert.alertLevel)
                                                },
                                                selectedAccountDisplayName = selectedAccountDisplayName,
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(bottom = 10.dp),
                                            )
                                        },
                                        categoryBudgetsCard = {
                                            PassbookCategoryBudgetsCard(
                                                categoryProgresses = budgetSummary.categoryProgresses,
                                                hideBalances = hideBalances,
                                                onEditCategoryBudget = { category ->
                                                    budgetEditorInitialCategoryKey = PassbookCategoryKey.of(category)
                                                    budgetEditorInitialMerchantKey = null
                                                    budgetEditorInitialMerchantDisplayName = null
                                                    showBudgetEditor = true
                                                },
                                                onEditCategoryBudgetKey = { categoryKey ->
                                                    budgetEditorInitialCategoryKey = categoryKey
                                                    budgetEditorInitialMerchantKey = null
                                                    budgetEditorInitialMerchantDisplayName = null
                                                    showBudgetEditor = true
                                                },
                                                selectedAccountDisplayName = selectedAccountDisplayName,
                                                customCategories = effectiveState.customCategories,
                                                customCategoryGroups = effectiveState.customCategoryGroups,
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(bottom = 12.dp),
                                            )
                                        },
                                        merchantBudgetsCard = {
                                            PassbookMerchantBudgetsCard(
                                                merchantProgresses = budgetSummary.merchantProgresses,
                                                hideBalances = hideBalances,
                                                onEditMerchantBudget = { merchantKey, displayName ->
                                                    budgetEditorInitialCategoryKey = null
                                                    budgetEditorInitialMerchantKey = merchantKey
                                                    budgetEditorInitialMerchantDisplayName = displayName
                                                    showBudgetEditor = true
                                                },
                                                selectedAccountDisplayName = selectedAccountDisplayName,
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(bottom = 12.dp),
                                            )
                                        },
                                        upcomingAutoPayBanner = {
                                            Box(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                                                UpcomingAutoPayBanner(
                                                    openMandates = activeUpcomingMandates,
                                                    hideBalances = hideBalances,
                                                    onRowClick = { onSelectTransaction(it.id) },
                                                )
                                            }
                                        },
                                        dueRecurringPromptCard =
                                            if (effectiveState.dueManualRecurringOccurrences.isNotEmpty()) {
                                                {
                                                    PassbookDueRecurringPromptCard(
                                                        dueOccurrences = effectiveState.dueManualRecurringOccurrences,
                                                        hideBalances = hideBalances,
                                                        onConfirm = effectiveOnConfirmDueManualRecurringOccurrence,
                                                        onEditAndLog = { due -> editingDueManualOccurrence = due },
                                                        onSkip = handleSkipDueManualRecurringOccurrence,
                                                        modifier =
                                                            Modifier
                                                                .padding(horizontal = 16.dp)
                                                                .padding(bottom = 12.dp),
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                        recurringBillsCard = {
                                            PassbookRecurringBillsCard(
                                                summary =
                                                    activePrecomputedAnalytics?.recurringBillsSummary
                                                        ?: effectiveState.recurringBillsSummary,
                                                hideBalances = hideBalances,
                                                selectedRecurringMerchantKey = effectiveState.selectedRecurringMerchantKey,
                                                onSelectRecurringBill = { item ->
                                                    effectiveOnToggleRecurringBillFilter(item.merchantKey, item.merchantDisplayName)
                                                    navigateToActivityTab()
                                                },
                                                onManageRecurringCommitment = { item ->
                                                    val manualId = item.manualTemplateId
                                                    val manualTemplate =
                                                        if (manualId != null) {
                                                            effectiveState.manualRecurringTemplates.firstOrNull {
                                                                it.id == manualId
                                                            }
                                                        } else {
                                                            null
                                                        }
                                                    if (manualTemplate != null) {
                                                        editingManualRecurringTemplate = manualTemplate
                                                        showManualRecurringSheet = true
                                                    } else {
                                                        managingRecurringCommitment = item
                                                    }
                                                },
                                                onAddManualRecurring = {
                                                    editingManualRecurringTemplate = null
                                                    showManualRecurringSheet = true
                                                },
                                                manualIncomeTemplates =
                                                    effectiveState.manualRecurringTemplates.filter { it.isCredit },
                                                onManageManualTemplate = { template ->
                                                    editingManualRecurringTemplate = template
                                                    showManualRecurringSheet = true
                                                },
                                                recurringRenewalAlertsEnabled =
                                                    effectiveState.recurringRenewalAlertsEnabled,
                                                recurringRenewalDefaultLeadDays =
                                                    effectiveState.recurringRenewalDefaultLeadDays,
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                            )
                                        },
                                    ),
                            )
                        }

                        PassbookTab.TRACKERS -> {
                            passbookTrackersTabItems(
                                slots =
                                    PassbookTrackersTabSlots(
                                        scopeCaption = {
                                            PassbookTrackersScopeCaption(
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(bottom = 10.dp),
                                            )
                                        },
                                        netWorthSummaryCard = {
                                            PassbookNetWorthSummaryCard(
                                                summary = effectiveState.netWorthSummary,
                                                hideBalances = hideBalances,
                                                onAddManualAccountClick = {
                                                    if (!state.isFinanceLocked) {
                                                        openManageAccountsInCashEditMode = false
                                                        openManageAccountsInManualAddMode = true
                                                        openManageAccountsInitialSide = PassbookManualAccountSide.ASSET
                                                        openManageAccountsEditManualAccountId = null
                                                        returnToDebtPlannerOnManageAccountsDismiss = false
                                                        showManageAccountsSheet = true
                                                    }
                                                },
                                                onOpenDebtPayoffPlannerClick = {
                                                    if (!state.isFinanceLocked) {
                                                        showDebtPayoffPlannerSheet = true
                                                    }
                                                },
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                            )
                                        },
                                        netWorthTrendCard = {
                                            PassbookNetWorthTrendCard(
                                                trend = effectiveState.netWorthTrendSummary,
                                                hideBalances = hideBalances,
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 12.dp),
                                            )
                                        },
                                        iouLedgerCard = {
                                            PassbookIouLedgerCard(
                                                summary = effectiveState.iouLedgerSummary,
                                                hideBalances = hideBalances,
                                                onAddIouClick = {
                                                    if (!state.isFinanceLocked) {
                                                        editingIouEntry = null
                                                        iouEditorSourceTransaction = null
                                                        showIouEditor = true
                                                    }
                                                },
                                                onOpenCounterparty = { counterparty ->
                                                    if (!state.isFinanceLocked) {
                                                        activeIouSheet =
                                                            PassbookIouSheetState.Counterparty(
                                                                counterpartyKey = counterparty.normalizedCounterpartyKey,
                                                                currencyCode = counterparty.currencyCode,
                                                            )
                                                    }
                                                },
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 12.dp),
                                            )
                                        },
                                        savingsGoalsCard = {
                                            PassbookSavingsGoalsCard(
                                                goalProgresses = effectiveState.savingsGoalProgresses,
                                                hideBalances = hideBalances,
                                                onAddGoalClick = {
                                                    if (!state.isFinanceLocked) {
                                                        editingSavingsGoal = null
                                                        showSavingsGoalEditor = true
                                                    }
                                                },
                                                onContributeClick = { progress ->
                                                    if (!state.isFinanceLocked) {
                                                        contributingGoalId = progress.goal.goalId
                                                    }
                                                },
                                                onEditGoalClick = { goal ->
                                                    if (!state.isFinanceLocked) {
                                                        editingSavingsGoal = goal
                                                        showSavingsGoalEditor = true
                                                    }
                                                },
                                                onToggleArchiveGoal = { goal ->
                                                    if (!state.isFinanceLocked) {
                                                        val nextArchived = !goal.isArchived
                                                        effectiveOnSetSavingsGoalArchived(goal.goalId, nextArchived)
                                                        if (nextArchived) {
                                                            showQuickActionUndoSnackbar(
                                                                resources.getString(
                                                                    R.string.passbook_savings_goal_archived_snackbar,
                                                                ),
                                                            ) {
                                                                effectiveOnSetSavingsGoalArchived(goal.goalId, false)
                                                            }
                                                        }
                                                    }
                                                },
                                                modifier =
                                                    Modifier
                                                        .padding(horizontal = 16.dp)
                                                        .padding(top = 12.dp),
                                            )
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
        }

        PassbookRecurringAndMonthStartModalsHost(
            isFinanceLocked = state.isFinanceLocked,
            effectiveState = effectiveState,
            hideBalances = hideBalances,
            managingRecurringCommitment = managingRecurringCommitment,
            onDismissRecurringCommitment = { managingRecurringCommitment = null },
            onUpdateRecurringCommitmentOverride = effectiveOnUpdateRecurringCommitmentOverride,
            onClearRecurringOverride = effectiveOnClearRecurringOverride,
            showFinancialMonthStartDayDialog = showFinancialMonthStartDayDialog,
            onDismissFinancialMonthStartDayDialog = { showFinancialMonthStartDayDialog = false },
            onSetFinancialMonthStartDay = effectiveOnSetFinancialMonthStartDay,
        )

        if (showBudgetEditor && !state.isFinanceLocked) {
            val rolloverHistory =
                remember(state, loadRolloverHistory) {
                    loadRolloverHistory?.invoke()
                }
            val historicalBudgetSpend =
                remember(state, rolloverHistory, loadHistoricalBudgetSpend) {
                    rolloverHistory?.snapshotsByYearMonth ?: loadHistoricalBudgetSpend?.invoke().orEmpty()
                }
            val knownBudgetMerchants =
                remember(effectiveState.summary.settledActivity, state.budgetConfigs) {
                    val displayByKey =
                        LinkedHashMap(
                            PassbookAnalyticsCalculator.collectMerchantDisplayNames(effectiveState.summary.settledActivity),
                        )
                    state.budgetConfigs.forEach { cfg ->
                        val merchantKey = cfg.merchantKey ?: return@forEach
                        displayByKey.putIfAbsent(
                            merchantKey,
                            PassbookBudgetCalculator.formatFallbackMerchantDisplayName(merchantKey),
                        )
                    }
                    displayByKey.entries
                        .map { (key, display) ->
                            PassbookBudgetMerchantOption(merchantKey = key, displayName = display)
                        }.sortedBy { it.displayName.lowercase() }
                }
            PassbookBudgetEditorDialog(
                initialCategory = budgetEditorInitialCategoryKey?.builtInOrNull,
                initialCategoryKey = budgetEditorInitialCategoryKey,
                initialMerchantKey = budgetEditorInitialMerchantKey,
                initialMerchantDisplayName = budgetEditorInitialMerchantDisplayName,
                knownMerchants = knownBudgetMerchants,
                customCategories = state.customCategories,
                customCategoryGroups = effectiveState.customCategoryGroups,
                monthLabel = summary.monthLabel,
                activeYearMonth = activeYearMonth,
                existingBudgets = state.budgetConfigs,
                hideBalances = hideBalances,
                onDismiss = {
                    showBudgetEditor = false
                    budgetEditorInitialMerchantKey = null
                    budgetEditorInitialMerchantDisplayName = null
                },
                onSave = effectiveOnSaveBudget,
                onClear = effectiveOnClearBudget,
                onSaveByKey = effectiveOnSaveBudgetForKey,
                onSaveWithRollover = effectiveOnSaveBudgetWithRollover,
                onSaveForScope = effectiveOnSaveBudgetForScope,
                warningThresholdsByScope = effectiveState.budgetWarningThresholdsByScope,
                onSetWarningThreshold = effectiveOnSetBudgetWarningThreshold,
                historicalSpendByYearMonth = historicalBudgetSpend,
                rolloverHistory = rolloverHistory,
                onClearByKey = effectiveOnClearBudgetForKey,
                onClearForScope = effectiveOnClearBudgetForScope,
                budgetAlertNotificationsEnabled = state.budgetAlertNotificationsEnabled,
                onSetBudgetAlertNotificationsEnabled = effectiveOnSetBudgetAlertNotificationsEnabled,
                selectedAccountDisplayName = selectedAccountDisplayName,
                onClearAccountFilter =
                    effectiveState.selectedAccountId?.let { activeAccountId ->
                        { onToggleAccountFilter(activeAccountId) }
                    },
            )
        }

        if (!state.isFinanceLocked) {
            PassbookGoalAndDebtModalsHost(
                state = effectiveState,
                smsAccounts = summary.accounts,
                accountNicknames = state.accountNicknames,
                hideBalances = hideBalances,
                showSavingsGoalEditor = showSavingsGoalEditor,
                editingSavingsGoal = editingSavingsGoal,
                contributingGoalId = contributingGoalId,
                showDebtPayoffPlannerSheet = showDebtPayoffPlannerSheet,
                debtPlannerDraftState = debtPlannerDraftState,
                onDebtPlannerDraftStateChange = { debtPlannerDraftState = it },
                onDismissSavingsGoalEditor = {
                    showSavingsGoalEditor = false
                    editingSavingsGoal = null
                },
                onDismissContributionSheet = { contributingGoalId = null },
                onDismissDebtPayoffPlannerSheet = { showDebtPayoffPlannerSheet = false },
                onCreateSavingsGoal = onCreateSavingsGoal,
                onUpdateSavingsGoal = onUpdateSavingsGoal,
                onDeleteSavingsGoal = { goalId ->
                    effectiveOnDeleteSavingsGoal(goalId)
                    if (contributingGoalId == goalId) {
                        contributingGoalId = null
                    }
                },
                onLogSavingsGoalContribution = effectiveOnLogSavingsGoalContribution,
                onDeleteSavingsGoalContribution = effectiveOnDeleteSavingsGoalContribution,
                onAddLiabilityClick = {
                    showDebtPayoffPlannerSheet = false
                    openManageAccountsInCashEditMode = false
                    openManageAccountsInManualAddMode = true
                    openManageAccountsInitialSide = PassbookManualAccountSide.LIABILITY
                    openManageAccountsEditManualAccountId = null
                    returnToDebtPlannerOnManageAccountsDismiss = true
                    showManageAccountsSheet = true
                },
                onEditLiabilityClick = { account ->
                    showDebtPayoffPlannerSheet = false
                    openManageAccountsInCashEditMode = false
                    openManageAccountsInManualAddMode = false
                    openManageAccountsInitialSide = PassbookManualAccountSide.LIABILITY
                    openManageAccountsEditManualAccountId = account.accountId
                    returnToDebtPlannerOnManageAccountsDismiss = true
                    showManageAccountsSheet = true
                },
            )
        }

        if (!state.isFinanceLocked) {
            PassbookIouAndSplitModalsHost(
                iouLedgerSummary = effectiveState.iouLedgerSummary,
                candidateTransactions = summary.allTransactions,
                referenceTimeMillis = effectiveState.referenceTimeMillis,
                hideBalances = hideBalances,
                activeIouSheet = activeIouSheet,
                onActiveIouSheetChange = { activeIouSheet = it },
                showIouEditor = showIouEditor,
                editingIouEntry = editingIouEntry,
                iouEditorSourceTransaction = iouEditorSourceTransaction,
                onOpenIouEditorForEntry = { entry ->
                    editingIouEntry = entry
                    iouEditorSourceTransaction = null
                    showIouEditor = true
                },
                onDismissIouEditor = {
                    showIouEditor = false
                    editingIouEntry = null
                    iouEditorSourceTransaction = null
                },
                splitBillSourceTransaction = splitBillSourceTransaction,
                onDismissSplitBill = { splitBillSourceTransaction = null },
                onCreateIouEntry = effectiveOnCreateIouEntry,
                onUpdateIouEntry = effectiveOnUpdateIouEntry,
                onDeleteIouEntry = effectiveOnDeleteIouEntry,
                onRecordIouSettlement = effectiveOnRecordIouSettlement,
                onDeleteIouSettlement = effectiveOnDeleteIouSettlement,
                onSettleAllCounterpartyIous = effectiveOnSettleAllCounterpartyIous,
                onDraftIouReminderSms = onDraftIouReminderSms,
                onShareIouSummary = onShareIouSummary,
                onSaveTransactionBillSplit = effectiveOnSaveTransactionBillSplit,
                onClearTransactionBillSplit = effectiveOnClearTransactionBillSplit,
                transactionAnnotations = effectiveState.transactionAnnotations,
                refundLinks = effectiveState.refundLinks,
                snackbarHostState = snackbarHostState,
            )
        }

        PassbookExportAndImportModals(
            state = state,
            hideBalances = hideBalances,
            showExportCsvDialog = showExportCsvDialog,
            fullSettledCount = state.fullSettledExportCount ?: summary.settledActivity.size,
            onDismissCsvImportSheet = onDismissCsvImportSheet,
            onPickCsvFile = {
                launchSafPickerWithGuard(
                    isFinanceLocked = state.isFinanceLocked,
                    onFailure = reportPickerUnavailable,
                ) {
                    openCsvImportDocumentLauncher.launch(PASSBOOK_IMPORT_MIME_TYPES)
                }
            },
            onDownloadTemplate = {
                launchSafPickerWithGuard(
                    isFinanceLocked = state.isFinanceLocked,
                    onFailure = reportPickerUnavailable,
                ) {
                    createCsvTemplateLauncher.launch("privatesms-passbook-template.csv")
                }
            },
            onUpdateCsvColumnMapping = onUpdateCsvColumnMapping,
            onProceedToCsvImportPreview = onProceedToCsvImportPreview,
            onReturnToCsvColumnMapping = onReturnToCsvColumnMapping,
            onToggleCsvDuplicateInclusion = onToggleCsvDuplicateInclusion,
            onConfirmCsvImportCommit = onConfirmCsvImportCommit,
            onUndoCsvImportBatch = onUndoCsvImportBatch,
            onExportErrorReport = {
                launchSafPickerWithGuard(
                    isFinanceLocked = state.isFinanceLocked,
                    onFailure = reportPickerUnavailable,
                ) {
                    createCsvErrorReportLauncher.launch("privatesms-passbook-import-errors.csv")
                }
            },
            onDismissCsvImportFeedback = onDismissCsvImportFeedback,
            onDismissExportDialog = {
                showLocalExportDialog = false
                onDismissExportCsvDialog?.invoke()
            },
            onConfirmExport = { scope, format ->
                showLocalExportDialog = false
                onDismissExportCsvDialog?.invoke()
                if (!state.isFinanceLocked) {
                    localCsvExportFeedbackKey = null
                    pendingCsvScopeName = scope.name
                    pendingExportFormatName = format.name
                    val fileName =
                        buildPassbookExportFileName(
                            format = format,
                            scope = scope,
                            periodLabel = resolveExportPeriodLabel(state),
                        )
                    launchSafPickerWithGuard(
                        isFinanceLocked = state.isFinanceLocked,
                        onFailure = reportPickerUnavailable,
                    ) {
                        createCsvDocumentLauncher.launch(
                            CreatePassbookExportDocumentRequest(
                                format = format,
                                fileName = fileName,
                            ),
                        )
                    }
                }
            },
        )

        PassbookManualEntryAndPresetDialogsHost(
            state = state,
            effectiveState = effectiveState,
            summary = summary,
            hideBalances = hideBalances,
            selectedAccountDisplayName = selectedAccountDisplayName,
            savedFilterPresetController = savedFilterPresetController,
            showManualCashEditor = showManualCashEditor,
            editingManualCashExpense = editingManualCashExpense,
            duplicateManualCashDraft = duplicateManualCashDraft,
            duplicateManualCashCategoryKey = duplicateManualCashCategoryKey,
            showManualRecurringSheet = showManualRecurringSheet,
            editingManualRecurringTemplate = editingManualRecurringTemplate,
            onDismissManualCashEditor = {
                showManualCashEditor = false
                editingManualCashExpense = null
                duplicateManualCashDraft = null
                duplicateManualCashCategoryKey = null
            },
            onSaveManualCashExpense = effectiveOnSaveManualCashExpense,
            onSaveManualCashWithCategoryKey = effectiveOnSaveManualCashWithCategoryKey,
            onSaveManualRecurringTemplate = effectiveOnSaveManualRecurringTemplate,
            onDeleteManualCashExpense = { expenseId ->
                effectiveOnDeleteManualCashExpense(expenseId)
                if (state.selectedTransactionId == expenseId) {
                    onSelectTransaction(null)
                }
            },
            onDismissManualRecurringSheet = {
                showManualRecurringSheet = false
                editingManualRecurringTemplate = null
            },
            onDeleteManualRecurringTemplate = effectiveOnDeleteManualRecurringTemplate,
        )

        val editingDueTarget = editingDueManualOccurrence
        if (editingDueTarget != null && !state.isFinanceLocked) {
            val knownMerchantNames =
                remember(
                    summary.allTransactions,
                    state.exactMerchantRuleActions,
                    state.merchantPatternRules,
                ) {
                    collectKnownMerchantNames(
                        allTransactions = summary.allTransactions,
                        exactRuleActions = state.exactMerchantRuleActions,
                        patternRules = state.merchantPatternRules,
                    )
                }
            val prefilledExpense =
                remember(editingDueTarget) {
                    PassbookManualRecurringScheduleEngine.buildManualCashExpenseForOccurrence(
                        template = editingDueTarget.template,
                        dueDate = editingDueTarget.dueDate,
                    )
                }
            PassbookManualCashEditorSheet(
                existingExpense = prefilledExpense,
                defaultEpochMillis = prefilledExpense.occurredAtEpochMillis,
                hideBalances = hideBalances,
                customCategories = state.customCategories,
                initialCategoryKey = editingDueTarget.template.categoryKey,
                allowRepeatToggle = false,
                allowSaveAndAddAnother = false,
                availableAccounts = summary.accounts,
                manualAccounts = state.manualAccounts,
                accountNicknames = state.accountNicknames,
                knownMerchantNames = knownMerchantNames,
                onDismiss = { editingDueManualOccurrence = null },
                onSave = { editedExpense ->
                    effectiveOnConfirmEditedDueManualRecurringOccurrence(
                        editingDueTarget,
                        editedExpense,
                        editedExpense.category?.let(PassbookCategoryKey::of),
                    )
                },
                onSaveWithCategoryKey = { editedExpense, categoryKey ->
                    effectiveOnConfirmEditedDueManualRecurringOccurrence(
                        editingDueTarget,
                        editedExpense,
                        categoryKey,
                    )
                },
            )
        }

        val historyAccount =
            historySheetAccountId?.let { targetId ->
                summary.accounts.firstOrNull { it.accountId == targetId }
            }
        if (historyAccount != null && !state.isFinanceLocked) {
            PassbookAccountBalanceHistoryHost(
                account = historyAccount,
                accountDisplayLabel = resolveAccountDisplayName(historyAccount, effectiveState.accountNicknames),
                fallbackTransactions = summary.allTransactions,
                hideBalances = hideBalances,
                referenceTimeMillis = effectiveState.referenceTimeMillis,
                onLoadAccountHistoryTransactions = onLoadAccountHistoryTransactions,
                onSelectTransaction = { txnId ->
                    historySheetAccountId = null
                    onSelectTransaction(txnId)
                },
                onDismiss = { historySheetAccountId = null },
            )
        }

        val showAccountsOrFxModal = showManageAccountsSheet || accountsFxModalState.hasActiveModal
        if (showAccountsOrFxModal && !state.isFinanceLocked) {
            PassbookManageAccountsAndFxModalsHost(
                state = effectiveState,
                visibleAccounts = summary.accounts,
                hideBalances = hideBalances,
                showManageAccountsSheet = showManageAccountsSheet,
                openInCashEditMode = openManageAccountsInCashEditMode,
                openInManualAddMode = openManageAccountsInManualAddMode,
                initialManualAccountSide = openManageAccountsInitialSide,
                editManualAccountId = openManageAccountsEditManualAccountId,
                accountsFxModalState = accountsFxModalState,
                snackbarHostState = snackbarHostState,
                onDismissManageAccounts = {
                    showManageAccountsSheet = false
                    openManageAccountsInCashEditMode = false
                    openManageAccountsInManualAddMode = false
                    openManageAccountsInitialSide = PassbookManualAccountSide.ASSET
                    openManageAccountsEditManualAccountId = null
                    if (returnToDebtPlannerOnManageAccountsDismiss) {
                        returnToDebtPlannerOnManageAccountsDismiss = false
                        showDebtPayoffPlannerSheet = true
                    }
                },
                onCloseManageAccountsForSubModal = {
                    showManageAccountsSheet = false
                    openManageAccountsInCashEditMode = false
                    openManageAccountsInManualAddMode = false
                    openManageAccountsInitialSide = PassbookManualAccountSide.ASSET
                    openManageAccountsEditManualAccountId = null
                    returnToDebtPlannerOnManageAccountsDismiss = false
                },
                onSetAccountHidden =
                    wrapAccountHiddenWithUndo(
                        isFinanceLocked = state.isFinanceLocked,
                        hiddenMessage = resources.getString(R.string.passbook_account_hidden_snackbar),
                        setHidden = effectiveOnSetAccountHidden,
                        showUndoSnackbar = showQuickActionUndoSnackbar,
                    ),
                onRestoreAllHiddenAccounts = effectiveOnRestoreAllHiddenAccounts,
                onSetAccountNickname = effectiveOnSetAccountNickname,
                onSetCreditCardConfig = effectiveOnSetCreditCardConfig,
                onSetCashWalletOpeningBalance = effectiveOnSetCashWalletOpeningBalance,
                onClearCashWalletOpeningBalance = effectiveOnClearCashWalletOpeningBalance,
                onCreateManualAccount = onCreateManualAccount,
                onUpdateManualAccount = onUpdateManualAccount,
                onSetManualAccountHidden =
                    wrapAccountHiddenWithUndo(
                        isFinanceLocked = state.isFinanceLocked,
                        hiddenMessage = resources.getString(R.string.passbook_account_hidden_snackbar),
                        setHidden = effectiveOnSetManualAccountHidden,
                        showUndoSnackbar = showQuickActionUndoSnackbar,
                    ),
                onDeleteManualAccount = effectiveOnDeleteManualAccount,
                onDeleteManualCashExpense = effectiveOnDeleteManualCashExpense,
                onSaveOfflineFxRate = effectiveOnSaveOfflineFxRate,
                onRemoveOfflineFxRate = effectiveOnRemoveOfflineFxRate,
            )
        }

        if (showMerchantRulesSheet && !state.isFinanceLocked) {
            PassbookMerchantRulesSheetHost(
                state = effectiveState,
                initialDraftPattern = merchantRulesInitialPattern,
                onSaveMerchantRule = onSaveMerchantRule,
                onSaveMultiActionMerchantRule = onSaveMultiActionMerchantRule,
                onDeleteMerchantRule = onDeleteMerchantRule,
                onApplyMerchantRuleRetroactively = onApplyMerchantRuleRetroactively,
                onApplyMultiActionMerchantRuleRetroactively = onApplyMultiActionMerchantRuleRetroactively,
                onDismiss = {
                    showMerchantRulesSheet = false
                    merchantRulesInitialPattern = ""
                },
            )
        }

        if (selectedTxn != null && !state.isFinanceLocked) {
            PassbookTransactionDetailHost(
                selectedTxn = selectedTxn,
                state = state,
                effectiveState = effectiveState,
                allTransactions = summary.allTransactions,
                hideBalances = hideBalances,
                onSelectTransaction = onSelectTransaction,
                onOpenMerchantRules = { initialPattern ->
                    onSelectTransaction(null)
                    merchantRulesInitialPattern = initialPattern
                    showMerchantRulesSheet = true
                },
                onLinkRefund = effectiveOnLinkRefund,
                onUnlinkRefund = effectiveOnUnlinkRefund,
                onMarkOrEditIou = { existingIou, sourceTxn ->
                    editingIouEntry = existingIou
                    iouEditorSourceTransaction = sourceTxn
                    showIouEditor = true
                },
                onSplitBill = { txn -> splitBillSourceTransaction = txn },
                onShareIouSummary = onShareIouSummary,
                onSetCategoryKeyOverride = onSetCategoryKeyOverride,
                onSetCategoryOverride = onSetCategoryOverride,
                effectiveOnSaveManualCashExpense = effectiveOnSaveManualCashExpense,
                effectiveOnSetCategoryKeyOverride = effectiveOnSetCategoryKeyOverride,
                effectiveOnSetCategoryOverride = effectiveOnSetCategoryOverride,
                effectiveOnSetMerchantCategoryRule = effectiveOnSetMerchantCategoryRule,
                effectiveOnAddCustomCategory = effectiveOnAddCustomCategory,
                effectiveOnAddCustomCategoryWithVisuals = effectiveOnAddCustomCategoryWithVisuals,
                effectiveOnDeleteCustomCategory = effectiveOnDeleteCustomCategory,
                effectiveOnAddCategoryGroup = effectiveOnAddCategoryGroup,
                effectiveOnRenameCategoryGroup = effectiveOnRenameCategoryGroup,
                effectiveOnDeleteCategoryGroup = effectiveOnDeleteCategoryGroup,
                effectiveOnSaveTransactionAnnotation = effectiveOnSaveTransactionAnnotation,
                effectiveOnSaveTransactionSpendAnnotation = effectiveOnSaveTransactionSpendAnnotation,
                effectiveOnSaveTransactionCategorySplitsAnnotation = effectiveOnSaveTransactionCategorySplitsAnnotation,
                effectiveOnSaveTransactionBilledInrOverride = effectiveOnSaveTransactionBilledInrOverride,
                onOpenOfflineFxRates = { currencyCode ->
                    accountsFxModalState.openOfflineFxRates(currencyCode)
                },
                onEditManualCash = { expenseToEdit ->
                    onSelectTransaction(null)
                    duplicateManualCashDraft = null
                    duplicateManualCashCategoryKey = null
                    editingManualCashExpense = expenseToEdit
                    showManualCashEditor = true
                },
                onDuplicateTransaction = { draft, categoryKey ->
                    onSelectTransaction(null)
                    editingManualCashExpense = null
                    duplicateManualCashDraft = draft
                    duplicateManualCashCategoryKey = categoryKey
                    showManualCashEditor = true
                },
                onDeleteManualCash = { expense -> pendingDeleteManualCashExpense = expense },
                onMergeManualCash = { txn ->
                    onSelectTransaction(null)
                    duplicateMergeController.openDetailMergeTarget(txn.id)
                },
                mergedDuplicateEntries = duplicateMergeController.effectiveMergedDuplicateEntries,
                onUnmergeDuplicateLink = duplicateMergeController.onUnmergeDuplicateLink,
                onApplyOverride = onApplyOverride,
                onApplyOverrideWithAmount = onApplyOverrideWithAmount,
                onOpenSourceSms = onOpenSourceSms,
                receiptPickerLaunchers = receiptPickerLaunchers,
            )
        }

        PassbookSecondaryDialogsHost(
            isFinanceLocked = state.isFinanceLocked,
            effectiveState = effectiveState,
            hideBalances = hideBalances,
            showAmountFilterDialog = showAmountFilterDialog,
            onDismissAmountFilterDialog = { showAmountFilterDialog = false },
            onSetAmountRangeFilter = effectiveOnSetAmountRangeFilter,
            onToggleCurrencyFilter = effectiveOnToggleCurrencyFilter,
            showCustomRangeDialog = showCustomRangeDialog,
            onDismissCustomRangeDialog = { showCustomRangeDialog = false },
            onSelectPeriodScope = effectiveOnSelectPeriodScope,
            showIntrusionLogSheet = showIntrusionLogSheet,
            canShowFinanceIntrusionAudit = canShowFinanceIntrusionAudit,
            intrusionAuditEntries = intrusionAuditEntries,
            onClearIntrusionHistory = onClearIntrusionHistory,
            onDismissIntrusionLogSheet = { showIntrusionLogSheet = false },
            formatIntrusionTimestamp = formatIntrusionTimestamp,
            pendingDeleteManualCashExpense = pendingDeleteManualCashExpense,
            onDismissDeleteManualCash = { pendingDeleteManualCashExpense = null },
            onConfirmDeleteManualCash = { expenseId ->
                effectiveOnDeleteManualCashExpense(expenseId)
                pendingDeleteManualCashExpense = null
                if (state.selectedTransactionId == expenseId) {
                    onSelectTransaction(null)
                }
            },
        )

        PassbookBulkAndDuplicateModalsHost(
            isFinanceLocked = state.isFinanceLocked,
            selectedTransactionIds = effectiveSelectedTransactionIds,
            showBulkCategorySheet = showBulkCategorySheet,
            onDismissBulkCategorySheet = { showBulkCategorySheet = false },
            showBulkTagSheet = showBulkTagSheet,
            onDismissBulkTagSheet = { showBulkTagSheet = false },
            customCategories = state.customCategories,
            availableTags = effectiveState.availableTags,
            onBulkSetCategoryKeyOverride = onBulkSetCategoryKeyOverride,
            onBulkAddTags = onBulkAddTags,
            onApplyLocalBulkResult = { kind, undoAction ->
                localSelectedTransactionIds = emptySet()
                localSelectionModeActive = false
                localBulkFeedbackSeq += 1L
                localBulkFeedback =
                    PassbookBulkActionFeedback(
                        id = localBulkFeedbackSeq,
                        kind = kind,
                        undoAction = undoAction,
                    )
            },
            showDuplicateReviewSheet = duplicateMergeController.showDuplicateReviewSheet,
            onDismissDuplicateReviewSheet = duplicateMergeController.dismissDuplicateReviewSheet,
            duplicateCandidatePairs = effectiveState.duplicateCandidatePairs,
            bulkMergePreviewPair = duplicateMergeController.bulkMergePreviewPair,
            onDismissBulkMergePreview = duplicateMergeController.dismissBulkMergePreview,
            detailMergeTargetTransaction = duplicateMergeController.detailMergeTargetTransaction,
            onDismissDetailMergeTarget = duplicateMergeController.dismissDetailMergeTarget,
            allTransactions = summary.allTransactions,
            annotations = effectiveState.transactionAnnotations,
            hideBalances = hideBalances,
            onMergeDuplicateTransactions = duplicateMergeController.onMergeDuplicateTransactions,
            onDismissDuplicatePair = duplicateMergeController.onDismissDuplicatePair,
            activeMergeFeedback = duplicateMergeController.activeInSheetMergeFeedback,
            onUndoMerge = duplicateMergeController.onUndoBulkAction,
            onDismissMergeFeedback = duplicateMergeController.onDismissBulkActionFeedback,
            mergeErrorMessage = duplicateMergeController.activeInSheetMergeErrorMessage,
            onDismissMergeError = duplicateMergeController.onDismissDuplicateMergeError,
            mergedDuplicateEntries = duplicateMergeController.effectiveMergedDuplicateEntries,
            onUnmergeDuplicateLink = duplicateMergeController.onUnmergeDuplicateLink,
            onOpenDetailMergePreview = duplicateMergeController.openMergePreviewPair,
        )

        PassbookScreenSnackbarHost(
            snackbarHostState = snackbarHostState,
            unavailableTransactionId = state.unavailableSelectedTransactionId,
            isFinanceLocked = state.isFinanceLocked,
            onClearSelection = onSelectTransaction,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

private fun hasRecurringCommitmentOverride(
    item: PassbookRecurringBillItem,
    activeOverride: PassbookRecurringCommitmentOverride?,
): Boolean {
    val itemHasOverride =
        item.lifecycleState != PassbookCommitmentLifecycleState.ACTIVE ||
            item.remainingInstallments != null ||
            !item.reminderEnabled ||
            item.reminderLeadDays != null
    val persistedHasOverride =
        activeOverride?.let {
            it.lifecycleState != PassbookCommitmentLifecycleState.ACTIVE ||
                it.remainingInstallments != null ||
                it.cadenceOverride != null ||
                it.commitmentKindOverride != null ||
                !it.reminderEnabled ||
                it.reminderLeadDays != null
        } == true
    return itemHasOverride || persistedHasOverride
}

@Suppress("LongParameterList")
@Composable
private fun PassbookRecurringAndMonthStartModalsHost(
    isFinanceLocked: Boolean,
    effectiveState: PassbookUiState,
    hideBalances: Boolean,
    managingRecurringCommitment: PassbookRecurringBillItem?,
    onDismissRecurringCommitment: () -> Unit,
    onUpdateRecurringCommitmentOverride: (String, PassbookCommitmentLifecycleState, Int?, PassbookRecurringCadence?) -> Unit,
    onClearRecurringOverride: (String) -> Unit,
    showFinancialMonthStartDayDialog: Boolean,
    onDismissFinancialMonthStartDayDialog: () -> Unit,
    onSetFinancialMonthStartDay: (Int) -> Unit,
) {
    if (isFinanceLocked) return
    if (managingRecurringCommitment != null) {
        val activeOverride = effectiveState.recurringCommitmentOverrides[managingRecurringCommitment.merchantKey]
        val hasRecurringOverride = hasRecurringCommitmentOverride(managingRecurringCommitment, activeOverride)
        val context = androidx.compose.ui.platform.LocalContext.current
        val recurringRenewalCallbacks = LocalPassbookRecurringRenewalCallbacks.current
        PassbookRecurringCommitmentSheet(
            item = managingRecurringCommitment,
            hideBalances = hideBalances,
            initialCadenceOverride = activeOverride?.cadenceOverride,
            initialReminderEnabled = activeOverride?.reminderEnabled ?: managingRecurringCommitment.reminderEnabled,
            initialReminderLeadDays = activeOverride?.reminderLeadDays ?: managingRecurringCommitment.reminderLeadDays,
            hasOverride = hasRecurringOverride,
            onDismiss = onDismissRecurringCommitment,
            onSave = { lifecycleState, remainingInstallments ->
                onUpdateRecurringCommitmentOverride(
                    managingRecurringCommitment.merchantKey,
                    lifecycleState,
                    remainingInstallments,
                    activeOverride?.cadenceOverride,
                )
            },
            onSaveAll = { lifecycleState, remainingInstallments, cadenceOverride ->
                onUpdateRecurringCommitmentOverride(
                    managingRecurringCommitment.merchantKey,
                    lifecycleState,
                    remainingInstallments,
                    cadenceOverride,
                )
            },
            onSaveReminderSettings = { reminderEnabled, reminderLeadDays ->
                val handler = recurringRenewalCallbacks?.onSetRecurringCommitmentReminderSettings
                if (handler != null) {
                    handler(
                        managingRecurringCommitment.merchantKey,
                        reminderEnabled,
                        reminderLeadDays,
                    )
                } else {
                    PassbookRecurringCommitmentStoreRegistry
                        .getOrCreate(context)
                        .setReminderSettings(
                            merchantKey = managingRecurringCommitment.merchantKey,
                            reminderEnabled = reminderEnabled,
                            reminderLeadDays = reminderLeadDays,
                        )
                }
            },
            onReset = { onClearRecurringOverride(managingRecurringCommitment.merchantKey) },
        )
    }

    if (showFinancialMonthStartDayDialog) {
        val previewYearMonth =
            effectiveState.selectedYearMonth
                ?: effectiveState.availableYearMonths.lastOrNull()
                ?: SmsDateFormatter.financialCycleYearMonthOf(
                    effectiveState.referenceTimeMillis,
                    effectiveState.financialMonthStartDay,
                )
        PassbookFinancialMonthStartDayDialog(
            initialStartDay = effectiveState.financialMonthStartDay,
            previewYearMonth = previewYearMonth,
            onDismiss = onDismissFinancialMonthStartDayDialog,
            onApply = { selectedDay ->
                onDismissFinancialMonthStartDayDialog()
                onSetFinancialMonthStartDay(selectedDay)
            },
        )
    }
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
private fun PassbookTransactionDetailHost(
    selectedTxn: FinancialTransaction,
    state: PassbookUiState,
    effectiveState: PassbookUiState,
    allTransactions: List<FinancialTransaction>,
    hideBalances: Boolean,
    onSelectTransaction: (String?) -> Unit,
    onOpenMerchantRules: (String) -> Unit,
    onLinkRefund: (String, String, Long) -> Unit,
    onUnlinkRefund: (String, String) -> Unit,
    onMarkOrEditIou: (PassbookIouEntry?, FinancialTransaction?) -> Unit,
    onSplitBill: (FinancialTransaction) -> Unit,
    onShareIouSummary: ((String) -> ActivityLaunchResult)? = null,
    onSetCategoryKeyOverride: ((String, PassbookCategoryKey?) -> Unit)?,
    onSetCategoryOverride: ((String, PassbookExpenseCategory?) -> Unit)?,
    effectiveOnSaveManualCashExpense: (ManualCashExpense) -> Unit,
    effectiveOnSetCategoryKeyOverride: (String, PassbookCategoryKey?) -> Unit,
    effectiveOnSetCategoryOverride: (String, PassbookExpenseCategory?) -> Unit,
    effectiveOnSetMerchantCategoryRule: (String, PassbookCategoryKey?) -> Unit,
    effectiveOnAddCustomCategory: (String) -> PassbookCustomCategoryCreateResult,
    effectiveOnAddCustomCategoryWithVisuals: (String, String, String, String) -> PassbookCustomCategoryCreateResult,
    effectiveOnDeleteCustomCategory: (String) -> Unit,
    effectiveOnAddCategoryGroup: (String, String, String) -> PassbookCategoryGroupSaveResult,
    effectiveOnRenameCategoryGroup: (String, String, String?, String?) -> PassbookCategoryGroupSaveResult,
    effectiveOnDeleteCategoryGroup: (String) -> Boolean,
    effectiveOnSaveTransactionAnnotation: (String, String, List<String>) -> Unit,
    effectiveOnSaveTransactionSpendAnnotation: (String, String, List<String>, Boolean, Long?) -> Unit,
    effectiveOnSaveTransactionCategorySplitsAnnotation: (
        String,
        String,
        List<String>,
        Boolean,
        Long?,
        List<TransactionCategorySplit>,
    ) -> Unit,
    effectiveOnSaveTransactionBilledInrOverride: (String, Long?) -> Unit,
    onOpenOfflineFxRates: (String) -> Unit,
    onEditManualCash: (ManualCashExpense) -> Unit,
    onDuplicateTransaction: ((ManualCashExpense, PassbookCategoryKey?) -> Unit)? = null,
    onDeleteManualCash: (ManualCashExpense) -> Unit,
    onMergeManualCash: (FinancialTransaction) -> Unit,
    mergedDuplicateEntries: List<PassbookMergedDuplicateEntry> = emptyList(),
    onUnmergeDuplicateLink: ((String) -> Unit)? = null,
    onApplyOverride: (String, FinancialTransactionState, String?) -> Unit,
    onApplyOverrideWithAmount: ((String, FinancialTransactionState, String?, Long?) -> Unit)?,
    onOpenSourceSms: (String) -> Unit,
    receiptPickerLaunchers: PassbookReceiptPickerLaunchers,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val selectedManualExpense =
        remember(state.manualCashExpenses, selectedTxn.id) {
            state.manualCashExpenses.firstOrNull { it.id == selectedTxn.id }
        }
    val currentCategoryKeyOverride =
        if (selectedManualExpense != null) {
            state.effectiveCategoryKeyOverrides[selectedTxn.id]
                ?: selectedManualExpense.category?.let(PassbookCategoryKey::of)
        } else {
            state.effectiveCategoryKeyOverrides[selectedTxn.id]
        }
    val merchantRuleKey = PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(selectedTxn)
    val legacyMerchantRuleKey = normalizeMerchantRuleKey(selectedTxn.merchantNormalized)
    val linkedIouSummaries = effectiveState.iouLedgerSummary.entriesBySourceTransactionId[selectedTxn.id].orEmpty()
    val primaryLinkedIou = linkedIouSummaries.firstOrNull()
    val isReconciled =
        (
            effectiveState.transactionAnnotations[selectedTxn.id]?.reconciliationStatus
                ?: TransactionReconciliationStatus.UNCLEARED
        ) == TransactionReconciliationStatus.RECONCILED
    var pendingReconciledAction by remember(selectedTxn.id) { mutableStateOf<(() -> Unit)?>(null) }

    fun guardReconciledEdit(action: () -> Unit) {
        if (isReconciled) {
            pendingReconciledAction = action
        } else {
            action()
        }
    }
    TransactionDetailOverlay(
        transaction = selectedTxn,
        sourceSms = state.selectedSourceSms,
        hideBalances = hideBalances,
        currentCategoryKeyOverride = currentCategoryKeyOverride,
        customCategories = state.customCategories,
        activeMerchantRuleKey =
            state.merchantCategoryRules[merchantRuleKey]
                ?: state.merchantCategoryRules[legacyMerchantRuleKey],
        merchantPatternRules = effectiveState.merchantPatternRules,
        onOpenMerchantRules = onOpenMerchantRules,
        annotation = state.transactionAnnotations[selectedTxn.id],
        manualCashExpense = selectedManualExpense,
        allTransactions = allTransactions,
        refundLinks = state.refundLinks,
        onLinkRefund = onLinkRefund,
        onUnlinkRefund = onUnlinkRefund,
        linkedIouSummaries = linkedIouSummaries,
        onMarkOrEditIou = {
            val existingIou = primaryLinkedIou?.entry
            onMarkOrEditIou(existingIou, if (existingIou == null) selectedTxn else null)
        },
        onSplitBill =
            if (selectedTxn.direction == TransactionDirection.DEBIT) {
                { onSplitBill(selectedTxn) }
            } else {
                null
            },
        onShareSplitSummary =
            if (onShareIouSummary != null && linkedIouSummaries.isNotEmpty()) {
                { isSheetRevealed ->
                    if (!hideBalances || isSheetRevealed) {
                        onShareIouSummary(
                            PassbookIouTextFormatter.formatBillSplitSummaryText(
                                resources = resources,
                                merchantName = selectedTxn.merchantDisplayName,
                                totalAmountPaise = selectedTxn.amountPaise,
                                currencyCode = selectedTxn.currencyCode,
                                summaries = linkedIouSummaries,
                            ),
                        )
                    } else {
                        ActivityLaunchResult.SecurityDenied
                    }
                }
            } else {
                null
            },
        onOpenPairedTransaction = { pairedId -> onSelectTransaction(pairedId) },
        onSelectCategoryKeyOverride = { categoryKey ->
            guardReconciledEdit {
                if (selectedManualExpense != null) {
                    if (onSetCategoryKeyOverride != null) {
                        onSetCategoryKeyOverride(selectedTxn.id, categoryKey)
                    } else if (categoryKey != null && categoryKey.isCustom) {
                        effectiveOnSaveManualCashExpense(selectedManualExpense.copy(category = null))
                        effectiveOnSetCategoryKeyOverride(selectedTxn.id, categoryKey)
                    } else if (onSetCategoryOverride != null) {
                        onSetCategoryOverride(selectedTxn.id, categoryKey?.builtInOrNull)
                    } else {
                        effectiveOnSaveManualCashExpense(
                            selectedManualExpense.copy(category = categoryKey?.builtInOrNull),
                        )
                        PassbookCategoryOverrideStoreRegistry
                            .getOrCreate(context)
                            .setCategoryKeyOverride(selectedTxn.id, null)
                    }
                } else if (onSetCategoryKeyOverride != null) {
                    onSetCategoryKeyOverride(selectedTxn.id, categoryKey)
                } else if (categoryKey == null || categoryKey.builtInOrNull != null) {
                    effectiveOnSetCategoryOverride(selectedTxn.id, categoryKey?.builtInOrNull)
                } else {
                    effectiveOnSetCategoryKeyOverride(selectedTxn.id, categoryKey)
                }
            }
        },
        onSetMerchantCategoryRule = effectiveOnSetMerchantCategoryRule,
        onAddCustomCategory = effectiveOnAddCustomCategory,
        onAddCustomCategoryWithVisuals = effectiveOnAddCustomCategoryWithVisuals,
        onDeleteCustomCategory = effectiveOnDeleteCustomCategory,
        customCategoryGroups = effectiveState.customCategoryGroups,
        onAddCategoryGroup = effectiveOnAddCategoryGroup,
        onRenameCategoryGroup = effectiveOnRenameCategoryGroup,
        onDeleteCategoryGroup = effectiveOnDeleteCategoryGroup,
        onSaveAnnotation = { note, tags ->
            guardReconciledEdit {
                effectiveOnSaveTransactionAnnotation(selectedTxn.id, note, tags)
            }
        },
        onSaveSpendAnnotation = { note, tags, excludedFromSpend, personalSharePaise ->
            guardReconciledEdit {
                effectiveOnSaveTransactionSpendAnnotation(
                    selectedTxn.id,
                    note,
                    tags,
                    excludedFromSpend,
                    personalSharePaise,
                )
            }
        },
        onSaveCategorySplitsAnnotation = { note, tags, excludedFromSpend, personalSharePaise, categorySplits ->
            guardReconciledEdit {
                effectiveOnSaveTransactionCategorySplitsAnnotation(
                    selectedTxn.id,
                    note,
                    tags,
                    excludedFromSpend,
                    personalSharePaise,
                    categorySplits,
                )
            }
        },
        offlineFxRates = effectiveState.offlineFxRates,
        onSaveBilledInrOverride = { billedInrOverridePaise ->
            guardReconciledEdit {
                effectiveOnSaveTransactionBilledInrOverride(selectedTxn.id, billedInrOverridePaise)
            }
        },
        onOpenOfflineFxRates = onOpenOfflineFxRates,
        onEditManualCash =
            selectedManualExpense?.let {
                { expenseToEdit -> guardReconciledEdit { onEditManualCash(expenseToEdit) } }
            },
        onDuplicateTransaction = onDuplicateTransaction,
        referenceTimeMillis = effectiveState.referenceTimeMillis,
        onDeleteManualCash =
            selectedManualExpense?.let { expense ->
                { guardReconciledEdit { onDeleteManualCash(expense) } }
            },
        onMergeManualCash =
            selectedManualExpense?.let {
                { onMergeManualCash(selectedTxn) }
            },
        mergedDuplicateEntries =
            remember(mergedDuplicateEntries, selectedTxn.id) {
                mergedDuplicateEntries.filter { it.link.keptTransactionId == selectedTxn.id }
            },
        onUnmergeDuplicateLink = onUnmergeDuplicateLink,
        onDismiss = { onSelectTransaction(null) },
        onSaveOverride = { newState, newMerchant ->
            guardReconciledEdit {
                onApplyOverride(selectedTxn.id, newState, newMerchant)
            }
        },
        onSaveOverrideWithAmount =
            if (onApplyOverrideWithAmount != null) {
                { newState, newMerchant, newAmountPaise ->
                    guardReconciledEdit {
                        onApplyOverrideWithAmount(selectedTxn.id, newState, newMerchant, newAmountPaise)
                    }
                }
            } else {
                null
            },
        onOpenSourceSms = onOpenSourceSms,
        receiptPickerLaunchers = receiptPickerLaunchers,
    )
    if (pendingReconciledAction != null) {
        ReconciledTransactionEditConfirmDialog(
            onConfirm = {
                val action = pendingReconciledAction
                pendingReconciledAction = null
                action?.invoke()
            },
            onDismiss = { pendingReconciledAction = null },
        )
    }
}

@Suppress("LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun PassbookSecondaryDialogsHost(
    isFinanceLocked: Boolean,
    effectiveState: PassbookUiState,
    hideBalances: Boolean,
    showAmountFilterDialog: Boolean,
    onDismissAmountFilterDialog: () -> Unit,
    onSetAmountRangeFilter: (Long?, Long?) -> Unit,
    onToggleCurrencyFilter: (String) -> Unit,
    showCustomRangeDialog: Boolean,
    onDismissCustomRangeDialog: () -> Unit,
    onSelectPeriodScope: (PassbookPeriodScope) -> Unit,
    showIntrusionLogSheet: Boolean,
    canShowFinanceIntrusionAudit: Boolean,
    intrusionAuditEntries: List<PinIntrusionAuditEntry>,
    onClearIntrusionHistory: () -> Unit,
    onDismissIntrusionLogSheet: () -> Unit,
    formatIntrusionTimestamp: ((Long) -> String)?,
    pendingDeleteManualCashExpense: ManualCashExpense?,
    onDismissDeleteManualCash: () -> Unit,
    onConfirmDeleteManualCash: (String) -> Unit,
) {
    if (showAmountFilterDialog && !isFinanceLocked) {
        PassbookAmountFilterDialog(
            initialMinPaise = effectiveState.minAmountPaise,
            initialMaxPaise = effectiveState.maxAmountPaise,
            hideBalances = effectiveState.hideBalances,
            selectedCurrencyCode = effectiveState.selectedCurrencyCode,
            availableCurrencyCodes = effectiveState.availableCurrencyCodes,
            onDismiss = onDismissAmountFilterDialog,
            onApply = { minPaise, maxPaise ->
                onSetAmountRangeFilter(minPaise, maxPaise)
            },
            onApplyWithCurrency = { minPaise, maxPaise, targetCurrencyCode ->
                if (targetCurrencyCode != null &&
                    !effectiveState.selectedCurrencyCode.equals(targetCurrencyCode, ignoreCase = true)
                ) {
                    onToggleCurrencyFilter(targetCurrencyCode)
                }
                onSetAmountRangeFilter(minPaise, maxPaise)
            },
        )
    }

    if (showCustomRangeDialog && !isFinanceLocked) {
        val anchorYm =
            effectiveState.selectedYearMonth
                ?: effectiveState.availableYearMonths.lastOrNull()
                ?: SmsDateFormatter.yearMonthOf(effectiveState.referenceTimeMillis)
        val existingCustom = effectiveState.periodScope as? PassbookPeriodScope.CustomRange
        PassbookCustomDateRangeDialog(
            initialStartDate = existingCustom?.startDate ?: anchorYm.atDay(1),
            initialEndDate = existingCustom?.endDate ?: anchorYm.atEndOfMonth(),
            onDismiss = onDismissCustomRangeDialog,
            onApply = { startDate, endDate ->
                val (normStart, normEnd) =
                    if (startDate.isAfter(endDate)) endDate to startDate else startDate to endDate
                onSelectPeriodScope(PassbookPeriodScope.CustomRange(normStart, normEnd))
                onDismissCustomRangeDialog()
            },
        )
    }

    if (showIntrusionLogSheet && canShowFinanceIntrusionAudit && intrusionAuditEntries.isNotEmpty()) {
        FinanceIntrusionHistorySheet(
            entries = intrusionAuditEntries,
            onClearHistory = onClearIntrusionHistory,
            onDismiss = onDismissIntrusionLogSheet,
            formatTimestamp = formatIntrusionTimestamp,
        )
    }

    if (pendingDeleteManualCashExpense != null && !isFinanceLocked) {
        ManualCashDeleteConfirmDialog(
            expense = pendingDeleteManualCashExpense,
            hideBalances = hideBalances,
            onDismiss = onDismissDeleteManualCash,
            onConfirmDelete = { onConfirmDeleteManualCash(pendingDeleteManualCashExpense.id) },
        )
    }
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun PassbookIouAndSplitModalsHost(
    iouLedgerSummary: PassbookIouLedgerSummary,
    candidateTransactions: List<FinancialTransaction>,
    referenceTimeMillis: Long,
    hideBalances: Boolean,
    activeIouSheet: PassbookIouSheetState?,
    onActiveIouSheetChange: (PassbookIouSheetState?) -> Unit,
    showIouEditor: Boolean,
    editingIouEntry: PassbookIouEntry?,
    iouEditorSourceTransaction: FinancialTransaction?,
    onOpenIouEditorForEntry: (PassbookIouEntry) -> Unit,
    onDismissIouEditor: () -> Unit,
    splitBillSourceTransaction: FinancialTransaction?,
    onDismissSplitBill: () -> Unit,
    onCreateIouEntry: (String, PassbookIouDirection, Long, String?, Long?, String?, String) -> Unit,
    onUpdateIouEntry: (String, String, PassbookIouDirection, Long, Long?, String?, String) -> Unit,
    onDeleteIouEntry: (String) -> Unit,
    onRecordIouSettlement: (String, Long, String?, String?) -> Unit,
    onDeleteIouSettlement: (String) -> Unit,
    onSettleAllCounterpartyIous: (String, String, String?) -> Unit,
    onDraftIouReminderSms: ((String) -> Unit)? = null,
    onShareIouSummary: ((String) -> ActivityLaunchResult)? = null,
    onSaveTransactionBillSplit: (
        String,
        Long,
        PassbookSplitMode,
        String,
        List<PassbookSplitBatchParticipant>,
        String?,
        Set<String>,
    ) -> PassbookSplitBatchSaveResult,
    onClearTransactionBillSplit: (String, Set<String>) -> PassbookSplitBatchSaveResult,
    transactionAnnotations: Map<String, TransactionAnnotation>,
    refundLinks: List<RefundLink>,
    snackbarHostState: SnackbarHostState,
) {
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()

    when (val iouSheet = activeIouSheet) {
        is PassbookIouSheetState.Counterparty -> {
            val activeIouCounterparty =
                iouLedgerSummary.counterparties.firstOrNull {
                    it.normalizedCounterpartyKey == iouSheet.counterpartyKey &&
                        it.currencyCode == iouSheet.currencyCode
                }
            if (activeIouCounterparty != null) {
                PassbookIouCounterpartySheet(
                    counterparty = activeIouCounterparty,
                    hideBalances = hideBalances,
                    onDismiss = { onActiveIouSheetChange(null) },
                    onEditEntry = onOpenIouEditorForEntry,
                    onOpenSettlement = { entrySummary ->
                        onActiveIouSheetChange(
                            PassbookIouSheetState.Settlement(
                                iouId = entrySummary.entry.iouId,
                                returnCounterpartyKey = iouSheet.counterpartyKey,
                                returnCurrencyCode = iouSheet.currencyCode,
                            ),
                        )
                    },
                    onSettleAll = { counterpartyKey, currencyCode ->
                        onSettleAllCounterpartyIous(counterpartyKey, currencyCode, null)
                    },
                    onRemindViaSms = onDraftIouReminderSms,
                    onShareSummary = onShareIouSummary,
                )
            }
        }
        is PassbookIouSheetState.Settlement -> {
            val activeSettlingEntry =
                iouLedgerSummary.counterparties
                    .asSequence()
                    .flatMap { it.entries.asSequence() }
                    .firstOrNull { it.entry.iouId == iouSheet.iouId }
            if (activeSettlingEntry != null) {
                PassbookIouSettlementSheet(
                    entrySummary = activeSettlingEntry,
                    candidateTransactions = candidateTransactions,
                    hideBalances = hideBalances,
                    onDismiss = {
                        onActiveIouSheetChange(
                            iouSheet.returnCounterpartyKey?.let { returnKey ->
                                PassbookIouSheetState.Counterparty(
                                    counterpartyKey = returnKey,
                                    currencyCode = iouSheet.returnCurrencyCode ?: activeSettlingEntry.entry.currencyCode,
                                )
                            },
                        )
                    },
                    onRecordSettlement = { iouId, amountPaise, repaymentTxId, note ->
                        onRecordIouSettlement(iouId, amountPaise, repaymentTxId, note)
                        val snackbarMessage =
                            if (hideBalances) {
                                resources.getString(
                                    R.string.passbook_iou_settlement_recorded_snackbar_masked,
                                    activeSettlingEntry.entry.counterpartyName,
                                )
                            } else {
                                val formattedAmount =
                                    InrCurrencyFormatter.formatAmount(
                                        amountMinorUnits = amountPaise,
                                        currencyCode = activeSettlingEntry.entry.currencyCode,
                                    )
                                resources.getString(
                                    R.string.passbook_iou_settlement_recorded_snackbar,
                                    formattedAmount,
                                    activeSettlingEntry.entry.counterpartyName,
                                )
                            }
                        coroutineScope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(message = snackbarMessage)
                        }
                    },
                    onDeleteSettlement = onDeleteIouSettlement,
                )
            }
        }
        null -> Unit
    }

    if (showIouEditor) {
        val targetEntry = editingIouEntry
        val sourceTx = iouEditorSourceTransaction
        PassbookIouEditorDialog(
            existingEntry = targetEntry,
            prefillCounterpartyName = sourceTx?.merchantDisplayName.orEmpty(),
            prefillDirection =
                if (sourceTx?.direction == TransactionDirection.CREDIT) {
                    PassbookIouDirection.BORROWED
                } else {
                    PassbookIouDirection.LENT
                },
            prefillAmountPaise = sourceTx?.amountPaise,
            prefillCurrencyCode = sourceTx?.currencyCode ?: "INR",
            hideBalances = hideBalances,
            referenceTimeMillis = referenceTimeMillis,
            onDismiss = onDismissIouEditor,
            onSave = { counterpartyName, direction, principalPaise, dueDateMillis, note ->
                if (targetEntry == null) {
                    onCreateIouEntry(
                        counterpartyName,
                        direction,
                        principalPaise,
                        sourceTx?.id,
                        dueDateMillis,
                        note,
                        PassbookIouCalculator.normalizeCurrencyCode(sourceTx?.currencyCode),
                    )
                } else {
                    onUpdateIouEntry(
                        targetEntry.iouId,
                        counterpartyName,
                        direction,
                        principalPaise,
                        dueDateMillis,
                        note,
                        targetEntry.currencyCode,
                    )
                }
            },
            onDelete =
                targetEntry?.let {
                    { iouId ->
                        onDeleteIouEntry(iouId)
                        if (activeIouSheet is PassbookIouSheetState.Settlement && activeIouSheet.iouId == iouId) {
                            onActiveIouSheetChange(
                                activeIouSheet.returnCounterpartyKey?.let { returnKey ->
                                    PassbookIouSheetState.Counterparty(
                                        counterpartyKey = returnKey,
                                        currencyCode = activeIouSheet.returnCurrencyCode ?: targetEntry.currencyCode,
                                    )
                                },
                            )
                        }
                    }
                },
        )
    }

    if (splitBillSourceTransaction != null && splitBillSourceTransaction.direction == TransactionDirection.DEBIT) {
        val linkedForSplit =
            iouLedgerSummary.entriesBySourceTransactionId[splitBillSourceTransaction.id]
                .orEmpty()
                .filter { it.entry.direction == PassbookIouDirection.LENT }
        val existingCounterpartyNames =
            remember(iouLedgerSummary.counterparties) {
                iouLedgerSummary.counterparties
                    .map { it.displayName }
                    .distinctBy { PassbookIouCalculator.normalizeCounterpartyKey(it) }
            }
        val existingCategorySplitsForTxn =
            transactionAnnotations[splitBillSourceTransaction.id]?.categorySplits.orEmpty()
        val linkedRefundPaiseForSplitTxn =
            remember(refundLinks, splitBillSourceTransaction.id) {
                refundLinks
                    .filter { it.debitTransactionId == splitBillSourceTransaction.id && it.appliedAmountPaise > 0L }
                    .sumOf { it.appliedAmountPaise }
            }
        PassbookSplitBillSheet(
            transaction = splitBillSourceTransaction,
            existingLinkedIous = linkedForSplit,
            existingCounterpartyNames = existingCounterpartyNames,
            hideBalances = hideBalances,
            onDismiss = onDismissSplitBill,
            onSaveSplit = { splitMode, participants, note, allowDeleteSettledIouIds ->
                val result =
                    onSaveTransactionBillSplit(
                        splitBillSourceTransaction.id,
                        splitBillSourceTransaction.amountPaise,
                        splitMode,
                        PassbookIouCalculator.normalizeCurrencyCode(splitBillSourceTransaction.currencyCode),
                        participants,
                        note,
                        allowDeleteSettledIouIds,
                    )
                if (result is PassbookSplitBatchSaveResult.Saved) {
                    val selfSharePaise =
                        PassbookBillSplitCalculator.computeSelfSharePaise(
                            totalAmountPaise = splitBillSourceTransaction.amountPaise,
                            counterpartyEntries = result.entries,
                        )
                    val excludedFromSpend = selfSharePaise <= 0L
                    val nextPersonalSharePaise =
                        if (excludedFromSpend || selfSharePaise >= splitBillSourceTransaction.amountPaise) {
                            null
                        } else {
                            selfSharePaise
                        }
                    val targetEffectiveSpendPaise =
                        computeTargetEffectiveSpendPaise(
                            transactionAmountPaise = splitBillSourceTransaction.amountPaise,
                            excludedFromSpend = excludedFromSpend,
                            personalSharePaise = nextPersonalSharePaise,
                            linkedRefundPaise = linkedRefundPaiseForSplitTxn,
                        )
                    val reconciliationStatus =
                        reconcileCategorySplitsForEffectiveSpend(
                            existingCategorySplits = existingCategorySplitsForTxn,
                            targetEffectiveSpendPaise = targetEffectiveSpendPaise,
                        ).status
                    onDismissSplitBill()
                    val peopleWord =
                        resources.getString(
                            if (participants.size == 1) {
                                R.string.passbook_detail_split_person_singular
                            } else {
                                R.string.passbook_detail_split_person_plural
                            },
                        )
                    val snackbarResId =
                        when (reconciliationStatus) {
                            PassbookCategorySplitReconciliationStatus.UNCHANGED -> R.string.passbook_split_saved_snackbar
                            PassbookCategorySplitReconciliationStatus.RESCALED ->
                                R.string.passbook_split_saved_category_splits_rescaled_snackbar
                            PassbookCategorySplitReconciliationStatus.CLEARED ->
                                R.string.passbook_split_saved_category_splits_cleared_snackbar
                        }
                    val msg = resources.getString(snackbarResId, participants.size, peopleWord)
                    coroutineScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(message = msg)
                    }
                }
                result
            },
            onClearSplit = { allowDeleteSettledIouIds ->
                val result = onClearTransactionBillSplit(splitBillSourceTransaction.id, allowDeleteSettledIouIds)
                if (result is PassbookSplitBatchSaveResult.Cleared) {
                    val targetEffectiveSpendPaise =
                        computeTargetEffectiveSpendPaise(
                            transactionAmountPaise = splitBillSourceTransaction.amountPaise,
                            excludedFromSpend = false,
                            personalSharePaise = null,
                            linkedRefundPaise = linkedRefundPaiseForSplitTxn,
                        )
                    val reconciliationStatus =
                        reconcileCategorySplitsForEffectiveSpend(
                            existingCategorySplits = existingCategorySplitsForTxn,
                            targetEffectiveSpendPaise = targetEffectiveSpendPaise,
                        ).status
                    onDismissSplitBill()
                    val snackbarResId =
                        when (reconciliationStatus) {
                            PassbookCategorySplitReconciliationStatus.UNCHANGED -> R.string.passbook_split_cleared_snackbar
                            PassbookCategorySplitReconciliationStatus.RESCALED ->
                                R.string.passbook_split_cleared_category_splits_rescaled_snackbar
                            PassbookCategorySplitReconciliationStatus.CLEARED ->
                                R.string.passbook_split_cleared_category_splits_cleared_snackbar
                        }
                    val msg = resources.getString(snackbarResId)
                    coroutineScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(message = msg)
                    }
                }
                result
            },
            onShareSplitSummary = onShareIouSummary,
        )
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
internal fun FinanceLockActiveBanner(
    modifier: Modifier = Modifier,
    intrusionAuditCount: Int = 0,
    onOpenIntrusionLog: (() -> Unit)? = null,
) {
    val hasLogTrigger = intrusionAuditCount > 0 && onOpenIntrusionLog != null
    val bannerModifier =
        if (hasLogTrigger) {
            modifier
                .fillMaxWidth()
                .testTag("finance_lock_active_banner")
        } else {
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                }.testTag("finance_lock_active_banner")
        }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = bannerModifier,
    ) {
        if (hasLogTrigger) {
            val triggerCd =
                pluralStringResource(
                    R.plurals.passbook_intrusion_log_chip_cd,
                    intrusionAuditCount,
                    intrusionAuditCount,
                )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier =
                        Modifier
                            .semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            }.testTag("finance_lock_active_status"),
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
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = triggerCd,
                                onClick = onOpenIntrusionLog,
                            ).semantics(mergeDescendants = true) {
                                contentDescription = triggerCd
                            }.testTag(FinanceIntrusionTestTags.LOG_TRIGGER_BUTTON),
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = stringResource(R.string.passbook_intrusion_log_chip, intrusionAuditCount),
                                style = TabularDisplayStyle.merge(MaterialTheme.typography.labelSmall),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        } else {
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
}

@Composable
private fun PassbookAuthFeedbackBanner(
    message: String,
    onDismiss: (() -> Unit)?,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("passbook_auth_feedback"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            if (onDismiss != null) {
                IconButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag(PassbookReceiptTestTags.LOCKED_PICKER_FEEDBACK_DISMISS_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.passbook_receipt_dismiss_feedback_cd),
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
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
private fun activePeriodLabel(
    monthLabel: String,
    financialCycleDateRange: String?,
    periodScope: PassbookPeriodScope,
): String =
    when (periodScope) {
        PassbookPeriodScope.Month ->
            financialCycleDateRange?.takeIf { it.isNotBlank() } ?: monthLabel.trim()
        is PassbookPeriodScope.Quarter ->
            stringResource(R.string.passbook_period_quarter_label, periodScope.quarter, periodScope.year)
        is PassbookPeriodScope.Year ->
            stringResource(R.string.passbook_period_year_label, periodScope.year)
        is PassbookPeriodScope.CustomRange ->
            PassbookDateFormatters.formatDateRange(periodScope.startDate, periodScope.endDate)
    }

object PassbookPeriodHeaderTestTags {
    const val SCOPE_MENU_BUTTON = "passbook_period_scope_menu_btn"
    const val SCOPE_MENU = "passbook_period_scope_menu"
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun PassbookPeriodHeaderCard(
    monthLabel: String,
    financialCycleDateRange: String?,
    financialMonthStartDay: Int,
    periodScope: PassbookPeriodScope,
    canNavigatePreviousPeriod: Boolean,
    canNavigateNextPeriod: Boolean,
    onPreviousPeriodClick: () -> Unit,
    onNextPeriodClick: () -> Unit,
    onSelectPeriodScopeKind: (PassbookPeriodScopeKind) -> Unit,
    onEditCustomRangeClick: () -> Unit,
    onOpenCycleStartDayPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val periodLabel =
        activePeriodLabel(
            monthLabel = monthLabel,
            financialCycleDateRange = financialCycleDateRange,
            periodScope = periodScope,
        )
    val prevCdRes = periodNavigationCdRes(periodScope, isNext = false)
    val nextCdRes = periodNavigationCdRes(periodScope, isNext = true)
    val isReflowScale = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("passbook_period_header_card"),
    ) {
        if (isReflowScale) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (periodLabel.isNotBlank()) {
                    Text(
                        text = periodLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("passbook_period_header_label"),
                    )
                }
                PassbookPeriodHeaderControls(
                    periodLabel = periodLabel,
                    financialMonthStartDay = financialMonthStartDay,
                    periodScope = periodScope,
                    canNavigatePreviousPeriod = canNavigatePreviousPeriod,
                    canNavigateNextPeriod = canNavigateNextPeriod,
                    prevCdRes = prevCdRes,
                    nextCdRes = nextCdRes,
                    onPreviousPeriodClick = onPreviousPeriodClick,
                    onNextPeriodClick = onNextPeriodClick,
                    onSelectPeriodScopeKind = onSelectPeriodScopeKind,
                    onEditCustomRangeClick = onEditCustomRangeClick,
                    onOpenCycleStartDayPicker = onOpenCycleStartDayPicker,
                )
            }
        } else {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = periodLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("passbook_period_header_label"),
                )
                PassbookPeriodHeaderControls(
                    periodLabel = periodLabel,
                    financialMonthStartDay = financialMonthStartDay,
                    periodScope = periodScope,
                    canNavigatePreviousPeriod = canNavigatePreviousPeriod,
                    canNavigateNextPeriod = canNavigateNextPeriod,
                    prevCdRes = prevCdRes,
                    nextCdRes = nextCdRes,
                    onPreviousPeriodClick = onPreviousPeriodClick,
                    onNextPeriodClick = onNextPeriodClick,
                    onSelectPeriodScopeKind = onSelectPeriodScopeKind,
                    onEditCustomRangeClick = onEditCustomRangeClick,
                    onOpenCycleStartDayPicker = onOpenCycleStartDayPicker,
                )
            }
        }
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun PassbookPeriodHeaderControls(
    periodLabel: String,
    financialMonthStartDay: Int,
    periodScope: PassbookPeriodScope,
    canNavigatePreviousPeriod: Boolean,
    canNavigateNextPeriod: Boolean,
    prevCdRes: Int,
    nextCdRes: Int,
    onPreviousPeriodClick: () -> Unit,
    onNextPeriodClick: () -> Unit,
    onSelectPeriodScopeKind: (PassbookPeriodScopeKind) -> Unit,
    onEditCustomRangeClick: () -> Unit,
    onOpenCycleStartDayPicker: () -> Unit,
) {
    val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
    var scopeMenuExpanded by remember { mutableStateOf(false) }
    val currentScopeLabel = stringResource(periodScopeKindLabelRes(periodScope.kind))
    val hasCustomCycle =
        periodScope is PassbookPeriodScope.Month &&
            normalizedStartDay != SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box {
            PrivateSmsFilterChip(
                selected = periodScope.kind != PassbookPeriodScopeKind.MONTH || hasCustomCycle,
                onClick = { scopeMenuExpanded = true },
                role = Role.Button,
                label = { Text(currentScopeLabel) },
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
                            visibleLabel = currentScopeLabel,
                            supplementalContext = "period scope and cycle",
                        ).disclosureState(scopeMenuExpanded)
                        .testTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON),
            )
            DropdownMenu(
                expanded = scopeMenuExpanded,
                onDismissRequest = { scopeMenuExpanded = false },
                modifier = Modifier.testTag(PassbookPeriodHeaderTestTags.SCOPE_MENU),
            ) {
                PassbookPeriodScopeKind.entries.forEach { kind ->
                    val isSelected = periodScope.kind == kind
                    DropdownMenuItem(
                        text = { Text(stringResource(periodScopeKindLabelRes(kind))) },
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
                            scopeMenuExpanded = false
                            onSelectPeriodScopeKind(kind)
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    role = Role.RadioButton
                                    selected = isSelected
                                }.testTag("passbook_period_scope_${kind.name}"),
                    )
                }
                if (periodScope is PassbookPeriodScope.Month) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val cycleChipLabel = stringResource(R.string.passbook_cycle_start_day_chip, normalizedStartDay)
                    val cycleChipContext = stringResource(R.string.passbook_cycle_start_day_chip_cd)
                    DropdownMenuItem(
                        text = { Text(cycleChipLabel) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.DateRange,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        onClick = {
                            scopeMenuExpanded = false
                            onOpenCycleStartDayPicker()
                        },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics { role = Role.Button }
                                .accessibleLabelWithContext(
                                    visibleLabel = cycleChipLabel,
                                    supplementalContext = cycleChipContext,
                                ).testTag("passbook_cycle_start_day_chip"),
                    )
                }
            }
        }
        if (periodScope is PassbookPeriodScope.CustomRange) {
            IconButton(
                onClick = onEditCustomRangeClick,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("passbook_edit_custom_range_btn"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DateRange,
                    contentDescription = stringResource(R.string.passbook_custom_range_edit_cd),
                )
            }
        } else if (periodLabel.isNotBlank()) {
            IconButton(
                onClick = onPreviousPeriodClick,
                enabled = canNavigatePreviousPeriod,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("passbook_prev_month_btn"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    contentDescription = stringResource(prevCdRes),
                )
            }
            IconButton(
                onClick = onNextPeriodClick,
                enabled = canNavigateNextPeriod,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("passbook_next_month_btn"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = stringResource(nextCdRes),
                )
            }
        }
    }
}

private fun periodScopeKindLabelRes(kind: PassbookPeriodScopeKind): Int =
    when (kind) {
        PassbookPeriodScopeKind.MONTH -> R.string.passbook_period_scope_month
        PassbookPeriodScopeKind.QUARTER -> R.string.passbook_period_scope_quarter
        PassbookPeriodScopeKind.YEAR -> R.string.passbook_period_scope_year
        PassbookPeriodScopeKind.CUSTOM -> R.string.passbook_period_scope_custom
    }

private fun periodNavigationCdRes(
    periodScope: PassbookPeriodScope,
    isNext: Boolean,
): Int =
    when (periodScope) {
        PassbookPeriodScope.Month,
        is PassbookPeriodScope.CustomRange,
        -> if (isNext) R.string.passbook_next_month_cd else R.string.passbook_prev_month_cd
        is PassbookPeriodScope.Quarter ->
            if (isNext) R.string.passbook_next_quarter_cd else R.string.passbook_prev_quarter_cd
        is PassbookPeriodScope.Year ->
            if (isNext) R.string.passbook_next_year_cd else R.string.passbook_prev_year_cd
    }

@Composable
private fun PassbookCustomDateRangeDialog(
    initialStartDate: LocalDate,
    initialEndDate: LocalDate,
    onDismiss: () -> Unit,
    onApply: (LocalDate, LocalDate) -> Unit,
) {
    val dateRangePickerState =
        rememberDateRangePickerState(
            initialSelectedStartDateMillis =
                initialStartDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            initialSelectedEndDateMillis =
                initialEndDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("passbook_custom_range_dialog"),
        confirmButton = {
            TextButton(
                onClick = {
                    val startMillis = dateRangePickerState.selectedStartDateMillis
                    val endMillis = dateRangePickerState.selectedEndDateMillis ?: startMillis
                    if (startMillis != null && endMillis != null) {
                        val startDate = Instant.ofEpochMilli(startMillis).atZone(ZoneOffset.UTC).toLocalDate()
                        val endDate = Instant.ofEpochMilli(endMillis).atZone(ZoneOffset.UTC).toLocalDate()
                        onApply(startDate, endDate)
                    }
                },
                enabled = dateRangePickerState.selectedStartDateMillis != null,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("passbook_custom_range_apply_btn"),
            ) {
                Text(stringResource(R.string.passbook_custom_range_apply))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("passbook_custom_range_cancel_btn"),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    ) {
        DateRangePicker(
            state = dateRangePickerState,
            title = {
                Text(
                    text = stringResource(R.string.passbook_custom_range_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            },
            modifier = Modifier.weight(1f),
        )
    }
}

@Suppress("LongMethod")
@Composable
private fun PassbookFinancialMonthStartDayDialog(
    initialStartDay: Int,
    previewYearMonth: YearMonth,
    onDismiss: () -> Unit,
    onApply: (Int) -> Unit,
) {
    var selectedDay by remember(initialStartDay) {
        mutableIntStateOf(SmsDateFormatter.normalizeFinancialMonthStartDay(initialStartDay))
    }
    val previewRange =
        if (selectedDay == SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY) {
            PassbookDateFormatters.formatMonthYear(SmsDateFormatter.monthEpochBounds(previewYearMonth).first)
        } else {
            PassbookDateFormatters.formatFinancialCycleRange(previewYearMonth, selectedDay)
        }
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("passbook_cycle_start_day_dialog"),
        title = stringResource(R.string.passbook_cycle_start_day_dialog_title),
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.passbook_cycle_start_day_dialog_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_cycle_start_day_preview, previewRange),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier =
                            Modifier
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("passbook_cycle_start_day_preview"),
                    )
                }
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup()
                            .testTag("passbook_cycle_start_day_grid"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (day in SmsDateFormatter.MIN_FINANCIAL_MONTH_START_DAY..SmsDateFormatter.MAX_FINANCIAL_MONTH_START_DAY) {
                        val isSelected = selectedDay == day
                        val dayCd = stringResource(R.string.passbook_cycle_start_day_option_cd, day)
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                },
                            border =
                                BorderStroke(
                                    width = 1.dp,
                                    color =
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            LocalPrivateSmsExtendedColors.current.controlBorder
                                        },
                                ),
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = { selectedDay = day },
                                    ).semantics {
                                        contentDescription = dayCd
                                    }.testTag("passbook_cycle_day_$day"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = day.toString(),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color =
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                )
                            }
                        }
                    }
                }
                if (selectedDay != SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY) {
                    TextButton(
                        onClick = { selectedDay = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("passbook_cycle_start_day_reset_btn"),
                    ) {
                        Text(stringResource(R.string.passbook_cycle_start_day_reset))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onApply(selectedDay) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("passbook_cycle_start_day_apply_btn"),
            ) {
                Text(stringResource(R.string.passbook_cycle_start_day_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("passbook_cycle_start_day_cancel_btn"),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    )
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun NetSpendHeroCard(
    monthLabel: String,
    financialCycleDateRange: String? = null,
    periodScope: PassbookPeriodScope = PassbookPeriodScope.Month,
    netSpendPaise: Long,
    totalIncomePaise: Long = 0L,
    netCashflowPaise: Long = totalIncomePaise - netSpendPaise,
    excludedTransfersPaise: Long,
    excludedMandateCapsPaise: Long,
    buckets: List<SpendBreakdownBucket>,
    hideBalances: Boolean,
    isMonthlyBudgetScope: Boolean = true,
    overallBudgetProgress: PassbookBudgetProgress? = null,
    hasAnyBudget: Boolean = false,
    onOpenBudgetEditor: () -> Unit = {},
    selectedAccountDisplayName: String? = null,
    foreignCurrencySpendByCode: Map<String, Long> = emptyMap(),
    convertedForeignCurrencySpendByCode: Map<String, Long> = emptyMap(),
    selectedCurrencyCode: String? = null,
    onToggleCurrencyFilter: (String) -> Unit = {},
    onOpenOfflineFxRates: (String?) -> Unit = {},
) {
    val periodLabel =
        activePeriodLabel(
            monthLabel = monthLabel,
            financialCycleDateRange = financialCycleDateRange,
            periodScope = periodScope,
        )
    val netSpendTitle =
        if (periodLabel.isBlank()) {
            stringResource(R.string.passbook_net_spend_title)
        } else {
            stringResource(R.string.passbook_net_spend_month_title, periodLabel)
        }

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
            SectionHeader(
                title = netSpendTitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("net_spend_title"),
            )
            PassbookMaskedAmountText(
                paise = netSpendPaise,
                hideBalances = hideBalances,
                style = TabularDisplayStyle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("net_spend_value"),
            )
            if (totalIncomePaise > 0L) {
                CashflowSummaryRow(
                    totalIncomePaise = totalIncomePaise,
                    totalSpendPaise = netSpendPaise,
                    netCashflowPaise = netCashflowPaise,
                    hideBalances = hideBalances,
                )
            }
            if (excludedTransfersPaise > 0L || excludedMandateCapsPaise > 0L) {
                val excludedTransfersDisplay = passbookMaskedAmountDisplay(excludedTransfersPaise, hideBalances)
                val excludedMandateCapsDisplay = passbookMaskedAmountDisplay(excludedMandateCapsPaise, hideBalances)
                PassbookMaskedText(
                    visualText =
                        stringResource(
                            R.string.passbook_net_spend_excludes,
                            excludedTransfersDisplay.visualText,
                            excludedMandateCapsDisplay.visualText,
                        ),
                    spokenText =
                        stringResource(
                            R.string.passbook_net_spend_excludes,
                            excludedTransfersDisplay.spokenText,
                            excludedMandateCapsDisplay.spokenText,
                        ),
                    isMasked = hideBalances,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (netSpendPaise > 0L && !hideBalances) {
                NetSpendBreakdownSection(buckets = buckets)
            }

            if (foreignCurrencySpendByCode.isNotEmpty() || convertedForeignCurrencySpendByCode.isNotEmpty()) {
                ForeignCurrencySpendStrip(
                    foreignCurrencySpendByCode = foreignCurrencySpendByCode,
                    convertedForeignCurrencySpendByCode = convertedForeignCurrencySpendByCode,
                    hideBalances = hideBalances,
                    selectedCurrencyCode = selectedCurrencyCode,
                    onToggleCurrencyFilter = onToggleCurrencyFilter,
                    onOpenOfflineFxRates = onOpenOfflineFxRates,
                )
            }

            if (isMonthlyBudgetScope) {
                PassbookBudgetHeroStrip(
                    overallProgress = overallBudgetProgress,
                    hasAnyBudget = hasAnyBudget,
                    monthLabel = monthLabel,
                    hideBalances = hideBalances,
                    onOpenBudgetEditor = onOpenBudgetEditor,
                    selectedAccountDisplayName = selectedAccountDisplayName,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ForeignCurrencySpendStrip(
    foreignCurrencySpendByCode: Map<String, Long>,
    convertedForeignCurrencySpendByCode: Map<String, Long> = emptyMap(),
    hideBalances: Boolean,
    selectedCurrencyCode: String?,
    onToggleCurrencyFilter: (String) -> Unit,
    onOpenOfflineFxRates: (String?) -> Unit = {},
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .testTag("foreign_currency_spend_strip"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (foreignCurrencySpendByCode.isNotEmpty()) {
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Text(
                        text = stringResource(R.string.passbook_foreign_spend_strip_title),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = titleModifier,
                    )
                },
                trailingContent = {
                    TextButton(
                        onClick = { onOpenOfflineFxRates(foreignCurrencySpendByCode.keys.firstOrNull()) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookOfflineFxTestTags.STRIP_MANAGE_BUTTON),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_foreign_spend_set_rate_action),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                },
            )
            Text(
                text = stringResource(R.string.passbook_foreign_spend_excluded_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                foreignCurrencySpendByCode.forEach { (code, minorUnits) ->
                    val amountDisplay =
                        passbookMaskedAmountDisplay(
                            paise = minorUnits,
                            hideBalances = hideBalances,
                            currencyCode = code,
                        )
                    val isSelected = selectedCurrencyCode.equals(code, ignoreCase = true)
                    val pillCd = stringResource(R.string.passbook_foreign_spend_pill_cd, code, amountDisplay.spokenText)
                    PrivateSmsFilterChip(
                        selected = isSelected,
                        onClick = { onToggleCurrencyFilter(code) },
                        label = { Text("$code · ${amountDisplay.visualText}") },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = pillCd
                                }.testTag("foreign_currency_spend_pill_$code"),
                    )
                }
            }
        } else if (convertedForeignCurrencySpendByCode.isNotEmpty()) {
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Text(
                        text = stringResource(R.string.passbook_foreign_spend_converted_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = titleModifier,
                    )
                },
                trailingContent = {
                    TextButton(
                        onClick = { onOpenOfflineFxRates(null) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(PassbookOfflineFxTestTags.STRIP_MANAGE_BUTTON),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_foreign_spend_edit_rates_action),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                },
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
internal fun UpcomingAutoPayBanner(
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
                .testTag("upcoming_autopay_banner"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        }.testTag("upcoming_autopay_header"),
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

                val accountText =
                    if (notice.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
                        shortBank
                    } else {
                        "$shortBank ··${notice.last4}"
                    }
                val amountDisplay =
                    passbookMaskedAmountDisplay(
                        paise = notice.amountPaise,
                        hideBalances = hideBalances,
                        currencyCode = notice.currencyCode,
                    )
                val maskedMandateRowCd =
                    "${notice.merchantDisplayName}, $accountText, $statusDetail, ${amountDisplay.spokenText}"

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = inspectMandateLabel,
                                onClick = { onRowClick(notice) },
                            ).then(
                                if (hideBalances) {
                                    Modifier.semantics { contentDescription = maskedMandateRowCd }
                                } else {
                                    Modifier
                                },
                            ).testTag("mandate_row_${notice.sourceSmsId}"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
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
                        text = amountDisplay.visualText,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun ActivityTransactionRow(
    txn: FinancialTransaction,
    hideBalances: Boolean,
    onClick: () -> Unit,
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
    onLongClick: (() -> Unit)? = null,
) {
    val subtitleDisplay = formatActivityTransactionSubtitleDisplay(txn = txn, hideBalances = hideBalances)

    val isExpense = txn.countsTowardMonthlySpend
    val amountColor = if (isExpense) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val rawAmountDisplay =
        passbookMaskedAmountDisplay(
            paise = txn.amountPaise,
            hideBalances = hideBalances,
            showNegativeSign = isExpense && txn.state != FinancialTransactionState.MANDATE_REGISTRATION,
            currencyCode = txn.currencyCode,
        )
    val visualAmountText =
        if (txn.state == FinancialTransactionState.MANDATE_REGISTRATION) {
            stringResource(R.string.passbook_cap_amount, rawAmountDisplay.visualText)
        } else {
            rawAmountDisplay.visualText
        }
    val spokenAmountText =
        if (txn.state == FinancialTransactionState.MANDATE_REGISTRATION) {
            stringResource(R.string.passbook_cap_amount, rawAmountDisplay.spokenText)
        } else {
            rawAmountDisplay.spokenText
        }
    val postTxnBalance = resolvePostTransactionBalance(txn)
    val postTxnBalanceDisplay =
        postTxnBalance?.let { balance ->
            passbookMaskedAmountDisplay(
                paise = balance.amountPaise,
                hideBalances = hideBalances,
            )
        }
    val postTxnBalanceVisualText =
        if (postTxnBalance != null && postTxnBalanceDisplay != null) {
            if (postTxnBalance.kind == PostTransactionBalanceKind.AVAILABLE_CREDIT_LIMIT) {
                stringResource(R.string.passbook_running_limit_short, postTxnBalanceDisplay.visualText)
            } else {
                stringResource(R.string.passbook_running_balance_short, postTxnBalanceDisplay.visualText)
            }
        } else {
            null
        }
    val postTxnBalanceSpokenText =
        if (postTxnBalance != null && postTxnBalanceDisplay != null) {
            if (postTxnBalance.kind == PostTransactionBalanceKind.AVAILABLE_CREDIT_LIMIT) {
                stringResource(R.string.passbook_running_limit_spoken, postTxnBalanceDisplay.spokenText)
            } else {
                stringResource(R.string.passbook_running_balance_spoken, postTxnBalanceDisplay.spokenText)
            }
        } else {
            null
        }
    val maskedRowCd =
        if (hideBalances) {
            buildList {
                add(txn.merchantDisplayName)
                add(subtitleDisplay.spokenText)
                add(spokenAmountText)
                if (postTxnBalanceSpokenText != null) {
                    add(postTxnBalanceSpokenText)
                }
            }.joinToString(", ")
        } else {
            null
        }

    val inspectTxnLabel = stringResource(R.string.passbook_txn_inspect_action)
    val longPressSelectLabel = stringResource(R.string.passbook_txn_long_press_select_action)
    val selectionClickLabel =
        if (isSelected) {
            stringResource(R.string.passbook_txn_deselect_action)
        } else {
            stringResource(R.string.passbook_txn_select_action)
        }
    val selectionStateLabel =
        if (isSelected) {
            stringResource(R.string.passbook_txn_state_selected)
        } else {
            stringResource(R.string.passbook_txn_state_not_selected)
        }
    val clickModifier =
        if (onLongClick != null) {
            Modifier.combinedClickable(
                role = if (isSelectionMode) Role.Checkbox else Role.Button,
                onClickLabel = if (isSelectionMode) selectionClickLabel else inspectTxnLabel,
                onLongClickLabel = longPressSelectLabel,
                onClick = onClick,
                onLongClick = onLongClick,
            )
        } else {
            Modifier.clickable(
                role = if (isSelectionMode) Role.Checkbox else Role.Button,
                onClickLabel = if (isSelectionMode) selectionClickLabel else inspectTxnLabel,
                onClick = onClick,
            )
        }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        val fontScale = LocalDensity.current.fontScale
        val reflow =
            shouldReflowAdaptiveLayout(
                maxWidth = availableWidth,
                fontScale = fontScale,
                minWidthForInline = 288.dp,
            )
        val merchantMaxLines =
            adaptiveMaxLines(fontScale = fontScale, availableWidth = availableWidth, standardMaxLines = 2)
        val subtitleMaxLines =
            adaptiveMaxLines(fontScale = fontScale, availableWidth = availableWidth, standardMaxLines = 2)
        val balanceMaxLines =
            adaptiveMaxLines(fontScale = fontScale, availableWidth = availableWidth, standardMaxLines = 1)
        val textOverflow = adaptiveTextOverflow(fontScale = fontScale, availableWidth = availableWidth)
        val rowContainerModifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(clickModifier)
                .semantics {
                    if (maskedRowCd != null) {
                        contentDescription = maskedRowCd
                    }
                    if (isSelectionMode) {
                        selected = isSelected
                        stateDescription = selectionStateLabel
                    }
                }.padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("txn_row_${txn.sourceSmsId}")

        val detailsContent: @Composable (Modifier) -> Unit = { detailsModifier ->
            Column(
                modifier = detailsModifier,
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
                        maxLines = merchantMaxLines,
                        overflow = textOverflow,
                    )

                    if (isManualCashTransaction(txn)) {
                        StateBadgePill(
                            text = stringResource(R.string.passbook_badge_cash),
                            backgroundColor = MaterialTheme.colorScheme.tertiaryContainer,
                            textColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.testTag("txn_cash_badge_${txn.id}"),
                        )
                    }

                    if (isImportedCsvTransaction(txn)) {
                        StateBadgePill(
                            text = stringResource(R.string.passbook_badge_imported),
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.testTag("txn_imported_badge_${txn.id}"),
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

                    val hasActiveCategorySplits =
                        txn.direction == TransactionDirection.DEBIT &&
                            annotation?.excludedFromSpend != true &&
                            annotation?.categorySplits.orEmpty().isNotEmpty() &&
                            splitAllocations.isNotEmpty()
                    if (hasActiveCategorySplits) {
                        CategorySplitBadge(
                            txn = txn,
                            splitAllocations = splitAllocations,
                            selectedCategoryKey = selectedCategoryKey,
                            hideBalances = hideBalances,
                        )
                    } else {
                        val resolvedCategoryBadgeText =
                            customCategoryLabel ?: categoryOverride?.let { stringResource(it.labelResId) }
                        if (resolvedCategoryBadgeText != null) {
                            val badgeIconKey =
                                categoryIconKey
                                    ?: categoryOverride?.defaultIconKey
                                    ?: DEFAULT_CUSTOM_CATEGORY_ICON_KEY
                            val badgeColorToken =
                                categoryColorToken
                                    ?: categoryOverride?.defaultColorToken
                                    ?: DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN
                            PassbookCategoryPillBadge(
                                label = resolvedCategoryBadgeText,
                                iconKey = badgeIconKey,
                                colorToken = badgeColorToken,
                                modifier = Modifier.testTag("txn_category_badge_${txn.sourceSmsId}"),
                            )
                        }
                    }

                    SpendAdjustmentBadge(
                        txn = txn,
                        annotation = annotation,
                        hideBalances = hideBalances,
                    )

                    RefundStatusBadge(
                        txn = txn,
                        refundDisplayInfo = refundDisplayInfo,
                        hideBalances = hideBalances,
                    )
                }

                Text(
                    text = subtitleDisplay.visualText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = subtitleMaxLines,
                    overflow = textOverflow,
                )

                ActivityTransactionAnnotationSection(
                    transactionId = txn.id,
                    annotation = annotation,
                    availableWidth = availableWidth,
                )
            }
        }

        val amountBlock: @Composable (Alignment.Horizontal, TextAlign, Modifier) -> Unit =
            { horizontalAlignment, textAlign, amountModifier ->
                Column(
                    modifier = amountModifier,
                    horizontalAlignment = horizontalAlignment,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = visualAmountText,
                        style = MaterialTheme.typography.titleMedium,
                        color = amountColor,
                        textAlign = textAlign,
                    )
                    if (postTxnBalanceVisualText != null && postTxnBalanceSpokenText != null) {
                        Text(
                            text = postTxnBalanceVisualText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = balanceMaxLines,
                            overflow = textOverflow,
                            textAlign = textAlign,
                            modifier =
                                Modifier
                                    .testTag("txn_balance_${txn.sourceSmsId}")
                                    .semantics {
                                        contentDescription = postTxnBalanceSpokenText
                                    },
                        )
                    }
                }
            }

        if (reflow) {
            Column(
                modifier = rowContainerModifier,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isSelectionMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                            contentDescription = null,
                            tint =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            modifier =
                                Modifier
                                    .padding(end = 12.dp, top = 2.dp)
                                    .size(22.dp)
                                    .testTag(PassbookBulkSelectionTestTags.rowSelectionIndicatorTag(txn.sourceSmsId)),
                        )
                        detailsContent(Modifier.weight(1f))
                    }
                } else {
                    detailsContent(Modifier.fillMaxWidth())
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    amountBlock(Alignment.Start, TextAlign.Start, Modifier.weight(1f))
                    if (!isSelectionMode) {
                        ActivityReconciliationStatusControl(
                            sourceSmsId = txn.sourceSmsId,
                            status = annotation?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                            onToggleCleared = onToggleCleared,
                            merchantDisplayName = txn.merchantDisplayName,
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = rowContainerModifier,
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isSelectionMode) {
                    Icon(
                        imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                        contentDescription = null,
                        tint =
                            if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier =
                            Modifier
                                .padding(end = 12.dp)
                                .size(22.dp)
                                .testTag(PassbookBulkSelectionTestTags.rowSelectionIndicatorTag(txn.sourceSmsId)),
                    )
                }
                detailsContent(Modifier.weight(1f))

                Spacer(modifier = Modifier.width(10.dp))

                amountBlock(Alignment.End, TextAlign.End, Modifier)
                if (!isSelectionMode) {
                    ActivityReconciliationStatusControl(
                        sourceSmsId = txn.sourceSmsId,
                        status = annotation?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                        onToggleCleared = onToggleCleared,
                        merchantDisplayName = txn.merchantDisplayName,
                    )
                }
            }
        }
    }
}

@Composable
private fun CategorySplitBadge(
    txn: FinancialTransaction,
    splitAllocations: List<PassbookCategoryAllocation>,
    selectedCategoryKey: PassbookCategoryKey?,
    hideBalances: Boolean,
) {
    val matchedAllocation =
        selectedCategoryKey?.let { key ->
            splitAllocations.firstOrNull { it.categoryKey == key }
        }
    val (visualText, spokenText, isMaskedText) =
        if (matchedAllocation != null) {
            val amountDisplay =
                passbookMaskedAmountDisplay(
                    paise = matchedAllocation.amountPaise,
                    hideBalances = hideBalances,
                    currencyCode = txn.currencyCode,
                )
            val categoryLabel =
                matchedAllocation.resolvedCategory.builtIn?.let { stringResource(it.labelResId) }
                    ?: matchedAllocation.resolvedCategory.label
            Triple(
                stringResource(
                    R.string.passbook_badge_category_split_filtered,
                    categoryLabel,
                    amountDisplay.visualText,
                ),
                stringResource(
                    R.string.passbook_badge_category_split_filtered,
                    categoryLabel,
                    amountDisplay.spokenText,
                ),
                hideBalances,
            )
        } else {
            val countText =
                pluralStringResource(
                    R.plurals.passbook_badge_category_split_count,
                    splitAllocations.size,
                    splitAllocations.size,
                )
            Triple(countText, countText, false)
        }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.testTag("txn_category_split_badge_${txn.id}"),
    ) {
        PassbookMaskedText(
            visualText = visualText,
            spokenText = spokenText,
            isMasked = isMaskedText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun SpendAdjustmentBadge(
    txn: FinancialTransaction,
    annotation: TransactionAnnotation?,
    hideBalances: Boolean,
) {
    if (txn.direction != TransactionDirection.DEBIT || annotation == null) return
    if (annotation.excludedFromSpend) {
        StateBadgePill(
            text = stringResource(R.string.passbook_badge_excluded_from_spend),
            backgroundColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            textColor = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("txn_excluded_badge_${txn.id}"),
        )
    } else if (annotation.personalSharePaise != null && annotation.personalSharePaise > 0L) {
        val effectiveShare = effectiveSpendPaise(txn, annotation)
        val shareDisplay =
            passbookMaskedAmountDisplay(
                paise = effectiveShare,
                hideBalances = hideBalances,
                currencyCode = txn.currencyCode,
            )
        StateBadgePill(
            text = stringResource(R.string.passbook_badge_split_share, shareDisplay.visualText),
            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
            textColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.testTag("txn_split_share_badge_${txn.id}"),
        )
    }
}

@Composable
private fun RefundStatusBadge(
    txn: FinancialTransaction,
    refundDisplayInfo: TransactionRefundDisplayInfo?,
    hideBalances: Boolean,
) {
    val info = refundDisplayInfo ?: return
    when {
        info.linkedDebitId != null -> {
            val pairedMerchant = info.linkedDebitMerchant
            val label =
                if (!pairedMerchant.isNullOrBlank()) {
                    stringResource(R.string.passbook_badge_linked_refund_to, pairedMerchant)
                } else {
                    stringResource(R.string.passbook_badge_linked_refund)
                }
            StateBadgePill(
                text = label,
                backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.testTag("txn_refund_badge_${txn.id}"),
            )
        }
        info.isUnlinkedRefundCredit -> {
            StateBadgePill(
                text = stringResource(R.string.passbook_badge_unlinked_refund),
                backgroundColor = MaterialTheme.colorScheme.tertiaryContainer,
                textColor = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.testTag("txn_unlinked_refund_badge_${txn.id}"),
            )
        }
        info.cappedRefundedPaise > 0L -> {
            val netSpend = info.netDebitSpendPaise ?: 0L
            val label =
                if (netSpend == 0L) {
                    stringResource(R.string.passbook_badge_refunded_full)
                } else {
                    val refundedDisplay =
                        passbookMaskedAmountDisplay(
                            paise = info.cappedRefundedPaise,
                            hideBalances = hideBalances,
                            currencyCode = txn.currencyCode,
                        )
                    val netDisplay =
                        passbookMaskedAmountDisplay(
                            paise = netSpend,
                            hideBalances = hideBalances,
                            currencyCode = txn.currencyCode,
                        )
                    stringResource(
                        R.string.passbook_badge_refunded_partial,
                        refundedDisplay.visualText,
                        netDisplay.visualText,
                    )
                }
            StateBadgePill(
                text = label,
                backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.testTag("txn_refunded_badge_${txn.id}"),
            )
        }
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

private sealed interface PendingDetailUnsavedAction {
    data object Dismiss : PendingDetailUnsavedAction

    data object EditManualCash : PendingDetailUnsavedAction

    data object DuplicateTransaction : PendingDetailUnsavedAction

    data object OpenSourceSms : PendingDetailUnsavedAction

    data class OpenPairedTransaction(
        val pairedTransactionId: String,
    ) : PendingDetailUnsavedAction
}

private enum class DetailValidationScrollTarget {
    BILLED_INR_OVERRIDE,
    CATEGORY_SPLITS,
    PERSONAL_SHARE,
    AMOUNT_OVERRIDE,
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun TransactionDetailOverlay(
    transaction: FinancialTransaction,
    sourceSms: PassbookSmsRecord?,
    hideBalances: Boolean = false,
    currentCategoryKeyOverride: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory> = emptyList(),
    activeMerchantRuleKey: PassbookCategoryKey? = null,
    merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    onOpenMerchantRules: ((String) -> Unit)? = null,
    annotation: TransactionAnnotation? = null,
    manualCashExpense: ManualCashExpense? = null,
    allTransactions: List<FinancialTransaction> = emptyList(),
    refundLinks: List<RefundLink> = emptyList(),
    onLinkRefund: (String, String, Long) -> Unit = { _, _, _ -> },
    onUnlinkRefund: (String, String) -> Unit = { _, _ -> },
    linkedIouSummaries: List<PassbookIouEntrySummary> = emptyList(),
    onMarkOrEditIou: (() -> Unit)? = null,
    onSplitBill: (() -> Unit)? = null,
    onShareSplitSummary: ((isSheetRevealed: Boolean) -> ActivityLaunchResult)? = null,
    onOpenPairedTransaction: (String) -> Unit = {},
    onSelectCategoryKeyOverride: (PassbookCategoryKey?) -> Unit,
    onSetMerchantCategoryRule: (String, PassbookCategoryKey?) -> Unit = { _, _ -> },
    onAddCustomCategory: (String) -> PassbookCustomCategoryCreateResult = {
        PassbookCustomCategoryCreateResult.Invalid(PassbookCustomCategoryValidationError.EMPTY)
    },
    onAddCustomCategoryWithVisuals: ((String, String, String, String) -> PassbookCustomCategoryCreateResult)? = null,
    onDeleteCustomCategory: (String) -> Unit = {},
    customCategoryGroups: List<PassbookCategoryGroup> = emptyList(),
    onAddCategoryGroup: (String, String, String) -> PassbookCategoryGroupSaveResult = { _, _, _ ->
        PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)
    },
    onRenameCategoryGroup: (String, String, String?, String?) -> PassbookCategoryGroupSaveResult = { _, _, _, _ ->
        PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.NOT_FOUND)
    },
    onDeleteCategoryGroup: (String) -> Boolean = { false },
    onSaveAnnotation: (String, List<String>) -> Unit = { _, _ -> },
    onSaveSpendAnnotation: ((String, List<String>, Boolean, Long?) -> Unit)? = null,
    onSaveCategorySplitsAnnotation: (
        (String, List<String>, Boolean, Long?, List<TransactionCategorySplit>) -> Unit
    )? = null,
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    onSaveBilledInrOverride: ((Long?) -> Unit)? = null,
    onOpenOfflineFxRates: ((String) -> Unit)? = null,
    onEditManualCash: ((ManualCashExpense) -> Unit)? = null,
    onDuplicateTransaction: ((ManualCashExpense, PassbookCategoryKey?) -> Unit)? = null,
    referenceTimeMillis: Long = System.currentTimeMillis(),
    onDeleteManualCash: (() -> Unit)? = null,
    onMergeManualCash: (() -> Unit)? = null,
    mergedDuplicateEntries: List<PassbookMergedDuplicateEntry> = emptyList(),
    onUnmergeDuplicateLink: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
    onSaveOverride: (FinancialTransactionState, String?) -> Unit,
    onSaveOverrideWithAmount: ((FinancialTransactionState, String?, Long?) -> Unit)? = null,
    onOpenSourceSms: (String) -> Unit,
    receiptPickerLaunchers: PassbookReceiptPickerLaunchers,
) {
    var selectedState by remember(transaction.id) { mutableStateOf(transaction.state) }
    var merchantInput by remember(transaction.id) { mutableStateOf(transaction.merchantDisplayName) }
    var selectedCategoryKeyOverride by remember(transaction.id, currentCategoryKeyOverride) {
        mutableStateOf(currentCategoryKeyOverride)
    }
    var applyToMerchant by remember(transaction.id) { mutableStateOf(false) }
    var noteInput by remember(transaction.id, annotation?.note) { mutableStateOf(annotation?.note.orEmpty()) }
    var tagsInput by remember(transaction.id, annotation?.tags) {
        mutableStateOf(annotation?.tags?.let(::formatTransactionTags).orEmpty())
    }
    val isDebitTransaction = transaction.direction == TransactionDirection.DEBIT
    val initialNote = annotation?.note.orEmpty()
    val initialTags = annotation?.tags.orEmpty()
    val initialExcluded = if (isDebitTransaction) annotation?.excludedFromSpend == true else false
    val initialPersonalShare =
        if (isDebitTransaction && !initialExcluded) {
            annotation?.personalSharePaise?.takeIf { it > 0L }
        } else {
            null
        }
    val initialCategorySplits =
        if (isDebitTransaction && !initialExcluded) {
            normalizeCategorySplits(annotation?.categorySplits.orEmpty())
        } else {
            emptyList()
        }
    var excludedFromSpendInput by remember(transaction.id, annotation?.excludedFromSpend) {
        mutableStateOf(initialExcluded)
    }
    var pendingUnsavedAction by remember(transaction.id) { mutableStateOf<PendingDetailUnsavedAction?>(null) }
    val receiptCallbacks = LocalPassbookReceiptHostCallbacks.current
    var previewingReceipt by remember(transaction.id) { mutableStateOf<PassbookReceiptAttachment?>(null) }
    var isSheetRevealed by remember(transaction.id, hideBalances) { mutableStateOf(false) }
    val isEffectivelyMasked = hideBalances && !isSheetRevealed
    val personalShareState =
        rememberPassbookPrivacyAmountState(
            savedPaise = initialPersonalShare,
            hideBalances = hideBalances,
            transaction.id,
            currencyCode = transaction.currencyCode,
        )
    var isSplitModeActive by remember(transaction.id, initialCategorySplits) {
        mutableStateOf(initialCategorySplits.isNotEmpty())
    }
    var nextSplitLegId by remember(transaction.id, initialCategorySplits) {
        mutableIntStateOf(initialCategorySplits.size)
    }
    val splitDraftLegs =
        remember(transaction.id, initialCategorySplits, hideBalances, transaction.currencyCode) {
            mutableStateListOf<PassbookCategorySplitDraftLeg>().apply {
                initialCategorySplits.forEachIndexed { idx, split ->
                    add(
                        PassbookCategorySplitDraftLeg(
                            id = idx,
                            initialCategoryKey = split.categoryKey,
                            amountState =
                                PassbookPrivacyAmountState(
                                    savedPaise = split.amountPaise,
                                    hideBalances = hideBalances,
                                    currencyCode = transaction.currencyCode,
                                ),
                            initialNote = split.note,
                        ),
                    )
                }
            }
        }
    val isSmsTransaction = manualCashExpense == null
    val initialBilledInrOverride: Long? =
        if (!transaction.isInr) {
            annotation?.billedInrOverridePaise?.takeIf { it > 0L }
        } else {
            null
        }
    val billedInrOverrideState =
        rememberPassbookPrivacyAmountState(
            savedPaise = initialBilledInrOverride,
            hideBalances = hideBalances,
            transaction.id,
            initialBilledInrOverride,
            currencyCode = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
        )
    val amountOverrideState =
        rememberPassbookPrivacyAmountState(
            savedPaise = transaction.amountPaise,
            hideBalances = hideBalances,
            transaction.id,
            transaction.amountPaise,
            transaction.parsedAmountPaise,
            currencyCode = transaction.currencyCode,
        )
    var pendingRevertAmountOverride by remember(
        transaction.id,
        transaction.amountPaise,
        transaction.parsedAmountPaise,
    ) {
        mutableStateOf(false)
    }
    LaunchedEffect(personalShareState, billedInrOverrideState, amountOverrideState, splitDraftLegs.size, isSheetRevealed) {
        personalShareState.syncRevealState(isSheetRevealed)
        billedInrOverrideState.syncRevealState(isSheetRevealed)
        amountOverrideState.syncRevealState(isSheetRevealed)
        splitDraftLegs.forEach { leg -> leg.amountState.syncRevealState(isSheetRevealed) }
    }
    val effectiveParsedPaise = transaction.effectiveParsedAmountPaise
    LaunchedEffect(
        pendingRevertAmountOverride,
        isEffectivelyMasked,
        amountOverrideState.isMasked,
        effectiveParsedPaise,
        transaction.currencyCode,
    ) {
        if (pendingRevertAmountOverride && (!isEffectivelyMasked || !amountOverrideState.isMasked)) {
            amountOverrideState.onValueChange(
                PassbookBudgetCalculator.formatPaiseForInput(
                    paise = effectiveParsedPaise,
                    currencyCode = transaction.currencyCode,
                ),
            )
            pendingRevertAmountOverride = false
        }
    }

    val effectiveMerchantRuleKey =
        remember(transaction.merchantNormalized, transaction.merchantDisplayName, merchantInput) {
            if (merchantInput.trim() == transaction.merchantDisplayName.trim()) {
                PassbookExpenseCategorizer.resolveMerchantRuleLookupKey(transaction)
            } else {
                normalizeExactMerchantRuleKey(merchantInput)
            }
        }
    val effectiveMerchantDisplay =
        merchantInput.trim().ifBlank { transaction.merchantDisplayName.ifBlank { transaction.merchantNormalized } }

    val parsedTags = remember(tagsInput) { parseTransactionTags(tagsInput) }
    val existingAmountOverridePaise: Long? =
        if (isSmsTransaction && transaction.hasAmountOverride) transaction.amountPaise else null
    val resolvedAmountOverridePaise: Long? =
        when {
            !isSmsTransaction -> transaction.amountPaise
            pendingRevertAmountOverride -> effectiveParsedPaise
            else -> amountOverrideState.resolveRequiredPaise()
        }
    val amountOverrideError: String? =
        if (isSmsTransaction && amountOverrideState.isDirty && resolvedAmountOverridePaise == null) {
            stringResource(R.string.passbook_detail_amount_error)
        } else {
            null
        }
    val nextOverriddenAmountPaise: Long? =
        when {
            !isSmsTransaction -> null
            pendingRevertAmountOverride -> null
            !amountOverrideState.isDirty -> existingAmountOverridePaise
            resolvedAmountOverridePaise == null || resolvedAmountOverridePaise == effectiveParsedPaise -> null
            else -> resolvedAmountOverridePaise
        }
    val effectiveTransactionAmountPaise =
        if (isSmsTransaction && pendingRevertAmountOverride) {
            effectiveParsedPaise
        } else {
            resolvedAmountOverridePaise ?: transaction.amountPaise
        }
    val personalShareResolution =
        if (!isDebitTransaction || excludedFromSpendInput) {
            PassbookOptionalAmountResolution.Valid(null)
        } else {
            personalShareState.resolveOptionalPaise()
        }
    val parsedPersonalSharePaise: Long? =
        (personalShareResolution as? PassbookOptionalAmountResolution.Valid)?.paise
    val transactionAmountDisplay =
        passbookMaskedAmountDisplay(
            paise = effectiveTransactionAmountPaise,
            hideBalances = isEffectivelyMasked,
            currencyCode = transaction.currencyCode,
        )
    val personalShareError: String? =
        when (personalShareResolution) {
            PassbookOptionalAmountResolution.Invalid ->
                stringResource(
                    R.string.passbook_detail_personal_share_error_invalid,
                    InrCurrencyFormatter.formatAmount(0L, transaction.currencyCode),
                )
            is PassbookOptionalAmountResolution.Valid -> {
                val resolvedPaise = personalShareResolution.paise
                if (resolvedPaise != null && resolvedPaise > effectiveTransactionAmountPaise) {
                    stringResource(
                        R.string.passbook_detail_personal_share_error_exceeds,
                        transactionAmountDisplay.visualText,
                    )
                } else {
                    null
                }
            }
        }
    val personalShareSpokenError: String? =
        when (personalShareResolution) {
            PassbookOptionalAmountResolution.Invalid -> personalShareError
            is PassbookOptionalAmountResolution.Valid -> {
                val resolvedPaise = personalShareResolution.paise
                if (resolvedPaise != null && resolvedPaise > effectiveTransactionAmountPaise) {
                    stringResource(
                        R.string.passbook_detail_personal_share_error_exceeds,
                        transactionAmountDisplay.spokenText,
                    )
                } else {
                    null
                }
            }
        }
    val linkedRefundPaiseForTxn =
        remember(refundLinks, transaction.id) {
            refundLinks
                .filter { it.debitTransactionId == transaction.id && it.appliedAmountPaise > 0L }
                .sumOf { it.appliedAmountPaise }
        }
    val targetEffectiveSpendPaise =
        if (!isDebitTransaction || excludedFromSpendInput || effectiveTransactionAmountPaise <= 0L) {
            0L
        } else {
            val baseSpend =
                parsedPersonalSharePaise?.coerceIn(1L, effectiveTransactionAmountPaise)
                    ?: effectiveTransactionAmountPaise
            val cappedRefund = linkedRefundPaiseForTxn.coerceIn(0L, baseSpend)
            (baseSpend - cappedRefund).coerceAtLeast(0L)
        }
    val splitValidation =
        validateCategorySplitDraft(
            isSplitModeActive = isSplitModeActive && isDebitTransaction && !excludedFromSpendInput,
            legs = splitDraftLegs,
            targetEffectiveSpendPaise = targetEffectiveSpendPaise,
        )
    val draftCategorySplits =
        if (isSplitModeActive && isDebitTransaction && !excludedFromSpendInput) {
            splitValidation.resolvedSplits
        } else {
            emptyList()
        }
    val categorySplitsChanged =
        if (isSplitModeActive && isDebitTransaction && !excludedFromSpendInput) {
            !splitValidation.isValid || draftCategorySplits != initialCategorySplits
        } else {
            initialCategorySplits.isNotEmpty()
        }
    val categoryChanged = selectedCategoryKeyOverride != currentCategoryKeyOverride
    val merchantRuleChanged =
        applyToMerchant &&
            effectiveMerchantRuleKey.isNotEmpty() &&
            selectedCategoryKeyOverride != null
    val billedInrOverrideResolution =
        if (transaction.isInr) {
            PassbookOptionalAmountResolution.Valid(null)
        } else {
            billedInrOverrideState.resolveOptionalPaise()
        }
    val parsedBilledInrOverridePaise: Long? =
        (billedInrOverrideResolution as? PassbookOptionalAmountResolution.Valid)?.paise
    val billedInrOverrideError: String? =
        if (!transaction.isInr && billedInrOverrideResolution == PassbookOptionalAmountResolution.Invalid) {
            stringResource(R.string.passbook_detail_billed_inr_override_error)
        } else {
            null
        }
    val billedInrOverrideChanged = !transaction.isInr && parsedBilledInrOverridePaise != initialBilledInrOverride
    val annotationChanged =
        noteInput.trim() != initialNote.trim() ||
            parsedTags != initialTags ||
            excludedFromSpendInput != initialExcluded ||
            parsedPersonalSharePaise != initialPersonalShare ||
            categorySplitsChanged
    val amountOverrideChanged =
        isSmsTransaction &&
            (pendingRevertAmountOverride || amountOverrideState.isDirty) &&
            nextOverriddenAmountPaise != existingAmountOverridePaise
    val overrideChanged =
        selectedState != transaction.state ||
            merchantInput.trim() != transaction.merchantDisplayName.trim() ||
            amountOverrideChanged
    val canSaveDetailChanges =
        personalShareError == null &&
            amountOverrideError == null &&
            billedInrOverrideError == null &&
            splitValidation.isValid
    val hasUnsavedChanges =
        categoryChanged ||
            merchantRuleChanged ||
            annotationChanged ||
            billedInrOverrideChanged ||
            overrideChanged ||
            !canSaveDetailChanges
    val unsavedValidationIssues =
        buildList {
            if (billedInrOverrideError != null) {
                add(stringResource(R.string.passbook_detail_unsaved_issue_billed_inr_override))
            }
            when (splitValidation.error) {
                PassbookCategorySplitValidationError.MIN_LEGS ->
                    add(stringResource(R.string.passbook_detail_unsaved_issue_split_min_legs))
                PassbookCategorySplitValidationError.INVALID_AMOUNT ->
                    add(stringResource(R.string.passbook_detail_unsaved_issue_split_invalid_amount))
                PassbookCategorySplitValidationError.TOTAL_MISMATCH ->
                    add(stringResource(R.string.passbook_detail_unsaved_issue_split_total_mismatch))
                null -> Unit
            }
            if (personalShareError != null) {
                val shareIssueRes =
                    if (personalShareResolution == PassbookOptionalAmountResolution.Invalid) {
                        R.string.passbook_detail_unsaved_issue_personal_share_invalid
                    } else {
                        R.string.passbook_detail_unsaved_issue_personal_share_exceeds
                    }
                add(stringResource(shareIssueRes))
            }
            if (amountOverrideError != null) {
                add(stringResource(R.string.passbook_detail_unsaved_issue_amount_override))
            }
        }

    val commitBufferedChanges: (dismissAfter: Boolean) -> Boolean = { dismissAfter ->
        if (!canSaveDetailChanges) {
            false
        } else {
            if (categoryChanged) {
                onSelectCategoryKeyOverride(selectedCategoryKeyOverride)
            }
            if (merchantRuleChanged) {
                onSetMerchantCategoryRule(effectiveMerchantRuleKey, selectedCategoryKeyOverride)
            }
            if (annotationChanged) {
                if (onSaveCategorySplitsAnnotation != null) {
                    onSaveCategorySplitsAnnotation(
                        noteInput,
                        parsedTags,
                        excludedFromSpendInput,
                        parsedPersonalSharePaise,
                        draftCategorySplits,
                    )
                } else if (onSaveSpendAnnotation != null) {
                    onSaveSpendAnnotation(noteInput, parsedTags, excludedFromSpendInput, parsedPersonalSharePaise)
                } else {
                    onSaveAnnotation(noteInput, parsedTags)
                }
            }
            if (billedInrOverrideChanged) {
                onSaveBilledInrOverride?.invoke(parsedBilledInrOverridePaise)
            }
            if (overrideChanged) {
                if (onSaveOverrideWithAmount != null) {
                    onSaveOverrideWithAmount(selectedState, merchantInput, nextOverriddenAmountPaise)
                } else {
                    onSaveOverride(selectedState, merchantInput)
                }
            }
            if (dismissAfter) {
                onDismiss()
            }
            true
        }
    }

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            pendingUnsavedAction = PendingDetailUnsavedAction.Dismiss
        } else {
            onDismiss()
        }
    }

    val requestEditManualCash: (() -> Unit)? =
        if (manualCashExpense != null && onEditManualCash != null) {
            {
                if (hasUnsavedChanges) {
                    pendingUnsavedAction = PendingDetailUnsavedAction.EditManualCash
                } else {
                    onEditManualCash(manualCashExpense)
                }
            }
        } else {
            null
        }

    val invokeDuplicateTransaction: (Boolean) -> Unit = { useBufferedEdits ->
        val callback = onDuplicateTransaction
        if (callback != null) {
            val resolvedCategoryKey =
                if (useBufferedEdits) selectedCategoryKeyOverride else currentCategoryKeyOverride
            val draft =
                buildDuplicateManualCashDraft(
                    transaction = transaction,
                    manualCashExpense = manualCashExpense,
                    merchantName =
                        if (useBufferedEdits) {
                            merchantInput
                        } else {
                            manualCashExpense?.merchantName ?: transaction.merchantDisplayName
                        },
                    categoryKey = resolvedCategoryKey,
                    note = if (useBufferedEdits) noteInput else annotation?.note ?: manualCashExpense?.note.orEmpty(),
                    tags = if (useBufferedEdits) parsedTags else annotation?.tags ?: manualCashExpense?.tags.orEmpty(),
                    state = if (useBufferedEdits) selectedState else transaction.state,
                    referenceTimeMillis = referenceTimeMillis,
                )
            callback(draft, resolvedCategoryKey)
        } else {
            onDismiss()
        }
    }

    val requestDuplicateTransaction: (() -> Unit)? =
        if (onDuplicateTransaction != null) {
            {
                if (hasUnsavedChanges) {
                    pendingUnsavedAction = PendingDetailUnsavedAction.DuplicateTransaction
                } else {
                    invokeDuplicateTransaction(false)
                }
            }
        } else {
            null
        }

    val requestOpenSourceSms: () -> Unit = {
        val smsId = sourceSms?.smsId
        if (smsId != null) {
            if (hasUnsavedChanges) {
                pendingUnsavedAction = PendingDetailUnsavedAction.OpenSourceSms
            } else {
                onOpenSourceSms(smsId)
            }
        }
    }

    val requestOpenPairedTransaction: (String) -> Unit = { pairedTransactionId ->
        if (hasUnsavedChanges) {
            pendingUnsavedAction = PendingDetailUnsavedAction.OpenPairedTransaction(pairedTransactionId)
        } else {
            onOpenPairedTransaction(pairedTransactionId)
        }
    }

    val hasActiveRefundLink =
        refundLinks.any {
            it.refundTransactionId == transaction.id || it.debitTransactionId == transaction.id
        }
    val hasPairedTransferRoute =
        transaction.state == FinancialTransactionState.INTERNAL_TRANSFER &&
            transaction.counterpartyLast4 != null
    val shouldAutoExpandMoreDetails =
        hasActiveRefundLink || hasPairedTransferRoute || transaction.hasAmountOverride
    val hasMoreDetailsError = personalShareError != null || amountOverrideError != null
    var isMoreDetailsExpanded by remember(transaction.id) {
        mutableStateOf(shouldAutoExpandMoreDetails)
    }
    LaunchedEffect(shouldAutoExpandMoreDetails, hasMoreDetailsError) {
        if (shouldAutoExpandMoreDetails || hasMoreDetailsError) {
            isMoreDetailsExpanded = true
        }
    }
    val moreDetailsSummary =
        buildMoreDetailsSummary(
            excludedFromSpend = excludedFromSpendInput,
            personalSharePaise = parsedPersonalSharePaise,
            currencyCode = transaction.currencyCode,
            isEffectivelyMasked = isEffectivelyMasked,
            hasActiveRefundLink = hasActiveRefundLink,
            hasPairedTransferRoute = hasPairedTransferRoute,
            tagCount = parsedTags.size,
        )

    val detailScrollState = rememberScrollState()
    val billedInrOverrideBringIntoViewRequester = remember(transaction.id) { BringIntoViewRequester() }
    val splitsBringIntoViewRequester = remember(transaction.id) { BringIntoViewRequester() }
    val personalShareBringIntoViewRequester = remember(transaction.id) { BringIntoViewRequester() }
    val amountOverrideBringIntoViewRequester = remember(transaction.id) { BringIntoViewRequester() }
    var pendingScrollTarget by remember(transaction.id) {
        mutableStateOf<DetailValidationScrollTarget?>(null)
    }
    var scrollRequestNonce by remember(transaction.id) { mutableIntStateOf(0) }
    LaunchedEffect(pendingScrollTarget, scrollRequestNonce, isMoreDetailsExpanded) {
        val target = pendingScrollTarget ?: return@LaunchedEffect
        val requiresMoreDetails =
            target == DetailValidationScrollTarget.PERSONAL_SHARE ||
                target == DetailValidationScrollTarget.AMOUNT_OVERRIDE
        if (requiresMoreDetails && !isMoreDetailsExpanded) {
            return@LaunchedEffect
        }
        withFrameNanos {}
        when (target) {
            DetailValidationScrollTarget.BILLED_INR_OVERRIDE -> billedInrOverrideBringIntoViewRequester.bringIntoView()
            DetailValidationScrollTarget.CATEGORY_SPLITS -> splitsBringIntoViewRequester.bringIntoView()
            DetailValidationScrollTarget.PERSONAL_SHARE -> personalShareBringIntoViewRequester.bringIntoView()
            DetailValidationScrollTarget.AMOUNT_OVERRIDE -> amountOverrideBringIntoViewRequester.bringIntoView()
        }
        pendingScrollTarget = null
    }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        allowScrimDismiss = true,
        includeImeInsets = true,
        testTag = "transaction_detail_sheet",
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        FlagSecureScreenEffect(enabled = true)
        val detailSheetView = androidx.compose.ui.platform.LocalView.current
        DisposableEffect(detailSheetView) {
            val sheetWindow = (detailSheetView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            val token = sheetWindow?.let(FlagSecureWindowController::acquireFlagSecureToken)
            onDispose {
                if (sheetWindow != null && token != null) {
                    FlagSecureWindowController.releaseFlagSecure(sheetWindow, token)
                }
            }
        }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding(),
        ) {
            TransactionDetailStickyHeader(
                transaction = transaction,
                transactionAmountDisplay = transactionAmountDisplay,
                hideBalances = hideBalances,
                isSheetRevealed = isSheetRevealed,
                isEffectivelyMasked = isEffectivelyMasked,
                onToggleReveal = { isSheetRevealed = !isSheetRevealed },
                onDismiss = requestDismiss,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(detailScrollState)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (manualCashExpense != null) {
                    TransactionDetailManualCashCard(
                        direction = manualCashExpense.direction,
                        requestEditManualCash = requestEditManualCash,
                        onDuplicateManualCash = requestDuplicateTransaction,
                        onDeleteManualCash = onDeleteManualCash,
                        onMergeManualCash = onMergeManualCash,
                    )
                }

                if (!transaction.isInr) {
                    TransactionDetailForeignInrCard(
                        transaction = transaction,
                        offlineFxRates = offlineFxRates,
                        billedInrOverrideState = billedInrOverrideState,
                        parsedBilledInrOverridePaise = parsedBilledInrOverridePaise,
                        billedInrOverrideError = billedInrOverrideError,
                        isEffectivelyMasked = isEffectivelyMasked,
                        onClearOverride = { billedInrOverrideState.onValueChange("") },
                        onOpenOfflineFxRates = { code -> onOpenOfflineFxRates?.invoke(code) },
                        modifier = Modifier.bringIntoViewRequester(billedInrOverrideBringIntoViewRequester),
                    )
                }

                TransactionDetailReportedBalanceCard(
                    transaction = transaction,
                    isEffectivelyMasked = isEffectivelyMasked,
                )

                if (mergedDuplicateEntries.isNotEmpty() && onUnmergeDuplicateLink != null) {
                    TransactionDetailMergedDuplicatesCard(
                        entries = mergedDuplicateEntries,
                        hideBalances = isEffectivelyMasked,
                        onUnmergeDuplicateLink = onUnmergeDuplicateLink,
                    )
                }

                // Merchant or payee override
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

                val showCategorySplitEditor =
                    isSplitModeActive && isDebitTransaction && !excludedFromSpendInput && targetEffectiveSpendPaise > 0L
                if (showCategorySplitEditor) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .bringIntoViewRequester(splitsBringIntoViewRequester),
                    ) {
                        PassbookCategorySplitEditor(
                            legs = splitDraftLegs,
                            validation = splitValidation,
                            targetEffectiveSpendPaise = targetEffectiveSpendPaise,
                            currencyCode = transaction.currencyCode,
                            customCategories = customCategories,
                            isEffectivelyMasked = isEffectivelyMasked,
                            onAddLeg = {
                                val existingKeys = splitDraftLegs.mapTo(HashSet()) { it.categoryKey }
                                val defaultKey =
                                    PassbookExpenseCategory.entries
                                        .map(PassbookCategoryKey::of)
                                        .firstOrNull { it !in existingKeys }
                                        ?: PassbookCategoryKey.of(PassbookExpenseCategory.OTHER)
                                val initialLegPaise = splitValidation.remainingPaise.takeIf { it > 0L }
                                val legState =
                                    PassbookPrivacyAmountState(
                                        savedPaise = initialLegPaise,
                                        hideBalances = hideBalances,
                                        currencyCode = transaction.currencyCode,
                                    ).apply { syncRevealState(isSheetRevealed) }
                                splitDraftLegs.add(
                                    PassbookCategorySplitDraftLeg(
                                        id = nextSplitLegId++,
                                        initialCategoryKey = defaultKey,
                                        amountState = legState,
                                    ),
                                )
                            },
                            onRemoveLeg = { indexToRemove ->
                                if (splitDraftLegs.size > 2 && indexToRemove in splitDraftLegs.indices) {
                                    splitDraftLegs.removeAt(indexToRemove)
                                }
                            },
                            onClearSplits = {
                                splitDraftLegs.clear()
                                isSplitModeActive = false
                            },
                        )
                    }
                } else {
                    CategoryOverrideSelector(
                        transaction = transaction,
                        currentCategoryKeyOverride = selectedCategoryKeyOverride,
                        customCategories = customCategories,
                        merchantRuleKey = effectiveMerchantRuleKey,
                        merchantDisplayName = effectiveMerchantDisplay,
                        activeMerchantRuleKey = activeMerchantRuleKey,
                        merchantPatternRules = merchantPatternRules,
                        onOpenMerchantRules = onOpenMerchantRules,
                        applyToMerchant = applyToMerchant,
                        onToggleApplyToMerchant = { applyToMerchant = it },
                        onSelectCategoryKeyOverride = { key ->
                            selectedCategoryKeyOverride = key
                            if (key == null) {
                                applyToMerchant = false
                            }
                        },
                        onClearMerchantRule = {
                            if (effectiveMerchantRuleKey.isNotEmpty()) {
                                onSetMerchantCategoryRule(effectiveMerchantRuleKey, null)
                            }
                            applyToMerchant = false
                        },
                        onAddCustomCategory = onAddCustomCategory,
                        onAddCustomCategoryWithVisuals = onAddCustomCategoryWithVisuals,
                        customCategoryGroups = customCategoryGroups,
                        onAddCategoryGroup = onAddCategoryGroup,
                        onRenameCategoryGroup = onRenameCategoryGroup,
                        onDeleteCategoryGroup = onDeleteCategoryGroup,
                        onDeleteCustomCategory = { categoryId ->
                            val deletedKey = PassbookCategoryKey.custom(categoryId)
                            if (selectedCategoryKeyOverride == deletedKey) {
                                selectedCategoryKeyOverride = null
                                applyToMerchant = false
                            }
                            splitDraftLegs.forEach { leg ->
                                if (leg.categoryKey == deletedKey) {
                                    leg.categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.OTHER)
                                }
                            }
                            onDeleteCustomCategory(categoryId)
                        },
                        onStartCategorySplit =
                            if (isDebitTransaction && !excludedFromSpendInput && targetEffectiveSpendPaise >= 2L) {
                                { defaultFirstKey ->
                                    val firstKey = selectedCategoryKeyOverride ?: defaultFirstKey
                                    val secondKey = pickDefaultSecondSplitCategory(firstKey)
                                    val firstHalf = targetEffectiveSpendPaise / 2L
                                    val secondHalf = targetEffectiveSpendPaise - firstHalf
                                    splitDraftLegs.clear()
                                    val leg0State =
                                        PassbookPrivacyAmountState(
                                            savedPaise = firstHalf,
                                            hideBalances = hideBalances,
                                            currencyCode = transaction.currencyCode,
                                        ).apply { syncRevealState(isSheetRevealed) }
                                    val leg1State =
                                        PassbookPrivacyAmountState(
                                            savedPaise = secondHalf,
                                            hideBalances = hideBalances,
                                            currencyCode = transaction.currencyCode,
                                        ).apply { syncRevealState(isSheetRevealed) }
                                    splitDraftLegs.add(
                                        PassbookCategorySplitDraftLeg(
                                            id = nextSplitLegId++,
                                            initialCategoryKey = firstKey,
                                            amountState = leg0State,
                                        ),
                                    )
                                    splitDraftLegs.add(
                                        PassbookCategorySplitDraftLeg(
                                            id = nextSplitLegId++,
                                            initialCategoryKey = secondKey,
                                            amountState = leg1State,
                                        ),
                                    )
                                    isSplitModeActive = true
                                }
                            } else {
                                null
                            },
                    )
                }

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

                TransactionDetailReceiptSection(
                    transactionId = transaction.id,
                    receiptCallbacks = receiptCallbacks,
                    receiptPickerLaunchers = receiptPickerLaunchers,
                    onPreviewAttachment = { attachment -> previewingReceipt = attachment },
                )

                TransactionDetailMoreDetailsSection(
                    expanded = isMoreDetailsExpanded,
                    summary = moreDetailsSummary,
                    onToggleExpanded = { isMoreDetailsExpanded = !isMoreDetailsExpanded },
                    transaction = transaction,
                    sourceSms = sourceSms,
                    selectedState = selectedState,
                    onSelectState = { selectedState = it },
                    tagsInput = tagsInput,
                    onTagsInputChange = { tagsInput = it },
                    isDebitTransaction = isDebitTransaction,
                    effectiveTransactionAmountPaise = effectiveTransactionAmountPaise,
                    isSmsTransaction = isSmsTransaction,
                    amountOverrideState = amountOverrideState,
                    amountOverrideError = amountOverrideError,
                    onAmountUserValueChange = { pendingRevertAmountOverride = false },
                    onRevertToParsed =
                        if (isSmsTransaction && transaction.hasAmountOverride) {
                            {
                                if (isEffectivelyMasked && amountOverrideState.isMasked) {
                                    pendingRevertAmountOverride = true
                                    if (amountOverrideState.text.isNotEmpty()) {
                                        amountOverrideState.onValueChange("")
                                    }
                                } else {
                                    pendingRevertAmountOverride = false
                                    amountOverrideState.onValueChange(
                                        PassbookBudgetCalculator.formatPaiseForInput(
                                            paise = effectiveParsedPaise,
                                            currencyCode = transaction.currencyCode,
                                        ),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    hideBalances = hideBalances,
                    isSheetRevealed = isSheetRevealed,
                    isEffectivelyMasked = isEffectivelyMasked,
                    excludedFromSpend = excludedFromSpendInput,
                    onExcludedFromSpendChange = { excluded ->
                        excludedFromSpendInput = excluded
                        if (excluded) {
                            personalShareState.onValueChange("")
                            splitDraftLegs.clear()
                            isSplitModeActive = false
                        }
                    },
                    personalShareState = personalShareState,
                    personalShareError = personalShareError,
                    personalShareSpokenError = personalShareSpokenError,
                    allTransactions = allTransactions,
                    refundLinks = refundLinks,
                    annotation = annotation,
                    onLinkRefund = onLinkRefund,
                    onUnlinkRefund = onUnlinkRefund,
                    linkedIouSummaries = linkedIouSummaries,
                    onMarkOrEditIou = onMarkOrEditIou,
                    onSplitBill = onSplitBill,
                    onShareSplitSummary =
                        if (onShareSplitSummary != null) {
                            { onShareSplitSummary(isSheetRevealed) }
                        } else {
                            null
                        },
                    onOpenPairedTransaction = requestOpenPairedTransaction,
                    onSetSheetRevealed = { isSheetRevealed = it },
                    onRequestOpenSourceSms = requestOpenSourceSms,
                    personalShareBringIntoViewRequester = personalShareBringIntoViewRequester,
                    amountOverrideBringIntoViewRequester = amountOverrideBringIntoViewRequester,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            TransactionDetailStickyFooter(
                enabled = canSaveDetailChanges,
                onSave = { commitBufferedChanges(true) },
                onDuplicate = if (manualCashExpense == null) requestDuplicateTransaction else null,
            )
        }
    }

    val activePreview = previewingReceipt
    val loadReceiptBytes = receiptCallbacks?.onLoadReceiptBytes
    if (activePreview != null && loadReceiptBytes != null) {
        PassbookReceiptViewerDialog(
            attachment = activePreview,
            loadReceiptBytes = loadReceiptBytes,
            onDelete = { attachmentId -> receiptCallbacks.onDeleteReceipt?.invoke(attachmentId) },
            onDismiss = { previewingReceipt = null },
        )
    }

    val activeUnsavedAction = pendingUnsavedAction
    if (activeUnsavedAction != null) {
        PassbookUnsavedChangesDialog(
            canSave = canSaveDetailChanges,
            hasValidationIssues = unsavedValidationIssues.isNotEmpty(),
            validBodyText = stringResource(R.string.passbook_detail_unsaved_body),
            invalidBodyText = stringResource(R.string.passbook_detail_unsaved_invalid_body),
            testTags =
                PassbookUnsavedChangesDialogTestTags(
                    dialog = "detail_unsaved_changes_dialog",
                    validationIssues = "detail_unsaved_validation_issues",
                    keepEditingButton = "detail_unsaved_keep_editing_button",
                    saveButton = "detail_unsaved_save_button",
                    discardButton = "detail_unsaved_discard_button",
                ),
            onKeepEditing = {
                pendingUnsavedAction = null
                if (!canSaveDetailChanges) {
                    val target =
                        when {
                            billedInrOverrideError != null -> DetailValidationScrollTarget.BILLED_INR_OVERRIDE
                            !splitValidation.isValid -> DetailValidationScrollTarget.CATEGORY_SPLITS
                            personalShareError != null -> DetailValidationScrollTarget.PERSONAL_SHARE
                            amountOverrideError != null -> DetailValidationScrollTarget.AMOUNT_OVERRIDE
                            else -> null
                        }
                    if (hasMoreDetailsError) {
                        isMoreDetailsExpanded = true
                    }
                    if (target != null) {
                        pendingScrollTarget = target
                        scrollRequestNonce++
                    }
                }
            },
            onDiscard = {
                pendingUnsavedAction = null
                when (activeUnsavedAction) {
                    PendingDetailUnsavedAction.Dismiss -> onDismiss()
                    PendingDetailUnsavedAction.EditManualCash -> {
                        if (manualCashExpense != null && onEditManualCash != null) {
                            onEditManualCash(manualCashExpense)
                        } else {
                            onDismiss()
                        }
                    }
                    PendingDetailUnsavedAction.DuplicateTransaction -> {
                        invokeDuplicateTransaction(false)
                    }
                    PendingDetailUnsavedAction.OpenSourceSms -> {
                        sourceSms?.smsId?.let(onOpenSourceSms) ?: onDismiss()
                    }
                    is PendingDetailUnsavedAction.OpenPairedTransaction -> {
                        onOpenPairedTransaction(activeUnsavedAction.pairedTransactionId)
                    }
                }
            },
            onSave = {
                if (!canSaveDetailChanges) {
                    return@PassbookUnsavedChangesDialog
                }
                pendingUnsavedAction = null
                when (activeUnsavedAction) {
                    PendingDetailUnsavedAction.Dismiss -> commitBufferedChanges(true)
                    PendingDetailUnsavedAction.EditManualCash -> {
                        if (commitBufferedChanges(false)) {
                            if (manualCashExpense != null && onEditManualCash != null) {
                                val updatedExpense =
                                    manualCashExpense.copy(
                                        merchantName = merchantInput.trim().ifBlank { manualCashExpense.merchantName },
                                        category = selectedCategoryKeyOverride?.builtInOrNull,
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
                    PendingDetailUnsavedAction.DuplicateTransaction -> {
                        if (commitBufferedChanges(false)) {
                            invokeDuplicateTransaction(true)
                        }
                    }
                    PendingDetailUnsavedAction.OpenSourceSms -> {
                        if (commitBufferedChanges(false)) {
                            sourceSms?.smsId?.let(onOpenSourceSms) ?: onDismiss()
                        }
                    }
                    is PendingDetailUnsavedAction.OpenPairedTransaction -> {
                        if (commitBufferedChanges(false)) {
                            onOpenPairedTransaction(activeUnsavedAction.pairedTransactionId)
                        }
                    }
                }
            },
        ) {
            unsavedValidationIssues.forEach { issue ->
                Text(
                    text = "• $issue",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun TransactionDetailReceiptSection(
    transactionId: String,
    receiptCallbacks: PassbookReceiptHostCallbacks?,
    receiptPickerLaunchers: PassbookReceiptPickerLaunchers,
    onPreviewAttachment: (PassbookReceiptAttachment) -> Unit,
) {
    if (receiptCallbacks == null) return
    key(transactionId) {
        val observedFlow =
            remember(receiptCallbacks, transactionId) {
                receiptCallbacks.observeTransactionUiState?.invoke(transactionId)
            }
        val receiptUiState =
            if (observedFlow != null) {
                observedFlow
                    .collectAsStateWithLifecycle(
                        initialValue = PassbookReceiptUiState(transactionId = transactionId),
                    ).value
            } else {
                PassbookReceiptUiState(
                    transactionId = transactionId,
                    attachments = receiptCallbacks.attachmentsByTransactionId[transactionId].orEmpty(),
                    isAttaching = receiptCallbacks.isAttaching,
                    feedback = receiptCallbacks.feedback,
                )
            }
        val canAttachReceipt = !receiptCallbacks.isFinanceLocked && receiptCallbacks.onAttachReceipt != null
        if (canAttachReceipt || receiptUiState.attachments.isNotEmpty()) {
            PassbookReceiptAttachmentsStrip(
                attachments = receiptUiState.attachments,
                isAttaching = receiptUiState.isAttaching,
                feedbackMessage =
                    receiptPickerLaunchers.unavailableFeedbackFor(transactionId)
                        ?: receiptUiState.feedbackMessageFor(transactionId),
                onAddPhotoClick = { receiptPickerLaunchers.launchPhotoPicker(transactionId) },
                onAddPdfClick = { receiptPickerLaunchers.launchPdfPicker(transactionId) },
                onPreviewAttachment = onPreviewAttachment,
                onDeleteAttachment = { attachmentId -> receiptCallbacks.onDeleteReceipt?.invoke(attachmentId) },
                onDismissFeedback = {
                    receiptPickerLaunchers.clearPickerUnavailableFeedback()
                    receiptCallbacks.onDismissFeedback?.invoke()
                },
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun buildMoreDetailsSummary(
    excludedFromSpend: Boolean,
    personalSharePaise: Long?,
    currencyCode: String,
    isEffectivelyMasked: Boolean,
    hasActiveRefundLink: Boolean,
    hasPairedTransferRoute: Boolean,
    tagCount: Int,
): String {
    val parts =
        buildList {
            if (excludedFromSpend) {
                add(stringResource(R.string.passbook_detail_more_summary_excluded))
            } else if (personalSharePaise != null) {
                if (isEffectivelyMasked) {
                    add(stringResource(R.string.passbook_detail_more_summary_share_hidden))
                } else {
                    add(
                        stringResource(
                            R.string.passbook_detail_more_summary_share,
                            InrCurrencyFormatter.formatAmount(personalSharePaise, currencyCode),
                        ),
                    )
                }
            }
            if (hasActiveRefundLink) {
                add(stringResource(R.string.passbook_detail_more_summary_refund_linked))
            }
            if (hasPairedTransferRoute) {
                add(stringResource(R.string.passbook_detail_more_summary_transfer_route))
            }
            if (tagCount > 0) {
                add(pluralStringResource(R.plurals.passbook_detail_more_summary_tags, tagCount, tagCount))
            }
        }
    return if (parts.isEmpty()) {
        stringResource(R.string.passbook_detail_more_details_default_summary)
    } else {
        parts.joinToString(" · ")
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun TransactionDetailReportedBalanceCard(
    transaction: FinancialTransaction,
    isEffectivelyMasked: Boolean,
) {
    val balance = resolvePostTransactionBalance(transaction) ?: return
    val label =
        if (balance.kind == PostTransactionBalanceKind.AVAILABLE_CREDIT_LIMIT) {
            stringResource(R.string.passbook_detail_available_limit_label)
        } else {
            stringResource(R.string.passbook_detail_reported_balance_label)
        }
    val amountDisplay =
        passbookMaskedAmountDisplay(
            paise = balance.amountPaise,
            hideBalances = isEffectivelyMasked,
        )
    val cardCd = stringResource(R.string.passbook_detail_reported_balance_cd, label, amountDisplay.spokenText)

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("detail_reported_balance_row")
                .passbookMaskedContainerSemantics(contentDescription = cardCd),
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.passbook_detail_reported_balance_source),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = amountDisplay.visualText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun PassbookAccountBalanceHistoryHost(
    account: FinancialAccountRef,
    accountDisplayLabel: String,
    fallbackTransactions: List<FinancialTransaction>,
    hideBalances: Boolean,
    referenceTimeMillis: Long,
    onLoadAccountHistoryTransactions: (suspend (String) -> List<FinancialTransaction>)?,
    onSelectTransaction: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var persistedTransactions by remember(account.accountId) {
        mutableStateOf<List<FinancialTransaction>?>(null)
    }
    var isLoadingHistory by remember(account.accountId, onLoadAccountHistoryTransactions) {
        mutableStateOf(onLoadAccountHistoryTransactions != null)
    }
    LaunchedEffect(account.accountId, onLoadAccountHistoryTransactions) {
        if (onLoadAccountHistoryTransactions != null) {
            isLoadingHistory = true
            try {
                val persisted = onLoadAccountHistoryTransactions(account.accountId)
                if (persisted.isNotEmpty()) {
                    persistedTransactions = persisted
                }
            } finally {
                isLoadingHistory = false
            }
        } else {
            isLoadingHistory = false
        }
    }
    val effectiveTransactions =
        remember(account.accountId, persistedTransactions, fallbackTransactions) {
            persistedTransactions ?: fallbackTransactions.filter { it.accountId == account.accountId }
        }
    PassbookAccountBalanceHistorySheet(
        account = account,
        accountDisplayLabel = accountDisplayLabel,
        transactions = effectiveTransactions,
        hideBalances = hideBalances,
        referenceTimeMillis = referenceTimeMillis,
        onSelectTransaction = onSelectTransaction,
        onDismiss = onDismiss,
        isLoadingHistory = isLoadingHistory,
    )
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun TransactionDetailStickyHeader(
    transaction: FinancialTransaction,
    transactionAmountDisplay: MaskedAmountDisplay,
    hideBalances: Boolean,
    isSheetRevealed: Boolean,
    isEffectivelyMasked: Boolean,
    onToggleReveal: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            SectionHeader(
                title = stringResource(R.string.passbook_detail_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val headerPrefix =
                if (isManualCashTransaction(transaction)) {
                    stringResource(
                        R.string.passbook_subtitle_manual_cash,
                        PassbookDateFormatters.formatDayMonth(transaction.occurredAtEpochMillis),
                    )
                } else if (isImportedCsvTransaction(transaction)) {
                    val importedTag = stringResource(R.string.passbook_badge_imported)
                    if (transaction.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
                        "${transaction.institution} · $importedTag"
                    } else {
                        "${transaction.institution} ··${transaction.last4} · $importedTag"
                    }
                } else if (transaction.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
                    transaction.institution
                } else {
                    "${transaction.institution} ··${transaction.last4}"
                }
            PassbookMaskedText(
                visualText = "$headerPrefix · ${transactionAmountDisplay.visualText}",
                spokenText = "$headerPrefix · ${transactionAmountDisplay.spokenText}",
                isMasked = isEffectivelyMasked,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("detail_header_subtitle"),
            )
        }
        if (hideBalances) {
            val toggleActionLabel =
                stringResource(
                    if (isSheetRevealed) {
                        R.string.passbook_detail_privacy_hide_cd
                    } else {
                        R.string.passbook_detail_privacy_show_cd
                    },
                )
            val toggleStateDesc =
                stringResource(
                    if (isSheetRevealed) {
                        R.string.passbook_detail_privacy_state_visible
                    } else {
                        R.string.passbook_detail_privacy_state_hidden
                    },
                )
            OutlinedButton(
                onClick = onToggleReveal,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            stateDescription = toggleStateDesc
                            onClick(label = toggleActionLabel, action = null)
                        }.testTag("detail_privacy_toggle_button"),
            ) {
                Icon(
                    imageVector =
                        if (isSheetRevealed) {
                            Icons.Outlined.VisibilityOff
                        } else {
                            Icons.Outlined.Visibility
                        },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text =
                        stringResource(
                            if (isSheetRevealed) {
                                R.string.passbook_detail_privacy_hide
                            } else {
                                R.string.passbook_detail_privacy_show
                            },
                        ),
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
        }
        IconButton(
            onClick = onDismiss,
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
}

@Composable
private fun TransactionDetailSmsAmountEditor(
    transaction: FinancialTransaction,
    amountState: PassbookPrivacyAmountState,
    errorMessage: String?,
    isEffectivelyMasked: Boolean,
    onAmountUserValueChange: () -> Unit,
    onRevertToParsed: (() -> Unit)?,
) {
    val currencySymbol = InrCurrencyFormatter.currencySymbolOrPrefix(transaction.currencyCode)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PassbookPrivacyAmountField(
            state = amountState,
            label = stringResource(R.string.passbook_detail_amount_label, currencySymbol),
            placeholder = stringResource(R.string.passbook_detail_amount_placeholder),
            privacyHint = stringResource(R.string.passbook_detail_amount_privacy_preserved_hint),
            revealContentDescription = stringResource(R.string.passbook_detail_amount_privacy_reveal_cd),
            hideContentDescription = stringResource(R.string.passbook_detail_amount_privacy_hide_cd),
            errorMessage = errorMessage,
            onUserValueChange = onAmountUserValueChange,
            inputTestTag = "detail_amount_override_input",
            errorTestTag = "detail_amount_override_error",
            revealButtonTestTag = "detail_amount_override_reveal_button",
            hintTestTag = "detail_amount_override_privacy_hint",
            modifier = Modifier.fillMaxWidth(),
        )
        if (transaction.hasAmountOverride && onRevertToParsed != null) {
            val parsedDisplay =
                passbookMaskedAmountDisplay(
                    paise = transaction.effectiveParsedAmountPaise,
                    hideBalances = isEffectivelyMasked,
                    currencyCode = transaction.currencyCode,
                )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PassbookMaskedText(
                    visualText = stringResource(R.string.passbook_detail_amount_parsed_label, parsedDisplay.visualText),
                    spokenText = stringResource(R.string.passbook_detail_amount_parsed_label, parsedDisplay.spokenText),
                    isMasked = isEffectivelyMasked,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("detail_amount_parsed_label"),
                )
                TextButton(
                    onClick = onRevertToParsed,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("detail_amount_revert_button"),
                ) {
                    Text(stringResource(R.string.passbook_detail_amount_revert_button))
                }
            }
        }
    }
}

@Composable
private fun TransactionDetailManualCashCard(
    direction: TransactionDirection,
    requestEditManualCash: (() -> Unit)?,
    onDuplicateManualCash: (() -> Unit)? = null,
    onDeleteManualCash: (() -> Unit)?,
    onMergeManualCash: (() -> Unit)? = null,
) {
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
                text =
                    stringResource(
                        if (direction == TransactionDirection.CREDIT) {
                            R.string.passbook_detail_cash_income_entry_header
                        } else {
                            R.string.passbook_detail_cash_entry_header
                        },
                    ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 8.dp),
            )
            val hasManualCashActions =
                listOfNotNull(
                    requestEditManualCash,
                    onDuplicateManualCash,
                    onDeleteManualCash,
                    onMergeManualCash,
                ).isNotEmpty()
            if (hasManualCashActions) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onMergeManualCash != null) {
                        TextButton(
                            onClick = onMergeManualCash,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookBulkSelectionTestTags.DETAIL_MERGE_BUTTON),
                        ) {
                            Text(stringResource(R.string.passbook_detail_merge_cash_button))
                        }
                    }
                    if (onDuplicateManualCash != null) {
                        TextButton(
                            onClick = onDuplicateManualCash,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("detail_duplicate_cash_button"),
                        ) {
                            Text(stringResource(R.string.passbook_detail_duplicate_button))
                        }
                    }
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

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun TransactionDetailMoreDetailsSection(
    expanded: Boolean,
    summary: String,
    onToggleExpanded: () -> Unit,
    transaction: FinancialTransaction,
    sourceSms: PassbookSmsRecord?,
    selectedState: FinancialTransactionState,
    onSelectState: (FinancialTransactionState) -> Unit,
    tagsInput: String,
    onTagsInputChange: (String) -> Unit,
    isDebitTransaction: Boolean,
    effectiveTransactionAmountPaise: Long,
    isSmsTransaction: Boolean,
    amountOverrideState: PassbookPrivacyAmountState,
    amountOverrideError: String?,
    onAmountUserValueChange: () -> Unit,
    onRevertToParsed: (() -> Unit)?,
    hideBalances: Boolean,
    isSheetRevealed: Boolean,
    isEffectivelyMasked: Boolean,
    excludedFromSpend: Boolean,
    onExcludedFromSpendChange: (Boolean) -> Unit,
    personalShareState: PassbookPrivacyAmountState,
    personalShareError: String?,
    personalShareSpokenError: String?,
    allTransactions: List<FinancialTransaction>,
    refundLinks: List<RefundLink>,
    annotation: TransactionAnnotation?,
    onLinkRefund: (String, String, Long) -> Unit,
    onUnlinkRefund: (String, String) -> Unit,
    linkedIouSummaries: List<PassbookIouEntrySummary> = emptyList(),
    onMarkOrEditIou: (() -> Unit)? = null,
    onSplitBill: (() -> Unit)? = null,
    onShareSplitSummary: (() -> ActivityLaunchResult)? = null,
    onOpenPairedTransaction: (String) -> Unit,
    onSetSheetRevealed: (Boolean) -> Unit,
    onRequestOpenSourceSms: () -> Unit,
    personalShareBringIntoViewRequester: BringIntoViewRequester,
    amountOverrideBringIntoViewRequester: BringIntoViewRequester,
) {
    val toggleActionLabel =
        stringResource(
            if (expanded) {
                R.string.passbook_detail_more_details_collapse_cd
            } else {
                R.string.passbook_detail_more_details_expand_cd
            },
        )
    val toggleStateDesc =
        stringResource(
            if (expanded) {
                R.string.passbook_detail_more_details_state_expanded
            } else {
                R.string.passbook_detail_more_details_state_collapsed
            },
        )
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PrivateSmsInteractiveRowSurface(
            onClick = onToggleExpanded,
            shape = MaterialTheme.shapes.large,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .semantics {
                        role = Role.Button
                        onClick(label = toggleActionLabel, action = null)
                        stateDescription = toggleStateDesc
                    }.testTag("detail_more_details_toggle"),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_detail_more_details_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("detail_more_details_summary"),
                    )
                }
                Icon(
                    imageVector =
                        if (expanded) {
                            Icons.Filled.ExpandLess
                        } else {
                            Icons.Filled.ExpandMore
                        },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (expanded) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("detail_more_details_content"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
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
                            onClick = { onSelectState(option) },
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

                PrivateSmsLabeledTextField(
                    value = tagsInput,
                    onValueChange = onTagsInputChange,
                    label = stringResource(R.string.passbook_detail_tags_label),
                    placeholder = stringResource(R.string.passbook_detail_tags_placeholder),
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("detail_tags_input"),
                )

                if (isDebitTransaction) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .bringIntoViewRequester(personalShareBringIntoViewRequester),
                    ) {
                        DebitSpendAdjustmentControls(
                            transactionAmountPaise = effectiveTransactionAmountPaise,
                            currencyCode = transaction.currencyCode,
                            isEffectivelyMasked = isEffectivelyMasked,
                            excludedFromSpend = excludedFromSpend,
                            personalShareState = personalShareState,
                            personalShareError = personalShareError,
                            personalShareSpokenError = personalShareSpokenError,
                            onExcludedFromSpendChange = onExcludedFromSpendChange,
                        )
                    }
                }

                if (isSmsTransaction) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .bringIntoViewRequester(amountOverrideBringIntoViewRequester),
                    ) {
                        TransactionDetailSmsAmountEditor(
                            transaction = transaction,
                            amountState = amountOverrideState,
                            errorMessage = amountOverrideError,
                            isEffectivelyMasked = isEffectivelyMasked,
                            onAmountUserValueChange = onAmountUserValueChange,
                            onRevertToParsed = onRevertToParsed,
                        )
                    }
                }

                PassbookRefundLinkingSection(
                    transaction = transaction,
                    allTransactions = allTransactions,
                    refundLinks = refundLinks,
                    annotation = annotation,
                    isEffectivelyMasked = isEffectivelyMasked,
                    onLinkRefund = onLinkRefund,
                    onUnlinkRefund = onUnlinkRefund,
                    onOpenPairedTransaction = onOpenPairedTransaction,
                )

                if (
                    transaction.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                    transaction.counterpartyLast4 != null
                ) {
                    TransactionDetailPairedTransferCard(transaction = transaction)
                }

                if (sourceSms != null) {
                    TransactionDetailSourceSmsCard(
                        sourceSms = sourceSms,
                        hideBalances = hideBalances,
                        isSheetRevealed = isSheetRevealed,
                        isEffectivelyMasked = isEffectivelyMasked,
                        onSetSheetRevealed = onSetSheetRevealed,
                        onRequestOpenSourceSms = onRequestOpenSourceSms,
                    )
                }

                if (onMarkOrEditIou != null || onSplitBill != null) {
                    PassbookTransactionIouSection(
                        linkedIouSummaries = linkedIouSummaries,
                        isEffectivelyMasked = isEffectivelyMasked,
                        onMarkOrEditIou = onMarkOrEditIou,
                        onSplitBill = onSplitBill,
                        onShareSplitSummary = onShareSplitSummary,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransactionDetailPairedTransferCard(transaction: FinancialTransaction) {
    val counterpartyLast4 = transaction.counterpartyLast4 ?: return
    val validatedCounterpartyLast4 = AccountMaskValidator.requireMaskedLast4(counterpartyLast4)
    val routeText =
        if (transaction.last4 == IndianFinancialSmsExtractor.UNKNOWN_LAST4) {
            "${transaction.institution} to ··$validatedCounterpartyLast4"
        } else {
            val validatedSourceLast4 = AccountMaskValidator.requireMaskedLast4(transaction.last4)
            stringResource(
                R.string.passbook_subtitle_transfer_to,
                transaction.institution,
                validatedSourceLast4,
                validatedCounterpartyLast4,
            )
        }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("detail_paired_transfer_route"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_badge_internal_transfer),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = routeText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun TransactionDetailSourceSmsCard(
    sourceSms: PassbookSmsRecord,
    hideBalances: Boolean,
    isSheetRevealed: Boolean,
    isEffectivelyMasked: Boolean,
    onSetSheetRevealed: (Boolean) -> Unit,
    onRequestOpenSourceSms: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.passbook_detail_source_sms_header, sourceSms.senderAddress),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            if (isEffectivelyMasked) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("detail_sms_privacy_placeholder"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.VisibilityOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.passbook_detail_sms_hidden_placeholder),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PrivateSmsOutlinedButton(
                    onClick = { onSetSheetRevealed(true) },
                    modifier = Modifier.testTag("detail_sms_reveal_button"),
                ) {
                    Text(stringResource(R.string.passbook_detail_sms_show_preview))
                }
            } else {
                Text(
                    text = AccountMaskValidator.redactAccountRuns(sourceSms.body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("detail_sms_body_text"),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onRequestOpenSourceSms,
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
                if (hideBalances && isSheetRevealed) {
                    TextButton(
                        onClick = { onSetSheetRevealed(false) },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("detail_sms_hide_button"),
                    ) {
                        Text(stringResource(R.string.passbook_detail_sms_hide_preview))
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransactionDetailStickyFooter(
    enabled: Boolean,
    onSave: () -> Unit,
    onDuplicate: (() -> Unit)? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val horizontalPadding = 16.dp
        val footerModifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding, vertical = 12.dp)
        if (onDuplicate != null) {
            AdaptiveActionRow(
                primaryAction = { actionModifier ->
                    Button(
                        onClick = onSave,
                        enabled = enabled,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        modifier =
                            actionModifier
                                .heightIn(min = 48.dp)
                                .testTag("save_override_button"),
                    ) {
                        Text(stringResource(R.string.passbook_save_override_button))
                    }
                },
                secondaryAction = { actionModifier ->
                    PrivateSmsOutlinedButton(
                        onClick = onDuplicate,
                        modifier =
                            actionModifier
                                .heightIn(min = 48.dp)
                                .testTag("detail_duplicate_transaction_button"),
                    ) {
                        Text(stringResource(R.string.passbook_detail_duplicate_button))
                    }
                },
                modifier = footerModifier,
                minWidthForInline = 288.dp,
            )
        } else {
            Box(modifier = footerModifier) {
                Button(
                    onClick = onSave,
                    enabled = enabled,
                    shape = CircleShape,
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
    }
}

@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun CategoryOverrideSelector(
    transaction: FinancialTransaction,
    currentCategoryKeyOverride: PassbookCategoryKey?,
    customCategories: List<PassbookCustomCategory>,
    merchantRuleKey: String,
    merchantDisplayName: String,
    activeMerchantRuleKey: PassbookCategoryKey?,
    merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    onOpenMerchantRules: ((String) -> Unit)? = null,
    applyToMerchant: Boolean,
    onToggleApplyToMerchant: (Boolean) -> Unit,
    onSelectCategoryKeyOverride: (PassbookCategoryKey?) -> Unit,
    onClearMerchantRule: () -> Unit,
    onAddCustomCategory: (String) -> PassbookCustomCategoryCreateResult,
    onDeleteCustomCategory: (String) -> Unit,
    onAddCustomCategoryWithVisuals: ((String, String, String, String) -> PassbookCustomCategoryCreateResult)? = null,
    customCategoryGroups: List<PassbookCategoryGroup> = emptyList(),
    onAddCategoryGroup: (String, String, String) -> PassbookCategoryGroupSaveResult = { _, _, _ ->
        PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.EMPTY)
    },
    onRenameCategoryGroup: (String, String, String?, String?) -> PassbookCategoryGroupSaveResult = { _, _, _, _ ->
        PassbookCategoryGroupSaveResult.Invalid(PassbookCategoryGroupValidationError.NOT_FOUND)
    },
    onDeleteCategoryGroup: (String) -> Boolean = { false },
    onStartCategorySplit: ((PassbookCategoryKey) -> Unit)? = null,
) {
    val resources = LocalResources.current
    val autoCategoryKey =
        remember(transaction, merchantRuleKey, activeMerchantRuleKey, merchantPatternRules, customCategories) {
            val rules =
                if (merchantRuleKey.isNotEmpty() && activeMerchantRuleKey != null) {
                    mapOf(merchantRuleKey to activeMerchantRuleKey)
                } else {
                    emptyMap()
                }
            PassbookExpenseCategorizer.categorizeKey(
                txn = transaction,
                merchantRules = rules,
                merchantPatternRules = merchantPatternRules,
                validCustomCategoryIds = customCategories.mapTo(hashSetOf()) { it.id },
            )
        }
    val autoLabel =
        remember(autoCategoryKey, customCategories, resources) {
            val resolved = resolvePassbookCategory(autoCategoryKey, customCategories)
            resolved.builtIn?.let { resources.getString(it.labelResId) } ?: resolved.label
        }

    var showCreator by rememberSaveable(transaction.id) { mutableStateOf(false) }
    var showGroupManager by rememberSaveable(transaction.id) { mutableStateOf(false) }
    var newCategoryName by rememberSaveable(transaction.id) { mutableStateOf("") }
    var newCategoryGroupId by rememberSaveable(transaction.id) { mutableStateOf(PassbookDefaultCategoryGroups.OTHER_ID) }
    var newCategoryIconKey by rememberSaveable(transaction.id) { mutableStateOf(DEFAULT_CUSTOM_CATEGORY_ICON_KEY) }
    var newCategoryColorToken by rememberSaveable(transaction.id) { mutableStateOf(DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN) }
    var creatorError by rememberSaveable(transaction.id) { mutableStateOf<PassbookCustomCategoryValidationError?>(null) }
    var pendingDeleteCustomCategoryId by rememberSaveable(transaction.id) { mutableStateOf<String?>(null) }
    var showClearMerchantRuleConfirm by rememberSaveable(transaction.id, merchantRuleKey, activeMerchantRuleKey) {
        mutableStateOf(false)
    }
    val allAvailableGroups = remember(customCategoryGroups) { resolveAllPassbookCategoryGroups(customCategoryGroups) }

    SectionHeader(
        title = stringResource(R.string.passbook_detail_category_header),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        trailingAccessory = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PrivateSmsFilterChip(
                    selected = showCreator,
                    onClick = {
                        showCreator = !showCreator
                        creatorError = null
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.passbook_custom_category_add_chip),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    role = Role.Button,
                    shape = CircleShape,
                    colors =
                        FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            labelColor = MaterialTheme.colorScheme.primary,
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    modifier = Modifier.testTag("category_add_custom_chip"),
                )
                PrivateSmsFilterChip(
                    selected = showGroupManager,
                    onClick = { showGroupManager = !showGroupManager },
                    label = {
                        Text(
                            text = stringResource(R.string.passbook_category_group_manage_chip),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    role = Role.Button,
                    shape = CircleShape,
                    colors =
                        FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            labelColor = MaterialTheme.colorScheme.primary,
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    modifier = Modifier.testTag(PassbookCategoryVisualTestTags.GROUP_MANAGER_TOGGLE_CHIP),
                )
                if (onStartCategorySplit != null) {
                    PrivateSmsFilterChip(
                        selected = false,
                        onClick = { onStartCategorySplit(autoCategoryKey) },
                        label = {
                            Text(
                                text = stringResource(R.string.passbook_detail_split_categories_button),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                        role = Role.Button,
                        shape = CircleShape,
                        colors =
                            FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                labelColor = MaterialTheme.colorScheme.primary,
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        modifier = Modifier.testTag("detail_split_categories_toggle_button"),
                    )
                }
                if (onOpenMerchantRules != null) {
                    val prefillPattern =
                        merchantDisplayName
                            .trim()
                            .ifEmpty { transaction.merchantDisplayName.trim().ifEmpty { merchantRuleKey } }
                    PrivateSmsFilterChip(
                        selected = false,
                        onClick = { onOpenMerchantRules(prefillPattern) },
                        label = {
                            Text(
                                text = stringResource(R.string.passbook_merchant_rules_manage_shortcut),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                        role = Role.Button,
                        shape = CircleShape,
                        colors =
                            FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                labelColor = MaterialTheme.colorScheme.primary,
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        modifier = Modifier.testTag(PassbookMerchantRulesTestTags.MANAGE_SHORTCUT_BUTTON),
                    )
                }
            }
        },
    ) {
        val isAutoSelected = currentCategoryKeyOverride == null
        CategoryOptionChip(
            label = stringResource(R.string.passbook_detail_category_auto, autoLabel),
            isSelected = isAutoSelected,
            testTag = "category_chip_AUTO",
            onClick = { onSelectCategoryKeyOverride(null) },
        )
        PassbookExpenseCategory.entries.forEach { category ->
            val key = PassbookCategoryKey.of(category)
            CategoryOptionChip(
                label = stringResource(category.labelResId),
                isSelected = currentCategoryKeyOverride == key,
                testTag = "category_chip_${category.name}",
                iconKey = category.defaultIconKey,
                colorToken = category.defaultColorToken,
                onClick = { onSelectCategoryKeyOverride(key) },
            )
        }
        customCategories.forEach { customCategory ->
            CategoryOptionChip(
                label = customCategory.label,
                isSelected = currentCategoryKeyOverride == customCategory.key,
                testTag = "category_chip_${customCategory.key.rawKey}",
                iconKey = customCategory.effectiveIconKey,
                colorToken = customCategory.effectiveColorToken,
                onClick = { onSelectCategoryKeyOverride(customCategory.key) },
            )
        }
    }

    if (customCategories.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            customCategories.forEach { customCategory ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = customCategory.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    IconButton(
                        onClick = { pendingDeleteCustomCategoryId = customCategory.id },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("category_delete_${customCategory.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription =
                                stringResource(
                                    R.string.passbook_custom_category_delete_cd,
                                    customCategory.label,
                                ),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }

    val categoryPendingDelete =
        pendingDeleteCustomCategoryId?.let { id -> customCategories.firstOrNull { it.id == id } }
    if (categoryPendingDelete != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_custom_category_delete_confirm_title, categoryPendingDelete.label),
            impactSummary =
                stringResource(
                    R.string.passbook_custom_category_delete_confirm_body,
                    categoryPendingDelete.label,
                ),
            confirmLabel = stringResource(R.string.passbook_custom_category_delete_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = {
                pendingDeleteCustomCategoryId = null
                onDeleteCustomCategory(categoryPendingDelete.id)
            },
            onDismiss = { pendingDeleteCustomCategoryId = null },
            dialogTestTag = PassbookCustomCategoryDeleteTestTags.DIALOG,
            confirmTestTag = PassbookCustomCategoryDeleteTestTags.CONFIRM_BUTTON,
            dismissTestTag = PassbookCustomCategoryDeleteTestTags.CANCEL_BUTTON,
        )
    }

    if (showCreator) {
        PassbookCustomCategoryCreatorPanel(
            name = newCategoryName,
            onNameChange = {
                newCategoryName = it
                creatorError = null
            },
            selectedGroupId = newCategoryGroupId,
            onSelectGroupId = { newCategoryGroupId = it },
            selectedIconKey = newCategoryIconKey,
            onSelectIconKey = { newCategoryIconKey = it },
            selectedColorToken = newCategoryColorToken,
            onSelectColorToken = { newCategoryColorToken = it },
            availableGroups = allAvailableGroups,
            error = creatorError,
            onCreateClick = {
                val result =
                    if (onAddCustomCategoryWithVisuals != null) {
                        onAddCustomCategoryWithVisuals(
                            newCategoryName,
                            newCategoryGroupId,
                            newCategoryIconKey,
                            newCategoryColorToken,
                        )
                    } else {
                        onAddCustomCategory(newCategoryName)
                    }
                when (result) {
                    is PassbookCustomCategoryCreateResult.Created -> {
                        onSelectCategoryKeyOverride(result.category.key)
                        newCategoryName = ""
                        newCategoryGroupId = PassbookDefaultCategoryGroups.OTHER_ID
                        newCategoryIconKey = DEFAULT_CUSTOM_CATEGORY_ICON_KEY
                        newCategoryColorToken = DEFAULT_CUSTOM_CATEGORY_COLOR_TOKEN
                        creatorError = null
                        showCreator = false
                    }

                    is PassbookCustomCategoryCreateResult.Invalid -> {
                        creatorError = result.error
                    }
                }
            },
        )
    }

    if (showGroupManager) {
        PassbookCategoryGroupManagerSection(
            customGroups = customCategoryGroups,
            onAddCategoryGroup = onAddCategoryGroup,
            onRenameCategoryGroup = onRenameCategoryGroup,
            onDeleteCategoryGroup = onDeleteCategoryGroup,
        )
    }

    if (merchantRuleKey.isNotEmpty() && activeMerchantRuleKey != null) {
        val activeRuleLabel =
            remember(activeMerchantRuleKey, customCategories, resources) {
                val resolved = resolvePassbookCategory(activeMerchantRuleKey, customCategories)
                resolved.builtIn?.let { resources.getString(it.labelResId) } ?: resolved.label
            }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StateBadgePill(
                text = stringResource(R.string.passbook_merchant_rule_active_badge, activeRuleLabel),
                backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier =
                    Modifier
                        .semantics(mergeDescendants = true) {}
                        .testTag("merchant_rule_active_badge"),
            )
            TextButton(
                onClick = { showClearMerchantRuleConfirm = true },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("merchant_rule_clear_button"),
            ) {
                Text(stringResource(R.string.passbook_merchant_rule_clear))
            }
        }
    }

    if (showClearMerchantRuleConfirm && merchantRuleKey.isNotEmpty() && activeMerchantRuleKey != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_merchant_rule_clear_confirm_title),
            impactSummary =
                stringResource(
                    R.string.passbook_merchant_rule_clear_confirm_body,
                    merchantDisplayName,
                ),
            confirmLabel = stringResource(R.string.passbook_merchant_rule_clear_confirm_action),
            cancelLabel = stringResource(R.string.passbook_cancel),
            onConfirm = {
                showClearMerchantRuleConfirm = false
                onClearMerchantRule()
            },
            onDismiss = { showClearMerchantRuleConfirm = false },
            dialogTestTag = PassbookMerchantRuleClearTestTags.DIALOG,
            confirmTestTag = PassbookMerchantRuleClearTestTags.CONFIRM_BUTTON,
            dismissTestTag = PassbookMerchantRuleClearTestTags.CANCEL_BUTTON,
        )
    }

    if (merchantRuleKey.isNotEmpty() && currentCategoryKeyOverride != null) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = applyToMerchant,
                        role = Role.Checkbox,
                        onValueChange = onToggleApplyToMerchant,
                    ).testTag("merchant_rule_apply_all_checkbox"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(
                checked = applyToMerchant,
                onCheckedChange = null,
            )
            Text(
                text = stringResource(R.string.passbook_merchant_rule_apply_all, merchantDisplayName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun SingleSelectChipGroupScope.CategoryOptionChip(
    label: String,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    iconKey: String? = null,
    colorToken: String? = null,
) {
    RadioChip(
        selected = isSelected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
            )
        },
        leadingIcon =
            if (iconKey != null && colorToken != null) {
                {
                    PassbookCategoryIconBadge(
                        iconKey = iconKey,
                        colorToken = colorToken,
                        badgeSize = 18.dp,
                        iconSize = 12.dp,
                    )
                }
            } else {
                null
            },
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

private const val LOCAL_CSV_EXPORT_FEEDBACK_PICKER_UNAVAILABLE = "picker_unavailable"
private const val LOCAL_CSV_EXPORT_FEEDBACK_FAILED = "failed"
private const val LOCAL_CSV_EXPORT_FEEDBACK_PDF_FAILED = "pdf_failed"

private val PASSBOOK_IMPORT_MIME_TYPES =
    arrayOf(
        "text/csv",
        "text/comma-separated-values",
        "text/plain",
        "application/x-ofx",
        "application/vnd.intu.qfx",
        "application/qif",
        "application/x-qif",
        "application/xml",
        "text/xml",
        "application/octet-stream",
        "*/*",
    )

private inline fun launchSafPickerWithGuard(
    isFinanceLocked: Boolean,
    onFailure: () -> Unit,
    launchBlock: () -> Unit,
) {
    if (!isFinanceLocked) {
        runCatching(launchBlock).onFailure { onFailure() }
    }
}

private fun resolveLocalCsvExportFeedback(key: String?): PassbookCsvExportFeedback? =
    when (key) {
        LOCAL_CSV_EXPORT_FEEDBACK_PICKER_UNAVAILABLE -> PassbookCsvExportFeedback.PickerUnavailable
        LOCAL_CSV_EXPORT_FEEDBACK_FAILED -> PassbookCsvExportFeedback.Failed
        LOCAL_CSV_EXPORT_FEEDBACK_PDF_FAILED -> PassbookCsvExportFeedback.PdfFailed
        else -> null
    }

@Composable
private fun PassbookCsvExportFeedbackBanner(
    feedback: PassbookCsvExportFeedback?,
    message: String,
    isFinanceLocked: Boolean,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    val isErrorFeedback =
        when (feedback) {
            PassbookCsvExportFeedback.OpenFileError,
            PassbookCsvExportFeedback.Failed,
            PassbookCsvExportFeedback.PdfOpenFileError,
            PassbookCsvExportFeedback.PdfFailed,
            PassbookCsvExportFeedback.PickerUnavailable,
            PassbookCsvExportFeedback.EmptySelection,
            -> true
            is PassbookCsvExportFeedback.Success,
            null,
            -> false
        }
    val feedbackSeverity =
        if (isErrorFeedback) {
            AccessibleStatusBannerSeverity.Error
        } else {
            AccessibleStatusBannerSeverity.Info
        }
    val dismissTint =
        if (isErrorFeedback) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
    AccessibleStatusBanner(
        message = message,
        severity = feedbackSeverity,
        leadingIcon = if (isErrorFeedback) Icons.Outlined.ErrorOutline else null,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("passbook_csv_export_feedback"),
        trailingContent = {
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("passbook_csv_export_feedback_dismiss"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.passbook_dismiss),
                    tint = dismissTint,
                    modifier = Modifier.size(18.dp),
                )
            }
        },
        actionsContent =
            if (isErrorFeedback && !isFinanceLocked) {
                {
                    TextButton(
                        onClick = onRetry,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("passbook_csv_export_feedback_retry"),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_retry),
                            style =
                                MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                ),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            } else {
                null
            },
    )
}

@Suppress("LongParameterList")
@Composable
private fun PassbookExportAndImportModals(
    state: PassbookUiState,
    hideBalances: Boolean,
    showExportCsvDialog: Boolean,
    fullSettledCount: Int,
    onDismissCsvImportSheet: (() -> Unit)?,
    onPickCsvFile: () -> Unit,
    onDownloadTemplate: () -> Unit,
    onUpdateCsvColumnMapping: ((CsvColumnMapping) -> Unit)?,
    onProceedToCsvImportPreview: (() -> Unit)?,
    onReturnToCsvColumnMapping: (() -> Unit)?,
    onToggleCsvDuplicateInclusion: ((Int, Boolean) -> Unit)?,
    onConfirmCsvImportCommit: (() -> Unit)?,
    onUndoCsvImportBatch: ((String) -> Unit)?,
    onExportErrorReport: () -> Unit,
    onDismissCsvImportFeedback: (() -> Unit)?,
    onDismissExportDialog: () -> Unit,
    onConfirmExport: (PassbookCsvExportScope, PassbookExportFormat) -> Unit,
) {
    if (state.csvImportState.isSheetVisible && !state.isFinanceLocked) {
        PassbookCsvImportSheet(
            uiState = state.csvImportState,
            hideBalances = hideBalances,
            onDismiss = { onDismissCsvImportSheet?.invoke() },
            onPickCsvFile = onPickCsvFile,
            onDownloadTemplate = onDownloadTemplate,
            onUpdateMapping = { mapping -> onUpdateCsvColumnMapping?.invoke(mapping) },
            onProceedToPreview = { onProceedToCsvImportPreview?.invoke() },
            onReturnToMapping = { onReturnToCsvColumnMapping?.invoke() },
            onToggleDuplicateInclusion = { lineNumber, include ->
                onToggleCsvDuplicateInclusion?.invoke(lineNumber, include)
            },
            onConfirmCommit = { onConfirmCsvImportCommit?.invoke() },
            onUndoBatch = { batchId -> onUndoCsvImportBatch?.invoke(batchId) },
            onExportErrorReport = onExportErrorReport,
            onDismissFeedback = { onDismissCsvImportFeedback?.invoke() },
        )
    }

    if (showExportCsvDialog && !state.isFinanceLocked) {
        PassbookCsvExportDialog(
            filteredCount = state.filteredSettledActivityCount,
            fullSettledCount = fullSettledCount,
            onDismiss = onDismissExportDialog,
            onConfirm = onConfirmExport,
        )
    }
}

@Composable
internal fun PassbookCsvExportDialog(
    filteredCount: Int,
    fullSettledCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (PassbookCsvExportScope, PassbookExportFormat) -> Unit,
) {
    val shouldDefaultToFullSettled = filteredCount == 0 && fullSettledCount > 0
    var selectedScope by remember(shouldDefaultToFullSettled) {
        mutableStateOf(
            if (shouldDefaultToFullSettled) {
                PassbookCsvExportScope.FULL_SETTLED
            } else {
                PassbookCsvExportScope.ACTIVE_FILTERED
            },
        )
    }
    var selectedFormat by remember { mutableStateOf(PassbookExportFormat.CSV) }
    val selectedCount =
        when (selectedScope) {
            PassbookCsvExportScope.ACTIVE_FILTERED -> filteredCount
            PassbookCsvExportScope.FULL_SETTLED -> fullSettledCount
        }
    val isPdf = selectedFormat == PassbookExportFormat.PDF
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.passbook_export_dialog_title),
        impactSummary = stringResource(R.string.passbook_export_warning),
        confirmLabel =
            stringResource(
                if (isPdf) R.string.passbook_export_pdf_confirm else R.string.passbook_export_csv_confirm,
            ),
        cancelLabel = stringResource(R.string.passbook_cancel),
        onConfirm = { onConfirm(selectedScope, selectedFormat) },
        onDismiss = onDismiss,
        confirmEnabled = selectedCount > 0,
        dialogTestTag = "passbook_export_csv_dialog",
        confirmTestTag = "passbook_export_csv_confirm_btn",
        extraContent = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.passbook_export_format_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val formatOptions =
                        listOf(
                            Triple(
                                PassbookExportFormat.CSV,
                                stringResource(PassbookExportFormat.CSV.labelResId),
                                stringResource(R.string.passbook_export_format_csv_cd),
                            ),
                            Triple(
                                PassbookExportFormat.PDF,
                                stringResource(PassbookExportFormat.PDF.labelResId),
                                stringResource(R.string.passbook_export_format_pdf_cd),
                            ),
                        )
                    formatOptions.forEach { (format, label, cd) ->
                        ExportDialogRadioOption(
                            label = label,
                            contentDescriptionText = cd,
                            selected = selectedFormat == format,
                            testTag = "passbook_export_format_${format.name.lowercase()}",
                            onClick = { selectedFormat = format },
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.passbook_export_scope_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val scopeOptions =
                        listOf(
                            Triple(
                                PassbookCsvExportScope.ACTIVE_FILTERED,
                                stringResource(R.string.passbook_export_csv_scope_filtered, filteredCount),
                                stringResource(R.string.passbook_export_scope_filtered_cd, filteredCount),
                            ),
                            Triple(
                                PassbookCsvExportScope.FULL_SETTLED,
                                stringResource(R.string.passbook_export_csv_scope_full, fullSettledCount),
                                stringResource(R.string.passbook_export_scope_full_cd, fullSettledCount),
                            ),
                        )
                    scopeOptions.forEach { (scope, label, cd) ->
                        ExportDialogRadioOption(
                            label = label,
                            contentDescriptionText = cd,
                            selected = selectedScope == scope,
                            testTag = "passbook_export_scope_${scope.name.lowercase()}",
                            onClick = { selectedScope = scope },
                        )
                    }
                }
                if (selectedCount == 0) {
                    Text(
                        text = stringResource(R.string.passbook_export_empty_scope_helper),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("passbook_export_empty_scope_helper"),
                    )
                }
            }
        },
    )
}

@Composable
private fun ExportDialogRadioOption(
    label: String,
    contentDescriptionText: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).semantics(mergeDescendants = true) {
                    contentDescription = contentDescriptionText
                }.testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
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
            border =
                if (isLockActive) {
                    PrivateSmsInteractiveSurfaceDefaults.prominentBorder()
                } else {
                    PrivateSmsInteractiveSurfaceDefaults.border()
                },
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
internal fun CashflowSummaryRow(
    totalIncomePaise: Long,
    totalSpendPaise: Long,
    netCashflowPaise: Long,
    hideBalances: Boolean,
) {
    val incomeDisplay = passbookMaskedAmountDisplay(totalIncomePaise, hideBalances)
    val spendDisplay = passbookMaskedAmountDisplay(totalSpendPaise, hideBalances)
    val netText = formatSignedCashflowDisplay(netCashflowPaise, hideBalances)
    val netCd = formatSignedCashflowContentDescription(netCashflowPaise, hideBalances)
    val heroCd =
        stringResource(
            R.string.passbook_cashflow_hero_cd,
            incomeDisplay.spokenText,
            spendDisplay.spokenText,
            netCd,
        )
    val netColor =
        when {
            hideBalances -> MaterialTheme.colorScheme.onSurface
            netCashflowPaise > 0L -> MaterialTheme.colorScheme.primary
            netCashflowPaise < 0L -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("passbook_cashflow_summary_row")
                .passbookMaskedContainerSemantics(contentDescription = heroCd),
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CashflowMetricColumn(
                label = stringResource(R.string.passbook_cashflow_income_label),
                value = incomeDisplay.visualText,
                valueColor = if (hideBalances) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                valueTestTag = "passbook_cashflow_income_value",
            )
            CashflowMetricColumn(
                label = stringResource(R.string.passbook_cashflow_spend_label),
                value = spendDisplay.visualText,
                valueColor = MaterialTheme.colorScheme.onSurface,
                valueTestTag = "passbook_cashflow_spend_value",
            )
            CashflowMetricColumn(
                label = stringResource(R.string.passbook_cashflow_net_label),
                value = netText,
                valueColor = netColor,
                valueTestTag = "passbook_cashflow_net_value",
            )
        }
    }
}

@Composable
private fun CashflowMetricColumn(
    label: String,
    value: String,
    valueColor: Color,
    valueTestTag: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = valueColor,
            modifier = Modifier.testTag(valueTestTag),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun DebitSpendAdjustmentControls(
    transactionAmountPaise: Long,
    currencyCode: String,
    isEffectivelyMasked: Boolean,
    excludedFromSpend: Boolean,
    personalShareState: PassbookPrivacyAmountState,
    personalShareError: String?,
    personalShareSpokenError: String?,
    onExcludedFromSpendChange: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            PrivateSmsToggleRow(
                title = stringResource(R.string.passbook_detail_exclude_from_spend_label),
                subtitle = stringResource(R.string.passbook_detail_exclude_from_spend_desc),
                checked = excludedFromSpend,
                onCheckedChange = onExcludedFromSpendChange,
                modifier =
                    Modifier
                        .testTag("detail_exclude_from_spend_row")
                        .padding(horizontal = 12.dp),
            )
        }

        val currencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(currencyCode).trim()
        val placeholderAmountDisplay =
            passbookMaskedAmountDisplay(
                paise = transactionAmountPaise,
                hideBalances = isEffectivelyMasked,
                currencyCode = currencyCode,
            )
        PassbookPrivacyAmountField(
            state = personalShareState,
            label = stringResource(R.string.passbook_detail_personal_share_label, currencyLabel),
            placeholder =
                stringResource(
                    R.string.passbook_detail_personal_share_placeholder,
                    placeholderAmountDisplay.visualText,
                ),
            placeholderSpokenText =
                stringResource(
                    R.string.passbook_detail_personal_share_placeholder,
                    placeholderAmountDisplay.spokenText,
                ),
            privacyHint = stringResource(R.string.passbook_detail_personal_share_privacy_preserved_hint),
            revealContentDescription = stringResource(R.string.passbook_detail_personal_share_privacy_reveal_cd),
            hideContentDescription = stringResource(R.string.passbook_detail_personal_share_privacy_hide_cd),
            enabled = !excludedFromSpend,
            errorMessage = personalShareError,
            errorSpokenMessage = personalShareSpokenError,
            inputTestTag = "detail_personal_share_input",
            errorTestTag = "detail_personal_share_error",
            revealButtonTestTag = "detail_personal_share_reveal_button",
            hintTestTag = "detail_personal_share_privacy_hint",
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ActivityTransactionAnnotationSection(
    transactionId: String,
    annotation: TransactionAnnotation?,
    availableWidth: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
) {
    if (annotation == null || annotation.isEmpty) return
    val fontScale = LocalDensity.current.fontScale
    if (annotation.note.isNotBlank()) {
        Text(
            text = annotation.note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = adaptiveMaxLines(fontScale = fontScale, availableWidth = availableWidth, standardMaxLines = 2),
            overflow = adaptiveTextOverflow(fontScale = fontScale, availableWidth = availableWidth),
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

private sealed interface PassbookIouSheetState {
    data class Counterparty(
        val counterpartyKey: String,
        val currencyCode: String,
    ) : PassbookIouSheetState

    data class Settlement(
        val iouId: String,
        val returnCounterpartyKey: String? = null,
        val returnCurrencyCode: String? = null,
    ) : PassbookIouSheetState
}

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun PassbookMerchantRulesSheetHost(
    state: PassbookUiState,
    initialDraftPattern: String,
    onSaveMerchantRule: (
        (
            pattern: String,
            matchMode: PassbookMerchantRuleMatchMode,
            categoryKey: PassbookCategoryKey,
            replacingPattern: String?,
            replacingMatchMode: PassbookMerchantRuleMatchMode?,
        ) -> PassbookMerchantRuleSaveResult
    )?,
    onSaveMultiActionMerchantRule: (
        (
            pattern: String,
            matchMode: PassbookMerchantRuleMatchMode,
            actions: PassbookMerchantRuleActions,
            replacingPattern: String?,
            replacingMatchMode: PassbookMerchantRuleMatchMode?,
        ) -> PassbookMerchantRuleSaveResult
    )?,
    onDeleteMerchantRule: ((String, PassbookMerchantRuleMatchMode) -> Boolean)?,
    onApplyMerchantRuleRetroactively: ((String, PassbookMerchantRuleMatchMode, PassbookCategoryKey) -> Int)?,
    onApplyMultiActionMerchantRuleRetroactively: (
        (String, PassbookMerchantRuleMatchMode, PassbookMerchantRuleActions) -> Int
    )?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val summary = state.summary
    val customSmsRulesCallbacks = LocalPassbookCustomSmsRulesCallbacks.current
    var showCustomSmsRulesSheet by remember { mutableStateOf(false) }
    val activeCustomCallbacks =
        resolveActiveCustomSmsRulesCallbacks(
            showSheet = showCustomSmsRulesSheet,
            isFinanceLocked = state.isFinanceLocked,
            callbacks = customSmsRulesCallbacks,
        )
    if (activeCustomCallbacks != null) {
        PassbookCustomSmsRulesSheetHost(
            state = state,
            callbacks = activeCustomCallbacks,
            onDismiss = { showCustomSmsRulesSheet = false },
        )
        return
    }
    val effectiveOnSaveMerchantRule: (
        String,
        PassbookMerchantRuleMatchMode,
        PassbookCategoryKey,
        String?,
        PassbookMerchantRuleMatchMode?,
    ) -> PassbookMerchantRuleSaveResult =
        onSaveMerchantRule ?: { pattern, matchMode, categoryKey, replacingPattern, replacingMatchMode ->
            PassbookCustomCategoryStoreRegistry
                .getOrCreate(context)
                .saveMerchantRule(
                    pattern = pattern,
                    matchMode = matchMode,
                    categoryKey = categoryKey,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                )
        }
    val effectiveOnSaveMultiActionMerchantRule: (
        String,
        PassbookMerchantRuleMatchMode,
        PassbookMerchantRuleActions,
        String?,
        PassbookMerchantRuleMatchMode?,
    ) -> PassbookMerchantRuleSaveResult =
        onSaveMultiActionMerchantRule ?: { pattern, matchMode, actions, replacingPattern, replacingMatchMode ->
            PassbookCustomCategoryStoreRegistry
                .getOrCreate(context)
                .saveMerchantRule(
                    pattern = pattern,
                    matchMode = matchMode,
                    actions = actions,
                    replacingPattern = replacingPattern,
                    replacingMatchMode = replacingMatchMode,
                )
        }
    val effectiveOnDeleteMerchantRule: (String, PassbookMerchantRuleMatchMode) -> Boolean =
        onDeleteMerchantRule ?: { pattern, matchMode ->
            PassbookCustomCategoryStoreRegistry
                .getOrCreate(context)
                .deleteMerchantRule(pattern, matchMode)
        }
    PassbookMerchantRulesSheet(
        exactRules = state.merchantCategoryRules,
        exactRuleLabels = state.merchantRuleLabels,
        exactRuleActions = state.exactMerchantRuleActions,
        transactionAnnotations = state.transactionAnnotations,
        patternRules = state.merchantPatternRules,
        customCategories = state.customCategories,
        allTransactions = summary.allTransactions,
        categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
        initialDraftPattern = initialDraftPattern,
        onSaveRule = effectiveOnSaveMerchantRule,
        onSaveMultiActionRule = effectiveOnSaveMultiActionMerchantRule,
        onDeleteRule = effectiveOnDeleteMerchantRule,
        onApplyRuleRetroactively = { pattern, matchMode, categoryKey ->
            if (onApplyMerchantRuleRetroactively != null) {
                onApplyMerchantRuleRetroactively(pattern, matchMode, categoryKey)
            } else {
                val preview =
                    PassbookExpenseCategorizer.computeMerchantRuleMatchPreview(
                        transactions = summary.allTransactions,
                        categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
                        request =
                            PassbookMerchantRulePreviewRequest(
                                pattern = pattern,
                                matchMode = matchMode,
                                targetCategoryKey = categoryKey,
                                existingExactRules = state.merchantCategoryRules,
                                existingPatternRules = state.merchantPatternRules,
                            ),
                    )
                if (preview.conflictingTransactionIds.isNotEmpty()) {
                    PassbookCategoryOverrideStoreRegistry
                        .getOrCreate(context)
                        .applyCategoryKeyOverrides(
                            preview.conflictingTransactionIds.associateWith { null },
                        )
                }
                preview.conflictingOverrideCount
            }
        },
        onApplyMultiActionRuleRetroactively = { pattern, matchMode, actions ->
            if (onApplyMultiActionMerchantRuleRetroactively != null) {
                onApplyMultiActionMerchantRuleRetroactively(pattern, matchMode, actions)
            } else {
                val preview =
                    PassbookMerchantRuleEngine.computeMatchPreview(
                        preparedTransactions =
                            state.derivedCache.preparedMerchantRuleTransactions(summary.allTransactions),
                        categoryKeyOverrides = state.effectiveCategoryKeyOverrides,
                        compiledRuleIndex =
                            state.derivedCache.compiledMerchantRuleIndex(
                                merchantCategoryRules = state.merchantCategoryRules,
                                merchantPatternRules = state.merchantPatternRules,
                                exactMerchantRuleActions = state.exactMerchantRuleActions,
                            ),
                        pattern = pattern,
                        matchMode = matchMode,
                        targetCategoryKey = actions.categoryKey ?: PassbookCategoryKey.KEEP_CURRENT,
                        annotations = state.transactionAnnotations,
                        targetActions = actions,
                    )
                if (preview.conflictingTransactionIds.isNotEmpty()) {
                    PassbookCategoryOverrideStoreRegistry
                        .getOrCreate(context)
                        .applyCategoryKeyOverrides(
                            preview.conflictingTransactionIds.associateWith { null },
                        )
                }
                if (preview.conflictingExclusionTransactionIds.isNotEmpty()) {
                    PassbookLocalMetadataStoreRegistry
                        .getOrCreate(context)
                        .setExcludeFromSpendOverrides(preview.conflictingExclusionTransactionIds, null)
                }
                preview.allConflictingTransactionIds.size
            }
        },
        onOpenCustomSmsParserRules = customSmsRulesCallbacks?.let { { showCustomSmsRulesSheet = true } },
        onDismiss = onDismiss,
    )
}

@Suppress("LongParameterList")
@Composable
private fun PassbookGoalAndDebtModalsHost(
    state: PassbookUiState,
    smsAccounts: List<FinancialAccountRef>,
    accountNicknames: Map<String, String>,
    hideBalances: Boolean,
    showSavingsGoalEditor: Boolean,
    editingSavingsGoal: PassbookSavingsGoal?,
    contributingGoalId: String?,
    showDebtPayoffPlannerSheet: Boolean,
    debtPlannerDraftState: PassbookDebtPlannerDraftState,
    onDebtPlannerDraftStateChange: (PassbookDebtPlannerDraftState) -> Unit,
    onDismissSavingsGoalEditor: () -> Unit,
    onDismissContributionSheet: () -> Unit,
    onDismissDebtPayoffPlannerSheet: () -> Unit,
    onCreateSavingsGoal: ((String, Long, Long?, String?, String) -> Unit)?,
    onUpdateSavingsGoal: ((String, String, Long, Long?, String?, String) -> Unit)?,
    onDeleteSavingsGoal: (String) -> Unit,
    onLogSavingsGoalContribution: (String, Long, String?) -> Unit,
    onDeleteSavingsGoalContribution: (String) -> Unit,
    onAddLiabilityClick: () -> Unit,
    onEditLiabilityClick: (PassbookManualAccount) -> Unit,
) {
    val context = LocalContext.current
    if (showSavingsGoalEditor) {
        val targetGoal = editingSavingsGoal
        val existingGoalLinks =
            remember(targetGoal?.goalId, state.savingsGoalLinks) {
                targetGoal
                    ?.let { goal ->
                        state.savingsGoalLinks.filter { it.goalId == goal.goalId }
                    }.orEmpty()
            }
        val availableGoalTags =
            remember(state.transactionAnnotations) {
                state.transactionAnnotations.values
                    .flatMap { it.tags }
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .sorted()
            }
        PassbookSavingsGoalEditorDialog(
            existingGoal = targetGoal,
            hideBalances = hideBalances,
            referenceTimeMillis = state.referenceTimeMillis,
            onDismiss = onDismissSavingsGoalEditor,
            onSave = { name, targetPaise, targetDateMillis, note ->
                saveSavingsGoalWithOptionalLinks(
                    context = context,
                    targetGoal = targetGoal,
                    name = name,
                    targetPaise = targetPaise,
                    targetDateMillis = targetDateMillis,
                    note = note,
                    links = emptyList(),
                    hadExistingLinks = false,
                    onCreateSavingsGoal = onCreateSavingsGoal,
                    onUpdateSavingsGoal = onUpdateSavingsGoal,
                )
            },
            existingLinks = existingGoalLinks,
            smsAccounts = smsAccounts,
            manualAccounts = state.manualAccounts,
            availableTags = availableGoalTags,
            accountNicknames = accountNicknames,
            onSaveWithLinks = { name, targetPaise, targetDateMillis, note, links ->
                saveSavingsGoalWithOptionalLinks(
                    context = context,
                    targetGoal = targetGoal,
                    name = name,
                    targetPaise = targetPaise,
                    targetDateMillis = targetDateMillis,
                    note = note,
                    links = links,
                    hadExistingLinks = existingGoalLinks.isNotEmpty(),
                    onCreateSavingsGoal = onCreateSavingsGoal,
                    onUpdateSavingsGoal = onUpdateSavingsGoal,
                )
            },
            onDelete = targetGoal?.let { { goalId -> onDeleteSavingsGoal(goalId) } },
        )
    }

    val activeContributingProgress =
        contributingGoalId?.let { goalId ->
            state.savingsGoalProgresses.firstOrNull { it.goal.goalId == goalId }
        }
    if (activeContributingProgress != null) {
        PassbookSavingsGoalContributionSheet(
            progress = activeContributingProgress,
            hideBalances = hideBalances,
            onDismiss = onDismissContributionSheet,
            onLogContribution = onLogSavingsGoalContribution,
            onDeleteContribution = onDeleteSavingsGoalContribution,
        )
    }

    if (showDebtPayoffPlannerSheet) {
        PassbookDebtPayoffPlannerSheet(
            manualAccounts = state.manualAccounts,
            cardBillDues = state.cardBillDueByAccountId,
            hideBalances = hideBalances,
            referenceTimeMillis = state.referenceTimeMillis,
            onDismiss = onDismissDebtPayoffPlannerSheet,
            onAddLiabilityClick = onAddLiabilityClick,
            onEditLiabilityClick = onEditLiabilityClick,
            draftState = debtPlannerDraftState,
            onDraftStateChange = onDebtPlannerDraftStateChange,
        )
    }
}

@Suppress("LongParameterList")
private fun saveSavingsGoalWithOptionalLinks(
    context: android.content.Context,
    targetGoal: PassbookSavingsGoal?,
    name: String,
    targetPaise: Long,
    targetDateMillis: Long?,
    note: String?,
    links: List<PassbookSavingsGoalLinkInput>,
    hadExistingLinks: Boolean,
    onCreateSavingsGoal: ((String, Long, Long?, String?, String) -> Unit)?,
    onUpdateSavingsGoal: ((String, String, Long, Long?, String?, String) -> Unit)?,
) {
    if (targetGoal == null) {
        if (links.isEmpty() && onCreateSavingsGoal != null) {
            onCreateSavingsGoal(name, targetPaise, targetDateMillis, note, "INR")
        } else {
            PassbookSavingsGoalStoreRegistry.getOrCreate(context).createGoal(
                name = name,
                targetAmountPaise = targetPaise,
                currencyCode = "INR",
                targetDateEpochMillis = targetDateMillis,
                note = note,
                links = links,
            )
        }
    } else if (links.isEmpty() && !hadExistingLinks && onUpdateSavingsGoal != null) {
        onUpdateSavingsGoal(targetGoal.goalId, name, targetPaise, targetDateMillis, note, targetGoal.currencyCode)
    } else {
        PassbookSavingsGoalStoreRegistry.getOrCreate(context).updateGoal(
            goalId = targetGoal.goalId,
            name = name,
            targetAmountPaise = targetPaise,
            currencyCode = targetGoal.currencyCode,
            targetDateEpochMillis = targetDateMillis,
            note = note,
            links = links,
        )
    }
}

@Suppress("LongParameterList")
private fun saveManualAccountWithOptionalTerms(
    context: android.content.Context,
    onCreateManualAccount: ((String, PassbookManualAccountSide, PassbookManualAccountCategory, Long, String?) -> Unit)?,
    name: String,
    side: PassbookManualAccountSide,
    category: PassbookManualAccountCategory,
    balancePaise: Long,
    note: String?,
    aprBps: Int?,
    minPaymentPaise: Long?,
) {
    if (aprBps == null && minPaymentPaise == null && onCreateManualAccount != null) {
        onCreateManualAccount(name, side, category, balancePaise, note)
    } else {
        PassbookNetWorthStoreRegistry.getOrCreate(context).createManualAccount(
            name = name,
            side = side,
            category = category,
            currentBalancePaise = balancePaise,
            note = note,
            aprBps = aprBps,
            minimumMonthlyPaymentPaise = minPaymentPaise,
        )
    }
}

@Suppress("LongParameterList")
private fun updateManualAccountWithOptionalTerms(
    context: android.content.Context,
    existingAccounts: List<PassbookManualAccount>,
    onUpdateManualAccount: (
        (String, String, PassbookManualAccountSide, PassbookManualAccountCategory, Long, String?) -> Unit
    )?,
    accountId: String,
    name: String,
    side: PassbookManualAccountSide,
    category: PassbookManualAccountCategory,
    balancePaise: Long,
    note: String?,
    aprBps: Int?,
    minPaymentPaise: Long?,
) {
    val existingAccount = existingAccounts.firstOrNull { it.accountId == accountId }
    val hadExistingTerms = existingAccount?.aprBps != null || existingAccount?.minimumMonthlyPaymentPaise != null
    val hasNoTermsChange = aprBps == null && minPaymentPaise == null && !hadExistingTerms
    if (hasNoTermsChange && onUpdateManualAccount != null) {
        onUpdateManualAccount(accountId, name, side, category, balancePaise, note)
    } else {
        PassbookNetWorthStoreRegistry.getOrCreate(context).updateManualAccount(
            accountId = accountId,
            name = name,
            side = side,
            category = category,
            currentBalancePaise = balancePaise,
            note = note,
            aprBps = aprBps,
            minimumMonthlyPaymentPaise = minPaymentPaise,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun PassbookManageAccountsAndFxModalsHost(
    state: PassbookUiState,
    visibleAccounts: List<FinancialAccountRef>,
    hideBalances: Boolean,
    showManageAccountsSheet: Boolean,
    openInCashEditMode: Boolean,
    openInManualAddMode: Boolean,
    initialManualAccountSide: PassbookManualAccountSide,
    editManualAccountId: String?,
    accountsFxModalState: PassbookAccountsFxModalState,
    snackbarHostState: SnackbarHostState? = null,
    onDismissManageAccounts: () -> Unit,
    onCloseManageAccountsForSubModal: () -> Unit,
    onSetAccountHidden: (String, Boolean) -> Unit,
    onRestoreAllHiddenAccounts: () -> Unit,
    onSetAccountNickname: (String, String) -> Unit,
    onSetCreditCardConfig: (String, Long?, Int?) -> Unit,
    onSetCashWalletOpeningBalance: (Long, Long) -> Unit,
    onClearCashWalletOpeningBalance: () -> Unit,
    onCreateManualAccount: ((String, PassbookManualAccountSide, PassbookManualAccountCategory, Long, String?) -> Unit)?,
    onUpdateManualAccount: (
        (String, String, PassbookManualAccountSide, PassbookManualAccountCategory, Long, String?) -> Unit
    )?,
    onSetManualAccountHidden: (String, Boolean) -> Unit,
    onDeleteManualAccount: (String) -> Unit,
    onDeleteManualCashExpense: (String) -> Unit,
    onSaveOfflineFxRate: (String, Long) -> Unit,
    onRemoveOfflineFxRate: (String) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    val coroutineScope = rememberCoroutineScope()
    val reconciliationCallbacks = LocalPassbookReconciliationCallbacks.current
    if (showManageAccountsSheet) {
        PassbookManageAccountsSheet(
            visibleAccounts = visibleAccounts,
            hiddenAccounts = state.hiddenAccounts,
            accountNicknames = state.accountNicknames,
            hideBalances = hideBalances,
            onSetAccountHidden = onSetAccountHidden,
            onRestoreAllHiddenAccounts = onRestoreAllHiddenAccounts,
            onSetAccountNickname = onSetAccountNickname,
            onSetCreditCardConfig = onSetCreditCardConfig,
            onDismiss = onDismissManageAccounts,
            cashWalletOpeningBalance = state.cashWalletOpeningBalance,
            referenceTimeMillis = state.referenceTimeMillis,
            onSetCashWalletOpeningBalance = onSetCashWalletOpeningBalance,
            onClearCashWalletOpeningBalance = onClearCashWalletOpeningBalance,
            initialEditCashOpeningBalance = openInCashEditMode,
            manualAccounts = state.manualAccounts,
            onCreateManualAccount = { name, side, category, balancePaise, note ->
                saveManualAccountWithOptionalTerms(
                    context = context,
                    onCreateManualAccount = onCreateManualAccount,
                    name = name,
                    side = side,
                    category = category,
                    balancePaise = balancePaise,
                    note = note,
                    aprBps = null,
                    minPaymentPaise = null,
                )
            },
            onUpdateManualAccount = { accountId, name, side, category, balancePaise, note ->
                updateManualAccountWithOptionalTerms(
                    context = context,
                    existingAccounts = state.manualAccounts,
                    onUpdateManualAccount = onUpdateManualAccount,
                    accountId = accountId,
                    name = name,
                    side = side,
                    category = category,
                    balancePaise = balancePaise,
                    note = note,
                    aprBps = null,
                    minPaymentPaise = null,
                )
            },
            onSetManualAccountHidden = onSetManualAccountHidden,
            onDeleteManualAccount = onDeleteManualAccount,
            initialAddManualAccount = openInManualAddMode,
            initialManualAccountSide = initialManualAccountSide,
            initialEditManualAccountId = editManualAccountId,
            onCreateManualAccountWithTerms = { name, side, category, balancePaise, note, aprBps, minPaymentPaise ->
                saveManualAccountWithOptionalTerms(
                    context = context,
                    onCreateManualAccount = onCreateManualAccount,
                    name = name,
                    side = side,
                    category = category,
                    balancePaise = balancePaise,
                    note = note,
                    aprBps = aprBps,
                    minPaymentPaise = minPaymentPaise,
                )
            },
            onUpdateManualAccountWithTerms = { accountId, name, side, category, balancePaise, note, aprBps, minPaymentPaise ->
                updateManualAccountWithOptionalTerms(
                    context = context,
                    existingAccounts = state.manualAccounts,
                    onUpdateManualAccount = onUpdateManualAccount,
                    accountId = accountId,
                    name = name,
                    side = side,
                    category = category,
                    balancePaise = balancePaise,
                    note = note,
                    aprBps = aprBps,
                    minPaymentPaise = minPaymentPaise,
                )
            },
            offlineFxRateCount = state.offlineFxRates.size,
            onOpenOfflineFxRates = {
                onCloseManageAccountsForSubModal()
                accountsFxModalState.returnToReconcileAccountIdOnFxDismiss = null
                accountsFxModalState.reconciliationDraft = null
                accountsFxModalState.openOfflineFxRates(null)
            },
            reconciliationCheckpoints = state.reconciliationCheckpoints,
            onReconcileAccount = { account ->
                onCloseManageAccountsForSubModal()
                accountsFxModalState.selectReconcileAccount(account.accountId)
            },
        )
    }

    val activeReconcileAccountId = accountsFxModalState.reconcileAccountId
    if (activeReconcileAccountId != null) {
        val targetAccount =
            remember(activeReconcileAccountId, visibleAccounts, state.hiddenAccounts) {
                visibleAccounts.firstOrNull { it.accountId == activeReconcileAccountId }
                    ?: state.hiddenAccounts.firstOrNull { it.accountId == activeReconcileAccountId }
            }
        if (targetAccount != null) {
            val checkpoint = state.reconciliationCheckpoints[targetAccount.accountId]
            val summary =
                remember(
                    targetAccount,
                    state.summary.allTransactions,
                    state.transactionAnnotations,
                    checkpoint,
                    state.cashWalletOpeningBalance,
                    state.offlineFxRates,
                ) {
                    PassbookReconciliationCalculator.computeSummary(
                        account = targetAccount,
                        allTransactions = state.summary.allTransactions,
                        annotations = state.transactionAnnotations,
                        checkpoint = checkpoint,
                        cashWalletOpeningBalance = state.cashWalletOpeningBalance,
                        offlineFxRates = state.offlineFxRates,
                    )
                }
            val onToggleTransactionCleared =
                remember(context, reconciliationCallbacks.onToggleTransactionCleared) {
                    { txnId: String ->
                        executeToggleTransactionClearedFallback(
                            context = context,
                            transactionId = txnId,
                            callback = reconciliationCallbacks.onToggleTransactionCleared,
                        )
                    }
                }
            PassbookAccountReconciliationSheet(
                summary = summary,
                accountDisplayName = resolveAccountDisplayName(targetAccount, state.accountNicknames),
                hideBalances = hideBalances,
                draft = accountsFxModalState.reconciliationDraft,
                onDraftChange = { accountsFxModalState.reconciliationDraft = it },
                onToggleTransactionCleared = onToggleTransactionCleared,
                onLockReconciled = { statementBalancePaise ->
                    if (summary.hasBlockedClearedForeignTransactions) return@PassbookAccountReconciliationSheet
                    executeCompleteAccountReconciliationFallback(
                        context = context,
                        state = state,
                        accountId = targetAccount.accountId,
                        statementBalancePaise = statementBalancePaise,
                        callback = reconciliationCallbacks.onCompleteAccountReconciliation,
                    )
                    accountsFxModalState.reconciliationDraft = null
                    accountsFxModalState.selectReconcileAccount(null)
                    snackbarHostState?.let { host ->
                        coroutineScope.launch {
                            host.showSnackbar(
                                message = resources.getString(R.string.passbook_reconcile_snackbar_locked),
                            )
                        }
                    }
                },
                onCreateAdjustment = { differencePaise ->
                    if (summary.hasBlockedClearedForeignTransactions) return@PassbookAccountReconciliationSheet
                    val createdAdjustmentId =
                        executeCreateReconciliationAdjustmentFallback(
                            context = context,
                            state = state,
                            accountId = targetAccount.accountId,
                            differencePaise = differencePaise,
                            callback = reconciliationCallbacks.onCreateReconciliationAdjustment,
                        )
                    if (createdAdjustmentId != null) {
                        snackbarHostState?.let { host ->
                            coroutineScope.launch {
                                val result =
                                    showAccessibleActionSnackbar(
                                        snackbarHostState = host,
                                        accessibilityManager = accessibilityManager,
                                        message =
                                            resources.getString(
                                                R.string.passbook_reconcile_snackbar_adjustment_created,
                                            ),
                                        actionLabel = resources.getString(R.string.passbook_bulk_undo_action),
                                    )
                                if (result == SnackbarResult.ActionPerformed) {
                                    onDeleteManualCashExpense(createdAdjustmentId)
                                }
                            }
                        }
                    }
                },
                onDismiss = {
                    accountsFxModalState.reconciliationDraft = null
                    accountsFxModalState.selectReconcileAccount(null)
                },
                onOpenOfflineFxRates = { currencyCode ->
                    accountsFxModalState.returnToReconcileAccountIdOnFxDismiss = targetAccount.accountId
                    accountsFxModalState.selectReconcileAccount(null)
                    onCloseManageAccountsForSubModal()
                    accountsFxModalState.openOfflineFxRates(currencyCode)
                },
            )
        }
    }

    if (accountsFxModalState.showOfflineFxRatesSheet) {
        PassbookOfflineFxRatesSheet(
            offlineFxRates = state.offlineFxRates,
            detectedForeignCurrencies =
                state.availableCurrencyCodes.filterNot {
                    it == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
                },
            initialCurrencyCode = accountsFxModalState.offlineFxInitialCurrencyCode,
            onSaveRate = onSaveOfflineFxRate,
            onRemoveRate = onRemoveOfflineFxRate,
            onDismiss = {
                accountsFxModalState.dismissOfflineFxRates()
                val resumeAccountId = accountsFxModalState.returnToReconcileAccountIdOnFxDismiss
                if (resumeAccountId != null) {
                    accountsFxModalState.returnToReconcileAccountIdOnFxDismiss = null
                    accountsFxModalState.selectReconcileAccount(resumeAccountId)
                }
            },
        )
    }
}

@Composable
private fun PassbookScreenSnackbarHost(
    snackbarHostState: SnackbarHostState,
    unavailableTransactionId: String?,
    isFinanceLocked: Boolean,
    onClearSelection: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    LaunchedEffect(unavailableTransactionId, isFinanceLocked) {
        if (isFinanceLocked || unavailableTransactionId == null) return@LaunchedEffect
        val message = resources.getString(R.string.passbook_linked_transaction_unavailable_notice)
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(message = message)
        onClearSelection(null)
    }
    SnackbarHost(
        hostState = snackbarHostState,
        modifier =
            modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag(PassbookBulkSelectionTestTags.SNACKBAR_HOST),
    )
}
