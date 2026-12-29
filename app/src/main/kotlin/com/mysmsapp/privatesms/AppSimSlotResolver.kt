package com.mysmsapp.privatesms

import androidx.compose.runtime.Immutable
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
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

@Immutable
internal data class AppSimTintPalette(
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val subscriptionTints: Map<Int, Int> = emptyMap(),
)

internal fun threadMatchesSimFilter(
    thread: InboxThreadSummary,
    selectedSimSubscriptionId: Int?,
    availableSims: List<ActiveSimSlot>,
): Boolean {
    if (selectedSimSubscriptionId == null) return true
    val selectedSim = availableSims.firstOrNull { it.subscriptionId == selectedSimSubscriptionId } ?: return false
    return threadMatchesSelectedSim(thread = thread, selectedSim = selectedSim)
}

internal fun filterThreadsBySim(
    threads: List<InboxThreadSummary>,
    selectedSimSubscriptionId: Int?,
    availableSims: List<ActiveSimSlot>,
): List<InboxThreadSummary> {
    if (selectedSimSubscriptionId == null || threads.isEmpty()) return threads
    val selectedSim = availableSims.firstOrNull { it.subscriptionId == selectedSimSubscriptionId } ?: return emptyList()
    return threads.filter { thread -> threadMatchesSelectedSim(thread = thread, selectedSim = selectedSim) }
}

private fun threadMatchesSelectedSim(
    thread: InboxThreadSummary,
    selectedSim: ActiveSimSlot,
): Boolean {
    val label = thread.simBadgeLabel?.trim().orEmpty()
    if (label.isEmpty()) return false
    if (label.equals(selectedSim.chipLabel, ignoreCase = true)) return true
    val parsedSlotNumber = SimColorResolver.parseSimSlotNumber(label)
    return parsedSlotNumber != null && parsedSlotNumber == selectedSim.slotNumber
}
