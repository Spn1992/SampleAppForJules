package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.model.MessageProtocol
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

internal data class TrackedProviderMessageMapping(
    val protocol: MessageProtocol,
    val providerMessageId: Long,
    val messageMetaId: Long,
)

/**
 * Thread-safe bidirectional index mapping `providerMessageId <-> messageMetaId` per [MessageProtocol].
 *
 * All mutations execute atomically under a dedicated [ReentrantReadWriteLock] in O(1) amortized time,
 * evicting both stale provider IDs previously mapped to the same `messageMetaId` and stale
 * `messageMetaId` entries previously mapped to a reused `providerMessageId`.
 */
internal class TrackedProviderMessageIndex {
    private class ProtocolMaps {
        val metaByProviderId = HashMap<Long, Long>()
        val providerByMetaId = HashMap<Long, Long>()
    }

    private val lock = ReentrantReadWriteLock()
    private val smsMaps = ProtocolMaps()
    private val mmsMaps = ProtocolMaps()

    fun register(
        protocol: MessageProtocol,
        providerMessageId: Long,
        messageMetaId: Long,
    ) {
        lock.write {
            registerLocked(mapsFor(protocol), providerMessageId, messageMetaId)
        }
    }

    fun registerAll(mappings: Collection<TrackedProviderMessageMapping>) {
        if (mappings.isEmpty()) return
        lock.write {
            for (mapping in mappings) {
                registerLocked(
                    maps = mapsFor(mapping.protocol),
                    providerMessageId = mapping.providerMessageId,
                    messageMetaId = mapping.messageMetaId,
                )
            }
        }
    }

    fun getMessageMetaId(
        protocol: MessageProtocol,
        providerMessageId: Long,
    ): Long? = lock.read { mapsFor(protocol).metaByProviderId[providerMessageId] }

    fun getProviderMessageId(
        protocol: MessageProtocol,
        messageMetaId: Long,
    ): Long? = lock.read { mapsFor(protocol).providerByMetaId[messageMetaId] }

    fun containsProviderId(
        protocol: MessageProtocol,
        providerMessageId: Long,
    ): Boolean = lock.read { mapsFor(protocol).metaByProviderId.containsKey(providerMessageId) }

    fun removeByProviderId(
        protocol: MessageProtocol,
        providerMessageId: Long,
    ): Long? =
        lock.write {
            val maps = mapsFor(protocol)
            val removedMetaId = maps.metaByProviderId.remove(providerMessageId)
            if (removedMetaId != null && maps.providerByMetaId[removedMetaId] == providerMessageId) {
                maps.providerByMetaId.remove(removedMetaId)
            }
            removedMetaId
        }

    fun size(protocol: MessageProtocol): Int = lock.read { mapsFor(protocol).metaByProviderId.size }

    fun snapshotProviderIds(protocol: MessageProtocol): List<Long> =
        lock.read {
            ArrayList(mapsFor(protocol).metaByProviderId.keys)
        }

    private fun registerLocked(
        maps: ProtocolMaps,
        providerMessageId: Long,
        messageMetaId: Long,
    ) {
        val previousProviderId = maps.providerByMetaId[messageMetaId]
        if (previousProviderId != null && previousProviderId != providerMessageId) {
            maps.metaByProviderId.remove(previousProviderId)
        }
        val previousMetaId = maps.metaByProviderId[providerMessageId]
        if (previousMetaId != null && previousMetaId != messageMetaId) {
            maps.providerByMetaId.remove(previousMetaId)
        }
        maps.metaByProviderId[providerMessageId] = messageMetaId
        maps.providerByMetaId[messageMetaId] = providerMessageId
    }

    private fun mapsFor(protocol: MessageProtocol): ProtocolMaps =
        when (protocol) {
            MessageProtocol.SMS -> smsMaps
            MessageProtocol.MMS -> mmsMaps
        }
}
