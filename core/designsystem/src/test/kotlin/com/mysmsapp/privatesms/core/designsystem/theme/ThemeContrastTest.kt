package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Verifies WCAG 2.2 Level AA contrast ratios across all semantic [ColorPair] and
 * `accentForeground` tokens in [LightColors], [DarkColors], [AmoledColors],
 * [LightExtendedColors], and [DarkExtendedColors].
 */
class ThemeContrastTest {

    @Test
    fun `light extended semantic color pairs meet WCAG 2_2 AA text and non-text thresholds`() {
        assertColorPairMeetsAa("LightExtendedColors.primaryAction", LightExtendedColors.primaryAction)
        assertColorPairMeetsAa("LightExtendedColors.prominentContainer", LightExtendedColors.prominentContainer)
        assertColorPairMeetsAa("LightExtendedColors.solidAction", LightExtendedColors.solidAction)
    }

    @Test
    fun `dark extended semantic color pairs meet WCAG 2_2 AA text and non-text thresholds`() {
        assertColorPairMeetsAa("DarkExtendedColors.primaryAction", DarkExtendedColors.primaryAction)
        assertColorPairMeetsAa("DarkExtendedColors.prominentContainer", DarkExtendedColors.prominentContainer)
        assertColorPairMeetsAa("DarkExtendedColors.solidAction", DarkExtendedColors.solidAction)
    }

