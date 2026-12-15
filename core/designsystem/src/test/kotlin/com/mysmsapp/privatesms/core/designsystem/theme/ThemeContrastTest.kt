package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Verifies WCAG 2.2 Level AA contrast ratios across all semantic [ColorPair],
 * `accentForeground`, Material [ColorScheme], and extended color tokens in
 * [LightColors], [DarkColors], [AmoledColors], [LightExtendedColors],
 * [DarkExtendedColors], and [AmoledExtendedColors].
 */
class ThemeContrastTest {
    @Test
    fun `LightColors semantic pairs meet WCAG AA contrast`() {
        assertColorSchemeContrast("LightColors", LightColors)
    }

    @Test
    fun `DarkColors semantic pairs meet WCAG AA contrast`() {
        assertColorSchemeContrast("DarkColors", DarkColors)
    }

    @Test
    fun `AmoledColors semantic pairs meet WCAG AA contrast and use pure black surfaces`() {
        assertColorSchemeContrast("AmoledColors", AmoledColors)
        assertEquals(Color.Black, AmoledColors.background)
        assertEquals(Color.Black, AmoledColors.surface)
        assertEquals(Color.Black, AmoledColors.surfaceContainerLowest)
    }

    @Test
    fun `LightExtendedColors semantic pairs meet WCAG AA contrast`() {
        assertExtendedColorsContrast("LightExtendedColors", LightExtendedColors)
        assertColorPairMeetsAa("LightExtendedColors.primaryAction", LightExtendedColors.primaryAction)
        assertColorPairMeetsAa("LightExtendedColors.prominentContainer", LightExtendedColors.prominentContainer)
        assertColorPairMeetsAa("LightExtendedColors.solidAction", LightExtendedColors.solidAction)
    }

    @Test
    fun `DarkExtendedColors semantic pairs meet WCAG AA contrast`() {
        assertExtendedColorsContrast("DarkExtendedColors", DarkExtendedColors)
        assertColorPairMeetsAa("DarkExtendedColors.primaryAction", DarkExtendedColors.primaryAction)
        assertColorPairMeetsAa("DarkExtendedColors.prominentContainer", DarkExtendedColors.prominentContainer)
        assertColorPairMeetsAa("DarkExtendedColors.solidAction", DarkExtendedColors.solidAction)
    }

    @Test
    fun `AmoledExtendedColors semantic pairs meet WCAG AA contrast and use pure black surfaceLowest`() {
        assertExtendedColorsContrast("AmoledExtendedColors", AmoledExtendedColors)
        assertColorPairMeetsAa("AmoledExtendedColors.primaryAction", AmoledExtendedColors.primaryAction)
        assertColorPairMeetsAa("AmoledExtendedColors.prominentContainer", AmoledExtendedColors.prominentContainer)
        assertColorPairMeetsAa("AmoledExtendedColors.solidAction", AmoledExtendedColors.solidAction)
        assertEquals(Color.Black, AmoledExtendedColors.surfaceLowest)
    }

    @Test
    fun `resolveUseDarkTheme resolves every ThemePreference accurately`() {
        assertFalse(resolveUseDarkTheme(ThemePreference.SYSTEM, systemDark = false))
        assertTrue(resolveUseDarkTheme(ThemePreference.SYSTEM, systemDark = true))
        assertFalse(resolveUseDarkTheme(ThemePreference.LIGHT, systemDark = true))
        assertFalse(resolveUseDarkTheme(ThemePreference.LIGHT, systemDark = false))
        assertTrue(resolveUseDarkTheme(ThemePreference.DARK, systemDark = false))
        assertTrue(resolveUseDarkTheme(ThemePreference.DARK, systemDark = true))
        assertTrue(resolveUseDarkTheme(ThemePreference.AMOLED, systemDark = false))
        assertTrue(resolveUseDarkTheme(ThemePreference.AMOLED, systemDark = true))
    }

