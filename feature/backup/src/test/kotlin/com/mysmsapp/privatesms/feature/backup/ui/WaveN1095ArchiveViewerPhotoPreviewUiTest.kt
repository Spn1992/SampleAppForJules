package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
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
class WaveN1095ArchiveViewerPhotoPreviewUiTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun threadReader_rendersClickableThumbnailForImageWithPreviewKey_andOpensReadOnlySecureLightbox() {
        val sampleBitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val requestedKeys = mutableListOf<String>()
        val uiState =
            buildThreadUiState(
                id = 1L,
                body = "Sunset photo",
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata("image/jpeg", "sunset.jpg", 42_000L, previewMediaKey = "blob-sunset"),
                    ),
            )

        setArchiveViewerContent(uiState) { key ->
            requestedKeys += key
            if (key == "blob-sunset") sampleBitmap else null
        }

        composeRule.waitForIdle()
        assertEquals(listOf("blob-sunset"), requestedKeys)
        assertTrue(
            "Expected FLAG_SECURE on BackupArchiveViewerScreen host window",
            (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )

        val thumbTag = "archive_viewer_attachment_thumb_blob-sunset"
        composeRule
            .onNodeWithTag(thumbTag)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Archived photo sunset.jpg").assertIsDisplayed()

        composeRule.onNodeWithTag(thumbTag).performClick()
        composeRule.waitForIdle()

        val lightboxDialogTag = "${BackupArchiveViewerTestTags.PHOTO_LIGHTBOX_PREFIX}_dialog"
        val lightboxCloseTag = "${BackupArchiveViewerTestTags.PHOTO_LIGHTBOX_PREFIX}_close"
        composeRule.onNodeWithTag(lightboxDialogTag).assertIsDisplayed()
        composeRule.onNodeWithTag("${BackupArchiveViewerTestTags.PHOTO_LIGHTBOX_PREFIX}_image").assertIsDisplayed()
        composeRule.onNodeWithTag(lightboxCloseTag).assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithContentDescription("Close photo preview").assertIsDisplayed()
        composeRule.onAllNodesWithText("sunset.jpg").assertCountEquals(2)
        composeRule.onNodeWithText("Save").assertDoesNotExist()
        composeRule.onNodeWithText("Share").assertDoesNotExist()

        composeRule.onNodeWithTag(lightboxCloseTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(lightboxDialogTag).assertDoesNotExist()
    }

    @Test
    fun threadReader_fallsBackToMetadataChipForNonImagesUncachedOrFailedPreviews() {
        val uiState =
            buildThreadUiState(
                id = 2L,
                body = "Mixed attachments",
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata("application/pdf", "invoice.pdf", 12_000L, previewMediaKey = null),
                        ArchiveAttachmentMetadata("image/jpeg", "uncached.jpg", 8_000L, previewMediaKey = null),
                        ArchiveAttachmentMetadata("image/png", "failed.png", 4_000L, previewMediaKey = "blob-missing"),
                    ),
            )

        setArchiveViewerContent(uiState) { null }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("archive_viewer_attachment_thumb_blob-missing").assertDoesNotExist()
        composeRule.onNodeWithText("invoice.pdf", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("uncached.jpg", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("failed.png", substring = true).assertIsDisplayed()
    }

    private fun buildThreadUiState(
        id: Long,
        body: String,
        attachments: List<ArchiveAttachmentMetadata>,
    ): BackupArchiveViewerUiState =
        BackupArchiveViewerUiState(
            archiveDisplayName = "backup-2026.psmsbak",
            selectedConversationKey = "+15551234567",
            selectedConversationLabel = "Alice Smith",
            threadMessages =
                listOf(
                    ArchiveViewerMessage(
                        id = id,
                        conversationKey = "+15551234567",
                        senderLabel = "Alice Smith",
                        senderAddress = "+15551234567",
                        timestampEpochMs = 1_700_000_000_000L,
                        isIncoming = true,
                        protocol = ArchiveMessageProtocol.MMS,
                        body = body,
                        attachments = attachments,
                    ),
                ),
        )

    private fun setArchiveViewerContent(
        uiState: BackupArchiveViewerUiState,
        onLoadAttachmentPreview: suspend (String) -> Bitmap?,
    ) {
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
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    onLoadAttachmentPreview = onLoadAttachmentPreview,
                )
            }
        }
    }
}
