package com.mysmsapp.privatesms.feature.compose

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeSendSimPickerContrastTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `resolveComposeSendSimPickerColors meets WCAG AA border and badge contrast across Light Dark and AMOLED`() {
        val capturedPalettes = LinkedHashMap<ThemePreference, Pair<ColorScheme, PrivateSmsExtendedColors>>()
        composeRule.setContent {
            listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { pref ->
                MySmsTheme(themePreference = pref, dynamicColor = false) {
                    capturedPalettes[pref] = MaterialTheme.colorScheme to LocalPrivateSmsExtendedColors.current
                }
            }
        }
        composeRule.waitForIdle()

        val testTints =
            listOf(
                "slot default" to null,
                "zero tint" to 0,
                "carrier teal" to 0xFF00796B.toInt(),
                "carrier indigo" to 0xFF3949AB.toInt(),
                "carrier magenta" to 0xFFAD1457.toInt(),
                "pure white" to 0xFFFFFFFF.toInt(),
                "pure black" to 0xFF000000.toInt(),
                "bright yellow" to 0xFFFFFF00.toInt(),
                "light gray" to 0xFFE0E0E0.toInt(),
            )

        assertEquals(3, capturedPalettes.size)
        capturedPalettes.forEach { (theme, palettePair) ->
            val (colorScheme, extendedColors) = palettePair
            val isDark = colorScheme.surface.luminance() < 0.5f
            val fallback =
                SimChipColors(
                    containerColor = colorScheme.secondaryContainer,
                    contentColor = colorScheme.onSecondaryContainer,
                    borderColor = extendedColors.controlBorder,
                    iconTintColor = colorScheme.onSecondaryContainer,
                )
            testTints.forEach { (tintName, tintArgb) ->
                (0..3).forEach { slotIndex ->
                    val resolved =
                        resolveComposeSendSimPickerColors(
                            iconTint = tintArgb,
                            slotIndex = slotIndex,
                            surfaceColor = colorScheme.surfaceContainerLow,
                            isDarkTheme = isDark,
                            fallbackColors = fallback,
                        )
                    assertEquals("$theme/$tintName/slot$slotIndex container must be opaque", 1f, resolved.containerColor.alpha, 0.001f)
                    assertEquals("$theme/$tintName/slot$slotIndex border must be opaque", 1f, resolved.borderColor.alpha, 0.001f)
                    val borderContrast = SimColorResolver.contrastRatio(resolved.borderColor, colorScheme.surfaceContainerLow)
                    val textContrast = SimColorResolver.contrastRatio(resolved.contentColor, resolved.containerColor)
                    assertTrue(
                        "$theme/$tintName/slot$slotIndex border contrast $borderContrast < 3.0",
                        borderContrast >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
                    )
                    assertTrue(
                        "$theme/$tintName/slot$slotIndex badge text contrast $textContrast < 4.5",
                        textContrast >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
                    )
                }
            }
        }
    }

    @Test
    fun `ComposeSendSimPickerSheet preserves option testTags, 56dp height, and selection callback`() {
        val sims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 101,
                    simSlotIndex = 0,
                    carrierName = "Jio",
                    displayName = "Jio 4G",
                    iconTintArgb = 0xFF00796B.toInt(),
                ),
                ActiveSimSlot(
                    subscriptionId = 202,
                    simSlotIndex = 1,
                    carrierName = "Airtel",
                    displayName = "Airtel",
                    iconTintArgb = 0xFFFFFF00.toInt(),
                ),
            )
        var selectedSubId: Int? = null

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.AMOLED, dynamicColor = false) {
                ComposeSendSimPickerSheet(
                    availableSims = sims,
                    simHighlightColors = mapOf(202 to 0xFFAD1457.toInt()),
                    onSelectSim = { selectedSubId = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.sendSimPickerOption(101))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(56.dp)
        composeRule
            .onNodeWithTag(ComposeTestTags.sendSimPickerOption(202))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(56.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("SIM 1").assertIsDisplayed()
        composeRule.onNodeWithText("SIM 2").assertIsDisplayed()
        assertEquals(202, selectedSubId)
    }
}