    @Test
    fun `light accentForeground meets WCAG 2_2 AA on all light surfaces`() {
        val surfaces =
            linkedMapOf(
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
        val surfaces =
            linkedMapOf(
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
                "AmoledExtendedColors.surfaceLowest" to AmoledExtendedColors.surfaceLowest,
                "AmoledExtendedColors.surfaceContainerLow" to AmoledExtendedColors.surfaceContainerLow,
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
    fun `legacy broken dark primaryContainer with onPrimary pair is rejected below AA`() {
        val legacyBrokenRatio = contrastRatio(DarkColors.onPrimary, DarkColors.primaryContainer)
        assertTrue(
            legacyBrokenRatio < WCAG_AA_NON_TEXT,
            "Expected legacy DarkColors.primaryContainer/onPrimary ($legacyBrokenRatio) to fail WCAG 2.2 AA",
        )
    }

    private fun assertColorSchemeContrast(
        name: String,
        scheme: ColorScheme,
    ) {
        val pairs =
            listOf(
                "onPrimary on primary" to (scheme.onPrimary to scheme.primary),
                "onPrimaryContainer on primaryContainer" to (scheme.onPrimaryContainer to scheme.primaryContainer),
                "onSecondary on secondary" to (scheme.onSecondary to scheme.secondary),
                "onSecondaryContainer on secondaryContainer" to (scheme.onSecondaryContainer to scheme.secondaryContainer),
                "onTertiary on tertiary" to (scheme.onTertiary to scheme.tertiary),
                "onTertiaryContainer on tertiaryContainer" to (scheme.onTertiaryContainer to scheme.tertiaryContainer),
                "onBackground on background" to (scheme.onBackground to scheme.background),
                "onSurface on surface" to (scheme.onSurface to scheme.surface),
                "onSurface on surfaceContainerLowest" to (scheme.onSurface to scheme.surfaceContainerLowest),
                "onSurface on surfaceContainerLow" to (scheme.onSurface to scheme.surfaceContainerLow),
                "onSurface on surfaceContainer" to (scheme.onSurface to scheme.surfaceContainer),
                "onSurface on surfaceContainerHigh" to (scheme.onSurface to scheme.surfaceContainerHigh),
                "onSurface on surfaceContainerHighest" to (scheme.onSurface to scheme.surfaceContainerHighest),
                "onSurfaceVariant on surface" to (scheme.onSurfaceVariant to scheme.surface),
                "onSurfaceVariant on surfaceContainerLow" to (scheme.onSurfaceVariant to scheme.surfaceContainerLow),
                "onSurfaceVariant on surfaceContainer" to (scheme.onSurfaceVariant to scheme.surfaceContainer),
                "onSurfaceVariant on surfaceContainerHighest" to (scheme.onSurfaceVariant to scheme.surfaceContainerHighest),
                "primary on surface" to (scheme.primary to scheme.surface),
                "primary on surfaceContainerLow" to (scheme.primary to scheme.surfaceContainerLow),
                "onError on error" to (scheme.onError to scheme.error),
                "onErrorContainer on errorContainer" to (scheme.onErrorContainer to scheme.errorContainer),
            )

        pairs.forEach { (label, pair) ->
            assertContrastAtLeast(
                label = "$name: $label",
                foreground = pair.first,
                background = pair.second,
                minimumRatio = WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    private fun assertExtendedColorsContrast(
        name: String,
        extended: PrivateSmsExtendedColors,
    ) {
        val pairs =
            listOf(
                "onPrimaryFixed on primaryFixed" to (extended.onPrimaryFixed to extended.primaryFixed),
                "onPrimaryContainerSolid on primaryContainerSolid" to
                    (extended.onPrimaryContainerSolid to extended.primaryContainerSolid),
                "onSecondaryFixed on secondaryFixed" to (extended.onSecondaryFixed to extended.secondaryFixed),
                "onSecondaryFixedVariant on secondaryFixed" to
                    (extended.onSecondaryFixedVariant to extended.secondaryFixed),
                "onAutoPayBadgeContainer on autoPayBadgeContainer" to
                    (extended.onAutoPayBadgeContainer to extended.autoPayBadgeContainer),
                "onAvatarTealContainer on avatarTealContainer" to
                    (extended.onAvatarTealContainer to extended.avatarTealContainer),
                "onAvatarCoralContainer on avatarCoralContainer" to
                    (extended.onAvatarCoralContainer to extended.avatarCoralContainer),
            )

        pairs.forEach { (label, pair) ->
            assertContrastAtLeast(
                label = "$name: $label",
                foreground = pair.first,
                background = pair.second,
                minimumRatio = WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    private fun assertColorPairMeetsAa(
        label: String,
        pair: ColorPair,
    ) {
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

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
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
