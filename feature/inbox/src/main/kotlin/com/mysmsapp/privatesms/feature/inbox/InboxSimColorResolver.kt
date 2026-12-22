package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import androidx.compose.ui.graphics.Color
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorOption
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

/**
 * Resolves accessible per-SIM color accents from Android's `SubscriptionInfo.iconTint` /
 * [ActiveSimSlot.iconTintArgb] via `:core:telephony`'s [ActiveSimProvider] and
 * `:core:designsystem`'s [SimColorResolver], guaranteeing WCAG 2.2 AA contrast across light and
 * dark themes and disambiguating colliding OEM tints.
 */
object InboxSimColorResolver {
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
        surfaceColor: Color,
        isDarkTheme: Boolean = false,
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
        surfaceColor: Color,
        isDarkTheme: Boolean,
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
        surfaceColor: Color,
        isDarkTheme: Boolean = false,
    ): SimChipColors? =
        SimColorResolver.resolveColorsForBadgeLabel(
            simBadgeLabel = simBadgeLabel,
            options = toSelectorOptions(availableSims, subscriptionTints),
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
        )

    internal fun resolveBubbleSimColors(
        simLabel: String?,
        simIconTint: Int? = null,
        simSlotIndex: Int? = null,
        surfaceColor: Color,
        isDarkTheme: Boolean,
    ): SimChipColors? {
        val trimmedLabel = simLabel?.trim().orEmpty()
        if (trimmedLabel.isEmpty()) return null
        val effectiveSlotIndex = simSlotIndex ?: SimColorResolver.parseSimSlotIndex(trimmedLabel)
        val guardedTint = simIconTint?.takeIf { it != 0 }
        if (guardedTint == null && effectiveSlotIndex == null) return null
        return SimColorResolver.resolveColors(
            iconTint = guardedTint,
            slotIndex = effectiveSlotIndex,
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
        )
    }

    internal fun resolveContrastTextColor(
        simColors: SimChipColors?,
        bubbleContainerColor: Color,
        fallback: Color,
    ): Color {
        if (simColors == null) return fallback
        return SimColorResolver.ensureContrast(
            foreground = simColors.contentColor,
            background = bubbleContainerColor,
            minContrastRatio = SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
            fallback = fallback,
        )
    }

    internal fun parseSimSlotIndex(simLabel: String): Int? = SimColorResolver.parseSimSlotIndex(simLabel)
}
