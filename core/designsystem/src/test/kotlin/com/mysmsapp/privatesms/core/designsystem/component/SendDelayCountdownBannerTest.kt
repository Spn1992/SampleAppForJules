package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.SEND_DELAY_EXTEND_SECONDS
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
class SendDelayCountdownBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun contentDescriptionOfTag(tag: String): String =
        composeRule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()
            .orEmpty()

    @Test
    fun throttlesLiveRegionAnnouncementsAcrossTicksMilestonePauseResumeAndExtend() {
        var remaining by mutableIntStateOf(8)
        var paused by mutableStateOf(false)
        var cancelClicks = 0
        var extendClicks = 0
        var sendNowClicks = 0
        val tags = SendDelayCountdownBannerTestTags.Default

        composeRule.setContent {
            MySmsTheme {
                SendDelayCountdownBanner(
                    remainingSeconds = remaining,
                    isPaused = paused,
                    onCancelClick = { cancelClicks += 1 },
                    onTogglePauseClick = { paused = !paused },
                    onExtendClick = {
                        extendClicks += 1
                        remaining += SEND_DELAY_EXTEND_SECONDS
                    },
                    onSendNowClick = { sendNowClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        // Initial announcement & polite live region isolated to status text node (not outer banner or buttons)
        assertIsolatedPoliteStatusNode(tags)
        val initialAnnouncement = contentDescriptionOfTag(tags.statusText)
        assertEquals("Sending SMS in 8 seconds…", initialAnnouncement)

        // All four buttons meet 48.dp minimum height and stay outside the live region
        assertInteractiveButtonsOutsideLiveRegion(tags)

        // Per-second ticks 8 -> 7 -> 6 must NOT churn the polite live-region announcement
        remaining = 7
        composeRule.waitForIdle()
        remaining = 6
        composeRule.waitForIdle()
        assertEquals(initialAnnouncement, contentDescriptionOfTag(tags.statusText))

        // Reaching the 5-second warning milestone announces the milestone
        remaining = 5
        composeRule.waitForIdle()
        assertEquals("Sending SMS in 5 seconds…", contentDescriptionOfTag(tags.statusText))

        // Pausing toggles label to Resume and updates live-region announcement
        composeRule.onNodeWithTag(tags.pauseResumeButton).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Resume").assertIsDisplayed()
        assertEquals("Send paused with 5 seconds left.", contentDescriptionOfTag(tags.statusText))

        // Resuming toggles label back to Pause and announces resume
        composeRule.onNodeWithTag(tags.pauseResumeButton).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Pause").assertIsDisplayed()
        assertEquals("Send resumed. Sending SMS in 5 seconds.", contentDescriptionOfTag(tags.statusText))

        // Extending (+10s) invokes callback and announces extended duration
        composeRule.onNodeWithTag(tags.extendButton).performClick()
        composeRule.waitForIdle()
        assertEquals(1, extendClicks)
        assertEquals("Send delay extended to 15 seconds.", contentDescriptionOfTag(tags.statusText))

        // Undo and Send now invoke their callbacks
        composeRule.onNodeWithTag(tags.cancelButton).performClick()
        composeRule.onNodeWithTag(tags.sendNowButton).performClick()
        assertEquals(1, cancelClicks)
        assertEquals(1, sendNowClicks)
    }

    @Test
    fun supportsCustomTestTagsOptionalActionsSendNowContentDescriptionAndClamping() {
        val customTags =
            SendDelayCountdownBannerTestTags(
                banner = "custom_banner",
                cancelButton = "custom_cancel",
                pauseResumeButton = "custom_pause",
                extendButton = "custom_extend",
                sendNowButton = "custom_send_now",
                statusText = "custom_status",
            )

        composeRule.setContent {
            MySmsTheme {
                SendDelayCountdownBanner(
                    remainingSeconds = 0,
                    onCancelClick = {},
                    onSendNowClick = {},
                    onTogglePauseClick = null,
                    onExtendClick = null,
                    testTags = customTags,
                    sendNowContentDescription = "Send now, deliver immediately",
                )
            }
        }
        composeRule.waitForIdle()

        // 0 seconds clamps to 1 second
        assertEquals("Sending SMS in 1 second…", contentDescriptionOfTag("custom_status"))

        composeRule.onNodeWithTag("custom_cancel").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onAllNodesWithTag("custom_pause").assertCountEquals(0)
        composeRule.onAllNodesWithTag("custom_extend").assertCountEquals(0)
        composeRule.onNodeWithTag("custom_send_now").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        assertTrue(
            contentDescriptionOfTag("custom_send_now").startsWith("Send now"),
        )
        assertEquals("Send now, deliver immediately", contentDescriptionOfTag("custom_send_now"))
    }

    private fun assertIsolatedPoliteStatusNode(tags: SendDelayCountdownBannerTestTags) {
        composeRule
            .onNodeWithTag(tags.banner)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        val statusNode =
            composeRule
                .onNodeWithTag(tags.statusText)
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertTrue(
            "Live-region status node must not contain clickable descendants",
            statusNode.children.none { SemanticsActions.OnClick in it.config },
        )
    }

    private fun assertInteractiveButtonsOutsideLiveRegion(tags: SendDelayCountdownBannerTestTags) {
        listOf(
            tags.cancelButton,
            tags.pauseResumeButton,
            tags.extendButton,
            tags.sendNowButton,
        ).forEach { buttonTag ->
            composeRule
                .onNodeWithTag(buttonTag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        }
    }
}
