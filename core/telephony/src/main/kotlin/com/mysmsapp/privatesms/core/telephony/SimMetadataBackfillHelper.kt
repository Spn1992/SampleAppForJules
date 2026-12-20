package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.database.MessageMetaEntity

/**
 * Resolves subscription IDs and active SIM slots for imported and pre-existing messages.
 */
internal class SimMetadataBackfillHelper(
    private val activeSimProvider: ActiveSimProvider,
) {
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
}
