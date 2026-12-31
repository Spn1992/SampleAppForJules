package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager

internal const val TRIAGE_BATCH_UPSERT_CHUNK_SIZE = 500

internal data class ThreadTriageRollbackSnapshot(
    val triageStates: List<Pair<String, ThreadTriageStateEntity?>> = emptyList(),
    val appMetadata: List<Pair<String, AppMetadataEntity?>> = emptyList(),
    val notificationPreferences: List<Pair<String, ConversationNotificationPreferenceEntity?>> = emptyList(),
) {
    fun isEmpty(): Boolean = triageStates.isEmpty() && appMetadata.isEmpty() && notificationPreferences.isEmpty()
}

internal suspend fun autoUnarchiveThreadsWithNewActivityInDao(
    dao: ThreadTriageStateDao,
    archivedThreads: List<InboxThreadSummary>,
    now: Long = System.currentTimeMillis(),
    keepArchivedChatsArchived: Boolean = false,
): Boolean {
    if (keepArchivedChatsArchived || archivedThreads.isEmpty()) return false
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

internal suspend fun restoreThreadTriageRollbackSnapshotInDaos(
    threadTriageStateDao: ThreadTriageStateDao,
    appMetadataDao: AppMetadataDao,
    conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
    snapshot: ThreadTriageRollbackSnapshot,
) {
    if (snapshot.isEmpty()) return
    restoreThreadTriageSnapshotsInDao(
        dao = threadTriageStateDao,
        previous = snapshot.triageStates,
    )
    if (snapshot.appMetadata.isNotEmpty()) {
        val keysToDelete = snapshot.appMetadata.mapNotNull { (key, entity) -> if (entity == null) key else null }
        val toRestore = snapshot.appMetadata.mapNotNull { (_, entity) -> entity }
        for (chunk in keysToDelete.distinct().chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
            appMetadataDao.deleteByKeys(chunk)
        }
        for (chunk in toRestore.chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
            appMetadataDao.upsertAll(chunk)
        }
    }
    if (snapshot.notificationPreferences.isNotEmpty()) {
        val keysToDelete =
            snapshot.notificationPreferences.mapNotNull { (key, entity) -> if (entity == null) key else null }
        val toRestore = snapshot.notificationPreferences.mapNotNull { (_, entity) -> entity }
        if (keysToDelete.isNotEmpty()) {
            conversationNotificationPreferenceDao.deleteByThreadKeys(keysToDelete)
        }
        for (chunk in toRestore.chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
            conversationNotificationPreferenceDao.upsertAll(chunk)
        }
    }
}

internal suspend fun getAppMetadataByKeysChunked(
    dao: AppMetadataDao,
    keys: List<String>,
): Map<String, AppMetadataEntity> {
    if (keys.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, AppMetadataEntity>()
    for (chunk in keys.distinct().chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
        for (entity in dao.getByKeys(chunk)) {
            result[entity.metadataKey] = entity
        }
    }
    return result
}

internal suspend fun upsertSnoozeMetadataInDao(
    appMetadataDao: AppMetadataDao,
    threads: List<InboxThreadSummary>,
    untilMillis: Long,
    nowMillis: Long,
): List<Pair<String, AppMetadataEntity?>> {
    val distinctKeys = threads.map { resolveInboxSnoozeMetadataKey(it) }.distinct()
    if (distinctKeys.isEmpty()) return emptyList()
    val existingByKey = getAppMetadataByKeysChunked(appMetadataDao, distinctKeys)
    val snapshots = distinctKeys.map { key -> key to existingByKey[key] }
    val upserts =
        distinctKeys.map { key ->
            val existing = existingByKey[key]
            AppMetadataEntity(
                metadataKey = key,
                metadataValue = untilMillis.toString(),
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                updatedAtEpochMillis = nowMillis,
            )
        }
    for (chunk in upserts.chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
        appMetadataDao.upsertAll(chunk)
    }
    return snapshots
}

internal suspend fun upsertSnoozePreferencesInDao(
    conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
    threads: List<InboxThreadSummary>,
    untilMillis: Long,
    nowMillis: Long,
): List<Pair<String, ConversationNotificationPreferenceEntity?>> {
    val candidateKeysByThread =
        threads.map { thread ->
            PerThreadNotificationChannelManager.candidateThreadKeys(
                threadId = thread.threadId.takeIf { it > 0L },
                sender = thread.senderAddress,
            )
        }
    val existingPrefsByKey =
        conversationNotificationPreferenceDao
            .getByThreadKeys(candidateKeysByThread.flatten().distinct())
            .associateBy { it.threadKey }
    val snapshots = LinkedHashMap<String, ConversationNotificationPreferenceEntity?>()
    val upserts = LinkedHashMap<String, ConversationNotificationPreferenceEntity>()
    threads.forEachIndexed { index, thread ->
        val threadIdOpt = thread.threadId.takeIf { it > 0L }
        val existingPref = candidateKeysByThread[index].firstNotNullOfOrNull { existingPrefsByKey[it] }
        val canonicalKey =
            PerThreadNotificationChannelManager.canonicalThreadKey(threadIdOpt, thread.senderAddress)
                ?: thread.threadKey
        val targetKey = existingPref?.threadKey ?: canonicalKey
        snapshots.putIfAbsent(targetKey, existingPref)
        upserts[targetKey] =
            (existingPref ?: ConversationNotificationPreferenceEntity(threadKey = canonicalKey)).copy(
                alertLevel = ConversationAlertLevel.MUTED.name,
                isMuted = true,
                mutedUntilEpochMillis = untilMillis,
                updatedAtEpochMillis = nowMillis,
            )
    }
    for (chunk in upserts.values.toList().chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
        conversationNotificationPreferenceDao.upsertAll(chunk)
    }
    return snapshots.entries.map { it.key to it.value }
}

internal suspend fun clearSnoozeMetadataInDao(
    appMetadataDao: AppMetadataDao,
    threads: List<InboxThreadSummary>,
): List<Pair<String, AppMetadataEntity?>> {
    val allSnoozeKeys =
        threads
            .flatMap { thread ->
                PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(
                    threadId = thread.threadId.takeIf { it > 0L },
                    sender = thread.senderAddress,
                )
            }.distinct()
    if (allSnoozeKeys.isEmpty()) return emptyList()
    val existingByKey = getAppMetadataByKeysChunked(appMetadataDao, allSnoozeKeys)
    for (chunk in allSnoozeKeys.chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
        appMetadataDao.deleteByKeys(chunk)
    }
    return allSnoozeKeys.mapNotNull { key -> existingByKey[key]?.let { key to it } }
}

internal suspend fun clearSnoozePreferencesInDao(
    conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
    threads: List<InboxThreadSummary>,
    nowMillis: Long,
    timedOnly: Boolean = false,
): List<Pair<String, ConversationNotificationPreferenceEntity?>> {
    val candidateKeysByThread =
        threads.map { thread ->
            PerThreadNotificationChannelManager.candidateThreadKeys(
                threadId = thread.threadId.takeIf { it > 0L },
                sender = thread.senderAddress,
            )
        }
    val allKeys = candidateKeysByThread.flatten().distinct()
    if (allKeys.isEmpty()) return emptyList()
    val existingPrefsByKey =
        conversationNotificationPreferenceDao.getByThreadKeys(allKeys).associateBy { it.threadKey }
    val snapshots = LinkedHashMap<String, ConversationNotificationPreferenceEntity?>()
    val upserts = LinkedHashMap<String, ConversationNotificationPreferenceEntity>()
    for (candidateKeys in candidateKeysByThread) {
        for (candidateKey in candidateKeys) {
            val existingPref = existingPrefsByKey[candidateKey] ?: continue
            val shouldClear =
                if (timedOnly) {
                    existingPref.mutedUntilEpochMillis != null
                } else {
                    existingPref.isMuted ||
                        existingPref.alertLevel.equals(ConversationAlertLevel.MUTED.name, ignoreCase = true) ||
                        existingPref.mutedUntilEpochMillis != null
                }
            if (!shouldClear) continue
            snapshots.putIfAbsent(existingPref.threadKey, existingPref)
            val updatedAlertLevel =
                if (existingPref.alertLevel.equals(ConversationAlertLevel.MUTED.name, ignoreCase = true)) {
                    ConversationAlertLevel.DEFAULT.name
                } else {
                    existingPref.alertLevel
                }
            upserts[existingPref.threadKey] =
                existingPref.copy(
                    alertLevel = updatedAlertLevel,
                    isMuted = false,
                    mutedUntilEpochMillis = null,
                    updatedAtEpochMillis = nowMillis,
                )
        }
    }
    for (chunk in upserts.values.toList().chunked(TRIAGE_BATCH_UPSERT_CHUNK_SIZE)) {
        conversationNotificationPreferenceDao.upsertAll(chunk)
    }
    return snapshots.entries.map { it.key to it.value }
}
