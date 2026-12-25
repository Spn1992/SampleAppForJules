package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxThreadRowA11yTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun inboxThreadRow_withOverflowMenuAndRetryMmsBadge_hasNoNestedInteractiveNodesAndInvokesIndependentCallbacks() {
        val thread = sampleRetryableThread()
        var openClicks = 0
        var selectionToggles = 0
        var retryClicks = 0
        var pinMenuClicks = 0

        renderInboxThreadRow(
            thread = thread,
            onClick = { openClicks++ },
            onLongClick = { selectionToggles++ },
            onRetryMmsClick = { retryClicks++ },
            onTogglePin = { pinMenuClicks++ },
        )

        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode())
        assertNoNestedInteractiveNodes(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        assertSiblingRolesAndTouchTargets(thread)

        composeRule.onNodeWithTag(InboxTestTags.threadSelectAvatar(thread.threadKey)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, selectionToggles)
        assertEquals(0, openClicks)
        assertEquals(0, retryClicks)
        assertEquals(0, pinMenuClicks)

        composeRule.onNodeWithTag(InboxTestTags.threadRow(thread.threadKey)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, openClicks)
        assertEquals(1, selectionToggles)
        assertEquals(0, retryClicks)
        assertEquals(0, pinMenuClicks)

        composeRule.onNodeWithTag(InboxTestTags.retryMmsBadge(thread.threadKey)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, retryClicks)
        assertEquals(1, openClicks)
        assertEquals(1, selectionToggles)
        assertEquals(0, pinMenuClicks)

        composeRule.onNodeWithTag(InboxTestTags.threadOverflowMenu(thread.threadKey)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowAction(thread.threadKey, "pin")).performClick()
        composeRule.waitForIdle()
        assertEquals(1, pinMenuClicks)
        assertEquals(1, openClicks)
        assertEquals(1, selectionToggles)
        assertEquals(1, retryClicks)
    }

    private fun sampleRetryableThread(): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread:a11y-1",
            threadId = 701L,
            senderAddress = "+919820144120",
            displayTitle = "Priya Sharma",
            avatarInitials = "PS",
            snippet = "MMS download failed · Tap Retry MMS",
            timestampEpochMs = 1_765_500_000_000L,
            formattedTimestamp = "2:15 PM",
            unreadCount = 2,
            isMms = true,
            mmsDownloadState = MmsDownloadState.RETRYABLE_FAILURE,
            category = SmsCategory.PERSONAL,
        )

    private fun renderInboxThreadRow(
        thread: InboxThreadSummary,
        onClick: () -> Unit,
        onLongClick: () -> Unit,
        onRetryMmsClick: () -> Unit,
        onTogglePin: () -> Unit,
    ) {
        composeRule.setContent {
            MySmsTheme {
                InboxThreadRow(
                    thread = thread,
                    paletteIndex = 0,
                    isSelected = false,
                    leftSwipeAction = InboxSwipeAction.ARCHIVE,
                    rightSwipeAction = InboxSwipeAction.PIN,
                    isSmsRoleHeld = true,
                    showOverflowMenu = true,
                    menuActions = InboxThreadMenuActions(onTogglePin = onTogglePin),
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onRetryMmsClick = onRetryMmsClick,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertSiblingRolesAndTouchTargets(thread: InboxThreadSummary) {
        val threadKey = thread.threadKey
        val avatarCheckbox = composeRule.onNodeWithTag(InboxTestTags.threadSelectAvatar(threadKey))
        avatarCheckbox
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assertContentDescriptionEquals("Select ${thread.displayTitle} for more actions")
        assertNull(
            "Unselected photo-less avatar checkbox must not expose raw initials in SemanticsProperties.Text",
            avatarCheckbox.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text),
        )
        composeRule.onAllNodesWithText(thread.avatarInitials).assertCountEquals(0)

        val bodyNode = composeRule.onNodeWithTag(InboxTestTags.threadRow(threadKey))
        bodyNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val customActionLabels =
            bodyNode.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertTrue(
            "Expected custom accessibility actions on primary thread body, got $customActionLabels",
            customActionLabels.isNotEmpty(),
        )

        composeRule
            .onNodeWithTag(InboxTestTags.threadOverflowMenu(threadKey))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        composeRule
            .onNodeWithTag(InboxTestTags.retryMmsBadge(threadKey))
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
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
