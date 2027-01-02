package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    @Config(sdk = [34], qualifiers = "w520dp-h800dp-xxhdpi")
    fun fiveActionSelectionBar_stacksActionsAt440dpAnd490dpWithoutSqueezingCountLabel() {
        var widthDp by mutableStateOf(440)
        var fontScale by mutableStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = fontScale),
            ) {
                MySmsTheme {
                    Column(modifier = Modifier.width(widthDp.dp)) {
                        PrivateSmsSelectionTopBar(
                            selectedCount = 12,
                            onCloseSelection = {},
                            onSelectAll = {},
                            allSelected = false,
                            actionCount = 5,
                            closeButtonModifier = Modifier.testTag("selection_close_btn"),
                            selectAllButtonModifier = Modifier.testTag("selection_select_all_btn"),
                            actions = { FiveSelectionActionButtons() },
                        )
                    }
                }
            }
        }

        for (candidateWidth in listOf(440, 490)) {
            for (candidateScale in listOf(1.0f, 1.45f)) {
                composeRule.runOnIdle {
                    widthDp = candidateWidth
                    fontScale = candidateScale
                }
                composeRule.waitForIdle()

                val countBounds = composeRule.onNodeWithText("12 selected").assertIsDisplayed().getUnclippedBoundsInRoot()
                val action1Bounds = composeRule.onNodeWithTag("action_1").assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(
                    "Expected stacked action row at ${candidateWidth}dp / ${candidateScale}x " +
                        "(count.bottom=${countBounds.bottom}, action.top=${action1Bounds.top})",
                    action1Bounds.top >= countBounds.bottom,
                )
                assertTrue(
                    "Expected count label width >= 120.dp at ${candidateWidth}dp / ${candidateScale}x, " +
                        "got ${countBounds.right - countBounds.left}",
                    (countBounds.right - countBounds.left) >= 120.dp,
                )
                composeRule.onNodeWithTag("selection_close_btn").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                composeRule.onNodeWithTag("selection_select_all_btn").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                composeRule
                    .onNodeWithTag("action_5")
                    .assertIsDisplayed()
                    .assertWidthIsAtLeast(48.dp)
                    .assertHeightIsAtLeast(48.dp)
            }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w640dp-h800dp-xxhdpi")
    fun fiveActionSelectionBar_staysSingleRowAt600dpNormalFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                MySmsTheme {
                    Column(modifier = Modifier.width(600.dp)) {
                        PrivateSmsSelectionTopBar(
                            selectedCount = 4,
                            onCloseSelection = {},
                            onSelectAll = {},
                            allSelected = false,
                            actionCount = 5,
                            actions = { FiveSelectionActionButtons() },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val countBounds = composeRule.onNodeWithText("4 selected").assertIsDisplayed().getUnclippedBoundsInRoot()
        val action1Bounds = composeRule.onNodeWithTag("action_1").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Expected single-row layout at 600dp/1.0x (count.bottom=${countBounds.bottom}, action.top=${action1Bounds.top})",
            action1Bounds.top < countBounds.bottom,
        )
    }

    @androidx.compose.runtime.Composable
    private fun FiveSelectionActionButtons() {
        val touchModifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        IconButton(onClick = {}, modifier = touchModifier.testTag("action_1")) {
            Icon(Icons.Outlined.PushPin, contentDescription = "Pin")
        }
        IconButton(onClick = {}, modifier = touchModifier.testTag("action_2")) {
            Icon(Icons.Outlined.MarkEmailRead, contentDescription = "Read")
        }
        IconButton(onClick = {}, modifier = touchModifier.testTag("action_3")) {
            Icon(Icons.Outlined.Archive, contentDescription = "Archive")
        }
        IconButton(onClick = {}, modifier = touchModifier.testTag("action_4")) {
            Icon(Icons.Outlined.Delete, contentDescription = "Delete")
        }
        IconButton(onClick = {}, modifier = touchModifier.testTag("action_5")) {
            Icon(Icons.Outlined.MoreVert, contentDescription = "More")
        }
    }
}
