package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertNull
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
class AccessibleLabelWithContextTest {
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
    fun modifierAccessibleLabelWithContext_setsLabelFirstContentDescriptionAndOmitsWhenBlank() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    AccessibleLabelTestButton(
                        tag = "with_context",
                        visibleLabel = "Clear expired",
                        supplementalContext = "2 offers",
                    )
                    AccessibleLabelTestButton(
                        tag = "trimmed_context",
                        visibleLabel = "  Open in Maps ",
                        supplementalContext = " 42 MG Road, Bengaluru 560001  ",
                        buttonText = "Open in Maps",
                    )
                    AccessibleLabelTestButton(
                        tag = "blank_context",
                        visibleLabel = "Save list",
                        supplementalContext = "   ",
                    )
                    AccessibleLabelTestButton(
                        tag = "null_context",
                        visibleLabel = "Cycle: Day 1",
                        supplementalContext = null,
                    )
                    AccessibleLabelTestButton(
                        tag = "blank_label",
                        visibleLabel = "   ",
                        supplementalContext = "extra context",
                        buttonText = "Fallback label",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("with_context")
            .assertContentDescriptionEquals("Clear expired, 2 offers")
        composeRule
            .onNodeWithTag("trimmed_context")
            .assertContentDescriptionEquals("Open in Maps, 42 MG Road, Bengaluru 560001")

        val blankContextNode = composeRule.onNodeWithTag("blank_context").fetchSemanticsNode()
        assertNull(
            "Blank supplementalContext must omit contentDescription override (WCAG G211)",
            blankContextNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val nullContextNode = composeRule.onNodeWithTag("null_context").fetchSemanticsNode()
        assertNull(
            "Null supplementalContext must omit contentDescription override (WCAG G211)",
            nullContextNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val blankLabelNode = composeRule.onNodeWithTag("blank_label").fetchSemanticsNode()
        assertNull(
            "Blank visibleLabel must omit contentDescription override (WCAG G211)",
            blankLabelNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun modifierContextualActionSemantics_enforcesTouchTargetAndLabelFirstContext() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    TextButton(
                        onClick = {},
                        modifier =
                            Modifier
                                .contextualActionSemantics(
                                    visibleLabel = "Archive",
                                    context = "Emergency Fund",
                                ).testTag("ctx_with_name"),
                    ) {
                        Text("Archive")
                    }
                    TextButton(
                        onClick = {},
                        modifier =
                            Modifier
                                .contextualActionSemantics(
                                    visibleLabel = "Restore",
                                    context = "   ",
                                ).testTag("ctx_blank_name"),
                    ) {
                        Text("Restore")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("ctx_with_name")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Archive, Emergency Fund")

        val blankNode =
            composeRule
                .onNodeWithTag("ctx_blank_name")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertNull(
            "Blank context must omit contentDescription override (WCAG G211)",
            blankNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun accessibleInlineEmptyState_exposesPoliteLiveRegionAndKeepsActionOutsideMergedStatus() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    AccessibleInlineEmptyState(
                        title = "No savings goals yet",
                        message = "Create a target to track savings.",
                        modifier = Modifier.testTag("empty_with_action"),
                        actionContent = {
                            PrivateSmsOutlinedButton(
                                onClick = {},
                                modifier = Modifier.testTag("empty_action_btn"),
                            ) {
                                Text("Add Savings Goal")
                            }
                        },
                    )
                    AccessibleInlineEmptyState(
                        title = "No active savings goals",
                        message = "All goals are archived.",
                        modifier = Modifier.testTag("empty_without_action"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("empty_with_action")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val politeStatusNode =
            composeRule
                .onNode(
                    hasAnyAncestor(hasTestTag("empty_with_action")) and
                        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
                ).assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(politeStatusNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag("empty_action_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule
            .onNodeWithTag("empty_without_action")
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun SemanticsNode.hasNoClickableDescendants(): Boolean =
        children.all { child ->
            SemanticsActions.OnClick !in child.config && child.hasNoClickableDescendants()
        }

    @Composable
    private fun AccessibleLabelTestButton(
        tag: String,
        visibleLabel: String,
        supplementalContext: String?,
        buttonText: String = visibleLabel,
    ) {
        Button(
            onClick = {},
            modifier =
                Modifier
                    .testTag(tag)
                    .accessibleLabelWithContext(
                        visibleLabel = visibleLabel,
                        supplementalContext = supplementalContext,
                    ),
        ) {
            Text(buttonText)
        }
    }
}
