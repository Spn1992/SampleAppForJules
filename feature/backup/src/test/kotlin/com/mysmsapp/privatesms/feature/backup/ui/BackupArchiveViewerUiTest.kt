package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerConversation
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerSearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupArchiveViewerUiTest {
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
    fun safRestorePickerBottomSheet_exposesViewBackupActionAndInvokesCallback() {
        val entry =
            SafArchiveEntry(
                uriString = "content://docs/backup-2026.psmsbak",
                name = "backup-2026.psmsbak",
                lastModifiedEpochMs = 1_700_000_000_000L,
                sizeBytes = 12_345L,
            )
        var viewedEntry: SafArchiveEntry? = null

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                SafRestorePickerBottomSheet(
                    archives = listOf(entry),
                    isLoading = false,
                    errorMessage = null,
                    onDismiss = {},
                    onContinueWithArchive = {},
                    onViewArchive = { viewedEntry = it },
                    onRetry = {},
                    onChooseAnotherFolder = {},
                )
            }
        }

        composeRule.onNodeWithTag("saf_archive_overflow_btn_${entry.name}").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("saf_archive_view_btn_${entry.name}").assertIsDisplayed().performClick()
        assertEquals(entry, viewedEntry)
    }

    @Test
    fun driveRestorePickerBottomSheet_exposesViewBackupActionAndInvokesCallback() {
        val archive =
            DriveRemoteArchive(
                fileId = "drive-file-1",
                name = "cloud-backup.psmsbak",
                createdTimeEpochMs = 1_700_000_000_000L,
                sizeBytes = 65_432L,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )
        var viewedArchive: DriveRemoteArchive? = null

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                DriveRestorePickerBottomSheet(
                    archives = listOf(archive),
                    isLoading = false,
                    errorMessage = null,
                    onDismiss = {},
                    onContinueWithArchive = {},
                    onViewArchive = { viewedArchive = it },
                    onRetry = {},
                    onRestoreLocalInstead = {},
                )
            }
        }

        composeRule.onNodeWithTag("drive_archive_overflow_btn_${archive.fileId}").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drive_archive_view_btn_${archive.fileId}").assertIsDisplayed().performClick()
        assertEquals(archive, viewedArchive)
    }

    @Test
    fun restorePreviewBottomSheet_exposesViewBackupActionAndInvokesCallback() {
        var viewClicked = false
        val preview =
            RestoreArchivePreview(
                smsCount = 5,
                mmsCount = 1,
                conversations =
                    listOf(
                        RestoreConversationSummary(
                            conversationKey = "+15551234567",
                            displayLabel = "Alice",
                            messageCount = 6,
                            earliestTimestampEpochMs = 1_700_000_000_000L,
                            latestTimestampEpochMs = 1_700_000_000_000L,
                            latestSnippet = "Hello",
                        ),
                    ),
            )
        val pending =
            PendingRestorePreview(
                archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
                displayName = "backup.psmsbak",
                verifiedPayloadSha256 = "abc",
                preview = preview,
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onViewBackup = { viewClicked = true },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("restore_preview_view_backup_btn").assertIsDisplayed().performClick()
        assertTrue(viewClicked)
    }

    @Test
    fun archiveViewerOverview_displaysConversationsVaultLockedBannerAndSearch() {
        var capturedQuery = ""
        var unlockClicked = false
        var openedConversation: Pair<String, String?>? = null
        val uiState =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                isVaultUnlocked = false,
                showVaultUnlockBanner = true,
                hiddenProtectedMessageCount = 3,
                totalConversations = 1,
                totalMessages = 2,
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

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = uiState,
                    onSearchQueryChange = { capturedQuery = it },
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { key, query -> openedConversation = key to query },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = { unlockClicked = true },
                )
            }
        }

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.READ_ONLY_BADGE).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.VAULT_LOCKED_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.UNLOCK_VAULT_BTN).performClick()
        assertTrue(unlockClicked)

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.SEARCH_INPUT).performTextInput("invoice")
        assertEquals("invoice", capturedQuery)

        composeRule.onNodeWithText("Alice Smith").performClick()
        assertEquals("+15551234567" to null, openedConversation)
    }

    @Test
    fun archiveViewerThreadReader_rendersFullUntruncatedMessageSimBadgeAttachmentAndRestoreAction() {
        var restoreKey: String? = null
        val longBody =
            "This archived message is well over eighty characters long so we can verify that " +
                "the full text body is rendered without truncation in the chronological thread reader."
        val uiState =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                selectedConversationKey = "+15551234567",
                selectedConversationLabel = "Alice Smith",
                threadMessages =
                    listOf(
                        ArchiveViewerMessage(
                            id = 1L,
                            conversationKey = "+15551234567",
                            senderLabel = "Alice Smith",
                            senderAddress = "+15551234567",
                            timestampEpochMs = 1_700_000_000_000L,
                            isIncoming = true,
                            protocol = ArchiveMessageProtocol.MMS,
                            body = longBody,
                            simSlot = 1,
                            simLabel = "SIM 1 · Work",
                            storageScope = ArchiveMessageScope.INBOX,
                            attachments =
                                listOf(
                                    ArchiveAttachmentMetadata(
                                        contentType = "image/jpeg",
                                        fileName = "receipt.jpg",
                                        byteSize = 24_576L,
                                    ),
                                ),
                        ),
                    ),
                threadTotalMessageCount = 1,
                canRestoreConversation = true,
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = uiState,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = { restoreKey = it },
                    onRequestUnlockVault = {},
                )
            }
        }

        composeRule.onNodeWithText(longBody).assertIsDisplayed()
        composeRule.onNodeWithText("SIM 1 · Work").assertIsDisplayed()
        composeRule.onNodeWithText("receipt.jpg", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.RESTORE_CONVERSATION_BTN).assertIsDisplayed().performClick()
        assertEquals("+15551234567", restoreKey)
    }

    @Test
    fun archiveViewerSearchResults_opensThreadWithHighlightQuery() {
        var opened: Pair<String, String?>? = null
        val uiState =
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                searchQuery = "invoice",
                searchTotalCount = 1,
                searchHits =
                    listOf(
                        ArchiveViewerSearchHit(
                            messageId = 10L,
                            conversationKey = "+15552223333",
                            senderLabel = "Acme Billing",
                            senderAddress = "+15552223333",
                            timestampEpochMs = 1_700_000_000_000L,
                            body = "Your invoice #9942 is ready",
                            bodyMatchRanges = listOf(5..11),
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = uiState,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { key, query -> opened = key to query },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                )
            }
        }

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.SEARCH_RESULTS_LIST).assertIsDisplayed()
        composeRule.onNodeWithText("Acme Billing").performClick()
        assertEquals("+15552223333" to "invoice", opened)
    }

    @Test
    fun backupDateFormatters_reuseInstancesPerLocaleAndMatchPatternOutputAcrossLocales() {
        val sampleEpochMs = 1_710_513_000_000L // 2024-03-15T14:30:00Z
        val zoned = Instant.ofEpochMilli(sampleEpochMs).atZone(ZoneOffset.UTC)

        assertSame(
            BackupTimestampFormatters.archiveTimestampFormatter(Locale.US),
            BackupTimestampFormatters.archiveTimestampFormatter(Locale.US),
        )
        assertSame(
            BackupTimestampFormatters.archiveTimestampFormatter(Locale.FRANCE),
            BackupTimestampFormatters.archiveTimestampFormatter(Locale.FRANCE),
        )
        assertNotSame(
            BackupTimestampFormatters.archiveTimestampFormatter(Locale.US),
            BackupTimestampFormatters.archiveTimestampFormatter(Locale.FRANCE),
        )

        assertSame(
            BackupTimestampFormatters.backupHistoryTimestampFormatter(Locale.US),
            BackupTimestampFormatters.backupHistoryTimestampFormatter(Locale.US),
        )
        assertSame(
            BackupTimestampFormatters.backupHistoryTimestampFormatter(Locale.FRANCE),
            BackupTimestampFormatters.backupHistoryTimestampFormatter(Locale.FRANCE),
        )
        assertNotSame(
            BackupTimestampFormatters.backupHistoryTimestampFormatter(Locale.US),
            BackupTimestampFormatters.backupHistoryTimestampFormatter(Locale.FRANCE),
        )

        for (locale in listOf(Locale.US, Locale.FRANCE, Locale.GERMANY)) {
            val expectedArchive = zoned.format(DateTimeFormatter.ofPattern("MMM d, hh:mm a", locale))
            assertEquals(expectedArchive, formatBackupArchiveTimestamp(sampleEpochMs, ZoneOffset.UTC, locale))

            val expectedHistory = zoned.format(DateTimeFormatter.ofPattern("MMM d, HH:mm", locale))
            assertEquals(expectedHistory, zoned.format(BackupTimestampFormatters.backupHistoryTimestampFormatter(locale)))
        }
    }

    @Test
    fun archiveViewerThreadReader_preservesAndUpdatesHighlightsAcrossRecomposition() {
        val body = "Your invoice #9942 is confirmed"
        var uiState by mutableStateOf(
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                selectedConversationKey = "+15551234567",
                selectedConversationLabel = "Alice Smith",
                threadHighlightQuery = "invoice",
                threadMessages =
                    listOf(
                        ArchiveViewerMessage(
                            id = 1L,
                            conversationKey = "+15551234567",
                            senderLabel = "Alice Smith",
                            senderAddress = "+15551234567",
                            timestampEpochMs = 1_700_000_000_000L,
                            isIncoming = true,
                            protocol = ArchiveMessageProtocol.SMS,
                            body = body,
                        ),
                    ),
                threadTotalMessageCount = 1,
                canRestoreConversation = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = uiState,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                )
            }
        }

        fun currentBodySpans(): List<Pair<Int, Int>> =
            composeRule
                .onNodeWithText(body)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .first { it.text == body }
                .spanStyles
                .map { it.start to it.end }

        assertEquals(listOf(5 to 12), currentBodySpans())

        // Unrelated state change triggers recomposition while preserving memoized highlight spans.
        composeRule.runOnIdle {
            uiState = uiState.copy(canRestoreConversation = false)
        }
        composeRule.waitForIdle()
        assertEquals(listOf(5 to 12), currentBodySpans())

        // Changing highlight query recomputes spans for the new match.
        composeRule.runOnIdle {
            uiState = uiState.copy(threadHighlightQuery = "confirmed")
        }
        composeRule.waitForIdle()
        assertEquals(listOf(22 to 31), currentBodySpans())

        // Blank query fast path removes all highlight spans.
        composeRule.runOnIdle {
            uiState = uiState.copy(threadHighlightQuery = "   ")
        }
        composeRule.waitForIdle()
        assertEquals(emptyList<Pair<Int, Int>>(), currentBodySpans())
    }

    @Test
    fun archiveViewerThreadReaderInBackupSettings_showsSingleTopBarChromeSubtitleAndInitialLoading() {
        var backToConversationsClicks = 0
        var viewerState by mutableStateOf(
            sampleThreadReaderState(
                threadMessages = emptyList(),
                threadTotalMessageCount = 2,
                isLoadingMoreMessages = true,
                canRestoreConversation = false,
            ),
        )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(archiveViewer = viewerState),
                    onArchiveViewerBackToConversations = { backToConversationsClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertIsDisplayed()
        composeRule.onAllNodes(isHeading() and hasText("Alice Smith")).assertCountEquals(1)
        composeRule.onNodeWithText("2 messages").assertIsDisplayed()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.THREAD_HEADER).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.RESTORE_CONVERSATION_BTN).assertDoesNotExist()
        composeRule
            .onNodeWithTag(BackupArchiveViewerTestTags.THREAD_LOADING)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText("No messages in this conversation.").assertDoesNotExist()

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).assertIsDisplayed().performClick()
        assertEquals(1, backToConversationsClicks)
    }

    @Test
    fun archiveViewerStates_renderErrorActionsSearchStatesAndPaginationFooters() {
        var retryClicks = 0
        var closeClicks = 0
        var clearedQuery: String? = null
        var viewerState by mutableStateOf(
            BackupArchiveViewerUiState(
                archiveDisplayName = "backup-2026.psmsbak",
                errorMessage = "Could not decrypt archive",
            ),
        )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = viewerState,
                    onSearchQueryChange = { clearedQuery = it },
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    onRetry = { retryClicks++ },
                    onCloseViewer = { closeClicks++ },
                )
            }
        }

        composeRule
            .onNodeWithTag(BackupArchiveViewerTestTags.ERROR_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.ERROR_RETRY_BTN).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.ERROR_BACK_BTN).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, retryClicks)
        assertEquals(1, closeClicks)

        composeRule.runOnIdle { viewerState = sampleSearchState(isSearching = true, hits = emptyList()) }
        composeRule
            .onNodeWithTag(BackupArchiveViewerTestTags.SEARCH_LOADING)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.runOnIdle { viewerState = sampleSearchState(isSearching = false, hits = emptyList()) }
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.SEARCH_EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.SEARCH_EMPTY_CLEAR_BTN).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals("", clearedQuery)

        composeRule.runOnIdle { viewerState = sampleSearchState(isSearching = true, hits = listOf(sampleSearchHit())) }
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.SEARCH_LOADING_FOOTER).assertIsDisplayed()

        composeRule.runOnIdle { viewerState = sampleConversationPaginationState() }
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.CONVERSATIONS_LOADING_FOOTER).assertIsDisplayed()

        composeRule.runOnIdle {
            viewerState =
                sampleThreadReaderState(
                    threadMessages = listOf(sampleThreadMessage()),
                    threadTotalMessageCount = 2,
                    isLoadingMoreMessages = true,
                    canRestoreConversation = false,
                )
        }
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.THREAD_LOADING_FOOTER).assertIsDisplayed()
    }
}

