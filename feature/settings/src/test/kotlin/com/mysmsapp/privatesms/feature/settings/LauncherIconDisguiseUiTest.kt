package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class LauncherIconDisguiseUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @Test
    fun stealthControlsCard_exposesAccessibleTalkBackLabelsAndTouchTargetsForAllPresets() {
        composeRule.setContent {
            MySmsTheme {
                VaultStealthAndDecoyControlsCard(
                    hideVaultEntryPoints = false,
                    isPinConfigured = true,
                    isDecoyPinConfigured = false,
                    onToggleHideVaultEntryPoints = {},
                    onConfigureDecoyPinClick = {},
                    onRemoveDecoyPinClick = {},
                    selectedLauncherIconPreset = LauncherIconPreset.DEFAULT,
                    onSelectLauncherIconPreset = {},
                )
            }
        }

        composeRule.onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_SECTION).assertIsDisplayed()

        val defaultOption =
            composeRule.onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.DEFAULT))
        defaultOption
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertContentDescriptionEquals("Default (MySMSApp) app icon, selected")

        val calculatorOption =
            composeRule.onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.CALCULATOR))
        calculatorOption
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertContentDescriptionEquals("Select Calculator app icon")

        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.NOTES))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Select Notes app icon")

        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.WEATHER))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Select Weather app icon")
    }

    @Test
    fun stealthControlsCard_confirmsLauncherRefreshNoticeBeforeSwitchingPreset() {
        val selectedHistory = mutableListOf<LauncherIconPreset>()

        composeRule.setContent {
            MySmsTheme {
                var currentPreset by remember { mutableStateOf(LauncherIconPreset.DEFAULT) }
                VaultStealthAndDecoyControlsCard(
                    hideVaultEntryPoints = false,
                    isPinConfigured = true,
                    isDecoyPinConfigured = false,
                    onToggleHideVaultEntryPoints = {},
                    onConfigureDecoyPinClick = {},
                    onRemoveDecoyPinClick = {},
                    selectedLauncherIconPreset = currentPreset,
                    onSelectLauncherIconPreset = { next ->
                        selectedHistory += next
                        currentPreset = next
                    },
                )
            }
        }

        // Tapping already-selected preset does not open confirmation dialog
        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.DEFAULT))
            .performClick()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_DIALOG)
            .assertDoesNotExist()

        // Tapping Calculator opens confirmation dialog; cancelling makes no switch
        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.CALCULATOR))
            .performClick()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_DIALOG)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Switch app icon to Calculator?")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CANCEL_BUTTON)
            .performClick()
        assertEquals(emptyList<LauncherIconPreset>(), selectedHistory)

        // Tapping Notes and confirming updates selection and updates TalkBack label
        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.NOTES))
            .performClick()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_BUTTON)
            .performClick()

        assertEquals(listOf(LauncherIconPreset.NOTES), selectedHistory)
        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.NOTES))
            .assertIsSelected()
            .assertContentDescriptionEquals("Notes app icon, selected")
    }
}
