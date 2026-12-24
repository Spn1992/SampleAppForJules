package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN489SemanticPrimitivesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectableActionItem_exposesButtonOutsideSelectionAndCheckboxInSelectionMode() {
        var isSelectionMode by mutableStateOf(false)
        var isSelected by mutableStateOf(false)
        var primaryClicks = 0

        setSelectableActionTileContent(
            isSelectionMode = { isSelectionMode },
            isSelected = { isSelected },
            onToggleSelect = { isSelected = !isSelected },
            onPrimaryClick = { primaryClicks++ },
            onLongClick = {
                isSelectionMode = true
                isSelected = true
            },
        )

        val tile = composeRule.onNodeWithTag("selectable_action_tile")
        tile
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        val normalConfig = tile.fetchSemanticsNode().config
        assertEquals("Open photo", normalConfig.getOrNull(SemanticsActions.OnClick)?.label)
        assertEquals("Select items", normalConfig.getOrNull(SemanticsActions.OnLongClick)?.label)
        assertTrue(normalConfig.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == "Select items" })
        assertRootInvariants()

        tile.performClick()
        composeRule.waitForIdle()
        assertEquals(1, primaryClicks)

        tile.performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertSelectionModeTileState(isChecked = true, expectedState = "Selected", expectedClickLabel = "Deselect photo")
        assertRootInvariants()

        tile.performClick()
        composeRule.waitForIdle()
        assertSelectionModeTileState(isChecked = false, expectedState = "Not selected", expectedClickLabel = "Select photo")
    }

    private fun setSelectableActionTileContent(
        isSelectionMode: () -> Boolean,
        isSelected: () -> Boolean,
        onToggleSelect: () -> Unit,
        onPrimaryClick: () -> Unit,
        onLongClick: () -> Unit,
    ) {
        composeRule.setContent {
            MySmsTheme {
                val selectionMode = isSelectionMode()
                val selected = isSelected()
                Box(
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .selectableActionItem(
                                isSelected = selected,
                                isSelectionMode = selectionMode,
                                onToggleSelect = onToggleSelect,
                                onPrimaryClick = onPrimaryClick,
                                onLongClick = onLongClick,
                                primaryClickLabel = "Open photo",
                                selectionClickLabel = if (selected) "Deselect photo" else "Select photo",
                                longClickLabel = "Select items",
                                stateDescription =
                                    if (selectionMode) {
                                        if (selected) "Selected" else "Not selected"
                                    } else {
                                        null
                                    },
                            ).padding(12.dp)
                            .testTag("selectable_action_tile"),
                ) {
                    Text("Photo tile")
                }
            }
        }
    }

    private fun assertSelectionModeTileState(
        isChecked: Boolean,
        expectedState: String,
        expectedClickLabel: String,
    ) {
        val node = composeRule.onNodeWithTag("selectable_action_tile")
        node
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expectedState))
        if (isChecked) node.assertIsOn() else node.assertIsOff()
        val clickLabel =
            node
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.label
        assertEquals(expectedClickLabel, clickLabel)
    }

    private fun assertRootInvariants() {
        val root = composeRule.onRoot().fetchSemanticsNode()
        root.assertClickableNodesHaveRole()
        root.assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun singleSelectFlowGroup_enforcesSelectableGroupAndRadioButtonRole() {
        var selectedOption by mutableStateOf("alpha")
        val options = listOf("alpha" to "Alpha", "beta" to "Beta")

        composeRule.setContent {
            MySmsTheme {
                PrivateSmsSingleSelectFlowGroup(
                    modifier = Modifier.testTag("flow_radio_group"),
                ) {
                    options.forEach { (key, label) ->
                        val isSelected = selectedOption == key
                        Surface(
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .selectableRadioOption(
                                        selected = isSelected,
                                        onClick = { selectedOption = key },
                                    ).testTag("flow_radio_$key"),
                        ) {
                            Text(text = label, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }
        }

        composeRule
            .onNodeWithTag("flow_radio_group")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        composeRule
            .onNodeWithTag("flow_radio_alpha")
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNodeWithTag("flow_radio_beta")
            .assertIsNotSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        val root = composeRule.onRoot().fetchSemanticsNode()
        root.assertSelectableGroupChildrenAreSelectable()
        root.assertClickableNodesHaveRole()
        root.assertSubtreeVoiceLabelAndToggleSemantics()

        composeRule.onNodeWithTag("flow_radio_beta").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("flow_radio_alpha").assertIsNotSelected()
        composeRule.onNodeWithTag("flow_radio_beta").assertIsSelected()
    }

    @Test
    fun selectableRadioOptionBorder_defaultsToPrimaryWhenSelectedAndControlBorderWhenUnselected() {
        var selectedBorder: BorderStroke? = null
        var unselectedBorder: BorderStroke? = null
        var expectedSelectedColor: androidx.compose.ui.graphics.Color? = null
        var expectedUnselectedColor: androidx.compose.ui.graphics.Color? = null

        composeRule.setContent {
            MySmsTheme {
                expectedSelectedColor = MaterialTheme.colorScheme.primary
                expectedUnselectedColor = LocalPrivateSmsExtendedColors.current.controlBorder
                PrivateSmsSingleSelectFlowGroup {
                    selectedBorder = selectableRadioOptionBorder(selected = true)
                    unselectedBorder = selectableRadioOptionBorder(selected = false)
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(1.5.dp, selectedBorder?.width)
        assertEquals(SolidColor(requireNotNull(expectedSelectedColor)), selectedBorder?.brush)
        assertEquals(1.dp, unselectedBorder?.width)
        assertEquals(SolidColor(requireNotNull(expectedUnselectedColor)), unselectedBorder?.brush)
    }
}
