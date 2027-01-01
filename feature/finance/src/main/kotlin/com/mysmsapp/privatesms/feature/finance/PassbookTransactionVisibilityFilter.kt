package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.model.FinancialTransaction

/**
 * Decoded Passbook transaction visibility criteria excluding merged-duplicate dropped rows and
 * transactions belonging to hidden accounts.
 */
data class PassbookVisibilityCriteria(
    val mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    val hiddenAccountIds: Set<String> = emptySet(),
) {
    val droppedTransactionIds: Set<String>
        get() = PassbookDuplicateMatcher.droppedTransactionIds(mergedDuplicateLinks)
}

/**
 * Shared Passbook transaction visibility filter used by both budget alert evaluation and
 * recurring renewal alert evaluation so merged duplicates and hidden accounts are excluded
 * consistently across all Passbook alert pipelines.
 */
object PassbookTransactionVisibilityFilter {
    val METADATA_KEYS: List<String> =
        listOf(
            RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS,
            RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS,
        )

    suspend fun readVisibilityCriteria(appMetadataDao: AppMetadataDao): PassbookVisibilityCriteria {
        val valuesByKey =
            appMetadataDao
                .getByKeys(METADATA_KEYS)
                .associate { it.metadataKey to it.metadataValue }
        return PassbookVisibilityCriteria(
            mergedDuplicateLinks =
                PassbookLocalMetadataCodec.decodeMergedDuplicateLinks(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS],
                ),
            hiddenAccountIds =
                PassbookLocalMetadataCodec.decodeHiddenAccountIds(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS],
                ),
        )
    }

    fun isAccountVisible(
        accountId: String,
        hiddenAccountIds: Set<String>,
    ): Boolean = accountId !in hiddenAccountIds

    fun filterVisibleTransactions(
        transactions: List<FinancialTransaction>,
        criteria: PassbookVisibilityCriteria,
    ): List<FinancialTransaction> =
        filterVisibleTransactions(
            transactions = transactions,
            mergedDuplicateLinks = criteria.mergedDuplicateLinks,
            hiddenAccountIds = criteria.hiddenAccountIds,
        )

    fun filterVisibleTransactions(
        transactions: List<FinancialTransaction>,
        mergedDuplicateLinks: List<PassbookDuplicateMergeLink>,
        hiddenAccountIds: Set<String>,
    ): List<FinancialTransaction> {
        if (transactions.isEmpty()) return emptyList()
        val droppedIds = PassbookDuplicateMatcher.droppedTransactionIds(mergedDuplicateLinks)
        if (droppedIds.isEmpty() && hiddenAccountIds.isEmpty()) return transactions
        return transactions.filter { txn ->
            txn.id !in droppedIds && isAccountVisible(txn.accountId, hiddenAccountIds)
        }
    }

    fun filterVisibleCadenceHistory(
        cadenceHistory: List<RecurringCadenceDebitProjection>,
        criteria: PassbookVisibilityCriteria,
    ): List<RecurringCadenceDebitProjection> =
        filterVisibleCadenceHistory(
            cadenceHistory = cadenceHistory,
            mergedDuplicateLinks = criteria.mergedDuplicateLinks,
            hiddenAccountIds = criteria.hiddenAccountIds,
        )

    fun filterVisibleCadenceHistory(
        cadenceHistory: List<RecurringCadenceDebitProjection>,
        mergedDuplicateLinks: List<PassbookDuplicateMergeLink>,
        hiddenAccountIds: Set<String>,
    ): List<RecurringCadenceDebitProjection> {
        if (cadenceHistory.isEmpty()) return emptyList()
        val droppedIds = PassbookDuplicateMatcher.droppedTransactionIds(mergedDuplicateLinks)
        if (droppedIds.isEmpty() && hiddenAccountIds.isEmpty()) return cadenceHistory
        return cadenceHistory.filter { row ->
            (row.transactionId.isBlank() || row.transactionId !in droppedIds) &&
                isAccountVisible(row.accountId, hiddenAccountIds)
        }
    }
}
