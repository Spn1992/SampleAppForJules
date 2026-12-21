package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN16ThreadGalleryStorageAndBulkActionsTest {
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

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
                    object : SmsTransportGateway {
                        override fun sendTextSms(
                            subId: Int,
                            destinationAddress: String,
                            body: String,
                            sentIntent: PendingIntent?,
                        ) = Unit

                        override fun downloadMultimediaMessage(
                            subId: Int,
                            contentLocation: String,
                            destinationContentUri: Uri,
                            downloadedIntent: PendingIntent?,
                        ) = Unit
                    },
                notificationDispatcher =
                    object : SmsNotificationDispatcher {
                        override fun ensureChannelsRegistered() = Unit

                        override fun notifyIncomingSms(
                            messageUri: Uri?,
                            sender: String,
                            body: String,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyIncomingMms(
                            mmsUri: Uri?,
                            sender: String?,
                            subject: String?,
                            retryableDownloadPending: Boolean,
                            subId: Int,
                            threadId: Long?,
                        ) = Unit

                        override fun notifyFailedMessage(
                            messageUri: Uri?,
                            recipient: String,
                        ) = Unit
                    },
                backgroundInboxSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun storageSummary_aggregatesCategoryBytesAndSortsLargestFirst() =
        runBlocking {
            val rawContent = buildMixedGalleryContent()
            val sizesByPartId = mapOf(1L to 512_000L, 2L to 2_048_000L, 3L to 256_000L, 4L to 1_024_000L)

            val enriched =
                ThreadGalleryStorageHelpers.enrichGalleryContentWithStorageSizes(rawContent) { part ->
                    sizesByPartId[part.partId]
                }

            val summary = enriched.storageSummary
            assertEquals(3_840_000L, summary.totalBytes)
            assertEquals(1, summary.photosCount)
            assertEquals(512_000L, summary.photosBytes)
            assertEquals(1, summary.videosCount)
            assertEquals(2_048_000L, summary.videosBytes)
            assertEquals(1, summary.audioCount)
            assertEquals(256_000L, summary.audioBytes)
            assertEquals(1, summary.filesCount)
            assertEquals(1_024_000L, summary.filesBytes)

            val largestMedia =
                ThreadGalleryStorageHelpers.sortMediaItems(enriched.media, ThreadGallerySortOrder.LARGEST_FIRST)
            assertEquals(listOf(2L, 1L), largestMedia.map { it.part.partId })
            assertEquals("1.0 MB", ThreadGalleryStorageHelpers.formatByteSize(1_048_576L, Locale.US))
        }

    private fun buildMixedGalleryContent(): ThreadGalleryContent {
        val photoPart = ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "image/jpeg", "photo.jpg")
        val videoPart = ThreadMmsPart(2L, Uri.parse("content://mms/part/2"), "video/mp4", "clip.mp4")
        val audioPart = ThreadMmsPart(3L, Uri.parse("content://mms/part/3"), "audio/mpeg", "voice.mp3")
        val pdfPart = ThreadMmsPart(4L, Uri.parse("content://mms/part/4"), "application/pdf", "statement.pdf")
        return ThreadGalleryContent(
            media =
                listOf(
                    ThreadGalleryMediaItem("mms:10", photoPart, 1_000L, isVideo = false),
                    ThreadGalleryMediaItem("mms:11", videoPart, 2_000L, isVideo = true),
                ),
            files =
                listOf(
                    ThreadGalleryFileItem("mms:12", audioPart, 3_000L, "voice.mp3", "Audio"),
                    ThreadGalleryFileItem("mms:13", pdfPart, 4_000L, "statement.pdf", "PDF"),
                ),
        )
    }

    @Test
    fun saveMmsMediaBatchToDevice_reportsSavedAndFailedCountsCleanly() =
        runBlocking {
            val partA = ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "image/jpeg", "a.jpg")
            val partB = ThreadMmsPart(2L, Uri.parse("content://mms/part/2"), "application/pdf", "b.pdf")
            val partC = ThreadMmsPart(3L, Uri.parse("content://mms/part/3"), "image/png", "c.png")

            val result =
                saveMmsMediaBatchToDevice(
                    context = context,
                    parts = listOf(partA, partB, partC),
                    saveSingle = { _, part ->
                        if (part.partId == 2L) {
                            MmsMediaSaveResult.Error("File unavailable")
                        } else {
                            MmsMediaSaveResult.Success(part.filename ?: "file", "Gallery")
                        }
                    },
                )

            assertEquals(2, result.savedCount)
            assertEquals(1, result.failedCount)
            assertEquals("File unavailable", result.errorMessage)
        }

    @Test
    fun deleteSelectedGalleryMmsParts_enforcesRoleGateAndProtectsTextSmsAndVaultParts() =
        runBlocking {
            val photoPart = ThreadMmsPart(10L, Uri.parse("content://mms/part/10"), "image/jpeg", "receipt.jpg")
            val textPart = ThreadMmsPart(11L, Uri.parse("content://mms/part/11"), "text/plain", text = "Keep caption")
            val vaultPart =
                ThreadMmsPart(
                    12L,
                    Uri.parse("file:///data/user/0/com.mysmsapp.privatesms/files/vault_attachments/secret.tink"),
                    "image/jpeg",
                    "secret.jpg",
                )
            val mmsRecord =
                ThreadSmsRecord(
                    providerId = 50L,
                    threadId = 7L,
                    address = "+919820144120",
                    body = "Keep caption",
                    timestampEpochMs = 1_700_000_000_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    mmsParts = listOf(photoPart, textPart),
                )
            var roleHeld = false
            val deletedUris = mutableListOf<Uri>()
            val vm =
                createGalleryDeleteViewModel(
                    record = mmsRecord,
                    isRoleHeld = { roleHeld },
                    deletedUris = deletedUris,
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vm.openThreadGallery()
            assertEquals(204_800L, vm.uiState.value.threadGalleryContent.storageSummary.totalBytes)

            // Blocked when not Default SMS App
            val blockedResult = vm.deleteSelectedGalleryMmsParts(listOf(photoPart))
            assertTrue(blockedResult.blockedBySmsRole)
            assertEquals(0, blockedResult.deletedCount)
            assertTrue(deletedUris.isEmpty())

            // Allowed when Default SMS App; text/plain and vault parts are rejected safely
            roleHeld = true
            val deleteResult = vm.deleteSelectedGalleryMmsParts(listOf(photoPart, textPart, vaultPart))
            assertFalse(deleteResult.blockedBySmsRole)
            assertEquals(1, deleteResult.deletedCount)
            assertEquals(2, deleteResult.failedCount)
            assertEquals(204_800L, deleteResult.reclaimedBytes)
            assertEquals(listOf(photoPart.partUri), deletedUris)
            assertTrue(
                vm.uiState.value.threadGalleryContent.media
                    .isEmpty(),
            )
            assertEquals(0L, vm.uiState.value.threadGalleryContent.storageSummary.totalBytes)
        }

    @Test
    fun galleryDialog_supportsMultiSelectStorageBreakdownAttachmentOnlyWarningAndReadOnlyGating() {
        val part1 = ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "application/pdf", "invoice.pdf")
        val part2 = ThreadMmsPart(2L, Uri.parse("content://mms/part/2"), "audio/mpeg", "note.mp3")
        val content =
            ThreadGalleryContent(
                files =
                    listOf(
                        ThreadGalleryFileItem("mms:100", part1, 1_700_000_002_000L, "invoice.pdf", "PDF", sizeBytes = 1_048_576L),
                        ThreadGalleryFileItem("mms:101", part2, 1_700_000_001_000L, "note.mp3", "Audio", sizeBytes = 524_288L),
                    ),
                storageSummary =
                    ThreadGalleryStorageSummary(
                        totalBytes = 1_572_864L,
                        audioBytes = 524_288L,
                        audioCount = 1,
                        filesBytes = 1_048_576L,
                        filesCount = 1,
                    ),
            )
        val deletedCapture = mutableListOf<ThreadMmsPart>()

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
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
                        isSmsRoleHeld = true,
                        hasTextCaptionByMessageId = mapOf("mms:100" to false, "mms:101" to true),
                        onDeleteSelectedParts = { parts ->
                            deletedCapture += parts
                            GalleryPartDeleteResult(deletedCount = parts.size, reclaimedBytes = 1_572_864L)
                        },
                        onBatchExportParts = { parts ->
                            MmsMediaBatchSaveResult(savedCount = parts.size, failedCount = 0)
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("thread_gallery_storage_summary").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_sort_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_enter_selection").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("thread_gallery_select_all").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("thread_gallery_selection_summary").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_bulk_delete").assertIsEnabled().performClick()

        // Attachment-only MMS warning must be shown because mms:100 has no text caption
        composeRule.onNodeWithTag("thread_gallery_delete_attachment_only_warning").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_delete_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(2, deletedCapture.size)
    }

    @Test
    fun galleryDialog_degradesCleanlyToReadOnlyWhenNotDefaultSmsApp() {
        val part1 = ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "application/pdf", "invoice.pdf")
        val content =
            ThreadGalleryContent(
                files = listOf(ThreadGalleryFileItem("mms:100", part1, 1_700_000_002_000L, "invoice.pdf", "PDF", sizeBytes = 4096L)),
                storageSummary = ThreadGalleryStorageSummary(totalBytes = 4096L, filesBytes = 4096L, filesCount = 1),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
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
                        isSmsRoleHeld = false,
                        onDeleteSelectedParts = { GalleryPartDeleteResult(blockedBySmsRole = true) },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("thread_gallery_enter_selection").performClick()
        composeRule.onNodeWithTag("thread_gallery_select_all").performClick()
        composeRule.onNodeWithTag("thread_gallery_readonly_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("thread_gallery_bulk_delete").assertIsNotEnabled()
        composeRule.onNodeWithText("Set MySMSApp as your default SMS app to delete attachments.").assertIsDisplayed()
    }

    private fun createGalleryDeleteViewModel(
        record: ThreadSmsRecord,
        isRoleHeld: () -> Boolean,
        deletedUris: MutableList<Uri>,
    ): LiveConversationViewModel {
        val repo =
            object : TelephonyThreadRepository {
                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = listOf(record)

                override suspend fun loadMessagesPageForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                    beforeTimestampEpochMs: Long?,
                    pageSize: Int,
                    beforeCursor: ThreadMessageCursor?,
                ): ThreadMessagePage = ThreadMessagePage(records = listOf(record), hasMoreOlder = false)

                override suspend fun resolveThreadId(address: String): Long = record.threadId

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 0

                override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
            }
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundHandler,
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = isRoleHeld()

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            mmsPartSizeResolver = { part -> if (part.partId == 10L) 204_800L else null },
            mmsPartDeleter = { uri ->
                deletedUris += uri
                1
            },
        )
    }
}
