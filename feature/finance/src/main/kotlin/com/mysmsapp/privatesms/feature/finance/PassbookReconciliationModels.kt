package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Callbacks for reconciliation filter, cleared toggles, bulk actions, and account reconciliation.
 * Provided via [LocalPassbookReconciliationCallbacks] to avoid expanding PassbookScreen's JVM signature.
 */
data class PassbookReconciliationCallbacks(
    val onSelectReconciliationFilter: (PassbookReconciliationFilter) -> Unit = {},
    val onToggleTransactionCleared: ((String) -> Unit)? = null,
    val onBulkSetReconciliationStatus: ((Set<String>, TransactionReconciliationStatus) -> Unit)? = null,
    val onCompleteAccountReconciliation: ((String, Long) -> Unit)? = null,
    val onCreateReconciliationAdjustment: ((String, Long) -> String?)? = null,
)

val LocalPassbookReconciliationCallbacks =
    staticCompositionLocalOf { PassbookReconciliationCallbacks() }

/**
 * Filter options for the Activity reconciliation status dropdown.
 */
enum class PassbookReconciliationFilter(
    @StringRes val labelResId: Int,
) {
    ALL(R.string.passbook_reconciliation_filter_all),
    UNCLEARED(R.string.passbook_reconciliation_filter_uncleared),
    CLEARED(R.string.passbook_reconciliation_filter_cleared),
    RECONCILED(R.string.passbook_reconciliation_filter_reconciled),
}

/**
 * UI test tags for reconciliation status controls, filter dropdown, edit guard dialog,
 * and the Account Reconciliation modal sheet.
 */
object PassbookReconciliationTestTags {
    const val FILTER_CHIP = "passbook_reconciliation_filter_chip"
    const val FILTER_MENU = "passbook_reconciliation_filter_menu"
    const val RECONCILE_SHEET = "passbook_account_reconciliation_sheet"
    const val RECONCILE_CLEARED_BALANCE = "passbook_reconcile_cleared_balance"
    const val RECONCILE_STATEMENT_INPUT = "passbook_reconcile_statement_input"
    const val RECONCILE_STATEMENT_SIGN_TOGGLE = "passbook_reconcile_statement_sign_toggle"
    const val RECONCILE_DIFFERENCE = "passbook_reconcile_difference"
    const val RECONCILE_BALANCE_LIVE_STATUS = "passbook_reconcile_balance_live_status"
    const val RECONCILE_LOCK_BUTTON = "passbook_reconcile_lock_btn"
    const val RECONCILE_ADJUSTMENT_BUTTON = "passbook_reconcile_adjustment_btn"
    const val RECONCILE_ADJUSTMENT_PRIVACY_HELPER = "passbook_reconcile_adjustment_privacy_helper"
    const val RECONCILE_ADJUSTMENT_CONFIRM_DIALOG = "passbook_reconcile_adjustment_confirm_dialog"
    const val RECONCILE_ADJUSTMENT_CONFIRM_PROCEED = "passbook_reconcile_adjustment_confirm_proceed_btn"
    const val RECONCILE_ADJUSTMENT_CONFIRM_CANCEL = "passbook_reconcile_adjustment_confirm_cancel_btn"
    const val RECONCILE_LAST_CHECKPOINT = "passbook_reconcile_last_checkpoint"
    const val RECONCILE_MISMATCHED_CHECKPOINT_NOTICE = "passbook_reconcile_mismatched_checkpoint_notice"
    const val RECONCILE_UNCONVERTED_FX_BANNER = "passbook_reconcile_unconverted_fx_banner"
    const val RECONCILE_OPEN_FX_RATES_BUTTON = "passbook_reconcile_open_fx_rates_btn"
    const val RECONCILE_FX_ACTION_GUARD_HELPER = "passbook_reconcile_fx_action_guard_helper"
    const val RECONCILE_TRANSACTION_LIST = "passbook_reconcile_transaction_list"
    const val RECONCILED_EDIT_CONFIRM_DIALOG = "passbook_reconciled_edit_confirm_dialog"
    const val RECONCILED_EDIT_CONFIRM_PROCEED = "passbook_reconciled_edit_confirm_proceed_btn"
    const val RECONCILED_EDIT_CONFIRM_CANCEL = "passbook_reconciled_edit_confirm_cancel_btn"

