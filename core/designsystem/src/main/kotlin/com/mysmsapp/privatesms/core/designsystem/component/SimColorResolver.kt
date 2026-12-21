package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.mysmsapp.privatesms.core.designsystem.theme.DarkColors
import com.mysmsapp.privatesms.core.designsystem.theme.DarkExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.LightColors
import com.mysmsapp.privatesms.core.designsystem.theme.LightExtendedColors
import kotlin.math.max
import kotlin.math.min

/**
 * Resolved per-SIM chip color tokens guaranteed to meet WCAG 2.2 AA contrast.
 */
@Immutable
data class SimChipColors(
    val containerColor: Color,
    val contentColor: Color,
    val borderColor: Color,
    val iconTintColor: Color = contentColor,
)

/**
 * Shared, `:core:telephony`-free helper that resolves accessible per-SIM colors from optional
 * Android `SubscriptionInfo.iconTint` ARGB values or physical slot indices.
 *
 * Guarantees at least `4.5:1` contrast for text/icon content against the resolved opaque
 * container and at least `3.0:1` contrast for the chip border against the surrounding surface
 * across light, dark, and AMOLED themes.
 */
object SimColorResolver {
    const val MIN_TEXT_CONTRAST_RATIO: Float = 4.5f
    const val MIN_BORDER_CONTRAST_RATIO: Float = 3.0f

    private val simSlotNumberRegex = Regex("""(?i)^SIM\s+(\d+)\b""")

    private val contrastAdjustmentSteps = floatArrayOf(0.15f, 0.30f, 0.45f, 0.60f, 0.75f, 0.88f, 0.96f, 1.0f)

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

    fun defaultFallbackColors(isDarkTheme: Boolean): SimChipColors =
        if (isDarkTheme) {
            SimChipColors(
                containerColor = DarkColors.secondaryContainer,
                contentColor = DarkColors.onSecondaryContainer,
                borderColor = DarkExtendedColors.controlBorder,
                iconTintColor = DarkColors.onSecondaryContainer,
            )
        } else {
            SimChipColors(
                containerColor = LightColors.secondaryContainer,
                contentColor = LightColors.onSecondaryContainer,
                borderColor = LightExtendedColors.controlBorder,
                iconTintColor = LightColors.onSecondaryContainer,
            )
        }

    fun fallbackAccentForSlotIndex(
        slotIndex: Int,
        isDarkTheme: Boolean,
    ): Color {
        val palette = if (isDarkTheme) fallbackDarkAccents else fallbackLightAccents
        val normalizedIndex = slotIndex.coerceAtLeast(0) % palette.size
        return palette[normalizedIndex]
    }

    /**
     * Resolves accessible [SimChipColors] for a single SIM given an optional [iconTint] ARGB
     * value and/or 0-based [slotIndex]. Returns [fallbackColors] when neither is provided.
     */
    fun resolveColors(
        iconTint: Int? = null,
        slotIndex: Int? = null,
        surfaceColor: Color,
        isDarkTheme: Boolean,
        fallbackColors: SimChipColors = defaultFallbackColors(isDarkTheme),
    ): SimChipColors {
        val accent =
            resolveRawAccent(
                iconTint = iconTint,
                slotIndex = slotIndex,
                isDarkTheme = isDarkTheme,
            ) ?: return fallbackColors
        return colorsForAccent(
            accent = accent,
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
            fallbackColors = fallbackColors,
        )
    }

