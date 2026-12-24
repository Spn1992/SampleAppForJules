package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertNull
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