    fun filterOptionTag(filter: PassbookReconciliationFilter): String = "passbook_reconciliation_filter_option_${filter.name}"

    fun rowStatusToggleTag(sourceSmsId: String): String = "txn_row_reconciliation_toggle_$sourceSmsId"

    fun reconcileRowToggleTag(transactionId: String): String = "passbook_reconcile_row_toggle_$transactionId"

    fun reconcileRowMissingFxTag(transactionId: String): String = "passbook_reconcile_row_missing_fx_$transactionId"

    fun reconcileRowInrEquivalentTag(transactionId: String): String = "passbook_reconcile_row_inr_equiv_$transactionId"
}

/**
 * FX conversion status for a reconciliation candidate row under the active account reconciliation mode.
 */
enum class ReconciliationFxStatus {
    /** Transaction currency matches the active reconciliation currency (INR in INR mode, or native foreign in native mode). */
    NATIVE,

    /** Foreign transaction in INR reconciliation mode resolved via billed INR override or offline FX rate table. */
    CONVERTED_TO_INR,

    /** Foreign transaction in INR reconciliation mode lacking both billed INR override and offline FX rate (contributes 0L). */
    UNCONVERTED_MISSING_RATE,
}

/**
 * Unlocked transaction candidate displayed inside the Account Reconciliation sheet.
 */
data class AccountReconciliationCandidate(
    val transaction: FinancialTransaction,
    val status: TransactionReconciliationStatus,
    val signedDeltaPaise: Long,
    val nativeSignedDeltaMinorUnits: Long = signedDeltaPaise,
    val fxStatus: ReconciliationFxStatus = ReconciliationFxStatus.NATIVE,
    val resolvedInrSource: OfflineInrResolutionSource? = null,
)

/**
 * Computed reconciliation state for a single account at a point in time.
 */
data class AccountReconciliationSummary(
    val account: FinancialAccountRef,
    val checkpoint: AccountReconciliationCheckpoint?,
    val clearedBalancePaise: Long,
    val clearedCount: Int,
    val unclearedCount: Int,
    val reconciledCount: Int,
    val unlockedTransactions: List<AccountReconciliationCandidate>,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    val isNativeForeignMode: Boolean = false,
    val unconvertedForeignCount: Int = 0,
    val clearedUnconvertedForeignCount: Int = 0,
    val unconvertedCurrencyCodes: List<String> = emptyList(),
    val ignoredMismatchedCheckpoint: AccountReconciliationCheckpoint? = null,
) {
    val clearedUnlockedTransactionIds: List<String>
        get() =
            unlockedTransactions
                .filter { it.status == TransactionReconciliationStatus.CLEARED }
                .map { it.transaction.id }

    val hasBlockedClearedForeignTransactions: Boolean
        get() = !isNativeForeignMode && clearedUnconvertedForeignCount > 0
}

/**
 * Pure deterministic calculator for cleared balances, statement differences, and adjustment entries.
 */
object PassbookReconciliationCalculator {
    private const val MAX_STATEMENT_PAISE = 999_999_999_999L

    fun matchesFilter(
        status: TransactionReconciliationStatus,
        filter: PassbookReconciliationFilter,
    ): Boolean =
        when (filter) {
            PassbookReconciliationFilter.ALL -> true
            PassbookReconciliationFilter.UNCLEARED -> status == TransactionReconciliationStatus.UNCLEARED
            PassbookReconciliationFilter.CLEARED -> status == TransactionReconciliationStatus.CLEARED
            PassbookReconciliationFilter.RECONCILED -> status == TransactionReconciliationStatus.RECONCILED
        }

    fun transactionBelongsToAccount(
        transaction: FinancialTransaction,
        accountId: String,
    ): Boolean =
        transaction.accountId == accountId ||
            transaction.counterpartyAccountId == accountId

