package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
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
@Config(sdk = [34], qualifiers = "w640dp-h360dp-land-xxhdpi")
class WaveN103AwayModeA11yTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `carrier cost dialog exposes heading title, 48dp actions, and stays operable at 200 percent scale in landscape`() {
        var confirmed = false
        setAwayModeCardContent(
            settings = AwayModeSettings(carrierCostAcknowledged = false),
            fontScale = 2.0f,
            onConfirmCarrierCostAndEnable = { confirmed = true },
        )

        composeRule.onNodeWithTag(AwayModeTestTags.ENABLE_SWITCH).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.COST_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Confirm carrier SMS rates")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag(AwayModeTestTags.COST_DIALOG_CANCEL)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(AwayModeTestTags.COST_DIALOG_CONFIRM)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(confirmed)
    }

    @Test
    fun `custom expiry dialog exposes error semantics and polite live region for invalid ranges and clears on valid input`() {
        var confirmedMinutes: Int? = null
        setAwayModeCardContent(
            settings = AwayModeSettings(),
            fontScale = 2.0f,
            onSetExpiryDurationMinutes = { confirmedMinutes = it },
        )

        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Custom auto-expiry")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        val expectedError = "Enter a duration between 5 and 10080 minutes."
        listOf("", "4", "10081").forEach { invalidValue ->
            assertCustomExpiryInvalidState(invalidValue, expectedError)
        }

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextInput("45")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_ERROR).assertDoesNotExist()
        composeRule
            .onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_CONFIRM)
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(45, confirmedMinutes)
    }

    @Test
    fun `expiry pills keep exactly one selected across manual, preset, custom, and clear with polite status live region`() {
        var settingsState by mutableStateOf(AwayModeSettings(expiresAtEpochMillis = null))
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = settingsState,
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = { minutes ->
                            settingsState =
                                settingsState.copy(
                                    expiresAtEpochMillis = minutes?.let { 1_760_000_000_000L + it * 60_000L },
                                )
                        },
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertOnlyExpiryPillSelected(AwayModeTestTags.EXPIRY_MANUAL)

        composeRule.onNodeWithTag(AwayModeTestTags.expiryDurationOption(60)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertOnlyExpiryPillSelected(AwayModeTestTags.expiryDurationOption(60))
        composeRule
            .onNodeWithTag(AwayModeTestTags.EXPIRY_ACTIVE_STATUS)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextInput("90")
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_CONFIRM).performClick()
        composeRule.waitForIdle()
        assertOnlyExpiryPillSelected(AwayModeTestTags.EXPIRY_CUSTOM)

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertOnlyExpiryPillSelected(AwayModeTestTags.EXPIRY_MANUAL)
    }

    @Test
    fun `expiry section falls back to custom selected when reloaded with persisted expiry timestamp`() {
        setAwayModeCardContent(
            settings = AwayModeSettings(expiresAtEpochMillis = 1_760_000_000_000L),
            fontScale = 1.0f,
        )

        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertOnlyExpiryPillSelected(AwayModeTestTags.EXPIRY_CUSTOM)
        composeRule
            .onNodeWithTag(AwayModeTestTags.EXPIRY_ACTIVE_STATUS)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `disclosure toggle meets 48dp touch target, exposes expanded and collapsed state, and works at 200 percent scale`() {
        setAwayModeCardContent(
            settings = AwayModeSettings(isEnabled = false),
            fontScale = 2.0f,
        )

        composeRule
            .onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `preset switch discard dialog exposes heading title, 48dp actions, and stays operable at 200 percent scale in landscape`() {
        var selectedPreset: AwayModePreset? = null
        setAwayModeCardContent(
            settings = AwayModeSettings(isEnabled = true, activePreset = AwayModePreset.DRIVING),
            fontScale = 2.0f,
            onSelectPreset = { selectedPreset = it },
        )

        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performTextInput("Draft reply")
        composeRule
            .onNodeWithTag(AwayModeTestTags.presetOption(AwayModePreset.MEETING))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.PRESET_DISCARD_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Discard unsaved reply?")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithTag(AwayModeTestTags.PRESET_DISCARD_KEEP_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(AwayModeTestTags.PRESET_DISCARD_CONFIRM_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(AwayModePreset.MEETING, selectedPreset)
    }

    private fun setAwayModeCardContent(
        settings: AwayModeSettings,
        fontScale: Float,
        onConfirmCarrierCostAndEnable: () -> Unit = {},
        onSelectPreset: (AwayModePreset) -> Unit = {},
        onSetExpiryDurationMinutes: (Int?) -> Unit = {},
    ) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SettingsAwayModeCard(
                            settings = settings,
                            activeSims = emptyList(),
                            onToggleEnabled = {},
                            onConfirmCarrierCostAndEnable = onConfirmCarrierCostAndEnable,
                            onSelectPreset = onSelectPreset,
                            onSavePresetMessage = { _, _ -> },
                            onSetExpiryDurationMinutes = onSetExpiryDurationMinutes,
                            onSelectAudienceScope = {},
                            onAddDoNotReplyExclusion = {},
                            onRemoveDoNotReplyExclusion = {},
                            onSelectCooldownMinutes = {},
                            onTogglePauseWhileRoaming = {},
                            onToggleSimEnabled = { _, _ -> },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertCustomExpiryInvalidState(
        invalidValue: String,
        expectedError: String,
    ) {
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextClearance()
        if (invalidValue.isNotEmpty()) {
            composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextInput(invalidValue)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_CONFIRM).assertIsNotEnabled()
        composeRule
            .onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, expectedError))
        composeRule
            .onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun assertOnlyExpiryPillSelected(expectedSelectedTag: String) {
        val allExpiryTags =
            buildList {
                add(AwayModeTestTags.EXPIRY_MANUAL)
                AwayModeSettings.EXPIRY_DURATION_PRESET_MINUTES.forEach { minutes ->
                    add(AwayModeTestTags.expiryDurationOption(minutes))
                }
                add(AwayModeTestTags.EXPIRY_CUSTOM)
            }
        allExpiryTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag).performScrollTo()
            if (tag == expectedSelectedTag) {
                node.assertIsSelected()
            } else {
                node.assertIsNotSelected()
            }
        }
    }
}
