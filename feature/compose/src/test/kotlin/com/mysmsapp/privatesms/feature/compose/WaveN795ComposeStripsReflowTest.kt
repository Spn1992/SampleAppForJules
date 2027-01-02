package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN795ComposeStripsReflowTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun composeScreen_wrapsQuickReplyAndAttachmentStripsAt320dpAnd200PercentScale() {
        val templates = listOf("On my way", "Call you back", "Running 10 mins late", "See you soon")
        val attachments =
            listOf(
                DraftMmsAttachment("content://test/clip.mp4", "video/mp4", "birthday_clip.mp4", 4096L),
                DraftMmsAttachment("content://test/note.m4a", "audio/mp4", "voice_note.m4a", 2048L),
                DraftMmsAttachment("content://test/doc.pdf", "application/pdf", "statement.pdf", 8192L),
            )
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            quickReplyTemplates = templates,
                            pendingAttachments = attachments,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("compose_quick_reply_toggle_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val quickReplyTags = templates.indices.map(ComposeTestTags::quickReplyChip)
        val attachmentRemoveTags = attachments.indices.map { index -> "compose_remove_attachment_$index" }
        assertAllWithinRoot(quickReplyTags, expectMultiRow = true)
        assertAllWithinRoot(attachmentRemoveTags, expectMultiRow = true)
    }

    private fun assertAllWithinRoot(
        tags: List<String>,
        expectMultiRow: Boolean,
    ) {
        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        tags.forEach { tag ->
            val bounds =
                composeRule
                    .onNodeWithTag(tag)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .fetchSemanticsNode()
                    .boundsInRoot
            assertTrue(
                "Node $tag exceeded horizontal bounds ($bounds vs $rootBounds)",
                bounds.left >= rootBounds.left - 1f && bounds.right <= rootBounds.right + 1f,
            )
        }
        if (expectMultiRow) {
            composeRule.onNodeWithTag(tags.first()).performScrollTo()
            composeRule.waitForIdle()
            val firstBounds = composeRule.onNodeWithTag(tags.first()).getUnclippedBoundsInRoot()
            val lastBounds = composeRule.onNodeWithTag(tags.last()).getUnclippedBoundsInRoot()
            assertTrue(
                "Expected multi-row wrapping at 320dp / 2.0f fontScale ($firstBounds vs $lastBounds)",
                lastBounds.top >= firstBounds.bottom - 1.dp,
            )
        }
    }
}
