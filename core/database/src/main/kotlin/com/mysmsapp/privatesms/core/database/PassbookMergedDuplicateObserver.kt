package com.mysmsapp.privatesms.core.database

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Read-only observer for Passbook merged-duplicate transaction IDs (dropped in favor of a
 * canonical kept transaction) and hidden Passbook account IDs. Exposed from `:core:database` so
 * `:feature:reminders` can exclude merged duplicates and hidden accounts live without depending
 * on `:feature:finance`.
 */
interface PassbookMergedDuplicateObserver {
    fun observeDroppedDuplicateTransactionIds(): Flow<Set<String>>

    fun observeHiddenAccountIds(): Flow<Set<String>> = flowOf(emptySet())
}

object EmptyPassbookMergedDuplicateObserver : PassbookMergedDuplicateObserver {
    override fun observeDroppedDuplicateTransactionIds(): Flow<Set<String>> = flowOf(emptySet())
}