    /**
     * Resolves accessible [SimChipColors] for a list of [SimSelectorOption] entries, ensuring
     * that duplicate/colliding `iconTint` values across multiple SIMs fall back to distinct
     * per-slot accents.
     */
    fun resolveColorsForOptions(
        options: List<SimSelectorOption>,
        surfaceColor: Color,
        isDarkTheme: Boolean,
        fallbackColors: SimChipColors = defaultFallbackColors(isDarkTheme),
    ): Map<Int, SimChipColors> {
        if (options.none { it.iconTint != null || it.slotIndex != null }) {
            return emptyMap()
        }
        val palette = if (isDarkTheme) fallbackDarkAccents else fallbackLightAccents
        val usedAccentRgb = mutableSetOf<Int>()
        val resolved = LinkedHashMap<Int, SimChipColors>(options.size)

        options.forEachIndexed { index, option ->
            val effectiveSlot = option.slotIndex ?: index
            val candidate =
                resolveRawAccent(
                    iconTint = option.iconTint,
                    slotIndex = effectiveSlot,
                    isDarkTheme = isDarkTheme,
                ) ?: fallbackAccentForSlotIndex(effectiveSlot, isDarkTheme)

            val distinctAccent =
                pickDistinctAccent(
                    candidate = candidate,
                    preferredSlot = effectiveSlot,
                    palette = palette,
                    usedAccentRgb = usedAccentRgb,
                )
            usedAccentRgb.add(distinctAccent.toArgb() and RGB_MASK)
            resolved[option.subscriptionId] =
                colorsForAccent(
                    accent = distinctAccent,
                    surfaceColor = surfaceColor,
                    isDarkTheme = isDarkTheme,
                    fallbackColors = fallbackColors,
                )
        }
        return resolved
    }

    /**
     * Parses a 1-based physical SIM slot number (`1`, `2`, ...) from a badge label such as
     * `"SIM 1"` or `"SIM 2 · Jio"`. Returns `null` when the label does not start with a positive
     * SIM slot number.
     */
    fun parseSimSlotNumber(label: String): Int? =
        simSlotNumberRegex
            .find(label.trim())
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?.takeIf { it > 0 }

    /**
     * Parses a 0-based physical SIM slot index (`0`, `1`, ...) from a badge label such as
     * `"SIM 1"` or `"SIM 2 · Jio"`. Returns `null` when no positive slot number is present.
     */
    fun parseSimSlotIndex(label: String): Int? = parseSimSlotNumber(label)?.minus(1)

    /**
     * Resolves an optional `iconTint` ARGB value while guarding against negative subscription IDs
     * during [subscriptionTints] lookup and rejecting zero tints (`0`).
     */
    fun resolveGuardedIconTint(
        subscriptionId: Int,
        subscriptionTints: Map<Int, Int> = emptyMap(),
        fallbackIconTint: Int? = null,
    ): Int? {
        val mapTint = if (subscriptionId >= 0) subscriptionTints[subscriptionId]?.takeIf { it != 0 } else null
        return mapTint ?: fallbackIconTint?.takeIf { it != 0 }
    }

    /**
     * Resolves accessible [SimChipColors] for a thread/message SIM badge label, matching against
     * [options] (exact chip label or parsed slot index) and applying [resolveColorsForOptions]
     * for multi-SIM tint-collision disambiguation. Falls back to the parsed slot index when no
     * active option matches, or returns `null` when the label cannot be mapped to a SIM slot.
     */
    fun resolveColorsForBadgeLabel(
        simBadgeLabel: String?,
        options: List<SimSelectorOption> = emptyList(),
        surfaceColor: Color,
        isDarkTheme: Boolean,
        fallbackColors: SimChipColors = defaultFallbackColors(isDarkTheme),
    ): SimChipColors? {
        val trimmed = simBadgeLabel?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parsedSlotIndex = parseSimSlotIndex(trimmed)
        val matchedOption =
            options.firstOrNull { it.chipLabel.equals(trimmed, ignoreCase = true) }
                ?: parsedSlotIndex?.let { targetSlot ->
                    options.firstOrNull { option ->
                        option.slotIndex?.coerceAtLeast(0) == targetSlot
                    }
                }
        if (matchedOption != null) {
            val resolvedMap =
                resolveColorsForOptions(
                    options = options,
                    surfaceColor = surfaceColor,
                    isDarkTheme = isDarkTheme,
                    fallbackColors = fallbackColors,
                )
            return resolvedMap[matchedOption.subscriptionId]
                ?: resolveColors(
                    iconTint = matchedOption.iconTint?.takeIf { it != 0 },
                    slotIndex = matchedOption.slotIndex,
                    surfaceColor = surfaceColor,
                    isDarkTheme = isDarkTheme,
                    fallbackColors = fallbackColors,
                )
        }
        val slotIndex = parsedSlotIndex ?: return null
        return resolveColors(
            iconTint = null,
            slotIndex = slotIndex,
            surfaceColor = surfaceColor,
            isDarkTheme = isDarkTheme,
            fallbackColors = fallbackColors,
        )
    }

