package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import java.util.Locale

internal data class CanonicalProviderMessageKey(
    val protocol: MessageProtocol,
    val providerId: Long,
)

internal suspend fun resolveVaultTrashMetasWithReconciliation(
    smsIds: List<String>,
    vaultTrashDao: VaultTrashDao?,
    reconcileProviderUri: (suspend (String) -> Unit)?,
): Map<String, MessageMetaEntity> {
    val trashDao = vaultTrashDao ?: return emptyMap()
    val parsedEntries =
        smsIds.mapNotNull { smsId ->
            parseCanonicalProviderMessageId(smsId)?.let { key -> smsId to key }
        }
    if (parsedEntries.isEmpty()) return emptyMap()

    val metaByKey = LinkedHashMap<CanonicalProviderMessageKey, MessageMetaEntity>()
    val allProviderIdsByProtocol = groupCanonicalKeysByProtocol(parsedEntries.map { it.second })
    queryAndIndexVaultTrashMetas(allProviderIdsByProtocol, trashDao, metaByKey)

    val missingKeys =
        parsedEntries
            .map { it.second }
            .distinct()
            .filterNot { it in metaByKey }
    if (missingKeys.isNotEmpty() && reconcileProviderUri != null) {
        reconcileMissingProviderKeys(missingKeys, reconcileProviderUri)
        val missingByProtocol = groupCanonicalKeysByProtocol(missingKeys)
        queryAndIndexVaultTrashMetas(missingByProtocol, trashDao, metaByKey)
    }

    val resolved = LinkedHashMap<String, MessageMetaEntity>(parsedEntries.size)
    for ((smsId, key) in parsedEntries) {
        metaByKey[key]?.let { meta -> resolved[smsId] = meta }
    }
    return resolved
}

private suspend fun reconcileMissingProviderKeys(
    missingKeys: List<CanonicalProviderMessageKey>,
    reconcileProviderUri: suspend (String) -> Unit,
) {
    for (key in missingKeys) {
        val canonicalUri = buildCanonicalProviderMessageUri(key.protocol, key.providerId) ?: continue
        reconcileProviderUri(canonicalUri)
    }
}

private suspend fun queryAndIndexVaultTrashMetas(
    providerIdsByProtocol: Map<MessageProtocol, List<Long>>,
    trashDao: VaultTrashDao,
    destination: MutableMap<CanonicalProviderMessageKey, MessageMetaEntity>,
) {
    val missingForTombstones = queryDirectProviderMetas(providerIdsByProtocol, trashDao, destination)
    if (missingForTombstones.isNotEmpty()) {
        queryTombstoneLinkedMetas(missingForTombstones, trashDao, destination)
    }
}

private suspend fun queryDirectProviderMetas(
    providerIdsByProtocol: Map<MessageProtocol, List<Long>>,
    trashDao: VaultTrashDao,
    destination: MutableMap<CanonicalProviderMessageKey, MessageMetaEntity>,
): Map<MessageProtocol, List<Long>> {
    val missingForTombstones = LinkedHashMap<MessageProtocol, MutableList<Long>>()
    for ((protocol, providerIds) in providerIdsByProtocol) {
        if (providerIds.isEmpty()) continue
        indexProviderMetas(trashDao.findByProviderMessages(protocol, providerIds), destination)
        for (providerId in providerIds) {
            val key = CanonicalProviderMessageKey(protocol = protocol, providerId = providerId)
            if (key !in destination) {
                missingForTombstones.getOrPut(protocol) { ArrayList() }.add(providerId)
            }
        }
    }
    return missingForTombstones
}

private fun indexProviderMetas(
    metas: List<MessageMetaEntity>,
    destination: MutableMap<CanonicalProviderMessageKey, MessageMetaEntity>,
) {
    for (meta in metas) {
        val providerId = meta.providerMessageId ?: continue
        val key = CanonicalProviderMessageKey(protocol = meta.protocol, providerId = providerId)
        val existing = destination[key]
        if (existing == null || meta.storageState == MessageStorageState.PROVIDER_BACKED) {
            destination[key] = meta
        }
    }
}

private suspend fun queryTombstoneLinkedMetas(
    missingForTombstones: Map<MessageProtocol, List<Long>>,
    trashDao: VaultTrashDao,
    destination: MutableMap<CanonicalProviderMessageKey, MessageMetaEntity>,
) {
    val metaIdByKey = LinkedHashMap<CanonicalProviderMessageKey, Long>()
    for ((protocol, providerIds) in missingForTombstones) {
        for (tombstone in trashDao.findTombstonesByProviderIds(protocol, providerIds)) {
            val providerId = tombstone.suppressedProviderId ?: continue
            val key = CanonicalProviderMessageKey(protocol = tombstone.protocol, providerId = providerId)
            metaIdByKey.putIfAbsent(key, tombstone.messageMetaId)
        }
    }
    if (metaIdByKey.isEmpty()) return

    val metasById =
        trashDao
            .getMessageMetasByIds(metaIdByKey.values.distinct())
            .associateBy { it.messageMetaId }
    for ((key, metaId) in metaIdByKey) {
        metasById[metaId]?.let { meta -> destination.putIfAbsent(key, meta) }
    }
}

internal fun parseCanonicalProviderMessageId(smsId: String): CanonicalProviderMessageKey? {
    val trimmed = smsId.trim()
    val colonIndex = trimmed.indexOf(':')
    if (colonIndex <= 0 || colonIndex >= trimmed.lastIndex) return null
    val prefix = trimmed.substring(0, colonIndex).lowercase(Locale.ROOT)
    val protocol =
        when (prefix) {
            "sms" -> MessageProtocol.SMS
            "mms" -> MessageProtocol.MMS
            else -> return null
        }
    val providerId = trimmed.substring(colonIndex + 1).toLongOrNull() ?: return null
    return CanonicalProviderMessageKey(protocol = protocol, providerId = providerId)
}

private fun groupCanonicalKeysByProtocol(keys: List<CanonicalProviderMessageKey>): Map<MessageProtocol, List<Long>> {
    val grouped = LinkedHashMap<MessageProtocol, LinkedHashSet<Long>>()
    for (key in keys) {
        grouped.getOrPut(key.protocol) { LinkedHashSet() }.add(key.providerId)
    }
    return grouped.mapValues { (_, ids) -> ids.toList() }
}

private fun buildCanonicalProviderMessageUri(
    protocol: MessageProtocol,
    providerId: Long,
): String? {
    if (providerId <= 0L) return null
    return when (protocol) {
        MessageProtocol.SMS -> "content://sms/$providerId"
        MessageProtocol.MMS -> "content://mms/$providerId"
    }
}
