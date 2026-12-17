package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.ProviderBackedSimBackfillProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol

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
    private data class PendingSimMetadataUpdate(
        val messageMetaId: Long,
        val subscriptionId: Int?,
        val simSlot: Int?,
    )

    suspend fun backfillMissingMetadata(): Int {
        var slotBySubId: Map<Int, Int>? = null
        var now: Long? = null
        var updatedCount = 0
        var afterId = 0L

        while (true) {
            val page =
                dao.getProviderBackedMissingSimMetadataPage(
                    afterMessageMetaId = afterId,
                    limit = BACKFILL_CHUNK_SIZE,
                )
            if (page.isEmpty()) break

            val resolvedSlotMap = slotBySubId ?: activeSimSlotMap().also { slotBySubId = it }
            val timestamp = now ?: clockMillis().also { now = it }
            updatedCount += applyBackfillPage(page, resolvedSlotMap, timestamp)

            val lastId = page.last().messageMetaId
            if (page.size < BACKFILL_CHUNK_SIZE || lastId <= afterId) break
            afterId = lastId
        }
        return updatedCount
    }

    private suspend fun applyBackfillPage(
        page: List<ProviderBackedSimBackfillProjection>,
        slotBySubId: Map<Int, Int>,
        timestamp: Long,
    ): Int {
        val smsSubById = loadMissingSubIdsForChunk(page, MessageProtocol.SMS)
        val mmsSubById = loadMissingSubIdsForChunk(page, MessageProtocol.MMS)
        val pendingUpdates =
            page.mapNotNull { row ->
                buildPendingUpdate(row, smsSubById, mmsSubById, slotBySubId)
            }
        if (pendingUpdates.isEmpty()) return 0

        var updatedCount = 0
        runInTransaction {
            for (update in pendingUpdates) {
                val rowsAffected =
                    dao.updateProviderBackedSimMetadata(
                        messageMetaId = update.messageMetaId,
                        subscriptionId = update.subscriptionId,
                        simSlot = update.simSlot,
                        updatedAtMillis = timestamp,
                    )
                if (rowsAffected > 0) {
                    updatedCount += 1
                }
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
    ): Pair<Int?, Int?> =
        mergeSimMetadata(
            existingSubId = meta.subscriptionId,
            existingSimSlot = meta.simSlot,
            rawSubId = rawSubId,
            slotBySubId = slotBySubId,
        )

    private fun mergeSimMetadata(
        existingSubId: Int?,
        existingSimSlot: Int?,
        rawSubId: Int,
        slotBySubId: Map<Int, Int>,
    ): Pair<Int?, Int?> {
        val (resolvedSubId, resolvedSlot) = resolveSimMetadata(rawSubId, slotBySubId)
        val nextSubId = existingSubId ?: resolvedSubId
        val nextSlot = existingSimSlot ?: nextSubId?.let { slotBySubId[it] } ?: resolvedSlot
        return nextSubId to nextSlot
    }

    private fun loadMissingSubIdsForChunk(
        chunk: List<ProviderBackedSimBackfillProjection>,
        protocol: MessageProtocol,
    ): Map<Long, Int> {
        val missingIds =
            chunk.mapNotNull { row ->
                if (row.protocol == protocol && row.subscriptionId == null) {
                    row.providerMessageId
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

    private fun buildPendingUpdate(
        row: ProviderBackedSimBackfillProjection,
        smsSubById: Map<Long, Int>,
        mmsSubById: Map<Long, Int>,
        slotBySubId: Map<Int, Int>,
    ): PendingSimMetadataUpdate? {
        val rawSubId =
            when (row.protocol) {
                MessageProtocol.SMS -> smsSubById[row.providerMessageId] ?: -1
                MessageProtocol.MMS -> mmsSubById[row.providerMessageId] ?: -1
            }
        val (nextSubId, nextSlot) =
            mergeSimMetadata(
                existingSubId = row.subscriptionId,
                existingSimSlot = row.simSlot,
                rawSubId = rawSubId,
                slotBySubId = slotBySubId,
            )
        if (nextSubId == row.subscriptionId && nextSlot == row.simSlot) return null
        return PendingSimMetadataUpdate(
            messageMetaId = row.messageMetaId,
            subscriptionId = nextSubId,
            simSlot = nextSlot,
        )
    }

    companion object {
        internal const val BACKFILL_CHUNK_SIZE = 200
    }
}
