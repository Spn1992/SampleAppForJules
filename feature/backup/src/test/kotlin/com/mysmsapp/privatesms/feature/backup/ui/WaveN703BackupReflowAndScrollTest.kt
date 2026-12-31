package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MediaOverlayColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunDestination
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunHistoryEntry
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import kotlin.math.max
import kotlin.math.min
import android.graphics.Color as AndroidColor

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
class WaveN703BackupReflowAndScrollTest {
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

    private val tags =
        ConversationSelectionPickerTags(
            sheetTag = "n703_picker_sheet",
            searchInputTag = "n703_picker_search",
            itemTagPrefix = "n703_picker_item_",
            allButtonTag = "n703_picker_all",
            applyButtonTag = "n703_picker_apply",
            errorBoxTag = "n703_picker_error",
            retryButtonTag = "n703_picker_retry",
        )

    private val copy =
        ConversationSelectionPickerCopy(
            title = "Select conversations",
            subtitle = "Choose which threads to include in your backup.",
            searchLabel = "Search conversations",
            emptyText = "No conversations match your search.",
            allButtonLabel = "All conversations",
            applyButtonLabel = "Apply selection",
            loadingText = "Loading conversations...",
            retryButtonLabel = "Retry",
        )

    @Test
    fun conversationFilterSummaryRow_wrapsWithoutClippingAt320dpAnd200PercentScale() {
        composeRule.setContent {
            MySmsTheme {
                ConversationFilterSummaryRow(
                    title = "Selected conversations for encrypted backup",
                    subtitle = "3 threads selected out of 42 total conversations",
                    buttonLabel = "Choose",
                    buttonTestTag = "n703_filter_choose_btn",
                    onClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val buttonBounds =
            composeRule
                .onNodeWithTag("n703_filter_choose_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Choose button within 320dp (bounds=$buttonBounds)", buttonBounds.right <= 321.dp)
    }

    @Test
    fun conversationSelectionPickerSheet_errorAndEmptyStatesRenderScrollablyWithoutCrash() {
        composeRule.setContent {
            MySmsTheme {
                ConversationSelectionPickerSheet(
                    items = emptyList<String>(),
                    selectedKeys = emptySet(),
                    itemKey = { it },
                    matchesQuery = { _, _ -> true },
                    itemTitle = { it },
                    itemDetail = { it },
                    searchQuery = "",
                    onUpdateSearchQuery = {},
                    onApplySelection = {},
                    onDismiss = {},
                    tags = tags,
                    copy = copy,
                    errorMessage = "Could not load conversation list from local storage.",
                    onRetry = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("n703_picker_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("n703_picker_error").assertIsDisplayed()
        val retryBounds =
            composeRule
                .onNodeWithTag("n703_picker_retry")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Retry button within 320dp (bounds=$retryBounds)", retryBounds.right <= 321.dp)
    }

    @Test
    fun archiveAttachmentImageThumbnailCard_usesMediaOverlayContrastAndWrapsLongFilenameAt320dp200PercentScale() {
        val sampleBitmap = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.WHITE) }
        val longFileName = "encrypted_family_vacation_archive_photo_2026_final_review_copy.jpg"
        var capturedOverlay: MediaOverlayColors? = null

        composeRule.setContent {
            MySmsTheme {
                capturedOverlay = LocalPrivateSmsExtendedColors.current.mediaOverlay
                ArchiveAttachmentImageThumbnailCard(
                    attachment =
                        ArchiveAttachmentMetadata(
                            contentType = "image/jpeg",
                            fileName = longFileName,
                            byteSize = 48_000L,
                            previewMediaKey = "blob-long",
                        ),
                    mediaKey = "blob-long",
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

        val overlay = capturedOverlay
        assertNotNull("Expected LocalPrivateSmsExtendedColors.current.mediaOverlay", overlay)
        val compositeOverWhite = overlay!!.container.compositeOver(Color.White)
        val contrastOverWhite = contrastRatio(overlay.content, compositeOverWhite)
        assertTrue(
            "Expected mediaOverlay contrast >= 4.5:1 over white (got $contrastOverWhite)",
            contrastOverWhite >= 4.5,
        )

        val thumbBounds =
            composeRule
                .onNodeWithTag("archive_viewer_attachment_thumb_blob-long")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected thumbnail within 320dp (bounds=$thumbBounds)", thumbBounds.right <= 321.dp)

        val filenameNode = composeRule.onNodeWithText(longFileName, useUnmergedTree = true).assertIsDisplayed()
        val filenameBounds = filenameNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected filename within thumbnail vertical bounds (text=$filenameBounds, thumb=$thumbBounds)",
            filenameBounds.bottom <= thumbBounds.bottom + 1.dp,
        )
        assertTrue("Expected filename within 320dp (bounds=$filenameBounds)", filenameBounds.right <= 321.dp)

        val layout = extractTextLayout(longFileName)
        assertFalse("Expected unclipped wrapped filename at 200% scale", layout.hasVisualOverflow)
        assertTrue("Expected multi-line wrapped filename at 200% scale (lines=${layout.lineCount})", layout.lineCount > 1)
    }

    @Test
    fun restorePreviewMessageFiltersSection_reflowsHeaderAndClearButtonAt320dp200PercentScale() {
        val preview =
            RestoreArchivePreview(
                smsCount = 6,
                mmsCount = 0,
                attachmentCount = 0,
                conversations =
                    listOf(
                        RestoreConversationSummary(
                            conversationKey = "+15550001111",
                            displayLabel = "Alice Family",
                            messageCount = 4,
                            earliestTimestampEpochMs = 1_765_000_000_000L,
                            latestTimestampEpochMs = 1_765_172_800_000L,
                            latestSnippet = "Dinner tonight?",
                        ),
                    ),
                earliestTimestampEpochMs = 1_765_000_000_000L,
                latestTimestampEpochMs = 1_765_172_800_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                Column {
                    RestorePreviewMessageFiltersSection(
                        preview = preview,
                        selection = preview.defaultSelection().copy(selectedConversationKeys = setOf("+15550001111")),
                        enabled = true,
                        onOpenConversationPicker = {},
                        onOpenDateRangePicker = {},
                        onClearFilters = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val headingBounds =
            composeRule
                .onNodeWithText("Filter messages")
                .assertIsDisplayed()
                .assert(isHeading())
                .getUnclippedBoundsInRoot()
        assertTrue("Expected heading within 320dp (bounds=$headingBounds)", headingBounds.right <= 321.dp)

        val clearBounds =
            composeRule
                .onNodeWithTag("restore_preview_clear_filters_btn")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Expected Clear filters button within 320dp (bounds=$clearBounds)", clearBounds.right <= 321.dp)
    }

    @Test
    fun restoreConversationPickerSheet_wrapsLongTitleAndDetailWithoutOverflowAt320dp200PercentScale() {
        val longTitle = "Extremely Long Family Group Conversation Title For Encrypted Archive Restore"
        val longSnippet = "Latest message snippet that must wrap completely without ellipsis at 200 percent font scale"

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

        val itemNode =
            composeRule
                .onNodeWithTag("restore_conversation_item_+15550001111")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        assertEquals(
            Role.Checkbox,
            itemNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role),
        )
        val itemBounds = itemNode.getUnclippedBoundsInRoot()
        assertTrue("Expected picker row within 320dp (bounds=$itemBounds)", itemBounds.right <= 321.dp)

        val titleLayout = extractTextLayout(longTitle)
        assertFalse("Expected unclipped conversation title at 200% scale", titleLayout.hasVisualOverflow)
        assertTrue("Expected multi-line conversation title (lines=${titleLayout.lineCount})", titleLayout.lineCount > 1)

        val detailLayout = extractTextLayout(longSnippet, substring = true)
        assertFalse("Expected unclipped conversation detail at 200% scale", detailLayout.hasVisualOverflow)
        assertTrue("Expected multi-line conversation detail (lines=${detailLayout.lineCount})", detailLayout.lineCount > 1)
    }

    @Test
    fun backupSettingsScreen_topBarThreadReader_wrapsLongTitleAndSubtitleAt320dp200PercentScale() {
        val longThreadTitle = "Extremely Long Archived Thread Reader Conversation Name That Must Wrap"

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
                                    threadTotalMessageCount = 1_234_567_890,
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val titleNode = composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE, useUnmergedTree = true).assertIsDisplayed()
        val titleBounds = titleNode.getUnclippedBoundsInRoot()
        assertTrue("Expected top bar title within 320dp (bounds=$titleBounds)", titleBounds.right <= 321.dp)
        val titleLayout = extractTextLayoutByTag(BackupHubTestTags.TOP_BAR_TITLE)
        assertFalse("Expected unclipped thread reader title at 200% scale", titleLayout.hasVisualOverflow)
        assertTrue("Expected wrapped thread reader title (lines=${titleLayout.lineCount})", titleLayout.lineCount > 1)

        val subtitleNode = composeRule.onNodeWithText("1234567890", substring = true, useUnmergedTree = true).assertIsDisplayed()
        val subtitleBounds = subtitleNode.getUnclippedBoundsInRoot()
        assertTrue("Expected top bar subtitle within 320dp (bounds=$subtitleBounds)", subtitleBounds.right <= 321.dp)
        val subtitleLayout = extractTextLayout("1234567890", substring = true)
        assertEquals(Int.MAX_VALUE, subtitleLayout.layoutInput.maxLines)
        assertEquals(TextOverflow.Clip, subtitleLayout.layoutInput.overflow)
        assertFalse("Expected thread reader subtitle not to overflow height", subtitleLayout.didOverflowHeight)
        assertFalse("Expected thread reader subtitle not to be ellipsized", subtitleLayout.isLineEllipsized(0))
    }

    @Test
    fun backupTopBar_wrapsLongSubtitleWithoutOverflowAt320dp200PercentScale() {
        val longSubtitle = "Encrypted backup archive thread containing 1,250 archived SMS and MMS messages"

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

        val subtitleBounds =
            composeRule
                .onNodeWithText(longSubtitle, useUnmergedTree = true)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected top bar subtitle within 320dp (bounds=$subtitleBounds)", subtitleBounds.right <= 321.dp)

        val subtitleLayout = extractTextLayout(longSubtitle)
        assertEquals(Int.MAX_VALUE, subtitleLayout.layoutInput.maxLines)
        assertEquals(TextOverflow.Clip, subtitleLayout.layoutInput.overflow)
        assertFalse("Expected unclipped wrapped top bar subtitle at 200% scale", subtitleLayout.hasVisualOverflow)
        assertTrue("Expected multi-line wrapped top bar subtitle (lines=${subtitleLayout.lineCount})", subtitleLayout.lineCount > 1)
    }

    @Test
    fun backupSettingsScreen_primarySafCardAndRunHistoryRow_reflowAt320dp200PercentScale() {
        val baseState = BackupSettingsTestFixtures.previewMockupState()
        val historyEntry =
            BackupRunHistoryEntry(
                timestampEpochMs = 1_765_172_800_000L,
                trigger = BackupRunTrigger.SCHEDULED,
                destination = BackupRunDestination.SAF_AND_DRIVE,
                outcome = BackupRunOutcome.PARTIAL,
                archiveSizeBytes = 2_048_000L,
                messageCount = 1_250,
                failureCategory = null,
            )

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = baseState.copy(recentBackupRuns = listOf(historyEntry)),
                )
            }
        }
        composeRule.waitForIdle()

        val changeFolderBounds =
            composeRule
                .onNodeWithTag("change_saf_folder_btn")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Change folder button within 320dp (bounds=$changeFolderBounds)",
            changeFolderBounds.right <= 321.dp,
        )

        composeRule
            .onNodeWithTag("recent_backup_history_toggle")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        val historyRowBounds =
            composeRule
                .onNodeWithTag("backup_history_row_0")
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected backup history row within 320dp (bounds=$historyRowBounds)",
            historyRowBounds.right <= 321.dp,
        )
        val outcomeBounds =
            composeRule
                .onNodeWithText("Partial", useUnmergedTree = true)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Expected outcome label within 320dp (bounds=$outcomeBounds)", outcomeBounds.right <= 321.dp)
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

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = foreground.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
