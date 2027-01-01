package com.mysmsapp.privatesms.feature.backup

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.ui.ArchiveViewerMessageBubble
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveViewerScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveViewerTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveViewerUiState
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerConversation
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerSearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupArchiveViewerSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun conversationRow_exposesButtonRoleAndLocalizedOnClickLabel() {
        var openedKey: String? = null
        val state =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                totalConversations = 1,
                conversations =
                    listOf(
                        ArchiveViewerConversation(
                            conversationKey = "+15551234567",
                            displayLabel = "Alice Smith",
                            senderAddress = "+15551234567",
                            messageCount = 2,
                            latestTimestampEpochMs = 1_700_000_000_000L,
                            latestSnippet = "See you tomorrow",
                        ),
                    ),
            )

        renderViewer(
            composeRule = composeRule,
            state = state,
            onOpenConversation = { key, _ -> openedKey = key },
        )

        val rowNode =
            composeRule
                .onNodeWithTag("archive_viewer_conv_row_+15551234567")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()

        assertEquals(
            "Open conversation with Alice Smith",
            rowNode.config.getOrNull(SemanticsActions.OnClick)?.label,
        )

        composeRule.onNodeWithTag("archive_viewer_conv_row_+15551234567").performClick()
        assertEquals("+15551234567", openedKey)
    }

    @Test
    fun searchHitCard_exposesButtonRoleAndLocalizedOnClickLabel() {
        var opened: Pair<String, String?>? = null
        val state =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                searchQuery = "invoice",
                searchTotalCount = 1,
                searchHits =
                    listOf(
                        ArchiveViewerSearchHit(
                            messageId = 42L,
                            conversationKey = "+15552223333",
                            senderLabel = "Acme Billing",
                            senderAddress = "+15552223333",
                            timestampEpochMs = 1_700_000_000_000L,
                            body = "Your invoice #9942 is ready",
                            bodyMatchRanges = listOf(5..11),
                        ),
                    ),
            )

        renderViewer(
            composeRule = composeRule,
            state = state,
            onOpenConversation = { key, query -> opened = key to query },
        )

        val hitNode =
            composeRule
                .onNodeWithTag("archive_viewer_search_hit_42")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()

        assertEquals(
            "Open matching message from Acme Billing",
            hitNode.config.getOrNull(SemanticsActions.OnClick)?.label,
        )

        composeRule.onNodeWithTag("archive_viewer_search_hit_42").performClick()
        assertEquals("+15552223333" to "invoice", opened)
    }

    @Test
    fun vaultLockedBanner_exposesPoliteLiveRegionAndKeepsUnlockButtonIndependentlyFocusable() {
        var unlockClicked = false
        val state =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                isVaultUnlocked = false,
                showVaultUnlockBanner = true,
                hiddenProtectedMessageCount = 4,
            )

        renderViewer(
            composeRule = composeRule,
            state = state,
            onRequestUnlockVault = { unlockClicked = true },
        )

        val bannerNode =
            composeRule
                .onNodeWithTag(BackupArchiveViewerTestTags.VAULT_LOCKED_BANNER)
                .assertIsDisplayed()
                .fetchSemanticsNode()

        assertNull(
            "Outer vault-locked banner must not carry LiveRegion when Unlock Vault action button is present",
            bannerNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
        assertNull(
            "Outer vault-locked banner must not absorb Unlock Vault button click semantics",
            bannerNode.config.getOrNull(SemanticsActions.OnClick),
        )

        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(BackupArchiveViewerTestTags.VAULT_LOCKED_BANNER)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        composeRule
            .onNode(
                hasTestTag(BackupArchiveViewerTestTags.UNLOCK_VAULT_BTN) and
                    hasAnyAncestor(hasTestTag(BackupArchiveViewerTestTags.VAULT_LOCKED_BANNER)),
            ).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue("Unlock Vault button must remain independently clickable", unlockClicked)
    }

    @Test
    fun emptyStates_exposePoliteLiveRegionAcrossConversationsSearchAndThread() {
        // 1. Empty conversations state
        renderViewer(
            composeRule = composeRule,
            state =
                BackupArchiveViewerUiState(
                    archiveDisplayName = "backup-2026.psmsbak",
                    conversations = emptyList(),
                ),
        )
        composeRule
            .onNodeWithText("No conversations found in this backup.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun emptySearchResultsState_exposesPoliteLiveRegion() {
        renderViewer(
            composeRule = composeRule,
            state =
                BackupArchiveViewerUiState(
                    archiveDisplayName = "backup-2026.psmsbak",
                    searchQuery = "nonexistent",
                    searchHits = emptyList(),
                    isSearching = false,
                ),
        )
        composeRule
            .onNodeWithText("No messages match your search.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun emptyThreadState_exposesPoliteLiveRegion() {
        renderViewer(
            composeRule = composeRule,
            state =
                BackupArchiveViewerUiState(
                    archiveDisplayName = "backup-2026.psmsbak",
                    selectedConversationKey = "+15551234567",
                    selectedConversationLabel = "Alice Smith",
                    threadMessages = emptyList(),
                    threadTotalMessageCount = 0,
                ),
        )
        composeRule
            .onNodeWithText("No messages in this conversation.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun indexingStateTitle_exposesHeadingSemantics() {
        renderViewer(
            composeRule = composeRule,
            state =
                BackupArchiveViewerUiState(
                    archiveDisplayName = "messages-2026.psmsbak",
                    isIndexing = true,
                ),
        )

        composeRule
            .onNodeWithText("messages-2026.psmsbak")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun messageBubble_mergesSenderBodyAttachmentAndMetadataIntoSingleSemanticNode() {
        val state =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                selectedConversationKey = "+15551234567",
                selectedConversationLabel = "Alice Smith",
                threadTotalMessageCount = 1,
                threadMessages = listOf(sampleMmsVaultMessage()),
            )

        renderViewer(composeRule = composeRule, state = state)

        val bubbleNode =
            composeRule
                .onNodeWithTag("archive_viewer_message_77")
                .assertIsDisplayed()
                .fetchSemanticsNode()

        val mergedTexts =
            bubbleNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }

        assertTrue("Expected sender label in merged bubble text: $mergedTexts", mergedTexts.contains("Alice Smith"))
        assertTrue("Expected subject in merged bubble text: $mergedTexts", mergedTexts.contains("Trip receipt"))
        assertTrue(
            "Expected body in merged bubble text: $mergedTexts",
            mergedTexts.contains("Attached is the hotel invoice."),
        )
        assertTrue(
            "Expected attachment metadata in merged bubble text: $mergedTexts",
            mergedTexts.any { it.contains("receipt.jpg") },
        )
        assertTrue("Expected SIM label in merged bubble text: $mergedTexts", mergedTexts.contains("SIM 1 · Work"))
        assertTrue("Expected MMS badge in merged bubble text: $mergedTexts", mergedTexts.contains("MMS"))
        assertTrue("Expected Vault badge in merged bubble text: $mergedTexts", mergedTexts.contains("Vault"))
        assertEquals(
            "Copy message",
            bubbleNode.config.getOrNull(SemanticsActions.OnLongClick)?.label,
        )
    }

    @Test
    fun attachmentOnlyMessageBubble_doesNotExposeCopyLongClickSemantics() {
        val attachmentOnlyMessage =
            sampleMmsVaultMessage().copy(
                id = 88L,
                subject = "   ",
                body = "",
            )
        val state =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                selectedConversationKey = "+15551234567",
                selectedConversationLabel = "Alice Smith",
                threadTotalMessageCount = 1,
                threadMessages = listOf(attachmentOnlyMessage),
            )

        renderViewer(composeRule = composeRule, state = state)

        val bubbleNode =
            composeRule
                .onNodeWithTag("archive_viewer_message_88")
                .assertIsDisplayed()
                .fetchSemanticsNode()

        assertNull(
            "Attachment-only bubble with blank subject/body must not expose long-click copy semantics",
            bubbleNode.config.getOrNull(SemanticsActions.OnLongClick),
        )
        assertNull(
            "Attachment-only bubble with blank subject/body must not expose click semantics",
            bubbleNode.config.getOrNull(SemanticsActions.OnClick),
        )
        composeRule
            .onNodeWithTag("${BackupArchiveViewerTestTags.MESSAGE_COPY_BTN_PREFIX}88")
            .assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun copyableMessageBubble_exposesButtonRoleCustomActionAndKeyboardCopyWithoutNoOpClick() {
        val copied = mutableListOf<String>()
        val message = sampleMmsVaultMessage()
        composeRule.setContent {
            MySmsTheme {
                ArchiveViewerMessageBubble(
                    message = message,
                    locale = Locale.US,
                    highlightTerms = emptyList(),
                    onCopyMessage = { copied += it },
                )
            }
        }
        composeRule.waitForIdle()

        val bubble = composeRule.onNodeWithTag("archive_viewer_message_77")
        bubble
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            .requestFocus()
            .assertIsFocused()

        bubble.performKeyInput { pressKey(Key.Enter) }
        bubble.performKeyInput { pressKey(Key.Spacebar) }
        bubble.performKeyInput { pressKey(Key.DirectionCenter) }
        bubble.performKeyInput { pressKey(Key.Menu) }
        bubble.performKeyInput {
            withKeyDown(Key.ShiftLeft) {
                pressKey(Key.F10)
            }
        }
        composeRule.waitForIdle()

        val customActions =
            bubble
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertEquals(listOf("Copy message"), customActions.map { it.label })
        assertTrue(customActions.single().action())

        assertInlineCopyButtonSemantics(composeRule = composeRule, messageId = 77L)
        val expectedText = "Trip receipt\nAttached is the hotel invoice."
        assertEquals(List(7) { expectedText }, copied)
    }
}

private fun assertInlineCopyButtonSemantics(
    composeRule: ComposeContentTestRule,
    messageId: Long,
) {
    val copyTag = "${BackupArchiveViewerTestTags.MESSAGE_COPY_BTN_PREFIX}$messageId"
    val copyButton = composeRule.onNodeWithTag(copyTag)
    copyButton
        .assertIsDisplayed()
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        .assertWidthIsAtLeast(48.dp)
        .assertHeightIsAtLeast(48.dp)
    assertEquals(
        listOf("Copy message"),
        copyButton.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription),
    )
    composeRule
        .onNode(hasTestTag(copyTag) and hasAnyAncestor(hasTestTag("archive_viewer_message_$messageId")))
        .assertDoesNotExist()
    copyButton.performClick()
    composeRule.waitForIdle()
}

