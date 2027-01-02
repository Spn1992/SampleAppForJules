package com.mysmsapp.privatesms

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.designsystem.component.defaultSharedVaultPinSheetStrings
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.awaitAutoLockDeadline
import com.mysmsapp.privatesms.core.security.awaitThrottleCountdown
import com.mysmsapp.privatesms.feature.finance.LocalPassbookReceiptHostCallbacks
import com.mysmsapp.privatesms.feature.finance.LocalPassbookReceiptPickerGraceCallbacks
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptAttachmentViewModel
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptHostCallbacks
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptPickerGraceCallbacks
import com.mysmsapp.privatesms.feature.finance.PassbookScreen
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.feature.finance.runIfFinanceLockUnlocked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

internal enum class PassbookAuthMode {
    ENABLE_LOCK,
    UNLOCK,
    DISABLE_LOCK,
    RECOVER_PIN,
    ;

    fun applyPinUnlock(passbookViewModel: PassbookViewModel?) {
        when (this) {
            DISABLE_LOCK -> passbookViewModel?.setFinanceLockEnabled(enabled = false)
            ENABLE_LOCK ->
                passbookViewModel?.setFinanceLockEnabled(
                    enabled = true,
                    unlockCurrentSession = true,
                )
            UNLOCK,
            RECOVER_PIN,
            -> Unit
        }
    }
}

internal data class PassbookBiometricMessages(
    val recoverCancelled: String = "Device lock verification cancelled. Try again.",
    val disableCancelledPin: String =
        "Biometric verification cancelled. Enter your Finance PIN to disable Passbook lock.",
    val cancelledFallback: String = "Biometric verification cancelled. Try again or use your Finance PIN.",
    val recoverUnavailable: String = "Device lock unavailable on this device.",
    val unavailablePin: String = "Biometrics unavailable. Enter your Finance PIN.",
    val unavailable: String = "Biometrics unavailable on this device.",
    val enableFailed: String = "Biometrics failed. Set a Finance PIN instead.",
    val recoverFailed: String = "Device lock verification failed. Try again.",
    val disableFailedPin: String =
        "Biometric verification failed. Enter your Finance PIN to disable Passbook lock.",
    val failedFallback: String = "Biometric verification failed. Try again or use your Finance PIN.",
) {
    companion object {
        fun from(context: Context): PassbookBiometricMessages =
            PassbookBiometricMessages(
                recoverCancelled = context.getString(R.string.finance_auth_recover_cancelled),
                disableCancelledPin = context.getString(R.string.finance_auth_disable_cancelled_pin),
                cancelledFallback = context.getString(R.string.finance_auth_cancelled_fallback),
                recoverUnavailable = context.getString(R.string.finance_auth_recover_unavailable),
                unavailablePin = context.getString(R.string.finance_auth_unavailable_pin),
                unavailable = context.getString(R.string.finance_auth_unavailable),
                enableFailed = context.getString(R.string.finance_auth_enable_failed),
                recoverFailed = context.getString(R.string.finance_auth_recover_failed),
                disableFailedPin = context.getString(R.string.finance_auth_disable_failed_pin),
                failedFallback = context.getString(R.string.finance_auth_failed_fallback),
            )
    }
}

internal data class PassbookBiometricOutcome(
    val biometricSucceeded: Boolean = false,
    val openPinSheetMode: PassbookAuthMode? = null,
    val pinError: String? = null,
    val authFeedback: String? = null,
)

internal fun resolvePassbookBiometricOutcome(
    mode: PassbookAuthMode,
    result: VaultBiometricAuthResult,
    isPinConfigured: Boolean,
    messages: PassbookBiometricMessages = PassbookBiometricMessages(),
): PassbookBiometricOutcome =
    when (result) {
        VaultBiometricAuthResult.Succeeded -> PassbookBiometricOutcome(biometricSucceeded = true)
        VaultBiometricAuthResult.Cancelled -> resolveCancelledOutcome(mode, isPinConfigured, messages)
        VaultBiometricAuthResult.Unavailable -> resolveUnavailableOutcome(mode, isPinConfigured, messages)
        is VaultBiometricAuthResult.Failed -> resolveFailedOutcome(mode, isPinConfigured, messages)
    }

private fun resolveCancelledOutcome(
    mode: PassbookAuthMode,
    isPinConfigured: Boolean,
    messages: PassbookBiometricMessages,
): PassbookBiometricOutcome =
    when (mode) {
        PassbookAuthMode.ENABLE_LOCK ->
            PassbookBiometricOutcome(
                openPinSheetMode = PassbookAuthMode.ENABLE_LOCK,
            )
        PassbookAuthMode.RECOVER_PIN ->
            PassbookBiometricOutcome(
                pinError = messages.recoverCancelled,
            )
        PassbookAuthMode.DISABLE_LOCK ->
            if (isPinConfigured) {
                PassbookBiometricOutcome(
                    openPinSheetMode = mode,
                    pinError = messages.disableCancelledPin,
                )
            } else {
                PassbookBiometricOutcome(
                    authFeedback = messages.cancelledFallback,
                )
            }
        PassbookAuthMode.UNLOCK ->
            PassbookBiometricOutcome(
                authFeedback = messages.cancelledFallback,
            )
    }

