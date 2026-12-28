package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.clearSampledLocalImageCache
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ThreadGalleryContextualLabelsSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        clearSampledLocalImageCache()
    }

    @Test
    fun threadGalleryMediaTab_exposesMediaTypeLabelsAndContextualShowInChatLabels() {
        clearSampledLocalImageCache()
        val content = sampleMediaGalleryContentWithLoadedPhotos()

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

        assertMediaTileSemantics(0, "trip.mp4", "Open video", "Show trip.mp4 in chat")
        assertMediaTileSemantics(1, "Video attachment", "Open video", "Show Video attachment in chat")
        assertMediaTileSemantics(2, "Shared photo", "Open photo", "Show Shared photo in chat")
        assertMediaTileSemantics(3, "receipt.jpg", "Open photo", "Show receipt.jpg in chat")
        assertMediaTileSemantics(4, "Shared photo", "Open photo", "Show Shared photo in chat")
    }

    @Test
    fun threadGalleryStarredTab_contextualizesUnstarLabelsBySenderAndFallsBackWhenBlank() {
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = sampleStarredGalleryContent(),
                    isLoading = false,
                    initialTab = ThreadGalleryTab.STARRED,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                    onUnstarMessage = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertStarredUnstarDescription(0, "Remove star from message by Alex")
        assertStarredUnstarDescription(1, "Remove star from message by You")
        assertStarredUnstarDescription(2, "Remove star from message")
    }

    @Test
    fun threadGalleryStarredTab_contextualizesShowInChatLabelsBySenderAndFallsBackWhenBlank() {
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = sampleStarredGalleryContent(),
                    isLoading = false,
                    initialTab = ThreadGalleryTab.STARRED,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                    onUnstarMessage = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertStarredShowInChatSemantics(0, expectedDescription = "Show in chat, Alex")
        assertStarredShowInChatSemantics(1, expectedDescription = "Show in chat, You")
        assertStarredShowInChatSemantics(2, expectedDescription = null)
    }

    @Test
    fun threadGalleryLinksTab_contextualizesShowInChatLabelsByDisplayUrlAndFallsBackWhenBlank() {
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = sampleLinksGalleryContent(),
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

        assertShowInChatSemantics(
            tag = "thread_gallery_link_show_in_chat_0",
            expectedDescription = "Show in chat, example.com/invoice",
        )
        assertShowInChatSemantics(
            tag = "thread_gallery_link_show_in_chat_1",
            expectedDescription = null,
        )
    }

    @Test
    fun threadGalleryFilesTab_contextualizesShowInChatLabelsByResolvedDisplayName() {
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = sampleFilesGalleryContent(),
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

        assertShowInChatSemantics(
            tag = "thread_gallery_file_show_in_chat_0",
            expectedDescription = "Show in chat, quarterly_report.pdf",
        )
        assertShowInChatSemantics(
            tag = "thread_gallery_file_show_in_chat_1",
            expectedDescription = "Show in chat, Attachment (PDF)",
        )
    }

    private fun sampleLinksGalleryContent(): ThreadGalleryContent =
        ThreadGalleryContent(
            links =
                listOf(
                    ThreadGalleryLinkItem(
                        messageId = "msg-link-1",
                        rawUrl = "https://example.com/invoice",
                        normalizedUrl = "https://example.com/invoice",
                        displayUrl = "example.com/invoice",
                        timestampEpochMs = 2_000L,
                        isOtpMessage = false,
                        requiresConfirmation = false,
                    ),
                    ThreadGalleryLinkItem(
                        messageId = "msg-link-2",
                        rawUrl = "https://example.com/blank",
                        normalizedUrl = "https://example.com/blank",
                        displayUrl = "   ",
                        timestampEpochMs = 1_000L,
                        isOtpMessage = false,
                        requiresConfirmation = false,
                    ),
                ),
        )

    private fun sampleFilesGalleryContent(): ThreadGalleryContent =
        ThreadGalleryContent(
            files =
                listOf(
                    ThreadGalleryFileItem(
                        messageId = "mms-file-1",
                        part =
                            ThreadMmsPart(
                                partId = 101L,
                                contentType = "application/pdf",
                                partUri = Uri.parse("content://mms/part/101"),
                                filename = "quarterly_report.pdf",
                            ),
                        timestampEpochMs = 2_000L,
                        displayName = "quarterly_report.pdf",
                        typeLabel = "PDF",
                        sizeBytes = 128_000L,
                    ),
                    ThreadGalleryFileItem(
                        messageId = "mms-file-2",
                        part =
                            ThreadMmsPart(
                                partId = 102L,
                                contentType = "application/pdf",
                                partUri = Uri.parse("content://mms/part/102"),
                                filename = "   ",
                            ),
                        timestampEpochMs = 1_000L,
                        displayName = "",
                        typeLabel = "PDF",
                        sizeBytes = 64_000L,
                    ),
                ),
        )

    private fun assertShowInChatSemantics(
        tag: String,
        expectedDescription: String?,
    ) {
        val node =
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            listOf("Show in chat"),
            node.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
        val contentDescription = node.config.getOrNull(SemanticsProperties.ContentDescription)
        if (expectedDescription == null) {
            assertNull(contentDescription)
        } else {
            assertEquals(listOf(expectedDescription), contentDescription)
        }
    }

    private fun sampleMediaGalleryContentWithLoadedPhotos(): ThreadGalleryContent {
        val loadedNamedPhotoUri = registerCachedTestPhoto("content://mms/part/loaded_named_photo")
        val loadedUnnamedPhotoUri = registerCachedTestPhoto("content://mms/part/loaded_unnamed_photo")
        return ThreadGalleryContent(
            media =
                listOf(
                    mediaItem(1L, Uri.parse("content://mms/part/video_named"), "video/mp4", "trip.mp4", true, 5_000L),
                    mediaItem(2L, Uri.parse("content://mms/part/video_unnamed"), "video/mp4", "   ", true, 4_000L),
                    mediaItem(3L, Uri.parse("content://mms/part/photo_unloaded"), "image/jpeg", null, false, 3_000L),
                    mediaItem(4L, loadedNamedPhotoUri, "image/jpeg", "receipt.jpg", false, 2_000L),
                    mediaItem(5L, loadedUnnamedPhotoUri, "image/jpeg", null, false, 1_000L),
                ),
            links = emptyList(),
            files = emptyList(),
        )
    }

    private fun sampleStarredGalleryContent(): ThreadGalleryContent =
        ThreadGalleryContent(
            media = emptyList(),
            links = emptyList(),
            files = emptyList(),
            starred =
                listOf(
                    ThreadGalleryStarredItem(
                        messageId = "msg-inbound",
                        body = "Gate code is 4920",
                        senderLabel = "Alex",
                        timestampEpochMs = 3_000L,
                        isOutbound = false,
                    ),
                    ThreadGalleryStarredItem(
                        messageId = "msg-outbound",
                        body = "On my way now",
                        senderLabel = "Alex",
                        timestampEpochMs = 2_000L,
                        isOutbound = true,
                    ),
                    ThreadGalleryStarredItem(
                        messageId = "msg-blank",
                        body = "Confirmation #8812",
                        senderLabel = "   ",
                        timestampEpochMs = 1_000L,
                        isOutbound = false,
                    ),
                ),
        )

    private fun registerCachedTestPhoto(uriString: String): Uri {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse(uriString)
        val pngBytes = createPngBytes()
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            ByteArrayInputStream(pngBytes)
        }
        assertNotNull(
            decodeSampledLocalImage(
                context = context,
                uriString = uri.toString(),
                maxDimensionPx = THREAD_GALLERY_THUMBNAIL_MAX_DIMENSION_PX,
            ),
        )
        return uri
    }

    private fun assertMediaTileSemantics(
        index: Int,
        expectedMediaLabel: String,
        expectedClickLabel: String,
        expectedShowInChatLabel: String,
    ) {
        val tileNode =
            composeRule
                .onNodeWithTag("thread_gallery_media_item_$index")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf(expectedMediaLabel),
                    ),
                ).fetchSemanticsNode()
        assertEquals(expectedClickLabel, tileNode.config.getOrNull(SemanticsActions.OnClick)?.label)

        composeRule
            .onNodeWithTag("thread_gallery_media_show_in_chat_$index")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf(expectedShowInChatLabel),
                ),
            )
    }

    private fun assertStarredUnstarDescription(
        index: Int,
        expectedDescription: String,
    ) {
        composeRule
            .onNodeWithTag("thread_gallery_starred_unstar_$index")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf(expectedDescription),
                ),
            )
    }

    private fun assertStarredShowInChatSemantics(
        index: Int,
        expectedDescription: String?,
    ) {
        val node =
            composeRule
                .onNodeWithTag("thread_gallery_starred_show_in_chat_$index")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            listOf("Show in chat"),
            node.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
        val contentDescription = node.config.getOrNull(SemanticsProperties.ContentDescription)
        if (expectedDescription == null) {
            assertNull(contentDescription)
        } else {
            assertEquals(listOf(expectedDescription), contentDescription)
        }
    }

    @Suppress("LongParameterList")
    private fun mediaItem(
        partId: Long,
        uri: Uri,
        contentType: String,
        filename: String?,
        isVideo: Boolean,
        timestamp: Long,
    ): ThreadGalleryMediaItem =
        ThreadGalleryMediaItem(
            messageId = "mms:$partId",
            part =
                ThreadMmsPart(
                    partId = partId,
                    partUri = uri,
                    contentType = contentType,
                    filename = filename,
                ),
            timestampEpochMs = timestamp,
            isVideo = isVideo,
        )

    private fun createPngBytes(): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
