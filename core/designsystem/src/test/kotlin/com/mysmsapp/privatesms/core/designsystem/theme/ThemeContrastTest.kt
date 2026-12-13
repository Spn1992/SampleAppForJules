package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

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
    }

    @Test
    fun `DarkExtendedColors semantic pairs meet WCAG AA contrast`() {
        assertExtendedColorsContrast("DarkExtendedColors", DarkExtendedColors)
    }

    @Test
    fun `AmoledExtendedColors semantic pairs meet WCAG AA contrast and use pure black surfaceLowest`() {
        assertExtendedColorsContrast("AmoledExtendedColors", AmoledExtendedColors)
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
                "primary on surface" to (scheme.primary to scheme.surface),
                "primary on surfaceContainerLow" to (scheme.primary to scheme.surfaceContainerLow),
                "onError on error" to (scheme.onError to scheme.error),
                "onErrorContainer on errorContainer" to (scheme.onErrorContainer to scheme.errorContainer),
            )

        pairs.forEach { (label, pair) ->
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(
                "$name: $label contrast ratio was %.2f:1 (expected >= %.1f:1)".format(ratio, WCAG_AA_NORMAL_TEXT),
                ratio >= WCAG_AA_NORMAL_TEXT,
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
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue(
                "$name: $label contrast ratio was %.2f:1 (expected >= %.1f:1)".format(ratio, WCAG_AA_NORMAL_TEXT),
                ratio >= WCAG_AA_NORMAL_TEXT,
            )
        }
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
        val r = linearize(color.red.toDouble())
        val g = linearize(color.green.toDouble())
        val b = linearize(color.blue.toDouble())
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun linearize(channel: Double): Double =
        if (channel <= 0.04045) {
            channel / 12.92
        } else {
            ((channel + 0.055) / 1.055).pow(2.4)
        }

    private companion object {
        const val WCAG_AA_NORMAL_TEXT = 4.5
    }
}
