package com.mysmsapp.privatesms

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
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
internal data class AppSimBadgeColors(
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color,
)

@Immutable
internal data class AppSimTintPalette(
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val subscriptionTints: Map<Int, Int> = emptyMap(),
)

/**
 * Resolves accessible per-SIM color accents for the app inbox host from Android's
 * `SubscriptionInfo.iconTint` / [ActiveSimSlot.iconTintArgb] via `:core:designsystem`'s
 * [SimColorResolver], guaranteeing WCAG 2.2 AA text (>= 4.5:1) and border (>= 3.0:1) contrast
 * across Light, Dark, and AMOLED themes (matching `feature/inbox`'s `InboxSimColorResolver`).
 */
internal object AppSimColorResolver {
    private val simSlotNumberRegex = Regex("""(?i)^SIM\s+(\d+)\b""")
    private val defaultLightSurface = Color(0xFFFCFBF8)
    private val defaultDarkSurface = Color(0xFF121413)

    @SuppressLint("MissingPermission")
    fun readSubscriptionTintMap(context: Context): Map<Int, Int> {
        val hasPermission =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
                PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return emptyMap()
        return runCatchingNonCancellation {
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
    ): AppSimBadgeColors {
        val mapTint = if (sim.subscriptionId >= 0) subscriptionTints[sim.subscriptionId] else null
        val rawTint = (mapTint ?: sim.iconTintArgb)?.takeIf { it != 0 }
        val resolved =
            SimColorResolver.resolveColors(
                iconTint = rawTint,
                slotIndex = sim.simSlotIndex,
                surfaceColor = surfaceColor,
                isDarkTheme = isDarkTheme,
            )
        return AppSimBadgeColors(
            containerColor = resolved.containerColor,
            contentColor = resolved.contentColor,
            borderColor = resolved.borderColor,
        )
    }

    fun resolveColorsForSimBadgeLabel(
        simBadgeLabel: String?,
        availableSims: List<ActiveSimSlot> = emptyList(),
        subscriptionTints: Map<Int, Int> = emptyMap(),
        isDarkTheme: Boolean = false,
        surfaceColor: Color = if (isDarkTheme) defaultDarkSurface else defaultLightSurface,
    ): AppSimBadgeColors? {
        val trimmed = simBadgeLabel?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val matchedSim = findMatchingSimSlot(trimmed, availableSims)
        if (matchedSim != null) {
            return resolveColorsForSim(
                sim = matchedSim,
                subscriptionTints = subscriptionTints,
                isDarkTheme = isDarkTheme,
                surfaceColor = surfaceColor,
            )
        }
        val parsedSlotNumber = parseSimSlotNumber(trimmed) ?: return null
        val resolved =
            SimColorResolver.resolveColors(
                iconTint = null,
                slotIndex = parsedSlotNumber - 1,
                surfaceColor = surfaceColor,
                isDarkTheme = isDarkTheme,
            )
        return AppSimBadgeColors(
            containerColor = resolved.containerColor,
            contentColor = resolved.contentColor,
            borderColor = resolved.borderColor,
        )
    }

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
        val parsedSlotNumber = parseSimSlotNumber(label)
        return parsedSlotNumber != null && parsedSlotNumber == selectedSim.slotNumber
    }

    private fun findMatchingSimSlot(
        label: String,
        availableSims: List<ActiveSimSlot>,
    ): ActiveSimSlot? {
        val exact = availableSims.firstOrNull { it.chipLabel.equals(label, ignoreCase = true) }
        if (exact != null) return exact
        val parsedSlotNumber = parseSimSlotNumber(label) ?: return null
        return availableSims.firstOrNull { it.slotNumber == parsedSlotNumber }
    }

    private fun parseSimSlotNumber(label: String): Int? =
        simSlotNumberRegex
            .find(label.trim())
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?.takeIf { it > 0 }
}
