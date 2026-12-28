package com.mysmsapp.privatesms.feature.inbox

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ThreadGallerySearchAndFiltersTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun filterHelpers_mediaFiltersBySubtypeFilenameCaptionAndPreservesSortWithoutMutation() {
        val content = sampleGalleryContent()
        val originalMediaOrder = content.media.map { it.part.partId }

        val photosOnly =
            ThreadGalleryFilterHelpers.filterMediaItems(
                items = content.media,
                query = "",
                filter = ThreadGalleryMediaFilter.PHOTOS,
            )
        assertEquals(listOf(3L, 1L), photosOnly.map { it.part.partId })

        val videosOnly =
            ThreadGalleryFilterHelpers.filterMediaItems(
                items = content.media,
                query = "",
                filter = ThreadGalleryMediaFilter.VIDEOS,
            )
        assertEquals(listOf(2L), videosOnly.map { it.part.partId })

        val byFilename =
            ThreadGalleryFilterHelpers.filterMediaItems(
                items = content.media,
                query = "  RECEIPT ",
                filter = ThreadGalleryMediaFilter.ALL,
            )
        assertEquals(listOf(3L), byFilename.map { it.part.partId })

        val byCaption =
            ThreadGalleryFilterHelpers.filterMediaItems(
                items = content.media,
                query = "SUNSET",
                filter = ThreadGalleryMediaFilter.PHOTOS,
            )
        assertEquals(listOf(1L), byCaption.map { it.part.partId })

        val sortedNewestPhotos =
            ThreadGalleryStorageHelpers.sortMediaItems(
                items = photosOnly,
                sortOrder = ThreadGallerySortOrder.NEWEST_FIRST,
            )
        assertEquals(listOf(3L, 1L), sortedNewestPhotos.map { it.part.partId })

        val sortedLargestPhotos =
            ThreadGalleryStorageHelpers.sortMediaItems(
                items = photosOnly,
                sortOrder = ThreadGallerySortOrder.LARGEST_FIRST,
            )
        assertEquals(listOf(3L, 1L), sortedLargestPhotos.map { it.part.partId })
        assertEquals(originalMediaOrder, content.media.map { it.part.partId })
    }

    @Test
    fun filterHelpers_filesMatchSubtypesAndCaseInsensitiveQueries() {
        val content = sampleGalleryContent()

        assertEquals(
            listOf(10L, 11L),
            ThreadGalleryFilterHelpers
                .filterFileItems(content.files, "", ThreadGalleryFileFilter.DOCUMENTS)
                .map { it.part.partId },
        )
        assertEquals(
            listOf(12L),
            ThreadGalleryFilterHelpers
                .filterFileItems(content.files, "", ThreadGalleryFileFilter.AUDIO)
                .map { it.part.partId },
        )
        assertEquals(
            listOf(13L),
            ThreadGalleryFilterHelpers
                .filterFileItems(content.files, "", ThreadGalleryFileFilter.OTHER)
                .map { it.part.partId },
        )
        assertEquals(
            listOf(10L),
            ThreadGalleryFilterHelpers
                .filterFileItems(content.files, "pdf", ThreadGalleryFileFilter.ALL)
                .map { it.part.partId },
        )
        assertEquals(
            listOf(11L),
            ThreadGalleryFilterHelpers
                .filterFileItems(content.files, "BUDGET", ThreadGalleryFileFilter.DOCUMENTS)
                .map { it.part.partId },
        )
    }

    @Test
    fun filterHelpers_linksAndStarredMatchSubtypesAndCaseInsensitiveQueries() {
        val content = sampleGalleryContent()

        assertEquals(
            listOf("l1"),
            ThreadGalleryFilterHelpers
                .filterLinkItems(content.links, "", ThreadGalleryLinkFilter.STANDARD)
                .map { it.messageId },
        )
        assertEquals(
            listOf("l2"),
            ThreadGalleryFilterHelpers
                .filterLinkItems(content.links, "", ThreadGalleryLinkFilter.FLAGGED)
                .map { it.messageId },
        )
        assertEquals(
            listOf("l2"),
            ThreadGalleryFilterHelpers
                .filterLinkItems(content.links, "VERIFY-NOW", ThreadGalleryLinkFilter.ALL)
                .map { it.messageId },
        )

        assertEquals(
            listOf("s1"),
            ThreadGalleryFilterHelpers
                .filterStarredItems(content.starred, "", ThreadGalleryStarredFilter.SENT)
                .map { it.messageId },
        )
        assertEquals(
            listOf("s2"),
            ThreadGalleryFilterHelpers
                .filterStarredItems(content.starred, "", ThreadGalleryStarredFilter.RECEIVED)
                .map { it.messageId },
        )
        assertEquals(
            listOf("s2"),
            ThreadGalleryFilterHelpers
                .filterStarredItems(content.starred, "PRIYA", ThreadGalleryStarredFilter.ALL)
                .map { it.messageId },
        )
        assertEquals(
            listOf("s1"),
            ThreadGalleryFilterHelpers
                .filterStarredItems(content.starred, "FLIGHT", ThreadGalleryStarredFilter.ALL)
                .map { it.messageId },
        )
    }

    @Test
    fun extractor_populatesMediaCaptionFromMessageBody() {
        val partWithCaption = ThreadMmsPart(101L, Uri.parse("content://mms/part/101"), "image/jpeg", "pic.jpg")
        val partBlankBody = ThreadMmsPart(102L, Uri.parse("content://mms/part/102"), "image/png", "blank.png")
        val records =
            listOf(
                ThreadSmsRecord(
                    providerId = 1L,
                    threadId = 42L,
                    address = "+15550001111",
                    body = "  Beach sunset photo  ",
                    timestampEpochMs = 2_000L,
                    smsType = 1,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    mmsParts = listOf(partWithCaption),
                ),
                ThreadSmsRecord(
                    providerId = 2L,
                    threadId = 42L,
                    address = "+15550001111",
                    body = "   ",
                    timestampEpochMs = 1_000L,
                    smsType = 2,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    mmsParts = listOf(partBlankBody),
                ),
            )

        val extracted =
            ThreadGalleryExtractor.extractFromRecords(
                records = records,
                isSavedContact = true,
                hasPhishingBanner = false,
            )

        assertEquals(2, extracted.media.size)
        assertEquals("Beach sunset photo", extracted.media[0].caption)
        assertNull(extracted.media[1].caption)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun searchBar_expandsFiltersLiveAnnouncesCountAndClosesOnBackBeforeDismissingDialog() {
        var dismissedCount = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Priya",
                    content = sampleGalleryContent(),
                    isLoading = false,
                    initialTab = ThreadGalleryTab.FILES,
                    onDismiss = { dismissedCount += 1 },
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("thread_gallery_search_toggle")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("thread_gallery_search_field").assertIsDisplayed().performTextInput("receipt")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("receipt_2026.pdf", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("voice_memo.mp3", useUnmergedTree = true).assertDoesNotExist()
        composeRule
            .onNodeWithTag("thread_gallery_filter_count")
            .assertIsDisplayed()
            .assertTextContains("Showing 1 of 4 items")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag("thread_gallery_search_clear").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("voice_memo.mp3", useUnmergedTree = true).assertIsDisplayed()

        // First Back closes search without dismissing the dialog.
        composeRule.onNodeWithTag("thread_gallery_dialog").performKeyInput {
            keyDown(Key.Back)
            keyUp(Key.Back)
        }
        composeRule.waitForIdle()
        assertEquals(0, dismissedCount)
        composeRule.onNodeWithTag("thread_gallery_search_field").assertDoesNotExist()

        // Second Back dismisses the gallery dialog.
        composeRule.onNodeWithTag("thread_gallery_dialog").performKeyInput {
            keyDown(Key.Back)
            keyUp(Key.Back)
        }
        composeRule.waitForIdle()
        assertEquals(1, dismissedCount)
    }

    @Test
    fun mediaSubtypeChipAndSearch_mapsPhotoClickToFilteredIndexAndScopesSelectAll() {
        var openedPhotoParts: List<ThreadMmsPart> = emptyList()
        var openedPhotoIndex = -1
        var exportedParts: List<ThreadMmsPart> = emptyList()

        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Priya",
                    content = sampleGalleryContent(),
                    isLoading = false,
                    initialTab = ThreadGalleryTab.MEDIA,
                    onDismiss = {},
                    onOpenPhoto = { parts, idx ->
                        openedPhotoParts = parts
                        openedPhotoIndex = idx
                    },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                    onBatchExportParts = { parts ->
                        exportedParts = parts
                        MmsMediaBatchSaveResult(savedCount = parts.size, failedCount = 0)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Isolate Photos chip (>= 48dp touch target) -> hides clip.mp4, leaves 2 photos.
        composeRule
            .onNodeWithTag("thread_gallery_filter_media_photos")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("thread_gallery_media_item_0").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_media_item_1").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_media_item_2").assertDoesNotExist()

        // Tap the second visible photo -> opens viewer with filtered photo list at index 1.
        composeRule.onNodeWithTag("thread_gallery_media_item_1").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(3L, 1L), openedPhotoParts.map { it.partId })
        assertEquals(1, openedPhotoIndex)

        // Enter selection mode, tap Select all, export -> exports ONLY the 2 visible photos, never the video.
        composeRule.onNodeWithTag("thread_gallery_enter_selection").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_select_all").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_bulk_export").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(1L, 3L), exportedParts.map { it.partId }.toSet())
        assertFalse(exportedParts.any { it.partId == 2L })
    }

    @Test
    fun subtypeChips_filterFilesLinksAndStarredTabsAndClearFiltersRecoversEmptyState() {
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Priya",
                    content = sampleGalleryContent(),
                    isLoading = false,
                    initialTab = ThreadGalleryTab.LINKS,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Links tab: Flagged chip shows only flagged link.
        composeRule.onNodeWithTag("thread_gallery_filter_links_flagged").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("verify-now.example/login", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("docs.example.com/guide", useUnmergedTree = true).assertDoesNotExist()

        // Search query that matches nothing renders accessible empty filter state with Clear filters button.
        composeRule.onNodeWithTag("thread_gallery_search_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_search_field").performTextInput("zzzz-no-match")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("thread_gallery_empty_filtered").assertIsDisplayed()
        composeRule
            .onNodeWithTag("thread_gallery_clear_filters")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Clearing filters restores both links.
        composeRule.onNodeWithText("docs.example.com/guide", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("verify-now.example/login", useUnmergedTree = true).assertIsDisplayed()

        // Switch to Starred tab and filter by Sent.
        composeRule.onNodeWithTag("thread_gallery_tab_starred").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_filter_starred_sent").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Flight confirmation ABC123", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Meet at gate 4", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun searchOnLinksAndStarred_skipsHiddenMediaAndFileFilteringAndPreservesLiveCounts() {
        val media = CountingList(sampleMediaItems())
        val files = CountingList(sampleFileItems())
        setGalleryContent(content = sampleGalleryContent(media = media, files = files), initialTab = ThreadGalleryTab.LINKS)
        media.resetReads()
        files.resetReads()

        composeRule.onNodeWithTag("thread_gallery_search_toggle").performClick()
        composeRule.waitForIdle()
        listOf("d", "o", "c", "s").forEach { ch ->
            composeRule.onNodeWithTag("thread_gallery_search_field").performTextInput(ch)
            composeRule.waitForIdle()
        }

        assertEquals(0, media.elementReads)
        assertEquals(0, files.elementReads)
        composeRule.onNodeWithText("docs.example.com/guide", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("verify-now.example/login", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("thread_gallery_filter_count").assertTextContains("Showing 1 of 2 items")

        composeRule.onNodeWithTag("thread_gallery_search_clear").performClick()
        composeRule.onNodeWithTag("thread_gallery_tab_starred").performClick()
        composeRule.waitForIdle()
        media.resetReads()
        files.resetReads()

        composeRule.onNodeWithTag("thread_gallery_search_field").performTextInput("flight")
        composeRule.waitForIdle()

        assertEquals(0, media.elementReads)
        assertEquals(0, files.elementReads)
        composeRule.onNodeWithText("Flight confirmation ABC123", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_filter_count").assertTextContains("Showing 1 of 2 items")
    }

    @Test
    fun searchOnMedia_skipsHiddenFilesAndDefersPhotoViewerListUntilClick() {
        val media = CountingList(sampleMediaItems())
        val files = CountingList(sampleFileItems())
        var openedPhotoParts: List<ThreadMmsPart> = emptyList()
        var openedPhotoIndex = -1

        setGalleryContent(
            content = sampleGalleryContent(media = media, files = files),
            initialTab = ThreadGalleryTab.MEDIA,
            onOpenPhoto = { parts, idx ->
                openedPhotoParts = parts
                openedPhotoIndex = idx
            },
        )
        files.resetReads()

        composeRule.onNodeWithTag("thread_gallery_search_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_search_field").performTextInput("receipt")
        composeRule.waitForIdle()

        assertEquals(0, files.elementReads)
        composeRule.onNodeWithTag("thread_gallery_filter_count").assertTextContains("Showing 1 of 3 items")

        composeRule.onNodeWithTag("thread_gallery_media_item_0").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(3L), openedPhotoParts.map { it.partId })
        assertEquals(0, openedPhotoIndex)
    }

    @Test
    fun crossTabSelection_preservesMatchingSelectionsAndPrunesFilteredOutItems() {
        var exportedParts: List<ThreadMmsPart> = emptyList()

        setGalleryContent(
            content = sampleGalleryContent(),
            initialTab = ThreadGalleryTab.MEDIA,
            onBatchExportParts = { parts ->
                exportedParts = parts
                MmsMediaBatchSaveResult(savedCount = parts.size, failedCount = 0)
            },
        )

        // Select receipt_scan.jpg (3L) on Media, switch to Files, select receipt_2026.pdf (10L) and voice_memo.mp3 (12L).
        composeRule.onNodeWithTag("thread_gallery_enter_selection").performClick()
        composeRule.onNodeWithTag("thread_gallery_media_item_0").performClick()
        composeRule.onNodeWithTag("thread_gallery_tab_files").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_file_item_0").performClick()
        composeRule.onNodeWithTag("thread_gallery_file_item_2").performClick()
        composeRule.waitForIdle()

        // Filter Files to Documents while in selection mode: retains Media 3L + Document 10L, prunes Audio 12L.
        composeRule.onNodeWithTag("thread_gallery_filter_files_documents").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("thread_gallery_bulk_export").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(3L, 10L), exportedParts.map { it.partId }.toSet())
    }

    @Test
    fun largeDatasetUnderLargestFirst_typingOnLinksAvoidsHiddenAttachmentSorts() {
        val largeMedia = CountingList(largeMediaItems(count = 2_000))
        val largeFiles = CountingList(largeFileItems(count = 2_000))
        val content =
            ThreadGalleryContent(
                media = largeMedia,
                files = largeFiles,
                links = sampleLinkItems(),
                starred = sampleStarredItems(),
                storageSummary = ThreadGalleryStorageHelpers.computeStorageSummary(largeMedia, largeFiles),
            )

        setGalleryContent(content = content, initialTab = ThreadGalleryTab.MEDIA)

        // Switch sort to LARGEST_FIRST on Media, then navigate to Links and type search keystrokes.
        composeRule.onNodeWithTag("thread_gallery_sort_toggle").performClick()
        composeRule.onNodeWithTag("thread_gallery_tab_links").performClick()
        composeRule.waitForIdle()
        largeMedia.resetReads()
        largeFiles.resetReads()

        composeRule.onNodeWithTag("thread_gallery_search_toggle").performClick()
        composeRule.waitForIdle()
        val scopedStartNs = System.nanoTime()
        listOf("d", "o", "c", "s").forEach { ch ->
            composeRule.onNodeWithTag("thread_gallery_search_field").performTextInput(ch)
            composeRule.waitForIdle()
        }
        val scopedElapsedNs = System.nanoTime() - scopedStartNs

        assertEquals(0, largeMedia.elementReads)
        assertEquals(0, largeFiles.elementReads)
        assertTrue(scopedElapsedNs >= 0L)
        composeRule.onNodeWithText("docs.example.com/guide", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_filter_count").assertTextContains("Showing 1 of 2 items")

        // Verify the avoided baseline work would have scanned and sorted all 2,000 media + 2,000 files.
        ThreadGalleryStorageHelpers.sortMediaItems(
            ThreadGalleryFilterHelpers.filterMediaItems(largeMedia, "docs", ThreadGalleryMediaFilter.ALL),
            ThreadGallerySortOrder.LARGEST_FIRST,
        )
        ThreadGalleryStorageHelpers.sortFileItems(
            ThreadGalleryFilterHelpers.filterFileItems(largeFiles, "docs", ThreadGalleryFileFilter.ALL),
            ThreadGallerySortOrder.LARGEST_FIRST,
        )
        assertTrue(largeMedia.elementReads >= 2_000)
        assertTrue(largeFiles.elementReads >= 2_000)
    }

    private fun setGalleryContent(
        content: ThreadGalleryContent,
        initialTab: ThreadGalleryTab,
        onOpenPhoto: (List<ThreadMmsPart>, Int) -> Unit = { _, _ -> },
        onBatchExportParts: (suspend (List<ThreadMmsPart>) -> MmsMediaBatchSaveResult)? = null,
    ) {
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Priya",
                    content = content,
                    isLoading = false,
                    initialTab = initialTab,
                    onDismiss = {},
                    onOpenPhoto = onOpenPhoto,
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                    onBatchExportParts = onBatchExportParts,
                )
            }
        }
        composeRule.waitForIdle()
    }
}

