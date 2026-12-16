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
) {
    suspend fun backfillMissingMetadata(): Int {
        val candidates =
            dao
                .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .filter { it.providerMessageId != null && (it.subscriptionId == null || it.simSlot == null) }
        if (candidates.isEmpty()) return 0

        val slotBySubId = activeSimSlotMap()
        val smsSubById = loadMissingSubIds(candidates, MessageProtocol.SMS)
        val mmsSubById = loadMissingSubIds(candidates, MessageProtocol.MMS)
        val now = clockMillis()
        var updatedCount = 0
        for (meta in candidates) {
            if (backfillSingleMeta(meta, smsSubById, mmsSubById, slotBySubId, now)) {
                updatedCount += 1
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

    private suspend fun loadMissingSubIds(
        candidates: List<MessageMetaEntity>,
        protocol: MessageProtocol,
    ): Map<Long, Int> {
        val needed = candidates.any { it.protocol == protocol && it.subscriptionId == null }
        if (!needed) return emptyMap()
        val metadata =
            when (protocol) {
                MessageProtocol.SMS -> providerGateway.listSmsMetadata()
                MessageProtocol.MMS -> providerGateway.listMmsMetadata()
            }
        return metadata.associate { it.providerId to it.subId }
    }

    private suspend fun backfillSingleMeta(
        meta: MessageMetaEntity,
        smsSubById: Map<Long, Int>,
        mmsSubById: Map<Long, Int>,
        slotBySubId: Map<Int, Int>,
        now: Long,
    ): Boolean {
        val pid = meta.providerMessageId ?: return false
        val rawSubId =
            when (meta.protocol) {
                MessageProtocol.SMS -> smsSubById[pid] ?: -1
                MessageProtocol.MMS -> mmsSubById[pid] ?: -1
            }
        val (nextSubId, nextSlot) = mergeSimMetadata(meta, rawSubId, slotBySubId)
        if (nextSubId == meta.subscriptionId && nextSlot == meta.simSlot) return false
        dao.updateMessageMeta(
            meta.copy(
                subscriptionId = nextSubId,
                simSlot = nextSlot,
                updatedAtMillis = now,
            ),
        )
        return true
    }
}
