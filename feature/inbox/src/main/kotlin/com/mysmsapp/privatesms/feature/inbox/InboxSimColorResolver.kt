package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorOption
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

internal data class SimBadgeColors(
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color,
)

/**
 * Resolves accessible per-SIM color accents from Android's `SubscriptionInfo.iconTint` /
 * [ActiveSimSlot.iconTintArgb] via `:core:designsystem`'s [SimColorResolver], guaranteeing
 * WCAG 2.2 AA contrast across light and dark themes and disambiguating colliding OEM tints.
 */
internal object InboxSimColorResolver {
    private val simSlotNumberRegex = Regex("""(?i)^SIM\s+(\d+)\b""")
    private val defaultLightSurface = Color(0xFFFCFBF8)
    private val defaultDarkSurface = Color(0xFF121413)

    @SuppressLint("MissingPermission")
    fun readSubscriptionTintMap(context: Context): Map<Int, Int> {
        val hasPermission =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return emptyMap()
        return runCatching {
            val manager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyMap()
            val list = manager.activeSubscriptionInfoList.orEmpty()
            val result = LinkedHashMap<Int, Int>(list.size)
            for (info in list) {
                if (info.subscriptionId >= 0 && info.iconTint != 0) {
                    result[info.subscriptionId] = info.iconTint
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    fun resolveColorsForSim(
        sim: ActiveSimSlot,
        subscriptionTints: Map<Int, Int> = emptyMap(),
        isDarkTheme: Boolean = false,
        surfaceColor: Color = if (isDarkTheme) defaultDarkSurface else defaultLightSurface,
    ): SimBadgeColors {
        val rawTint = subscriptionTints[sim.subscriptionId] ?: sim.iconTintArgb
        val resolved =
            SimColorResolver.resolveColors(
                iconTint = rawTint,
                slotIndex = sim.simSlotIndex,
                surfaceColor = surfaceColor,
                isDarkTheme = isDarkTheme,
            )
        return SimBadgeColors(
            containerColor = resolved.containerColor,
            contentColor = resolved.contentColor,
            borderColor = resolved.borderColor,
        )
    }

    fun resolveColorsForSims(
        availableSims: List<ActiveSimSlot>,
        subscriptionTints: Map<Int, Int> = emptyMap(),
        surfaceColor: Color,
        isDarkTheme: Boolean,
    ): Map<Int, SimChipColors> {
        if (availableSims.isEmpty()) return emptyMap()
        val options =
            availableSims.map { sim ->
                SimSelectorOption(
                    subscriptionId = sim.subscriptionId,
                    chipLabel = sim.chipLabel,
                    iconTint = subscriptionTints[sim.subscriptionId] ?: sim.iconTintArgb,
                    slotIndex = sim.simSlotIndex,
                )
            }
        return SimColorResolver.resolveColorsForOptions(
            options = options,
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
        )
    }

    fun resolveBubbleSimColors(
        simLabel: String?,
        simIconTint: Int? = null,
        simSlotIndex: Int? = null,
        surfaceColor: Color,
        isDarkTheme: Boolean,
    ): SimChipColors? {
        val trimmedLabel = simLabel?.trim().orEmpty()
        if (trimmedLabel.isEmpty()) return null
        val effectiveSlotIndex = simSlotIndex ?: parseSimSlotIndex(trimmedLabel)
        val hasTint = simIconTint != null && simIconTint != 0
        if (!hasTint && effectiveSlotIndex == null) return null
        return SimColorResolver.resolveColors(
            iconTint = simIconTint,
            slotIndex = effectiveSlotIndex,
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
        )
    }

    fun resolveContrastTextColor(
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

    internal fun parseSimSlotIndex(simLabel: String): Int? =
        simSlotNumberRegex
            .find(simLabel.trim())
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?.takeIf { it > 0 }
            ?.minus(1)
}
