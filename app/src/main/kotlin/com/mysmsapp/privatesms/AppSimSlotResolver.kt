package com.mysmsapp.privatesms

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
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

internal data class AppSimBadgeColors(
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color,
)

/**
 * Resolves accessible per-SIM color accents for the app inbox host from Android's
 * `SubscriptionInfo.iconTint` / [ActiveSimSlot.iconTintArgb] when available, falling back to
 * a deterministic per-slot palette matching `feature/inbox`'s `InboxSimColorResolver`.
 */
internal object AppSimColorResolver {
    private val simSlotNumberRegex = Regex("""(?i)^SIM\s+(\d+)\b""")

    private val fallbackLightAccents =
        listOf(
            Color(0xFF00695C), // SIM 1: Deep Teal
            Color(0xFF3949AB), // SIM 2: Deep Indigo
            Color(0xFF8E24AA), // SIM 3: Deep Purple
            Color(0xFFAD5D00), // SIM 4: Deep Amber
        )

    private val fallbackDarkAccents =
        listOf(
            Color(0xFF4DB6AC), // SIM 1: Soft Teal
            Color(0xFF9FA8DA), // SIM 2: Soft Indigo
            Color(0xFFCE93D8), // SIM 3: Soft Purple
            Color(0xFFFFB74D), // SIM 4: Soft Amber
        )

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
    ): AppSimBadgeColors {
        val rawTint = subscriptionTints[sim.subscriptionId] ?: sim.iconTintArgb
        val accent =
            if (rawTint != null && rawTint != 0) {
                Color(rawTint)
            } else {
                fallbackAccentForSlotIndex(sim.simSlotIndex, isDarkTheme)
            }
        return badgeColorsForAccent(accent, isDarkTheme)
    }

    fun resolveColorsForSimBadgeLabel(
        simBadgeLabel: String?,
        availableSims: List<ActiveSimSlot> = emptyList(),
        subscriptionTints: Map<Int, Int> = emptyMap(),
        isDarkTheme: Boolean = false,
    ): AppSimBadgeColors? {
        val trimmed = simBadgeLabel?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val matchedSim = findMatchingSimSlot(trimmed, availableSims)
        if (matchedSim != null) {
            return resolveColorsForSim(
                sim = matchedSim,
                subscriptionTints = subscriptionTints,
                isDarkTheme = isDarkTheme,
            )
        }
        val parsedSlotNumber = parseSimSlotNumber(trimmed) ?: return null
        return badgeColorsForAccent(
            accent = fallbackAccentForSlotIndex(parsedSlotNumber - 1, isDarkTheme),
            isDarkTheme = isDarkTheme,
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

    private fun fallbackAccentForSlotIndex(
        simSlotIndex: Int,
        isDarkTheme: Boolean,
    ): Color {
        val palette = if (isDarkTheme) fallbackDarkAccents else fallbackLightAccents
        val slotIdx = simSlotIndex.coerceAtLeast(0) % palette.size
        return palette[slotIdx]
    }

    private fun badgeColorsForAccent(
        accent: Color,
        isDarkTheme: Boolean,
    ): AppSimBadgeColors =
        AppSimBadgeColors(
            containerColor = accent.copy(alpha = if (isDarkTheme) 0.22f else 0.12f),
            contentColor = accent,
            borderColor = accent.copy(alpha = if (isDarkTheme) 0.65f else 0.55f),
        )
}
