package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.ui.graphics.Color
import com.mysmsapp.privatesms.core.designsystem.theme.AmoledColors
import com.mysmsapp.privatesms.core.designsystem.theme.DarkColors
import com.mysmsapp.privatesms.core.designsystem.theme.LightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimColorResolverTest {
    private val themeSurfaces =
        listOf(
            Triple("Light", LightColors.surface, false),
            Triple("Dark", DarkColors.surface, true),
            Triple("AMOLED", AmoledColors.surface, true),
        )

    @Test
    fun `resolveColors returns fallback colors when both iconTint and slotIndex are missing`() {
        for ((_, surface, isDark) in themeSurfaces) {
            val expected = SimColorResolver.defaultFallbackColors(isDark)
            assertEquals(
                expected,
                SimColorResolver.resolveColors(
                    iconTint = null,
                    slotIndex = null,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                ),
            )
            assertEquals(
                expected,
                SimColorResolver.resolveColors(
                    iconTint = 0,
                    slotIndex = null,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                ),
            )
        }
    }

    @Test
    fun `resolveColors falls back to deterministic per-slot palette when iconTint is zero or null`() {
        for ((themeName, surface, isDark) in themeSurfaces) {
            val sim0Null =
                SimColorResolver.resolveColors(
                    iconTint = null,
                    slotIndex = 0,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                )
            val sim0Zero =
                SimColorResolver.resolveColors(
                    iconTint = 0,
                    slotIndex = 0,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                )
            val sim1 =
                SimColorResolver.resolveColors(
                    iconTint = null,
                    slotIndex = 1,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                )

            assertEquals("$themeName: zero and null tint should match", sim0Null, sim0Zero)
            assertNotEquals("$themeName: SIM 1 and SIM 2 fallback containers should differ", sim0Null.containerColor, sim1.containerColor)
            assertNotEquals("$themeName: SIM 1 and SIM 2 fallback content should differ", sim0Null.contentColor, sim1.contentColor)
            assertAccessible("$themeName slot 0", sim0Null, surface)
            assertAccessible("$themeName slot 1", sim1, surface)
        }
    }

    @Test
    fun `resolveColors guarantees WCAG AA contrast for extreme and surface-colliding tints across themes`() {
        val trickyTints =
            listOf(
                "pure white" to 0xFFFFFFFF.toInt(),
                "pure black" to 0xFF000000.toInt(),
                "bright yellow" to 0xFFFFFF00.toInt(),
                "dark navy" to 0xFF0A0A2A.toInt(),
                "light gray" to 0xFFE0E0E0.toInt(),
                "zero alpha blue" to 0x001565C0,
                "carrier magenta" to 0xFFAD1457.toInt(),
                "carrier teal" to 0xFF00695C.toInt(),
            )
        for ((themeName, surface, isDark) in themeSurfaces) {
            for ((tintLabel, tintArgb) in trickyTints) {
                val resolved =
                    SimColorResolver.resolveColors(
                        iconTint = tintArgb,
                        slotIndex = 0,
                        surfaceColor = surface,
                        isDarkTheme = isDark,
                    )
                assertAccessible("$themeName ($tintLabel)", resolved, surface)
            }
        }
    }

    @Test
    fun `resolveColorsForOptions distinguishes colliding identical tints across dual SIMs`() {
        val collidingTint = 0xFF1565C0.toInt()
        val options =
            listOf(
                SimSelectorOption(subscriptionId = 1, chipLabel = "SIM 1 · Jio", iconTint = collidingTint, slotIndex = 0),
                SimSelectorOption(subscriptionId = 2, chipLabel = "SIM 2 · Airtel", iconTint = collidingTint, slotIndex = 1),
            )
        for ((themeName, surface, isDark) in themeSurfaces) {
            val map =
                SimColorResolver.resolveColorsForOptions(
                    options = options,
                    surfaceColor = surface,
                    isDarkTheme = isDark,
                )
            assertEquals(2, map.size)
            val sim1 = requireNotNull(map[1])
            val sim2 = requireNotNull(map[2])
            assertNotEquals("$themeName: colliding SIM tints must resolve to distinct containers", sim1.containerColor, sim2.containerColor)
            assertNotEquals("$themeName: colliding SIM tints must resolve to distinct content", sim1.contentColor, sim2.contentColor)
            assertAccessible("$themeName colliding SIM 1", sim1, surface)
            assertAccessible("$themeName colliding SIM 2", sim2, surface)
        }
    }

    @Test
    fun `resolveColorsForOptions returns empty map when options have no color or slot metadata`() {
        val legacyOptions =
            listOf(
                SimSelectorOption(subscriptionId = 1, chipLabel = "SIM 1 · Jio"),
                SimSelectorOption(subscriptionId = 2, chipLabel = "SIM 2 · Airtel"),
            )
        val result =
            SimColorResolver.resolveColorsForOptions(
                options = legacyOptions,
                surfaceColor = LightColors.surface,
                isDarkTheme = false,
            )
        assertTrue(result.isEmpty())
    }

    @Test
    fun `parseSimSlotNumber and parseSimSlotIndex parse valid labels and reject invalid inputs`() {
        assertEquals(1, SimColorResolver.parseSimSlotNumber("SIM 1"))
        assertEquals(2, SimColorResolver.parseSimSlotNumber("  sim 2 · Jio  "))
        assertEquals(0, SimColorResolver.parseSimSlotIndex("SIM 1"))
        assertEquals(1, SimColorResolver.parseSimSlotIndex("  sim 2 · Jio  "))
        assertNull(SimColorResolver.parseSimSlotNumber("SIM 0"))
        assertNull(SimColorResolver.parseSimSlotIndex("SIM 0"))
        assertNull(SimColorResolver.parseSimSlotNumber("Work"))
        assertNull(SimColorResolver.parseSimSlotIndex(""))
    }

    @Test
    fun `resolveGuardedIconTint rejects negative subscription IDs and zero tints`() {
        val tints = mapOf(-1 to 0xFFFF0000.toInt(), 1 to 0, 2 to 0xFF1565C0.toInt())
        assertNull(SimColorResolver.resolveGuardedIconTint(subscriptionId = -1, subscriptionTints = tints, fallbackIconTint = 0))
        assertEquals(
            0xFF00695C.toInt(),
            SimColorResolver.resolveGuardedIconTint(subscriptionId = -1, subscriptionTints = tints, fallbackIconTint = 0xFF00695C.toInt()),
        )
        assertEquals(
            0xFF00695C.toInt(),
            SimColorResolver.resolveGuardedIconTint(subscriptionId = 1, subscriptionTints = tints, fallbackIconTint = 0xFF00695C.toInt()),
        )
        assertEquals(
            0xFF1565C0.toInt(),
            SimColorResolver.resolveGuardedIconTint(subscriptionId = 2, subscriptionTints = tints, fallbackIconTint = 0xFF00695C.toInt()),
        )
    }

    @Test
    fun `resolveColorsForBadgeLabel disambiguates colliding OEM tints and falls back to parsed slot`() {
        val collidingTint = 0xFF1976D2.toInt()
        val options =
            listOf(
                SimSelectorOption(subscriptionId = 1, chipLabel = "SIM 1 · Airtel", iconTint = collidingTint, slotIndex = 0),
                SimSelectorOption(subscriptionId = 2, chipLabel = "SIM 2 · Jio", iconTint = collidingTint, slotIndex = 1),
            )
        for ((themeName, surface, isDark) in themeSurfaces) {
            val expectedMap = SimColorResolver.resolveColorsForOptions(options, surface, isDark)
            val sim1Badge = SimColorResolver.resolveColorsForBadgeLabel("SIM 1", options, surface, isDark)
            val sim2Badge = SimColorResolver.resolveColorsForBadgeLabel("SIM 2 · Jio", options, surface, isDark)
            assertEquals("$themeName SIM 1 badge", expectedMap[1], sim1Badge)
            assertEquals("$themeName SIM 2 badge", expectedMap[2], sim2Badge)
            assertNotEquals(sim1Badge!!.containerColor, sim2Badge!!.containerColor)
            assertAccessible("$themeName badge SIM 1", sim1Badge, surface)
            assertAccessible("$themeName badge SIM 2", sim2Badge, surface)

            val slotOnlyBadge = SimColorResolver.resolveColorsForBadgeLabel("SIM 3", emptyList(), surface, isDark)
            assertEquals(SimColorResolver.resolveColors(null, 2, surface, isDark), slotOnlyBadge)
            assertNull(SimColorResolver.resolveColorsForBadgeLabel("Unknown", options, surface, isDark))
            assertNull(SimColorResolver.resolveColorsForBadgeLabel("   ", options, surface, isDark))
        }
    }

    private fun assertAccessible(
        label: String,
        colors: SimChipColors,
        surface: Color,
    ) {
        assertEquals("$label containerColor must be opaque", 1f, colors.containerColor.alpha, 0.001f)
        assertEquals("$label contentColor must be opaque", 1f, colors.contentColor.alpha, 0.001f)
        assertEquals("$label borderColor must be opaque", 1f, colors.borderColor.alpha, 0.001f)
        val textRatio = SimColorResolver.contrastRatio(colors.contentColor, colors.containerColor)
        assertTrue(
            "$label text contrast ratio $textRatio must be >= ${SimColorResolver.MIN_TEXT_CONTRAST_RATIO}",
            textRatio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
        )
        val iconRatio = SimColorResolver.contrastRatio(colors.iconTintColor, colors.containerColor)
        assertTrue(
            "$label icon contrast ratio $iconRatio must be >= ${SimColorResolver.MIN_TEXT_CONTRAST_RATIO}",
            iconRatio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
        )
        val borderRatio = SimColorResolver.contrastRatio(colors.borderColor, surface)
        assertTrue(
            "$label border contrast ratio $borderRatio must be >= ${SimColorResolver.MIN_BORDER_CONTRAST_RATIO}",
            borderRatio >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
        )
    }
}