private fun sampleGalleryContent(
    media: List<ThreadGalleryMediaItem> = sampleMediaItems(),
    files: List<ThreadGalleryFileItem> = sampleFileItems(),
): ThreadGalleryContent =
    ThreadGalleryContent(
        media = media,
        files = files,
        links = sampleLinkItems(),
        starred = sampleStarredItems(),
    )

private fun largeMediaItems(count: Int): List<ThreadGalleryMediaItem> =
    List(count) { idx ->
        val partId = 10_000L + idx
        val isVideo = idx % 5 == 0
        val ext = if (isVideo) "mp4" else "jpg"
        val mime = if (isVideo) "video/mp4" else "image/jpeg"
        ThreadGalleryMediaItem(
            messageId = "lm$idx",
            part = ThreadMmsPart(partId, Uri.parse("content://mms/part/$partId"), mime, "media_$idx.$ext"),
            timestampEpochMs = 1_000_000L - idx,
            isVideo = isVideo,
            sizeBytes = ((idx * 7919) % 5_000_000 + 1_024).toLong(),
            caption = "Caption $idx",
        )
    }

private fun largeFileItems(count: Int): List<ThreadGalleryFileItem> =
    List(count) { idx ->
        val partId = 20_000L + idx
        val name = "doc_$idx.pdf"
        ThreadGalleryFileItem(
            messageId = "lf$idx",
            part = ThreadMmsPart(partId, Uri.parse("content://mms/part/$partId"), "application/pdf", name),
            timestampEpochMs = 1_000_000L - idx,
            displayName = name,
            typeLabel = "PDF",
            sizeBytes = ((idx * 6271) % 3_000_000 + 512).toLong(),
        )
    }

