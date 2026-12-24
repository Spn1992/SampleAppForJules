package com.mysmsapp.privatesms

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertNull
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
class InboxStarredMessageAvatarSemanticsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun starredMessageAvatar_fallbackInitialsAreHiddenFromAccessibility() {
        val item =
            InboxStarredMessageItem(
                messageId = "sms:901",
                threadId = 21L,
                senderAddress = "+919876543210",
                senderDisplayName = "Aarav Sharma",
                bodySnippet = "Gate code is 4829",
                timestampEpochMs = 1_796_425_000_000L,
                formattedTimestamp = "10:15 AM",
            )

        composeRule.setContent {
            MySmsTheme {
                InboxStarredMessageRow(
                    item = item,
                    parentThread = null,
                    paletteIndex = 0,
                    onClick = {},
                    onUnstarClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Fallback initials "AS" must not be exposed as a TalkBack stop
        composeRule.onAllNodesWithText("AS", useUnmergedTree = false).assertCountEquals(0)
        // Meaningful sender name and snippet remain exposed
        composeRule.onNodeWithText("Aarav Sharma").assertIsDisplayed()
        composeRule.onNodeWithText("Gate code is 4829").assertIsDisplayed()

        val hiddenNodes = collectHiddenNodes(composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes())
        assertTrue("Expected StarredMessageAvatar to expose HideFromAccessibility", hiddenNodes.isNotEmpty())
        hiddenNodes.forEach { node ->
            assertNull(node.config.getOrNull(SemanticsProperties.Text))
            assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription))
        }
    }

    @Test
    fun starredMessageAvatar_contactPhotoIsHiddenFromAccessibilityWithoutDescription() {
        val photoUri = "content://contacts/photo/starred_902"
        InboxAvatarBitmapCache.put(photoUri, ImageBitmap(16, 16), DEFAULT_AVATAR_TARGET_PX)
        try {
            val item =
                InboxStarredMessageItem(
                    messageId = "sms:902",
                    threadId = 22L,
                    senderAddress = "+919811122233",
                    senderDisplayName = "Meera Nair",
                    bodySnippet = "See you at 6 PM",
                    timestampEpochMs = 1_796_425_000_000L,
                    formattedTimestamp = "10:20 AM",
                )
            val parentThread =
                InboxThreadSummary(
                    threadKey = "thread_22",
                    threadId = 22L,
                    senderAddress = "+919811122233",
                    displayTitle = "Meera Nair",
                    avatarInitials = "MN",
                    contactPhotoUri = photoUri,
                    snippet = "See you at 6 PM",
                    isMms = false,
                    timestampEpochMs = 1_796_425_000_000L,
                    formattedTimestamp = "10:20 AM",
                    unreadCount = 0,
                    simBadgeLabel = null,
                    isOtp = false,
                    category = SmsCategory.PERSONAL,
                )

            composeRule.setContent {
                MySmsTheme {
                    InboxStarredMessageRow(
                        item = item,
                        parentThread = parentThread,
                        paletteIndex = 1,
                        onClick = {},
                        onUnstarClick = {},
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onAllNodesWithText("MN", useUnmergedTree = false).assertCountEquals(0)
            composeRule.onNodeWithText("Meera Nair").assertIsDisplayed()

            val hiddenNodes = collectHiddenNodes(composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes())
            assertTrue("Expected StarredMessageAvatar photo Box to expose HideFromAccessibility", hiddenNodes.isNotEmpty())
            hiddenNodes.forEach { node ->
                assertNull(node.config.getOrNull(SemanticsProperties.Text))
                assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription))
            }
        } finally {
            InboxAvatarBitmapCache.clear()
        }
    }

    private fun collectHiddenNodes(roots: List<SemanticsNode>): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()

        fun walk(node: SemanticsNode) {
            if (SemanticsProperties.HideFromAccessibility in node.config) {
                result += node
            }
            node.children.forEach { walk(it) }
        }

        roots.forEach { walk(it) }
        return result
    }
}
