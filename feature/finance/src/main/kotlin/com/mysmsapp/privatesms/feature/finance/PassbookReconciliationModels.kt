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
    const val RECONCILE_TRANSACTION_LIST = "passbook_reconcile_transaction_list"
    const val RECONCILED_EDIT_CONFIRM_DIALOG = "passbook_reconciled_edit_confirm_dialog"
    const val RECONCILED_EDIT_CONFIRM_PROCEED = "passbook_reconciled_edit_confirm_proceed_btn"
    const val RECONCILED_EDIT_CONFIRM_CANCEL = "passbook_reconciled_edit_confirm_cancel_btn"

    fun filterOptionTag(filter: PassbookReconciliationFilter): String = "passbook_reconciliation_filter_option_${filter.name}"

    fun rowStatusToggleTag(sourceSmsId: String): String = "txn_row_reconciliation_toggle_$sourceSmsId"

    fun reconcileRowToggleTag(transactionId: String): String = "passbook_reconcile_row_toggle_$transactionId"
}

/**
 * Unlocked transaction candidate displayed inside the Account Reconciliation sheet.
 */
data class AccountReconciliationCandidate(
    val transaction: FinancialTransaction,
    val status: TransactionReconciliationStatus,
    val signedDeltaPaise: Long,
    val nativeSignedDeltaMinorUnits: Long = signedDeltaPaise,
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
) {
    val clearedUnlockedTransactionIds: List<String>
        get() =
            unlockedTransactions
                .filter { it.status == TransactionReconciliationStatus.CLEARED }
                .map { it.transaction.id }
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

        val accumulated =
            accumulateReconciliationCandidates(
                accountId = account.accountId,
                accountTransactions = accountTransactions,
                annotations = annotations,
                offlineFxRates = offlineFxRates,
            )

        val clearedBalancePaise =
            computeClearedBalance(
                inputs =
                    ReconciliationBalanceInputs(
                        account = account,
                        accountTransactions = accountTransactions,
                        annotations = annotations,
                        checkpoint = checkpoint,
                        cashWalletOpeningBalance = cashWalletOpeningBalance,
                        offlineFxRates = offlineFxRates,
                    ),
                clearedUnlockedDeltaPaise = accumulated.clearedUnlockedDeltaPaise,
                clearedAndReconciledDeltaPaise = accumulated.clearedAndReconciledDeltaPaise,
            )

        val resolvedCurrencyCode =
            resolveAccountCurrencyCode(
                accountTransactions = accountTransactions,
                annotations = annotations,
                offlineFxRates = offlineFxRates,
            )

        return AccountReconciliationSummary(
            account = account,
            checkpoint = checkpoint,
            clearedBalancePaise = clearedBalancePaise,
            clearedCount = accumulated.clearedCount,
            unclearedCount = accumulated.unclearedCount,
            reconciledCount = accumulated.reconciledCount,
            unlockedTransactions = accumulated.unlocked,
            currencyCode = resolvedCurrencyCode,
        )
    }

    private data class ReconciliationBalanceInputs(
        val account: FinancialAccountRef,
        val accountTransactions: List<FinancialTransaction>,
        val annotations: Map<String, TransactionAnnotation>,
        val checkpoint: AccountReconciliationCheckpoint?,
        val cashWalletOpeningBalance: CashWalletOpeningBalance?,
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    )

    private fun computeClearedBalance(
        inputs: ReconciliationBalanceInputs,
        clearedUnlockedDeltaPaise: Long,
        clearedAndReconciledDeltaPaise: Long,
    ): Long {
        val account = inputs.account
        val accountTransactions = inputs.accountTransactions
        val annotations = inputs.annotations
        val checkpoint = inputs.checkpoint
        val cashWalletOpeningBalance = inputs.cashWalletOpeningBalance
        val offlineFxRates = inputs.offlineFxRates
        if (checkpoint != null) {
            return checkpoint.lastReconciledBalancePaise + clearedUnlockedDeltaPaise
        }
        if (account.accountId == MANUAL_CASH_ACCOUNT_ID) {
            val opening = cashWalletOpeningBalance?.openingBalancePaise ?: 0L
            val effectiveFrom = cashWalletOpeningBalance?.effectiveDateEpochMillis ?: Long.MIN_VALUE
            val clearedSinceOpening =
                accountTransactions.sumOf { txn ->
                    val annotation = annotations[txn.id]
                    val status =
                        annotation?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
                    if (
                        txn.occurredAtEpochMillis >= effectiveFrom &&
                        (
                            status == TransactionReconciliationStatus.CLEARED ||
                                status == TransactionReconciliationStatus.RECONCILED
                        )
                    ) {
                        signedTransactionDeltaPaise(
                            transaction = txn,
                            accountId = account.accountId,
                            annotation = annotation,
                            offlineFxRates = offlineFxRates,
                        )
                    } else {
                        0L
                    }
                }
            return opening + clearedSinceOpening
        }
        val reported = account.reportedBalancePaise
        if (reported != null) {
            val smsCutoff = account.lastSmsTimestampMillis
            val smsDeltaUpToReport =
                accountTransactions.sumOf { txn ->
                    if (!txn.id.startsWith(MANUAL_CASH_ID_PREFIX) && txn.occurredAtEpochMillis <= smsCutoff) {
                        signedTransactionDeltaPaise(
                            transaction = txn,
                            accountId = account.accountId,
                            annotation = annotations[txn.id],
                            offlineFxRates = offlineFxRates,
                        )
                    } else {
                        0L
                    }
                }
            val inferredOpening = reported - smsDeltaUpToReport
            return inferredOpening + clearedAndReconciledDeltaPaise
        }
        return clearedAndReconciledDeltaPaise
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
)

private fun accumulateReconciliationCandidates(
    accountId: String,
    accountTransactions: List<FinancialTransaction>,
    annotations: Map<String, TransactionAnnotation>,
    offlineFxRates: Map<String, OfflineFxRate>,
): ReconciliationCandidateAccumulation {
    val unlocked = ArrayList<AccountReconciliationCandidate>()
    var clearedCount = 0
    var unclearedCount = 0
    var reconciledCount = 0
    var clearedUnlockedDeltaPaise = 0L
    var clearedAndReconciledDeltaPaise = 0L

    for (txn in accountTransactions) {
        val annotation = annotations[txn.id]
        val status = annotation?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
        val delta =
            PassbookReconciliationCalculator.signedTransactionDeltaPaise(
                transaction = txn,
                accountId = accountId,
                annotation = annotation,
                offlineFxRates = offlineFxRates,
            )
        val nativeDelta = signedNativeTransactionDeltaMinorUnits(txn, accountId)
        when (status) {
            TransactionReconciliationStatus.UNCLEARED -> {
                unclearedCount++
                unlocked.add(AccountReconciliationCandidate(txn, status, delta, nativeDelta))
            }
            TransactionReconciliationStatus.CLEARED -> {
                clearedCount++
                clearedUnlockedDeltaPaise += delta
                clearedAndReconciledDeltaPaise += delta
                unlocked.add(AccountReconciliationCandidate(txn, status, delta, nativeDelta))
            }
            TransactionReconciliationStatus.RECONCILED -> {
                reconciledCount++
                clearedAndReconciledDeltaPaise += delta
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
): String {
    val nonManualTransactions =
        accountTransactions.filter { !it.id.startsWith(MANUAL_CASH_ID_PREFIX) }
    val basis = nonManualTransactions.ifEmpty { accountTransactions }
    if (basis.isEmpty()) return InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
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
