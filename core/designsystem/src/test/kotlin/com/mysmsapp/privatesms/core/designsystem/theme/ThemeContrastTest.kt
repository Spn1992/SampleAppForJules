package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsBubbleActionChipDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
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
        assertColorPairMeetsAa("LightExtendedColors.outboundAttachment", LightExtendedColors.outboundAttachment)
        assertColorPairMeetsAa("LightExtendedColors.onSolidBadge", LightExtendedColors.onSolidBadge)
        assertColorPairMeetsAa("LightExtendedColors.selectedSurface", LightExtendedColors.selectedSurface)
    }

    @Test
    fun `DarkExtendedColors semantic pairs meet WCAG AA contrast`() {
        assertExtendedColorsContrast("DarkExtendedColors", DarkExtendedColors)
        assertColorPairMeetsAa("DarkExtendedColors.primaryAction", DarkExtendedColors.primaryAction)
        assertColorPairMeetsAa("DarkExtendedColors.prominentContainer", DarkExtendedColors.prominentContainer)
        assertColorPairMeetsAa("DarkExtendedColors.outboundAttachment", DarkExtendedColors.outboundAttachment)
        assertColorPairMeetsAa("DarkExtendedColors.onSolidBadge", DarkExtendedColors.onSolidBadge)
        assertColorPairMeetsAa("DarkExtendedColors.selectedSurface", DarkExtendedColors.selectedSurface)
    }

    @Test
    fun `AmoledExtendedColors semantic pairs meet WCAG AA contrast and use pure black surfaceLowest`() {
        assertExtendedColorsContrast("AmoledExtendedColors", AmoledExtendedColors)
        assertColorPairMeetsAa("AmoledExtendedColors.primaryAction", AmoledExtendedColors.primaryAction)
        assertColorPairMeetsAa("AmoledExtendedColors.prominentContainer", AmoledExtendedColors.prominentContainer)
        assertColorPairMeetsAa("AmoledExtendedColors.outboundAttachment", AmoledExtendedColors.outboundAttachment)
        assertColorPairMeetsAa("AmoledExtendedColors.onSolidBadge", AmoledExtendedColors.onSolidBadge)
        assertColorPairMeetsAa("AmoledExtendedColors.selectedSurface", AmoledExtendedColors.selectedSurface)
        assertEquals(Color.Black, AmoledExtendedColors.surfaceLowest)
    }

    @Test
    fun `new semantic contrast tokens are opaque and meet WCAG 2_2 AA across Light, Dark, and AMOLED`() {
        val matrices =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("AMOLED", AmoledColors, AmoledExtendedColors),
            )
        matrices.forEach { (name, scheme, extended) ->
            assertNewSemanticTokensContrast(name, scheme, extended)
        }
    }

    private fun assertNewSemanticTokensContrast(
        name: String,
        scheme: ColorScheme,
        extended: PrivateSmsExtendedColors,
    ) {
        assertEquals(1f, extended.outboundAttachment.container.alpha, "$name outboundAttachment.container must be opaque")
        assertEquals(1f, extended.outboundAttachment.content.alpha, "$name outboundAttachment.content must be opaque")
        assertEquals(1f, extended.controlBorder.alpha, "$name controlBorder must be opaque")
        assertEquals(1f, extended.starAccent.alpha, "$name starAccent must be opaque")
        assertEquals(1f, extended.subtleText.alpha, "$name subtleText must be opaque")

        assertColorPairMeetsAa("$name.outboundAttachment", extended.outboundAttachment)
        assertContrastAtLeast("$name: controlBorder on surface", extended.controlBorder, scheme.surface, WCAG_AA_NON_TEXT)
        assertContrastAtLeast(
            "$name: controlBorder on surfaceContainerLowest",
            extended.controlBorder,
            scheme.surfaceContainerLowest,
            WCAG_AA_NON_TEXT,
        )
        assertContrastAtLeast(
            "$name: controlBorder on extended.surfaceLowest",
            extended.controlBorder,
            extended.surfaceLowest,
            WCAG_AA_NON_TEXT,
        )
        assertContrastAtLeast("$name: starAccent on surface (text)", extended.starAccent, scheme.surface, WCAG_AA_NORMAL_TEXT)
        assertContrastAtLeast(
            "$name: starAccent on surfaceContainerLowest (non-text)",
            extended.starAccent,
            scheme.surfaceContainerLowest,
            WCAG_AA_NON_TEXT,
        )
        assertContrastAtLeast("$name: subtleText on surface", extended.subtleText, scheme.surface, WCAG_AA_NORMAL_TEXT)
        assertContrastAtLeast(
            "$name: subtleText on surfaceContainerLowest",
            extended.subtleText,
            scheme.surfaceContainerLowest,
            WCAG_AA_NORMAL_TEXT,
        )
        assertContrastAtLeast(
            "$name: subtleText on secondaryContainer",
            extended.subtleText,
            scheme.secondaryContainer,
            WCAG_AA_NORMAL_TEXT,
        )
    }

    @Test
    fun `wave ak1 control borders, error tokens, primary actions, and expired otp surface meet WCAG 2_2 AA`() {
        val matrices =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("AMOLED", AmoledColors, AmoledExtendedColors),
            )
        matrices.forEach { (name, scheme, extended) ->
            assertContrastAtLeast(
                "$name: controlBorder on surfaceContainerLow",
                extended.controlBorder,
                scheme.surfaceContainerLow,
                WCAG_AA_NON_TEXT,
            )
            assertContrastAtLeast(
                "$name: controlBorder on surfaceContainer",
                extended.controlBorder,
                scheme.surfaceContainer,
                WCAG_AA_NON_TEXT,
            )
            assertEquals(1f, scheme.error.alpha, "$name scheme.error must be opaque")
            assertContrastAtLeast(
                "$name: scheme.error on errorContainer",
                scheme.error,
                scheme.errorContainer,
                WCAG_AA_NON_TEXT,
            )
            assertContrastAtLeast(
                "$name: scheme.error on surfaceContainerLow",
                scheme.error,
                scheme.surfaceContainerLow,
                WCAG_AA_NON_TEXT,
            )
            assertContrastAtLeast(
                "$name: primaryAction.container on surfaceContainer",
                extended.primaryAction.container,
                scheme.surfaceContainer,
                WCAG_AA_NON_TEXT,
            )
            assertContrastAtLeast(
                "$name: primaryAction.container on surfaceContainerLow",
                extended.primaryAction.container,
                scheme.surfaceContainerLow,
                WCAG_AA_NON_TEXT,
            )
            val expiredOtpSurface = scheme.surfaceVariant.copy(alpha = 0.45f).compositeOver(scheme.surface)
            assertContrastAtLeast(
                "$name: subtleText on expired OTP surface",
                extended.subtleText,
                expiredOtpSurface,
                WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    @Test
    fun `privateSmsFilterChip states meet WCAG 2_2 contrast across Light, Dark, and AMOLED`() {
        val matrices =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("AMOLED", AmoledColors, AmoledExtendedColors),
            )
        matrices.forEach { (name, scheme, extended) ->
            listOf(
                "surface" to scheme.surface,
                "surfaceContainerLowest" to scheme.surfaceContainerLowest,
                "surfaceContainerLow" to scheme.surfaceContainerLow,
                "surfaceContainer" to scheme.surfaceContainer,
                "secondaryContainer" to scheme.secondaryContainer,
            ).forEach { (bgName, bg) ->
                assertContrastAtLeast(
                    "$name: PrivateSmsFilterChip selected border (primary) on $bgName",
                    scheme.primary,
                    bg,
                    WCAG_AA_NON_TEXT,
                )
            }

            listOf(
                "surface" to scheme.surface,
                "surfaceContainerLowest" to scheme.surfaceContainerLowest,
                "surfaceContainerLow" to scheme.surfaceContainerLow,
                "surfaceContainer" to scheme.surfaceContainer,
            ).forEach { (bgName, bg) ->
                assertContrastAtLeast(
                    "$name: PrivateSmsFilterChip unselected border (controlBorder) on $bgName",
                    extended.controlBorder,
                    bg,
                    WCAG_AA_NON_TEXT,
                )
            }

            assertContrastAtLeast(
                "$name: PrivateSmsFilterChip selected content (onSecondaryContainer on secondaryContainer)",
                scheme.onSecondaryContainer,
                scheme.secondaryContainer,
                WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    @Test
    fun `selectedSurface container supports primary, onSurface, onSurfaceVariant, and tertiary at WCAG AA across themes`() {
        val matrices =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("AMOLED", AmoledColors, AmoledExtendedColors),
            )
        matrices.forEach { (name, scheme, extended) ->
            val container = extended.selectedSurface.container
            assertEquals(1f, container.alpha, "$name selectedSurface.container must be opaque")
            assertContrastAtLeast("$name: primary on selectedSurface.container", scheme.primary, container, WCAG_AA_NORMAL_TEXT)
            assertContrastAtLeast("$name: onSurface on selectedSurface.container", scheme.onSurface, container, WCAG_AA_NORMAL_TEXT)
            assertContrastAtLeast(
                "$name: onSurfaceVariant on selectedSurface.container",
                scheme.onSurfaceVariant,
                container,
                WCAG_AA_NORMAL_TEXT,
            )
            assertContrastAtLeast("$name: tertiary on selectedSurface.container", scheme.tertiary, container, WCAG_AA_NORMAL_TEXT)
        }
    }

    @Test
    fun `privateSmsSwitch states meet WCAG 2_2 contrast across Light, Dark, and AMOLED`() {
        val matrices =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("AMOLED", AmoledColors, AmoledExtendedColors),
            )
        matrices.forEach { (name, scheme, extended) ->
            assertContrastAtLeast(
                "$name: PrivateSmsSwitch checked thumb on checked track",
                extended.primaryAction.content,
                extended.primaryAction.container,
                WCAG_AA_NON_TEXT,
            )
            assertContrastAtLeast(
                "$name: PrivateSmsSwitch unchecked thumb (outline) on unchecked track (surfaceContainerHighest)",
                scheme.outline,
                scheme.surfaceContainerHighest,
                WCAG_AA_NON_TEXT,
            )
            assertContrastAtLeast(
                "$name: PrivateSmsSwitch unchecked border (outline) on surface",
                scheme.outline,
                scheme.surface,
                WCAG_AA_NON_TEXT,
            )
        }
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

    @Test
    fun `scheme primary meets WCAG 2_2 AA on surface and extended surfaceLowest across all themes`() {
        val themeChecks =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("AMOLED", AmoledColors, AmoledExtendedColors),
            )
        themeChecks.forEach { (name, scheme, extended) ->
            assertContrastAtLeast(
                label = "$name: scheme.primary on scheme.surface",
                foreground = scheme.primary,
                background = scheme.surface,
                minimumRatio = WCAG_AA_NORMAL_TEXT,
            )
            assertContrastAtLeast(
                label = "$name: scheme.primary on extended.surfaceLowest",
                foreground = scheme.primary,
                background = extended.surfaceLowest,
                minimumRatio = WCAG_AA_NORMAL_TEXT,
            )
        }
        assertTrue(
            contrastRatio(DarkExtendedColors.primaryContainerSolid, DarkColors.surface) < WCAG_AA_NORMAL_TEXT,
            "Expected primaryContainerSolid on DarkColors.surface to fail WCAG 2.2 AA normal text contrast",
        )
        assertTrue(
            contrastRatio(AmoledExtendedColors.primaryContainerSolid, AmoledColors.surface) < WCAG_AA_NORMAL_TEXT,
            "Expected primaryContainerSolid on AmoledColors.surface to fail WCAG 2.2 AA normal text contrast",
        )
    }

    @Test
    fun `primaryContainerSolid foreground detector catches violations and allows containerColor`() {
        assertTrue(
            findPrimaryContainerSolidForegroundUsages(
                """
                Text(
                    text = stringResource(R.string.vault_detail_setup_pin_cta),
                    color = extended.primaryContainerSolid,
                )
                """.trimIndent(),
            ).isNotEmpty(),
            "Expected guardrail detector to catch Text(..., color = ...primaryContainerSolid)",
        )
        assertTrue(
            findPrimaryContainerSolidForegroundUsages(
                "ButtonDefaults.outlinedButtonColors(contentColor = extended.primaryContainerSolid)",
            ).isNotEmpty(),
            "Expected guardrail detector to catch contentColor = ...primaryContainerSolid",
        )
        assertTrue(
            findPrimaryContainerSolidForegroundUsages(
                """
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extended.primaryContainerSolid,
                        contentColor = extended.onPrimaryContainerSolid,
                    ),
                ) {
                    Text(text = "Continue")
                }
                """.trimIndent(),
            ).isEmpty(),
            "Expected guardrail detector to allow primaryContainerSolid as containerColor",
        )
    }

    @Test
    fun `ui sources do not pass primaryContainerSolid as Text color or contentColor`() {
        val root = repoRoot()
        val uiSourceRoots =
            listOf(
                File(root, "app/src/main"),
                File(root, "core"),
                File(root, "feature"),
            )
        val violations = mutableListOf<String>()
        uiSourceRoots
            .filter(File::exists)
            .forEach { baseDir ->
                baseDir
                    .walkTopDown()
                    .filter { file ->
                        file.isFile &&
                            file.extension == "kt" &&
                            file.path.contains("${File.separator}src${File.separator}main${File.separator}")
                    }.forEach { file ->
                        val source = file.readText()
                        findPrimaryContainerSolidForegroundUsages(source).forEach { match ->
                            val relativePath = file.relativeTo(root).path
                            violations += "$relativePath: $match"
                        }
                    }
            }
        assertTrue(
            violations.isEmpty(),
            "primaryContainerSolid must only be used as a filled container background, not foreground text or contentColor:\n" +
                violations.joinToString("\n"),
        )
    }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    private fun findPrimaryContainerSolidForegroundUsages(source: String): List<String> {
        val findings = mutableListOf<String>()
        val contentColorRegex = Regex("""\bcontentColor\s*=\s*[^,\n)]*\bprimaryContainerSolid\b""")
        contentColorRegex.findAll(source).forEach { match ->
            findings += match.value.trim()
        }

        val textCallRegex = Regex("""\bText\s*\(""")
        val textColorRegex = Regex("""\bcolor\s*=\s*[^,\n)]*\bprimaryContainerSolid\b""")
        textCallRegex.findAll(source).forEach { match ->
            val openParenIndex = match.range.last
            var depth = 1
            var index = openParenIndex + 1
            while (index < source.length && depth > 0) {
                when (source[index]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                index++
            }
            val args = source.substring(openParenIndex + 1, (index - 1).coerceAtLeast(openParenIndex + 1))
            textColorRegex.find(args)?.let { colorMatch ->
                findings += "Text(..., ${colorMatch.value.trim()})"
            }
        }
        return findings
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

class ThemeBoundaryAndOverlayContrastTest {
    private val matrices =
        listOf(
            Triple("Light", LightColors, LightExtendedColors),
            Triple("Dark", DarkColors, DarkExtendedColors),
            Triple("AMOLED", AmoledColors, AmoledExtendedColors),
        )

    @Test
    fun `outboundAttachmentBorder and destructiveControlBorder meet WCAG 2_2 AA across themes`() {
        matrices.forEach { (name, scheme, extended) ->
            assertEquals(1f, extended.outboundAttachmentBorder.alpha, "$name outboundAttachmentBorder must be opaque")
            assertContrast(
                "$name: outboundAttachmentBorder on outboundAttachment.container",
                extended.outboundAttachmentBorder,
                extended.outboundAttachment.container,
                3.0,
            )
            assertEquals(1f, extended.destructiveControlBorder.alpha, "$name destructiveControlBorder must be opaque")
            assertContrast(
                "$name: destructiveControlBorder on surfaceContainerLow",
                extended.destructiveControlBorder,
                scheme.surfaceContainerLow,
                3.0,
            )
            assertContrast(
                "$name: destructiveControlBorder on errorContainer",
                extended.destructiveControlBorder,
                scheme.errorContainer,
                3.0,
            )
        }
    }

    @Test
    fun `activeNavIndicatorBorder, progress tracks, and mediaOverlay meet WCAG 2_2 AA across themes`() {
        matrices.forEach { (name, scheme, extended) ->
            assertEquals(1f, extended.activeNavIndicatorBorder.alpha, "$name activeNavIndicatorBorder must be opaque")
            assertContrast(
                "$name: activeNavIndicatorBorder on surfaceContainerLow",
                extended.activeNavIndicatorBorder,
                scheme.surfaceContainerLow,
                3.0,
            )
            assertContrast(
                "$name: activeNavIndicatorBorder on secondaryContainer",
                extended.activeNavIndicatorBorder,
                scheme.secondaryContainer,
                3.0,
            )
            assertContrast(
                "$name: bordered linear progress outer border on surfaceContainerLowest",
                extended.controlBorder,
                scheme.surfaceContainerLowest,
                3.0,
            )
            assertContrast(
                "$name: linear progress fill on surfaceContainerHigh track interior",
                scheme.primary,
                scheme.surfaceContainerHigh,
                3.0,
            )
            assertEquals(1f, extended.mediaOverlay.content.alpha, "$name mediaOverlay.content must be opaque")
            assertContrast(
                "$name: mediaOverlay.content over #FFFFFF scrim",
                extended.mediaOverlay.content,
                extended.mediaOverlay.container.compositeOver(Color.White),
                4.5,
            )
            assertContrast(
                "$name: mediaOverlay.content over #000000 scrim",
                extended.mediaOverlay.content,
                extended.mediaOverlay.container.compositeOver(Color.Black),
                4.5,
            )
        }
    }

    @Test
    fun `mediaOverlay accent and border tokens meet WCAG 2_2 AA over white, mid-gray, and black photos`() {
        val photoBackdrops =
            listOf(
                "#FFFFFF" to Color.White,
                "#808080" to Color(0xFF808080),
                "#000000" to Color.Black,
            )
        matrices.forEach { (name, _, extended) ->
            val overlay = extended.mediaOverlay
            assertEquals(1f, overlay.accent.container.alpha, "$name mediaOverlay.accent.container must be opaque")
            assertEquals(1f, overlay.accent.content.alpha, "$name mediaOverlay.accent.content must be opaque")
            assertEquals(1f, overlay.border.alpha, "$name mediaOverlay.border must be opaque")
            assertContrast(
                "$name: mediaOverlay.accent.content on mediaOverlay.accent.container",
                overlay.accent.content,
                overlay.accent.container,
                4.5,
            )
            photoBackdrops.forEach { (photoLabel, photoColor) ->
                val overlayBackground = overlay.container.compositeOver(photoColor)
                val unselectedChipFill = Color.White.copy(alpha = 0.14f).compositeOver(overlayBackground)
                assertContrast(
                    "$name: mediaOverlay.accent.container on mediaOverlay.container over $photoLabel photo",
                    overlay.accent.container,
                    overlayBackground,
                    3.0,
                )
                assertContrast(
                    "$name: mediaOverlay.border on mediaOverlay.container over $photoLabel photo",
                    overlay.border,
                    overlayBackground,
                    3.0,
                )
                assertContrast(
                    "$name: mediaOverlay.border on 14% white unselected chip fill over $photoLabel photo",
                    overlay.border,
                    unselectedChipFill,
                    3.0,
                )
            }
        }
    }

    @Test
    fun `chat theme swatch border tokens meet WCAG 2_2 AA across Light, Dark, and AMOLED`() {
        matrices.forEach { (name, scheme, _) ->
            assertEquals(1f, scheme.outline.alpha, "$name outline must be opaque")
            assertEquals(1f, scheme.onSecondaryContainer.alpha, "$name onSecondaryContainer must be opaque")
            assertEquals(1f, scheme.onSurface.alpha, "$name onSurface must be opaque")
            assertContrast(
                "$name: swatch unselected border (outline) on surfaceContainerLow",
                scheme.outline,
                scheme.surfaceContainerLow,
                3.0,
            )
            assertContrast(
                "$name: swatch selected border (onSecondaryContainer) on secondaryContainer",
                scheme.onSecondaryContainer,
                scheme.secondaryContainer,
                3.0,
            )
            assertContrast(
                "$name: swatch border fallback (onSurface) on surfaceContainerLow",
                scheme.onSurface,
                scheme.surfaceContainerLow,
                3.0,
            )
            assertContrast(
                "$name: swatch border fallback (onSurface) on secondaryContainer",
                scheme.onSurface,
                scheme.secondaryContainer,
                3.0,
            )
        }
    }

    @Test
    fun `thread gallery checkbox scrim and icon meet WCAG 2_2 AA over white and black photos`() {
        val checkboxScrim = Color.Black.copy(alpha = 0.55f)
        val scrimOverWhite = checkboxScrim.compositeOver(Color.White)
        val scrimOverBlack = checkboxScrim.compositeOver(Color.Black)

        matrices.forEach { (name, scheme, _) ->
            assertContrast(
                "$name: gallery checkbox scrim boundary over #FFFFFF photo",
                scrimOverWhite,
                Color.White,
                3.0,
            )
            assertContrast(
                "$name: gallery checkbox icon (White) on dark scrim over #FFFFFF photo",
                Color.White,
                scrimOverWhite,
                3.0,
            )
            assertContrast(
                "$name: gallery checkbox icon (White) on dark scrim over #000000 photo",
                Color.White,
                scrimOverBlack,
                3.0,
            )
            assertContrast(
                "$name: primary badge content (onPrimary) on solid primary",
                scheme.onPrimary,
                scheme.primary,
                3.0,
            )
        }
    }

    private fun assertContrast(
        label: String,
        foreground: Color,
        background: Color,
        minimumRatio: Double,
    ) {
        val l1 = luminance(foreground)
        val l2 = luminance(background)
        val ratio = (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
        assertTrue(
            ratio >= minimumRatio,
            "Contrast failure for $label: got ${"%.2f".format(ratio)}:1, expected >= $minimumRatio:1",
        )
    }

    private fun luminance(color: Color): Double =
        0.2126 * linearize(color.red.toDouble()) +
            0.7152 * linearize(color.green.toDouble()) +
            0.0722 * linearize(color.blue.toDouble())

    private fun linearize(channel: Double): Double = if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}

class QuoteAndInteractiveChipGuardrailTest {
    private val matrices =
        listOf(
            Triple("Light", LightColors, LightExtendedColors),
            Triple("Dark", DarkColors, DarkExtendedColors),
            Triple("AMOLED", AmoledColors, AmoledExtendedColors),
        )

    @Test
    fun `outbound QuotedMessageCard default palette meets WCAG 2_2 AA across Light, Dark, and AMOLED`() {
        matrices.forEach { (name, _, extended) ->
            val bubbleBg = extended.prominentContainer.container
            val contentColor = extended.prominentContainer.content
            val quoteBg = contentColor.copy(alpha = 0.10f).compositeOver(bubbleBg)
            assertContrast(
                "$name: outbound QuotedMessageCard opaque content on 0.10f tint",
                contentColor,
                quoteBg,
                4.5,
            )

            val legacyQuoteBg = contentColor.copy(alpha = 0.14f).compositeOver(bubbleBg)
            val legacyQuoteFg = contentColor.copy(alpha = 0.92f).compositeOver(legacyQuoteBg)
            assertTrue(
                contrastRatio(legacyQuoteFg, legacyQuoteBg) < 4.5,
                "Expected legacy $name outbound QuotedMessageCard (0.92f on 0.14f) to fail 4.5:1",
            )
        }
    }

    @Test
    fun `delivery mode card and recipient chip borders meet WCAG 2_2 AA across Light, Dark, and AMOLED`() {
        matrices.forEach { (name, scheme, extended) ->
            assertContrast(
                "$name: QuietHoursDeliveryModeSelector selected border (primary) on secondaryContainer",
                scheme.primary,
                scheme.secondaryContainer,
                3.0,
            )
            assertContrast(
                "$name: QuietHoursDeliveryModeSelector unselected border (controlBorder) on surfaceContainerLow",
                extended.controlBorder,
                scheme.surfaceContainerLow,
                3.0,
            )
            assertContrast(
                "$name: ComposeRecipientInputChip border (controlBorder) on surface",
                extended.controlBorder,
                scheme.surface,
                3.0,
            )
            assertContrast(
                "$name: ComposeRecipientInputChip border (controlBorder) on surfaceContainerLow",
                extended.controlBorder,
                scheme.surfaceContainerLow,
                3.0,
            )
        }
    }

    @Test
    fun `raw FilterChip and interactive outlineVariant border detectors catch violations and allow compliant code`() {
        assertTrue(
            findRawFilterChipCalls("FilterChip(selected = true, onClick = {}, label = {})").isNotEmpty(),
            "Expected detector to catch raw FilterChip(",
        )
        assertTrue(
            findRawFilterChipCalls("PrivateSmsFilterChip(selected = true, onClick = {}, label = {})").isEmpty(),
            "Expected detector to allow PrivateSmsFilterChip(",
        )
        assertTrue(
            findInteractiveOutlineVariantBorders(
                """
                Surface(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.selectable(selected = true, role = Role.RadioButton, onClick = {}),
                )
                """.trimIndent(),
            ).isNotEmpty(),
            "Expected detector to catch selectable Surface with outlineVariant border",
        )
        assertTrue(
            findInteractiveOutlineVariantBorders(
                """
                Surface(
                    shape = InputChipDefaults.shape,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                )
                """.trimIndent(),
            ).isNotEmpty(),
            "Expected detector to catch InputChip Surface with outlineVariant border",
        )
        assertTrue(
            findInteractiveOutlineVariantBorders(
                """
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                )
                """.trimIndent(),
            ).isEmpty(),
            "Expected detector to allow decorative non-interactive card borders",
        )
        assertTrue(
            findInteractiveOutlineVariantBorders(
                """
                Surface(
                    shape = InputChipDefaults.shape,
                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                )
                """.trimIndent(),
            ).isEmpty(),
            "Expected detector to allow controlBorder on interactive InputChip Surface",
        )
    }

    @Test
    fun `clickable Surface outlineVariant border detector catches onClick and clickable controls while allowing dividers`() {
        assertTrue(
            findInteractiveOutlineVariantBorders(
                """
                Surface(
                    onClick = {},
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                )
                """.trimIndent(),
            ).isNotEmpty(),
            "Expected detector to catch clickable Surface(onClick = ...) with outlineVariant border",
        )
        assertTrue(
            findInteractiveOutlineVariantBorders(
                """
                Surface(
                    border = BorderStroke(1.dp, colors.outlineVariant),
                    modifier = Modifier.clickable(onClick = {}),
                )
                """.trimIndent(),
            ).isNotEmpty(),
            "Expected detector to catch .clickable() Surface with outlineVariant border",
        )
        assertTrue(
            findInteractiveOutlineVariantBorders(
                """
                val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                Surface(
                    modifier = Modifier.selectable(selected = selected, onClick = {}),
                    border = BorderStroke(width = 1.dp, color = borderColor),
                )
                """.trimIndent(),
            ).isNotEmpty(),
            "Expected detector to catch indirect local-variable outlineVariant border on selectable Surface",
        )
        assertTrue(
            findInteractiveOutlineVariantBorders(
                """
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                )
                """.trimIndent(),
            ).isEmpty(),
            "Expected detector to allow decorative dividers and non-interactive card borders",
        )
    }

    @Test
    fun `raw AssistChip detector catches raw AssistChip calls and allows PrivateSmsActionChip`() {
        assertTrue(
            findRawAssistChipCalls("AssistChip(onClick = {}, label = {})").isNotEmpty(),
            "Expected detector to catch raw AssistChip(",
        )
        assertTrue(
            findRawAssistChipCalls("PrivateSmsActionChip(onClick = {}, label = {})").isEmpty(),
            "Expected detector to allow PrivateSmsActionChip(",
        )
    }

    @Test
    fun `ui sources outside core designsystem do not call raw FilterChip`() {
        val root = repoRoot()
        val violations = mutableListOf<String>()
        mainUiKotlinFiles(root).forEach { file ->
            val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            if (!relativePath.startsWith("core/designsystem/")) {
                findRawFilterChipCalls(file.readText()).forEach { match ->
                    violations += "$relativePath: $match"
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            "Raw FilterChip() calls outside :core:designsystem are forbidden; " +
                "use PrivateSmsFilterChip or PrivateSmsSingleSelectChipGroup:\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun `ui sources outside core designsystem do not call raw AssistChip`() {
        val root = repoRoot()
        val violations = mutableListOf<String>()
        mainUiKotlinFiles(root).forEach { file ->
            val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            if (!relativePath.startsWith("core/designsystem/")) {
                findRawAssistChipCalls(file.readText()).forEach { match ->
                    violations += "$relativePath: $match"
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            "Raw AssistChip() calls outside :core:designsystem are forbidden; " +
                "use PrivateSmsActionChip:\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun `ui sources do not use outlineVariant borders on interactive chip or selectable controls`() {
        val root = repoRoot()
        val violations = mutableListOf<String>()
        mainUiKotlinFiles(root).forEach { file ->
            val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            findInteractiveOutlineVariantBorders(file.readText()).forEach { match ->
                violations += "$relativePath: $match"
            }
        }
        assertTrue(
            violations.isEmpty(),
            "Interactive chip and selectable controls must use controlBorder/primary instead of outlineVariant:\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun `controlBorder meets 3_0 non-text contrast against surfaceContainerHigh across Light, Dark, and AMOLED`() {
        val matrices =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("AMOLED", AmoledColors, AmoledExtendedColors),
            )
        matrices.forEach { (themeName, scheme, extended) ->
            val ratio = contrastRatio(extended.controlBorder, scheme.surfaceContainerHigh)
            assertTrue(
                ratio >= 3.0,
                "$themeName controlBorder vs surfaceContainerHigh contrast ratio was $ratio (expected >= 3.0)",
            )
        }
    }

    @Test
    fun `findInteractiveOutlineVariantBorders detects conditional BorderStroke with outlineVariant`() {
        val sample =
            """
            @Composable
            fun Sample(isSelected: Boolean) {
                Surface(
                    border =
                        BorderStroke(
                            width = 1.dp,
                            color =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                        ),
                    modifier = Modifier.selectable(selected = isSelected, onClick = {}),
                ) {}
                OutlinedButton(
                    onClick = {},
                    border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                ) {}
                Surface(
                    border =
                        if (isSelected) {
                            PrivateSmsInteractiveSurfaceDefaults.prominentBorder()
                        } else {
                            PrivateSmsInteractiveSurfaceDefaults.border()
                        },
                    modifier = Modifier.selectable(selected = isSelected, onClick = {}),
                ) {}
            }
            """.trimIndent()

        val findings = findInteractiveOutlineVariantBorders(sample)
        assertEquals(2, findings.size, "Expected 2 conditional outlineVariant border findings, got: $findings")
    }

    @Test
    fun `findInteractiveOutlineVariantBorders detects direct and indirect OutlinedButton outlineVariant borders`() {
        val sample =
            """
            @Composable
            fun Sample() {
                val subtleBorder = MaterialTheme.colorScheme.outlineVariant
                OutlinedButton(
                    onClick = {},
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {}
                OutlinedButton(
                    onClick = {},
                    border = BorderStroke(1.dp, subtleBorder),
                ) {}
                OutlinedButton(
                    onClick = {},
                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                ) {}
            }
            """.trimIndent()
        val findings = findInteractiveOutlineVariantBorders(sample)
        assertEquals(
            listOf(
                "OutlinedButton(..., border = BorderStroke(..., outlineVariant))",
                "OutlinedButton(..., border = BorderStroke(..., subtleBorder /* outlineVariant */))",
            ),
            findings,
        )
    }

    private fun mainUiKotlinFiles(root: File): List<File> =
        listOf(File(root, "app/src/main"), File(root, "core"), File(root, "feature"))
            .filter(File::exists)
            .flatMap { baseDir ->
                baseDir
                    .walkTopDown()
                    .filter { file ->
                        file.isFile &&
                            file.extension == "kt" &&
                            file.path.contains("${File.separator}src${File.separator}main${File.separator}")
                    }.toList()
            }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    private fun findRawFilterChipCalls(source: String): List<String> =
        Regex("""(?<![A-Za-z0-9_])FilterChip\s*\(""")
            .findAll(source)
            .map { it.value.trim() }
            .toList()

    private fun findRawAssistChipCalls(source: String): List<String> =
        Regex("""(?<![A-Za-z0-9_])AssistChip\s*\(""")
            .findAll(source)
            .map { it.value.trim() }
            .toList()

    private fun findInteractiveOutlineVariantBorders(source: String): List<String> {
        val findings = mutableListOf<String>()
        val borderStrokeCallRegex = Regex("""\bBorderStroke\s*\(""")
        val outlineVariantTokenRegex = Regex("""\boutlineVariant\b""")
        val interactiveControlRegex =
            Regex("""(\bonClick\s*=|\.clickable\s*\(|\.selectable\s*\(|\.toggleable\s*\(|InputChipDefaults\.shape)""")
        val indirectOutlineVars = findLocalOutlineVariantVars(source)
        extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])Surface\s*\(""")).forEach { args ->
            if (!interactiveControlRegex.containsMatchIn(args)) return@forEach
            val hasDirectOutlineVariant =
                extractCallBlocks(args, borderStrokeCallRegex).any { borderArgs ->
                    outlineVariantTokenRegex.containsMatchIn(borderArgs)
                }
            if (hasDirectOutlineVariant) {
                findings += "Surface(..., border = BorderStroke(..., outlineVariant))"
            } else {
                findIndirectOutlineVariantBorder(args, indirectOutlineVars)?.let { findings += it }
            }
        }
        extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])OutlinedButton\s*\(""")).forEach { args ->
            val hasDirectOutlineVariant =
                extractCallBlocks(args, borderStrokeCallRegex).any { borderArgs ->
                    outlineVariantTokenRegex.containsMatchIn(borderArgs)
                }
            if (hasDirectOutlineVariant) {
                findings += "OutlinedButton(..., border = BorderStroke(..., outlineVariant))"
            } else {
                findIndirectOutlineVariantBorder(args, indirectOutlineVars, controlName = "OutlinedButton")
                    ?.let { findings += it }
            }
        }
        val chipBorderCallRegex = Regex("""(?:FilterChipDefaults\.filterChipBorder|InputChipDefaults\.inputChipBorder)\s*\(""")
        extractCallBlocks(source, chipBorderCallRegex).forEach { args ->
            if (outlineVariantTokenRegex.containsMatchIn(args)) {
                findings += "ChipDefaults.*ChipBorder(..., outlineVariant)"
            }
        }
        return findings
    }

    private fun findIndirectOutlineVariantBorder(
        controlArgs: String,
        indirectOutlineVars: Set<String>,
        controlName: String = "Surface",
    ): String? {
        if (indirectOutlineVars.isEmpty()) return null
        return extractCallBlocks(controlArgs, Regex("""\bBorderStroke\s*\(""")).firstNotNullOfOrNull { borderArgs ->
            indirectOutlineVars
                .firstOrNull { varName -> Regex("""\b${Regex.escape(varName)}\b""").containsMatchIn(borderArgs) }
                ?.let { matchedVar -> "$controlName(..., border = BorderStroke(..., $matchedVar /* outlineVariant */))" }
        }
    }

    private fun findLocalOutlineVariantVars(source: String): Set<String> {
        if (!source.contains("outlineVariant")) return emptySet()
        val declRegex = Regex("""\bval\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::[^=]+)?=""")
        val boundaryRegex = Regex("""\n\s*(?:val |var |fun |@Composable|Surface\s*\(|OutlinedButton\s*\()""")
        return declRegex
            .findAll(source)
            .mapNotNull { match ->
                val varName = match.groupValues[1]
                val tail = source.substring(match.range.last + 1, (match.range.last + 301).coerceAtMost(source.length))
                val snippet = boundaryRegex.find(tail)?.let { tail.substring(0, it.range.first) } ?: tail
                if (Regex("""\boutlineVariant\b""").containsMatchIn(snippet)) varName else null
            }.toSet()
    }

    private fun extractCallBlocks(
        source: String,
        callRegex: Regex,
    ): List<String> =
        callRegex
            .findAll(source)
            .map { match ->
                val openParenIndex = match.range.last
                var depth = 1
                var index = openParenIndex + 1
                while (index < source.length && depth > 0) {
                    when (source[index]) {
                        '(' -> depth++
                        ')' -> depth--
                    }
                    index++
                }
                source.substring(openParenIndex + 1, (index - 1).coerceAtLeast(openParenIndex + 1))
            }.toList()

    private fun assertContrast(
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
        val l1 = luminance(foreground)
        val l2 = luminance(background)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun luminance(color: Color): Double =
        0.2126 * linearize(color.red.toDouble()) +
            0.7152 * linearize(color.green.toDouble()) +
            0.0722 * linearize(color.blue.toDouble())

    private fun linearize(channel: Double): Double = if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}

class NonTextContrastGuardrailTest {
    private val matrices =
        listOf(
            Triple("Light", LightColors, LightExtendedColors),
            Triple("Dark", DarkColors, DarkExtendedColors),
            Triple("AMOLED", AmoledColors, AmoledExtendedColors),
        )

    @Test
    fun `bubble action chip, interactive row, progress track, and destructive outlined button tokens meet WCAG 2_2 AA`() {
        matrices.forEach { (name, scheme, extended) ->
            val outboundChip = PrivateSmsBubbleActionChipDefaults.resolveColors(true, scheme, extended)
            assertContrast("$name: outbound bubble chip text on fill", outboundChip.contentColor, outboundChip.containerColor, 4.5)
            assertContrast("$name: outbound bubble chip border on primaryContainer", outboundChip.borderColor, scheme.primaryContainer, 3.0)
            assertContrast("$name: outbound bubble chip border on chip fill", outboundChip.borderColor, outboundChip.containerColor, 3.0)

            val inboundChip = PrivateSmsBubbleActionChipDefaults.resolveColors(false, scheme, extended)
            assertContrast("$name: inbound bubble chip text on fill", inboundChip.contentColor, inboundChip.containerColor, 4.5)
            assertContrast(
                "$name: inbound bubble chip border on surfaceContainerHigh",
                inboundChip.borderColor,
                scheme.surfaceContainerHigh,
                3.0,
            )
            assertContrast(
                "$name: inbound bubble chip border on highlighted secondaryContainer",
                inboundChip.borderColor,
                scheme.secondaryContainer,
                3.0,
            )

            val rowBorder = PrivateSmsInteractiveSurfaceDefaults.resolveBorderColor(extended)
            assertContrast("$name: interactive row border on surface", rowBorder, scheme.surface, 3.0)
            assertContrast("$name: interactive row border on surfaceContainerLowest", rowBorder, scheme.surfaceContainerLowest, 3.0)
            assertContrast("$name: interactive row border on surfaceContainerLow", rowBorder, scheme.surfaceContainerLow, 3.0)

            val selectedCardBg = scheme.secondaryContainer.copy(alpha = 0.35f).compositeOver(scheme.surface)
            assertContrast("$name: progress track border on unselected card", extended.controlBorder, scheme.surfaceContainerLowest, 3.0)
            assertContrast("$name: progress track border on selected card", extended.controlBorder, selectedCardBg, 3.0)
            assertContrast("$name: destructive outlined button border on surfaceLowest", scheme.error, extended.surfaceLowest, 3.0)
        }
    }

    @Test
    fun `migrated onboarding, passbook, and settings control token pairs meet WCAG 2_2 AA across themes`() {
        matrices.forEach { (name, scheme, extended) ->
            assertContrast("$name: primaryAction fill on surface", extended.primaryAction.container, scheme.surface, 3.0)
            assertContrast("$name: primaryAction text on fill", extended.primaryAction.content, extended.primaryAction.container, 4.5)
            assertContrast("$name: selected chip primary border on surface", scheme.primary, scheme.surface, 3.0)
            assertContrast("$name: selected chip primary border on surfaceContainerLow", scheme.primary, scheme.surfaceContainerLow, 3.0)
            assertContrast("$name: selected chip primary border on secondaryContainer", scheme.primary, scheme.secondaryContainer, 3.0)
            assertContrast("$name: selected chip text on secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer, 4.5)
            assertContrast("$name: outlined button primary text on surfaceContainerLow", scheme.primary, scheme.surfaceContainerLow, 4.5)
            assertContrast("$name: unselected chip text on surfaceContainerLow", scheme.onSurfaceVariant, scheme.surfaceContainerLow, 4.5)
        }
        assertContrast(
            "Dark: controlBorder on secondaryContainer",
            DarkExtendedColors.controlBorder,
            DarkColors.secondaryContainer,
            3.0,
        )
        assertContrast(
            "AMOLED: controlBorder on secondaryContainer",
            AmoledExtendedColors.controlBorder,
            AmoledColors.secondaryContainer,
            3.0,
        )
    }

    @Test
    fun `wave N305 primary, tonal button, and interactive card tokens meet WCAG 2_2 AA across themes`() {
        matrices.forEach { (name, scheme, extended) ->
            // PrivateSmsPrimaryButton: primaryAction fill >= 3.0:1 against neutral surfaces + errorContainer, text >= 4.5:1
            val primaryParentSurfaces =
                listOf(
                    "surface" to scheme.surface,
                    "surfaceContainerLowest" to scheme.surfaceContainerLowest,
                    "surfaceContainerLow" to scheme.surfaceContainerLow,
                    "surfaceContainer" to scheme.surfaceContainer,
                    "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                    "errorContainer" to scheme.errorContainer,
                )
            primaryParentSurfaces.forEach { (surfaceName, bg) ->
                assertContrast("$name: PrivateSmsPrimaryButton fill on $surfaceName", extended.primaryAction.container, bg, 3.0)
            }
            assertContrast(
                "$name: PrivateSmsPrimaryButton label on fill",
                extended.primaryAction.content,
                extended.primaryAction.container,
                4.5,
            )

            // PrivateSmsTonalButton: secondaryContainer/onSecondaryContainer text >= 4.5:1,
            // opaque onSecondaryContainer border >= 3.0:1 against inner fill and all outer neutral surfaces
            assertContrast(
                "$name: PrivateSmsTonalButton label on secondaryContainer",
                scheme.onSecondaryContainer,
                scheme.secondaryContainer,
                4.5,
            )
            assertContrast(
                "$name: PrivateSmsTonalButton border on secondaryContainer",
                scheme.onSecondaryContainer,
                scheme.secondaryContainer,
                3.0,
            )
            val tonalOuterSurfaces =
                listOf(
                    "surface" to scheme.surface,
                    "surfaceContainerLowest" to scheme.surfaceContainerLowest,
                    "surfaceContainerLow" to scheme.surfaceContainerLow,
                    "surfaceContainer" to scheme.surfaceContainer,
                    "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                    "surfaceContainerHighest" to scheme.surfaceContainerHighest,
                )
            tonalOuterSurfaces.forEach { (surfaceName, bg) ->
                assertContrast("$name: PrivateSmsTonalButton border on $surfaceName", scheme.onSecondaryContainer, bg, 3.0)
            }

            // BackupHubCategoryCard / AppIconDisguiseSelectorSection / PrivateSmsInteractiveSurfaceDefaults.border() (controlBorder)
            val cardBorder = PrivateSmsInteractiveSurfaceDefaults.resolveBorderColor(extended)
            assertContrast("$name: BackupHubCategoryCard controlBorder on surface", cardBorder, scheme.surface, 3.0)
            assertContrast("$name: BackupHubCategoryCard controlBorder on surfaceContainerLow", cardBorder, scheme.surfaceContainerLow, 3.0)
            assertContrast(
                "$name: AppIconDisguiseSelectorSection controlBorder on extended.surfaceLowest",
                cardBorder,
                extended.surfaceLowest,
                3.0,
            )

            // ConversationHeaderAutoDeleteBadge / PrivateSmsInteractiveSurfaceDefaults tonal tokens
            assertEquals(1f, scheme.secondaryContainer.alpha, "$name secondaryContainer must be opaque")
            assertEquals(1f, scheme.onSecondaryContainer.alpha, "$name onSecondaryContainer must be opaque")
            assertContrast("$name: onSecondaryContainer on secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer, 4.5)
        }
    }

    @Test
    fun `expanded non-text contrast detectors catch cardBorder, raw FilledTonalButton, and borderless container Button`() {
        val clickableCardBorder = "Surface(modifier = Modifier.clickable(onClick = {}), border = BorderStroke(1.dp, extended.cardBorder))"
        val staticCardBorder = "Surface(shape = MaterialTheme.shapes.large, border = BorderStroke(1.dp, extended.cardBorder))"
        assertTrue(
            NonTextContrastDetectors.findInteractiveCardBorderSurfaces(clickableCardBorder).isNotEmpty(),
            "Expected detector to catch clickable Surface with extended.cardBorder",
        )
        assertTrue(
            NonTextContrastDetectors.findInteractiveCardBorderSurfaces(staticCardBorder).isEmpty(),
            "Expected detector to allow non-interactive decorative card with extended.cardBorder",
        )

        val rawTonal = "FilledTonalButton(onClick = {}, modifier = Modifier.testTag(\"reveal\")) { Text(\"Show\") }"
        val sharedTonal = "PrivateSmsTonalButton(onClick = {}, modifier = Modifier.testTag(\"reveal\")) { Text(\"Show\") }"
        assertTrue(
            NonTextContrastDetectors.findRawFilledTonalButtons(rawTonal).isNotEmpty(),
            "Expected detector to catch raw FilledTonalButton(",
        )
        assertTrue(
            NonTextContrastDetectors.findRawFilledTonalButtons(sharedTonal).isEmpty(),
            "Expected detector to allow PrivateSmsTonalButton(",
        )

        val primaryContainerBtn =
            "Button(onClick = {}, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {}"
        val secondaryContainerBtn =
            "Button(onClick = {}, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {}"
        val borderedContainerBtn =
            "Button(onClick = {}, border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSecondaryContainer), " +
                "colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {}"
        val primaryActionBtn =
            "PrivateSmsPrimaryButton(onClick = {}, colorPair = LocalPrivateSmsExtendedColors.current.primaryAction) {}"
        assertTrue(
            NonTextContrastDetectors.findBorderlessContainerButtons(primaryContainerBtn).isNotEmpty(),
            "Expected detector to catch borderless Button using primaryContainer",
        )
        assertTrue(
            NonTextContrastDetectors.findBorderlessContainerButtons(secondaryContainerBtn).isNotEmpty(),
            "Expected detector to catch borderless Button using secondaryContainer",
        )
        assertTrue(
            NonTextContrastDetectors.findBorderlessContainerButtons(borderedContainerBtn).isEmpty(),
            "Expected detector to allow Button with explicit border",
        )
        assertTrue(
            NonTextContrastDetectors.findBorderlessContainerButtons(primaryActionBtn).isEmpty(),
            "Expected detector to allow PrivateSmsPrimaryButton with primaryAction",
        )
    }

    @Test
    fun `ui sources enforce expanded cardBorder, FilledTonalButton, and container Button guardrails`() {
        val root = repoRoot()
        val filesOutsideDesignSystem =
            mainUiKotlinFiles(root).filterNot { file ->
                file
                    .relativeTo(root)
                    .path
                    .replace(File.separatorChar, '/')
                    .startsWith("core/designsystem/")
            }
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = filesOutsideDesignSystem,
            detector = NonTextContrastDetectors::findInteractiveCardBorderSurfaces,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_INTERACTIVE_CARD_BORDER_COUNTS,
            guidance =
                "Interactive Surface calls outside :core:designsystem must not use cardBorder; " +
                    "use PrivateSmsInteractiveSurfaceDefaults.border()",
        )
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = filesOutsideDesignSystem,
            detector = NonTextContrastDetectors::findRawFilledTonalButtons,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_RAW_FILLED_TONAL_BUTTON_COUNTS,
            guidance = "Raw FilledTonalButton calls outside :core:designsystem are forbidden; use PrivateSmsTonalButton",
        )
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = filesOutsideDesignSystem,
            detector = NonTextContrastDetectors::findBorderlessContainerButtons,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_BORDERLESS_CONTAINER_BUTTON_COUNTS,
            guidance =
                "Borderless Button calls using primaryContainer or secondaryContainer outside :core:designsystem are forbidden; " +
                    "use PrivateSmsPrimaryButton or PrivateSmsTonalButton",
        )
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = mainUiKotlinFiles(root),
            detector = NonTextContrastDetectors::findTranslucentPrimaryContainerWithOnPrimaryContainer,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_TRANSLUCENT_PRIMARY_CONTAINER_COUNTS,
            guidance =
                "Translucent primaryContainer.copy(alpha = ...) behind onPrimaryContainer text is forbidden; " +
                    "use opaque PrivateSmsInteractiveSurfaceDefaults.tonalContainerColor() / tonalContentColor()",
        )
    }

    @Test
    fun `FAB, tonal surface, and prominent surface tokens meet WCAG 2_2 AA`() {
        matrices.forEach { (name, scheme, extended) ->
            val isDark = name != "Light"

            // Prominent FAB & primaryContainer interactive surface border (1.dp primary)
            val prominentBorder = PrivateSmsInteractiveSurfaceDefaults.resolveProminentBorderColor(scheme)
            assertContrast(
                "$name: prominentContainer text on fill",
                extended.prominentContainer.content,
                extended.prominentContainer.container,
                4.5,
            )
            if (isDark) {
                assertContrast(
                    "$name: prominentBorder on primaryContainer",
                    prominentBorder,
                    extended.prominentContainer.container,
                    3.0,
                )
            } else {
                assertContrast(
                    "$name: primaryContainer fill on surface",
                    extended.prominentContainer.container,
                    scheme.surface,
                    3.0,
                )
            }
            listOf(
                "surface" to scheme.surface,
                "surfaceContainerLowest" to scheme.surfaceContainerLowest,
                "surfaceContainerLow" to scheme.surfaceContainerLow,
                "surfaceContainer" to scheme.surfaceContainer,
            ).forEach { (surfaceName, bg) ->
                assertContrast("$name: prominentBorder on $surfaceName", prominentBorder, bg, 3.0)
            }

            // PrivateSmsInteractiveTonalSurface border (1.dp onSecondaryContainer)
            val tonalBorder = PrivateSmsInteractiveSurfaceDefaults.resolveTonalBorderColor(scheme)
            assertContrast("$name: tonal surface text on secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer, 4.5)
            assertContrast("$name: tonalBorder on secondaryContainer", tonalBorder, scheme.secondaryContainer, 3.0)
            listOf(
                "surface" to scheme.surface,
                "surfaceContainerLowest" to scheme.surfaceContainerLowest,
                "surfaceContainerLow" to scheme.surfaceContainerLow,
                "surfaceContainer" to scheme.surfaceContainer,
                "surfaceContainerHigh" to scheme.surfaceContainerHigh,
            ).forEach { (surfaceName, bg) ->
                assertContrast("$name: tonalBorder on $surfaceName", tonalBorder, bg, 3.0)
            }
        }
    }

    @Test
    fun `PIN keypad, dialog row, destructive button, and SIM fallback tokens meet WCAG 2_2 AA`() {
        matrices.forEach { (name, scheme, extended) ->
            val isDark = name != "Light"
            val rowBorder = PrivateSmsInteractiveSurfaceDefaults.resolveBorderColor(extended)
            assertContrast("$name: interactive row border on surfaceContainerHigh", rowBorder, scheme.surfaceContainerHigh, 3.0)

            assertContrast("$name: destructive button text on errorContainer", scheme.onErrorContainer, scheme.errorContainer, 4.5)
            assertContrast(
                "$name: destructiveControlBorder on errorContainer",
                extended.destructiveControlBorder,
                scheme.errorContainer,
                3.0,
            )
            assertContrast(
                "$name: destructiveControlBorder on surfaceContainerLow",
                extended.destructiveControlBorder,
                scheme.surfaceContainerLow,
                3.0,
            )

            assertContrast("$name: PIN keypad text on surfaceContainerLow", scheme.onSurface, extended.surfaceContainerLow, 4.5)
            assertContrast("$name: PIN keypad controlBorder on extended surfaceContainerLow", rowBorder, extended.surfaceContainerLow, 3.0)
            assertContrast("$name: PIN keypad controlBorder on surfaceContainerLow", rowBorder, scheme.surfaceContainerLow, 3.0)

            listOf(
                "defaultFallbackColors(isDark=$isDark)" to SimColorResolver.defaultFallbackColors(isDark),
                "defaultFallbackColors(colorScheme)" to SimColorResolver.defaultFallbackColors(scheme),
            ).forEach { (label, simColors) ->
                assertEquals(scheme.onSecondaryContainer, simColors.borderColor, "$name: $label must use onSecondaryContainer border")
                assertContrast("$name: $label text on container", simColors.contentColor, simColors.containerColor, 4.5)
                assertContrast("$name: $label border on secondaryContainer", simColors.borderColor, simColors.containerColor, 3.0)
                assertContrast("$name: $label border on surface", simColors.borderColor, scheme.surface, 3.0)
            }
        }
    }

    @Test
    fun `detectors catch raw FABs and borderless low-contrast Buttons`() {
        assertTrue(
            NonTextContrastDetectors.findRawFloatingActionButtons("FloatingActionButton(onClick = {}) {}").isNotEmpty(),
            "Expected detector to catch raw FloatingActionButton(",
        )
        assertTrue(
            NonTextContrastDetectors
                .findRawFloatingActionButtons("ExtendedFloatingActionButton(onClick = {}, icon = {}, text = {})")
                .isNotEmpty(),
            "Expected detector to catch raw ExtendedFloatingActionButton(",
        )
        assertTrue(
            NonTextContrastDetectors.findRawFloatingActionButtons("PrivateSmsFloatingActionButton(onClick = {}) {}").isEmpty(),
            "Expected detector to allow PrivateSmsFloatingActionButton(",
        )
        assertTrue(
            NonTextContrastDetectors
                .findRawFloatingActionButtons("PrivateSmsExtendedFloatingActionButton(onClick = {}, icon = {}, text = {})")
                .isEmpty(),
            "Expected detector to allow PrivateSmsExtendedFloatingActionButton(",
        )

        val borderlessErrorBtn =
            "Button(onClick = {}, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {}"
        val borderlessSurfaceBtn =
            "Button(onClick = {}, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {}"
        val borderedErrorBtn =
            "Button(onClick = {}, border = BorderStroke(1.dp, extended.destructiveControlBorder), " +
                "colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {}"
        assertTrue(
            NonTextContrastDetectors.findBorderlessLowContrastButtons(borderlessErrorBtn).isNotEmpty(),
            "Expected detector to catch borderless errorContainer Button",
        )
        assertTrue(
            NonTextContrastDetectors.findBorderlessLowContrastButtons(borderlessSurfaceBtn).isNotEmpty(),
            "Expected detector to catch borderless surfaceContainer Button",
        )
        assertTrue(
            NonTextContrastDetectors.findBorderlessLowContrastButtons(borderedErrorBtn).isEmpty(),
            "Expected detector to allow bordered errorContainer Button",
        )
    }

    @Test
    fun `detectors catch borderless interactive tonal surfaces and controlBorder on secondaryContainer`() {
        val borderlessSecondarySurface =
            "Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.clickable(onClick = {})) {}"
        val nullSelectedPrimarySurface =
            "Surface(color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer, " +
                "border = if (isSelected) null else BorderStroke(1.dp, controlBorder), " +
                "modifier = Modifier.selectable(selected = isSelected, onClick = {})) {}"
        val borderedPrimarySurface =
            "Surface(color = MaterialTheme.colorScheme.primaryContainer, " +
                "border = PrivateSmsInteractiveSurfaceDefaults.prominentBorder(), " +
                "modifier = Modifier.clickable(onClick = {})) {}"
        val decorativeSecondarySurface =
            "Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = CircleShape) {}"
        assertTrue(
            NonTextContrastDetectors.findBorderlessInteractiveTonalOrProminentSurfaces(borderlessSecondarySurface).isNotEmpty(),
            "Expected detector to catch borderless interactive secondaryContainer Surface",
        )
        assertTrue(
            NonTextContrastDetectors.findBorderlessInteractiveTonalOrProminentSurfaces(nullSelectedPrimarySurface).isNotEmpty(),
            "Expected detector to catch interactive primaryContainer Surface with null border branch",
        )
        assertTrue(
            NonTextContrastDetectors.findBorderlessInteractiveTonalOrProminentSurfaces(borderedPrimarySurface).isEmpty(),
            "Expected detector to allow bordered interactive primaryContainer Surface",
        )
        assertTrue(
            NonTextContrastDetectors.findBorderlessInteractiveTonalOrProminentSurfaces(decorativeSecondarySurface).isEmpty(),
            "Expected detector to allow non-interactive decorative secondaryContainer Surface",
        )

        val badSimChipColors =
            "SimChipColors(containerColor = colorScheme.secondaryContainer, contentColor = colorScheme.onSecondaryContainer, " +
                "borderColor = extendedColors.controlBorder)"
        val goodSimChipColors =
            "SimChipColors(containerColor = colorScheme.secondaryContainer, contentColor = colorScheme.onSecondaryContainer, " +
                "borderColor = colorScheme.onSecondaryContainer)"
        assertTrue(
            NonTextContrastDetectors.findControlBorderOnSecondaryContainer(badSimChipColors).isNotEmpty(),
            "Expected detector to catch controlBorder paired with secondaryContainer in SimChipColors",
        )
        assertTrue(
            NonTextContrastDetectors.findControlBorderOnSecondaryContainer(goodSimChipColors).isEmpty(),
            "Expected detector to allow onSecondaryContainer border in SimChipColors",
        )
    }

    @Test
    fun `detector catches raw OutlinedButton without border inside secondaryContainer Surface`() {
        val rawOutlinedInSecondarySurface =
            "Surface(color = MaterialTheme.colorScheme.secondaryContainer) { " +
                "OutlinedButton(onClick = {}) { Text(\"Close anyway\") } }"
        val privateSmsOutlinedInSecondarySurface =
            "Surface(color = MaterialTheme.colorScheme.secondaryContainer) { " +
                "PrivateSmsOutlinedButton(onClick = {}, " +
                "border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSecondaryContainer)) { Text(\"Close anyway\") } }"
        val borderedRawOutlinedInSecondarySurface =
            "Surface(color = MaterialTheme.colorScheme.secondaryContainer) { " +
                "OutlinedButton(onClick = {}, " +
                "border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSecondaryContainer)) { Text(\"Close anyway\") } }"
        assertTrue(
            NonTextContrastDetectors.findRawOutlinedButtonsOnSecondaryContainer(rawOutlinedInSecondarySurface).isNotEmpty(),
            "Expected detector to catch raw OutlinedButton without border inside secondaryContainer Surface",
        )
        assertTrue(
            NonTextContrastDetectors.findRawOutlinedButtonsOnSecondaryContainer(privateSmsOutlinedInSecondarySurface).isEmpty(),
            "Expected detector to allow PrivateSmsOutlinedButton with explicit border inside secondaryContainer Surface",
        )
        assertTrue(
            NonTextContrastDetectors.findRawOutlinedButtonsOnSecondaryContainer(borderedRawOutlinedInSecondarySurface).isEmpty(),
            "Expected detector to allow OutlinedButton with explicit border inside secondaryContainer Surface",
        )
    }

    @Test
    fun `ui sources enforce FAB, low-contrast Button, borderless Surface, and SimChipColors guardrails`() {
        val root = repoRoot()
        val allMainUiFiles = mainUiKotlinFiles(root)
        val filesOutsideDesignSystem =
            allMainUiFiles.filterNot { file ->
                file
                    .relativeTo(root)
                    .path
                    .replace(File.separatorChar, '/')
                    .startsWith("core/designsystem/")
            }
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = filesOutsideDesignSystem,
            detector = NonTextContrastDetectors::findRawFloatingActionButtons,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_RAW_FAB_COUNTS,
            guidance =
                "Raw FloatingActionButton / ExtendedFloatingActionButton calls outside :core:designsystem are forbidden; " +
                    "use PrivateSmsFloatingActionButton or PrivateSmsExtendedFloatingActionButton",
        )
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = allMainUiFiles,
            detector = NonTextContrastDetectors::findBorderlessLowContrastButtons,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_BORDERLESS_LOW_CONTRAST_BUTTON_COUNTS,
            guidance =
                "Borderless Button calls using errorContainer, surfaceContainer, surfaceContainerLow, primaryContainer, " +
                    "or secondaryContainer are forbidden; add a >= 3:1 border or use a shared PrivateSms*Button",
        )
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = filesOutsideDesignSystem,
            detector = NonTextContrastDetectors::findBorderlessInteractiveTonalOrProminentSurfaces,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_BORDERLESS_INTERACTIVE_TONAL_OR_PROMINENT_SURFACE_COUNTS,
            guidance =
                "Borderless interactive Surface calls using secondaryContainer, primaryContainer, or prominentContainer " +
                    "outside :core:designsystem are forbidden; use PrivateSmsInteractiveTonalSurface or prominentBorder()",
        )
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = allMainUiFiles,
            detector = NonTextContrastDetectors::findControlBorderOnSecondaryContainer,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_CONTROL_BORDER_ON_SECONDARY_CONTAINER_COUNTS,
            guidance =
                "Never pair controlBorder with secondaryContainer (2.96:1 in Dark/AMOLED); " +
                    "use onSecondaryContainer or primary instead",
        )
        NonTextContrastDetectors.assertRatchetedCounts(
            root = root,
            files = allMainUiFiles,
            detector = NonTextContrastDetectors::findRawOutlinedButtonsOnSecondaryContainer,
            legacyAllowlist = NonTextContrastDetectors.LEGACY_RAW_OUTLINED_BUTTON_ON_SECONDARY_CONTAINER_COUNTS,
            guidance =
                "Raw OutlinedButton without an explicit border inside secondaryContainer falls back to outline " +
                    "(2.96:1 in Dark/AMOLED); use PrivateSmsOutlinedButton with onSecondaryContainer or primary border",
        )
    }

    @Test
    fun `raw LinearProgressIndicator and alpha OutlinedButton border detectors catch violations and allow compliant code`() {
        assertTrue(
            findRawLinearProgressIndicatorCalls("LinearProgressIndicator(progress = { 0.5f })").isNotEmpty(),
            "Expected detector to catch raw LinearProgressIndicator(",
        )
        assertTrue(
            findRawLinearProgressIndicatorCalls("AccessibleProgressIndicator(contentDescription = \"50%\")").isEmpty(),
            "Expected detector to allow AccessibleProgressIndicator(",
        )
        assertTrue(
            findAlphaOutlinedButtonBorders(
                """
                OutlinedButton(
                    onClick = {},
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                )
                """.trimIndent(),
            ).isNotEmpty(),
            "Expected detector to catch alpha-modified OutlinedButton border",
        )
        assertTrue(
            findAlphaOutlinedButtonBorders(
                """
                PrivateSmsOutlinedButton(
                    onClick = {},
                    isError = true,
                    shape = MaterialTheme.shapes.medium,
                )
                """.trimIndent(),
            ).isEmpty(),
            "Expected detector to allow PrivateSmsOutlinedButton with opaque border",
        )
    }

    @Test
    fun `ui sources outside core designsystem do not call raw LinearProgressIndicator`() {
        val root = repoRoot()
        val violations = mutableListOf<String>()
        mainUiKotlinFiles(root).forEach { file ->
            val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            if (!relativePath.startsWith("core/designsystem/")) {
                findRawLinearProgressIndicatorCalls(file.readText()).forEach { match ->
                    violations += "$relativePath: $match"
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            "Raw LinearProgressIndicator() calls outside :core:designsystem are forbidden; " +
                "use AccessibleProgressIndicator:\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun `ui sources do not use alpha-modified borders on OutlinedButton`() {
        val root = repoRoot()
        val violations = mutableListOf<String>()
        mainUiKotlinFiles(root).forEach { file ->
            val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            findAlphaOutlinedButtonBorders(file.readText()).forEach { match ->
                violations += "$relativePath: $match"
            }
        }
        assertTrue(
            violations.isEmpty(),
            "Alpha-modified borders on OutlinedButton are forbidden; " +
                "use PrivateSmsOutlinedButton with opaque borders:\n" +
                violations.joinToString("\n"),
        )
    }

    private fun mainUiKotlinFiles(root: File): List<File> =
        listOf(File(root, "app/src/main"), File(root, "core"), File(root, "feature"))
            .filter(File::exists)
            .flatMap { baseDir ->
                baseDir
                    .walkTopDown()
                    .filter { file ->
                        file.isFile &&
                            file.extension == "kt" &&
                            file.path.contains("${File.separator}src${File.separator}main${File.separator}")
                    }.toList()
            }

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "Could not locate repository root" }
    }

    private fun findRawLinearProgressIndicatorCalls(source: String): List<String> =
        Regex("""(?<![A-Za-z0-9_])LinearProgressIndicator\s*\(""")
            .findAll(source)
            .map { it.value.trim() }
            .toList()

    private fun findAlphaOutlinedButtonBorders(source: String): List<String> {
        val findings = mutableListOf<String>()
        val buttonCallRegex = Regex("""(?<![A-Za-z0-9_])(?:PrivateSms)?OutlinedButton\s*\(""")
        val borderCallRegex = Regex("""\bBorderStroke\s*\(""")
        val alphaCopyRegex = Regex("""\.copy\s*\([^)]*(?:alpha\s*=|[0-9]+(?:\.[0-9]+)?f)""")
        NonTextContrastDetectors.extractCallBlocks(source, buttonCallRegex).forEach { args ->
            NonTextContrastDetectors.extractCallBlocks(args, borderCallRegex).forEach { borderArgs ->
                if (alphaCopyRegex.containsMatchIn(borderArgs)) {
                    findings += "OutlinedButton(..., border = BorderStroke(..., .copy(alpha = ...)))"
                }
            }
        }
        return findings
    }

    private fun assertContrast(
        label: String,
        foreground: Color,
        background: Color,
        minimumRatio: Double,
    ) {
        val ratio = NonTextContrastDetectors.contrastRatio(foreground, background)
        assertTrue(
            ratio >= minimumRatio,
            "Contrast failure for $label: got ${"%.2f".format(ratio)}:1, expected >= $minimumRatio:1",
        )
    }
}

class WaveN476SemanticContrastTokenTest {
    private val matrices =
        listOf(
            Triple("Light", LightColors, LightExtendedColors),
            Triple("Dark", DarkColors, DarkExtendedColors),
            Triple("AMOLED", AmoledColors, AmoledExtendedColors),
        )

    @Test
    fun `wave N476 semantic tokens and pairings are opaque and meet WCAG 2_2 AA across themes`() {
        matrices.forEach { (name, scheme, extended) ->
            assertEquals(1f, extended.onSolidBadge.container.alpha, "$name onSolidBadge.container must be opaque")
            assertEquals(1f, extended.onSolidBadge.content.alpha, "$name onSolidBadge.content must be opaque")
            assertEquals(1f, extended.selectedSurface.container.alpha, "$name selectedSurface.container must be opaque")
            assertEquals(1f, extended.selectedSurface.content.alpha, "$name selectedSurface.content must be opaque")
            assertEquals(1f, extended.controlBorder.alpha, "$name controlBorder must be opaque")
            assertEquals(1f, scheme.secondaryContainer.alpha, "$name secondaryContainer must be opaque")
            assertEquals(1f, scheme.onSecondaryContainer.alpha, "$name onSecondaryContainer must be opaque")

            assertContrast("$name: onSolidBadge text", extended.onSolidBadge.content, extended.onSolidBadge.container, 4.5)
            assertContrast(
                "$name: onSolidBadge.container on primaryContainerSolid",
                extended.onSolidBadge.container,
                extended.primaryContainerSolid,
                3.0,
            )
            assertContrast("$name: selectedSurface text", extended.selectedSurface.content, extended.selectedSurface.container, 4.5)
            assertContrast("$name: onSecondaryContainer on secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer, 4.5)
            assertContrast("$name: controlBorder on secondaryContainer", extended.controlBorder, scheme.secondaryContainer, 3.0)
            assertContrast("$name: controlBorder on extended.surfaceLowest", extended.controlBorder, extended.surfaceLowest, 3.0)
            assertContrast("$name: controlBorder on surfaceContainerLow", extended.controlBorder, scheme.surfaceContainerLow, 3.0)
            assertContrast("$name: subtleText on surfaceContainerLow", extended.subtleText, scheme.surfaceContainerLow, 4.5)
            assertContrast(
                "$name: outboundAttachmentBorder on primaryContainer",
                extended.outboundAttachmentBorder,
                scheme.primaryContainer,
                3.0,
            )
            val todayCellSurface =
                scheme.secondaryContainer.copy(alpha = 0.45f).compositeOver(scheme.surfaceContainerLowest)
            listOf(
                "surfaceContainerLowest" to scheme.surfaceContainerLowest,
                "surfaceContainerLow" to scheme.surfaceContainerLow,
                "extended.surfaceLowest" to extended.surfaceLowest,
                "todayCellSurface" to todayCellSurface,
            ).forEach { (surfaceName, bg) ->
                assertContrast("$name: accentForeground on $surfaceName", extended.accentForeground, bg, 3.0)
            }
        }
    }

    @Test
    fun `detectors catch selectableRadioOption cardBorder and translucent primaryContainer with onPrimaryContainer`() {
        val selectableRadioCardBorder =
            "Surface(shape = MaterialTheme.shapes.small, " +
                "border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) primary else extended.cardBorder), " +
                "modifier = Modifier.selectableRadioOption(selected = isSelected, onClick = {}))"
        val selectableRadioSharedBorder =
            "Surface(shape = MaterialTheme.shapes.small, " +
                "border = selectableRadioOptionBorder(selected = isSelected), " +
                "modifier = Modifier.selectableRadioOption(selected = isSelected, onClick = {}))"
        assertTrue(
            NonTextContrastDetectors.findInteractiveCardBorderSurfaces(selectableRadioCardBorder).isNotEmpty(),
            "Expected detector to catch selectableRadioOption Surface with nested conditional extended.cardBorder",
        )
        assertTrue(
            NonTextContrastDetectors.findInteractiveCardBorderSurfaces(selectableRadioSharedBorder).isEmpty(),
            "Expected detector to allow selectableRadioOption Surface with shared selectableRadioOptionBorder",
        )

        val translucentPrimaryBadge =
            "Surface(color = colors.primaryContainer.copy(alpha = 0.65f), contentColor = colors.onPrimaryContainer) { " +
                "Text(text = \"7d\", color = colors.onPrimaryContainer) }"
        val translucentPrimaryBodyText =
            "Surface(color = colors.primaryContainer.copy(alpha = 0.65f)) { " +
                "Text(text = \"7d\", color = colors.onPrimaryContainer) }"
        val translucentPrimaryLocalVar =
            "val containerColor = if (isPrimary) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f) " +
                "else MaterialTheme.colorScheme.surfaceContainer\n" +
                "Surface(color = containerColor) { Text(text = \"Keep\", color = MaterialTheme.colorScheme.primary) }"
        val opaqueTonalBadge =
            "Surface(color = PrivateSmsInteractiveSurfaceDefaults.tonalContainerColor(), " +
                "contentColor = PrivateSmsInteractiveSurfaceDefaults.tonalContentColor()) { Text(text = \"7d\") }"
        val decorativeBorderAlpha =
            "Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, " +
                "border = BorderStroke(1.dp, MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f))) { " +
                "Text(text = \"Verified\", color = MaterialTheme.colorScheme.primary) }"
        assertTrue(
            NonTextContrastDetectors.findTranslucentPrimaryContainerWithOnPrimaryContainer(translucentPrimaryBadge).isNotEmpty(),
            "Expected detector to catch translucent primaryContainer.copy(alpha = ...) with onPrimaryContainer contentColor",
        )
        assertTrue(
            NonTextContrastDetectors.findTranslucentPrimaryContainerWithOnPrimaryContainer(translucentPrimaryBodyText).isNotEmpty(),
            "Expected detector to catch translucent primaryContainer.copy(alpha = ...) behind onPrimaryContainer text",
        )
        assertTrue(
            NonTextContrastDetectors.findTranslucentPrimaryContainerWithOnPrimaryContainer(translucentPrimaryLocalVar).isNotEmpty(),
            "Expected detector to catch translucent primaryContainer.copy(alpha = ...) assigned to a local surface container variable",
        )
        assertTrue(
            NonTextContrastDetectors.findTranslucentPrimaryContainerWithOnPrimaryContainer(opaqueTonalBadge).isEmpty(),
            "Expected detector to allow opaque tonal secondaryContainer badge",
        )
        assertTrue(
            NonTextContrastDetectors.findTranslucentPrimaryContainerWithOnPrimaryContainer(decorativeBorderAlpha).isEmpty(),
            "Expected detector to allow decorative BorderStroke using primaryContainer.copy without onPrimaryContainer",
        )
    }

    private fun assertContrast(
        label: String,
        foreground: Color,
        background: Color,
        minimumRatio: Double,
    ) {
        val ratio = NonTextContrastDetectors.contrastRatio(foreground, background)
        assertTrue(
            ratio >= minimumRatio,
            "Contrast failure for $label: got ${"%.2f".format(ratio)}:1, expected >= $minimumRatio:1",
        )
    }
}

class PrivateVaultBubbleContrastTest {
    private val matrices =
        listOf(
            Triple("Light", LightColors, LightExtendedColors),
            Triple("Dark", DarkColors, DarkExtendedColors),
            Triple("AMOLED", AmoledColors, AmoledExtendedColors),
        )

    @Test
    fun `private vault bubble opaque token pairs meet WCAG 2_2 AA across Light, Dark, and AMOLED`() {
        matrices.forEach { (name, scheme, extended) ->
            val bubblePairs =
                listOf(
                    "selected / inbound active search match (onSecondaryContainer on secondaryContainer)" to
                        (scheme.onSecondaryContainer to scheme.secondaryContainer),
                    "failed (onErrorContainer on errorContainer)" to
                        (scheme.onErrorContainer to scheme.errorContainer),
                    "jump highlight / outbound active search match (onTertiaryContainer on tertiaryContainer)" to
                        (scheme.onTertiaryContainer to scheme.tertiaryContainer),
                    "outbound (onPrimaryContainer on primaryContainer)" to
                        (scheme.onPrimaryContainer to scheme.primaryContainer),
                    "inbound (onSurface on extended.surfaceLowest)" to
                        (scheme.onSurface to extended.surfaceLowest),
                )
            bubblePairs.forEach { (label, pair) ->
                val (content, container) = pair
                assertEquals(1f, content.alpha, "$name $label content must be opaque")
                assertEquals(1f, container.alpha, "$name $label container must be opaque")
                val ratio = NonTextContrastDetectors.contrastRatio(content, container)
                assertTrue(
                    ratio >= 4.5,
                    "Contrast failure for $name $label: got ${"%.2f".format(ratio)}:1, expected >= 4.5:1",
                )
            }
        }
    }

    @Test
    fun `legacy 0_78f alpha timestamp on light secondaryContainer fails WCAG 2_2 AA while opaque passes`() {
        val opaqueRatio =
            NonTextContrastDetectors.contrastRatio(
                LightColors.onSecondaryContainer,
                LightColors.secondaryContainer,
            )
        assertTrue(
            opaqueRatio >= 4.5,
            "Expected opaque Light onSecondaryContainer on secondaryContainer (${"%.2f".format(opaqueRatio)}:1) to meet >= 4.5:1",
        )

        val legacyTimestampColor =
            LightColors.onSecondaryContainer.copy(alpha = 0.78f).compositeOver(LightColors.secondaryContainer)
        val legacyRatio =
            NonTextContrastDetectors.contrastRatio(
                legacyTimestampColor,
                LightColors.secondaryContainer,
            )
        assertTrue(
            legacyRatio < 4.5,
            "Expected legacy 0.78f alpha Light onSecondaryContainer on secondaryContainer (${"%.2f".format(legacyRatio)}:1) to fail 4.5:1",
        )
    }
}

class InteractiveSurfaceCardBorderDetectorTest {
    @Test
    fun `interactive cardBorder detector catches PrivateSmsInteractiveRowSurface and PrivateSmsInteractiveTonalSurface overrides`() {
        val rowWithCardBorder =
            "PrivateSmsInteractiveRowSurface(onClick = {}, shape = MaterialTheme.shapes.small, " +
                "border = BorderStroke(1.dp, extended.cardBorder)) {}"
        val defaultRow =
            "PrivateSmsInteractiveRowSurface(onClick = {}, shape = MaterialTheme.shapes.small, " +
                "modifier = Modifier.fillMaxWidth()) {}"
        val tonalWithCardBorder =
            "PrivateSmsInteractiveTonalSurface(onClick = {}, border = BorderStroke(1.dp, extended.cardBorder)) {}"
        val defaultTonal =
            "PrivateSmsInteractiveTonalSurface(onClick = {}, modifier = Modifier.testTag(\"chip\")) {}"

        assertTrue(
            NonTextContrastDetectors.findInteractiveCardBorderSurfaces(rowWithCardBorder).isNotEmpty(),
            "Expected detector to catch PrivateSmsInteractiveRowSurface with extended.cardBorder",
        )
        assertTrue(
            NonTextContrastDetectors.findInteractiveCardBorderSurfaces(defaultRow).isEmpty(),
            "Expected detector to allow default PrivateSmsInteractiveRowSurface",
        )
        assertTrue(
            NonTextContrastDetectors.findInteractiveCardBorderSurfaces(tonalWithCardBorder).isNotEmpty(),
            "Expected detector to catch PrivateSmsInteractiveTonalSurface with extended.cardBorder",
        )
        assertTrue(
            NonTextContrastDetectors.findInteractiveCardBorderSurfaces(defaultTonal).isEmpty(),
            "Expected detector to allow default PrivateSmsInteractiveTonalSurface",
        )
    }
}

private object NonTextContrastDetectors {
    private val interactiveSurfaceRegex =
        Regex(
            """(\bonClick\s*=|\.clickable\s*\(|\.combinedClickable\s*\(|\.selectable\s*\(|\.selectableRadioOption\s*\(|\.toggleable\s*\(|InputChipDefaults\.shape)""",
        )
    private val interactiveWrapperSurfaceRegex =
        Regex("""(?<![A-Za-z0-9_])(?:PrivateSmsInteractiveRowSurface|PrivateSmsInteractiveTonalSurface)\s*\(""")
    private val borderStrokeCallRegex = Regex("""\bBorderStroke\s*\(""")
    private val cardBorderTokenRegex = Regex("""\bcardBorder\b""")
    private val borderParamRegex = Regex("""\bborder\s*=""")
    private val nullableBorderBranchRegex = Regex("""\bborder\s*=\s*if\s*\([^)]*\)\s*null\b""")
    private val primaryContainerRegex = Regex("""\bprimaryContainer\b""")
    private val primaryContainerAlphaRegex = Regex("""\bprimaryContainer\.copy\s*\([^)]*(?:alpha\s*=|[0-9]+(?:\.[0-9]+)?f)""")
    private val prominentContainerRegex = Regex("""\bprominentContainer\b""")
    private val secondaryContainerRegex = Regex("""\bsecondaryContainer\b""")
    private val secondaryContainerAlphaRegex = Regex("""\bsecondaryContainer\.copy\s*\(""")
    private val lowContrastButtonContainerRegex =
        Regex("""\b(primaryContainer|secondaryContainer|errorContainer|surfaceContainer|surfaceContainerLow)\b""")
    private val controlBorderRegex = Regex("""\bcontrolBorder\b""")
    private val rawOutlinedButtonRegex = Regex("""(?<![A-Za-z0-9_])OutlinedButton\s*\(""")

    val LEGACY_INTERACTIVE_CARD_BORDER_COUNTS: Map<String, Int> = emptyMap()

    val LEGACY_RAW_FILLED_TONAL_BUTTON_COUNTS: Map<String, Int> = emptyMap()

    val LEGACY_BORDERLESS_CONTAINER_BUTTON_COUNTS: Map<String, Int> = emptyMap()

    val LEGACY_TRANSLUCENT_PRIMARY_CONTAINER_COUNTS: Map<String, Int> = emptyMap()

    val LEGACY_RAW_FAB_COUNTS: Map<String, Int> = emptyMap()

    val LEGACY_BORDERLESS_LOW_CONTRAST_BUTTON_COUNTS: Map<String, Int> = emptyMap()

    val LEGACY_BORDERLESS_INTERACTIVE_TONAL_OR_PROMINENT_SURFACE_COUNTS: Map<String, Int> = emptyMap()

    val LEGACY_CONTROL_BORDER_ON_SECONDARY_CONTAINER_COUNTS: Map<String, Int> = emptyMap()

    val LEGACY_RAW_OUTLINED_BUTTON_ON_SECONDARY_CONTAINER_COUNTS: Map<String, Int> = emptyMap()

    fun findInteractiveCardBorderSurfaces(source: String): List<String> {
        val rawSurfaceViolations =
            extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])Surface\s*\("""))
                .filter { args ->
                    interactiveSurfaceRegex.containsMatchIn(args) &&
                        borderParamRegex.containsMatchIn(args) &&
                        extractCallBlocks(args, borderStrokeCallRegex).any { borderArgs ->
                            cardBorderTokenRegex.containsMatchIn(borderArgs)
                        }
                }.map { "Surface(..., border = BorderStroke(..., cardBorder))" }
        val wrapperSurfaceViolations =
            extractCallBlocks(source, interactiveWrapperSurfaceRegex)
                .filter { args ->
                    borderParamRegex.containsMatchIn(args) &&
                        cardBorderTokenRegex.containsMatchIn(args)
                }.map { "PrivateSmsInteractive*Surface(..., border = ...cardBorder...)" }
        return rawSurfaceViolations + wrapperSurfaceViolations
    }

    fun findTranslucentPrimaryContainerWithOnPrimaryContainer(source: String): List<String> {
        val withoutBorders = stripCallBlocks(source, borderStrokeCallRegex)
        return primaryContainerAlphaRegex
            .findAll(withoutBorders)
            .map { "Translucent primaryContainer.copy(alpha = ...) surface fill" }
            .toList()
    }

    fun findRawFilledTonalButtons(source: String): List<String> =
        extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])FilledTonalButton\s*\("""))
            .map { "FilledTonalButton(...)" }

    fun findBorderlessContainerButtons(source: String): List<String> =
        extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])Button\s*\("""))
            .filter { args ->
                !borderParamRegex.containsMatchIn(args) &&
                    (primaryContainerRegex.containsMatchIn(args) || secondaryContainerRegex.containsMatchIn(args))
            }.map { "Button(..., containerColor = ...primaryContainer/secondaryContainer) without border" }

    fun findRawFloatingActionButtons(source: String): List<String> =
        extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])(?:Extended)?FloatingActionButton\s*\("""))
            .map { "(Extended)FloatingActionButton(...)" }

    fun findBorderlessLowContrastButtons(source: String): List<String> =
        extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])Button\s*\("""))
            .filter { args ->
                !borderParamRegex.containsMatchIn(args) && lowContrastButtonContainerRegex.containsMatchIn(args)
            }.map { "Button(..., containerColor = low-contrast container) without border" }

    fun findBorderlessInteractiveTonalOrProminentSurfaces(source: String): List<String> =
        extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])Surface\s*\("""))
            .filter { args ->
                val isInteractive = interactiveSurfaceRegex.containsMatchIn(args)
                val lacksGuaranteedBorder = !borderParamRegex.containsMatchIn(args) || nullableBorderBranchRegex.containsMatchIn(args)
                val usesTonalOrProminent =
                    primaryContainerRegex.containsMatchIn(args) ||
                        prominentContainerRegex.containsMatchIn(args) ||
                        (secondaryContainerRegex.containsMatchIn(args) && !secondaryContainerAlphaRegex.containsMatchIn(args))
                isInteractive && lacksGuaranteedBorder && usesTonalOrProminent
            }.map { "Interactive Surface(..., primaryContainer/secondaryContainer) without guaranteed border" }

    fun findControlBorderOnSecondaryContainer(source: String): List<String> =
        extractCallBlocks(source, Regex("""(?<![A-Za-z0-9_])(?:SimChipColors|SimSelectorChip)\s*\("""))
            .filter { args ->
                controlBorderRegex.containsMatchIn(args) && secondaryContainerRegex.containsMatchIn(args)
            }.map { "SimChipColors/SimSelectorChip pairing controlBorder with secondaryContainer" }

    fun findRawOutlinedButtonsOnSecondaryContainer(source: String): List<String> =
        extractCallBlocksWithTrailingLambda(source, Regex("""(?<![A-Za-z0-9_])Surface\s*\("""))
            .flatMap { (args, body) ->
                val argsWithoutBorders = stripCallBlocks(args, borderStrokeCallRegex)
                val isSecondaryContainerSurface =
                    secondaryContainerRegex.containsMatchIn(argsWithoutBorders) &&
                        !secondaryContainerAlphaRegex.containsMatchIn(argsWithoutBorders)
                if (!isSecondaryContainerSurface) {
                    emptyList()
                } else {
                    extractCallBlocks(body, rawOutlinedButtonRegex)
                        .filterNot { buttonArgs -> borderParamRegex.containsMatchIn(buttonArgs) }
                        .map { "OutlinedButton(...) without explicit border inside secondaryContainer Surface" }
                }
            }

    fun assertRatchetedCounts(
        root: File,
        files: List<File>,
        detector: (String) -> List<String>,
        legacyAllowlist: Map<String, Int>,
        guidance: String,
    ) {
        val actualCounts = mutableMapOf<String, Int>()
        files.forEach { file ->
            val relativePath = file.relativeTo(root).path.replace(File.separatorChar, '/')
            val matches = detector(file.readText())
            if (matches.isNotEmpty()) {
                actualCounts[relativePath] = matches.size
            }
        }
        val errors = mutableListOf<String>()
        actualCounts.forEach { (path, count) ->
            val allowed = legacyAllowlist[path] ?: 0
            if (count > allowed) {
                errors += "$path: found $count (allowed legacy count: $allowed)"
            }
        }
        legacyAllowlist.forEach { (path, allowed) ->
            val actual = actualCounts[path] ?: 0
            if (actual < allowed) {
                errors += "$path: legacy count dropped from $allowed to $actual; tighten allowlist"
            }
        }
        assertTrue(errors.isEmpty(), "$guidance:\n${errors.joinToString("\n")}")
    }

    fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = luminance(foreground)
        val l2 = luminance(background)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    fun extractCallBlocks(
        source: String,
        callRegex: Regex,
    ): List<String> =
        callRegex
            .findAll(source)
            .map { match ->
                val openParenIndex = match.range.last
                var depth = 1
                var index = openParenIndex + 1
                while (index < source.length && depth > 0) {
                    when (source[index]) {
                        '(' -> depth++
                        ')' -> depth--
                    }
                    index++
                }
                source.substring(openParenIndex + 1, (index - 1).coerceAtLeast(openParenIndex + 1))
            }.toList()

    private fun extractCallBlocksWithTrailingLambda(
        source: String,
        callRegex: Regex,
    ): List<Pair<String, String>> =
        callRegex
            .findAll(source)
            .map { match ->
                val openParenIndex = match.range.last
                var depth = 1
                var index = openParenIndex + 1
                while (index < source.length && depth > 0) {
                    when (source[index]) {
                        '(' -> depth++
                        ')' -> depth--
                    }
                    index++
                }
                val args = source.substring(openParenIndex + 1, (index - 1).coerceAtLeast(openParenIndex + 1))
                var cursor = index
                while (cursor < source.length && source[cursor].isWhitespace()) {
                    cursor++
                }
                val body =
                    if (cursor < source.length && source[cursor] == '{') {
                        val openBraceIndex = cursor
                        var braceDepth = 1
                        cursor++
                        while (cursor < source.length && braceDepth > 0) {
                            when (source[cursor]) {
                                '{' -> braceDepth++
                                '}' -> braceDepth--
                            }
                            cursor++
                        }
                        source.substring(openBraceIndex + 1, (cursor - 1).coerceAtLeast(openBraceIndex + 1))
                    } else {
                        ""
                    }
                args to body
            }.toList()

    private fun stripCallBlocks(
        source: String,
        callRegex: Regex,
    ): String {
        val matches = callRegex.findAll(source).toList()
        if (matches.isEmpty()) return source
        val result = StringBuilder(source.length)
        var lastIndex = 0
        matches.forEach { match ->
            if (match.range.first < lastIndex) return@forEach
            result.append(source, lastIndex, match.range.first)
            var depth = 1
            var index = match.range.last + 1
            while (index < source.length && depth > 0) {
                when (source[index]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                index++
            }
            lastIndex = index
        }
        result.append(source, lastIndex, source.length)
        return result.toString()
    }

    private fun luminance(color: Color): Double =
        0.2126 * linearize(color.red.toDouble()) +
            0.7152 * linearize(color.green.toDouble()) +
            0.0722 * linearize(color.blue.toDouble())

    private fun linearize(channel: Double): Double = if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}
