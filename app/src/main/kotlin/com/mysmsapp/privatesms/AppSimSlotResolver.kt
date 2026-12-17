package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SubscriptionIdExtractor

/**
 * App-module helper for resolving active SIM physical slot numbers (`simSlotIndex + 1`) and
 * user-facing SIM badge labels strictly from [ActiveSimProvider] / `SubscriptionManager` metadata.
 *
 * Never uses `formatSimBadgeLabel(subId)` or `subscriptionId % 2` heuristics, and gracefully
 * returns `null` when `READ_PHONE_STATE` is denied or the SIM is removed/inactive.
 */
object AppSimSlotResolver {
    fun buildActiveSimSlotMap(activeSimProvider: ActiveSimProvider): Map<Int, ActiveSimSlot> = activeSimProvider.buildActiveSimSlotMap()

    fun resolveSimSlotNumber(
        subscriptionId: Int,
        activeSimProvider: ActiveSimProvider,
    ): Int? = activeSimProvider.resolveSimSlotNumber(subscriptionId)

    fun resolveSimSlotNumber(
        subscriptionId: Int,
        activeSimSlotMap: Map<Int, ActiveSimSlot>,
    ): Int? = activeSimSlotMap[subscriptionId]?.slotNumber

    fun resolveSimBadgeLabel(
        subscriptionId: Int,
        activeSimProvider: ActiveSimProvider,
        includeCarrier: Boolean = false,
    ): String? =
        activeSimProvider.resolveSimBadgeLabel(
            subscriptionId = subscriptionId,
            includeCarrier = includeCarrier,
        )

    fun resolveSimBadgeLabel(
        subscriptionId: Int,
        activeSimSlotMap: Map<Int, ActiveSimSlot>,
        includeCarrier: Boolean = false,
    ): String? =
        SubscriptionIdExtractor.resolveActiveSimBadgeLabel(
            subId = subscriptionId,
            activeSims = activeSimSlotMap.values,
            includeCarrier = includeCarrier,
        )
}
