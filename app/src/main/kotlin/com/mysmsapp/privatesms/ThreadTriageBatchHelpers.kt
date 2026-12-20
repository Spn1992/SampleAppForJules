package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.InboxThreadSummary

internal const val TRIAGE_BATCH_UPSERT_CHUNK_SIZE = 500

internal suspend fun autoUnarchiveThreadsWithNewActivityInDao(
    dao: ThreadTriageStateDao,
    archivedThreads: List<InboxThreadSummary>,
    now: Long = System.currentTimeMillis(),
): Boolean {
    if (archivedThreads.isEmpty()) return false
    val existingByKey = dao.getByThreadKeysMap(archivedThreads.map { it.threadKey })
    val toUnarchive =
        archivedThreads.mapNotNull { thread ->
            val existing = existingByKey[thread.threadKey]
            if (existing != null && existing.isArchived && thread.timestampEpochMs > existing.updatedAtMillis) {
                existing.copy(isArchived = false, updatedAtMillis = now)
            } else {
                null
            }
        }
    if (toUnarchive.isEmpty()) return false
    for (chunk in toUnarchive.chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
        dao.upsertAll(chunk)
    }
    return true
}

internal suspend fun updateThreadTriageFlagsInDao(
    dao: ThreadTriageStateDao,
    threads: List<InboxThreadSummary>,
    now: Long = System.currentTimeMillis(),
    transform: (ThreadTriageStateEntity, Long) -> ThreadTriageStateEntity,
): List<Pair<String, ThreadTriageStateEntity?>> {
    if (threads.isEmpty()) return emptyList()
    val existingByKey = dao.getByThreadKeysMap(threads.map { it.threadKey })
    val previous = mutableListOf<Pair<String, ThreadTriageStateEntity?>>()
    val updatedEntities = mutableListOf<ThreadTriageStateEntity>()
    for (thread in threads) {
        val existing = existingByKey[thread.threadKey]
        previous += thread.threadKey to existing
        val base =
            existing ?: ThreadTriageStateEntity(
                threadKey = thread.threadKey,
                isPinned = thread.isPinned,
                pinnedAtMillis = thread.pinnedAtMillis,
                isStarred = thread.isStarred,
                isArchived = thread.isArchived,
                isMuted = thread.isMuted,
                updatedAtMillis = now,
            )
        updatedEntities += transform(base, now)
    }
    for (chunk in updatedEntities.chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
        dao.upsertAll(chunk)
    }
    return previous
}

internal suspend fun restoreThreadTriageSnapshotsInDao(
    dao: ThreadTriageStateDao,
    previous: List<Pair<String, ThreadTriageStateEntity?>>,
) {
    if (previous.isEmpty()) return
    val keysToDelete = mutableListOf<String>()
    val toRestore = mutableListOf<ThreadTriageStateEntity>()
    for ((threadKey, snapshot) in previous) {
        if (snapshot == null) {
            keysToDelete += threadKey
        } else {
            toRestore += snapshot
        }
    }
    if (keysToDelete.isNotEmpty()) {
        dao.deleteByThreadKeys(keysToDelete)
    }
    if (toRestore.isNotEmpty()) {
        for (chunk in toRestore.chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
            dao.upsertAll(chunk)
        }
    }
}