private fun sampleThreadReaderState(
    threadMessages: List<ArchiveViewerMessage>,
    threadTotalMessageCount: Int,
    isLoadingMoreMessages: Boolean,
    canRestoreConversation: Boolean,
): BackupArchiveViewerUiState =
    BackupArchiveViewerUiState(
        archiveDisplayName = "backup-2026.psmsbak",
        selectedConversationKey = "+15551234567",
        selectedConversationLabel = "Alice Smith",
        threadMessages = threadMessages,
        threadTotalMessageCount = threadTotalMessageCount,
        isLoadingMoreMessages = isLoadingMoreMessages,
        canRestoreConversation = canRestoreConversation,
    )

private fun sampleSearchState(
    isSearching: Boolean,
    hits: List<ArchiveViewerSearchHit>,
): BackupArchiveViewerUiState =
    BackupArchiveViewerUiState(
        archiveDisplayName = "backup-2026.psmsbak",
        searchQuery = "invoice",
        searchTotalCount = hits.size,
        searchHits = hits,
        isSearching = isSearching,
    )

private fun sampleSearchHit(): ArchiveViewerSearchHit =
    ArchiveViewerSearchHit(
        messageId = 10L,
        conversationKey = "+15552223333",
        senderLabel = "Acme Billing",
        senderAddress = "+15552223333",
        timestampEpochMs = 1_700_000_000_000L,
        body = "Your invoice #9942 is ready",
        bodyMatchRanges = listOf(5..11),
    )

