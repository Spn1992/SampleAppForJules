package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN653InboxBannerLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun conversationUndoBanner_scopesLiveRegionToMessageAndKeepsButtonsSeparate() {
        var undoClicks = 0
        var dismissClicks = 0
        val action =
            ConversationUndoAction.BatchStar(
                messageIds = setOf("msg-1"),
                appliedStarred = true,
                summaryMessage = "1 message starred.",
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationUndoBanner(
                    action = action,
                    onUndo = { undoClicks += 1 },
                    onDismiss = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_undo_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("1 message starred.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("conversation_undo_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        composeRule
            .onNodeWithTag("conversation_undo_dismiss_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, undoClicks)
        assertEquals(1, dismissClicks)
    }

    @Test
    fun conversationSnoozeBanner_scopesLiveRegionToMessageAndKeepsUnsnoozeButtonSeparate() {
        var unsnoozeClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationSnoozeBanner(
                    snoozedUntilEpochMillis = 1_760_086_400_000L,
                    onUnsnooze = { unsnoozeClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_snooze_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Notifications snoozed until", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("conversation_unsnooze_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, unsnoozeClicks)
    }
}