    fun signedTransactionDeltaPaise(
        transaction: FinancialTransaction,
        accountId: String,
        annotation: TransactionAnnotation? = null,
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): Long {
        if (
            transaction.state == FinancialTransactionState.UPCOMING_MANDATE ||
            transaction.state == FinancialTransactionState.MANDATE_REGISTRATION
        ) {
            return 0L
        }
        val resolvedInrPaise =
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = transaction,
                annotation = annotation,
                offlineFxRates = offlineFxRates,
            ) ?: return 0L
        return applyReconciliationDirectionSign(transaction, accountId, resolvedInrPaise)
    }

    @Suppress("LongParameterList")
    fun computeSummary(
        account: FinancialAccountRef,
        allTransactions: List<FinancialTransaction>,
        annotations: Map<String, TransactionAnnotation>,
        checkpoint: AccountReconciliationCheckpoint?,
        cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): AccountReconciliationSummary {
        val accountTransactions =
            allTransactions
                .filter { txn ->
                    transactionBelongsToAccount(txn, account.accountId) &&
                        txn.state != FinancialTransactionState.UPCOMING_MANDATE &&
                        txn.state != FinancialTransactionState.MANDATE_REGISTRATION
                }.sortedByDescending { it.occurredAtEpochMillis }

        val resolvedCurrencyCode =
            resolveAccountCurrencyCode(accountTransactions, annotations, offlineFxRates, checkpoint)
        val isNativeForeignMode = resolvedCurrencyCode != InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
        val checkpointMatchesCurrency =
            checkpoint != null &&
                InrCurrencyFormatter.normalizeCurrencyCode(checkpoint.currencyCode) == resolvedCurrencyCode
        val effectiveCheckpoint = if (checkpointMatchesCurrency) checkpoint else null
        val ignoredMismatchedCheckpoint = if (checkpoint != null && !checkpointMatchesCurrency) checkpoint else null

        val accumulated =
            accumulateReconciliationCandidates(
                account.accountId,
                accountTransactions,
                annotations,
                offlineFxRates,
                isNativeForeignMode,
            )

        val clearedBalancePaise =
            computeClearedBalance(
                inputs =
                    ReconciliationBalanceInputs(
                        account = account,
                        accountTransactions = accountTransactions,
                        annotations = annotations,
                        checkpoint = effectiveCheckpoint,
                        ignoredMismatchedCheckpoint = ignoredMismatchedCheckpoint,
                        cashWalletOpeningBalance = cashWalletOpeningBalance,
                        offlineFxRates = offlineFxRates,
                        isNativeForeignMode = isNativeForeignMode,
                    ),
                clearedUnlockedDeltaPaise = accumulated.clearedUnlockedDeltaPaise,
                clearedAndReconciledDeltaPaise = accumulated.clearedAndReconciledDeltaPaise,
            )

        return AccountReconciliationSummary(
            account = account,
            checkpoint = effectiveCheckpoint,
            clearedBalancePaise = clearedBalancePaise,
            clearedCount = accumulated.clearedCount,
            unclearedCount = accumulated.unclearedCount,
            reconciledCount = accumulated.reconciledCount,
            unlockedTransactions = accumulated.unlocked,
            currencyCode = resolvedCurrencyCode,
            isNativeForeignMode = isNativeForeignMode,
            unconvertedForeignCount = accumulated.unconvertedForeignCount,
            clearedUnconvertedForeignCount = accumulated.clearedUnconvertedForeignCount,
            unconvertedCurrencyCodes = accumulated.unconvertedCurrencyCodes,
            ignoredMismatchedCheckpoint = ignoredMismatchedCheckpoint,
        )
    }

    private fun computeClearedBalance(
        inputs: ReconciliationBalanceInputs,
        clearedUnlockedDeltaPaise: Long,
        clearedAndReconciledDeltaPaise: Long,
    ): Long {
        inputs.checkpoint?.let { return it.lastReconciledBalancePaise + clearedUnlockedDeltaPaise }
        if (inputs.ignoredMismatchedCheckpoint != null) return clearedAndReconciledDeltaPaise
        val account = inputs.account
        if (account.accountId == MANUAL_CASH_ACCOUNT_ID) {
            return computeCashWalletClearedBalance(inputs)
        }
        val reported = account.reportedBalancePaise ?: return clearedAndReconciledDeltaPaise
        val smsCutoff = account.lastSmsTimestampMillis
        val smsDeltaUpToReport =
            inputs.accountTransactions.sumOf { txn ->
                if (!txn.id.startsWith(MANUAL_CASH_ID_PREFIX) && txn.occurredAtEpochMillis <= smsCutoff) {
                    computeActiveModeDelta(
                        transaction = txn,
                        accountId = account.accountId,
                        annotation = inputs.annotations[txn.id],
                        offlineFxRates = inputs.offlineFxRates,
                        isNativeForeignMode = inputs.isNativeForeignMode,
                    )
                } else {
                    0L
                }
            }
        return (reported - smsDeltaUpToReport) + clearedAndReconciledDeltaPaise
    }

    fun computeDifferencePaise(
        statementBalancePaise: Long?,
        clearedBalancePaise: Long,
    ): Long? = statementBalancePaise?.let { it - clearedBalancePaise }

    fun toggleStatementBalanceSign(rawInput: String): String {
        val trimmed = rawInput.trimStart()
        return when {
            trimmed.startsWith("-") -> trimmed.removePrefix("-")
            trimmed.startsWith("+") -> "-${trimmed.removePrefix("+")}"
            else -> "-$trimmed"
        }
    }

    fun parseStatementBalancePaise(
        rawInput: String,
        currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    ): Long? {
        val normalizedCode = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode)
        val cleaned = stripStatementCurrencyAndSign(rawInput, normalizedCode) ?: return null
        if (cleaned.any { it == 'e' || it == 'E' }) return null
        val isZeroDecimal = InrCurrencyFormatter.isZeroDecimalCurrency(normalizedCode)
        if (isZeroDecimal && cleaned.contains('.')) return null
        val parsed = cleaned.toBigDecimalOrNull() ?: return null
        val paise =
            try {
                if (isZeroDecimal) {
                    parsed.setScale(0, RoundingMode.UNNECESSARY).longValueExact()
                } else {
                    parsed.multiply(BigDecimal(100)).setScale(0, RoundingMode.HALF_UP).longValueExact()
                }
            } catch (_: ArithmeticException) {
                return null
            }
        return paise.takeIf { it in -MAX_STATEMENT_PAISE..MAX_STATEMENT_PAISE }
    }

    private fun stripStatementCurrencyAndSign(
        rawInput: String,
        normalizedCode: String,
    ): String? {
        val symbolPrefix = InrCurrencyFormatter.currencySymbolOrPrefix(normalizedCode).trim()
        var working = rawInput.trim()
        var isNegative = false
        var hasSign = false
        if (working.startsWith("-")) {
            isNegative = true
            hasSign = true
            working = working.substring(1).trimStart()
        } else if (working.startsWith("+")) {
            hasSign = true
            working = working.substring(1).trimStart()
        }
        if (working.startsWith(normalizedCode, ignoreCase = true)) {
            working = working.substring(normalizedCode.length).trimStart()
        }
        if (symbolPrefix.isNotEmpty() && working.startsWith(symbolPrefix, ignoreCase = true)) {
            working = working.substring(symbolPrefix.length).trimStart()
        }
        if (!hasSign) {
            if (working.startsWith("-")) {
                isNegative = true
                working = working.substring(1).trimStart()
            } else if (working.startsWith("+")) {
                working = working.substring(1).trimStart()
            }
        }
        val compact =
            working
                .replace(",", "")
                .replace(" ", "")
                .replace("\u00A0", "")
        if (compact.isEmpty()) return null
        return if (isNegative) "-$compact" else compact
    }

    fun adjustmentDirectionForDifference(differencePaise: Long): TransactionDirection? =
        when {
            differencePaise > 0L -> TransactionDirection.CREDIT
            differencePaise < 0L -> TransactionDirection.DEBIT
            else -> null
        }
}