private fun sampleConversationPaginationState(): BackupArchiveViewerUiState =
    BackupArchiveViewerUiState(
        archiveDisplayName = "backup-2026.psmsbak",
        totalConversations = 2,
        isLoadingMoreConversations = true,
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

private fun sampleThreadMessage(): ArchiveViewerMessage =
    ArchiveViewerMessage(
        id = 1L,
        conversationKey = "+15551234567",
        senderLabel = "Alice Smith",
        senderAddress = "+15551234567",
        timestampEpochMs = 1_700_000_000_000L,
        isIncoming = true,
        protocol = ArchiveMessageProtocol.SMS,
        body = "Hello from archive",
    )

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupArchiveViewerMessageCopyUiTest {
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
    fun longPressBodyOnlyMessage_copiesSensitiveTextAndShowsConfirmationSnackbar() {
        val clipboard = clearSystemClipboard()
        val message = sampleThreadMessage().copy(id = 11L, body = "Your code is 482910")

        renderThreadReaderForCopyTest(messages = listOf(message))

        composeRule.onNodeWithTag("archive_viewer_message_11").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val clip = clipboard.primaryClip
        assertEquals("Your code is 482910", clip?.getItemAt(0)?.text?.toString())
        assertEquals(true, clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        composeRule.onNodeWithText("Message copied to clipboard").assertIsDisplayed()
    }

    @Test
    fun longPressSubjectAndBodyMessage_copiesStandardInboxNonSensitiveWithoutAutoClear() {
        val clipboard = clearSystemClipboard()
        val message =
            sampleThreadMessage().copy(
                id = 12L,
                protocol = ArchiveMessageProtocol.MMS,
                subject = "Trip receipt",
                body = "Attached is the hotel invoice.",
            )

        renderThreadReaderForCopyTest(
            messages = listOf(message),
            otpClipboardAutoClearSeconds = 30,
        )

        composeRule.onNodeWithTag("archive_viewer_message_12").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val clip = clipboard.primaryClip
        assertEquals("Trip receipt\nAttached is the hotel invoice.", clip?.getItemAt(0)?.text?.toString())
        assertFalse(clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        composeRule.onNodeWithText("Message copied to clipboard").assertIsDisplayed()

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertEquals(
            "Trip receipt\nAttached is the hotel invoice.",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
    }

    @Test
    fun inlineCopyButton_copiesOtpMessageWithConfiguredAutoClearAndDisclosesTimer() {
        val clipboard = clearSystemClipboard()
        val message = sampleThreadMessage().copy(id = 15L, body = "Your verification code is 482910")

        renderThreadReaderForCopyTest(
            messages = listOf(message),
            otpClipboardAutoClearSeconds = 30,
        )

        composeRule.onNodeWithTag("${BackupArchiveViewerTestTags.MESSAGE_COPY_BTN_PREFIX}15").performClick()
        composeRule.waitForIdle()

        val clip = clipboard.primaryClip
        assertEquals("Your verification code is 482910", clip?.getItemAt(0)?.text?.toString())
        assertEquals(true, clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        composeRule.onNodeWithText("Copied securely. Clipboard clears in 30 seconds.").assertIsDisplayed()

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertTrue(
            clipboard.primaryClip == null ||
                clipboard.primaryClip
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
                    .isNullOrEmpty(),
        )
    }

    @Test
    fun inlineCopyButton_copiesVaultMessageWith60sFallbackWhenPreferenceIsZero() {
        val clipboard = clearSystemClipboard()
        val message =
            sampleThreadMessage().copy(
                id = 16L,
                body = "Private vault note",
                storageScope = ArchiveMessageScope.VAULT,
            )

        renderThreadReaderForCopyTest(
            messages = listOf(message),
            otpClipboardAutoClearSeconds = 0,
        )

        composeRule.onNodeWithTag("${BackupArchiveViewerTestTags.MESSAGE_COPY_BTN_PREFIX}16").performClick()
        composeRule.waitForIdle()

        val clip = clipboard.primaryClip
        assertEquals("Private vault note", clip?.getItemAt(0)?.text?.toString())
        assertEquals(true, clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        composeRule.onNodeWithText("Copied securely. Clipboard clears in 60 seconds.").assertIsDisplayed()

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertTrue(
            clipboard.primaryClip == null ||
                clipboard.primaryClip
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
                    .isNullOrEmpty(),
        )
    }

    @Test
    fun inlineCopyButton_copiesTrashMessageWithPositivePreferenceAndDisclosesTimer() {
        val clipboard = clearSystemClipboard()
        val message =
            sampleThreadMessage().copy(
                id = 17L,
                body = "Trashed confidential note",
                storageScope = ArchiveMessageScope.TRASH,
            )

        renderThreadReaderForCopyTest(
            messages = listOf(message),
            otpClipboardAutoClearSeconds = 45,
        )

        composeRule.onNodeWithTag("${BackupArchiveViewerTestTags.MESSAGE_COPY_BTN_PREFIX}17").performClick()
        composeRule.waitForIdle()

        val clip = clipboard.primaryClip
        assertEquals("Trashed confidential note", clip?.getItemAt(0)?.text?.toString())
        assertEquals(true, clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        composeRule.onNodeWithText("Copied securely. Clipboard clears in 45 seconds.").assertIsDisplayed()
    }

    @Test
    fun longPressCopyFailure_showsFailureSnackbarWithoutCrashing() {
        var attemptedText: String? = null
        val message = sampleThreadMessage().copy(id = 13L, body = "Sensitive archived note")

        renderThreadReaderForCopyTest(
            messages = listOf(message),
            onCopyMessageText = { text ->
                attemptedText = text
                false
            },
        )

        composeRule.onNodeWithTag("archive_viewer_message_13").performTouchInput { longClick() }
        composeRule.waitForIdle()

        assertEquals("Sensitive archived note", attemptedText)
        composeRule.onNodeWithText("Could not copy message to clipboard").assertIsDisplayed()
    }

    @Test
    fun longPressAttachmentOnlyMessage_doesNotCopyOrShowSnackbar() {
        val clipboard = clearSystemClipboard()
        var copyInvoked = false
        val attachmentOnlyMessage =
            sampleThreadMessage().copy(
                id = 14L,
                protocol = ArchiveMessageProtocol.MMS,
                subject = "   ",
                body = "   ",
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata(
                            contentType = "image/jpeg",
                            fileName = "photo.jpg",
                            byteSize = 18_432L,
                        ),
                    ),
            )

        renderThreadReaderForCopyTest(
            messages = listOf(attachmentOnlyMessage),
            onCopyMessageText = {
                copyInvoked = true
                true
            },
        )

        composeRule.onNodeWithTag("${BackupArchiveViewerTestTags.MESSAGE_COPY_BTN_PREFIX}14").assertDoesNotExist()
        composeRule.onNodeWithTag("archive_viewer_message_14").performTouchInput { longClick() }
        composeRule.waitForIdle()

        assertEquals(false, copyInvoked)
        assertNull(clipboard.primaryClip)
        composeRule.onNodeWithText("Message copied to clipboard").assertDoesNotExist()
        composeRule.onNodeWithText("Could not copy message to clipboard").assertDoesNotExist()
    }

    private fun renderThreadReaderForCopyTest(
        messages: List<ArchiveViewerMessage>,
        otpClipboardAutoClearSeconds: Int = 0,
        onCopyMessageText: ((String) -> Boolean)? = null,
    ) {
        val uiState =
            sampleThreadReaderState(
                threadMessages = messages,
                threadTotalMessageCount = messages.size,
                isLoadingMoreMessages = false,
                canRestoreConversation = false,
            )
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = uiState,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                    onCopyMessageText = onCopyMessageText,
                )
            }
        }
        composeRule.waitForIdle()
    }
}

private fun clearSystemClipboard(): ClipboardManager {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val clipboard = requireNotNull(app.getSystemService(ClipboardManager::class.java))
    clipboard.clearPrimaryClip()
    return clipboard
}