private fun resolveUnavailableOutcome(
    mode: PassbookAuthMode,
    isPinConfigured: Boolean,
    messages: PassbookBiometricMessages,
): PassbookBiometricOutcome =
    when (mode) {
        PassbookAuthMode.ENABLE_LOCK ->
            PassbookBiometricOutcome(
                openPinSheetMode = PassbookAuthMode.ENABLE_LOCK,
            )
        PassbookAuthMode.RECOVER_PIN ->
            PassbookBiometricOutcome(
                pinError = messages.recoverUnavailable,
            )
        PassbookAuthMode.UNLOCK,
        PassbookAuthMode.DISABLE_LOCK,
        ->
            if (isPinConfigured) {
                PassbookBiometricOutcome(
                    openPinSheetMode = mode,
                    pinError = messages.unavailablePin,
                )
            } else {
                PassbookBiometricOutcome(
                    authFeedback = messages.unavailable,
                )
            }
    }

private fun resolveFailedOutcome(
    mode: PassbookAuthMode,
    isPinConfigured: Boolean,
    messages: PassbookBiometricMessages,
): PassbookBiometricOutcome =
    when (mode) {
        PassbookAuthMode.ENABLE_LOCK ->
            PassbookBiometricOutcome(
                openPinSheetMode = PassbookAuthMode.ENABLE_LOCK,
                pinError = messages.enableFailed,
            )
        PassbookAuthMode.RECOVER_PIN ->
            PassbookBiometricOutcome(
                pinError = messages.recoverFailed,
            )
        PassbookAuthMode.DISABLE_LOCK ->
            if (isPinConfigured) {
                PassbookBiometricOutcome(
                    openPinSheetMode = mode,
                    pinError = messages.disableFailedPin,
                )
            } else {
                PassbookBiometricOutcome(
                    authFeedback = messages.failedFallback,
                )
            }
        PassbookAuthMode.UNLOCK ->
            PassbookBiometricOutcome(
                authFeedback = messages.failedFallback,
            )
    }

internal fun passbookBiometricPromptRequest(
    context: Context,
    mode: PassbookAuthMode,
    isFinancePinConfigured: Boolean,
): VaultBiometricPromptRequest {
    val title =
        when (mode) {
            PassbookAuthMode.ENABLE_LOCK -> context.getString(R.string.finance_biometric_title_enable)
            PassbookAuthMode.UNLOCK -> context.getString(R.string.finance_biometric_title_unlock)
            PassbookAuthMode.DISABLE_LOCK -> context.getString(R.string.finance_biometric_title_disable)
            PassbookAuthMode.RECOVER_PIN -> context.getString(R.string.finance_biometric_title_recover)
        }
    val subtitle =
        when (mode) {
            PassbookAuthMode.ENABLE_LOCK -> context.getString(R.string.finance_biometric_subtitle_enable)
            PassbookAuthMode.UNLOCK -> context.getString(R.string.finance_biometric_subtitle_unlock)
            PassbookAuthMode.DISABLE_LOCK -> context.getString(R.string.finance_biometric_subtitle_disable)
            PassbookAuthMode.RECOVER_PIN -> context.getString(R.string.finance_biometric_subtitle_recover)
        }
    val negativeButtonText =
        when (mode) {
            PassbookAuthMode.ENABLE_LOCK -> context.getString(R.string.finance_biometric_negative_set_pin)
            PassbookAuthMode.RECOVER_PIN -> context.getString(R.string.action_cancel)
            PassbookAuthMode.UNLOCK,
            PassbookAuthMode.DISABLE_LOCK,
            ->
                if (isFinancePinConfigured) {
                    context.getString(R.string.finance_biometric_negative_use_pin)
                } else {
                    context.getString(R.string.action_cancel)
                }
        }
    return VaultBiometricPromptRequest(
        title = title,
        subtitle = subtitle,
        negativeButtonText = negativeButtonText,
        allowDeviceCredentialFallback = true,
    )
}

internal fun remainingThrottleSeconds(manager: FinanceAuthSessionManager): Long {
    val remainingMs = manager.remainingThrottleMillis()
    return if (remainingMs > 0L) ceil(remainingMs / 1000.0).toLong() else 0L
}