private data class ReconciliationCandidateAccumulation(
    val unlocked: List<AccountReconciliationCandidate>,
    val clearedCount: Int,
    val unclearedCount: Int,
    val reconciledCount: Int,
    val clearedUnlockedDeltaPaise: Long,
    val clearedAndReconciledDeltaPaise: Long,
    val unconvertedForeignCount: Int,
    val clearedUnconvertedForeignCount: Int,
    val unconvertedCurrencyCodes: List<String>,
)

private data class ResolvedCandidateDelta(
    val signedDeltaPaise: Long,
    val fxStatus: ReconciliationFxStatus,
    val resolvedInrSource: OfflineInrResolutionSource?,
)

private data class ReconciliationBalanceInputs(
    val account: FinancialAccountRef,
    val accountTransactions: List<FinancialTransaction>,
    val annotations: Map<String, TransactionAnnotation>,
    val checkpoint: AccountReconciliationCheckpoint?,
    val ignoredMismatchedCheckpoint: AccountReconciliationCheckpoint? = null,
    val cashWalletOpeningBalance: CashWalletOpeningBalance?,
    val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    val isNativeForeignMode: Boolean = false,
)

private fun computeCashWalletClearedBalance(inputs: ReconciliationBalanceInputs): Long {
    val opening = inputs.cashWalletOpeningBalance?.openingBalancePaise ?: 0L
    val effectiveFrom = inputs.cashWalletOpeningBalance?.effectiveDateEpochMillis ?: Long.MIN_VALUE
    val clearedSinceOpening =
        inputs.accountTransactions.sumOf { txn ->
            val annotation = inputs.annotations[txn.id]
            val status = annotation?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
            val isClearedOrReconciled =
                status == TransactionReconciliationStatus.CLEARED ||
                    status == TransactionReconciliationStatus.RECONCILED
            if (txn.occurredAtEpochMillis >= effectiveFrom && isClearedOrReconciled) {
                computeActiveModeDelta(
                    transaction = txn,
                    accountId = inputs.account.accountId,
                    annotation = annotation,
                    offlineFxRates = inputs.offlineFxRates,
                    isNativeForeignMode = inputs.isNativeForeignMode,
                )
            } else {
                0L
            }
        }
    return opening + clearedSinceOpening
}

