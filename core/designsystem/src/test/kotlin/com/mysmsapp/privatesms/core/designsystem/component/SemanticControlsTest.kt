package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            node
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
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

        composeRule.onNodeWithTag("nav_tab_SEARCH").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_SEARCH").assertIsSelected()
        composeRule.onNodeWithTag("nav_tab_FINANCE").assertIsNotSelected()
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
    fun privateSmsSwitch_andWaveAk1Controls_exposeAccessibleSemanticsAndActions() {
        var switchChecked = false
        var outlinedClicked = false
        var chipSelected = false

        composeRule.setContent {
            MySmsTheme {
                Column {
                    PrivateSmsSwitch(
                        checked = switchChecked,
                        onCheckedChange = { switchChecked = it },
                        contentDescription = "Biometric unlock",
                        modifier = Modifier.testTag("standalone_switch"),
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
                }
            }
        }

        composeRule
            .onNodeWithTag("standalone_switch")
            .assertContentDescriptionEquals("Biometric unlock")
            .performClick()
        composeRule.onNodeWithTag("outlined_btn").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("filter_chip").performClick()
        composeRule.waitForIdle()

        assertTrue(switchChecked)
        assertTrue(outlinedClicked)
        assertTrue(chipSelected)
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

    @Test
    fun privateSmsFilterChip_showsDefaultCheckmarkWithoutLeadingIconAndAllowsOverride() {
        composeRule.setContent {
            var defaultChipSelected by remember { mutableStateOf(false) }
            var overrideChipSelected by remember { mutableStateOf(true) }
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                Column {
                    PrivateSmsFilterChip(
                        selected = defaultChipSelected,
                        onClick = { defaultChipSelected = !defaultChipSelected },
                        label = { Text("Personal") },
                        modifier = Modifier.testTag("default_filter_chip"),
                    )
                    PrivateSmsFilterChip(
                        selected = overrideChipSelected,
                        onClick = { overrideChipSelected = !overrideChipSelected },
                        label = { Text("Pinned") },
                        selectedLeadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Star,
                                contentDescription = null,
                                modifier = Modifier.testTag("custom_selected_icon"),
                            )
                        },
                        modifier = Modifier.testTag("override_filter_chip"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Default chip starts unselected with no checkmark
        composeRule.onNodeWithTag("default_filter_chip").assertIsNotSelected()
        composeRule.onNodeWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true).assertDoesNotExist()

        // Selecting default chip renders the default checkmark leading icon
        composeRule.onNodeWithTag("default_filter_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("default_filter_chip").assertIsSelected()
        composeRule.onNodeWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true).assertIsDisplayed()

        // Override chip renders caller-supplied selectedLeadingIcon instead of default checkmark
        composeRule.onNodeWithTag("override_filter_chip").assertIsSelected()
        composeRule.onNodeWithTag("custom_selected_icon", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun privateSmsSingleSelectChipGroup_allLayouts_exposeSelectableGroupRadioRoleContentPaddingAndTouchTargets() {
        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        composeRule.setContent { SingleSelectChipGroupLayoutsHarness() }
        composeRule.waitForIdle()

        listOf("flow", "scroll", "lazy").forEach { mode ->
            composeRule.onNodeWithTag("chip_group_$mode").assert(groupMatcher)
            val first = composeRule.onNode(hasTestTag("chip_${mode}_0") and hasAnyAncestor(groupMatcher))
            val second = composeRule.onNode(hasTestTag("chip_${mode}_1") and hasAnyAncestor(groupMatcher))
            first.assert(radioMatcher).assertIsSelected().assertHeightIsAtLeast(48.dp)
            second.assert(radioMatcher).assertIsNotSelected().assertHeightIsAtLeast(48.dp)
            assertTrue(
                "Expected contentPadding start inset >= 16.dp for $mode",
                first.getUnclippedBoundsInRoot().left >= 16.dp,
            )
            assertNull(
                "Selected checkmark must remain decorative without polluting chip contentDescription",
                first.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.ContentDescription) { null },
            )
            second.performClick()
            composeRule.waitForIdle()
            second.assertIsSelected()
            first.assertIsNotSelected()
        }
        composeRule
            .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(3)
    }

    @androidx.compose.runtime.Composable
    private fun SingleSelectChipGroupLayoutsHarness() {
        val options = listOf("All", "Work")
        var flowSelected by remember { mutableStateOf(0) }
        var scrollSelected by remember { mutableStateOf(0) }
        var lazySelected by remember { mutableStateOf(0) }
        Column {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                PrivateSmsSingleSelectChipGroup(
                    layout = SingleSelectChipLayout.FlowWrap,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    groupModifier = Modifier.testTag("chip_group_flow"),
                ) {
                    options.forEachIndexed { idx, label ->
                        RadioChip(
                            selected = flowSelected == idx,
                            onClick = { flowSelected = idx },
                            label = { Text(label) },
                            modifier = Modifier.testTag("chip_flow_$idx"),
                        )
                    }
                }
            }
            MySmsTheme(themePreference = ThemePreference.DARK) {
                @Suppress("DEPRECATION")
                PrivateSmsSingleSelectChipGroup(
                    layout = SingleSelectChipLayout.HorizontalScroll,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    groupModifier = Modifier.testTag("chip_group_scroll"),
                ) {
                    options.forEachIndexed { idx, label ->
                        RadioChip(
                            selected = scrollSelected == idx,
                            onClick = { scrollSelected = idx },
                            label = { Text(label) },
                            modifier = Modifier.testTag("chip_scroll_$idx"),
                        )
                    }
                }
            }
            MySmsTheme(themePreference = ThemePreference.AMOLED) {
                PrivateSmsSingleSelectChipGroup(
                    items = options,
                    key = { it },
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier.testTag("chip_group_lazy"),
                ) { option ->
                    val idx = options.indexOf(option)
                    RadioChip(
                        selected = lazySelected == idx,
                        onClick = { lazySelected = idx },
                        label = { Text(option) },
                        modifier = Modifier.testTag("chip_lazy_$idx"),
                    )
                }
            }
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun privateSmsSingleSelectChipGroup_horizontalScroll_enforcesRadioRoleAndIsolatesAccessories() {
        assertSingleSelectChipGroupSemantics(
            layout = SingleSelectChipLayout.HorizontalScroll,
            prefix = "h",
            includeLeadingAccessory = true,
        )
    }

    @Test
    fun privateSmsSingleSelectChipGroup_flowWrap_enforcesRadioRoleAndIsolatesAccessories() {
        assertSingleSelectChipGroupSemantics(
            layout = SingleSelectChipLayout.FlowWrap,
            prefix = "f",
            includeLeadingAccessory = false,
        )
    }

    private fun assertSingleSelectChipGroupSemantics(
        layout: SingleSelectChipLayout,
        prefix: String,
        includeLeadingAccessory: Boolean,
    ) {
        var leadingClicked = false
        var trailingClicked = false
        setSingleSelectChipGroupContent(
            layout = layout,
            prefix = prefix,
            includeLeadingAccessory = includeLeadingAccessory,
            onLeadingClick = { leadingClicked = true },
            onTrailingClick = { trailingClicked = true },
        )

        val groupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        composeRule.onNodeWithTag("${prefix}_radio_group").assert(groupMatcher)
        composeRule
            .onNode(hasTestTag("${prefix}_chip_0") and hasAnyAncestor(groupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNode(hasTestTag("${prefix}_chip_1") and hasAnyAncestor(groupMatcher))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        composeRule.onNodeWithTag("${prefix}_chip_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("${prefix}_chip_1").assertIsSelected()
        composeRule.onNodeWithTag("${prefix}_chip_0").assertIsNotSelected()

        if (includeLeadingAccessory) {
            assertAccessoryOutsideGroup("${prefix}_leading_btn", groupMatcher)
            assertTrue(leadingClicked)
        }
        assertAccessoryOutsideGroup("${prefix}_trailing_btn", groupMatcher)
        assertTrue(trailingClicked)
    }

    private fun setSingleSelectChipGroupContent(
        layout: SingleSelectChipLayout,
        prefix: String,
        includeLeadingAccessory: Boolean,
        onLeadingClick: () -> Unit,
        onTrailingClick: () -> Unit,
    ) {
        composeRule.setContent {
            var selectedIndex by remember { mutableStateOf(0) }
            MySmsTheme {
                PrivateSmsSingleSelectChipGroup(
                    layout = layout,
                    groupModifier = Modifier.testTag("${prefix}_radio_group"),
                    leadingAccessory =
                        if (includeLeadingAccessory) {
                            {
                                PrivateSmsFilterChip(
                                    selected = false,
                                    onClick = onLeadingClick,
                                    label = { Text("Brand") },
                                    role = Role.Button,
                                    modifier = Modifier.testTag("${prefix}_leading_btn"),
                                )
                            }
                        } else {
                            null
                        },
                    trailingAccessory = {
                        PrivateSmsFilterChip(
                            selected = false,
                            onClick = onTrailingClick,
                            label = { Text("+ Custom") },
                            role = Role.Button,
                            modifier = Modifier.testTag("${prefix}_trailing_btn"),
                        )
                    },
                ) {
                    RadioChip(
                        selected = selectedIndex == 0,
                        onClick = { selectedIndex = 0 },
                        label = { Text("All") },
                        modifier = Modifier.testTag("${prefix}_chip_0"),
                    )
                    RadioChip(
                        selected = selectedIndex == 1,
                        onClick = { selectedIndex = 1 },
                        label = { Text("Bills") },
                        modifier = Modifier.testTag("${prefix}_chip_1"),
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertAccessoryOutsideGroup(
        tag: String,
        groupMatcher: SemanticsMatcher,
    ) {
        composeRule
            .onNodeWithTag(tag)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasTestTag(tag) and hasAnyAncestor(groupMatcher)).assertDoesNotExist()
    }

    @Test
    fun accessibleActionRowLayout_exposesLeadingPrimaryTrailingAndFooterAsNonNestedSiblings() {
        var leadingToggles = 0
        var primaryClicks = 0
        var trailingClicks = 0
        var footerClicks = 0

        setAccessibleActionRowContent(
            onLeadingToggle = { leadingToggles++ },
            onPrimaryClick = { primaryClicks++ },
            onTrailingClick = { trailingClicks++ },
            onFooterClick = { footerClicks++ },
        )

        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())

        composeRule.onNodeWithTag("action_row_leading").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, leadingToggles)
        assertEquals(0, primaryClicks)
        assertEquals(0, trailingClicks)
        assertEquals(0, footerClicks)

        composeRule.onNodeWithTag("action_row_primary").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, primaryClicks)
        assertEquals(1, leadingToggles)

        composeRule.onNodeWithTag("action_row_trailing").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, trailingClicks)
        assertEquals(1, primaryClicks)

        composeRule.onNodeWithTag("action_row_footer").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, footerClicks)
        assertEquals(1, primaryClicks)
    }

    private fun setAccessibleActionRowContent(
        onLeadingToggle: () -> Unit,
        onPrimaryClick: () -> Unit,
        onTrailingClick: () -> Unit,
        onFooterClick: () -> Unit,
    ) {
        composeRule.setContent {
            var checked by remember { mutableStateOf(false) }
            MySmsTheme {
                AccessibleActionRowLayout(
                    leading = {
                        Box(
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .toggleable(
                                        value = checked,
                                        role = Role.Checkbox,
                                        onValueChange = {
                                            checked = it
                                            onLeadingToggle()
                                        },
                                    ).testTag("action_row_leading"),
                        ) {
                            Text("Avatar")
                        }
                    },
                    trailing = {
                        IconButton(
                            onClick = onTrailingClick,
                            modifier = Modifier.testTag("action_row_trailing"),
                        ) {
                            Icon(imageVector = Icons.Filled.Star, contentDescription = "More actions")
                        }
                    },
                    footer = {
                        Box(
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .clickable(role = Role.Button, onClick = onFooterClick)
                                    .testTag("action_row_footer"),
                        ) {
                            Text("Retry")
                        }
                    },
                ) { primaryModifier ->
                    Column(
                        modifier =
                            primaryModifier
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.Button, onClick = onPrimaryClick)
                                .testTag("action_row_primary"),
                    ) {
                        Text("Thread title")
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertNoNestedInteractiveNodes(root: SemanticsNode) {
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PrivateSmsNavigationCardAndSectionHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun privateSmsNavigationCard_exposesButtonRoleOnClickLabelAndNoHeadingSemantics() {
        var iconCardClicks = 0
        var plainCardClicks = 0

        composeRule.setContent {
            MySmsTheme {
                Column {
                    PrivateSmsNavigationCard(
                        title = "Appearance & inbox",
                        summary = "System · Compact",
                        onClickLabel = "Open Appearance & inbox",
                        onClick = { iconCardClicks++ },
                        leadingIcon = Icons.Filled.Star,
                        titleModifier = Modifier.testTag("nav_card_icon_title"),
                        modifier = Modifier.testTag("nav_card_icon"),
                    )
                    PrivateSmsNavigationCard(
                        title = "Quick replies",
                        summary = "3 saved templates",
                        onClickLabel = "Open Quick replies",
                        onClick = { plainCardClicks++ },
                        contentDescription = "Quick replies, 3 saved templates",
                        modifier = Modifier.testTag("nav_card_plain"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertNavigationCardSemantics("nav_card_icon", "Open Appearance & inbox")
        composeRule
            .onNodeWithTag("nav_card_icon_title", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))

        assertNavigationCardSemantics("nav_card_plain", "Open Quick replies")
        composeRule
            .onNodeWithTag("nav_card_plain")
            .assertContentDescriptionEquals("Quick replies, 3 saved templates")

        composeRule.onNodeWithTag("nav_card_icon").performClick()
        composeRule.onNodeWithTag("nav_card_plain").performClick()
        composeRule.waitForIdle()
        assertEquals(1, iconCardClicks)
        assertEquals(1, plainCardClicks)
    }

    @Test
    fun sectionHeader_exposesHeadingSemanticsWithOptionalMaskedContentDescription() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    SectionHeader(
                        title = "Subscriptions · 2 · ₹649/mo",
                        modifier = Modifier.testTag("header_unmasked"),
                    )
                    SectionHeader(
                        title = "Subscriptions · 2 · ••••",
                        contentDescription = "Subscriptions · 2 · Amount hidden",
                        modifier = Modifier.testTag("header_masked"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val unmasked = composeRule.onNodeWithTag("header_unmasked")
        unmasked.assertIsDisplayed().assert(isHeading)
        assertNull(
            unmasked.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.ContentDescription) { null },
        )

        composeRule
            .onNodeWithTag("header_masked")
            .assertIsDisplayed()
            .assert(isHeading)
            .assertContentDescriptionEquals("Subscriptions · 2 · Amount hidden")
    }

    private fun assertNavigationCardSemantics(
        tag: String,
        expectedClickLabel: String,
    ) {
        val noHeading = SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading)
        val card = composeRule.onNodeWithTag(tag)
        card
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(noHeading)
        assertEquals(expectedClickLabel, card.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        assertNoHeadingInSubtree(composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode())
    }

    private fun assertNoHeadingInSubtree(node: SemanticsNode) {
        if (SemanticsProperties.Heading in node.config) {
            fail("Unexpected Heading semantics on clickable navigation card node: ${node.config}")
        }
        node.children.forEach { child -> assertNoHeadingInSubtree(child) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SemanticModifierHelpersTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun decorativeSemantics_clearsDescendantTextAndDescriptionsAndHidesFromAccessibility() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    Box(
                        modifier =
                            Modifier
                                .testTag("decorative_initials")
                                .decorativeSemantics(),
                    ) {
                        Text("AS")
                    }
                    Box(
                        modifier =
                            Modifier
                                .testTag("decorative_icon")
                                .decorativeSemantics(),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = "Decorative star",
                        )
                    }
                    Text("Aarav Sharma")
                }
            }
        }
        composeRule.waitForIdle()

        val hiddenMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility)
        listOf("decorative_initials", "decorative_icon").forEach { tag ->
            val node = composeRule.onNodeWithTag(tag, useUnmergedTree = false)
            node.assert(hiddenMatcher)
            val config = node.fetchSemanticsNode().config
            assertNull(config.getOrNull(SemanticsProperties.Text))
            assertNull(config.getOrNull(SemanticsProperties.ContentDescription))
        }

        composeRule.onAllNodesWithText("AS").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Decorative star").assertCountEquals(0)
        composeRule.onAllNodesWithText("Aarav Sharma").assertCountEquals(1)
    }

    @Test
    fun decorativeInitialsCircle_setsHideFromAccessibilityWithEmptyTextAndDoesNotLeakIntoInteractiveParent() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    DecorativeInitialsCircle(
                        initials = "JD",
                        modifier = Modifier.testTag("standalone_initials_circle"),
                    )
                    Box(
                        modifier =
                            Modifier
                                .size(48.dp)
                                .clickable(role = Role.Button, onClick = {})
                                .semantics { contentDescription = "View group participants" }
                                .testTag("interactive_initials_wrapper"),
                    ) {
                        DecorativeInitialsCircle(initials = "AK")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val standalone = composeRule.onNodeWithTag("standalone_initials_circle", useUnmergedTree = false)
        standalone.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
        assertNull(standalone.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text))
        assertNull(standalone.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))

        val wrapper = composeRule.onNodeWithTag("interactive_initials_wrapper", useUnmergedTree = false)
        wrapper
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("View group participants")
        assertNull(wrapper.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text))

        composeRule.onAllNodesWithText("JD").assertCountEquals(0)
        composeRule.onAllNodesWithText("AK").assertCountEquals(0)
        composeRule.onAllNodesWithText("JD", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("AK", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun mergedSemanticGroup_mergesDescendantTextIntoSingleSemanticsNode() {
        composeRule.setContent {
            MySmsTheme {
                Column(
                    modifier =
                        Modifier
                            .mergedSemanticGroup()
                            .testTag("merged_metric_group"),
                ) {
                    Text(
                        text = "Net Liquid Position",
                        modifier = Modifier.testTag("metric_label"),
                    )
                    Text(
                        text = "₹33,000",
                        modifier = Modifier.testTag("metric_value"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val mergedNode = composeRule.onNodeWithTag("merged_metric_group", useUnmergedTree = false).fetchSemanticsNode()
        val mergedTexts =
            mergedNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertEquals(listOf("Net Liquid Position", "₹33,000"), mergedTexts)

        // Child tags remain queryable in the unmerged tree
        composeRule.onNodeWithTag("metric_label", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("metric_value", useUnmergedTree = true).assertIsDisplayed()
    }
}