private fun sampleMmsVaultMessage() =
    ArchiveViewerMessage(
        id = 77L,
        conversationKey = "+15551234567",
        senderLabel = "Alice Smith",
        senderAddress = "+15551234567",
        timestampEpochMs = 1_700_000_000_000L,
        isIncoming = true,
        protocol = ArchiveMessageProtocol.MMS,
        subject = "Trip receipt",
        body = "Attached is the hotel invoice.",
        simSlot = 1,
        simLabel = "SIM 1 · Work",
        storageScope = ArchiveMessageScope.VAULT,
        attachments =
            listOf(
                ArchiveAttachmentMetadata(
                    contentType = "image/jpeg",
                    fileName = "receipt.jpg",
                    byteSize = 24_576L,
                ),
            ),
    )

private fun renderViewer(
    composeRule: ComposeContentTestRule,
    state: BackupArchiveViewerUiState,
    onOpenConversation: (conversationKey: String, highlightQuery: String?) -> Unit = { _, _ -> },
    onRequestUnlockVault: () -> Unit = {},
) {
    composeRule.setContent {
        MySmsTheme {
            BackupArchiveViewerScreen(
                state = state,
                onSearchQueryChange = {},
                onLoadMoreConversations = {},
                onLoadMoreSearchHits = {},
                onOpenConversation = onOpenConversation,
                onLoadMoreMessages = {},
                onRestoreConversation = {},
                onRequestUnlockVault = onRequestUnlockVault,
            )
        }
    }
    composeRule.waitForIdle()
}
