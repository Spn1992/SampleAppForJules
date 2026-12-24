package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN417InboxSelectionIsolationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        onThreadGalleryMediaTileComposedForTest = null
        onThreadGalleryFileCardComposedForTest = null
        onAllMessagesCardComposedForTest = null
    }

    @Test
    fun threadGalleryMediaTab_togglingOneTileRecomposesOnlyToggledTile() {
        val uri1 = "content://mms/part/11"
        val uri2 = "content://mms/part/12"
        val uri3 = "content://mms/part/13"
        val content = sampleMediaGalleryContent(uri1, uri2, uri3)
        val tileCompositions = ConcurrentHashMap<String, AtomicInteger>()
        onThreadGalleryMediaTileComposedForTest = { uriKey ->
            tileCompositions.computeIfAbsent(uriKey) { AtomicInteger(0) }.incrementAndGet()
        }

        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = content,
                    isLoading = false,
                    initialTab = ThreadGalleryTab.MEDIA,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Long-press tile 0 to enter selection mode
        composeRule.onNodeWithTag("thread_gallery_media_item_0").performTouchInput { longClick() }
        composeRule.waitForIdle()

        val before1 = tileCompositions[uri1]?.get() ?: 0
        val before2 = tileCompositions[uri2]?.get() ?: 0
        val before3 = tileCompositions[uri3]?.get() ?: 0

        // Select tile 1
        composeRule.onNodeWithTag("thread_gallery_media_item_1").performClick()
        composeRule.waitForIdle()

        assertEquals("Already-selected media tile 0 must skip", before1, tileCompositions[uri1]?.get() ?: 0)
        assertEquals("Toggled media tile 1 must recompose once", before2 + 1, tileCompositions[uri2]?.get() ?: 0)
        assertEquals("Unselected media tile 2 must skip", before3, tileCompositions[uri3]?.get() ?: 0)

        // Deselect tile 1
        composeRule.onNodeWithTag("thread_gallery_media_item_1").performClick()
        composeRule.waitForIdle()

        assertEquals("Media tile 0 must skip on deselect", before1, tileCompositions[uri1]?.get() ?: 0)
        assertEquals("Deselected media tile 1 must recompose once", before2 + 2, tileCompositions[uri2]?.get() ?: 0)
        assertEquals("Unselected media tile 2 must skip on deselect", before3, tileCompositions[uri3]?.get() ?: 0)
    }

    @Test
    fun threadGalleryFilesTab_togglingOneCardRecomposesOnlyToggledCard() {
        val uri1 = "content://mms/part/21"
        val uri2 = "content://mms/part/22"
        val uri3 = "content://mms/part/23"
        val content = sampleFilesGalleryContent(uri1, uri2, uri3)
        val fileCompositions = ConcurrentHashMap<String, AtomicInteger>()
        onThreadGalleryFileCardComposedForTest = { uriKey ->
            fileCompositions.computeIfAbsent(uriKey) { AtomicInteger(0) }.incrementAndGet()
        }

        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = content,
                    isLoading = false,
                    initialTab = ThreadGalleryTab.FILES,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Enter selection mode via top bar action
        composeRule.onNodeWithTag("thread_gallery_enter_selection").performClick()
        composeRule.waitForIdle()

        // Select first file
        composeRule.onNodeWithTag("thread_gallery_file_item_0").performClick()
        composeRule.waitForIdle()

        val before1 = fileCompositions[uri1]?.get() ?: 0
        val before2 = fileCompositions[uri2]?.get() ?: 0
        val before3 = fileCompositions[uri3]?.get() ?: 0

        // Select second file
        composeRule.onNodeWithTag("thread_gallery_file_item_1").performClick()
        composeRule.waitForIdle()

        assertEquals("Already-selected file card 0 must skip", before1, fileCompositions[uri1]?.get() ?: 0)
        assertEquals("Toggled file card 1 must recompose once", before2 + 1, fileCompositions[uri2]?.get() ?: 0)
        assertEquals("Unselected file card 2 must skip", before3, fileCompositions[uri3]?.get() ?: 0)

        // Deselect second file
        composeRule.onNodeWithTag("thread_gallery_file_item_1").performClick()
        composeRule.waitForIdle()

        assertEquals("File card 0 must skip on deselect", before1, fileCompositions[uri1]?.get() ?: 0)
        assertEquals("Deselected file card 1 must recompose once", before2 + 2, fileCompositions[uri2]?.get() ?: 0)
        assertEquals("Unselected file card 2 must skip on deselect", before3, fileCompositions[uri3]?.get() ?: 0)
    }

    @Test
    fun allMessagesScreen_togglingOneRowRecomposesOnlyToggledRow() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-1",
                    senderAddress = "AD-SPAM-1",
                    body = "Promo 1",
                    timestampEpochMillis = 1_710_000_003_000L,
                    category = "Spam",
                ),
                PassbookSmsRecord(
                    smsId = "sms-2",
                    senderAddress = "AD-SPAM-2",
                    body = "Promo 2",
                    timestampEpochMillis = 1_710_000_002_000L,
                    category = "Spam",
                ),
                PassbookSmsRecord(
                    smsId = "sms-3",
                    senderAddress = "AD-SPAM-3",
                    body = "Promo 3",
                    timestampEpochMillis = 1_710_000_001_000L,
                    category = "Spam",
                ),
            )
        val rowCompositions = ConcurrentHashMap<String, AtomicInteger>()
        onAllMessagesCardComposedForTest = { smsId ->
            rowCompositions.computeIfAbsent(smsId) { AtomicInteger(0) }.incrementAndGet()
        }

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = messages,
                    highlightedSmsId = null,
                )
            }
        }
        composeRule.waitForIdle()

        // Enter selection mode
        composeRule.onNodeWithTag("spam_cleanup_select_btn").performClick()
        composeRule.waitForIdle()

        // Select sms-1
        composeRule.onNodeWithTag("all_messages_card_sms-1").performClick()
        composeRule.waitForIdle()

        val before1 = rowCompositions["sms-1"]?.get() ?: 0
        val before2 = rowCompositions["sms-2"]?.get() ?: 0
        val before3 = rowCompositions["sms-3"]?.get() ?: 0

        // Select sms-2
        composeRule.onNodeWithTag("all_messages_card_sms-2").performClick()
        composeRule.waitForIdle()

        assertEquals("Already-selected row sms-1 must skip", before1, rowCompositions["sms-1"]?.get() ?: 0)
        assertEquals("Toggled row sms-2 must recompose once", before2 + 1, rowCompositions["sms-2"]?.get() ?: 0)
        assertEquals("Unselected row sms-3 must skip", before3, rowCompositions["sms-3"]?.get() ?: 0)

        // Deselect sms-2
        composeRule.onNodeWithTag("all_messages_card_sms-2").performClick()
        composeRule.waitForIdle()

        assertEquals("Row sms-1 must skip on deselect", before1, rowCompositions["sms-1"]?.get() ?: 0)
        assertEquals("Deselected row sms-2 must recompose once", before2 + 2, rowCompositions["sms-2"]?.get() ?: 0)
        assertEquals("Unselected row sms-3 must skip on deselect", before3, rowCompositions["sms-3"]?.get() ?: 0)
    }

    private fun sampleMediaGalleryContent(
        uri1: String,
        uri2: String,
        uri3: String,
    ): ThreadGalleryContent =
        ThreadGalleryContent(
            media =
                listOf(
                    ThreadGalleryMediaItem(
                        messageId = "mms:11",
                        part = ThreadMmsPart(11L, Uri.parse(uri1), "image/jpeg", "one.jpg"),
                        timestampEpochMs = 1_760_000_003_000L,
                        isVideo = false,
                        sizeBytes = 100_000L,
                    ),
                    ThreadGalleryMediaItem(
                        messageId = "mms:12",
                        part = ThreadMmsPart(12L, Uri.parse(uri2), "image/jpeg", "two.jpg"),
                        timestampEpochMs = 1_760_000_002_000L,
                        isVideo = false,
                        sizeBytes = 200_000L,
                    ),
                    ThreadGalleryMediaItem(
                        messageId = "mms:13",
                        part = ThreadMmsPart(13L, Uri.parse(uri3), "image/jpeg", "three.jpg"),
                        timestampEpochMs = 1_760_000_001_000L,
                        isVideo = false,
                        sizeBytes = 300_000L,
                    ),
                ),
        )

    private fun sampleFilesGalleryContent(
        uri1: String,
        uri2: String,
        uri3: String,
    ): ThreadGalleryContent =
        ThreadGalleryContent(
            files =
                listOf(
                    ThreadGalleryFileItem(
                        messageId = "mms:21",
                        part = ThreadMmsPart(21L, Uri.parse(uri1), "application/pdf", "invoice1.pdf"),
                        displayName = "invoice1.pdf",
                        typeLabel = "PDF",
                        timestampEpochMs = 1_760_000_003_000L,
                        sizeBytes = 10_000L,
                    ),
                    ThreadGalleryFileItem(
                        messageId = "mms:22",
                        part = ThreadMmsPart(22L, Uri.parse(uri2), "application/pdf", "invoice2.pdf"),
                        displayName = "invoice2.pdf",
                        typeLabel = "PDF",
                        timestampEpochMs = 1_760_000_002_000L,
                        sizeBytes = 20_000L,
                    ),
                    ThreadGalleryFileItem(
                        messageId = "mms:23",
                        part = ThreadMmsPart(23L, Uri.parse(uri3), "application/pdf", "invoice3.pdf"),
                        displayName = "invoice3.pdf",
                        typeLabel = "PDF",
                        timestampEpochMs = 1_760_000_001_000L,
                        sizeBytes = 30_000L,
                    ),
                ),
        )
}