private fun computeActiveModeDelta(
    transaction: FinancialTransaction,
    accountId: String,
    annotation: TransactionAnnotation?,
    offlineFxRates: Map<String, OfflineFxRate>,
    isNativeForeignMode: Boolean,
): Long =
    if (isNativeForeignMode) {
        signedNativeTransactionDeltaMinorUnits(transaction, accountId)
    } else {
        PassbookReconciliationCalculator.signedTransactionDeltaPaise(
            transaction = transaction,
            accountId = accountId,
            annotation = annotation,
            offlineFxRates = offlineFxRates,
        )
    }

private fun resolveCandidateDelta(
    transaction: FinancialTransaction,
    accountId: String,
    annotation: TransactionAnnotation?,
    offlineFxRates: Map<String, OfflineFxRate>,
    isNativeForeignMode: Boolean,
): ResolvedCandidateDelta {
    if (isNativeForeignMode) {
        return ResolvedCandidateDelta(
            signedDeltaPaise = signedNativeTransactionDeltaMinorUnits(transaction, accountId),
            fxStatus = ReconciliationFxStatus.NATIVE,
            resolvedInrSource = null,
        )
    }
    val detail =
        PassbookOfflineFxResolver.resolveInrDetail(transaction, annotation, offlineFxRates)
            ?: return ResolvedCandidateDelta(0L, ReconciliationFxStatus.UNCONVERTED_MISSING_RATE, null)
    val signedInr = applyReconciliationDirectionSign(transaction, accountId, detail.amountPaise)
    val fxStatus =
        if (detail.source == OfflineInrResolutionSource.NATIVE_INR) {
            ReconciliationFxStatus.NATIVE
        } else {
            ReconciliationFxStatus.CONVERTED_TO_INR
        }
    return ResolvedCandidateDelta(signedInr, fxStatus, detail.source)
}