private class CountingList<T>(
    private val delegate: List<T>,
) : AbstractList<T>() {
    var elementReads: Int = 0
        private set

    override val size: Int
        get() = delegate.size

    override fun get(index: Int): T {
        elementReads += 1
        return delegate[index]
    }

    fun resetReads() {
        elementReads = 0
    }
}

private fun sampleMediaItems(): List<ThreadGalleryMediaItem> {
    val photo1 = ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "image/jpeg", "beach.jpg")
    val video1 = ThreadMmsPart(2L, Uri.parse("content://mms/part/2"), "video/mp4", "clip.mp4")
    val photo2 = ThreadMmsPart(3L, Uri.parse("content://mms/part/3"), "image/jpeg", "receipt_scan.jpg")
    return listOf(
        ThreadGalleryMediaItem(
            messageId = "m3",
            part = photo2,
            timestampEpochMs = 3_000L,
            isVideo = false,
            sizeBytes = 500_000L,
            caption = "Grocery receipt",
        ),
        ThreadGalleryMediaItem(
            messageId = "m2",
            part = video1,
            timestampEpochMs = 2_000L,
            isVideo = true,
            sizeBytes = 2_000_000L,
            caption = "Concert clip",
        ),
        ThreadGalleryMediaItem(
            messageId = "m1",
            part = photo1,
            timestampEpochMs = 1_000L,
            isVideo = false,
            sizeBytes = 250_000L,
            caption = "Evening sunset",
        ),
    )
}