    @Test
    fun `light accentForeground meets WCAG 2_2 AA on all light surfaces`() {
        val surfaces = linkedMapOf(
            "LightColors.surface" to LightColors.surface,
            "LightColors.background" to LightColors.background,
            "LightColors.surfaceContainerLowest" to LightColors.surfaceContainerLowest,
            "LightColors.surfaceContainerLow" to LightColors.surfaceContainerLow,
            "LightColors.surfaceContainer" to LightColors.surfaceContainer,
            "LightColors.surfaceContainerHigh" to LightColors.surfaceContainerHigh,
            "LightColors.surfaceContainerHighest" to LightColors.surfaceContainerHighest,
            "LightExtendedColors.surfaceLowest" to LightExtendedColors.surfaceLowest,
            "LightExtendedColors.surfaceContainerLow" to LightExtendedColors.surfaceContainerLow,
        )
        surfaces.forEach { (name, surface) ->
            assertContrastAtLeast(
                label = "LightExtendedColors.accentForeground on $name",
                foreground = LightExtendedColors.accentForeground,
                background = surface,
                minimumRatio = WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    @Test
    fun `dark accentForeground meets WCAG 2_2 AA on all dark and AMOLED surfaces`() {
        val surfaces = linkedMapOf(
            "DarkColors.surface" to DarkColors.surface,
            "DarkColors.background" to DarkColors.background,
            "DarkColors.surfaceContainerLowest" to DarkColors.surfaceContainerLowest,
            "DarkColors.surfaceContainerLow" to DarkColors.surfaceContainerLow,
            "DarkColors.surfaceContainer" to DarkColors.surfaceContainer,
            "DarkColors.surfaceContainerHigh" to DarkColors.surfaceContainerHigh,
            "DarkColors.surfaceContainerHighest" to DarkColors.surfaceContainerHighest,
            "AmoledColors.surface" to AmoledColors.surface,
            "AmoledColors.background" to AmoledColors.background,
            "AmoledColors.surfaceContainerLowest" to AmoledColors.surfaceContainerLowest,
            "AmoledColors.surfaceContainerLow" to AmoledColors.surfaceContainerLow,
            "AmoledColors.surfaceContainer" to AmoledColors.surfaceContainer,
            "AmoledColors.surfaceContainerHigh" to AmoledColors.surfaceContainerHigh,
            "AmoledColors.surfaceContainerHighest" to AmoledColors.surfaceContainerHighest,
            "DarkExtendedColors.surfaceLowest" to DarkExtendedColors.surfaceLowest,
            "DarkExtendedColors.surfaceContainerLow" to DarkExtendedColors.surfaceContainerLow,
        )
        surfaces.forEach { (name, surface) ->
            assertContrastAtLeast(
                label = "DarkExtendedColors.accentForeground on $name",
                foreground = DarkExtendedColors.accentForeground,
                background = surface,
                minimumRatio = WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    @Test
    fun `all Material color schemes maintain WCAG 2_2 AA contrast for core paired roles`() {
        val schemes = listOf(
            "LightColors" to LightColors,
            "DarkColors" to DarkColors,
            "AmoledColors" to AmoledColors,
        )
        schemes.forEach { (name, scheme) ->
            assertSchemeCorePairs(name, scheme)
        }
    }

    @Test
    fun `legacy broken dark primaryContainer with onPrimary pair is rejected below AA`() {
        val legacyBrokenRatio = contrastRatio(DarkColors.onPrimary, DarkColors.primaryContainer)
        assertTrue(
            legacyBrokenRatio < WCAG_AA_NON_TEXT,
            "Expected legacy DarkColors.primaryContainer/onPrimary ($legacyBrokenRatio) to fail WCAG 2.2 AA",
        )
    }

    private fun assertSchemeCorePairs(name: String, scheme: ColorScheme) {
        assertContrastAtLeast("$name.primary/onPrimary", scheme.onPrimary, scheme.primary, WCAG_AA_NORMAL_TEXT)
        assertContrastAtLeast(
            "$name.primaryContainer/onPrimaryContainer",
            scheme.onPrimaryContainer,
            scheme.primaryContainer,
            WCAG_AA_NORMAL_TEXT,
        )
        assertContrastAtLeast("$name.secondary/onSecondary", scheme.onSecondary, scheme.secondary, WCAG_AA_NORMAL_TEXT)
        assertContrastAtLeast(
            "$name.secondaryContainer/onSecondaryContainer",
            scheme.onSecondaryContainer,
            scheme.secondaryContainer,
            WCAG_AA_NORMAL_TEXT,
        )
        assertContrastAtLeast(
            "$name.tertiaryContainer/onTertiaryContainer",
            scheme.onTertiaryContainer,
            scheme.tertiaryContainer,
            WCAG_AA_NORMAL_TEXT,
        )
        assertContrastAtLeast(
            "$name.errorContainer/onErrorContainer",
            scheme.onErrorContainer,
            scheme.errorContainer,
            WCAG_AA_NORMAL_TEXT,
        )
        assertContrastAtLeast("$name.onSurface/surface", scheme.onSurface, scheme.surface, WCAG_AA_NORMAL_TEXT)
        assertContrastAtLeast(
            "$name.onSurfaceVariant/surface",
            scheme.onSurfaceVariant,
            scheme.surface,
            WCAG_AA_NORMAL_TEXT,
        )
        assertContrastAtLeast(
            "$name.onSurfaceVariant/surfaceContainerHighest",
            scheme.onSurfaceVariant,
            scheme.surfaceContainerHighest,
            WCAG_AA_NORMAL_TEXT,
        )
    }

    private fun assertColorPairMeetsAa(label: String, pair: ColorPair) {
        assertContrastAtLeast(
            label = "$label (text >= 4.5:1)",
            foreground = pair.content,
            background = pair.container,
            minimumRatio = WCAG_AA_NORMAL_TEXT,
        )
        assertContrastAtLeast(
            label = "$label (non-text >= 3.0:1)",
            foreground = pair.content,
            background = pair.container,
            minimumRatio = WCAG_AA_NON_TEXT,
        )
    }

    private fun assertContrastAtLeast(
        label: String,
        foreground: Color,
        background: Color,
        minimumRatio: Double,
    ) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            ratio >= minimumRatio,
            "Contrast failure for $label: got ${"%.2f".format(ratio)}:1, expected >= $minimumRatio:1",
        )
    }

    private fun contrastRatio(first: Color, second: Color): Double {
        val l1 = relativeLuminance(first)
        val l2 = relativeLuminance(second)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        val r = linearizeChannel(color.red.toDouble())
        val g = linearizeChannel(color.green.toDouble())
        val b = linearizeChannel(color.blue.toDouble())
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun linearizeChannel(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    companion object {
        private const val WCAG_AA_NORMAL_TEXT = 4.5
        private const val WCAG_AA_NON_TEXT = 3.0
    }
}
