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
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
@Suppress("LargeClass")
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
        confirmWithTalkBackDescription("thread_gallery_delete_confirm_btn", "Delete: Delete selected attachments?")
        composeRule.waitForIdle()
        assertEquals(2, deletedCapture.size)
    }

    private fun confirmWithTalkBackDescription(
        tag: String,
        expectedDescription: String,
    ) {
        composeRule
            .onNodeWithTag(tag)
            .assertContentDescriptionEquals(expectedDescription)
            .performClick()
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

    @Test
    @Suppress("LongMethod")
    fun deleteSelectedGalleryMmsParts_deletesAttachmentOnlyParentAndReconcilesSqlCipher() =
        runBlocking {
            val attachmentOnlyPart = ThreadMmsPart(20L, Uri.parse("content://mms/part/20"), "image/jpeg", "only.jpg")
            val captionedPart = ThreadMmsPart(21L, Uri.parse("content://mms/part/21"), "image/jpeg", "captioned.jpg")
            val attachmentOnlyRecord =
                ThreadSmsRecord(
                    providerId = 80L,
                    threadId = 7L,
                    address = "+919820144120",
                    body = "",
                    timestampEpochMs = 1_700_000_080_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    mmsParts = listOf(attachmentOnlyPart),
                )
            val captionedRecord =
                ThreadSmsRecord(
                    providerId = 81L,
                    threadId = 7L,
                    address = "+919820144120",
                    body = "Keep this caption",
                    timestampEpochMs = 1_700_000_081_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    mmsParts = listOf(captionedPart),
                )

            val vaultDao = db.vaultTrashDao()
            val row80 =
                vaultDao.insertMessageMeta(
                    com.mysmsapp.privatesms.core.database.MessageMetaEntity(
                        threadId = 7L,
                        address = "+919820144120",
                        protocol = com.mysmsapp.privatesms.core.model.MessageProtocol.MMS,
                        providerMessageId = 80L,
                        storageState = com.mysmsapp.privatesms.core.model.MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_700_000_080_000L,
                        isRead = true,
                        attachmentCount = 1,
                        mmsPhotoCount = 1,
                        displayTitle = "+919820144120",
                        previewSummary = "Photo",
                        createdAtMillis = 1_700_000_080_000L,
                        updatedAtMillis = 1_700_000_080_000L,
                    ),
                )
            val row81 =
                vaultDao.insertMessageMeta(
                    com.mysmsapp.privatesms.core.database.MessageMetaEntity(
                        threadId = 7L,
                        address = "+919820144120",
                        protocol = com.mysmsapp.privatesms.core.model.MessageProtocol.MMS,
                        providerMessageId = 81L,
                        storageState = com.mysmsapp.privatesms.core.model.MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_700_000_081_000L,
                        isRead = true,
                        attachmentCount = 1,
                        mmsPhotoCount = 1,
                        displayTitle = "+919820144120",
                        previewSummary = "Keep this caption",
                        createdAtMillis = 1_700_000_081_000L,
                        updatedAtMillis = 1_700_000_081_000L,
                    ),
                )
            vaultDao.upsertFtsEntry(
                com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity(
                    rowId = row80,
                    senderAddress = "+919820144120",
                    displayTitle = "+919820144120",
                    searchableBody = "Photo",
                ),
            )
            vaultDao.upsertFtsEntry(
                com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity(
                    rowId = row81,
                    senderAddress = "+919820144120",
                    displayTitle = "+919820144120",
                    searchableBody = "Keep this caption",
                ),
            )

            val deletedUris = mutableListOf<Uri>()
            val repo =
                object : TelephonyThreadRepository {
                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> = listOf(attachmentOnlyRecord, captionedRecord)

                    override suspend fun loadMessagesPageForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                        beforeTimestampEpochMs: Long?,
                        pageSize: Int,
                        beforeCursor: ThreadMessageCursor?,
                    ): ThreadMessagePage = ThreadMessagePage(records = listOf(attachmentOnlyRecord, captionedRecord), hasMoreOlder = false)

                    override suspend fun resolveThreadId(address: String): Long = 7L

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0

                    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
                }
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = outboundHandler,
                    smsRoleController =
                        object : SmsRoleController {
                            override val packageName: String = "com.mysmsapp.privatesms"
                            override val sdkInt: Int = 34

                            override fun isSmsRoleAvailable(): Boolean = true

                            override fun isSmsRoleHeld(): Boolean = true

                            override fun isNotificationsPermissionGranted(): Boolean = true

                            override fun createRequestSmsRoleIntent(): Intent = Intent()

                            override fun createAppInfoSettingsIntent(): Intent = Intent()
                        },
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    mmsPartSizeResolver = { 1024L },
                    mmsPartDeleter = { uri ->
                        deletedUris += uri
                        1
                    },
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vm.openThreadGallery()

            val result = vm.deleteSelectedGalleryMmsParts(listOf(attachmentOnlyPart, captionedPart))
            assertEquals(2, result.deletedCount)
            assertEquals(0, result.failedCount)
            assertTrue(Uri.parse("content://mms/80") in deletedUris)
            assertFalse(Uri.parse("content://mms/81") in deletedUris)
            assertEquals(setOf("mms:80"), result.deletedParentMmsMessageIds)

            // Attachment-only parent is pruned from UI state; captioned MMS remains
            assertEquals(
                listOf("mms:81"),
                vm.uiState.value.messages
                    .map { it.sms.messageId },
            )

            // SQLCipher attachmentsOnly query now returns empty (neither orphaned mms:80 nor 0-attachment mms:81)
            val remainingAttachments =
                db.boundedMessageQueryDao().queryProviderBackedFilteredWithBodyPage(
                    attachmentsOnly = true,
                    limit = 50,
                )
            assertTrue(remainingAttachments.isEmpty())
            val remainingMmsMeta =
                db.boundedMessageQueryDao().getProviderBackedByProtocolAndProviderIds(
                    protocol = com.mysmsapp.privatesms.core.model.MessageProtocol.MMS,
                    providerIds = listOf(80L, 81L),
                )
            assertEquals(listOf(81L), remainingMmsMeta.map { it.providerMessageId })
            assertEquals(0, remainingMmsMeta.single().attachmentCount)
            assertEquals(0, remainingMmsMeta.single().mmsPhotoCount)
        }

    @Test
    fun deleteSelectedGalleryMmsParts_preservesIndexPinsAndStarsWhenParentDeletionReturnsZero() =
        runBlocking {
            val attachmentOnlyPart = ThreadMmsPart(20L, Uri.parse("content://mms/part/20"), "image/jpeg", "only.jpg")
            val attachmentOnlyRecord = buildGalleryMmsRecord(providerId = 80L, body = "", parts = listOf(attachmentOnlyPart))
            seedProviderBackedMmsMetaAndFts(providerId = 80L, previewSummary = "Photo", searchableBody = "Photo")
            seedPinAndStar(threadId = 7L, messageId = "mms:80", previewText = "Photo", timestampMs = 1_700_000_080_000L)

            val deletedUris = mutableListOf<Uri>()
            val vm =
                createGalleryMmsReconciliationViewModel(
                    records = listOf(attachmentOnlyRecord),
                    mmsPartDeleter = { uri ->
                        deletedUris += uri
                        if (uri == Uri.parse("content://mms/80")) 0 else 1
                    },
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vm.openThreadGallery()
            assertEquals(
                "mms:80",
                vm.uiState.value.pinnedMessage
                    ?.messageId,
            )
            assertTrue("mms:80" in vm.uiState.value.starredMessageIds)

            val result = vm.deleteSelectedGalleryMmsParts(listOf(attachmentOnlyPart))
            assertEquals(1, result.deletedCount)
            assertTrue(Uri.parse("content://mms/80") in deletedUris)
            assertTrue(result.deletedParentMmsMessageIds.isEmpty())

            assertEquals(
                listOf("mms:80"),
                vm.uiState.value.messages
                    .map { it.sms.messageId },
            )
            assertEquals(
                "mms:80",
                vm.uiState.value.pinnedMessage
                    ?.messageId,
            )
            assertTrue("mms:80" in vm.uiState.value.starredMessageIds)

            val remainingMeta =
                db.boundedMessageQueryDao().getProviderBackedByProtocolAndProviderIds(
                    protocol = MessageProtocol.MMS,
                    providerIds = listOf(80L),
                )
            assertEquals(listOf(80L), remainingMeta.map { it.providerMessageId })
            val remainingFts = db.boundedMessageQueryDao().searchProviderBackedFtsPage(ftsQuery = "Photo", limit = 10)
            assertEquals(listOf(80L), remainingFts.map { it.providerMessageId })
            assertNotNull(db.pinnedMessageDao().getPinnedMessage(7L))
            assertTrue(db.starredMessageDao().isStarred("mms:80"))
        }

    @Test
    fun deleteSelectedGalleryMmsParts_cleansUpPinnedAndStarredStateWhenParentDeletionSucceeds() =
        runBlocking {
            val attachmentOnlyPart = ThreadMmsPart(20L, Uri.parse("content://mms/part/20"), "image/jpeg", "only.jpg")
            val captionedPart = ThreadMmsPart(21L, Uri.parse("content://mms/part/21"), "image/jpeg", "captioned.jpg")
            val attachmentOnlyRecord = buildGalleryMmsRecord(providerId = 80L, body = "", parts = listOf(attachmentOnlyPart))
            val captionedRecord =
                buildGalleryMmsRecord(providerId = 81L, body = "Keep this caption", parts = listOf(captionedPart))
            seedProviderBackedMmsMetaAndFts(providerId = 80L, previewSummary = "Photo", searchableBody = "Photo")
            seedProviderBackedMmsMetaAndFts(
                providerId = 81L,
                previewSummary = "Keep this caption",
                searchableBody = "Keep this caption",
            )
            seedPinAndStar(threadId = 7L, messageId = "mms:80", previewText = "Photo", timestampMs = 1_700_000_080_000L)
            db.starredMessageDao().star(
                StarredMessageEntity(messageId = "mms:81", starredAtEpochMillis = 1_700_000_081_000L),
            )

            val vm =
                createGalleryMmsReconciliationViewModel(
                    records = listOf(attachmentOnlyRecord, captionedRecord),
                    mmsPartDeleter = { 1 },
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 7L)
            vm.openThreadGallery()
            assertEquals(
                "mms:80",
                vm.uiState.value.pinnedMessage
                    ?.messageId,
            )
            assertEquals(setOf("mms:80", "mms:81"), vm.uiState.value.starredMessageIds)

            val result = vm.deleteSelectedGalleryMmsParts(listOf(attachmentOnlyPart))
            assertEquals(1, result.deletedCount)
            assertEquals(setOf("mms:80"), result.deletedParentMmsMessageIds)

            assertEquals(
                listOf("mms:81"),
                vm.uiState.value.messages
                    .map { it.sms.messageId },
            )
            assertNull(vm.uiState.value.pinnedMessage)
            assertEquals(setOf("mms:81"), vm.uiState.value.starredMessageIds)

            val remainingMeta =
                db.boundedMessageQueryDao().getProviderBackedByProtocolAndProviderIds(
                    protocol = MessageProtocol.MMS,
                    providerIds = listOf(80L, 81L),
                )
            assertEquals(listOf(81L), remainingMeta.map { it.providerMessageId })
            val remainingFts = db.boundedMessageQueryDao().searchProviderBackedFtsPage(ftsQuery = "Photo", limit = 10)
            assertTrue(remainingFts.isEmpty())
            assertNull(db.pinnedMessageDao().getPinnedMessage(7L))
            assertFalse(db.starredMessageDao().isStarred("mms:80"))
            assertTrue(db.starredMessageDao().isStarred("mms:81"))
        }

    private fun buildGalleryMmsRecord(
        providerId: Long,
        body: String,
        parts: List<ThreadMmsPart>,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = 7L,
            address = "+919820144120",
            body = body,
            timestampEpochMs = 1_700_000_000_000L + providerId * 1_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
            isMms = true,
            mmsParts = parts,
        )

    private suspend fun seedProviderBackedMmsMetaAndFts(
        providerId: Long,
        previewSummary: String,
        searchableBody: String,
    ) {
        val vaultDao = db.vaultTrashDao()
        val timestampMs = 1_700_000_000_000L + providerId * 1_000L
        val rowId =
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 7L,
                    address = "+919820144120",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMs,
                    isRead = true,
                    attachmentCount = 1,
                    mmsPhotoCount = 1,
                    displayTitle = "+919820144120",
                    previewSummary = previewSummary,
                    createdAtMillis = timestampMs,
                    updatedAtMillis = timestampMs,
                ),
            )
        vaultDao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = rowId,
                senderAddress = "+919820144120",
                displayTitle = "+919820144120",
                searchableBody = searchableBody,
            ),
        )
    }

    private suspend fun seedPinAndStar(
        threadId: Long,
        messageId: String,
        previewText: String,
        timestampMs: Long,
    ) {
        db.pinnedMessageDao().pinMessage(
            PinnedMessageEntity(
                threadId = threadId,
                messageId = messageId,
                previewText = previewText,
                messageTimestampEpochMillis = timestampMs,
                pinnedAtEpochMillis = timestampMs + 100L,
            ),
        )
        db.starredMessageDao().star(
            StarredMessageEntity(
                messageId = messageId,
                starredAtEpochMillis = timestampMs + 200L,
            ),
        )
    }

    private fun createGalleryMmsReconciliationViewModel(
        records: List<ThreadSmsRecord>,
        mmsPartDeleter: suspend (Uri) -> Int,
    ): LiveConversationViewModel {
        val repo =
            object : TelephonyThreadRepository {
                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = records

                override suspend fun loadMessagesPageForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                    beforeTimestampEpochMs: Long?,
                    pageSize: Int,
                    beforeCursor: ThreadMessageCursor?,
                ): ThreadMessagePage = ThreadMessagePage(records = records, hasMoreOlder = false)

                override suspend fun resolveThreadId(address: String): Long = 7L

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

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            starredMessageDao = db.starredMessageDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            mmsPartSizeResolver = { 1024L },
            mmsPartDeleter = mmsPartDeleter,
            pinnedMessageDao = db.pinnedMessageDao(),
        )
    }

    @Test
    fun exportMmsPartsToZipUri_streamsDeduplicatedEntriesCleanly() =
        runBlocking {
            val cacheDir = context.cacheDir
            val src1 = java.io.File(cacheDir, "zip_src_1.jpg").apply { writeBytes("alpha-bytes".toByteArray()) }
            val src2 = java.io.File(cacheDir, "zip_src_2.jpg").apply { writeBytes("beta-bytes".toByteArray()) }
            val destZip = java.io.File(cacheDir, "batch_export_test.zip")

            val part1 = ThreadMmsPart(1L, Uri.fromFile(src1), "image/jpeg", "photo.jpg")
            val part2 = ThreadMmsPart(2L, Uri.fromFile(src2), "image/jpeg", "photo.jpg")

            val result = exportMmsPartsToZipUri(context, listOf(part1, part2), Uri.fromFile(destZip))
            assertEquals(2, result.savedCount)
            assertEquals(0, result.failedCount)
            assertFalse(result.cancelled)

            val entryContents = LinkedHashMap<String, String>()
            java.util.zip.ZipInputStream(destZip.inputStream()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    entryContents[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                    entry = zis.nextEntry
                }
            }
            assertEquals(setOf("photo.jpg", "photo (2).jpg"), entryContents.keys)
            assertEquals("alpha-bytes", entryContents["photo.jpg"])
            assertEquals("beta-bytes", entryContents["photo (2).jpg"])
        }

    @Test
    fun galleryDialog_retainsSelectionOnDeleteFailureAndIgnoresCancelledExport() {
        val part1 = ThreadMmsPart(1L, Uri.parse("content://mms/part/1"), "image/jpeg", "one.jpg")
        val part2 = ThreadMmsPart(2L, Uri.parse("content://mms/part/2"), "image/jpeg", "two.jpg")
        val content =
            ThreadGalleryContent(
                media =
                    listOf(
                        ThreadGalleryMediaItem("mms:100", part1, 1_700_000_002_000L, isVideo = false, sizeBytes = 1024L),
                        ThreadGalleryMediaItem("mms:101", part2, 1_700_000_001_000L, isVideo = false, sizeBytes = 2048L),
                    ),
                storageSummary = ThreadGalleryStorageSummary(totalBytes = 3072L, photosBytes = 3072L, photosCount = 2),
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationThreadGalleryDialog(
                        threadTitle = "Alex",
                        content = content,
                        isLoading = false,
                        onDismiss = {},
                        onOpenPhoto = { _, _ -> },
                        onOpenMediaFile = {},
                        onOpenLink = {},
                        onShowInChat = {},
                        isSmsRoleHeld = true,
                        onBatchExportParts = { MmsMediaBatchSaveResult(savedCount = 0, failedCount = 0, cancelled = true) },
                        onDeleteSelectedParts = {
                            GalleryPartDeleteResult(
                                deletedCount = 0,
                                failedCount = 2,
                                deletedPartUris = emptySet(),
                            )
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("thread_gallery_enter_selection").performClick()
        composeRule.onNodeWithTag("thread_gallery_select_all").performClick()
        // Cancelled export must not clear selection or show an error status banner
        composeRule.onNodeWithTag("thread_gallery_bulk_export").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_bulk_status").assertDoesNotExist()
        composeRule.onNodeWithTag("thread_gallery_selection_summary").assertIsDisplayed()

        // Failed delete must retain selection mode instead of clearing it
        composeRule.onNodeWithTag("thread_gallery_bulk_delete").performClick()
        composeRule.onNodeWithTag("thread_gallery_delete_confirm_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thread_gallery_selection_summary").assertIsDisplayed()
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
