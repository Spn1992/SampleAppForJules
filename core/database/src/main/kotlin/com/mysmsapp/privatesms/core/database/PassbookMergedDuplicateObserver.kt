package com.mysmsapp.privatesms.core.database

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Read-only observer for Passbook merged-duplicate transaction IDs that have been dropped in
 * favor of a canonical kept transaction. Exposed from `:core:database` so `:feature:reminders`
 * can exclude merged duplicates live without depending on `:feature:finance`.
 */
interface PassbookMergedDuplicateObserver {
    fun observeDroppedDuplicateTransactionIds(): Flow<Set<String>>
}

object EmptyPassbookMergedDuplicateObserver : PassbookMergedDuplicateObserver {
    override fun observeDroppedDuplicateTransactionIds(): Flow<Set<String>> = flowOf(emptySet())
}
