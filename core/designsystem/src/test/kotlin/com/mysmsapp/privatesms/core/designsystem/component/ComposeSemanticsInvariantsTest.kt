package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeSemanticsInvariantsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun compliantControls_passVoiceLabelAndToggleSemantics() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    Button(
                        onClick = {},
                        modifier = Modifier.testTag("visible_text_only"),
                    ) {
                        Text("Show")
                    }
                    Button(
                        onClick = {},
                        modifier =
                            Modifier
                                .testTag("matching_cd")
                                .semantics { contentDescription = "show transaction details" },
                    ) {
                        Text("Show")
                    }
                    Box(
                        modifier =
                            Modifier
                                .testTag("toggleable_only")
                                .toggleable(value = false, role = Role.Checkbox, onValueChange = {}),
                    ) {
                        Text("Unread (4)")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertVoiceLabelAndToggleSemantics(
            listOf(
                composeRule.onNodeWithTag("visible_text_only").fetchSemanticsNode(),
                composeRule.onNodeWithTag("matching_cd").fetchSemanticsNode(),
                composeRule.onNodeWithTag("toggleable_only").fetchSemanticsNode(),
            ),
        )
    }

    @Test
    fun divergentContentDescription_failsLabelInNameInvariant() {
        composeRule.setContent {
            MySmsTheme {
                Button(
                    onClick = {},
                    modifier =
                        Modifier
                            .testTag("divergent_cd")
                            .semantics {
                                contentDescription = "Reveal transaction amount and source SMS"
                            },
                ) {
                    Text("Show")
                }
            }
        }
        composeRule.waitForIdle()

        val node = composeRule.onNodeWithTag("divergent_cd").fetchSemanticsNode()
        val failure = runCatching { node.assertVoiceLabelAndToggleSemantics() }.exceptionOrNull()
        assertTrue("Expected AssertionError for F96 violation, got $failure", failure is AssertionError)
        assertTrue(failure?.message.orEmpty().contains("2.5.3"))
    }

    @Test
    fun dualToggleableStateAndSelected_failsNameRoleValueInvariant() {
        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .testTag("dual_toggle_selected")
                            .toggleable(value = true, role = Role.Checkbox, onValueChange = {})
                            .semantics { selected = true },
                ) {
                    Text("Unread")
                }
            }
        }
        composeRule.waitForIdle()

        val node = composeRule.onNodeWithTag("dual_toggle_selected").fetchSemanticsNode()
        val failure = runCatching { node.assertVoiceLabelAndToggleSemantics() }.exceptionOrNull()
        assertTrue("Expected AssertionError for F15 violation, got $failure", failure is AssertionError)
        assertTrue(failure?.message.orEmpty().contains("4.1.2"))
    }

    @Test
    fun siblingInteractiveControlsAndExplicitRoles_passInvariants() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    Button(
                        onClick = {},
                        modifier = Modifier.testTag("sibling_button"),
                    ) {
                        Text("Open")
                    }
                    OutlinedTextField(
                        value = "",
                        onValueChange = {},
                        label = { Text("Folder name") },
                        modifier = Modifier.testTag("editable_field"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val mergedRoot = composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode()
        val unmergedRoot = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        mergedRoot.assertNoNestedInteractiveNodes()
        unmergedRoot.assertNoNestedInteractiveNodes()
        mergedRoot.assertClickableNodesHaveRole()
        unmergedRoot.assertClickableNodesHaveRole()
    }

    @Test
    fun nestedInteractiveControls_failNoNestedInteractiveInvariant() {
        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .testTag("outer_clickable")
                            .clickable(role = Role.Button, onClick = {}),
                ) {
                    Button(
                        onClick = {},
                        modifier = Modifier.testTag("inner_button"),
                    ) {
                        Text("Save")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val unmergedRoot = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val failure = runCatching { unmergedRoot.assertNoNestedInteractiveNodes() }.exceptionOrNull()
        assertTrue("Expected AssertionError for nested interactive node, got $failure", failure is AssertionError)
        assertTrue(failure?.message.orEmpty().contains("4.1.2"))
    }

    @Test
    fun clickableNodeWithoutRole_failsClickableRoleInvariant() {
        composeRule.setContent {
            MySmsTheme {
                Box(
                    modifier =
                        Modifier
                            .testTag("missing_role_clickable")
                            .clickable(onClick = {}),
                ) {
                    Text("SIM 1")
                }
            }
        }
        composeRule.waitForIdle()

        val mergedRoot = composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode()
        val failure = runCatching { mergedRoot.assertClickableNodesHaveRole() }.exceptionOrNull()
        assertTrue("Expected AssertionError for missing Role violation, got $failure", failure is AssertionError)
        assertTrue(failure?.message.orEmpty().contains("4.1.2"))
    }

    @Test
    fun privateSmsToggleRow_exposesSingleSwitchNodeWithTitleSubtitleAndDisabledState() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    PrivateSmsToggleRow(
                        title = "Discreet vault alerts",
                        subtitle = "Hide sender and preview text",
                        checked = true,
                        onCheckedChange = {},
                        modifier = Modifier.testTag("toggle_row_enabled"),
                    )
                    PrivateSmsToggleRow(
                        title = "Disabled toggle",
                        checked = false,
                        onCheckedChange = {},
                        enabled = false,
                        modifier = Modifier.testTag("toggle_row_disabled"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("toggle_row_enabled")
            .assertHeightIsAtLeast(48.dp)
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        val enabledNode = composeRule.onNodeWithTag("toggle_row_enabled").fetchSemanticsNode()
        val mergedText = enabledNode.config[SemanticsProperties.Text].joinToString(" ") { it.text }
        assertTrue(mergedText.contains("Discreet vault alerts"))
        assertTrue(mergedText.contains("Hide sender and preview text"))
        enabledNode.assertVoiceLabelAndToggleSemantics()

        composeRule
            .onNodeWithTag("toggle_row_disabled")
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode().assertNoNestedInteractiveNodes()
    }
}
