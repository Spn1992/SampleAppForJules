package com.mysmsapp.privatesms.feature.inbox

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi", fontScale = 2.0f)
class WaveJm0EmojiPickerAndForwardSheetA11yTest {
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
    fun emojiPicker_deduplicatesTalkBackLabelsOnSelectedAndUnselectedCells() {
        composeRule.setContent {
            MySmsTheme {
                OfflineReactionEmojiPickerSheetContent(
                    recentEmojis = listOf("🔥"),
                    selectedSelfEmojis = setOf("🔥"),
                    onSelectEmoji = {},
                )
            }
        }
        composeRule.waitForIdle()

        val recentFireNode =
            composeRule
                .onNodeWithTag("emoji_picker_recent_🔥")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHasClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(
            listOf("Remove 🔥 reaction"),
            recentFireNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(
            "Inner glyph text semantics should be cleared to avoid TalkBack double-reading",
            recentFireNode.config.getOrNull(SemanticsProperties.Text),
        )

        val joyNode =
            composeRule
                .onNodeWithTag("emoji_picker_item_😂")
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(
            listOf("React with 😂"),
            joyNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertNull(joyNode.config.getOrNull(SemanticsProperties.Text))
    }

    @Test
    fun emojiPicker_exposesCategoryHeadingAndPoliteLiveRegionForEmptySearch() {
        composeRule.setContent {
            MySmsTheme {
                OfflineReactionEmojiPickerSheetContent(
                    recentEmojis = listOf("🔥"),
                    selectedSelfEmojis = emptySet(),
                    onSelectEmoji = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("emoji_picker_category_header")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Smileys")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("emoji_picker_category_gestures")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("emoji_picker_category_header")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Gestures")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag("emoji_picker_search_field")
            .performScrollTo()
            .performTextInput("zzzznotanemoji")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("emoji_picker_empty_state")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun emojiPicker_scrollsAndRemainsSelectableInCompactViewportAt200PercentScale() {
        var chosenEmoji: String? = null
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp).height(340.dp)) {
                    OfflineReactionEmojiPickerSheetContent(
                        recentEmojis = listOf("🔥", "🎉"),
                        selectedSelfEmojis = emptySet(),
                        onSelectEmoji = { chosenEmoji = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("emoji_picker_item_😴")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals("😴", chosenEmoji)
    }

    @Test
    fun forwardSheet_wrapsPreviewActionSubtitleAndChatLabelsWithRoleButtonAt200PercentScale() {
        val longPreview =
            "Please review the quarterly delivery schedule and confirm the updated warehouse arrival time before 5 PM today."
        val longGroupLabel = "Aarav Sharma, Priya Deshmukh, Vikram Malhotra, Ananya Iyer"
        var selectedChat: ForwardRecentChatItem? = null

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = longPreview, attachmentUris = emptyList()),
                    onLoadRecentChats = { sampleForwardChats(longGroupLabel) },
                    onSearchContacts = { _, _ -> emptyList() },
                    onSelectChat = { chat, _ -> selectedChat = chat },
                    onNewMessage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        scrollForwardSheetTo(ConversationForwardSheetTestTags.PREVIEW_CARD)
        assertWrapsWithoutOverflow(longPreview, minLines = 3)

        scrollForwardSheetTo(ConversationForwardSheetTestTags.NEW_MESSAGE_BUTTON)
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.NEW_MESSAGE_BUTTON)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
        assertWrapsWithoutOverflow("Pick any recipient or edit before sending", minLines = 2)

        val groupRowTag = ConversationForwardSheetTestTags.chatRow("thread:1")
        scrollForwardSheetTo(groupRowTag)
        composeRule
            .onNodeWithTag(groupRowTag)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
        assertWrapsWithoutOverflow(longGroupLabel, minLines = 2)

        composeRule.onNodeWithTag(groupRowTag).performClick()
        composeRule.waitForIdle()
        assertEquals("thread:1", selectedChat?.threadKey)
    }

    @Test
    fun forwardSheet_announcesEmptySearchResultsPolitelyAndScrollsIntoView() {
        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = "Forwarded note", attachmentUris = emptyList()),
                    onLoadRecentChats = { sampleForwardChats("Aarav Sharma, Priya Deshmukh") },
                    onSearchContacts = { _, _ -> emptyList() },
                    onSelectChat = { _, _ -> },
                    onNewMessage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        scrollForwardSheetTo(ConversationForwardSheetTestTags.SEARCH_FIELD)
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.SEARCH_FIELD)
            .performTextInput("zzzznomatch")
        composeRule.waitForIdle()

        scrollForwardSheetTo(ConversationForwardSheetTestTags.EMPTY_STATE)
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.EMPTY_STATE)
            .assertIsDisplayed()
            .assertHasNoClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun sampleForwardChats(groupLabel: String): List<ForwardRecentChatItem> =
        listOf(
            ForwardRecentChatItem(
                threadKey = "thread:1",
                threadId = 1L,
                recipientAddresses = listOf("+919800000001", "+919800000002", "+919800000003", "+919800000004"),
                displayLabel = groupLabel,
                subtitle = null,
                isGroup = true,
                timestampEpochMs = 3_000L,
            ),
            ForwardRecentChatItem(
                threadKey = "thread:2",
                threadId = 2L,
                recipientAddresses = listOf("+919800000009"),
                displayLabel = "Meera Subramanian",
                subtitle = "+91 98000 00009",
                isGroup = false,
                timestampEpochMs = 2_000L,
            ),
        )

    private fun scrollForwardSheetTo(tag: String) {
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.CHAT_LIST)
            .performScrollToNode(hasTestTag(tag))
    }

    private fun assertWrapsWithoutOverflow(
        text: String,
        minLines: Int,
    ) {
        val node =
            composeRule
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        assertTrue("Expected GetTextLayoutResult semantics action on text '$text'", action != null)
        action?.invoke(results)
        assertTrue("Expected at least one TextLayoutResult for '$text'", results.isNotEmpty())
        val layout = results.first()
        assertTrue("Expected '$text' to wrap across at least $minLines lines (was ${layout.lineCount})", layout.lineCount >= minLines)
        assertFalse("Expected '$text' not to overflow/truncate", layout.hasVisualOverflow)
    }
}
