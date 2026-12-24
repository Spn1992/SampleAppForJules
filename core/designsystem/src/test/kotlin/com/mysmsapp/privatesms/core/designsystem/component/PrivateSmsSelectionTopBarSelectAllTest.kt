package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class PrivateSmsSelectionTopBarSelectAllTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectAllButton_has48dpTouchTargetAndDynamicContentDescriptions() {
        var allSelected by mutableStateOf(false)
        var toggleCount = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsSelectionTopBar(
                    selectedCount = if (allSelected) 5 else 2,
                    onCloseSelection = {},
                    onSelectAll = {
                        toggleCount += 1
                        allSelected = !allSelected
                    },
                    allSelected = allSelected,
                    selectAllButtonModifier = Modifier.testTag("selection_select_all_btn"),
                    actions = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("selection_select_all_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Select all")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggleCount)
        composeRule
            .onNodeWithTag("selection_select_all_btn")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Deselect all")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, toggleCount)
        composeRule
            .onNodeWithTag("selection_select_all_btn")
            .assertContentDescriptionEquals("Select all")
    }

    @Test
    fun selectAllButton_remainsVisibleAt320dpAnd200PercentScale() {
        var toggled = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Column(modifier = Modifier.width(320.dp)) {
                        PrivateSmsSelectionTopBar(
                            selectedCount = 3,
                            onCloseSelection = {},
                            onSelectAll = { toggled += 1 },
                            allSelected = false,
                            selectAllButtonModifier = Modifier.testTag("selection_select_all_btn"),
                            actions = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("3 selected").assertIsDisplayed()
        composeRule
            .onNodeWithTag("selection_select_all_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggled)
    }
}
