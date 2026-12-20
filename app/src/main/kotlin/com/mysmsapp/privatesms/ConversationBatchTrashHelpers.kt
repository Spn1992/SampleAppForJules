package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.Deferred

/**
 * Batch-resolves `TRASH_OWNED` [MessageMetaEntity.messageMetaId]s to restore when Undo is tapped
 * after deleting one or more messages. Awaits any in-flight delete [Deferred]s first, then
 * batch-resolves remaining canonical IDs via [VaultTrashDao.findTombstonesByProviderIds] and
 * [VaultTrashDao.getMessageMetasByIds] instead of executing N+1 per-message Room queries.
 */
internal suspend fun resolveBatchTrashedMetaIdsForUndo(
    messageIds: Collection<String>,
    inFlightTrashDeferreds: Map<String, Deferred<List<Long>>>,
    vaultTrashDao: VaultTrashDao,
): List<Long> {
    if (messageIds.isEmpty()) return emptyList()
    val resolvedMetaIds = LinkedHashSet<Long>()
    val remainingMessageIds = ArrayList<String>()
    for (messageId in messageIds.distinct()) {
        val movedIds =
            inFlightTrashDeferreds[messageId]?.let { deferred ->
                runCatching { deferred.await() }.getOrDefault(emptyList())
            }
        if (!movedIds.isNullOrEmpty()) {
            resolvedMetaIds.addAll(movedIds)
        } else {
            remainingMessageIds.add(messageId)
        }
    }
    if (remainingMessageIds.isNotEmpty()) {
        resolvedMetaIds.addAll(resolveTrashedMetaIdsFromTombstones(remainingMessageIds, vaultTrashDao))
    }
    return resolvedMetaIds.toList()
}

private suspend fun resolveTrashedMetaIdsFromTombstones(
    messageIds: List<String>,
    vaultTrashDao: VaultTrashDao,
): List<Long> {
    val providerIdsByProtocol = groupCanonicalMessageIdsByProtocol(messageIds)
    val tombstoneMetaIds = LinkedHashSet<Long>()
    for ((protocol, providerIds) in providerIdsByProtocol) {
        vaultTrashDao
            .findTombstonesByProviderIds(protocol, providerIds.toList())
            .mapTo(tombstoneMetaIds) { it.messageMetaId }
    }
    if (tombstoneMetaIds.isEmpty()) return emptyList()
    return vaultTrashDao
        .getMessageMetasByIds(tombstoneMetaIds.toList())
        .filter { it.storageState == MessageStorageState.TRASH_OWNED }
        .map { it.messageMetaId }
}

/**
 * Resolves `PROVIDER_BACKED` [MessageMetaEntity.messageMetaId] values for a batch of canonical
 * provider message IDs so bulk delete in a conversation can execute a single batched
 * `VaultTrashStateMachine.moveToTrash(metaIds)` transition and a single inbox refresh rather than
 * N+1 individual transitions and refreshes.
 */
internal suspend fun resolveBatchMessageMetaIdsForTrash(
    messageIds: Collection<String>,
    vaultTrashDao: VaultTrashDao,
    reconcileSingleUri: suspend (String) -> Unit,
): Map<String, Long> {
    val parsedEntries = parseDistinctCanonicalEntries(messageIds)
    if (parsedEntries.isEmpty()) return emptyMap()

    val metaByKey = LinkedHashMap<Pair<MessageProtocol, Long>, MessageMetaEntity>()
    val providerIdsByProtocol = groupEntriesByProtocol(parsedEntries)
    queryAndIndexProviderMetas(providerIdsByProtocol, vaultTrashDao, metaByKey)

    val missingByProtocol = collectMissingProviderIdsByProtocol(parsedEntries, metaByKey)
    if (missingByProtocol.isNotEmpty()) {
        reconcileMissingProviderUris(missingByProtocol, reconcileSingleUri)
        queryAndIndexProviderMetas(missingByProtocol, vaultTrashDao, metaByKey)
    }

    return buildProviderBackedMetaIdMap(parsedEntries, metaByKey)
}

