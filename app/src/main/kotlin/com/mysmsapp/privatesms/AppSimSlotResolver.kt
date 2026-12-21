package com.mysmsapp.privatesms

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorOption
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

/**
 * Resolves accessible per-SIM color accents for the app inbox host from Android's
 * `SubscriptionInfo.iconTint` / [ActiveSimSlot.iconTintArgb] via `:core:telephony`'s
 * [ActiveSimProvider] and `:core:designsystem`'s [SimColorResolver], guaranteeing WCAG 2.2 AA
 * text (>= 4.5:1) and border (>= 3.0:1) contrast across Light, Dark, and AMOLED themes and
 * disambiguating colliding OEM tints identically to `feature/inbox`'s `InboxSimColorResolver`.
 */
internal object AppSimColorResolver {
    private val defaultLightSurface = Color(0xFFFCFBF8)
    private val defaultDarkSurface = Color(0xFF121413)

    fun readSubscriptionTintMap(context: Context): Map<Int, Int> = ActiveSimProvider.readSubscriptionTintMap(context)

    fun toSelectorOptions(
        availableSims: List<ActiveSimSlot>,
        subscriptionTints: Map<Int, Int> = emptyMap(),
    ): List<SimSelectorOption> =
        availableSims.map { sim ->
            SimSelectorOption(
                subscriptionId = sim.subscriptionId,
                chipLabel = sim.chipLabel,
                iconTint =
                    SimColorResolver.resolveGuardedIconTint(
                        subscriptionId = sim.subscriptionId,
                        subscriptionTints = subscriptionTints,
                        fallbackIconTint = sim.iconTintArgb,
                    ),
                slotIndex = sim.simSlotIndex,
            )
        }

    fun resolveColorsForSim(
        sim: ActiveSimSlot,
        subscriptionTints: Map<Int, Int> = emptyMap(),
        isDarkTheme: Boolean = false,
        surfaceColor: Color = if (isDarkTheme) defaultDarkSurface else defaultLightSurface,
    ): SimChipColors =
        SimColorResolver.resolveColors(
            iconTint =
                SimColorResolver.resolveGuardedIconTint(
                    subscriptionId = sim.subscriptionId,
                    subscriptionTints = subscriptionTints,
                    fallbackIconTint = sim.iconTintArgb,
                ),
            slotIndex = sim.simSlotIndex,
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
        )

    fun resolveColorsForSims(
        availableSims: List<ActiveSimSlot>,
        subscriptionTints: Map<Int, Int> = emptyMap(),
        isDarkTheme: Boolean = false,
        surfaceColor: Color = if (isDarkTheme) defaultDarkSurface else defaultLightSurface,
    ): Map<Int, SimChipColors> {
        if (availableSims.isEmpty()) return emptyMap()
        return SimColorResolver.resolveColorsForOptions(
            options = toSelectorOptions(availableSims, subscriptionTints),
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
        )
    }

    fun resolveColorsForSimBadgeLabel(
        simBadgeLabel: String?,
        availableSims: List<ActiveSimSlot> = emptyList(),
        subscriptionTints: Map<Int, Int> = emptyMap(),
        isDarkTheme: Boolean = false,
        surfaceColor: Color = if (isDarkTheme) defaultDarkSurface else defaultLightSurface,
    ): SimChipColors? =
        SimColorResolver.resolveColorsForBadgeLabel(
            simBadgeLabel = simBadgeLabel,
            options = toSelectorOptions(availableSims, subscriptionTints),
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
        )

    fun threadMatchesSimFilter(
        thread: InboxThreadSummary,
        selectedSimSubscriptionId: Int?,
        availableSims: List<ActiveSimSlot>,
    ): Boolean {
        if (selectedSimSubscriptionId == null) return true
        val selectedSim = availableSims.firstOrNull { it.subscriptionId == selectedSimSubscriptionId } ?: return false
        val label = thread.simBadgeLabel?.trim().orEmpty()
        if (label.isEmpty()) return false
        if (label.equals(selectedSim.chipLabel, ignoreCase = true)) return true
        val parsedSlotNumber = SimColorResolver.parseSimSlotNumber(label)
        return parsedSlotNumber != null && parsedSlotNumber == selectedSim.slotNumber
    }
}
