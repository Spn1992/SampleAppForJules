package com.mysmsapp.privatesms.core.telephony.mms

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.NotificationRoutingStores
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyDataErasureCleaner
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPostPersistenceRequest
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneWorker
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationResult
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalHit
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalSeverity
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.max

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsNotificationThumbnailStagingAndCoordinatorTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var tempSourceDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        FakeMmsPartContentProvider.reset()

        val mmsFileProviderInfo =
            ProviderInfo().apply {
                authority = MmsPduFileProvider.authorityFor(context)
                exported = false
                grantUriPermissions = true
            }
        Robolectric
            .buildContentProvider(MmsPduFileProvider::class.java)
            .create(mmsFileProviderInfo)

        val mmsProviderInfo =
            ProviderInfo().apply {
                authority = "mms"
                exported = true
            }
        Robolectric
            .buildContentProvider(FakeMmsPartContentProvider::class.java)
            .create(mmsProviderInfo)

        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file ->
                    FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
                },
                clockEpochMs = System::currentTimeMillis,
            )
        stagingStore.clearAllStagedAndExportedFiles()
        tempSourceDir = File(context.cacheDir, "test_mms_sources").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        MmsStagedFilePruneWorker.testNotificationDispatcherOverride = null
        FakeMmsPartContentProvider.reset()
        stagingStore.clearAllStagedAndExportedFiles()
        tempSourceDir.deleteRecursively()
        db.close()
    }

    private fun createJpegWithExif(
        name: String,
        width: Int,
        height: Int,
        orientation: Int = ExifInterface.ORIENTATION_ROTATE_90,
    ): File {
        val file = File(tempSourceDir, name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        bitmap.recycle()
        val exif = ExifInterface(file.absolutePath)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.setAttribute(ExifInterface.TAG_MAKE, "SecretCameraMake")
        exif.setAttribute(ExifInterface.TAG_MODEL, "SecretModel-99")
        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, "37/1,46/1,0/1")
        exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
        exif.saveAttributes()
        return file
    }

    private fun createPng(
        name: String,
        width: Int,
        height: Int,
    ): File {
        val file = File(tempSourceDir, name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }

    private class StaticPreviewPreferencesStore(
        private val mode: NotificationPreviewPrivacyMode,
    ) : NotificationPreviewPreferencesStore {
        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = MutableStateFlow(mode)

        override suspend fun getMode(): NotificationPreviewPrivacyMode = mode
    }

    private fun createDispatcher(
        previewMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ): AndroidSmsNotificationDispatcher {
        val privacyFilter =
            MessageNotificationPrivacyFilter(
                dao = db.vaultTrashDao(),
                threadTriageStateDao = db.threadTriageStateDao(),
                blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                appMetadataDao = db.appMetadataDao(),
            )
        return AndroidSmsNotificationDispatcher(
            context = context,
            privacyFilter = privacyFilter,
            vaultAuthSessionManager = vaultAuthSessionManager,
            routingStores =
                NotificationRoutingStores(
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                ),
            previewPreferencesStore = StaticPreviewPreferencesStore(previewMode),
        )
    }

    @Test
    fun `stageNotificationThumbnail downscales to 1024px, strips EXIF, uses zero-PII filename, and vends FileProvider URI`() {
        val oversizedJpeg = createJpegWithExif("IMG_secret_sender_5551234.jpg", width = 2400, height = 1600)
        val slot =
            stagingStore.stageNotificationThumbnail(
                sourceUri = Uri.fromFile(oversizedJpeg),
                mimeType = "image/jpeg; name=secret_sender_5551234.jpg",
            )
        assertNotNull("Expected oversized JPEG to stage a bounded thumbnail", slot)
        slot!!

        assertEquals("content", slot.contentUri.scheme)
        assertEquals(MmsPduFileProvider.authorityFor(context), slot.contentUri.authority)
        assertEquals("image/jpeg", slot.mimeType)
        assertTrue(slot.contentUri.path!!.startsWith("/mms_notification_thumbs/thumb_"))
        assertTrue(slot.contentUri.path!!.endsWith(".jpg"))
        assertFalse(slot.contentUri.toString().contains("secret"))
        assertFalse(slot.contentUri.toString().contains("5551234"))
        assertTrue("Longest edge must be <= 1024px", max(slot.widthPx, slot.heightPx) <= 1024)

        val stagedFile = File(stagingStore.notificationThumbnailDirectory(), "thumb_${slot.slotId}.jpg")
        assertTrue(stagedFile.exists())
        val decoded = BitmapFactory.decodeFile(stagedFile.absolutePath)
        assertNotNull(decoded)
        assertTrue(max(decoded!!.width, decoded.height) <= 1024)
        decoded.recycle()

        val outputExif = ExifInterface(stagedFile.absolutePath)
        assertNull("EXIF Make must be stripped", outputExif.getAttribute(ExifInterface.TAG_MAKE))
        assertNull("EXIF Model must be stripped", outputExif.getAttribute(ExifInterface.TAG_MODEL))
        assertNull("EXIF GPS latitude must be stripped", outputExif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        val outOrientation =
            outputExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        assertTrue(
            outOrientation == ExifInterface.ORIENTATION_NORMAL ||
                outOrientation == ExifInterface.ORIENTATION_UNDEFINED,
        )

        val providerBytes = context.contentResolver.openInputStream(slot.contentUri)!!.use { it.readBytes() }
        assertEquals(slot.byteLength.toInt(), providerBytes.size)
    }

    @Test
    fun `stageNotificationThumbnail rejects malformed images and unsupported MIME types without orphan files`() {
        val corruptFile = File(tempSourceDir, "corrupt.jpg").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03)) }
        assertNull(stagingStore.stageNotificationThumbnail(Uri.fromFile(corruptFile), "image/jpeg"))

        val validPng = createPng("ok.png", 320, 240)
        assertNull(stagingStore.stageNotificationThumbnail(Uri.fromFile(validPng), "video/mp4"))
        assertNull(stagingStore.stageNotificationThumbnail(Uri.fromFile(validPng), "image/svg+xml"))
        assertNull(stagingStore.stageNotificationThumbnail(Uri.fromFile(validPng), "text/html"))

        val remaining = stagingStore.notificationThumbnailDirectory().listFiles().orEmpty()
        assertEquals("Failed staging attempts must not leave orphan thumbnail files", 0, remaining.size)
    }

    @Test
    fun `MmsStagedFilePruneWorker and TelephonyDataErasureCleaner clean up staged notification thumbnails`() =
        runBlocking {
            val png1 = createPng("thumb1.png", 640, 480)
            val png2 = createPng("thumb2.png", 640, 480)

            val expiredSlot = stagingStore.stageNotificationThumbnail(Uri.fromFile(png1), "image/png")!!
            val freshSlot = stagingStore.stageNotificationThumbnail(Uri.fromFile(png2), "image/png")!!

            val expiredFile = File(stagingStore.notificationThumbnailDirectory(), "thumb_${expiredSlot.slotId}.png")
            val freshFile = File(stagingStore.notificationThumbnailDirectory(), "thumb_${freshSlot.slotId}.png")
            assertTrue(expiredFile.setLastModified(System.currentTimeMillis() - 60L * 60L * 1000L))
            assertTrue(freshFile.setLastModified(System.currentTimeMillis()))

            val worker =
                TestListenableWorkerBuilder<MmsStagedFilePruneWorker>(context)
                    .setInputData(
                        workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS),
                    ).build()
            val workResult = worker.doWork()
            assertTrue(workResult is ListenableWorker.Result.Success)
            assertFalse("Expired thumbnail must be pruned by MmsStagedFilePruneWorker", expiredFile.exists())
            assertTrue("Fresh thumbnail must survive orphan prune", freshFile.exists())

            val report = TelephonyDataErasureCleaner.wipePersistedTelephonyState(context)
            assertTrue(report.deletedStagedAndExportedFiles >= 1)
            assertFalse("TelephonyDataErasureCleaner must wipe all remaining thumbnails", freshFile.exists())

            // Also verify DatabaseDataErasureNotifier listener clears thumbnails immediately
            val thirdSlot = stagingStore.stageNotificationThumbnail(Uri.fromFile(png1), "image/png")!!
            val thirdFile = File(stagingStore.notificationThumbnailDirectory(), "thumb_${thirdSlot.slotId}.png")
            assertTrue(thirdFile.exists())
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertFalse("DatabaseDataErasureNotifier must wipe staged thumbnails", thirdFile.exists())
        }

    private fun createNoOpInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }

    private fun findPostedNotificationByTitle(
        manager: NotificationManager,
        title: String,
    ): Notification? =
        manager.activeNotifications
            .firstOrNull {
                (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 &&
                    it.notification.extras
                        .getCharSequence(Notification.EXTRA_TITLE)
                        ?.toString() == title
            }?.notification

    private fun stagedThumbnailCount(): Int =
        stagingStore
            .notificationThumbnailDirectory()
            .listFiles()
            .orEmpty()
            .size

    @Test
    fun `InboundMessagePostPersistenceCoordinator resolves first raster image part and attaches thumbnail for eligible MMS`() =
        runBlocking {
            val photoFile = createJpegWithExif("incoming_photo.jpg", width = 1600, height = 1200)
            FakeMmsPartContentProvider.registerParts(
                mmsId = 901L,
                parts =
                    listOf(
                        FakePart(partId = 10L, contentType = "text/plain", file = null),
                        FakePart(partId = 11L, contentType = "image/jpeg", file = photoFile),
                    ),
            )
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = createNoOpInboxSorter(),
                    notificationAllowPredicate = { _, _, _ -> true },
                    mmsPduStagingStore = stagingStore,
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = Uri.parse("content://mms/901"),
                    senderAddress = "+15550009001",
                    subject = "Weekend hike",
                    previewText = "Weekend hike",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 901L,
                    receivedAtEpochMs = 1_771_000_000_000L,
                ),
            )

            val posted = findPostedNotificationByTitle(manager, "+15550009001")
            assertNotNull("Expected notification for eligible photo MMS", posted)
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
            assertNotNull(style)
            val msg = style!!.messages.last()
            assertEquals("image/jpeg", msg.dataMimeType)
            assertNotNull(msg.dataUri)
            assertEquals(MmsPduFileProvider.authorityFor(context), msg.dataUri!!.authority)
            assertEquals(1, stagedThumbnailCount())
        }

    @Test
    fun `InboundMessagePostPersistenceCoordinator skips thumbnail staging when retryableDownloadPending is true`() =
        runBlocking {
            val photoFile = createJpegWithExif("pending_photo.jpg", width = 1600, height = 1200)
            FakeMmsPartContentProvider.registerParts(
                mmsId = 902L,
                parts = listOf(FakePart(partId = 12L, contentType = "image/jpeg", file = photoFile)),
            )
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = createNoOpInboxSorter(),
                    notificationAllowPredicate = { _, _, _ -> true },
                    mmsPduStagingStore = stagingStore,
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = Uri.parse("content://mms/902"),
                    senderAddress = "+15550009002",
                    subject = "Pending download",
                    previewText = "Pending download",
                    retryableDownloadPending = true,
                    subId = 1,
                    threadId = 902L,
                    receivedAtEpochMs = 1_771_000_001_000L,
                ),
            )

            assertEquals("Pending-download MMS must not stage thumbnail", 0, stagedThumbnailCount())
            val posted = findPostedNotificationByTitle(manager, "+15550009002")
            assertNotNull(posted)
            assertNull(
                NotificationCompat.MessagingStyle
                    .extractMessagingStyleFromNotification(posted!!)
                    ?.messages
                    ?.last()
                    ?.dataUri,
            )
        }

    @Test
    fun `InboundMessagePostPersistenceCoordinator skips thumbnail staging for scam-flagged MMS`() =
        runBlocking {
            val photoFile = createJpegWithExif("scam_photo.jpg", width = 1600, height = 1200)
            FakeMmsPartContentProvider.registerParts(
                mmsId = 903L,
                parts = listOf(FakePart(partId = 13L, contentType = "image/jpeg", file = photoFile)),
            )
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val alwaysScamDetector =
                object : ScamSignalBoundary {
                    override fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult =
                        ScamEvaluationResult(
                            severity = ScamSignalSeverity.HIGH,
                            score = 95,
                            signals =
                                listOf(
                                    ScamSignalHit(
                                        type = ScamSignalType.PERSONAL_NUMBER_IMPERSONATION,
                                        weight = 95,
                                        reason = "Test scam signal",
                                    ),
                                ),
                            summaryReason = "Test scam signal",
                        )
                }
            val scamCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = createNoOpInboxSorter(),
                    notificationAllowPredicate = { _, _, _ -> true },
                    scamDetector = alwaysScamDetector,
                    mmsPduStagingStore = stagingStore,
                    isUserUnlocked = { true },
                )

            scamCoordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = Uri.parse("content://mms/903"),
                    senderAddress = "+15550009003",
                    subject = "Urgent bank verify",
                    previewText = "Urgent bank verify",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 903L,
                    receivedAtEpochMs = 1_771_000_002_000L,
                ),
            )

            assertEquals("Scam-flagged MMS must not stage thumbnail", 0, stagedThumbnailCount())
        }

    @Test
    fun `pruneOrphanedFiles and MmsStagedFilePruneWorker preserve active notification thumbnails past 30 minutes`() =
        runBlocking {
            val activePng = createPng("active_thumb.png", 640, 480)
            val orphanPng = createPng("orphan_thumb.png", 640, 480)

            val activeSlot = stagingStore.stageNotificationThumbnail(Uri.fromFile(activePng), "image/png")!!
            val orphanSlot = stagingStore.stageNotificationThumbnail(Uri.fromFile(orphanPng), "image/png")!!

            val activeFile = File(stagingStore.notificationThumbnailDirectory(), "thumb_${activeSlot.slotId}.png")
            val orphanFile = File(stagingStore.notificationThumbnailDirectory(), "thumb_${orphanSlot.slotId}.png")
            val twoHoursAgo = System.currentTimeMillis() - 2L * 60L * 60L * 1000L
            assertTrue(activeFile.setLastModified(twoHoursAgo))
            assertTrue(orphanFile.setLastModified(twoHoursAgo))

            // Direct store prune with activeThumbnailUris preserves active and deletes orphan
            val prunedDirect =
                stagingStore.pruneOrphanedFiles(
                    maxAgeMillis = MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS,
                    activeThumbnailUris = setOf(activeSlot.contentUri),
                )
            assertEquals(1, prunedDirect)
            assertTrue("Active thumbnail must survive orphan prune", activeFile.exists())
            assertFalse("Unreferenced expired thumbnail must be pruned", orphanFile.exists())

            // Worker integration with live AndroidSmsNotificationDispatcher
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/inbox/910"),
                sender = "+15550009010",
                subject = "Active photo",
                retryableDownloadPending = false,
                threadId = 910L,
                mediaAttachment =
                    com.mysmsapp.privatesms.core.notifications.NotificationMediaAttachment(
                        mimeType = activeSlot.mimeType,
                        contentUri = activeSlot.contentUri,
                    ),
            )
            val secondOrphanSlot = stagingStore.stageNotificationThumbnail(Uri.fromFile(orphanPng), "image/png")!!
            val secondOrphanFile = File(stagingStore.notificationThumbnailDirectory(), "thumb_${secondOrphanSlot.slotId}.png")
            assertTrue(secondOrphanFile.setLastModified(twoHoursAgo))

            MmsStagedFilePruneWorker.testNotificationDispatcherOverride = dispatcher
            val worker =
                TestListenableWorkerBuilder<MmsStagedFilePruneWorker>(context)
                    .setInputData(
                        workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS),
                    ).build()
            val workResult = worker.doWork()
            assertTrue(workResult is ListenableWorker.Result.Success)
            assertTrue("Worker must preserve thumbnail attached to active notification", activeFile.exists())
            assertFalse("Worker must prune unreferenced expired thumbnail", secondOrphanFile.exists())
        }

    @Test
    fun `NotificationActionReceiver swipe-dismiss deleteIntent cleans up thumbnail even while whole-app lock is active`() =
        runBlocking {
            val photoFile = createJpegWithExif("swipe_dismiss.jpg", width = 1200, height = 900)
            FakeMmsPartContentProvider.registerParts(
                mmsId = 911L,
                parts = listOf(FakePart(partId = 21L, contentType = "image/jpeg", file = photoFile)),
            )
            val auth = VaultAuthSessionManager().apply { setAppLockEnabled(true) }
            auth.unlockAppWithBiometricSuccess()
            val dispatcher =
                createDispatcher(
                    previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
                    vaultAuthSessionManager = auth,
                )
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = createNoOpInboxSorter(),
                    notificationAllowPredicate = { _, _, _ -> true },
                    mmsPduStagingStore = stagingStore,
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = Uri.parse("content://mms/911"),
                    senderAddress = "+15550009011",
                    subject = "Dismiss me",
                    previewText = "Dismiss me",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 911L,
                    receivedAtEpochMs = 1_771_000_005_000L,
                ),
            )
            assertEquals(1, stagedThumbnailCount())
            val posted = findPostedNotificationByTitle(manager, "+15550009011")
            assertNotNull(posted)
            val deleteIntent = shadowOf(posted!!.deleteIntent).savedIntent

            // Lock the app and fire the swipe-dismissal deleteIntent
            auth.lockSession()
            val receiver =
                NotificationActionReceiver(
                    notificationDispatcherOverride = dispatcher,
                    vaultAuthSessionManagerOverride = auth,
                    asyncDispatcher = Dispatchers.Unconfined,
                )
            receiver.onReceive(context, deleteIntent)
            receiver.lastAsyncJob?.join()

            assertEquals("Swipe-dismiss deleteIntent must delete staged thumbnail even while locked", 0, stagedThumbnailCount())
            assertTrue("Active staged thumbnail URIs must be empty after dismiss", dispatcher.activeStagedThumbnailUris().isEmpty())
        }

    @Test
    fun `InboundMessagePostPersistenceCoordinator skips null or blank _DATA and corrupt images to stage next valid raster part`() =
        runBlocking {
            val corruptFile = File(tempSourceDir, "corrupt_first.jpg").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x02)) }
            val validPng = createPng("valid_fallback.png", width = 800, height = 600)
            FakeMmsPartContentProvider.registerParts(
                mmsId = 912L,
                parts =
                    listOf(
                        FakePart(partId = 31L, contentType = "image/jpeg", file = null, dataPathOverride = null),
                        FakePart(partId = 32L, contentType = "image/jpeg", file = null, dataPathOverride = "   "),
                        FakePart(partId = 33L, contentType = "image/jpeg", file = corruptFile),
                        FakePart(partId = 34L, contentType = "image/png", file = validPng),
                    ),
            )
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = createNoOpInboxSorter(),
                    notificationAllowPredicate = { _, _, _ -> true },
                    mmsPduStagingStore = stagingStore,
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = Uri.parse("content://mms/912"),
                    senderAddress = "+15550009012",
                    subject = "Multi-part album",
                    previewText = "Multi-part album",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 912L,
                    receivedAtEpochMs = 1_771_000_006_000L,
                ),
            )

            val posted = findPostedNotificationByTitle(manager, "+15550009012")
            assertNotNull(posted)
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
            assertNotNull(style)
            val msg = style!!.messages.last()
            assertEquals("image/png", msg.dataMimeType)
            assertNotNull("Next valid downloaded raster image part must be staged", msg.dataUri)
            assertEquals(1, stagedThumbnailCount())
        }

    @Test
    fun `InboundMessagePostPersistenceCoordinator bounds multi-part fallback attempts to fixed maximum`() =
        runBlocking {
            val corruptFile = File(tempSourceDir, "corrupt_cap.jpg").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x02)) }
            val validPng = createPng("beyond_cap.png", width = 640, height = 480)
            FakeMmsPartContentProvider.registerParts(
                mmsId = 913L,
                parts =
                    listOf(
                        FakePart(partId = 41L, contentType = "image/jpeg", file = corruptFile),
                        FakePart(partId = 42L, contentType = "image/jpeg", file = corruptFile),
                        FakePart(partId = 43L, contentType = "image/jpeg", file = corruptFile),
                        FakePart(partId = 44L, contentType = "image/jpeg", file = corruptFile),
                        FakePart(partId = 45L, contentType = "image/jpeg", file = corruptFile),
                        FakePart(partId = 46L, contentType = "image/png", file = validPng),
                    ),
            )
            val dispatcher = createDispatcher(previewMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val manager = context.getSystemService(NotificationManager::class.java)!!
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = createNoOpInboxSorter(),
                    notificationAllowPredicate = { _, _, _ -> true },
                    mmsPduStagingStore = stagingStore,
                    isUserUnlocked = { true },
                )

            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = Uri.parse("content://mms/913"),
                    senderAddress = "+15550009013",
                    subject = "Too many corrupt parts",
                    previewText = "Too many corrupt parts",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = 913L,
                    receivedAtEpochMs = 1_771_000_007_000L,
                ),
            )

            assertEquals("Fallback must stop after bounded candidate limit", 0, stagedThumbnailCount())
            val posted = findPostedNotificationByTitle(manager, "+15550009013")
            assertNotNull(posted)
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted!!)
            assertNull(style?.messages?.last()?.dataUri)
        }

    internal data class FakePart(
        val partId: Long,
        val contentType: String,
        val file: File?,
        val dataPathOverride: String? = file?.absolutePath,
    )

    internal class FakeMmsPartContentProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cursor =
                MatrixCursor(
                    arrayOf(
                        Telephony.Mms.Part._ID,
                        Telephony.Mms.Part.CONTENT_TYPE,
                        Telephony.Mms.Part._DATA,
                    ),
                )
            val segments = uri.pathSegments
            if (segments.size == 2 && segments[1] == "part") {
                val mmsId = segments[0].toLongOrNull()
                val parts = mmsId?.let { partsByMmsId[it] }.orEmpty()
                for (part in parts) {
                    cursor.addRow(arrayOf<Any?>(part.partId, part.contentType, part.dataPathOverride))
                }
            }
            return cursor
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            val segments = uri.pathSegments
            if (segments.size == 2 && segments[0] == "part") {
                val partId = segments[1].toLongOrNull() ?: return null
                val file = filesByPartId[partId] ?: return null
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            return null
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        companion object {
            private val partsByMmsId = mutableMapOf<Long, List<FakePart>>()
            private val filesByPartId = mutableMapOf<Long, File>()

            fun registerParts(
                mmsId: Long,
                parts: List<FakePart>,
            ) {
                partsByMmsId[mmsId] = parts
                parts.forEach { part ->
                    part.file?.let { filesByPartId[part.partId] = it }
                }
            }

            fun reset() {
                partsByMmsId.clear()
                filesByPartId.clear()
            }
        }
    }
}
