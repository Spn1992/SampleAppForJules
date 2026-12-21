package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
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
class InboxUnreadFilterChipSemanticsTest {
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
    fun unreadFilterChip_withUnreadCount_exposesVisibleLabelCheckboxToggleStateAndActionHint() {
        composeRule.setContent {
            var active by remember { mutableStateOf(false) }
            MySmsTheme {
                InboxUnreadFilterChip(
                    unreadCount = 4,
                    isActive = active,
                    onClick = { active = !active },
                    modifier = Modifier.testTag("unread_filter_chip"),
                )
            }
        }
        composeRule.waitForIdle()

        val chip = composeRule.onNodeWithTag("unread_filter_chip")
        val bounds = chip.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected unread filter chip height >= 48dp, got ${bounds.bottom - bounds.top}",
            (bounds.bottom - bounds.top) >= 48.dp,
        )

        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        val inactiveNode = chip.fetchSemanticsNode()
        inactiveNode.assertVoiceLabelAndToggleSemantics()
        assertNull(inactiveNode.config.getOrNull(SemanticsProperties.Selected))
        assertNull(inactiveNode.config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(listOf("Unread (4)"), inactiveNode.config[SemanticsProperties.Text].map { it.text })
        assertEquals(
            "Filter to unread conversations",
            inactiveNode.config.getOrNull(SemanticsActions.OnClick)?.label,
        )

        chip.performClick()
        composeRule.waitForIdle()

        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        val activeNode = chip.fetchSemanticsNode()
        activeNode.assertVoiceLabelAndToggleSemantics()
        assertNull(activeNode.config.getOrNull(SemanticsProperties.Selected))
        assertNull(activeNode.config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(listOf("Unread (4)"), activeNode.config[SemanticsProperties.Text].map { it.text })
        assertEquals(
            "Show all conversations",
            activeNode.config.getOrNull(SemanticsActions.OnClick)?.label,
        )
    }

    @Test
    fun unreadFilterChip_withZeroUnread_exposesPlainUnreadAccessibleName() {
        composeRule.setContent {
            MySmsTheme {
                InboxUnreadFilterChip(
                    unreadCount = 0,
                    isActive = false,
                    onClick = {},
                    modifier = Modifier.testTag("unread_filter_chip_zero"),
                )
            }
        }
        composeRule.waitForIdle()

        val chip = composeRule.onNodeWithTag("unread_filter_chip_zero")
        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        val node = chip.fetchSemanticsNode()
        node.assertVoiceLabelAndToggleSemantics()
        assertNull(node.config.getOrNull(SemanticsProperties.Selected))
        assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(listOf("Unread"), node.config[SemanticsProperties.Text].map { it.text })
    }
}
