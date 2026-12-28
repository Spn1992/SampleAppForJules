package com.mysmsapp.privatesms.feature.inbox

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.intelligence.extractors.ReferenceCodeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class InboxScaledTextReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun bubbleEntityActionChip_wrapsLongReferenceLabelAndKeeps48dpTouchTargetAt200PercentScale() {
        val code = "12345678901234567890"
        var copiedCode: String? = null
        val candidates =
            MessageActionChipCandidates(
                referenceCode = ExtractedReferenceCode(kind = ReferenceCodeKind.TRACKING, code = code),
            )

        composeRule.setContent {
            MySmsTheme {
                MessageEntityActionChipsRow(
                    messageId = "sms:77",
                    candidates = candidates,
                    isOutbound = false,
                    onAddToCalendarClick = {},
                    onOpenInMapsClick = {},
                    onCopyReferenceCodeClick = {
                        copiedCode = it.code
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val chipTag = "copy_reference_code_chip_sms:77"
        val chipNode =
            composeRule
                .onNodeWithTag(chipTag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertTrue(chipNode.getUnclippedBoundsInRoot().right <= 321.dp)

        val expectedLabel = "Copy tracking $code"
        val layout = assertNoVisualOverflowOrEllipsis(expectedLabel)
        assertTrue("Expected wrapped bubble chip label, got ${layout.lineCount}", layout.lineCount > 1)

        chipNode.performClick()
        assertEquals(code, copiedCode)
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun pinnedMessageBanner_keepsCompactSingleLineEllipsisAtStandardScale() {
        val longPreview =
            "Please remember to bring the signed corporate travel authorization form and hotel confirmation receipt tomorrow morning."
        val pin =
            PinnedConversationMessageUiModel(
                messageId = "sms:10",
                previewText = longPreview,
                messageTimestampEpochMillis = 1_766_000_100_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationPinnedMessageBanner(
                    pinnedMessages = listOf(pin),
                    activeIndex = 0,
                    onJumpClick = {},
                    onUnpinClick = {},
                    onOpenListClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_pinned_banner_label", useUnmergedTree = true).assertIsDisplayed()
        val previewLayout = getTextLayoutResultByTag("conversation_pinned_banner_preview")
        assertEquals("Expected single line preview at 1.0f", 1, previewLayout.lineCount)
        assertTrue("Expected ellipsized preview at 1.0f", previewLayout.isLineEllipsized(0))
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun pinnedMessageBanner_relaxesTruncationWithoutEllipsisAt200PercentScale() {
        val longPreview =
            "Bring the signed corporate travel authorization form and hotel confirmation receipt tomorrow."
        val pin =
            PinnedConversationMessageUiModel(
                messageId = "sms:11",
                previewText = longPreview,
                messageTimestampEpochMillis = 1_766_000_100_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationPinnedMessageBanner(
                    pinnedMessages = listOf(pin, pin.copy(messageId = "sms:12")),
                    activeIndex = 0,
                    onJumpClick = {},
                    onUnpinClick = {},
                    onOpenListClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertNoVisualOverflowOrEllipsisByTag("conversation_pinned_banner_label")
        val previewLayout = assertNoVisualOverflowOrEllipsisByTag("conversation_pinned_banner_preview")
        assertTrue("Expected multi-line preview at 2.0f, got ${previewLayout.lineCount}", previewLayout.lineCount > 1)
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun pinnedMessageSheetRow_relaxesTimestampTruncationAt200PercentScale() {
        val pin =
            PinnedConversationMessageUiModel(
                messageId = "sms:21",
                previewText = "Gate code 4829",
                messageTimestampEpochMillis = 1_766_000_100_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationPinnedMessagesSheet(
                    pinnedMessages = listOf(pin),
                    activeIndex = 0,
                    onJumpToMessage = {},
                    onUnpinMessage = {},
                    onUnpinAll = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val timestampNode =
            composeRule
                .onNodeWithText("2025", substring = true, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            timestampNode.config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for sheet timestamp", resolved && layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse("Expected timestamp without visual overflow", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected timestamp line $line not ellipsized", layout.isLineEllipsized(line))
        }
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun threadGalleryStarredTab_keepsSenderInlineAtStandardScale() {
        val item =
            ThreadGalleryStarredItem(
                messageId = "sms:50",
                body = "Flight confirmation attached",
                senderLabel = "Alice Smith",
                timestampEpochMs = 1_700_000_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                ThreadGalleryStarredTab(
                    items = listOf(item),
                    onShowInChat = {},
                    onUnstarMessage = {},
                    hasActiveFilter = false,
                    onClearFilters = {},
                )
            }
        }
        composeRule.waitForIdle()

        val senderBounds = composeRule.onNodeWithText("Alice Smith", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val dateBounds =
            composeRule
                .onNodeWithText("Nov", substring = true, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Expected date beside sender on standard viewport (sender=$senderBounds, date=$dateBounds)",
            dateBounds.left >= senderBounds.right - 1f,
        )
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun threadGalleryStarredTab_reflowsSenderAboveDateWithoutEllipsisAt200PercentScale() {
        val longSender = "International Corporate Travel Desk Coordinator"
        val item =
            ThreadGalleryStarredItem(
                messageId = "sms:51",
                body = "Flight confirmation attached",
                senderLabel = longSender,
                timestampEpochMs = 1_700_000_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    ThreadGalleryStarredTab(
                        items = listOf(item),
                        onShowInChat = {},
                        onUnstarMessage = {},
                        hasActiveFilter = false,
                        onClearFilters = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val senderLayout = assertNoVisualOverflowOrEllipsis(longSender)
        assertTrue("Expected wrapped sender name at 2.0f, got ${senderLayout.lineCount}", senderLayout.lineCount > 1)

        val senderBounds = composeRule.onNodeWithText(longSender, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val dateBounds =
            composeRule
                .onNodeWithText("Nov", substring = true, useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Expected date stacked below wrapped sender at 320dp/2.0f (sender=$senderBounds, date=$dateBounds)",
            dateBounds.top >= senderBounds.bottom - 1f,
        )
    }

    private fun assertNoVisualOverflowOrEllipsis(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            composeRule
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for '$text'", resolved && layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse("Expected '$text' without visual overflow", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line of '$text' not to be ellipsized", layout.isLineEllipsized(line))
        }
        return layout
    }

    private fun assertNoVisualOverflowOrEllipsisByTag(tag: String): TextLayoutResult {
        val layout = getTextLayoutResultByTag(tag)
        assertFalse("Expected '$tag' without visual overflow", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line of '$tag' not to be ellipsized", layout.isLineEllipsized(line))
        }
        return layout
    }

    private fun getTextLayoutResultByTag(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            composeRule
                .onNodeWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for tag '$tag'", resolved && layouts.isNotEmpty())
        return layouts.first()
    }
}
