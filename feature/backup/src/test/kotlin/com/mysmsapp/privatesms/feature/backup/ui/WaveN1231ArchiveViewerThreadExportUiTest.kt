package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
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
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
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
class WaveN1231ArchiveViewerThreadExportUiTest {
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
    fun threadHeader_showsExportThreadBesideRestoreAndWhenRestoreUnavailable() {
        var state by mutableStateOf(sampleThreadViewerState(canRestoreConversation = true))
        var exportOpened = false

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = state,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    onOpenThreadExportDialog = { exportOpened = true },
                )
            }
        }

        composeRule
            .onNodeWithTag(BackupArchiveViewerTestTags.RESTORE_CONVERSATION_BTN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_BTN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(exportOpened)

        state = sampleThreadViewerState(canRestoreConversation = false)
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.RESTORE_CONVERSATION_BTN).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_BTN).assertIsDisplayed()

        state = sampleThreadViewerState(canRestoreConversation = false, threadMessages = emptyList())
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_BTN).assertDoesNotExist()
    }

    @Test
    fun threadExportConfirmationDialog_showsUnencryptedWarningAllFiveFormatsAndConfirmsSelectedFormat() {
        var confirmedFormat: PlaintextExportFormat? = null
        val state = sampleThreadViewerState(canRestoreConversation = true).copy(showThreadExportDialog = true)

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = state,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    onConfirmThreadExport = { confirmedFormat = it },
                )
            }
        }

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag("archive_viewer_export_format_html").assertIsDisplayed()
        composeRule.onNodeWithTag("archive_viewer_export_format_csv").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("archive_viewer_export_format_pdf").assertIsDisplayed()
        composeRule.onNodeWithTag("archive_viewer_export_format_txt").assertIsDisplayed()
        composeRule.onNodeWithTag("archive_viewer_export_format_json").assertIsDisplayed()

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_CONFIRM_BTN).performClick()
        assertEquals(PlaintextExportFormat.CSV, confirmedFormat)
    }

    @Test
    fun threadExportProgressRow_exposesPoliteLiveRegionAndAccessibleCancelTarget() {
        var cancelled = false
        val state =
            sampleThreadViewerState(canRestoreConversation = true).copy(
                isExportingThread = true,
                threadExportProgressCount = 12,
                threadExportFormat = PlaintextExportFormat.PDF,
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = state,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    onCancelThreadExport = { cancelled = true },
                )
            }
        }

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_PROGRESS).assertIsDisplayed()
        composeRule
            .onNodeWithText("12", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_CANCEL_BTN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(cancelled)
    }

    @Test
    fun threadExportStatusRow_exposesPoliteLiveRegionAndAccessibleDismissTarget() {
        var dismissed = false
        val state =
            sampleThreadViewerState(canRestoreConversation = true).copy(
                isExportingThread = false,
                threadExportStatusMessage = "Exported 12 messages as PDF.",
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = state,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    onDismissThreadExportStatus = { dismissed = true },
                )
            }
        }

        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_STATUS).assertIsDisplayed()
        composeRule
            .onNodeWithText("Exported 12 messages as PDF.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_STATUS_DISMISS_BTN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(dismissed)
    }

    private fun sampleThreadViewerState(
        canRestoreConversation: Boolean,
        threadMessages: List<ArchiveViewerMessage> = listOf(sampleMessage()),
    ): BackupArchiveViewerUiState =
        BackupArchiveViewerUiState(
            archiveDisplayName = "backup-2026.psmsbak",
            selectedConversationKey = "+15551234567",
            selectedConversationLabel = "Alice Smith",
            threadMessages = threadMessages,
            threadTotalMessageCount = threadMessages.size,
            canRestoreConversation = canRestoreConversation,
        )

    private fun sampleMessage(): ArchiveViewerMessage =
        ArchiveViewerMessage(
            id = 1L,
            conversationKey = "+15551234567",
            senderLabel = "Alice Smith",
            senderAddress = "+15551234567",
            timestampEpochMs = 1_700_000_000_000L,
            isIncoming = true,
            protocol = ArchiveMessageProtocol.SMS,
            body = "Hello from archived thread",
            subject = null,
            simSlot = 0,
            simLabel = null,
            storageScope = ArchiveMessageScope.INBOX,
            attachments = emptyList(),
        )
}
