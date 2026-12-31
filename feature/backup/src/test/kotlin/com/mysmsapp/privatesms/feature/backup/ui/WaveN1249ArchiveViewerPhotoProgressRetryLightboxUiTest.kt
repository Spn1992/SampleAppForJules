package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
import kotlinx.coroutines.CompletableDeferred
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN1249ArchiveViewerPhotoProgressRetryLightboxUiTest {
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
    fun loadingThumbnail_showsProgressIndicatorWithLoadingCd_thenTransitionsToLoadedThumbnail() {
        val gate = CompletableDeferred<Bitmap?>()
        val sampleBitmap = createSampleBitmap(Color.BLUE)
        val uiState =
            buildViewerState(
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata("image/jpeg", "slow.jpg", 24_000L, previewMediaKey = "blob-slow"),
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
                    onLoadAttachmentPreview = { gate.await() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("archive_viewer_attachment_thumb_loading_blob-slow").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Loading archived photo preview").assertIsDisplayed()

        gate.complete(sampleBitmap)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("archive_viewer_attachment_thumb_loading_blob-slow").assertDoesNotExist()
        composeRule.onNodeWithTag("archive_viewer_attachment_thumb_blob-slow").assertIsDisplayed()
    }

    @Test
    fun failedThumbnail_showsMetadataAndClickable48dpRetry_andRecoversOnTap() {
        val sampleBitmap = createSampleBitmap(Color.GREEN)
        val attempts = AtomicInteger(0)
        val uiState =
            buildViewerState(
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata("image/jpeg", "retry-me.jpg", 18_000L, previewMediaKey = "blob-retry"),
                        ArchiveAttachmentMetadata("application/pdf", "doc.pdf", 4_000L, previewMediaKey = null),
                        ArchiveAttachmentMetadata("image/jpeg", "no-key.jpg", 5_000L, previewMediaKey = null),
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
                    onLoadAttachmentPreview = { key ->
                        if (key == "blob-retry" && attempts.incrementAndGet() >= 2) sampleBitmap else null
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val retryTag = "archive_viewer_attachment_thumb_retry_blob-retry"
        composeRule
            .onNodeWithTag(retryTag)
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Retry loading archived photo retry-me.jpg").assertIsDisplayed()
        composeRule.onNodeWithText("retry-me.jpg", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("doc.pdf", substring = true).assertIsDisplayed().assertHasNoClickAction()
        composeRule.onNodeWithText("no-key.jpg", substring = true).assertIsDisplayed().assertHasNoClickAction()

        composeRule.onNodeWithTag(retryTag).performClick()
        composeRule.waitForIdle()

        assertEquals(2, attempts.get())
        composeRule.onNodeWithTag(retryTag).assertDoesNotExist()
        composeRule.onNodeWithTag("archive_viewer_attachment_thumb_blob-retry").assertIsDisplayed()
    }

    @Test
    fun openLightbox_persistsActivePageAcrossRotation_andDismissesVaultLightboxOnLock() {
        val restorationTester = StateRestorationTester(composeRule)
        val bitmap1 = createSampleBitmap(Color.RED)
        val bitmap2 = createSampleBitmap(Color.CYAN)
        var currentState by mutableStateOf(
            buildViewerState(
                isVaultUnlocked = true,
                scope = ArchiveMessageScope.VAULT,
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata("image/jpeg", "vault-1.jpg", 10_000L, previewMediaKey = "vault-k1"),
                        ArchiveAttachmentMetadata("image/jpeg", "vault-2.jpg", 12_000L, previewMediaKey = "vault-k2"),
                    ),
            ),
        )

        restorationTester.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = currentState,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    onLoadAttachmentPreview = { key -> if (key == "vault-k1") bitmap1 else bitmap2 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("archive_viewer_attachment_thumb_vault-k1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val lightboxDialogTag = "${BackupArchiveViewerTestTags.PHOTO_LIGHTBOX_PREFIX}_dialog"
        val nextBtnTag = "${BackupArchiveViewerTestTags.PHOTO_LIGHTBOX_PREFIX}_next"
        composeRule.onNodeWithTag(lightboxDialogTag).assertIsDisplayed()
        composeRule.onNodeWithText("1 of 2").assertIsDisplayed()

        composeRule.onNodeWithTag(nextBtnTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 of 2").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(lightboxDialogTag).assertIsDisplayed()
        composeRule.onNodeWithText("2 of 2").assertIsDisplayed()
        assertTrue(
            "Expected FLAG_SECURE to remain active after rotation",
            (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )

        currentState = currentState.copy(isVaultUnlocked = false, threadMessages = emptyList())
        composeRule.waitForIdle()
        assertTrue(
            "Expected Vault lightbox to dismiss immediately on Vault lock after rotation",
            composeRule.onAllNodesWithTag(lightboxDialogTag).fetchSemanticsNodes().isEmpty(),
        )
    }

    private fun createSampleBitmap(color: Int): Bitmap = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun buildViewerState(
        attachments: List<ArchiveAttachmentMetadata>,
        isVaultUnlocked: Boolean = false,
        scope: ArchiveMessageScope = ArchiveMessageScope.INBOX,
    ): BackupArchiveViewerUiState =
        BackupArchiveViewerUiState(
            archiveDisplayName = "backup-2026.psmsbak",
            isVaultUnlocked = isVaultUnlocked,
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
                        storageScope = scope,
                        protocol = ArchiveMessageProtocol.MMS,
                        body = "Archived photos",
                        attachments = attachments,
                    ),
                ),
        )
}
