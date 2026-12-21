package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN76ComposeIconSemanticsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun composeAttachControlButton_marksAttachIconDecorativeBesideVisibleLabel() {
        composeRule.setContent {
            MySmsTheme {
                ComposeAttachControlButton(
                    enabled = true,
                    attachMenuExpanded = false,
                    onExpandChange = {},
                    onAttachClick = {},
                    onAttachVisualMediaClick = null,
                    onAttachContactClick = null,
                    onAttachDocumentClick = null,
                )
            }
        }
        composeRule.waitForIdle()

        val buttonNode =
            composeRule
                .onNodeWithTag(ComposeTestTags.ATTACH_BUTTON, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()

        val childDescriptions =
            buttonNode
                .collectDescendants()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                .flatten()
        assertTrue(
            "Attach button icon must be decorative beside visible text, got: $childDescriptions",
            childDescriptions.isEmpty(),
        )
    }

    private fun SemanticsNode.collectDescendants(): List<SemanticsNode> =
        children.flatMap { child -> listOf(child) + child.collectDescendants() }
}