@Composable
internal fun FinancePassbookSection(
    activity: FragmentActivity,
    financeAuthSessionManager: FinanceAuthSessionManager,
    vaultBiometricAuthenticator: VaultBiometricAuthenticator,
    onOpenSourceSms: (String) -> Unit,
    onOpenOffersClick: () -> Unit = {},
    onOpenBillReminder: (String) -> Unit = {},
    focusedTransactionId: String? = null,
    onFocusedTransactionConsumed: () -> Unit = {},
    openManualCashEditorRequested: Boolean = false,
    onOpenManualCashEditorConsumed: () -> Unit = {},
    onDraftIouReminderSms: ((String) -> Unit)? = null,
    onShareIouSummary: ((String) -> ActivityLaunchResult)? = null,
    passbookViewModel: PassbookViewModel = hiltViewModel(),
    passbookReceiptViewModel: PassbookReceiptAttachmentViewModel? = null,
) {
    val passbookState by passbookViewModel.uiState.collectAsStateWithLifecycle()
    val receiptHostCallbacks =
        remember(passbookReceiptViewModel, passbookState.isFinanceLocked) {
            passbookReceiptViewModel?.let { receiptViewModel ->
                PassbookReceiptHostCallbacks(
                    isFinanceLocked = passbookState.isFinanceLocked,
                    observeTransactionUiState = receiptViewModel::observeTransactionUiState,
                    onAttachReceipt = receiptViewModel::attachReceipt,
                    onDeleteReceipt = receiptViewModel::deleteReceipt,
                    onLoadReceiptBytes = receiptViewModel::loadDecryptedReceiptBytes,
                    onDismissFeedback = receiptViewModel::dismissFeedback,
                )
            }
        }
    val isFinanceUnlocked by financeAuthSessionManager.isFinanceUnlocked.collectAsStateWithLifecycle()
    val isFinancePinConfigured by financeAuthSessionManager.isPinConfigured.collectAsStateWithLifecycle()
    val hasFinancePinStorageReadError by financeAuthSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val financeThrottledUntilMillis by financeAuthSessionManager.throttledUntilMillis.collectAsStateWithLifecycle()
    val financeUnacknowledgedFailedAttempts by
        financeAuthSessionManager.unacknowledgedFailedAttempts.collectAsStateWithLifecycle()
    val financeIntrusionAuditEntries by financeAuthSessionManager.intrusionAuditEntries.collectAsStateWithLifecycle()
    var passbookAuthMode by remember { mutableStateOf<PassbookAuthMode?>(null) }
    var passbookAuthFeedback by remember { mutableStateOf<String?>(null) }
    var passbookPinError by remember { mutableStateOf<String?>(null) }
    var isVerifyingPassbookPin by remember { mutableStateOf(false) }
    var passbookThrottleSeconds by remember { mutableLongStateOf(0L) }
    val authScope = rememberCoroutineScope()
    FinancePassbookLifecycleEffects(
        financeAuthSessionManager = financeAuthSessionManager,
        isFinanceUnlocked = isFinanceUnlocked,
        isFinanceLockEnabled = passbookState.isFinanceLockEnabled,
        financeThrottledUntilMillis = financeThrottledUntilMillis,
        passbookAuthMode = passbookAuthMode,
        onClearAuthOverlay = {
            passbookAuthMode = null
            passbookPinError = null
        },
        onThrottleSecondsChanged = { passbookThrottleSeconds = it },
    )

    LaunchedEffect(focusedTransactionId, passbookState.isFinanceLocked) {
        val targetId = focusedTransactionId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (passbookState.isFinanceLocked) return@LaunchedEffect
        passbookViewModel.selectTransaction(targetId)
        onFocusedTransactionConsumed()
    }

    fun launchPassbookBiometric(mode: PassbookAuthMode) {
        val biometricMessages = PassbookBiometricMessages.from(activity)
        vaultBiometricAuthenticator.authenticate(
            activity = activity,
            request = passbookBiometricPromptRequest(activity, mode, isFinancePinConfigured),
            onResult = { result ->
                val outcome =
                    resolvePassbookBiometricOutcome(
                        mode = mode,
                        result = result,
                        isPinConfigured = isFinancePinConfigured,
                        messages = biometricMessages,
                    )
                applyPassbookBiometricOutcome(
                    mode = mode,
                    outcome = outcome,
                    financeAuthSessionManager = financeAuthSessionManager,
                    passbookViewModel = passbookViewModel,
                    callbacks =
                        PassbookAuthUiCallbacks(
                            onAuthModeChanged = { passbookAuthMode = it },
                            onPinErrorChanged = { passbookPinError = it },
                            onFeedbackChanged = { passbookAuthFeedback = it },
                        ),
                )
            },
        )
    }

    val loadHistoricalBudgetSpend =
        remember(passbookViewModel, passbookState) {
            { passbookViewModel.historicalBudgetSpendByYearMonth(passbookState) }
        }
    val loadRolloverHistory =
        remember(passbookViewModel, passbookState) {
            { passbookViewModel.rolloverHistoryForEditorPreview(passbookState) }
        }

    val receiptPickerGraceCallbacks =
        remember(financeAuthSessionManager) {
            PassbookReceiptPickerGraceCallbacks(
                onBeforeLaunchPicker = {
                    financeAuthSessionManager.armExternalPickerGraceWindow()
                },
                onPickerReturned = {
                    financeAuthSessionManager.consumeExternalPickerGraceWindow()
                    !financeAuthSessionManager.isFinanceLockEnabled.value ||
                        financeAuthSessionManager.isFinanceUnlocked.value
                },
            )
        }

    val customSmsRulesCallbacks =
        remember(passbookViewModel) {
            com.mysmsapp.privatesms.feature.finance.PassbookCustomSmsRulesCallbacks(
                onRefreshDiagnostics = passbookViewModel::refreshCustomSmsDiagnostics,
                onDiagnoseSms = passbookViewModel::diagnoseSms,
                onSaveRule = passbookViewModel::saveCustomSmsParserRule,
                onToggleRule = passbookViewModel::toggleCustomSmsParserRule,
                onDeleteRule = passbookViewModel::deleteCustomSmsParserRule,
            )
        }

    DisposableEffect(passbookViewModel, activity) {
        val appContext = activity.applicationContext
        passbookViewModel.setRecurringRenewalReconciler { cancelAllNotifications ->
            PassbookRecurringRenewalWorker.reconcileNow(
                context = appContext,
                cancelExistingNotifications = cancelAllNotifications,
            )
        }
        onDispose {
            passbookViewModel.setRecurringRenewalReconciler(null)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalPassbookReceiptHostCallbacks provides receiptHostCallbacks,
            LocalPassbookReceiptPickerGraceCallbacks provides receiptPickerGraceCallbacks,
            com.mysmsapp.privatesms.feature.finance.LocalPassbookRecurringRenewalCallbacks provides
                com.mysmsapp.privatesms.feature.finance.PassbookRecurringRenewalCallbacks(
                    onSetRecurringCommitmentReminderSettings = passbookViewModel::setRecurringCommitmentReminderSettings,
                    onSetRecurringRenewalAlertsEnabled = passbookViewModel::setRecurringRenewalAlertsEnabled,
                    onSetRecurringRenewalDefaultLeadDays = passbookViewModel::setRecurringRenewalDefaultLeadDays,
                ),
            com.mysmsapp.privatesms.feature.finance.LocalPassbookCustomSmsRulesCallbacks provides customSmsRulesCallbacks,
            com.mysmsapp.privatesms.feature.finance.LocalPassbookQuickActionCallbacks provides
                com.mysmsapp.privatesms.feature.finance.PassbookQuickActionCallbacks(
                    onRestoreActivityFilters = passbookViewModel::restoreActivityFilters,
                ),
            com.mysmsapp.privatesms.feature.finance.LocalPassbookReconciliationCallbacks provides
                com.mysmsapp.privatesms.feature.finance.PassbookReconciliationCallbacks(
                    onSelectReconciliationFilter = passbookViewModel::setReconciliationFilter,
                    onToggleTransactionCleared = { txnId ->
                        passbookViewModel.toggleTransactionClearedStatus(txnId)
                    },
                    onBulkSetReconciliationStatus = passbookViewModel::bulkSetReconciliationStatus,
                    onCompleteAccountReconciliation = { accountId, statementBalancePaise ->
                        passbookViewModel.completeAccountReconciliation(accountId, statementBalancePaise)
                    },
                    onCreateReconciliationAdjustment = { accountId, differencePaise ->
                        passbookViewModel
                            .createReconciliationAdjustment(
                                accountId = accountId,
                                differencePaise = differencePaise,
                                merchantName =
                                    activity.getString(
                                        com.mysmsapp.privatesms.feature.finance.R.string
                                            .passbook_reconcile_adjustment_merchant,
                                    ),
                                note =
                                    activity.getString(
                                        com.mysmsapp.privatesms.feature.finance.R.string
                                            .passbook_reconcile_adjustment_note,
                                    ),
                            )?.id
                    },
                ),
            com.mysmsapp.privatesms.feature.finance.LocalPassbookSavedFilterPresetCallbacks provides
                com.mysmsapp.privatesms.feature.finance.PassbookSavedFilterPresetCallbacks(
                    onSaveCurrentFilters = passbookViewModel::saveCurrentFiltersAsPreset,
                    onRenamePreset = passbookViewModel::renameSavedFilterPreset,
                    onOverwritePreset = passbookViewModel::overwriteSavedFilterPresetWithCurrentFilters,
                    onRestorePreset = { preset -> passbookViewModel.restoreSavedFilterPreset(preset) },
                    onDeletePreset = passbookViewModel::deleteSavedFilterPreset,
                    onApplyPreset = passbookViewModel::applySavedFilterPreset,
                    onDismissFeedback = passbookViewModel::dismissSavedFilterPresetFeedback,
                ),
        ) {
            PassbookScreen(
                state = passbookState,
                onToggleHideBalances = passbookViewModel::toggleHideBalances,
                onHeaderLockClick = {
                    val mode =
                        when {
                            passbookState.isFinanceLocked -> PassbookAuthMode.UNLOCK
                            passbookState.isFinanceLockEnabled -> PassbookAuthMode.DISABLE_LOCK
                            else -> {
                                passbookAuthFeedback = null
                                passbookPinError = null
                                PassbookAuthMode.ENABLE_LOCK
                            }
                        }
                    launchPassbookBiometric(mode)
                },
                onUnlockWithBiometrics = { launchPassbookBiometric(PassbookAuthMode.UNLOCK) },
                onUnlockWithPin = {
                    passbookPinError = null
                    if (isFinancePinConfigured && !hasFinancePinStorageReadError) {
                        passbookAuthMode = PassbookAuthMode.UNLOCK
                    } else {
                        launchPassbookBiometric(PassbookAuthMode.RECOVER_PIN)
                    }
                },
                onSelectTransaction = passbookViewModel::selectTransaction,
                onLoadAccountHistoryTransactions = passbookViewModel::loadAccountBalanceHistoryTransactions,
                onApplyOverride = passbookViewModel::applyTransactionOverride,
                onApplyOverrideWithAmount = passbookViewModel::applyTransactionOverride,
                onOpenSourceSms = onOpenSourceSms,
                onToggleAccountFilter = passbookViewModel::toggleAccountFilter,
                onOpenOffersClick = onOpenOffersClick,
                onOpenBillReminder = onOpenBillReminder,
                openManualCashEditorRequested = openManualCashEditorRequested,
                onOpenManualCashEditorConsumed = onOpenManualCashEditorConsumed,
                authFeedbackMessage = passbookAuthFeedback,
                onPreviousMonthClick = passbookViewModel::previousMonth,
                onNextMonthClick = passbookViewModel::nextMonth,
                onSelectPeriodScope = passbookViewModel::setPeriodScope,
                onPreviousPeriodClick = passbookViewModel::previousPeriod,
                onNextPeriodClick = passbookViewModel::nextPeriod,
                onSetAmountRangeFilter = { minPaise, maxPaise ->
                    passbookViewModel.setAmountRangeFilter(minPaise, maxPaise)
                },
                onSearchQueryChange = passbookViewModel::setSearchQuery,
                onSelectDirectionFilter = passbookViewModel::setDirectionFilter,
                onSelectActivitySortOrder = passbookViewModel::setActivitySortOrder,
                onToggleCategoryFilter = passbookViewModel::toggleCategoryFilter,
                onToggleCategoryKeyFilter = passbookViewModel::toggleCategoryKeyFilter,
                onToggleCurrencyFilter = passbookViewModel::toggleCurrencyFilter,
                onToggleTagFilter = passbookViewModel::toggleTagFilter,
                onTogglePaymentRailFilter = passbookViewModel::togglePaymentRailFilter,
                onToggleMerchantFilter = passbookViewModel::toggleMerchantFilter,
                onToggleTrendMonthFilter = passbookViewModel::toggleTrendMonthFilter,
                onToggleRecurringBillFilter = passbookViewModel::toggleRecurringBillFilter,
                onClearAllFilters = passbookViewModel::clearActivityFilters,
                onRequestExportCsv = passbookViewModel::openExportCsvDialog,
                onDismissExportCsvDialog = passbookViewModel::dismissExportCsvDialog,
                onConfirmExportToStream = passbookViewModel::exportStatementToStream,
                onRetryLoad = passbookViewModel::retryLoad,
                onDismissCsvExportFeedback = passbookViewModel::dismissCsvExportFeedback,
                onSetCategoryOverride = passbookViewModel::setCategoryOverride,
                onSetCategoryKeyOverride = passbookViewModel::setCategoryKeyOverride,
                onSaveManualCashExpense = passbookViewModel::upsertManualCashExpense,
                onSaveManualCashWithCategoryKey = passbookViewModel::upsertManualCashExpenseWithCategoryKey,
                onDeleteManualCashExpense = passbookViewModel::deleteManualCashExpense,
                onRestoreAllHiddenAccounts = passbookViewModel::restoreAllHiddenAccounts,
                onLinkRefund = passbookViewModel::linkRefund,
                onUnlinkRefund = passbookViewModel::unlinkRefund,
                onSetFinancialMonthStartDay = passbookViewModel::setFinancialMonthStartDay,
                onSaveTransactionCategorySplitsAnnotation = passbookViewModel::setTransactionAnnotation,
                onSaveOfflineFxRate = passbookViewModel::setOfflineFxRate,
                onRemoveOfflineFxRate = passbookViewModel::removeOfflineFxRate,
                onSaveTransactionBilledInrOverride = passbookViewModel::setTransactionBilledInrOverride,
                onSetCreditCardConfig = passbookViewModel::setAccountCreditCardConfig,
                onSetCashWalletOpeningBalance = passbookViewModel::setCashWalletOpeningBalance,
                onClearCashWalletOpeningBalance = passbookViewModel::clearCashWalletOpeningBalance,
                onDismissBudgetAlert = passbookViewModel::dismissBudgetAlert,
                onSaveBudgetWithRollover = passbookViewModel::setBudgetForCategoryKey,
                onSaveBudgetForScope = passbookViewModel::setBudgetForScope,
                onClearBudgetForScope = passbookViewModel::clearBudgetForScope,
                loadHistoricalBudgetSpend = loadHistoricalBudgetSpend,
                loadRolloverHistory = loadRolloverHistory,
                onSetBudgetAlertNotificationsEnabled = passbookViewModel::setBudgetAlertNotificationsEnabled,
                selectedTab = passbookState.selectedTab,
                onSelectTab = passbookViewModel::selectTab,
                unacknowledgedIntrusionCount = if (isFinanceUnlocked) financeUnacknowledgedFailedAttempts else 0,
                intrusionAuditEntries = if (isFinanceUnlocked) financeIntrusionAuditEntries else emptyList(),
                onDismissIntrusionAlert = {
                    financeAuthSessionManager.runIfFinanceLockUnlocked { acknowledgeIntrusionAlerts() }
                },
                onClearIntrusionHistory = {
                    financeAuthSessionManager.runIfFinanceLockUnlocked { clearIntrusionAuditLog() }
                },
                onToggleActivitySelectionMode = passbookViewModel::toggleActivitySelectionMode,
                onToggleTransactionSelection = passbookViewModel::toggleTransactionSelection,
                onSelectAllVisibleActivity = passbookViewModel::selectAllVisibleActivityTransactions,
                onClearTransactionSelection = passbookViewModel::clearTransactionSelection,
                onBulkSetCategoryKeyOverride = passbookViewModel::bulkSetCategoryKeyOverride,
                onBulkAddTags = passbookViewModel::bulkAddTags,
                onBulkSetExcludedFromSpend = passbookViewModel::bulkSetExcludedFromSpend,
                onUndoBulkAction = passbookViewModel::undoBulkAction,
                onDismissBulkActionFeedback = passbookViewModel::dismissBulkActionFeedback,
                onMergeDuplicateTransactions = { firstId, secondId ->
                    passbookViewModel.mergeDuplicateTransactions(firstId, secondId)
                },
                onDismissDuplicatePair = { firstId, secondId ->
                    passbookViewModel.dismissDuplicatePair(firstId, secondId)
                },
                onUnmergeDuplicateLink = { droppedId ->
                    passbookViewModel.unmergeDuplicateLink(droppedId)
                },
                onDismissDuplicateMergeError = passbookViewModel::dismissDuplicateMergeError,
                onSelectActivityViewMode = passbookViewModel::setActivityViewMode,
                onToggleCalendarDate = passbookViewModel::toggleCalendarDateSelection,
                onClearCalendarDate = passbookViewModel::clearCalendarDateSelection,
                onNavigateCalendarMonth = passbookViewModel::navigateCalendarMonth,
                onCreateSavingsGoal = { name, targetPaise, targetDateMillis, note, currencyCode ->
                    passbookViewModel.createSavingsGoal(
                        name = name,
                        targetAmountPaise = targetPaise,
                        targetDateEpochMillis = targetDateMillis,
                        note = note,
                        currencyCode = currencyCode,
                    )
                },
                onUpdateSavingsGoal = { goalId, name, targetPaise, targetDateMillis, note, currencyCode ->
                    passbookViewModel.updateSavingsGoal(
                        goalId = goalId,
                        name = name,
                        targetAmountPaise = targetPaise,
                        targetDateEpochMillis = targetDateMillis,
                        note = note,
                        currencyCode = currencyCode,
                    )
                },
                onSetSavingsGoalArchived = { goalId, archived ->
                    passbookViewModel.setSavingsGoalArchived(goalId = goalId, archived = archived)
                },
                onDeleteSavingsGoal = { goalId ->
                    passbookViewModel.deleteSavingsGoal(goalId = goalId)
                },
                onLogSavingsGoalContribution = { goalId, amountPaise, note ->
                    passbookViewModel.logSavingsGoalContribution(
                        goalId = goalId,
                        amountPaise = amountPaise,
                        note = note,
                    )
                },
                onDeleteSavingsGoalContribution = { contributionId ->
                    passbookViewModel.deleteSavingsGoalContribution(contributionId = contributionId)
                },
                onCreateIouEntry = { counterpartyName, direction, principalPaise, sourceTxId, dueDateMillis, note, currencyCode ->
                    passbookViewModel.createIouEntry(
                        counterpartyName = counterpartyName,
                        direction = direction,
                        principalAmountPaise = principalPaise,
                        sourceTransactionId = sourceTxId,
                        dueDateEpochMillis = dueDateMillis,
                        note = note,
                        currencyCode = currencyCode,
                    )
                },
                onUpdateIouEntry = { iouId, counterpartyName, direction, principalPaise, dueDateMillis, note, currencyCode ->
                    passbookViewModel.updateIouEntry(
                        iouId = iouId,
                        counterpartyName = counterpartyName,
                        direction = direction,
                        principalAmountPaise = principalPaise,
                        dueDateEpochMillis = dueDateMillis,
                        note = note,
                        currencyCode = currencyCode,
                    )
                },
                onDeleteIouEntry = { iouId ->
                    passbookViewModel.deleteIouEntry(iouId = iouId)
                },
                onRecordIouSettlement = { iouId, amountPaise, repaymentTxId, note ->
                    passbookViewModel.recordIouSettlement(
                        iouId = iouId,
                        amountPaise = amountPaise,
                        repaymentTransactionId = repaymentTxId,
                        note = note,
                    )
                },
                onDeleteIouSettlement = { settlementId ->
                    passbookViewModel.deleteIouSettlement(settlementId = settlementId)
                },
                onSettleAllCounterpartyIous = { counterpartyKey, currencyCode, note ->
                    passbookViewModel.settleAllCounterpartyIous(
                        normalizedCounterpartyKey = counterpartyKey,
                        currencyCode = currencyCode,
                        note = note,
                    )
                },
                onDraftIouReminderSms = onDraftIouReminderSms,
                onShareIouSummary = onShareIouSummary,
                onSaveTransactionBillSplit = {
                    transactionId,
                    transactionAmountPaise,
                    splitMode,
                    currencyCode,
                    participants,
                    note,
                    allowDeleteSettledIouIds,
                    ->
                    passbookViewModel.saveTransactionBillSplit(
                        transactionId = transactionId,
                        transactionAmountPaise = transactionAmountPaise,
                        splitMode = splitMode,
                        currencyCode = currencyCode,
                        participants = participants,
                        note = note,
                        allowDeleteSettledIouIds = allowDeleteSettledIouIds,
                    )
                },
                onClearTransactionBillSplit = { transactionId, allowDeleteSettledIouIds ->
                    passbookViewModel.clearTransactionBillSplit(
                        transactionId = transactionId,
                        allowDeleteSettledIouIds = allowDeleteSettledIouIds,
                    )
                },
                onCreateManualAccount = { name, side, category, balancePaise, note ->
                    passbookViewModel.createManualAccount(
                        name = name,
                        side = side,
                        category = category,
                        currentBalancePaise = balancePaise,
                        note = note,
                    )
                },
                onUpdateManualAccount = { accountId, name, side, category, balancePaise, note ->
                    passbookViewModel.updateManualAccount(
                        accountId = accountId,
                        name = name,
                        side = side,
                        category = category,
                        currentBalancePaise = balancePaise,
                        note = note,
                    )
                },
                onSetManualAccountHidden = { accountId, hidden ->
                    passbookViewModel.setManualAccountHidden(accountId = accountId, hidden = hidden)
                },
                onDeleteManualAccount = { accountId ->
                    passbookViewModel.deleteManualAccount(accountId = accountId)
                },
                onOpenCsvImportSheet = passbookViewModel::openCsvImportSheet,
                onDismissCsvImportSheet = passbookViewModel::dismissCsvImportSheet,
                onLoadCsvForImport = passbookViewModel::loadCsvForImport,
                onUpdateCsvColumnMapping = passbookViewModel::updateCsvColumnMapping,
                onProceedToCsvImportPreview = passbookViewModel::proceedToCsvImportPreview,
                onReturnToCsvColumnMapping = passbookViewModel::returnToCsvColumnMapping,
                onToggleCsvDuplicateInclusion = { lineNumber, _ ->
                    passbookViewModel.toggleCsvDuplicateInclusion(lineNumber)
                },
                onConfirmCsvImportCommit = passbookViewModel::confirmCsvImportCommit,
                onUndoCsvImportBatch = passbookViewModel::undoCsvImportBatch,
                onExportCsvStarterTemplate = passbookViewModel::exportCsvStarterTemplate,
                onExportCsvErrorReport = passbookViewModel::exportCsvErrorReport,
                onDismissCsvImportFeedback = passbookViewModel::dismissCsvImportFeedback,
                onSaveManualRecurringTemplate = { template ->
                    passbookViewModel.saveManualRecurringTemplate(template)
                },
                onDeleteManualRecurringTemplate = passbookViewModel::deleteManualRecurringTemplate,
                onConfirmDueManualRecurringOccurrence = passbookViewModel::confirmDueManualRecurringOccurrence,
                onConfirmEditedDueManualRecurringOccurrence = passbookViewModel::confirmEditedDueManualRecurringOccurrence,
                onSkipDueManualRecurringOccurrence = passbookViewModel::skipDueManualRecurringOccurrence,
                onUndoSkipDueManualRecurringOccurrence = passbookViewModel::undoSkipDueManualRecurringOccurrence,
                onSetRecurringCommitmentLifecycleState = passbookViewModel::setRecurringCommitmentLifecycleState,
                onSetRecurringCommitmentRemainingInstallments =
                    passbookViewModel::setRecurringCommitmentRemainingInstallments,
                onSetRecurringCommitmentCadenceOverride = passbookViewModel::setCadenceOverride,
                onUpdateRecurringCommitmentOverride = { merchantKey, lifecycleState, remainingInstallments ->
                    passbookViewModel.updateRecurringCommitmentOverride(
                        merchantKey = merchantKey,
                        lifecycleState = lifecycleState,
                        remainingInstallments = remainingInstallments,
                    )
                },
                onClearRecurringCommitmentOverride = passbookViewModel::clearRecurringCommitmentOverride,
                onSetMerchantCategoryRule = passbookViewModel::setMerchantCategoryRule,
                onAddCustomCategory = passbookViewModel::addCustomCategory,
                onAddCustomCategoryWithVisuals = passbookViewModel::addCustomCategory,
                onDeleteCustomCategory = passbookViewModel::deleteCustomCategory,
                onAddCategoryGroup = passbookViewModel::addCategoryGroup,
                onRenameCategoryGroup = passbookViewModel::renameCategoryGroup,
                onDeleteCategoryGroup = passbookViewModel::deleteCategoryGroup,
                onSaveMerchantRule = passbookViewModel::saveMerchantRule,
                onSaveMultiActionMerchantRule = passbookViewModel::saveMerchantRule,
                onDeleteMerchantRule = passbookViewModel::deleteMerchantRule,
                onApplyMerchantRuleRetroactively = passbookViewModel::applyMerchantRuleRetroactively,
                onApplyMultiActionMerchantRuleRetroactively = passbookViewModel::applyMerchantRuleRetroactively,
            )
        }

        val activeMode = passbookAuthMode
        if (activeMode != null) {
            PassbookPinGateOverlay(
                activeMode = activeMode,
                isFinancePinConfigured = isFinancePinConfigured,
                passbookThrottleSeconds = passbookThrottleSeconds,
                passbookPinError = passbookPinError,
                isVerifyingPassbookPin = isVerifyingPassbookPin,
                authScope = authScope,
                financeAuthSessionManager = financeAuthSessionManager,
                passbookViewModel = passbookViewModel,
                onDismiss = {
                    passbookAuthMode = null
                    passbookPinError = null
                },
                onLaunchBiometric = ::launchPassbookBiometric,
                onVerifyingChanged = { isVerifyingPassbookPin = it },
                onAuthSucceeded = {
                    passbookAuthMode = null
                    passbookPinError = null
                    passbookAuthFeedback = null
                },
                onPinError = { passbookPinError = it },
                onThrottleUpdated = { passbookThrottleSeconds = it },
            )
        }
    }
}

