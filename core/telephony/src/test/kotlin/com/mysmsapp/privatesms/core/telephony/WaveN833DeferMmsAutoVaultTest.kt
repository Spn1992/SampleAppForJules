package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.AppMetadataDiscreetVaultNotificationPreferencesStore
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPostPersistenceRequest
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsRecoveryAction
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsRetrieveStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsCompletedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDeferredEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class WaveN833DeferMmsAutoVaultTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var mmsProvider: FullInMemoryMmsProvider
    private lateinit var threadsProvider: FixedThreadsProvider
    private lateinit var stagingProvider: RecordingStagingProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        dbFile = File(app.cacheDir, "wave_n833_defer_mms_vault_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(app, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        mmsProvider =
            Robolectric.setupContentProvider(
                FullInMemoryMmsProvider::class.java,
                Telephony.Mms.CONTENT_URI.authority!!,
            )
        mmsProvider.reset(tempFolder.newFolder("mms_part_files"))
        threadsProvider =
            Robolectric.setupContentProvider(
                FixedThreadsProvider::class.java,
                "mms-sms",
            )
        threadsProvider.threadIdToReturn = 701L
        stagingProvider =
            Robolectric.setupContentProvider(
                RecordingStagingProvider::class.java,
                "${app.packageName}.mms.staging",
            )
        stagingProvider.reset(tempFolder.newFolder("mms_staging_files"))
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    @Suppress("LongMethod")
    fun `fallback path vaulted inbound MMS defers auto-vault during download then vaults all text and binary parts on completion`() =
        runTest {
            val now = 1_750_000_500_000L
            val sender = "+919800008331"
            val threadId = 701L
            threadsProvider.threadIdToReturn = threadId
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = threadId,
                    normalizedAddressKey = sender,
                    lockedAtMillis = now - 10_000L,
                ),
            )

            val attachmentCrypto =
                TinkStreamingAttachmentCrypto(
                    appFilesDir = tempFolder.newFolder("vault_fallback_attachments"),
                    keyWrapper = EphemeralAesGcmKeyWrapper(),
                )
            val providerGateway = AndroidTelephonyProviderGateway(app)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = providerGateway,
                    attachmentCrypto = attachmentCrypto,
                    clockMillis = { now },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = database.vaultTrashDao(),
                    providerGateway = providerGateway,
                    stateMachine = stateMachine,
                    clockMillis = { now },
                )
            val dispatcher = RecordingDispatcher()
            val sorter = NoOpSorter()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = app,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    telephonySyncReconciler = reconciler,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )

            var capturedStagingUri: Uri? = null
            val transportGateway =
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
                    ) {
                        capturedStagingUri = destinationContentUri
                    }
                }
            val handler =
                InboundMmsPersistenceHandler(
                    context = app,
                    smsTransportGateway = transportGateway,
                    mobileDataChecker =
                        object : MobileDataAvailabilityChecker {
                            override fun isMobileDataAvailable(): Boolean = true
                        },
                    postPersistenceCoordinator = coordinator,
                )

            val notificationIndBytes =
                MmsPduCodec.encode(
                    NotificationIndPdu(
                        transactionId = "tx-n833-fallback",
                        contentLocation = "http://mmsc.example.net/mms/n833",
                        messageSizeBytes = 12_345L,
                        expirySeconds = 86_400L,
                        from = MmsAddress(sender),
                        subject = MmsEncodedText("Secret subject"),
                    ),
                )

            val persisted =
                handler.persistAndDownloadInboundMmsSuspend(
                    wapPushPduBytes = notificationIndBytes,
                    subId = 1,
                    receivedAtEpochMs = now,
                    autoDownload = true,
                )
            assertNotNull(persisted)
            val mmsId = persisted!!.mmsId
            assertTrue(persisted.downloadTriggered)
            assertFalse(persisted.retryableDownloadPending)
            assertNotNull(capturedStagingUri)

            // During in-flight download: NO tombstone, provider row intact, NO cleartext public notification
            assertNull(database.vaultTrashDao().findTombstoneByProviderId(MessageProtocol.MMS, mmsId))
            assertTrue("Parent NotificationInd row must remain in provider during download", mmsProvider.hasMmsRow(mmsId))
            assertTrue("Must not post public cleartext MMS notification", dispatcher.publicMmsCalls.isEmpty())

            // Stage complete RetrieveConf with text + binary JPEG image
            val imageBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 5)
            val retrieveConfBytes =
                MmsPduCodec.encode(
                    RetrieveConfPdu(
                        transactionId = "tx-n833-fallback",
                        messageId = "msg-n833-fallback",
                        dateEpochSeconds = now / 1_000L,
                        from = MmsAddress(sender),
                        to = listOf(MmsAddress("+919800000001")),
                        subject = MmsEncodedText("Secret subject"),
                        retrieveStatus = MmsRetrieveStatus.OK,
                        contentType = WspContentType(mimeType = WspContentTypeCodec.MIME_MULTIPART_MIXED),
                        parts =
                            listOf(
                                MmsPart(contentType = "text/plain", payload = "Confidential MMS text".toByteArray()),
                                MmsPart(contentType = "image/jpeg", filename = "secret.jpg", payload = imageBytes),
                            ),
                    ),
                )
            stagingProvider.writeBytes(capturedStagingUri!!, retrieveConfBytes)

            val completed =
                handler.markMmsDownloadCompletedSuspend(
                    mmsId = mmsId,
                    stagingUri = capturedStagingUri,
                    subId = 1,
                    receivedAtEpochMs = now,
                )
            assertTrue("markMmsDownloadCompletedSuspend must succeed", completed)
            assertTrue("Staging URI must be deleted after persistence", stagingProvider.wasDeleted(capturedStagingUri))

            // After download completion: VAULT_OWNED tombstone exists, provider row + parts deleted, all parts vaulted
            val tombstone = database.vaultTrashDao().findTombstoneByProviderId(MessageProtocol.MMS, mmsId)
            assertNotNull("VAULT_OWNED tombstone must be created after download completes", tombstone)
            assertEquals(MessageStorageState.VAULT_OWNED, tombstone!!.ownershipState)
            assertFalse("Provider row must be deleted after vaulting", mmsProvider.hasMmsRow(mmsId))
            assertTrue("Provider part rows must be deleted after vaulting", mmsProvider.partsFor(mmsId).isEmpty())
            assertTrue("Provider addr rows must be deleted after vaulting", mmsProvider.addrsFor(mmsId).isEmpty())

            val meta = database.vaultTrashDao().getMessageMetaById(tombstone.messageMetaId)
            assertNotNull(meta)
            assertEquals(MessageStorageState.VAULT_OWNED, meta!!.storageState)
            assertEquals(1, meta.attachmentCount)
            assertEquals(1, meta.mmsPhotoCount)

            val archivedParts = database.vaultTrashDao().getArchivedMmsParts(meta.messageMetaId)
            assertEquals(2, archivedParts.size)
            val textPart = archivedParts.first { it.contentType.startsWith("text/plain") }
            assertEquals("Confidential MMS text", textPart.textContent)
            val imagePart = archivedParts.first { it.contentType.startsWith("image/jpeg") }
            assertNotNull(imagePart.encryptedFileRelativePath)
            val encryptedAttachment = imagePart.toDomainPart().encryptedAttachment
            assertNotNull(encryptedAttachment)
            val decryptedBytes =
                stateMachine
                    .openEncryptedAttachmentInputStream(encryptedAttachment!!)
                    .use { it.readBytes() }
            assertArrayEquals(imageBytes, decryptedBytes)
            assertTrue("Must never post public cleartext MMS notification", dispatcher.publicMmsCalls.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `primary transport path deferred and failed inbound MMS creates no tombstone until retry download completes`() =
        runTest {
            val now = 1_750_000_600_000L
            val sender = "+919800008332"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("primary_transport_provider"))
            val notifPduId =
                provider.seedGroupMms(
                    subject = "Deferred private MMS",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts = emptyList(),
                    dateSeconds = now / 1_000L,
                    pduMessageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                )
            val threadId = provider.readMmsRecord(notifPduId)!!.pdu.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = threadId, normalizedAddressKey = sender, lockedAtMillis = now - 5_000L),
            )

            val attachmentCrypto =
                TinkStreamingAttachmentCrypto(
                    appFilesDir = tempFolder.newFolder("vault_primary_attachments"),
                    keyWrapper = EphemeralAesGcmKeyWrapper(),
                )
            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    attachmentCrypto = attachmentCrypto,
                    clockMillis = { now },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { now },
                )
            val dispatcher = RecordingDispatcher()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = NoOpSorter(),
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    telephonySyncReconciler = reconciler,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            val hooks =
                DefaultMmsTransferLifecycleHooks(
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = NoOpSorter(),
                    postPersistenceCoordinator = coordinator,
                )

            val notifUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, notifPduId)
            // Deferred event (retryableDownloadPending = true)
            hooks.onInboundMmsDeferredSuspend(
                InboundMmsDeferredEvent(
                    mmsId = notifPduId,
                    mmsUri = notifUri,
                    threadId = threadId,
                    subscriptionId = 1,
                    senderAddress = sender,
                    subject = "Deferred private MMS",
                    receivedAtEpochMs = now,
                ),
            )
            // Failed event with canRetry = false (still NotificationInd in provider!)
            hooks.onInboundMmsDownloadFailedSuspend(
                InboundMmsDownloadFailedEvent(
                    mmsId = notifPduId,
                    mmsUri = notifUri,
                    threadId = threadId,
                    subscriptionId = 1,
                    senderAddress = sender,
                    subject = "Deferred private MMS",
                    error =
                        MmsUiErrorState(
                            code = MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
                            title = "Download failed",
                            userMessage = "Expired",
                            canRetry = false,
                            recommendedAction = MmsRecoveryAction.DISMISS_CORRUPT_PAYLOAD,
                        ),
                    occurredAtEpochMs = now + 1_000L,
                ),
            )

            assertNull(
                "Deferred/failed NotificationInd must NOT create a VAULT_OWNED tombstone",
                database.vaultTrashDao().findTombstoneByProviderId(MessageProtocol.MMS, notifPduId),
            )
            assertNotNull("NotificationInd must remain in provider while undownloaded", provider.readMmsRecord(notifPduId))
            assertTrue("Must not post public cleartext notification", dispatcher.publicMmsCalls.isEmpty())

            // Retry succeeds: new RetrieveConf row inserted with text + image parts
            val imageBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 10, 20, 30)
            val retrievedPduId =
                provider.seedGroupMms(
                    subject = "Deferred private MMS",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Recovered caption",
                            ),
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 1,
                                contentType = "image/png",
                                fileName = "recovered.png",
                                binaryBytes = imageBytes,
                            ),
                        ),
                    dateSeconds = (now + 2_000L) / 1_000L,
                    pduMessageType = MMS_MESSAGE_TYPE_RETRIEVE_CONF,
                )
            hooks.onInboundMmsCompletedSuspend(
                InboundMmsCompletedEvent(
                    mmsId = retrievedPduId,
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, retrievedPduId),
                    threadId = threadId,
                    subscriptionId = 1,
                    senderAddress = sender,
                    subject = "Deferred private MMS",
                    textSnippet = "Recovered caption",
                    receivedAtEpochMs = now + 2_000L,
                ),
            )

            val tombstone = database.vaultTrashDao().findTombstoneByProviderId(MessageProtocol.MMS, retrievedPduId)
            assertNotNull("Completed RetrieveConf must be auto-vaulted with tombstone", tombstone)
            assertEquals(MessageStorageState.VAULT_OWNED, tombstone!!.ownershipState)
            assertNull("Completed RetrieveConf must be deleted from provider", provider.readMmsRecord(retrievedPduId))
            assertEquals(2, database.vaultTrashDao().getArchivedMmsParts(tombstone.messageMetaId).size)
            assertTrue("Must never post public cleartext notification", dispatcher.publicMmsCalls.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `concurrent batch sync in TelephonySyncReconciler skips in-flight NotificationInd while auto-vaulting RetrieveConf`() =
        runTest {
            val now = 1_750_000_700_000L
            val sender = "+919800008333"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("batch_sync_provider"))
            val notifPduId =
                provider.seedGroupMms(
                    subject = "In-flight MMS",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts = emptyList(),
                    dateSeconds = now / 1_000L,
                    pduMessageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
                )
            val retrievedPduId =
                provider.seedGroupMms(
                    subject = "Completed MMS",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Downloaded body",
                            ),
                        ),
                    dateSeconds = (now + 1_000L) / 1_000L,
                    pduMessageType = MMS_MESSAGE_TYPE_RETRIEVE_CONF,
                )
            val threadId = provider.readMmsRecord(notifPduId)!!.pdu.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = threadId, normalizedAddressKey = sender, lockedAtMillis = now - 5_000L),
            )

            val attachmentCrypto =
                TinkStreamingAttachmentCrypto(
                    appFilesDir = tempFolder.newFolder("vault_batch_attachments"),
                    keyWrapper = EphemeralAesGcmKeyWrapper(),
                )
            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    attachmentCrypto = attachmentCrypto,
                    clockMillis = { now },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { now },
                )

            val report = reconciler.reconcileWithProvider(triggeredUri = null)

            assertEquals(2, report.importedProviderMessages)
            assertEquals(1, report.autoVaultedIncomingMessages)
            assertNull(
                "In-flight NotificationInd must not have a tombstone",
                database.vaultTrashDao().findTombstoneByProviderId(MessageProtocol.MMS, notifPduId),
            )
            assertNotNull("In-flight NotificationInd must remain in provider", provider.readMmsRecord(notifPduId))
            assertNotNull(
                "Completed RetrieveConf must have a VAULT_OWNED tombstone",
                database.vaultTrashDao().findTombstoneByProviderId(MessageProtocol.MMS, retrievedPduId),
            )
            assertNull("Completed RetrieveConf must be removed from provider", provider.readMmsRecord(retrievedPduId))
        }

    @Test
    fun `VaultTrashStateMachine lockToVault refuses undownloaded NotificationInd while moveToTrash remains allowed`() =
        runTest {
            val now = 1_750_000_800_000L
            val sender = "+919800008334"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("state_machine_guard_provider"))
            val notifPduId =
                provider.seedGroupMms(
                    subject = "Undownloaded stub",
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts = emptyList(),
                    dateSeconds = now / 1_000L,
                    pduMessageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
                )
            val threadId = provider.readMmsRecord(notifPduId)!!.pdu.originalThreadId
            val metaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = threadId,
                        address = sender,
                        protocol = MessageProtocol.MMS,
                        providerMessageId = notifPduId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = now,
                        isRead = false,
                        displayTitle = sender,
                        previewSummary = "Undownloaded stub",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            val attachmentCrypto =
                TinkStreamingAttachmentCrypto(
                    appFilesDir = tempFolder.newFolder("vault_guard_attachments"),
                    keyWrapper = EphemeralAesGcmKeyWrapper(),
                )
            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    attachmentCrypto = attachmentCrypto,
                    clockMillis = { now },
                )

            try {
                stateMachine.lockToVault(listOf(metaId))
                fail("lockToVault must throw VaultTrashTransitionException for undownloaded NotificationInd")
            } catch (expected: VaultTrashTransitionException) {
                assertTrue(expected.message.orEmpty().contains("NotificationInd"))
            }

            assertNull(database.vaultTrashDao().findTombstoneByProviderId(MessageProtocol.MMS, notifPduId))
            assertEquals(
                MessageStorageState.PROVIDER_BACKED,
                database.vaultTrashDao().getMessageMetaById(metaId)!!.storageState,
            )
            assertNotNull("Provider row must remain untouched after refused lockToVault", provider.readMmsRecord(notifPduId))

            // Explicit user moveToTrash still succeeds for a failed/undownloaded stub
            val trashed = stateMachine.moveToTrash(listOf(metaId))
            assertEquals(MessageStorageState.TRASH_OWNED, trashed.single().storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `persistFallbackRetrieveConf inserts zero orphans and retains stagingUri when parent row is missing or update is zero`() =
        runTest {
            val retrieveConfBytes =
                MmsPduCodec.encode(
                    RetrieveConfPdu(
                        transactionId = "tx-n833-missing-parent",
                        messageId = "msg-n833-missing-parent",
                        dateEpochSeconds = 1_750_000_900L,
                        from = MmsAddress("+919800008335"),
                        to = listOf(MmsAddress("+919800000001")),
                        subject = MmsEncodedText("Orphan check"),
                        retrieveStatus = MmsRetrieveStatus.OK,
                        contentType = WspContentType(mimeType = WspContentTypeCodec.MIME_MULTIPART_MIXED),
                        parts =
                            listOf(
                                MmsPart(contentType = "text/plain", payload = "Should not leak as orphan".toByteArray()),
                                MmsPart(contentType = "image/jpeg", filename = "orphan.jpg", payload = byteArrayOf(1, 2, 3, 4)),
                            ),
                    ),
                )
            val dispatcher = RecordingDispatcher()
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = app,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = NoOpSorter(),
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { true },
                )
            val handler =
                InboundMmsPersistenceHandler(
                    context = app,
                    smsTransportGateway = NoOpTransportGateway(),
                    mobileDataChecker =
                        object : MobileDataAvailabilityChecker {
                            override fun isMobileDataAvailable(): Boolean = false
                        },
                    postPersistenceCoordinator = coordinator,
                )

            // Case 1: Parent row 999 does NOT exist in content://mms
            val missingParentStagingUri = Uri.parse("content://${app.packageName}.mms.staging/999")
            stagingProvider.writeBytes(missingParentStagingUri, retrieveConfBytes)

            val missingResult =
                handler.markMmsDownloadCompletedSuspend(
                    mmsId = 999L,
                    stagingUri = missingParentStagingUri,
                    subId = 1,
                    receivedAtEpochMs = 1_750_000_900_000L,
                )
            assertFalse("Missing parent row must return retryable failure", missingResult)
            assertTrue("Zero addr rows may be inserted when parent row is absent", mmsProvider.addrsFor(999L).isEmpty())
            assertTrue("Zero part rows may be inserted when parent row is absent", mmsProvider.partsFor(999L).isEmpty())
            assertFalse("stagingUri must be retained when parent row is absent", stagingProvider.wasDeleted(missingParentStagingUri))
            assertTrue("Must not dispatch notification on failed persistence", dispatcher.publicMmsCalls.isEmpty())

            // Case 2: Parent row exists during pre-check, but update returns 0 (concurrent delete race)
            val racedRowUri =
                app.contentResolver.insert(
                    Telephony.Mms.CONTENT_URI,
                    ContentValues().apply {
                        put(Telephony.Mms.MESSAGE_TYPE, TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND)
                    },
                )!!
            val racedMmsId = ContentUris.parseId(racedRowUri)
            mmsProvider.forceZeroUpdateCountForIds += racedMmsId
            val racedStagingUri = Uri.parse("content://${app.packageName}.mms.staging/$racedMmsId")
            stagingProvider.writeBytes(racedStagingUri, retrieveConfBytes)

            val racedResult =
                handler.markMmsDownloadCompletedSuspend(
                    mmsId = racedMmsId,
                    stagingUri = racedStagingUri,
                    subId = 1,
                    receivedAtEpochMs = 1_750_000_901_000L,
                )
            assertFalse("Zero-row update must return retryable failure", racedResult)
            assertFalse("stagingUri must be retained when update returns 0", stagingProvider.wasDeleted(racedStagingUri))
            assertTrue("Must not dispatch notification when update returns 0", dispatcher.publicMmsCalls.isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `discreet notification gating suppresses cleartext alerts for vaulted threads during pending deferred and completed MMS`() =
        runTest {
            val now = 1_750_001_000_000L
            val notificationContext = prepareNotificationContext()
            val sender = "+919800008336"
            val secretSubject = "TopSecretSubject"
            val secretPreview = "TopSecretBodyText"
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("privacy_gating_provider"))
            val notifPduId =
                provider.seedGroupMms(
                    subject = secretSubject,
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts = emptyList(),
                    dateSeconds = now / 1_000L,
                    pduMessageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
                )
            val threadId = provider.readMmsRecord(notifPduId)!!.pdu.originalThreadId
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = threadId, normalizedAddressKey = sender, lockedAtMillis = now - 5_000L),
            )

            val attachmentCrypto =
                TinkStreamingAttachmentCrypto(
                    appFilesDir = tempFolder.newFolder("vault_privacy_attachments"),
                    keyWrapper = EphemeralAesGcmKeyWrapper(),
                )
            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    attachmentCrypto = attachmentCrypto,
                    clockMillis = { now },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = database.vaultTrashDao(),
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { now },
                )
            val discreetStore = AppMetadataDiscreetVaultNotificationPreferencesStore(database.appMetadataDao())
            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = database.conversationNotificationPreferenceDao(),
                    appMetadataDao = database.appMetadataDao(),
                    clockMillis = { now },
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = notificationContext,
                    privacyFilter = privacyFilter,
                    discreetVaultPreferencesStore = discreetStore,
                )
            val coordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = notificationContext,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = NoOpSorter(),
                    notificationPrivacyFilter = privacyFilter,
                    telephonySyncReconciler = reconciler,
                    threadTriageStateDao = database.threadTriageStateDao(),
                    vaultTrashDao = database.vaultTrashDao(),
                    isUserUnlocked = { true },
                )
            val manager = notificationContext.getSystemService(NotificationManager::class.java)!!
            val shadowManager = shadowOf(manager)

            // 1. Discreet vault alerts disabled -> zero notifications during pending/deferred download
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, notifPduId),
                    senderAddress = sender,
                    subject = secretSubject,
                    previewText = secretSubject,
                    retryableDownloadPending = true,
                    subId = 1,
                    threadId = threadId,
                    receivedAtEpochMs = now,
                ),
            )
            assertTrue("No notification may post when discreet alerts are disabled", shadowManager.allNotifications.isEmpty())

            // 2. Discreet vault alerts enabled -> discreet alert posts with zero cleartext sender/subject/body during pending/deferred
            discreetStore.setEnabled(true)
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, notifPduId),
                    senderAddress = sender,
                    subject = secretSubject,
                    previewText = secretSubject,
                    retryableDownloadPending = true,
                    subId = 1,
                    threadId = threadId,
                    receivedAtEpochMs = now + 500L,
                ),
            )
            assertEquals(1, shadowManager.allNotifications.size)
            val pendingNotif = shadowManager.getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID)
            assertNotNull(pendingNotif)
            assertNoCleartextLeak(pendingNotif!!, sender, secretSubject, secretPreview)

            // 3. Download completes -> auto-vaults and discreet alert still leaks zero cleartext
            manager.cancelAll()
            val completedPduId =
                provider.seedGroupMms(
                    subject = secretSubject,
                    addresses = listOf(MmsAddressEntry(seqOrder = 0, address = sender, addrType = MmsAddressEntry.PDU_HEADER_FROM)),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = secretPreview,
                            ),
                        ),
                    dateSeconds = (now + 1_000L) / 1_000L,
                    pduMessageType = MMS_MESSAGE_TYPE_RETRIEVE_CONF,
                )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, completedPduId),
                    senderAddress = sender,
                    subject = secretSubject,
                    previewText = secretPreview,
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = threadId,
                    receivedAtEpochMs = now + 1_000L,
                ),
            )
            assertEquals(1, shadowManager.allNotifications.size)
            val completedNotif = shadowManager.getNotification(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID)
            assertNotNull(completedNotif)
            assertNoCleartextLeak(completedNotif!!, sender, secretSubject, secretPreview)
        }

    private fun assertNoCleartextLeak(
        notification: Notification,
        sender: String,
        subject: String,
        preview: String,
    ) {
        val extrasText =
            listOf(
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty(),
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty(),
                notification.extras
                    .getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?.toString()
                    .orEmpty(),
                notification.extras
                    .getCharSequence(Notification.EXTRA_SUB_TEXT)
                    ?.toString()
                    .orEmpty(),
            ).joinToString(" ")
        assertFalse("Notification must not leak sender", extrasText.contains(sender))
        assertFalse("Notification must not leak subject", extrasText.contains(subject))
        assertFalse("Notification must not leak preview", extrasText.contains(preview))
    }

    private fun prepareNotificationContext(): Context {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val mainActivity = ComponentName(app.packageName, "com.mysmsapp.privatesms.MainActivity")
        val shadowPm = shadowOf(app.packageManager)
        shadowPm.addActivityIfNotPresent(mainActivity)
        shadowPm.addIntentFilterForActivity(
            mainActivity,
            IntentFilter(android.content.Intent.ACTION_MAIN).apply {
                addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            },
        )
        shadowPm.getInternalMutablePackageInfo(app.packageName).activities?.find { it.name == mainActivity.className }?.let {
            it.exported = true
            it.launchMode = ActivityInfo.LAUNCH_SINGLE_TOP
        }
        return app
    }

    private class NoOpSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() = Unit
    }

    private class NoOpTransportGateway : SmsTransportGateway {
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
    }

    private class RecordingDispatcher : SmsNotificationDispatcher {
        val publicMmsCalls = mutableListOf<Uri?>()
        val discreetVaultCalls = mutableListOf<Long?>()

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
        ) {
            publicMmsCalls += mmsUri
        }

        @Suppress("LongParameterList")
        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
            isScamFlagged: Boolean,
            routingOptions: IncomingNotificationRoutingOptions,
        ) {
            publicMmsCalls += mmsUri
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit

        override suspend fun notifyDiscreetVaultMessageSuspend(
            threadId: Long?,
            sender: String?,
            messageUri: Uri?,
            messageBody: String?,
            routingOptions: IncomingNotificationRoutingOptions,
        ): Boolean {
            discreetVaultCalls += threadId
            return true
        }
    }

    class FixedThreadsProvider : ContentProvider() {
        @Volatile
        var threadIdToReturn: Long = 701L

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor =
            MatrixCursor(arrayOf(BaseColumns._ID)).apply {
                addRow(arrayOf(threadIdToReturn))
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
    }

    class RecordingStagingProvider : ContentProvider() {
        private lateinit var dir: File
        private val filesByUri = ConcurrentHashMap<String, File>()
        private val deletedUris = ConcurrentHashMap.newKeySet<String>()

        fun reset(baseDir: File) {
            dir = baseDir
            filesByUri.clear()
            deletedUris.clear()
        }

        fun writeBytes(
            uri: Uri,
            bytes: ByteArray,
        ) {
            val file = File(dir, "staged_${uri.lastPathSegment ?: System.nanoTime()}.pdu")
            file.writeBytes(bytes)
            filesByUri[uri.toString()] = file
        }

        fun wasDeleted(uri: Uri): Boolean = deletedUris.contains(uri.toString())

        override fun onCreate(): Boolean = true

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            val file = filesByUri[uri.toString()] ?: return null
            if (!file.exists()) return null
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deletedUris += uri.toString()
            val file = filesByUri.remove(uri.toString())
            file?.delete()
            return if (file != null) 1 else 0
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = "application/vnd.wap.mms-message"

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    @Suppress("CyclomaticComplexMethod")
    class FullInMemoryMmsProvider : ContentProvider() {
        private val nextMmsId = AtomicLong(100L)
        private val nextPartId = AtomicLong(500L)
        private val nextAddrId = AtomicLong(900L)
        private val mmsRows = ConcurrentHashMap<Long, ContentValues>()
        private val addrRows = ConcurrentHashMap<Long, MutableList<ContentValues>>()
        private val partRows = ConcurrentHashMap<Long, MutableList<ContentValues>>()
        private val partFilesById = ConcurrentHashMap<Long, File>()
        val forceZeroUpdateCountForIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()
        private lateinit var partDir: File

        fun reset(basePartDir: File) {
            partDir = basePartDir
            mmsRows.clear()
            addrRows.clear()
            partRows.clear()
            partFilesById.clear()
            forceZeroUpdateCountForIds.clear()
        }

        fun hasMmsRow(mmsId: Long): Boolean = mmsRows.containsKey(mmsId)

        fun addrsFor(mmsId: Long): List<ContentValues> = addrRows[mmsId]?.toList().orEmpty()

        fun partsFor(mmsId: Long): List<ContentValues> = partRows[mmsId]?.toList().orEmpty()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? {
            val copy = values?.let { ContentValues(it) } ?: ContentValues()
            val segments = uri.pathSegments.orEmpty()
            return when {
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    val addrId = nextAddrId.incrementAndGet()
                    copy.put(BaseColumns._ID, addrId)
                    copy.put(Telephony.Mms.Addr.MSG_ID, mmsId)
                    addrRows.computeIfAbsent(mmsId) { mutableListOf() }.add(copy)
                    ContentUris.withAppendedId(uri, addrId)
                }

                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    val partId = nextPartId.incrementAndGet()
                    copy.put(BaseColumns._ID, partId)
                    copy.put(Telephony.Mms.Part.MSG_ID, mmsId)
                    partRows.computeIfAbsent(mmsId) { mutableListOf() }.add(copy)
                    MmsUris.singlePartUri(partId)
                }

                else -> {
                    val mmsId = nextMmsId.incrementAndGet()
                    copy.put(BaseColumns._ID, mmsId)
                    mmsRows[mmsId] = copy
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
                }
            }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val segments = uri.pathSegments.orEmpty()
            if (segments.size == 1) {
                val mmsId = segments[0].toLongOrNull() ?: return 0
                if (mmsId in forceZeroUpdateCountForIds) return 0
                val existing = mmsRows[mmsId] ?: return 0
                values?.let { existing.putAll(it) }
                return 1
            }
            return 0
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val segments = uri.pathSegments.orEmpty()
            if (segments.size == 1) {
                val mmsId = segments[0].toLongOrNull() ?: return 0
                val removed = mmsRows.remove(mmsId)
                addrRows.remove(mmsId)
                partRows.remove(mmsId)?.forEach { part ->
                    part.getAsLong(BaseColumns._ID)?.let { partFilesById.remove(it)?.delete() }
                }
                return if (removed != null) 1 else 0
            }
            return 0
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            val segments = uri.pathSegments.orEmpty()
            if (segments.size == 2 && segments[0] == "part") {
                val partId = segments[1].toLongOrNull() ?: return null
                val file =
                    partFilesById.computeIfAbsent(partId) {
                        File(partDir, "part_$partId.bin").apply { if (!exists()) createNewFile() }
                    }
                val pfdMode =
                    if (mode.contains("w")) {
                        // Record _data path on the part row so AndroidTelephonyProviderGateway sees binary data
                        partRows.values.flatten().firstOrNull { it.getAsLong(BaseColumns._ID) == partId }?.put(
                            Telephony.Mms.Part._DATA,
                            file.absolutePath,
                        )
                        ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE or
                            ParcelFileDescriptor.MODE_WRITE_ONLY
                    } else {
                        ParcelFileDescriptor.MODE_READ_ONLY
                    }
                return ParcelFileDescriptor.open(file, pfdMode)
            }
            return null
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments.orEmpty()
            val rows: List<ContentValues> =
                when {
                    segments.size == 2 && segments[1] == "addr" ->
                        addrRows[segments[0].toLongOrNull()].orEmpty()

                    segments.size == 2 && segments[1] == "part" ->
                        partRows[segments[0].toLongOrNull()].orEmpty()

                    segments.size == 1 && segments[0] == "addr" ->
                        addrRows.values.flatten()

                    segments.size == 1 && segments[0] == "part" ->
                        partRows.values.flatten()

                    segments.size == 1 ->
                        segments[0]
                            .toLongOrNull()
                            ?.let { mmsRows[it] }
                            ?.let(::listOf)
                            .orEmpty()

                    else -> mmsRows.values.toList()
                }
            val cols = projection ?: arrayOf(BaseColumns._ID)
            val cursor = MatrixCursor(cols)
            for (row in rows) {
                cursor.addRow(Array<Any?>(cols.size) { index -> row.get(cols[index]) })
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null
    }

    private companion object {
        const val MMS_MESSAGE_TYPE_RETRIEVE_CONF = 132
    }
}
