package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsSelectableOptionCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `SettingsSelectableOptionCard exposes RadioButton semantics, minimum touch target, and optional subtitle tag`() {
        var selectedIndex by mutableStateOf(0)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.selectableGroup()) {
                    SettingsSelectableOptionCard(
                        title = "Option A",
                        selected = selectedIndex == 0,
                        onClick = { selectedIndex = 0 },
                        subtitle = "Subtitle A",
                        subtitleTestTag = "option_a_subtitle",
                        testTag = "option_a",
                    )
                    SettingsSelectableOptionCard(
                        title = "Option B",
                        selected = selectedIndex == 1,
                        onClick = { selectedIndex = 1 },
                        testTag = "option_b",
                    )
                }
            }
        }

        val isRadioButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

        composeRule
            .onNodeWithTag("option_a")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(isRadioButton)
            .assertIsSelected()

        composeRule
            .onNodeWithTag("option_a_subtitle", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Subtitle A")

        composeRule
            .onNodeWithTag("option_b")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(isRadioButton)
            .assertIsNotSelected()
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, selectedIndex)
        composeRule.onNodeWithTag("option_a").assertIsNotSelected()
        composeRule.onNodeWithTag("option_b").assertIsSelected()
    }

    @Test
    fun `Action slot picker options expose RadioButton semantics, selection state, and swap indicator tags`() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsNotificationActionSlotsSection(
                        config = NotificationActionSlotsConfig.DEFAULT,
                        onSelectSlotAction = { _, _ -> },
                        onSelectShadeMuteDuration = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.notificationActionSlotRow(0))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val isRadioButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        NotificationActionSlotOption.entries.forEach { option ->
            composeRule
                .onNodeWithTag(SettingsTestTags.notificationActionSlotOption(0, option))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(isRadioButton)
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.Selected,
                        option == NotificationActionSlotOption.REPLY,
                    ),
                )
        }

        composeRule
            .onNodeWithTag(
                SettingsTestTags.notificationActionSlotSwapIndicator(NotificationActionSlotOption.MARK_AS_READ),
                useUnmergedTree = true,
            ).assertIsDisplayed()
    }
}