@Composable
private fun FinancePassbookLifecycleEffects(
    financeAuthSessionManager: FinanceAuthSessionManager,
    isFinanceUnlocked: Boolean,
    isFinanceLockEnabled: Boolean,
    financeThrottledUntilMillis: Long,
    passbookAuthMode: PassbookAuthMode?,
    onClearAuthOverlay: () -> Unit,
    onThrottleSecondsChanged: (Long) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, financeAuthSessionManager) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> {
                        onClearAuthOverlay()
                        financeAuthSessionManager.lockSessionOnBackground()
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        financeAuthSessionManager.onForegroundResume()
                    }
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            financeAuthSessionManager.lockSession()
        }
    }

    LaunchedEffect(isFinanceUnlocked, isFinanceLockEnabled, financeAuthSessionManager) {
        if (!isFinanceUnlocked || !isFinanceLockEnabled) return@LaunchedEffect
        awaitAutoLockDeadline(
            nextDelayMillis = financeAuthSessionManager::nextAutoLockDelayMillis,
            checkAutoLockOnTimeout = financeAuthSessionManager::checkAutoLockOnTimeout,
        )
    }

    var wasFinanceUnlocked by remember { mutableStateOf(isFinanceUnlocked) }
    LaunchedEffect(isFinanceUnlocked, isFinanceLockEnabled) {
        val transitionedToLocked = isFinanceLockEnabled && wasFinanceUnlocked && !isFinanceUnlocked
        if (transitionedToLocked || (!isFinanceUnlocked && passbookAuthMode == PassbookAuthMode.RECOVER_PIN)) {
            onClearAuthOverlay()
        }
        wasFinanceUnlocked = isFinanceUnlocked
    }

    LaunchedEffect(financeThrottledUntilMillis, financeAuthSessionManager) {
        awaitThrottleCountdown(
            remainingThrottleMillis = financeAuthSessionManager::remainingThrottleMillis,
            onSecondsChanged = onThrottleSecondsChanged,
        )
    }
}

