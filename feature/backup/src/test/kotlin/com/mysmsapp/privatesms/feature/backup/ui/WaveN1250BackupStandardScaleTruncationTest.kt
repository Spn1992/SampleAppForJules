package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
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
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import android.graphics.Color as AndroidColor

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 1.0f)
class WaveN1250BackupStandardScaleTruncationTest {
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
    fun archiveAttachmentImageThumbnailCard_preservesSingleLineTruncationAtStandardScale() {
        val sampleBitmap = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.WHITE) }
        val longFileName = "encrypted_family_vacation_archive_photo_2026_final_review_copy_long_filename.jpg"

        composeRule.setContent {
            MySmsTheme {
                ArchiveAttachmentImageThumbnailCard(
                    attachment =
                        ArchiveAttachmentMetadata(
                            contentType = "image/jpeg",
                            fileName = longFileName,
                            byteSize = 48_000L,
                            previewMediaKey = "blob-std",
                        ),
                    mediaKey = "blob-std",
                    locale = Locale.US,
                    containerColor = Color.LightGray,
                    contentColor = Color.Black,
                    borderColor = null,
                    onLoadPreview = { sampleBitmap },
                    onClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val layout = extractTextLayout(longFileName)
        assertEquals("Expected single-line filename at standard scale", 1, layout.lineCount)
        assertTrue("Expected filename ellipsis at standard scale", layout.isLineEllipsized(0))
    }

    @Test
    fun restoreConversationPickerSheet_preservesSingleLineTruncationAtStandardScale() {
        val longTitle = "Extremely Long Family Group Conversation Title For Encrypted Archive Restore Selection"
        val longSnippet = "Latest message snippet that should remain compact on a single line at standard 100 percent scale"

        composeRule.setContent {
            MySmsTheme {
                RestoreConversationPickerSheet(
                    conversations =
                        listOf(
                            RestoreConversationSummary(
                                conversationKey = "+15550001111",
                                displayLabel = longTitle,
                                messageCount = 14,
                                earliestTimestampEpochMs = 1_765_000_000_000L,
                                latestTimestampEpochMs = 1_765_172_800_000L,
                                latestSnippet = longSnippet,
                            ),
                        ),
                    selectedConversationKeys = emptySet(),
                    onApplySelection = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val titleLayout = extractTextLayout(longTitle)
        assertEquals("Expected single-line conversation title at standard scale", 1, titleLayout.lineCount)
        assertTrue("Expected conversation title ellipsis at standard scale", titleLayout.isLineEllipsized(0))

        val detailLayout = extractTextLayout(longSnippet, substring = true)
        assertEquals("Expected single-line conversation detail at standard scale", 1, detailLayout.lineCount)
        assertTrue("Expected conversation detail ellipsis at standard scale", detailLayout.isLineEllipsized(0))
    }

    @Test
    fun backupTopBarThreadReader_preservesSingleLineTruncationAtStandardScale() {
        val longThreadTitle = "Extremely Long Archived Thread Reader Conversation Name That Ellipsizes At Standard Scale"

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            archiveViewer =
                                BackupArchiveViewerUiState(
                                    archiveDisplayName = "backup-2026.psmsbak",
                                    selectedConversationKey = "+15551234567",
                                    selectedConversationLabel = longThreadTitle,
                                    threadTotalMessageCount = 42,
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val titleLayout = extractTextLayoutByTag(BackupHubTestTags.TOP_BAR_TITLE)
        assertEquals("Expected single-line thread reader title at standard scale", 1, titleLayout.lineCount)
        assertTrue("Expected thread reader title ellipsis at standard scale", titleLayout.isLineEllipsized(0))
    }

    @Test
    fun backupTopBar_preservesSingleLineSubtitleTruncationAtStandardScale() {
        val longSubtitle = "Encrypted backup archive thread containing 1,250 archived SMS and MMS messages from 2024 through 2026"

        composeRule.setContent {
            MySmsTheme {
                BackupTopBar(
                    title = "Thread Reader",
                    subtitle = longSubtitle,
                    showEncryptedSubtitle = false,
                    onNavigateBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        val subtitleLayout = extractTextLayout(longSubtitle)
        assertEquals("Expected single-line top bar subtitle at standard scale", 1, subtitleLayout.lineCount)
        assertTrue("Expected top bar subtitle ellipsis at standard scale", subtitleLayout.isLineEllipsized(0))
    }

    private fun extractTextLayout(
        text: String,
        substring: Boolean = false,
    ): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(text, substring = substring, useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for '$text'", layouts.isNotEmpty())
        return layouts.first()
    }

    private fun extractTextLayoutByTag(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithTag(tag, useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for tag '$tag'", layouts.isNotEmpty())
        return layouts.first()
    }
}