private fun sampleFileItems(): List<ThreadGalleryFileItem> {
    val pdfFile = ThreadMmsPart(10L, Uri.parse("content://mms/part/10"), "application/pdf", "receipt_2026.pdf")
    val docFile =
        ThreadMmsPart(
            11L,
            Uri.parse("content://mms/part/11"),
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "budget_plan.docx",
        )
    val audioFile = ThreadMmsPart(12L, Uri.parse("content://mms/part/12"), "audio/mpeg", "voice_memo.mp3")
    val vcardFile = ThreadMmsPart(13L, Uri.parse("content://mms/part/13"), "text/x-vcard", "priya.vcf")
    return listOf(
        ThreadGalleryFileItem("f1", pdfFile, 4_000L, "receipt_2026.pdf", "PDF", sizeBytes = 120_000L),
        ThreadGalleryFileItem("f2", docFile, 3_000L, "budget_plan.docx", "File", sizeBytes = 80_000L),
        ThreadGalleryFileItem("f3", audioFile, 2_000L, "voice_memo.mp3", "Audio", sizeBytes = 300_000L),
        ThreadGalleryFileItem("f4", vcardFile, 1_000L, "priya.vcf", "Contact card", sizeBytes = 4_000L),
    )
}

private fun sampleLinkItems(): List<ThreadGalleryLinkItem> =
    listOf(
        ThreadGalleryLinkItem(
            messageId = "l1",
            rawUrl = "https://docs.example.com/guide",
            normalizedUrl = "https://docs.example.com/guide",
            displayUrl = "docs.example.com/guide",
            timestampEpochMs = 2_000L,
            isOtpMessage = false,
            requiresConfirmation = false,
        ),
        ThreadGalleryLinkItem(
            messageId = "l2",
            rawUrl = "http://verify-now.example/login?ref=1",
            normalizedUrl = "http://verify-now.example/login?ref=1",
            displayUrl = "verify-now.example/login",
            timestampEpochMs = 1_000L,
            isOtpMessage = true,
            requiresConfirmation = true,
        ),
    )

private fun sampleStarredItems(): List<ThreadGalleryStarredItem> =
    listOf(
        ThreadGalleryStarredItem(
            messageId = "s1",
            body = "Flight confirmation ABC123",
            senderLabel = "You",
            timestampEpochMs = 2_000L,
            isOutbound = true,
        ),
        ThreadGalleryStarredItem(
            messageId = "s2",
            body = "Meet at gate 4",
            senderLabel = "Priya",
            timestampEpochMs = 1_000L,
            isOutbound = false,
        ),
    )
