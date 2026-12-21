package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SelectableActionCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectableActionCard_selectionModeExposesSingleCheckboxNodeAndSiblingActions() {
        var selected by mutableStateOf(false)
        var actionClicks = 0
        setSelectionModeCardContent(
            isSelected = { selected },
            onToggleSelect = { selected = !selected },
            onSiblingClick = { actionClicks++ },
        )

        assertNoNestedInteractiveNodes()
        composeRule
            .onNodeWithTag("card_outer")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))

        val contentNode = composeRule.onNodeWithTag("card_content")
        contentNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsNotSelected()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not selected"))
        assertEquals("Select invoice", contentNode.fetchSemanticsNode().config[SemanticsActions.OnClick].label)

        val toggleableNodes =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertEquals(1, toggleableNodes.size)
        composeRule.onNodeWithTag("card_visual_checkbox", useUnmergedTree = true).assertIsDisplayed()

        contentNode.performClick()
        composeRule.waitForIdle()
        contentNode
            .assertIsSelected()
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected"))
        assertEquals(0, actionClicks)

        composeRule.onNodeWithTag("card_sibling_action").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        assertEquals(1, actionClicks)
        assertTrue(selected)
    }

    @Test
    fun selectableActionCard_disabledPrimaryClickOmitsOnClickAndPreservesLongPress() {
        var selectionMode by mutableStateOf(false)
        var selected by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.AMOLED) {
                SelectableActionCard(
                    isSelected = selected,
                    isSelectionMode = selectionMode,
                    onToggleSelect = { selected = !selected },
                    onPrimaryClick = null,
                    onLongClick = {
                        selectionMode = true
                        selected = true
                    },
                    modifier = Modifier.testTag("recycle_card_outer"),
                    contentModifier = Modifier.testTag("recycle_card_content"),
                    actions = {
                        PrivateSmsOutlinedButton(
                            onClick = {},
                            modifier = Modifier.testTag("recycle_card_restore"),
                        ) {
                            Text("Restore")
                        }
                    },
                ) {
                    Text("Trashed message")
                }
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        composeRule
            .onNodeWithTag("recycle_card_content")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))

        val longClickAction =
            composeRule
                .onNodeWithTag("recycle_card_content")
                .fetchSemanticsNode()
                .config[SemanticsActions.OnLongClick]
        assertTrue(longClickAction.action?.invoke() == true)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("recycle_card_content")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsSelected()
            .assertIsOn()
    }

    private fun setSelectionModeCardContent(
        isSelected: () -> Boolean,
        onToggleSelect: () -> Unit,
        onSiblingClick: () -> Unit,
    ) {
        composeRule.setContent {
            val selectedNow = isSelected()
            MySmsTheme(themePreference = ThemePreference.DARK) {
                SelectableActionCard(
                    isSelected = selectedNow,
                    isSelectionMode = true,
                    onToggleSelect = onToggleSelect,
                    onPrimaryClick = {},
                    onLongClick = {},
                    selectionClickLabel = if (selectedNow) "Deselect invoice" else "Select invoice",
                    stateDescription = if (selectedNow) "Selected" else "Not selected",
                    checkboxModifier = Modifier.testTag("card_visual_checkbox"),
                    modifier = Modifier.testTag("card_outer"),
                    contentModifier = Modifier.testTag("card_content"),
                    actions = {
                        PrivateSmsOutlinedButton(
                            onClick = onSiblingClick,
                            modifier = Modifier.testTag("card_sibling_action"),
                        ) {
                            Text("Restore")
                        }
                    },
                ) {
                    Text("Bank alert")
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertNoNestedInteractiveNodes() {
        checkNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        checkNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
    }

    private fun checkNoNestedInteractiveNodes(root: SemanticsNode) {
        fun SemanticsNode.isInteractive(): Boolean = SemanticsActions.OnClick in config || SemanticsProperties.ToggleableState in config

        fun walk(
            node: SemanticsNode,
            interactiveAncestor: SemanticsNode?,
        ) {
            val currentIsInteractive = node.isInteractive()
            if (currentIsInteractive && interactiveAncestor != null) {
                fail(
                    "Nested interactive semantics node ${node.config} found inside ancestor ${interactiveAncestor.config}",
                )
            }
            val nextAncestor = if (currentIsInteractive) node else interactiveAncestor
            node.children.forEach { child -> walk(child, nextAncestor) }
        }

        walk(root, interactiveAncestor = null)
    }
}