private class PassbookAuthUiCallbacks(
    val onAuthModeChanged: (PassbookAuthMode?) -> Unit,
    val onPinErrorChanged: (String?) -> Unit,
    val onFeedbackChanged: (String?) -> Unit,
)

private fun applyPassbookBiometricOutcome(
    mode: PassbookAuthMode,
    outcome: PassbookBiometricOutcome,
    financeAuthSessionManager: FinanceAuthSessionManager,
    passbookViewModel: PassbookViewModel,
    callbacks: PassbookAuthUiCallbacks,
) {
    if (outcome.biometricSucceeded) {
        financeAuthSessionManager.unlockWithBiometricSuccess()
        when (mode) {
            PassbookAuthMode.ENABLE_LOCK -> {
                passbookViewModel.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                callbacks.onAuthModeChanged(null)
            }
            PassbookAuthMode.DISABLE_LOCK -> {
                passbookViewModel.setFinanceLockEnabled(enabled = false)
                callbacks.onAuthModeChanged(null)
            }
            PassbookAuthMode.UNLOCK -> callbacks.onAuthModeChanged(null)
            PassbookAuthMode.RECOVER_PIN -> callbacks.onAuthModeChanged(PassbookAuthMode.RECOVER_PIN)
        }
        callbacks.onFeedbackChanged(null)
        callbacks.onPinErrorChanged(null)
    } else {
        if (outcome.openPinSheetMode != null) {
            callbacks.onAuthModeChanged(outcome.openPinSheetMode)
            callbacks.onPinErrorChanged(outcome.pinError)
        } else if (outcome.pinError != null) {
            callbacks.onPinErrorChanged(outcome.pinError)
        }
        if (outcome.authFeedback != null) {
            callbacks.onFeedbackChanged(outcome.authFeedback)
        }
    }
}

