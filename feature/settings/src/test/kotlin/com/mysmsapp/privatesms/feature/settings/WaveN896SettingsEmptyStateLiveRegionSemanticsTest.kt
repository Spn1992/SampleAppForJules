package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN896SettingsEmptyStateLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun awayModeExclusionsEmptyState_exposesPoliteLiveRegionWithoutAffectingSiblings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var settings by mutableStateOf(
            AwayModeSettings(
                isEnabled = true,
                doNotReplyExclusions = listOf("+15550101"),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = settings,
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = {},
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = { removed ->
                            settings =
                                settings.copy(
                                    doNotReplyExclusions = settings.doNotReplyExclusions - removed,
                                )
                        },
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AwayModeTestTags.exclusionRemoveButton("+15550101"))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.settings_auto_reply_exclusions_empty))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag(AwayModeTestTags.EXCLUSION_PICK_CONTACT_BUTTON)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun smartSortingEmptyStates_exposePoliteLiveRegionsAndKeywordSectionHeading() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmartSortingCard(
                        savedMoveRules = emptyList(),
                        savedKeywordRules = emptyList(),
                        customFolders = emptyList(),
                        onDeleteMoveRule = {},
                        onDeleteCustomFolder = { _, _ -> },
                        onRenameCustomFolder = { _, _ -> },
                        onResortAllMessages = {},
                        initialExpanded = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.settings_smart_sorting_no_rules))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithText(context.getString(R.string.settings_smart_sorting_keyword_section_title))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule
            .onNodeWithText(context.getString(R.string.settings_smart_sorting_no_keyword_rules))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithText(context.getString(R.string.settings_smart_sorting_no_folders))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.ADD_KEYWORD_RULE_BUTTON)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun perSimEmptyNote_exposesPoliteLiveRegionWithoutAffectingToggle() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var enabled by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                SettingsPerSimNotificationChannelsSection(
                    enabled = enabled,
                    simChannels = emptyList(),
                    onToggleEnabled = { enabled = it },
                    onOpenChannelSettings = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_PER_SIM_NOTIFICATION_CHANNELS_SWITCH)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.settings_notifications_per_sim_empty_note))
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_PER_SIM_NOTIFICATION_CHANNELS_SWITCH)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }
}
