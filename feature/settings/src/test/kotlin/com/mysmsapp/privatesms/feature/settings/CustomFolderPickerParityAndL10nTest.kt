package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG
import com.mysmsapp.privatesms.core.designsystem.component.CUSTOM_FOLDER_OPTION_ICON_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class CustomFolderPickerParityAndL10nTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun appearancePicker_resolvesLocalizedResourceLabelsForAllTwentyPaletteOptions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme {
                CustomFolderAppearancePicker(
                    selectedIconKey = "work",
                    selectedAccentColorKey = "teal",
                    onSelectIconKey = {},
                    onSelectAccentColorKey = {},
                )
            }
        }
        composeRule.waitForIdle()

        val iconSection = context.getString(R.string.settings_custom_folder_icon_section_label)
        CustomFolderPalette.iconOptions.forEach { option ->
            val expectedLabel =
                context.getString(
                    R.string.settings_custom_folder_icon_option_cd_format,
                    iconSection,
                    context.getString(option.labelRes),
                )
            composeRule
                .onNodeWithTag(SettingsTestTags.folderIconOption(option.key))
                .assertContentDescriptionEquals(expectedLabel)
        }

        val colorSection = context.getString(R.string.settings_custom_folder_color_section_label)
        CustomFolderPalette.accentOptions.forEach { option ->
            val expectedLabel =
                context.getString(
                    R.string.settings_custom_folder_color_option_cd_format,
                    colorSection,
                    context.getString(option.labelRes),
                )
            composeRule
                .onNodeWithTag(SettingsTestTags.folderAccentOption(option.key))
                .assertContentDescriptionEquals(expectedLabel)
        }
    }

    @Test
    fun ruleDestinationSelector_rendersStyledAndFallbackCustomFolderChips() {
        val folders =
            listOf(
                CustomFolderSummary(
                    folderId = "f_vip",
                    displayName = "VIP",
                    iconKey = "star",
                    accentColorKey = "amber",
                ),
                CustomFolderSummary(
                    folderId = "f_bills",
                    displayName = "Bills",
                    iconKey = null,
                    accentColorKey = "teal",
                ),
                CustomFolderSummary(
                    folderId = "f_legacy",
                    displayName = "Legacy",
                    iconKey = "unknown_key",
                    accentColorKey = "unknown_accent",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                KeywordRuleEditorSheet(
                    editingRule = null,
                    customFolders = folders,
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        val vipNode = composeRule.onNodeWithTag("settings_rule_folder_f_vip", useUnmergedTree = true)
        vipNode
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
            .performClick()
        vipNode.assertIsSelected()
        val vipBounds = vipNode.getUnclippedBoundsInRoot()
        assertTrue((vipBounds.bottom - vipBounds.top) >= 48.dp)

        val billsNode = composeRule.onNodeWithTag("settings_rule_folder_f_bills", useUnmergedTree = true)
        billsNode
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG)))

        val legacyNode = composeRule.onNodeWithTag("settings_rule_folder_f_legacy", useUnmergedTree = true)
        legacyNode
            .performScrollTo()
            .assertIsDisplayed()
            .assert(!hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
            .assert(!hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG)))
        val legacyBounds = legacyNode.getUnclippedBoundsInRoot()
        assertTrue((legacyBounds.bottom - legacyBounds.top) >= 48.dp)
    }
}
