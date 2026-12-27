package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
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
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not selected"))
        contentNode.fetchSemanticsNode().assertVoiceLabelAndToggleSemantics()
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
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected"))
        contentNode.fetchSemanticsNode().assertVoiceLabelAndToggleSemantics()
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
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assertIsOn()
        composeRule
            .onNodeWithTag("recycle_card_content")
            .fetchSemanticsNode()
            .assertVoiceLabelAndToggleSemantics()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun selectableActionCard_longClickOnlySupportsKeyboardFocusActivationAndCustomAction() {
        var longClicks = 0
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.AMOLED) {
                SelectableActionCard(
                    isSelected = false,
                    isSelectionMode = false,
                    onToggleSelect = {},
                    onPrimaryClick = null,
                    onLongClick = { longClicks++ },
                    longClickLabel = "Select trashed message",
                    modifier = Modifier.testTag("kb_recycle_outer"),
                    contentModifier = Modifier.testTag("kb_recycle_content"),
                ) {
                    Text("Trashed message")
                }
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        val contentNode = composeRule.onNodeWithTag("kb_recycle_content")
        contentNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            .requestFocus()
            .assertIsFocused()

        contentNode.performKeyInput { pressKey(Key.Spacebar) }
        composeRule.waitForIdle()
        assertEquals(1, longClicks)

        contentNode.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(2, longClicks)

        contentNode.performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()
        assertEquals(3, longClicks)

        contentNode.performKeyInput { pressKey(Key.Menu) }
        composeRule.waitForIdle()
        assertEquals(4, longClicks)

        contentNode.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.F10)
            }
        }
        composeRule.waitForIdle()
        assertEquals(5, longClicks)

        val customActions =
            contentNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertEquals(listOf("Select trashed message"), customActions.map { it.label })
        assertTrue(customActions.single().action())
        assertEquals(6, longClicks)
    }

    @Test
    fun longClickOnlyAction_rendersVisibleFocusIndicatorAcrossThemesAndExposesButtonRole() {
        var theme by mutableStateOf(ThemePreference.LIGHT)
        composeRule.setContent {
            MySmsTheme(themePreference = theme) {
                Box(modifier = Modifier.padding(16.dp)) {
                    SelectableActionCard(
                        isSelected = false,
                        isSelectionMode = false,
                        onToggleSelect = {},
                        onPrimaryClick = null,
                        onLongClick = {},
                        longClickLabel = "Copy item",
                        modifier = Modifier.testTag("focus_card_outer"),
                        contentModifier = Modifier.testTag("focus_card_content"),
                    ) {
                        Text("Focusable card")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val contentNode = composeRule.onNodeWithTag("focus_card_content")
        val unfocusedBitmap = contentNode.captureToImage().asAndroidBitmap()

        contentNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .requestFocus()
            .assertIsFocused()
        composeRule.waitForIdle()

        listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { targetTheme ->
            theme = targetTheme
            composeRule.waitForIdle()
            contentNode.assertIsFocused()
            val focusedBitmap = contentNode.captureToImage().asAndroidBitmap()
            if (targetTheme == ThemePreference.LIGHT) {
                assertTrue(
                    "Focusing longClickOnly card must render a visible focus indicator",
                    !unfocusedBitmap.sameAs(focusedBitmap),
                )
            }
        }
        assertNoNestedInteractiveNodes()
    }

    @Suppress("LongMethod")
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun selectableActionCard_primaryClickWithLongClickSupportsKeyboardContextMenuAndCustomAction() {
        var primaryClicks = 0
        var longClicks = 0
        lateinit var inputModeManager: InputModeManager
        composeRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MySmsTheme(themePreference = ThemePreference.DARK) {
                SelectableActionCard(
                    isSelected = false,
                    isSelectionMode = false,
                    onToggleSelect = {},
                    onPrimaryClick = { primaryClicks++ },
                    onLongClick = { longClicks++ },
                    primaryClickLabel = "Review message",
                    longClickLabel = "Select items",
                    modifier = Modifier.testTag("kb_quarantine_outer"),
                    contentModifier = Modifier.testTag("kb_quarantine_content"),
                ) {
                    Text("Quarantined spam")
                }
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        val contentNode = composeRule.onNodeWithTag("kb_quarantine_content")
        contentNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))

        composeRule.runOnIdle {
            inputModeManager.requestInputMode(InputMode.Keyboard)
        }
        composeRule.waitForIdle()
        contentNode.requestFocus().assertIsFocused()
        contentNode.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(1, primaryClicks)
        assertEquals(0, longClicks)

        contentNode.performKeyInput { pressKey(Key.Menu) }
        composeRule.waitForIdle()
        assertEquals(1, primaryClicks)
        assertEquals(1, longClicks)

        contentNode.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.F10)
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, primaryClicks)
        assertEquals(2, longClicks)

        val customActions =
            contentNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertEquals(listOf("Select items"), customActions.map { it.label })
        assertTrue(customActions.single().action())
        assertEquals(1, primaryClicks)
        assertEquals(3, longClicks)

        contentNode.performClick()
        composeRule.waitForIdle()
        assertEquals(2, primaryClicks)
        assertEquals(3, longClicks)
    }

    @Test
    fun selectableActionCard_radioModeExposesRadioButtonRoleSelectedStateAndDecorativeIndicator() {
        var selectedId by mutableStateOf("tx-1")
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                Column(modifier = Modifier.testTag("radio_group").selectableGroup()) {
                    listOf("tx-1" to "UPI Refund", "tx-2" to "Bank Transfer").forEach { (id, title) ->
                        SelectableActionCard(
                            isSelected = selectedId == id,
                            isSelectionMode = true,
                            selectionRole = Role.RadioButton,
                            onToggleSelect = { selectedId = id },
                            checkboxModifier = Modifier.testTag("radio_indicator_$id"),
                            modifier = Modifier.testTag("radio_outer_$id"),
                            contentModifier = Modifier.testTag("radio_content_$id"),
                        ) {
                            Text(title)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertNoNestedInteractiveNodes()
        composeRule
            .onNodeWithTag("radio_group")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        val first = composeRule.onNodeWithTag("radio_content_tx-1")
        val second = composeRule.onNodeWithTag("radio_content_tx-2")

        first
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
            .assertIsSelected()
        second
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
            .assertIsNotSelected()

        composeRule
            .onNodeWithTag("radio_indicator_tx-1", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))

        second.performClick()
        composeRule.waitForIdle()

        assertEquals("tx-2", selectedId)
        first.assertIsNotSelected()
        second.assertIsSelected()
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
        val mergedRoot = composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode()
        val unmergedRoot = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        mergedRoot.assertNoNestedInteractiveNodes()
        unmergedRoot.assertNoNestedInteractiveNodes()
        mergedRoot.assertClickableNodesHaveRole()
        unmergedRoot.assertClickableNodesHaveRole()
    }
}