private fun parseDistinctCanonicalEntries(messageIds: Collection<String>): List<Triple<String, MessageProtocol, Long>> =
    messageIds.distinct().mapNotNull { messageId ->
        parseCanonicalProviderMessageId(messageId)?.let { (protocol, providerId) ->
            Triple(messageId, protocol, providerId)
        }
    }

private fun groupCanonicalMessageIdsByProtocol(messageIds: Collection<String>): Map<MessageProtocol, LinkedHashSet<Long>> {
    val grouped = LinkedHashMap<MessageProtocol, LinkedHashSet<Long>>()
    for (messageId in messageIds) {
        val (protocol, providerId) = parseCanonicalProviderMessageId(messageId) ?: continue
        grouped.getOrPut(protocol) { LinkedHashSet() }.add(providerId)
    }
    return grouped
}

private fun groupEntriesByProtocol(entries: List<Triple<String, MessageProtocol, Long>>): Map<MessageProtocol, LinkedHashSet<Long>> {
    val grouped = LinkedHashMap<MessageProtocol, LinkedHashSet<Long>>()
    for ((_, protocol, providerId) in entries) {
        grouped.getOrPut(protocol) { LinkedHashSet() }.add(providerId)
    }
    return grouped
}

private suspend fun queryAndIndexProviderMetas(
    providerIdsByProtocol: Map<MessageProtocol, Set<Long>>,
    vaultTrashDao: VaultTrashDao,
    destination: MutableMap<Pair<MessageProtocol, Long>, MessageMetaEntity>,
) {
    for ((protocol, providerIds) in providerIdsByProtocol) {
        val metas = vaultTrashDao.findByProviderMessages(protocol, providerIds.toList())
        for (meta in metas) {
            val providerId = meta.providerMessageId ?: continue
            val key = meta.protocol to providerId
            val existing = destination[key]
            if (existing == null || meta.storageState == MessageStorageState.PROVIDER_BACKED) {
                destination[key] = meta
            }
        }
    }
}

private fun collectMissingProviderIdsByProtocol(
    entries: List<Triple<String, MessageProtocol, Long>>,
    metaByKey: Map<Pair<MessageProtocol, Long>, MessageMetaEntity>,
): Map<MessageProtocol, LinkedHashSet<Long>> {
    val missing = LinkedHashMap<MessageProtocol, LinkedHashSet<Long>>()
    for ((_, protocol, providerId) in entries) {
        if ((protocol to providerId) !in metaByKey) {
            missing.getOrPut(protocol) { LinkedHashSet() }.add(providerId)
        }
    }
    return missing
}

private suspend fun reconcileMissingProviderUris(
    missingByProtocol: Map<MessageProtocol, Set<Long>>,
    reconcileSingleUri: suspend (String) -> Unit,
) {
    for ((protocol, missingIds) in missingByProtocol) {
        for (providerId in missingIds) {
            val canonicalUri = buildCanonicalProviderMessageUri(protocol, providerId) ?: continue
            runCatching { reconcileSingleUri(canonicalUri) }
        }
    }
}

private fun buildProviderBackedMetaIdMap(
    entries: List<Triple<String, MessageProtocol, Long>>,
    metaByKey: Map<Pair<MessageProtocol, Long>, MessageMetaEntity>,
): Map<String, Long> {
    val resolved = LinkedHashMap<String, Long>(entries.size)
    for ((messageId, protocol, providerId) in entries) {
        val metaId =
            metaByKey[protocol to providerId]
                ?.takeIf { it.storageState == MessageStorageState.PROVIDER_BACKED }
                ?.messageMetaId
        if (metaId != null) {
            resolved[messageId] = metaId
        }
    }
    return resolved
}
