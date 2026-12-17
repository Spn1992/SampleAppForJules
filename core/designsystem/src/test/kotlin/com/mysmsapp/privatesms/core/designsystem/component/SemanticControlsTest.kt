package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class SemanticControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mySmsBottomNavBar_exposesTabRoleSelectedStateSelectableGroupAndSingleLabel() {
        composeRule.setContent {
            var currentTab by remember { mutableStateOf(PrimaryBottomNavTab.MESSAGES) }
            MySmsTheme {
                MySmsBottomNavBar(
                    selectedTab = currentTab,
                    onSelectTab = { currentTab = it },
                )
            }
        }

        val groupNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
                ).fetchSemanticsNodes()
        assertTrue("MySmsBottomNavBar must expose SelectableGroup", groupNodes.isNotEmpty())

        PrimaryBottomNavTab.entries.forEach { tab ->
            val node = composeRule.onNodeWithTag("nav_tab_${tab.name}")
            node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            val semanticsNode = node.fetchSemanticsNode()
            val textValues =
                semanticsNode.config
                    .getOrElse(SemanticsProperties.Text) { emptyList() }
                    .map { it.text }
            assertEquals("Tab must expose single non-duplicated label", listOf(tab.label), textValues)
            assertNull(
                "Tab icon must be decorative with no duplicate contentDescription",
                semanticsNode.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null },
            )
        }

        composeRule.onNodeWithTag("nav_tab_MESSAGES").assertIsSelected()
        composeRule.onNodeWithTag("nav_tab_FINANCE").assertIsNotSelected()

        composeRule.onNodeWithTag("nav_tab_FINANCE").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_FINANCE").assertIsSelected()
        composeRule.onNodeWithTag("nav_tab_MESSAGES").assertIsNotSelected()
    }

    @Test
    fun selectableRadioRow_exposesRadioButtonRoleAndSelectedStateInsideSelectableGroup() {
        composeRule.setContent {
            var selectedIndex by remember { mutableStateOf(0) }
            MySmsTheme {
                Column(modifier = Modifier.selectableGroup()) {
                    SelectableRadioRow(
                        title = "Visible Drive folder",
                        subtitle = "User-visible folder",
                        selected = selectedIndex == 0,
                        onClick = { selectedIndex = 0 },
                        modifier = Modifier.testTag("radio_0"),
                    )
                    SelectableRadioRow(
                        title = "Hidden appDataFolder",
                        subtitle = "Hidden app folder",
                        selected = selectedIndex == 1,
                        onClick = { selectedIndex = 1 },
                        modifier = Modifier.testTag("radio_1"),
                    )
                }
            }
        }

        assertTrue(
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )

        composeRule
            .onNodeWithTag("radio_0")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("radio_1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        composeRule.onNodeWithTag("radio_1").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("radio_1").assertIsSelected()
        composeRule.onNodeWithTag("radio_0").assertIsNotSelected()
    }

    @Test
    fun selectableOptionChip_exposesRadioButtonRoleAndSelectedStateInsideSelectableGroup() {
        composeRule.setContent {
            var selected by remember { mutableStateOf("EXPENSE") }
            MySmsTheme {
                Row(modifier = Modifier.selectableGroup()) {
                    SelectableOptionChip(
                        label = "Expense",
                        selected = selected == "EXPENSE",
                        onClick = { selected = "EXPENSE" },
                        modifier = Modifier.testTag("chip_expense"),
                    )
                    SelectableOptionChip(
                        label = "Transfer",
                        selected = selected == "TRANSFER",
                        onClick = { selected = "TRANSFER" },
                        modifier = Modifier.testTag("chip_transfer"),
                    )
                }
            }
        }

        assertTrue(
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        composeRule
            .onNodeWithTag("chip_expense")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("chip_transfer")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("chip_transfer").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chip_transfer").assertIsSelected()
        composeRule.onNodeWithTag("chip_expense").assertIsNotSelected()
    }

    @Test
    fun simSelectorChip_exposesButtonRoleOnClickLabelAndMergedLabel() {
        var clicked = false
        composeRule.setContent {
            MySmsTheme {
                SimSelectorChip(
                    label = "SIM 1 · Airtel",
                    onClickLabel = "Switch SIM",
                    onClick = { clicked = true },
                    modifier = Modifier.testTag("sim_chip"),
                )
            }
        }

        val node = composeRule.onNodeWithTag("sim_chip")
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val semanticsNode = node.fetchSemanticsNode()
        val clickAction = semanticsNode.config[SemanticsActions.OnClick]
        assertEquals("Switch SIM", clickAction.label)
        val texts = semanticsNode.config[SemanticsProperties.Text].map { it.text }
        assertEquals(listOf("SIM 1 · Airtel"), texts)
        assertNull(semanticsNode.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null })

        node.performClick()
        assertTrue(clicked)
    }

    @Test
    fun toggleableChecklistRow_exposesSingleCheckboxNodeWithoutDuplicateChildCheckbox() {
        composeRule.setContent {
            var checked by remember { mutableStateOf(false) }
            MySmsTheme {
                ToggleableChecklistRow(
                    title = "Family Deed Scan",
                    subtitle = "Private Vault · 2 messages · 1 attachment",
                    checked = checked,
                    onCheckedChange = { checked = it },
                    modifier = Modifier.testTag("checklist_row"),
                )
            }
        }

        val row = composeRule.onNodeWithTag("checklist_row")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        row.assertIsOff()

        // Must have exactly one ToggleableState node in the entire tree (no duplicate interactive child Checkbox)
        val toggleableNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals("Expected exactly one toggleable node for the row", 1, toggleableNodes.size)
        assertEquals(ToggleableState.Off, toggleableNodes.single().config[SemanticsProperties.ToggleableState])

        row.performClick()
        composeRule.waitForIdle()
        row.assertIsOn()
    }

    @Test
    fun privateSmsToggleRow_exposesSingleSwitchNodeMergedLabelAndMin48dpTarget() {
        composeRule.setContent {
            var checked by remember { mutableStateOf(false) }
            MySmsTheme {
                PrivateSmsToggleRow(
                    title = "Enable auto-delete OTPs",
                    subtitle = "Remove expired codes after 24 hours",
                    checked = checked,
                    onCheckedChange = { checked = it },
                    modifier = Modifier.testTag("toggle_row"),
                )
            }
        }

        val row = composeRule.onNodeWithTag("toggle_row")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        row.assertIsOff()
        row.assertHeightIsAtLeast(48.dp)

        val toggleableNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals("Expected single toggleable node for PrivateSmsToggleRow", 1, toggleableNodes.size)

        val texts = row.fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
        assertTrue(texts.contains("Enable auto-delete OTPs"))

        row.performClick()
        composeRule.waitForIdle()
        row.assertIsOn()
    }

    @Test
    fun privateSmsCheckboxRow_exposesSingleCheckboxNodeAndMin48dpTarget() {
        composeRule.setContent {
            var checked by remember { mutableStateOf(false) }
            MySmsTheme {
                PrivateSmsCheckboxRow(
                    title = "Include attachments",
                    subtitle = "Export images and files",
                    checked = checked,
                    onCheckedChange = { checked = it },
                    modifier = Modifier.testTag("checkbox_row"),
                )
            }
        }

        val row = composeRule.onNodeWithTag("checkbox_row")
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        row.assertIsOff()
        row.assertHeightIsAtLeast(48.dp)

        val toggleableNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals("Expected single toggleable node for PrivateSmsCheckboxRow", 1, toggleableNodes.size)

        row.performClick()
        composeRule.waitForIdle()
        row.assertIsOn()
    }

    @Test
    fun privateSmsSwitch_andWaveAk1Controls_exposeAccessibleSemanticsAndActions() {
        var switchChecked = false
        var checkboxChecked = false
        var outlinedClicked = false
        var chipSelected = false
        var fabClicked = false

        composeRule.setContent {
            MySmsTheme {
                Column {
                    PrivateSmsSwitch(
                        checked = switchChecked,
                        onCheckedChange = { switchChecked = it },
                        contentDescription = "Biometric unlock",
                        modifier = Modifier.testTag("standalone_switch"),
                    )
                    PrivateSmsCheckbox(
                        checked = checkboxChecked,
                        onCheckedChange = { checkboxChecked = it },
                        modifier = Modifier.testTag("standalone_checkbox"),
                    )
                    PrivateSmsOutlinedButton(
                        onClick = { outlinedClicked = true },
                        modifier = Modifier.testTag("outlined_btn"),
                    ) {
                        Text("Export CSV")
                    }
                    PrivateSmsFilterChip(
                        selected = chipSelected,
                        onClick = { chipSelected = !chipSelected },
                        label = { Text("Unread") },
                        modifier = Modifier.testTag("filter_chip"),
                    )
                    PrivateSmsExtendedFab(
                        onClick = { fabClicked = true },
                        icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        text = { Text("New message") },
                        modifier = Modifier.testTag("extended_fab"),
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag("standalone_switch")
            .assertContentDescriptionEquals("Biometric unlock")
            .performClick()
        composeRule.onNodeWithTag("standalone_checkbox").performClick()
        composeRule.onNodeWithTag("outlined_btn").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("filter_chip").performClick()
        composeRule.onNodeWithTag("extended_fab").performClick()
        composeRule.waitForIdle()

        assertTrue(switchChecked)
        assertTrue(checkboxChecked)
        assertTrue(outlinedClicked)
        assertTrue(chipSelected)
        assertTrue(fabClicked)
    }

    @Test
    fun privateSmsFilterChip_rendersSelectedCheckmarkSwapsLeadingIconPreservesRoleAndTouchTarget() {
        composeRule.setContent {
            var selected by remember { mutableStateOf(false) }
            MySmsTheme(themePreference = ThemePreference.AMOLED) {
                PrivateSmsFilterChip(
                    selected = selected,
                    onClick = { selected = !selected },
                    label = { Text("Starred") },
                    role = Role.RadioButton,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = null,
                            modifier = Modifier.testTag("domain_star_icon"),
                        )
                    },
                    modifier = Modifier.testTag("starred_chip"),
                )
            }
        }
        composeRule.waitForIdle()

        val chip = composeRule.onNodeWithTag("starred_chip")
        chip
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Unselected: domain leading icon is shown, checkmark is absent
        composeRule.onNodeWithTag("domain_star_icon", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true).assertDoesNotExist()

        // Select chip: swaps to decorative checkmark without polluting ContentDescription
        chip.performClick()
        composeRule.waitForIdle()

        chip.assertIsSelected()
        composeRule.onNodeWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("domain_star_icon", useUnmergedTree = true).assertDoesNotExist()
        assertNull(
            "Checkmark leading icon must be decorative with no duplicate contentDescription",
            chip.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.ContentDescription) { null },
        )
    }
}
