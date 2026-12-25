package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
@Config(sdk = [34], qualifiers = "w480dp-h900dp-xxhdpi")
class AwayModePresetAdaptiveReflowTest {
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
    fun awayModePresetActions_inlineWhenWide_andStackFullWidthAt320dpAnd200PercentScale() {
        var containerWidthDp by mutableStateOf(480.dp)
        var activeFontScale by mutableStateOf(1.0f)
        var savedMessage: String? = null

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = activeFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(containerWidthDp).testTag("away_card_container")) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            SettingsAwayModeCard(
                                settings = AwayModeSettings(isEnabled = true),
                                activeSims = emptyList(),
                                onToggleEnabled = {},
                                onConfirmCarrierCostAndEnable = {},
                                onSelectPreset = {},
                                onSavePresetMessage = { _, message -> savedMessage = message },
                                onSetExpiryDurationMinutes = {},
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
        }
        composeRule.waitForIdle()

        val saveWide = boundsOfTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON)
        val resetWide = boundsOfTag(AwayModeTestTags.MESSAGE_RESET_BUTTON)
        assertTrue(
            "Expected Save and Reset inline on wide container (save=$saveWide, reset=$resetWide)",
            resetWide.left >= saveWide.right - 1f && resetWide.top < saveWide.bottom,
        )

        containerWidthDp = 320.dp
        activeFontScale = 1.0f
        composeRule.waitForIdle()
        assertPresetActionsStackedWithinContainer("320dp/1.0f")

        activeFontScale = 2.0f
        composeRule.waitForIdle()
        assertPresetActionsStackedWithinContainer("320dp/2.0f")

        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performTextInput("In a meeting, back soon.")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals("In a meeting, back soon.", savedMessage)
    }

    private fun assertPresetActionsStackedWithinContainer(caseLabel: String) {
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_RESET_BUTTON).performScrollTo().assertIsDisplayed()

        val containerBounds = boundsOfTag("away_card_container")
        val saveBounds = boundsOfTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON)
        val resetBounds = boundsOfTag(AwayModeTestTags.MESSAGE_RESET_BUTTON)

        assertTrue(
            "Expected stacked actions at $caseLabel (save=$saveBounds, reset=$resetBounds)",
            resetBounds.top >= saveBounds.bottom - 1f,
        )
        assertTrue(
            "Expected Save button within container at $caseLabel (save=$saveBounds, container=$containerBounds)",
            saveBounds.right <= containerBounds.right + 1f,
        )
        assertTrue(
            "Expected Reset button within container at $caseLabel (reset=$resetBounds, container=$containerBounds)",
            resetBounds.right <= containerBounds.right + 1f,
        )
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_SAVE_BUTTON).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_RESET_BUTTON).assertHeightIsAtLeast(48.dp)
    }

    private fun boundsOfTag(tag: String) = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
}
