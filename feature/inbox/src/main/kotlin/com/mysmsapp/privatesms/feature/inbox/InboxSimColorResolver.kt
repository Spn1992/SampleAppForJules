package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

internal data class SimBadgeColors(
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color,
)

/**
 * Resolves accessible per-SIM color accents from Android's `SubscriptionInfo.iconTint` when
 * `READ_PHONE_STATE` is granted, falling back to a deterministic per-slot palette when tint
 * metadata is unavailable.
 */
internal object InboxSimColorResolver {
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
    ): SimBadgeColors {
        val rawTint = subscriptionTints[sim.subscriptionId]
        val accent =
            if (rawTint != null && rawTint != 0) {
                Color(rawTint)
            } else {
                val palette = if (isDarkTheme) fallbackDarkAccents else fallbackLightAccents
                val slotIdx = sim.simSlotIndex.coerceAtLeast(0) % palette.size
                palette[slotIdx]
            }
        return SimBadgeColors(
            containerColor = accent.copy(alpha = if (isDarkTheme) 0.22f else 0.12f),
            contentColor = accent,
            borderColor = accent.copy(alpha = if (isDarkTheme) 0.65f else 0.55f),
        )
    }
}
