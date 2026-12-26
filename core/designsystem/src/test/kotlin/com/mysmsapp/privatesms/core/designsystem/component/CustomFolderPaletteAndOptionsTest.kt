package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.AmoledColors
import com.mysmsapp.privatesms.core.designsystem.theme.AmoledExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.designsystem.theme.DarkColors
import com.mysmsapp.privatesms.core.designsystem.theme.DarkExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.LightColors
import com.mysmsapp.privatesms.core.designsystem.theme.LightExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class CustomFolderPaletteAndOptionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun paletteLabelResources_resolveAllTwelveIconsAndEightAccents() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expectedIcons =
            mapOf(
                "work" to "Work",
                "home" to "Family",
                "finance" to "Finance",
                "receipt" to "Receipts",
                "shopping" to "Shopping",
                "travel" to "Travel",
                "star" to "VIP",
                "favorite" to "Personal",
                "school" to "Education",
                "health" to "Health",
                "folder" to "Folder",
                "label" to "Tag",
            )
        val expectedAccents =
            mapOf(
                "teal" to "Teal",
                "blue" to "Blue",
                "indigo" to "Indigo",
                "purple" to "Purple",
                "rose" to "Rose",
                "amber" to "Amber",
                "green" to "Green",
                "slate" to "Slate",
            )

        assertEquals(expectedIcons.size, CustomFolderPalette.iconOptions.size)
        CustomFolderPalette.iconOptions.forEach { option ->
            val resolved = context.getString(option.labelRes)
            assertEquals("Mismatch for icon key '${option.key}'", expectedIcons[option.key], resolved)
        }

        assertEquals(expectedAccents.size, CustomFolderPalette.accentOptions.size)
        CustomFolderPalette.accentOptions.forEach { option ->
            val resolved = context.getString(option.labelRes)
            assertEquals("Mismatch for accent key '${option.key}'", expectedAccents[option.key], resolved)
        }
    }

    @Test
    fun resolveCustomFolderOptionColors_preservesWcagAaContrastInLightAndDarkThemes() {
        val themes =
            listOf(
                Triple("Light", LightColors, LightExtendedColors),
                Triple("Dark", DarkColors, DarkExtendedColors),
                Triple("Amoled", AmoledColors, AmoledExtendedColors),
            )

        for ((themeName, colorScheme, extended) in themes) {
            val accents = listOf(null) + CustomFolderPalette.accentOptions
            for (accent in accents) {
                val selectedColors =
                    resolveCustomFolderOptionColors(
                        selected = true,
                        resolvedAccent = accent,
                        colorScheme = colorScheme,
                        extendedColors = extended,
                    )
                val selectedTextContrast = contrastRatio(selectedColors.contentColor, selectedColors.containerColor)
                assertTrue(
                    "$themeName selected accent=${accent?.key} text contrast $selectedTextContrast < 4.5",
                    selectedTextContrast >= 4.5,
                )

                val unselectedColors =
                    resolveCustomFolderOptionColors(
                        selected = false,
                        resolvedAccent = accent,
                        colorScheme = colorScheme,
                        extendedColors = extended,
                    )
                val unselectedTextContrast =
                    contrastRatio(unselectedColors.contentColor, unselectedColors.containerColor)
                assertTrue(
                    "$themeName unselected accent=${accent?.key} text contrast $unselectedTextContrast < 4.5",
                    unselectedTextContrast >= 4.5,
                )
                val unselectedBorderContrast =
                    contrastRatio(unselectedColors.borderColor, unselectedColors.containerColor)
                assertTrue(
                    "$themeName unselected accent=${accent?.key} border contrast $unselectedBorderContrast < 3.0",
                    unselectedBorderContrast >= 3.0,
                )
            }
        }
    }

    @Test
    fun customFolderOptionChip_rendersStyledAndFallbackVariantsWithAccessibleSemantics() {
        var clicked = ""
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                Column {
                    CustomFolderOptionChip(
                        folder = CustomFolderPresentation("VIP", iconKey = "star", accentColorKey = "amber"),
                        selected = true,
                        onClick = { clicked = "VIP" },
                        modifier = Modifier.testTag("chip_vip"),
                    )
                    CustomFolderOptionChip(
                        folder = CustomFolderPresentation("Bills", iconKey = null, accentColorKey = "teal"),
                        selected = false,
                        onClick = { clicked = "Bills" },
                        modifier = Modifier.testTag("chip_bills"),
                    )
                    CustomFolderOptionChip(
                        folder = CustomFolderPresentation("Legacy", iconKey = "unknown_icon", accentColorKey = "unknown_color"),
                        selected = false,
                        onClick = { clicked = "Legacy" },
                        modifier = Modifier.testTag("chip_legacy"),
                    )
                }
            }
        }

        val vipNode = composeRule.onNodeWithTag("chip_vip", useUnmergedTree = true)
        vipNode
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_CHECK_TAG)))
        val vipBounds = vipNode.getUnclippedBoundsInRoot()
        assertTrue((vipBounds.bottom - vipBounds.top) >= 48.dp)

        val billsNode = composeRule.onNodeWithTag("chip_bills", useUnmergedTree = true)
        billsNode
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG)))
            .performClick()
        assertEquals("Bills", clicked)

        val legacyNode = composeRule.onNodeWithTag("chip_legacy", useUnmergedTree = true)
        legacyNode
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assert(!hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
            .assert(!hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG)))
        val legacyBounds = legacyNode.getUnclippedBoundsInRoot()
        assertTrue((legacyBounds.bottom - legacyBounds.top) >= 48.dp)
    }

    @Test
    fun customFolderOptionRow_rendersStyledIconAndCleanFallbackWithRadioSemantics() {
        var clicked = ""
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                Column {
                    CustomFolderOptionRow(
                        folder = CustomFolderPresentation("Travel", iconKey = "travel", accentColorKey = "blue"),
                        selected = true,
                        onClick = { clicked = "Travel" },
                        modifier = Modifier.testTag("row_travel"),
                    )
                    CustomFolderOptionRow(
                        folder = CustomFolderPresentation("Unstyled", iconKey = "   ", accentColorKey = "invalid"),
                        selected = false,
                        onClick = { clicked = "Unstyled" },
                        modifier = Modifier.testTag("row_unstyled"),
                    )
                }
            }
        }

        val travelRow = composeRule.onNodeWithTag("row_travel", useUnmergedTree = true)
        travelRow
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_CHECK_TAG)))
        val travelBounds = travelRow.getUnclippedBoundsInRoot()
        assertTrue((travelBounds.bottom - travelBounds.top) >= 48.dp)

        val unstyledRow = composeRule.onNodeWithTag("row_unstyled", useUnmergedTree = true)
        unstyledRow
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_DEFAULT_ICON_TAG)))
            .performClick()
        assertEquals("Unstyled", clicked)
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = foreground.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }
}
