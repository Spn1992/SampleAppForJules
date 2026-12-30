package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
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
    val onCreateReconciliationAdjustment: ((String, Long) -> Unit)? = null,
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
    const val RECONCILE_DIFFERENCE = "passbook_reconcile_difference"
    const val RECONCILE_LOCK_BUTTON = "passbook_reconcile_lock_btn"
    const val RECONCILE_ADJUSTMENT_BUTTON = "passbook_reconcile_adjustment_btn"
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
)

/**
 * Computed reconciliation state for a single account at a point in time.
 */
data class AccountReconciliationSummary(
    val account: FinancialAccountRef,
    val checkpoint: AccountReconciliationCheckpoint?,
    val baseBalancePaise: Long,
    val clearedBalancePaise: Long,
    val clearedCount: Int,
    val unclearedCount: Int,
    val reconciledCount: Int,
    val unlockedTransactions: List<AccountReconciliationCandidate>,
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
    ): Long {
        if (
            transaction.state == FinancialTransactionState.UPCOMING_MANDATE ||
            transaction.state == FinancialTransactionState.MANDATE_REGISTRATION
        ) {
            return 0L
        }
        val amount = transaction.amountPaise
        if (amount <= 0L) return 0L
        if (transaction.direction == TransactionDirection.NEUTRAL) {
            return when {
                transaction.accountId == accountId && transaction.counterpartyAccountId != accountId -> -amount
                transaction.counterpartyAccountId == accountId && transaction.accountId != accountId -> amount
                else -> 0L
            }
        }
        if (transaction.accountId != accountId) return 0L
        return when (transaction.direction) {
            TransactionDirection.CREDIT -> amount
            TransactionDirection.DEBIT -> -amount
            TransactionDirection.NEUTRAL,
            TransactionDirection.NOTICE,
            -> 0L
        }
    }

    fun computeSummary(
        account: FinancialAccountRef,
        allTransactions: List<FinancialTransaction>,
        annotations: Map<String, TransactionAnnotation>,
        checkpoint: AccountReconciliationCheckpoint?,
        cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
    ): AccountReconciliationSummary {
        val accountTransactions =
            allTransactions
                .filter { txn ->
                    transactionBelongsToAccount(txn, account.accountId) &&
                        txn.state != FinancialTransactionState.UPCOMING_MANDATE &&
                        txn.state != FinancialTransactionState.MANDATE_REGISTRATION
                }.sortedByDescending { it.occurredAtEpochMillis }

        val unlocked = ArrayList<AccountReconciliationCandidate>()
        var clearedCount = 0
        var unclearedCount = 0
        var reconciledCount = 0
        var clearedUnlockedDeltaPaise = 0L
        var clearedAndReconciledDeltaPaise = 0L

        for (txn in accountTransactions) {
            val status = annotations[txn.id]?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
            val delta = signedTransactionDeltaPaise(txn, account.accountId)
            when (status) {
                TransactionReconciliationStatus.UNCLEARED -> {
                    unclearedCount++
                    unlocked.add(AccountReconciliationCandidate(txn, status, delta))
                }
                TransactionReconciliationStatus.CLEARED -> {
                    clearedCount++
                    clearedUnlockedDeltaPaise += delta
                    clearedAndReconciledDeltaPaise += delta
                    unlocked.add(AccountReconciliationCandidate(txn, status, delta))
                }
                TransactionReconciliationStatus.RECONCILED -> {
                    reconciledCount++
                    clearedAndReconciledDeltaPaise += delta
                }
            }
        }

        val (baseBalancePaise, clearedBalancePaise) =
            computeBaseAndClearedBalance(
                inputs =
                    ReconciliationBalanceInputs(
                        account = account,
                        accountTransactions = accountTransactions,
                        annotations = annotations,
                        checkpoint = checkpoint,
                        cashWalletOpeningBalance = cashWalletOpeningBalance,
                    ),
                clearedUnlockedDeltaPaise = clearedUnlockedDeltaPaise,
                clearedAndReconciledDeltaPaise = clearedAndReconciledDeltaPaise,
            )

        return AccountReconciliationSummary(
            account = account,
            checkpoint = checkpoint,
            baseBalancePaise = baseBalancePaise,
            clearedBalancePaise = clearedBalancePaise,
            clearedCount = clearedCount,
            unclearedCount = unclearedCount,
            reconciledCount = reconciledCount,
            unlockedTransactions = unlocked,
        )
    }

    private data class ReconciliationBalanceInputs(
        val account: FinancialAccountRef,
        val accountTransactions: List<FinancialTransaction>,
        val annotations: Map<String, TransactionAnnotation>,
        val checkpoint: AccountReconciliationCheckpoint?,
        val cashWalletOpeningBalance: CashWalletOpeningBalance?,
    )

    private fun computeBaseAndClearedBalance(
        inputs: ReconciliationBalanceInputs,
        clearedUnlockedDeltaPaise: Long,
        clearedAndReconciledDeltaPaise: Long,
    ): Pair<Long, Long> {
        val account = inputs.account
        val accountTransactions = inputs.accountTransactions
        val annotations = inputs.annotations
        val checkpoint = inputs.checkpoint
        val cashWalletOpeningBalance = inputs.cashWalletOpeningBalance
        if (checkpoint != null) {
            val base = checkpoint.lastReconciledBalancePaise
            return base to (base + clearedUnlockedDeltaPaise)
        }
        if (account.accountId == MANUAL_CASH_ACCOUNT_ID) {
            val opening = cashWalletOpeningBalance?.openingBalancePaise ?: 0L
            val effectiveFrom = cashWalletOpeningBalance?.effectiveDateEpochMillis ?: Long.MIN_VALUE
            val clearedSinceOpening =
                accountTransactions.sumOf { txn ->
                    val status =
                        annotations[txn.id]?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
                    if (
                        txn.occurredAtEpochMillis >= effectiveFrom &&
                        (
                            status == TransactionReconciliationStatus.CLEARED ||
                                status == TransactionReconciliationStatus.RECONCILED
                        )
                    ) {
                        signedTransactionDeltaPaise(txn, account.accountId)
                    } else {
                        0L
                    }
                }
            return opening to (opening + clearedSinceOpening)
        }
        val reported = account.reportedBalancePaise
        if (reported != null) {
            val smsCutoff = account.lastSmsTimestampMillis
            val smsDeltaUpToReport =
                accountTransactions.sumOf { txn ->
                    if (!txn.id.startsWith(MANUAL_CASH_ID_PREFIX) && txn.occurredAtEpochMillis <= smsCutoff) {
                        signedTransactionDeltaPaise(txn, account.accountId)
                    } else {
                        0L
                    }
                }
            val inferredOpening = reported - smsDeltaUpToReport
            return inferredOpening to (inferredOpening + clearedAndReconciledDeltaPaise)
        }
        return 0L to clearedAndReconciledDeltaPaise
    }

    fun computeDifferencePaise(
        statementBalancePaise: Long?,
        clearedBalancePaise: Long,
    ): Long? = statementBalancePaise?.let { it - clearedBalancePaise }

    fun parseStatementBalancePaise(rawInput: String): Long? {
        val cleaned =
            rawInput
                .trim()
                .replace(",", "")
                .replace("₹", "")
                .trim()
        if (cleaned.isEmpty()) return null
        val parsed = cleaned.toBigDecimalOrNull() ?: return null
        val paise =
            try {
                parsed.multiply(BigDecimal(100)).setScale(0, RoundingMode.HALF_UP).longValueExact()
            } catch (_: ArithmeticException) {
                return null
            }
        return paise.takeIf { kotlin.math.abs(it) <= MAX_STATEMENT_PAISE }
    }

    fun adjustmentDirectionForDifference(differencePaise: Long): TransactionDirection? =
        when {
            differencePaise > 0L -> TransactionDirection.CREDIT
            differencePaise < 0L -> TransactionDirection.DEBIT
            else -> null
        }
}