@Composable
internal fun PassbookPinGateOverlay(
    activeMode: PassbookAuthMode,
    isFinancePinConfigured: Boolean,
    passbookThrottleSeconds: Long,
    passbookPinError: String?,
    isVerifyingPassbookPin: Boolean,
    authScope: CoroutineScope,
    financeAuthSessionManager: FinanceAuthSessionManager,
    passbookViewModel: PassbookViewModel?,
    onDismiss: () -> Unit,
    onLaunchBiometric: (PassbookAuthMode) -> Unit,
    onVerifyingChanged: (Boolean) -> Unit,
    onAuthSucceeded: () -> Unit,
    onPinError: (String) -> Unit,
    onThrottleUpdated: (Long) -> Unit,
) {
    val pinSheetStrings =
        defaultSharedVaultPinSheetStrings().copy(
            titleEnter = stringResource(R.string.finance_pin_title_enter),
            titleCreate = stringResource(R.string.finance_pin_title_create),
            titleConfirm = stringResource(R.string.finance_pin_title_confirm),
            subtitleCreate = stringResource(R.string.finance_pin_subtitle_create),
            subtitleConfirm = stringResource(R.string.finance_pin_subtitle_confirm),
            submitSave = stringResource(R.string.finance_pin_submit_save),
            forgotPinCta = stringResource(R.string.finance_pin_forgot_cta),
        )
    val pinVerifyErrorMessage = stringResource(R.string.finance_pin_verify_error)
    val pinIncorrectMessage = stringResource(R.string.finance_pin_incorrect)
    val pinDeviceLockRequiredMessage = stringResource(R.string.finance_pin_verify_device_lock_required)
    val isCreateFinancePinMode =
        activeMode == PassbookAuthMode.RECOVER_PIN ||
            (activeMode == PassbookAuthMode.ENABLE_LOCK && !isFinancePinConfigured)
    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = {
            if (!isVerifyingPassbookPin) {
                onDismiss()
            }
        },
        allowScrimDismiss = !isVerifyingPassbookPin,
        testTag = "passbook_vault_pin_gate_overlay",
        containerColor = Color.Transparent,
        dragHandle = null,
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = false,
    ) {
        SharedVaultPinSheet(
            isPinConfigured = !isCreateFinancePinMode,
            remainingThrottleSeconds = if (isCreateFinancePinMode) 0L else passbookThrottleSeconds,
            errorMessage = passbookPinError,
            isBusy = isVerifyingPassbookPin,
            onClose = {
                if (!isVerifyingPassbookPin) {
                    onDismiss()
                }
            },
            onRequestBiometricUnlock = { onLaunchBiometric(activeMode) },
            onRequestDeviceLockRecovery = { onLaunchBiometric(PassbookAuthMode.RECOVER_PIN) },
            onSubmitPinForUnlock = { pin ->
                if (isVerifyingPassbookPin) {
                    SecretMemory.zeroize(pin)
                } else {
                    onVerifyingChanged(true)
                    authScope.launch {
                        try {
                            val result =
                                withContext(Dispatchers.Default) {
                                    runSuspendCatching { financeAuthSessionManager.unlockWithPin(pin) }
                                }
                            when {
                                result.isFailure -> onPinError(pinVerifyErrorMessage)
                                result.getOrDefault(false) -> {
                                    activeMode.applyPinUnlock(passbookViewModel)
                                    onAuthSucceeded()
                                }
                                else -> {
                                    onThrottleUpdated(remainingThrottleSeconds(financeAuthSessionManager))
                                    onPinError(pinIncorrectMessage)
                                }
                            }
                        } finally {
                            SecretMemory.zeroize(pin)
                            onVerifyingChanged(false)
                        }
                    }
                }
            },
            onConfigureNewPin = { pin ->
                if (isVerifyingPassbookPin) {
                    SecretMemory.zeroize(pin)
                } else {
                    onVerifyingChanged(true)
                    authScope.launch {
                        try {
                            val configured =
                                withContext(Dispatchers.Default) {
                                    runSuspendCatching { financeAuthSessionManager.configureFinancePin(pin) }
                                }
                            if (configured.isSuccess) {
                                if (activeMode == PassbookAuthMode.ENABLE_LOCK) {
                                    passbookViewModel?.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                                }
                                onAuthSucceeded()
                            } else {
                                onPinError(pinDeviceLockRequiredMessage)
                            }
                        } finally {
                            SecretMemory.zeroize(pin)
                            onVerifyingChanged(false)
                        }
                    }
                }
            },
            strings = pinSheetStrings,
            handleBackPress = false,
        )
    }
}
