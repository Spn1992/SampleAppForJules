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
    fun stealthControlsCard_showsAccessibleNavigationRowWithoutInlineSelector() {
        var openDisguiseClicks = 0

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
                    onOpenAppIconDisguiseClick = { openDisguiseClicks++ },
                    appName = "AcmeSMS",
                )
            }
        }

        composeRule.onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_SECTION).assertIsDisplayed()

        val navRow = composeRule.onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_NAV_ROW)
        navRow
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals(
                "App Icon Disguise, currently Default (AcmeSMS). Open App Icon Disguise to change.",
            )
        composeRule
            .onNodeWithText("Current icon: Default (AcmeSMS)", useUnmergedTree = true)
            .assertIsDisplayed()

        // Inline radio selector options must no longer be embedded inside VaultStealthAndDecoyControlsCard
        LauncherIconPreset.entries.forEach { preset ->
            composeRule
                .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(preset))
                .assertDoesNotExist()
        }

        navRow.performClick()
        assertEquals(1, openDisguiseClicks)
    }

    @Test
    fun appIconDisguiseScreen_exposesAccessibleSelectorOptionsAndDynamicAppName() {
        composeRule.setContent {
            MySmsTheme {
                AppIconDisguiseScreen(
                    selectedPreset = LauncherIconPreset.DEFAULT,
                    onBackClick = {},
                    onSelectPreset = { LauncherIconSwitchResult.Success(it) },
                    appName = "AcmeSMS",
                )
            }
        }

        composeRule.onNodeWithTag(AppIconDisguiseTestTags.CURRENT_ICON_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_SECTION).assertIsDisplayed()

        val defaultOption =
            composeRule.onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.DEFAULT))
        defaultOption
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertContentDescriptionEquals("Default (AcmeSMS) app icon, selected")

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

        // Tapping already-selected preset does not open confirmation dialog
        defaultOption.performClick()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_DIALOG)
            .assertDoesNotExist()

        // Tapping Calculator opens confirmation dialog; cancelling makes no switch
        calculatorOption.performClick()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_DIALOG)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Switch app icon to Calculator?")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CANCEL_BUTTON)
            .performClick()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_DIALOG)
            .assertDoesNotExist()
        defaultOption.assertIsSelected()
    }

    @Test
    fun appIconDisguiseScreen_switchingToDefaultUsesDynamicAppNameInDialogAndSnackbar() {
        composeRule.setContent {
            MySmsTheme {
                var currentPreset by remember { mutableStateOf(LauncherIconPreset.CALCULATOR) }
                AppIconDisguiseScreen(
                    selectedPreset = currentPreset,
                    onBackClick = {},
                    onSelectPreset = { next ->
                        currentPreset = next
                        LauncherIconSwitchResult.Success(next)
                    },
                    appName = "AcmeSMS",
                )
            }
        }

        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.DEFAULT))
            .performClick()
        composeRule
            .onNodeWithText("Switch app icon to Default (AcmeSMS)?")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(
                "App icon switched to Default (AcmeSMS). Your home screen may take a few seconds to refresh.",
            ).assertIsDisplayed()
    }

    @Test
    fun appIconDisguiseScreen_confirmsPresetSwitchAndDisplaysConfirmationSnackbar() {
        var backClicks = 0
        val attemptedPresets = mutableListOf<LauncherIconPreset>()

        composeRule.setContent {
            MySmsTheme {
                var currentPreset by remember { mutableStateOf(LauncherIconPreset.DEFAULT) }
                AppIconDisguiseScreen(
                    selectedPreset = currentPreset,
                    onBackClick = { backClicks++ },
                    onSelectPreset = { next ->
                        attemptedPresets += next
                        currentPreset = next
                        LauncherIconSwitchResult.Success(next)
                    },
                )
            }
        }

        composeRule.onNodeWithTag(AppIconDisguiseTestTags.SCREEN).assertIsDisplayed()
        composeRule.onNodeWithTag(AppIconDisguiseTestTags.CURRENT_ICON_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(AppIconDisguiseTestTags.BACK_BUTTON).assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.CALCULATOR))
            .performClick()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_DIALOG)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(LauncherIconPreset.CALCULATOR), attemptedPresets)
        composeRule
            .onNodeWithText(
                "App icon switched to Calculator. Your home screen may take a few seconds to refresh.",
            ).assertIsDisplayed()
        composeRule.onNodeWithTag(AppIconDisguiseTestTags.ERROR_BANNER).assertDoesNotExist()

        composeRule.onNodeWithTag(AppIconDisguiseTestTags.BACK_BUTTON).performClick()
        assertEquals(1, backClicks)
    }

    @Test
    fun appIconDisguiseScreen_failurePreservesSelectionAndRetryRecovers() {
        var attempts = 0

        composeRule.setContent {
            MySmsTheme {
                var currentPreset by remember { mutableStateOf(LauncherIconPreset.DEFAULT) }
                AppIconDisguiseScreen(
                    selectedPreset = currentPreset,
                    onBackClick = {},
                    onSelectPreset = { next ->
                        attempts++
                        if (attempts == 1) {
                            LauncherIconSwitchResult.Failure(
                                preset = next,
                                cause = SecurityException("Simulated alias switch failure"),
                            )
                        } else {
                            currentPreset = next
                            LauncherIconSwitchResult.Success(next)
                        }
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.WEATHER))
            .performClick()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.ICON_DISGUISE_CONFIRM_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        // Previous selection must remain active and error banner with retry button must be shown
        assertEquals(1, attempts)
        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.DEFAULT))
            .assertIsSelected()
        composeRule.onNodeWithTag(AppIconDisguiseTestTags.ERROR_BANNER).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Couldn't switch app icon to Weather. Your previous icon is still active. Please try again.",
            ).assertIsDisplayed()

        // Tapping Retry invokes the switch again, clears the error banner, and shows confirmation snackbar
        composeRule
            .onNodeWithTag(AppIconDisguiseTestTags.ERROR_RETRY_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, attempts)
        composeRule.onNodeWithTag(AppIconDisguiseTestTags.ERROR_BANNER).assertDoesNotExist()
        composeRule
            .onNodeWithTag(VaultStealthTestTags.iconDisguiseOption(LauncherIconPreset.WEATHER))
            .assertIsSelected()
        composeRule
            .onNodeWithText(
                "App icon switched to Weather. Your home screen may take a few seconds to refresh.",
            ).assertIsDisplayed()
    }
}
