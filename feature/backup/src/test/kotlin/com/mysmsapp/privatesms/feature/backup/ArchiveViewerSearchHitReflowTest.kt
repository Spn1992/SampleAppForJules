package com.mysmsapp.privatesms.feature.backup

import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveViewerScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveViewerUiState
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerSearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ArchiveViewerSearchHitReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleState(senderLabel: String): BackupArchiveViewerUiState =
        BackupArchiveViewerUiState(
            archiveDisplayName = "backup-2026.psmsbak",
            searchQuery = "invoice",
            searchTotalCount = 1,
            searchHits =
                listOf(
                    ArchiveViewerSearchHit(
                        messageId = 99L,
                        conversationKey = "+15550009999",
                        senderLabel = senderLabel,
                        senderAddress = "+15550009999",
                        timestampEpochMs = 1_700_000_000_000L,
                        body = "Your invoice #9942 is ready for review",
                        bodyMatchRanges = listOf(5..11),
                    ),
                ),
        )

    private fun renderViewer(
        state: BackupArchiveViewerUiState,
        onOpenConversation: (String, String?) -> Unit = { _, _ -> },
    ) {
        composeRule.setContent {
            MySmsTheme {
                BackupArchiveViewerScreen(
                    state = state,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = onOpenConversation,
                    onBackToConversations = {},
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
    fun searchHitCard_keepsSenderAndTimestampInlineAtStandardScale() {
        val sender = "Acme Billing"
        renderViewer(sampleState(sender))

        val card =
            composeRule
                .onNodeWithTag("archive_viewer_search_hit_99")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(56.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()
        val senderBounds = composeRule.onNodeWithText(sender, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bodyBounds =
            composeRule
                .onNodeWithText("Your invoice #9942 is ready for review", useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot

        assertTrue("Expected sender above body", senderBounds.bottom <= bodyBounds.top + 1f)
        assertTrue("Expected sender within card", senderBounds.right <= card.boundsInRoot.right + 1f)
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun searchHitCard_stacksSenderAboveTimestampAndPreservesClickAt200PercentScale() {
        val longSender = "International Corporate Billing & Accounts Department"
        var openedConversation: String? = null

        renderViewer(
            state = sampleState(longSender),
            onOpenConversation = { key, _ -> openedConversation = key },
        )

        val cardNode =
            composeRule
                .onNodeWithTag("archive_viewer_search_hit_99")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(56.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val cardBounds = cardNode.fetchSemanticsNode().boundsInRoot
        val senderNode = composeRule.onNodeWithText(longSender, useUnmergedTree = true).fetchSemanticsNode()
        val timestampNode =
            composeRule
                .onNodeWithText("Nov", substring = true, useUnmergedTree = true)
                .fetchSemanticsNode()

        assertTrue(
            "Expected sender within card width (sender=${senderNode.boundsInRoot}, card=$cardBounds)",
            senderNode.boundsInRoot.right <= cardBounds.right + 1f,
        )
        assertTrue(
            "Expected timestamp within card width (ts=${timestampNode.boundsInRoot}, card=$cardBounds)",
            timestampNode.boundsInRoot.right <= cardBounds.right + 1f,
        )
        assertTrue(
            "Expected timestamp stacked below long sender at 320dp/2.0f " +
                "(sender=${senderNode.boundsInRoot}, ts=${timestampNode.boundsInRoot})",
            timestampNode.boundsInRoot.top >= senderNode.boundsInRoot.bottom - 1f,
        )

        cardNode.performClick()
        assertEquals("+15550009999", openedConversation)
    }
}
