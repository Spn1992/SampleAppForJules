package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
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
class WaveN795InboxComposerStripsReflowTest {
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
    fun stickyComposerBar_wrapsQuickRepliesAndAttachmentsWithoutClippingOrOverlappingInput() {
        val templates = (1..QuickReplyDefaults.MAX_TEMPLATES_COUNT).map { "Reply option #$it" }
        val attachments =
            listOf(
                DraftMmsAttachment("content://test/clip.mp4", "video/mp4", "clip.mp4", 4096L),
                DraftMmsAttachment("content://test/doc.pdf", "application/pdf", "doc.pdf", 8192L),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+15551234567"),
                            messages = emptyList(),
                            selectedMessageId = null,
                            quickReplyTemplates = templates,
                            pendingAttachments = attachments,
                            isSmsRoleHeld = true,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertStripsAndInputLayout()
    }

    private fun assertStripsAndInputLayout() {
        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val quickReplyBounds =
            composeRule
                .onNodeWithTag("conversation_quick_reply_strip")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val attachmentBounds =
            composeRule
                .onNodeWithTag("conversation_attachment_strip")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val inputBounds =
            composeRule
                .onNodeWithTag("conversation_reply_input")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue(
            "Quick reply strip should stay within 320dp width ($quickReplyBounds vs $rootBounds)",
            quickReplyBounds.right <= rootBounds.right + 1f,
        )
        assertTrue(
            "Attachment strip should stay within 320dp width ($attachmentBounds vs $rootBounds)",
            attachmentBounds.right <= rootBounds.right + 1f,
        )
        assertTrue(
            "Attachment strip should stay below quick reply strip without overlap ($attachmentBounds vs $quickReplyBounds)",
            attachmentBounds.top >= quickReplyBounds.bottom - 1f,
        )
        assertTrue(
            "Composer input should stay below attachment strip and inside viewport ($inputBounds vs $attachmentBounds vs $rootBounds)",
            inputBounds.top >= attachmentBounds.bottom - 1f && inputBounds.bottom <= rootBounds.bottom + 1f,
        )
    }
}
