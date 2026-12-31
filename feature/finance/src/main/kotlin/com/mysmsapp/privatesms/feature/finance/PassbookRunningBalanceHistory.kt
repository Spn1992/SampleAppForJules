package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.util.concurrent.TimeUnit

internal enum class PostTransactionBalanceKind {
    REPORTED_BALANCE,
    AVAILABLE_CREDIT_LIMIT,
}

internal data class PostTransactionBalance(
    val kind: PostTransactionBalanceKind,
    val amountPaise: Long,
)

/**
 * Resolves the bank-reported post-transaction balance or available credit limit persisted on [txn].
 *
 * Returns `null` when the source SMS did not report a balance or available limit; never fabricates
 * or interpolates missing balances.
 */
internal fun resolvePostTransactionBalance(txn: FinancialTransaction): PostTransactionBalance? =
    if (txn.accountKind.isCreditCard) {
        txn.availableLimitAfterPaise?.let {
            PostTransactionBalance(PostTransactionBalanceKind.AVAILABLE_CREDIT_LIMIT, it)
        } ?: txn.reportedBalanceAfterPaise?.let {
            PostTransactionBalance(PostTransactionBalanceKind.REPORTED_BALANCE, it)
        }
    } else {
        txn.reportedBalanceAfterPaise?.let {
            PostTransactionBalance(PostTransactionBalanceKind.REPORTED_BALANCE, it)
        } ?: txn.availableLimitAfterPaise?.let {
            PostTransactionBalance(PostTransactionBalanceKind.AVAILABLE_CREDIT_LIMIT, it)
        }
    }

internal enum class AccountBalanceHistoryRange(
    val windowDays: Long?,
) {
    DAYS_30(windowDays = 30L),
    DAYS_90(windowDays = 90L),
    ALL_TIME(windowDays = null),
}

internal data class AccountBalanceCheckpoint(
    val transactionId: String,
    val sourceSmsId: String,
    val occurredAtEpochMillis: Long,
    val merchantDisplayName: String,
    val transactionAmountPaise: Long,
    val transactionCurrencyCode: String,
    val direction: TransactionDirection,
    val balanceKind: PostTransactionBalanceKind,
    val balancePaise: Long,
    val deltaFromPreviousPaise: Long?,
)

internal data class AccountBalanceHistorySummary(
    val accountId: String,
    val range: AccountBalanceHistoryRange,
    val checkpoints: List<AccountBalanceCheckpoint>,
    val latestBalancePaise: Long?,
    val periodDeltaPaise: Long?,
    val minBalancePaise: Long?,
    val maxBalancePaise: Long?,
    val totalAccountCheckpointCount: Int,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
) {
    val isEmpty: Boolean
        get() = checkpoints.isEmpty()
}

internal object PassbookAccountBalanceHistoryCalculator {
    private val SETTLED_HISTORY_STATES =
        setOf(
            FinancialTransactionState.POSTED_EXPENSE,
            FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
            FinancialTransactionState.INTERNAL_TRANSFER,
        )

    fun buildHistory(
        account: FinancialAccountRef,
        transactions: List<FinancialTransaction>,
        range: AccountBalanceHistoryRange,
        referenceTimeMillis: Long,
    ): AccountBalanceHistorySummary {
        val allAccountCandidates =
            transactions
                .asSequence()
                .filter { txn -> txn.accountId == account.accountId && txn.state in SETTLED_HISTORY_STATES }
                .distinctBy { it.id }
                .mapNotNull { txn ->
                    resolvePostTransactionBalance(txn)?.let { balance -> txn to balance }
                }.sortedWith(
                    compareBy<Pair<FinancialTransaction, PostTransactionBalance>>({ it.first.occurredAtEpochMillis }, { it.first.id }),
                ).toList()

        val cutoffMillis =
            range.windowDays?.let { days ->
                referenceTimeMillis - TimeUnit.DAYS.toMillis(days)
            }
        val rangedCandidates =
            if (cutoffMillis != null) {
                allAccountCandidates.filter { (txn, _) -> txn.occurredAtEpochMillis >= cutoffMillis }
            } else {
                allAccountCandidates
            }

        val checkpoints = buildCheckpoints(rangedCandidates)
        val latest = checkpoints.lastOrNull()
        val earliest = checkpoints.firstOrNull()
        val periodDelta =
            if (checkpoints.size >= 2 && latest != null && earliest != null) {
                latest.balancePaise - earliest.balancePaise
            } else {
                null
            }

        val resolvedCurrencyCode =
            InrCurrencyFormatter.normalizeCurrencyCode(
                checkpoints.lastOrNull()?.transactionCurrencyCode
                    ?: allAccountCandidates.lastOrNull()?.first?.currencyCode,
            )

        return AccountBalanceHistorySummary(
            accountId = account.accountId,
            range = range,
            checkpoints = checkpoints,
            latestBalancePaise = latest?.balancePaise,
            periodDeltaPaise = periodDelta,
            minBalancePaise = checkpoints.minOfOrNull { it.balancePaise },
            maxBalancePaise = checkpoints.maxOfOrNull { it.balancePaise },
            totalAccountCheckpointCount = allAccountCandidates.size,
            currencyCode = resolvedCurrencyCode,
        )
    }

    private fun buildCheckpoints(
        rangedCandidates: List<Pair<FinancialTransaction, PostTransactionBalance>>,
    ): List<AccountBalanceCheckpoint> {
        if (rangedCandidates.isEmpty()) return emptyList()
        var previousBalance: Long? = null
        return rangedCandidates.map { (txn, balance) ->
            val delta = previousBalance?.let { prev -> balance.amountPaise - prev }
            previousBalance = balance.amountPaise
            AccountBalanceCheckpoint(
                transactionId = txn.id,
                sourceSmsId = txn.sourceSmsId,
                occurredAtEpochMillis = txn.occurredAtEpochMillis,
                merchantDisplayName = txn.merchantDisplayName,
                transactionAmountPaise = txn.amountPaise,
                transactionCurrencyCode = txn.currencyCode,
                direction = txn.direction,
                balanceKind = balance.kind,
                balancePaise = balance.amountPaise,
                deltaFromPreviousPaise = delta,
            )
        }
    }
}
