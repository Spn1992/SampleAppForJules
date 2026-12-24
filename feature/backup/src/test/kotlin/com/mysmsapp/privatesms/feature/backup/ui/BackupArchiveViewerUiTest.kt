package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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

        composeRule.onNodeWithTag("saf_restore_view_backup_btn").assertIsDisplayed().performClick()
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

        composeRule.onNodeWithTag("drive_restore_view_backup_btn").assertIsDisplayed().performClick()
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
                    onBackToConversations = {},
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
                    onBackToConversations = {},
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
                    onBackToConversations = {},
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
}
