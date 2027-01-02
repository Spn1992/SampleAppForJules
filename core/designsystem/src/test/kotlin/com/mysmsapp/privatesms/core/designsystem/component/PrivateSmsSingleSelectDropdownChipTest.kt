package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
class PrivateSmsSingleSelectDropdownChipTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun singleSelectDropdownChip_exposesButtonDisclosureSelectableGroupAndTrailingActionOutsideGroup() {
        var trailingClicked = false
        setDropdownChipContent(onTrailingClick = { trailingClicked = true })

        val trigger = composeRule.onNodeWithTag("dropdown_trigger")
        trigger
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assertContentDescriptionEquals("Month, period scope")

        trigger.performClick()
        composeRule.waitForIdle()
        trigger.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag("dropdown_menu").assertIsDisplayed()

        assertMenuSemantics()

        composeRule.onNodeWithTag("dropdown_option_Year").performClick()
        composeRule.waitForIdle()
        trigger
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assertContentDescriptionEquals("Year, period scope")

        trigger.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dropdown_trailing_action").performClick()
        composeRule.waitForIdle()

        assertTrue("Expected trailing menu action callback to run", trailingClicked)
        trigger.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
    }

    private fun setDropdownChipContent(onTrailingClick: () -> Unit) {
        composeRule.setContent {
            var selectedOption by remember { mutableStateOf("Month") }
            MySmsTheme {
                PrivateSmsSingleSelectDropdownChip(
                    selected = selectedOption != "Month",
                    label = selectedOption,
                    options = listOf("Month", "Year", "All"),
                    selectedOption = selectedOption,
                    optionLabel = { it },
                    onSelectOption = { selectedOption = it },
                    chipModifier = Modifier.testTag("dropdown_trigger"),
                    menuModifier = Modifier.testTag("dropdown_menu"),
                    supplementalContext = "period scope",
                    optionModifier = { option -> Modifier.testTag("dropdown_option_$option") },
                    trailingMenuContent = { dismissMenu ->
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Cycle start day") },
                            onClick = {
                                dismissMenu()
                                onTrailingClick()
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { role = Role.Button }
                                    .testTag("dropdown_trailing_action"),
                        )
                    },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertMenuSemantics() {
        val hasSelectableGroupAncestor =
            hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))

        composeRule
            .onNodeWithTag("dropdown_option_Month")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
            .assert(hasSelectableGroupAncestor)

        composeRule
            .onNodeWithTag("dropdown_option_Year")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .assert(hasSelectableGroupAncestor)

        composeRule
            .onNodeWithTag("dropdown_trailing_action")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(!hasSelectableGroupAncestor)
    }
}