private fun accumulateReconciliationCandidates(
    accountId: String,
    accountTransactions: List<FinancialTransaction>,
    annotations: Map<String, TransactionAnnotation>,
    offlineFxRates: Map<String, OfflineFxRate>,
    isNativeForeignMode: Boolean,
): ReconciliationCandidateAccumulation {
    val unlocked = ArrayList<AccountReconciliationCandidate>()
    var clearedCount = 0
    var unclearedCount = 0
    var reconciledCount = 0
    var clearedUnlockedDeltaPaise = 0L
    var clearedAndReconciledDeltaPaise = 0L
    var unconvertedForeignCount = 0
    var clearedUnconvertedForeignCount = 0
    val unconvertedCurrencyCodes = LinkedHashSet<String>()

    for (txn in accountTransactions) {
        val annotation = annotations[txn.id]
        val status = annotation?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
        val nativeDelta = signedNativeTransactionDeltaMinorUnits(txn, accountId)
        val resolved = resolveCandidateDelta(txn, accountId, annotation, offlineFxRates, isNativeForeignMode)
        if (resolved.fxStatus == ReconciliationFxStatus.UNCONVERTED_MISSING_RATE) {
            unconvertedForeignCount++
            unconvertedCurrencyCodes.add(InrCurrencyFormatter.normalizeCurrencyCode(txn.currencyCode))
            if (status == TransactionReconciliationStatus.CLEARED) clearedUnconvertedForeignCount++
        }
        val candidate =
            AccountReconciliationCandidate(
                txn,
                status,
                resolved.signedDeltaPaise,
                nativeDelta,
                resolved.fxStatus,
                resolved.resolvedInrSource,
            )
        when (status) {
            TransactionReconciliationStatus.UNCLEARED -> {
                unclearedCount++
                unlocked.add(candidate)
            }
            TransactionReconciliationStatus.CLEARED -> {
                clearedCount++
                clearedUnlockedDeltaPaise += resolved.signedDeltaPaise
                clearedAndReconciledDeltaPaise += resolved.signedDeltaPaise
                unlocked.add(candidate)
            }
            TransactionReconciliationStatus.RECONCILED -> {
                reconciledCount++
                clearedAndReconciledDeltaPaise += resolved.signedDeltaPaise
            }
        }
    }
    return ReconciliationCandidateAccumulation(
        unlocked = unlocked,
        clearedCount = clearedCount,
        unclearedCount = unclearedCount,
        reconciledCount = reconciledCount,
        clearedUnlockedDeltaPaise = clearedUnlockedDeltaPaise,
        clearedAndReconciledDeltaPaise = clearedAndReconciledDeltaPaise,
        unconvertedForeignCount = unconvertedForeignCount,
        clearedUnconvertedForeignCount = clearedUnconvertedForeignCount,
        unconvertedCurrencyCodes = unconvertedCurrencyCodes.sorted(),
    )
}

internal fun signedNativeTransactionDeltaMinorUnits(
    transaction: FinancialTransaction,
    accountId: String,
): Long {
    if (
        transaction.state == FinancialTransactionState.UPCOMING_MANDATE ||
        transaction.state == FinancialTransactionState.MANDATE_REGISTRATION
    ) {
        return 0L
    }
    return applyReconciliationDirectionSign(transaction, accountId, transaction.amountPaise)
}

private fun applyReconciliationDirectionSign(
    transaction: FinancialTransaction,
    accountId: String,
    amountMinorUnits: Long,
): Long {
    if (amountMinorUnits <= 0L) return 0L
    if (transaction.direction == TransactionDirection.NEUTRAL) {
        return when {
            transaction.accountId == accountId && transaction.counterpartyAccountId != accountId -> -amountMinorUnits
            transaction.counterpartyAccountId == accountId && transaction.accountId != accountId -> amountMinorUnits
            else -> 0L
        }
    }
    if (transaction.accountId != accountId) return 0L
    return when (transaction.direction) {
        TransactionDirection.CREDIT -> amountMinorUnits
        TransactionDirection.DEBIT -> -amountMinorUnits
        TransactionDirection.NEUTRAL,
        TransactionDirection.NOTICE,
        -> 0L
    }
}

private fun resolveAccountCurrencyCode(
    accountTransactions: List<FinancialTransaction>,
    annotations: Map<String, TransactionAnnotation>,
    offlineFxRates: Map<String, OfflineFxRate>,
    checkpoint: AccountReconciliationCheckpoint? = null,
): String {
    val nonManualTransactions =
        accountTransactions.filter { !it.id.startsWith(MANUAL_CASH_ID_PREFIX) }
    val basis = nonManualTransactions.ifEmpty { accountTransactions }
    if (basis.isEmpty()) {
        return checkpoint?.currencyCode?.let(InrCurrencyFormatter::normalizeCurrencyCode)
            ?: InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
    }
    val distinctCurrencies =
        basis
            .map { InrCurrencyFormatter.normalizeCurrencyCode(it.currencyCode) }
            .distinct()
    if (distinctCurrencies.size != 1) {
        return InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
    }
    val soleCurrency = distinctCurrencies.single()
    if (soleCurrency == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE) {
        return soleCurrency
    }
    val hasResolvedInrConversion =
        basis.any { txn ->
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = txn,
                annotation = annotations[txn.id],
                offlineFxRates = offlineFxRates,
            ) != null
        }
    return if (hasResolvedInrConversion) {
        InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
    } else {
        soleCurrency
    }
}