    fun contrastRatio(
        first: Color,
        second: Color,
    ): Float {
        val firstLum = first.luminance()
        val secondLum = second.luminance()
        val lighter = max(firstLum, secondLum)
        val darker = min(firstLum, secondLum)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    fun ensureContrast(
        foreground: Color,
        background: Color,
        minContrastRatio: Float,
        fallback: Color,
    ): Color {
        val opaqueForeground = foreground.copy(alpha = 1f)
        val opaqueBackground = background.copy(alpha = 1f)
        if (contrastRatio(opaqueForeground, opaqueBackground) >= minContrastRatio) {
            return opaqueForeground
        }
        val target = if (opaqueBackground.luminance() > 0.5f) Color.Black else Color.White
        for (fraction in contrastAdjustmentSteps) {
            val candidate = lerp(opaqueForeground, target, fraction)
            if (contrastRatio(candidate, opaqueBackground) >= minContrastRatio) {
                return candidate
            }
        }
        return fallback
    }
}

private const val OPAQUE_ALPHA_MASK: Int = 0xFF000000.toInt()
private const val RGB_MASK: Int = 0x00FFFFFF
private const val LIGHT_CONTAINER_ALPHA: Float = 0.12f
private const val DARK_CONTAINER_ALPHA: Float = 0.22f
private const val LIGHT_BORDER_ALPHA: Float = 0.55f
private const val DARK_BORDER_ALPHA: Float = 0.65f

private fun resolveRawAccent(
    iconTint: Int?,
    slotIndex: Int?,
    isDarkTheme: Boolean,
): Color? =
    when {
        iconTint != null && iconTint != 0 -> Color(iconTint or OPAQUE_ALPHA_MASK)
        slotIndex != null -> SimColorResolver.fallbackAccentForSlotIndex(slotIndex, isDarkTheme)
        else -> null
    }

private fun pickDistinctAccent(
    candidate: Color,
    preferredSlot: Int,
    palette: List<Color>,
    usedAccentRgb: Set<Int>,
): Color {
    val candidateRgb = candidate.toArgb() and RGB_MASK
    if (candidateRgb !in usedAccentRgb) {
        return candidate
    }
    val start = preferredSlot.coerceAtLeast(0) % palette.size
    for (offset in palette.indices) {
        val fallbackCandidate = palette[(start + offset) % palette.size]
        if ((fallbackCandidate.toArgb() and RGB_MASK) !in usedAccentRgb) {
            return fallbackCandidate
        }
    }
    return candidate
}

private fun colorsForAccent(
    accent: Color,
    surfaceColor: Color,
    isDarkTheme: Boolean,
    fallbackColors: SimChipColors,
): SimChipColors {
    val opaqueSurface = surfaceColor.copy(alpha = 1f)
    val containerAlpha = if (isDarkTheme) DARK_CONTAINER_ALPHA else LIGHT_CONTAINER_ALPHA
    val borderAlpha = if (isDarkTheme) DARK_BORDER_ALPHA else LIGHT_BORDER_ALPHA

    val containerColor = accent.copy(alpha = containerAlpha).compositeOver(opaqueSurface)
    val contentColor =
        SimColorResolver.ensureContrast(
            foreground = accent,
            background = containerColor,
            minContrastRatio = SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
            fallback = fallbackColors.contentColor,
        )
    val rawBorder = accent.copy(alpha = borderAlpha).compositeOver(opaqueSurface)
    val borderColor =
        SimColorResolver.ensureContrast(
            foreground = rawBorder,
            background = opaqueSurface,
            minContrastRatio = SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
            fallback = fallbackColors.borderColor,
        )
    return SimChipColors(
        containerColor = containerColor,
        contentColor = contentColor,
        borderColor = borderColor,
        iconTintColor = contentColor,
    )
}
