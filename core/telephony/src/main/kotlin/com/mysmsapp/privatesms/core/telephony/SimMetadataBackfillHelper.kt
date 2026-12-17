package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState

/**
 * Resolves subscription IDs and active SIM slots for imported and pre-existing messages.
 */
internal class SimMetadataBackfillHelper(
    private val dao: VaultTrashDao,
    private val providerGateway: TelephonyProviderGateway,
    private val activeSimProvider: ActiveSimProvider,
    private val clockMillis: () -> Long,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) {
    suspend fun backfillMissingMetadata(): Int {
        val candidates =
            dao
                .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .filter { it.providerMessageId != null && (it.subscriptionId == null || it.simSlot == null) }
        if (candidates.isEmpty()) return 0

        val slotBySubId = activeSimSlotMap()
        val now = clockMillis()
        var updatedCount = 0

        for (chunk in candidates.chunked(BACKFILL_CHUNK_SIZE)) {
            val smsSubById = loadMissingSubIdsForChunk(chunk, MessageProtocol.SMS)
            val mmsSubById = loadMissingSubIdsForChunk(chunk, MessageProtocol.MMS)
            val pendingUpdates = ArrayList<MessageMetaEntity>(chunk.size)
            for (meta in chunk) {
                buildUpdatedMeta(meta, smsSubById, mmsSubById, slotBySubId, now)?.let {
                    pendingUpdates += it
                }
            }
            if (pendingUpdates.isNotEmpty()) {
                runInTransaction {
                    for (updatedMeta in pendingUpdates) {
                        dao.updateMessageMeta(updatedMeta)
                    }
                }
                updatedCount += pendingUpdates.size
            }
        }
        return updatedCount
    }

    fun activeSimSlotMap(): Map<Int, Int> =
        activeSimProvider
            .getActiveSims()
            .associate { it.subscriptionId to it.slotNumber }

    fun resolveSimMetadata(
        rawSubId: Int,
        slotBySubId: Map<Int, Int> = activeSimSlotMap(),
    ): Pair<Int?, Int?> {
        val validSubId = rawSubId.takeIf { it >= 0 }
        val resolvedSlot = validSubId?.let { slotBySubId[it] }
        return validSubId to resolvedSlot
    }

    fun mergeSimMetadata(
        meta: MessageMetaEntity,
        rawSubId: Int,
        slotBySubId: Map<Int, Int>,
    ): Pair<Int?, Int?> {
        val (resolvedSubId, resolvedSlot) = resolveSimMetadata(rawSubId, slotBySubId)
        val nextSubId = meta.subscriptionId ?: resolvedSubId
        val nextSlot = meta.simSlot ?: nextSubId?.let { slotBySubId[it] } ?: resolvedSlot
        return nextSubId to nextSlot
    }

    private fun loadMissingSubIdsForChunk(
        chunk: List<MessageMetaEntity>,
        protocol: MessageProtocol,
    ): Map<Long, Int> {
        val missingIds =
            chunk.mapNotNull { meta ->
                if (meta.protocol == protocol && meta.subscriptionId == null) {
                    meta.providerMessageId
                } else {
                    null
                }
            }
        if (missingIds.isEmpty()) return emptyMap()
        val metadata =
            when (protocol) {
                MessageProtocol.SMS -> providerGateway.listSmsMetadataByIds(missingIds)
                MessageProtocol.MMS -> providerGateway.listMmsMetadataByIds(missingIds)
            }
        return metadata.associate { it.providerId to it.subId }
    }

    private fun buildUpdatedMeta(
        meta: MessageMetaEntity,
        smsSubById: Map<Long, Int>,
        mmsSubById: Map<Long, Int>,
        slotBySubId: Map<Int, Int>,
        now: Long,
    ): MessageMetaEntity? {
        val pid = meta.providerMessageId ?: return null
        val rawSubId =
            when (meta.protocol) {
                MessageProtocol.SMS -> smsSubById[pid] ?: -1
                MessageProtocol.MMS -> mmsSubById[pid] ?: -1
            }
        val (nextSubId, nextSlot) = mergeSimMetadata(meta, rawSubId, slotBySubId)
        if (nextSubId == meta.subscriptionId && nextSlot == meta.simSlot) return null
        return meta.copy(
            subscriptionId = nextSubId,
            simSlot = nextSlot,
            updatedAtMillis = now,
        )
    }

    companion object {
        internal const val BACKFILL_CHUNK_SIZE = 200
    }
}
