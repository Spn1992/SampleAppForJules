package com.mysmsapp.privatesms.core.telephony

import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.BaseColumns
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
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
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN932VaultedMmsNotificationLeakTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var mmsProvider: SelectionAwareMmsProvider
    private lateinit var threadsProvider: WaveN833DeferMmsAutoVaultTest.FixedThreadsProvider
    private var fakeClockMs: Long = BASE_NOW_MS

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        fakeClockMs = BASE_NOW_MS
        dbFile = File(app.cacheDir, "wave_n932_vaulted_mms_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(app, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        mmsProvider =
            Robolectric.setupContentProvider(
                SelectionAwareMmsProvider::class.java,
                Telephony.Mms.CONTENT_URI.authority!!,
            )
        mmsProvider.reset()
        threadsProvider =
            Robolectric.setupContentProvider(
                WaveN833DeferMmsAutoVaultTest.FixedThreadsProvider::class.java,
                "mms-sms",
            )
        threadsProvider.threadIdToReturn = VAULT_THREAD_ID
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        app
            .getSharedPreferences(SharedPreferencesMmsTransferJournal.PREFS_NAME, Application.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `inbox loader hides deferred vaulted NotificationInd by threadId and address and refreshes on vault rule change`() =
        runTest {
            val dao = database.vaultTrashDao()
            dao.upsertVaultedThread(VaultedThreadEntity(VAULT_THREAD_ID, VAULT_SENDER, fakeClockMs - 10_000L))

            insertMmsRow(
                threadId = PUBLIC_THREAD_ID,
                sender = PUBLIC_SENDER,
                subject = "Public photo",
                messageType = MMS_TYPE_RETRIEVE_CONF,
                status = TelephonyCustodyContract.MMS_STATUS_UNSTARTED,
            )
            insertMmsRow(
                threadId = VAULT_THREAD_ID,
                sender = "+919800009999",
                subject = "Vaulted by thread",
                messageType = MMS_TYPE_NOTIFICATION_IND,
                status = TelephonyCustodyContract.MMS_STATUS_UNSTARTED,
            )
            insertMmsRow(
                threadId = ALT_VAULT_THREAD_ID,
                sender = VAULT_SENDER,
                subject = "Vaulted by address",
                messageType = MMS_TYPE_NOTIFICATION_IND,
                status = TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
            )

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = EmptyContactsResolver,
                    vaultTrashDao = dao,
                )

            val initialThreads = loader.loadThreadsReadOnly()
            assertEquals(listOf(PUBLIC_THREAD_ID), initialThreads.map { it.threadId })

            dao.deleteVaultedThreadsByIds(listOf(VAULT_THREAD_ID))
            val afterUnlock = loader.loadThreadsReadOnly()
            assertEquals(
                setOf(PUBLIC_THREAD_ID, VAULT_THREAD_ID, ALT_VAULT_THREAD_ID),
                afterUnlock.map { it.threadId }.toSet(),
            )
        }

    @Test
    fun `reconciler skips FTS insertion and deletes stale FTS rows for deferred vaulted NotificationInd`() =
        runTest {
            val dao = database.vaultTrashDao()
            dao.upsertVaultedThread(VaultedThreadEntity(VAULT_THREAD_ID, VAULT_SENDER, fakeClockMs - 10_000L))
            val mmsId =
                insertMmsRow(
                    threadId = VAULT_THREAD_ID,
                    sender = VAULT_SENDER,
                    subject = "SecretDeferredSubject",
                    messageType = MMS_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                )

            // Seed a stale PROVIDER_BACKED meta + FTS row simulating pre-fix sync.
            val staleMetaId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = VAULT_THREAD_ID,
                        address = VAULT_SENDER,
                        protocol = MessageProtocol.MMS,
                        providerMessageId = mmsId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = fakeClockMs,
                        isRead = false,
                        displayTitle = VAULT_SENDER,
                        previewSummary = "SecretDeferredSubject",
                        createdAtMillis = fakeClockMs,
                        updatedAtMillis = fakeClockMs,
                    ),
                )
            dao.upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = staleMetaId,
                    senderAddress = VAULT_SENDER,
                    displayTitle = VAULT_SENDER,
                    searchableBody = "SecretDeferredSubject",
                ),
            )

            val reconciler = buildReconciler()
            reconciler.reconcileWithProvider(ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId).toString())

            assertTrue("Active NotificationInd must stay in Telephony.Mms", mmsProvider.hasMmsRow(mmsId))
            assertNull(dao.findTombstoneByProviderId(MessageProtocol.MMS, mmsId))
            assertTrue(dao.searchProviderBackedMessages("SecretDeferredSubject*").isEmpty())
            assertEquals(0, countFtsRowsFor(staleMetaId))

            // Full sync also keeps FTS empty and preserves provider row.
            reconciler.reconcileWithProvider(null)
            assertTrue(mmsProvider.hasMmsRow(mmsId))
            assertEquals(0, countFtsRowsFor(staleMetaId))
        }

    @Test
    fun `deferred vaulted NotificationInd stays hidden offline then auto-vaults on RetrieveConf recovery`() =
        runTest {
            val dao = database.vaultTrashDao()
            dao.upsertVaultedThread(VaultedThreadEntity(VAULT_THREAD_ID, VAULT_SENDER, fakeClockMs - 10_000L))
            val mmsId =
                insertMmsRow(
                    threadId = VAULT_THREAD_ID,
                    sender = VAULT_SENDER,
                    subject = "RecoveredSecretSubject",
                    messageType = MMS_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                )

            val coordinator = buildCoordinator(buildReconciler())
            val mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = mmsUri,
                    senderAddress = VAULT_SENDER,
                    subject = "RecoveredSecretSubject",
                    previewText = "RecoveredSecretSubject",
                    retryableDownloadPending = true,
                    subId = 1,
                    threadId = VAULT_THREAD_ID,
                    receivedAtEpochMs = fakeClockMs,
                ),
            )
            assertTrue(mmsProvider.hasMmsRow(mmsId))
            assertTrue(dao.searchProviderBackedMessages("RecoveredSecretSubject*").isEmpty())

            // Simulate online download converting NotificationInd into RetrieveConf.
            mmsProvider.update(
                mmsUri,
                ContentValues().apply {
                    put(Telephony.Mms.MESSAGE_TYPE, MMS_TYPE_RETRIEVE_CONF)
                    put(Telephony.Mms.STATUS, TelephonyCustodyContract.MMS_STATUS_UNSTARTED)
                },
                null,
                null,
            )
            coordinator.processInboundMms(
                InboundMmsPostPersistenceRequest(
                    mmsUri = mmsUri,
                    senderAddress = VAULT_SENDER,
                    subject = "RecoveredSecretSubject",
                    previewText = "Downloaded body",
                    retryableDownloadPending = false,
                    subId = 1,
                    threadId = VAULT_THREAD_ID,
                    receivedAtEpochMs = fakeClockMs + 5_000L,
                ),
            )

            assertFalse("Completed vaulted MMS must be removed from Telephony.Mms", mmsProvider.hasMmsRow(mmsId))
            assertNotNull(dao.findTombstoneByProviderId(MessageProtocol.MMS, mmsId))
            assertEquals(1, countVaultOwnedMms())
        }

    @Test
    fun `state machine and reconciler vault permanent-failure and expired NotificationInd rows`() =
        runTest {
            val dao = database.vaultTrashDao()
            dao.upsertVaultedThread(VaultedThreadEntity(VAULT_THREAD_ID, VAULT_SENDER, fakeClockMs - 10_000L))

            val activeId =
                insertMmsRow(
                    threadId = VAULT_THREAD_ID,
                    sender = VAULT_SENDER,
                    subject = "Still retryable",
                    messageType = MMS_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                    expirySeconds = (fakeClockMs / 1_000L) + 3_600L,
                )
            val permFailId =
                insertMmsRow(
                    threadId = VAULT_THREAD_ID,
                    sender = VAULT_SENDER,
                    subject = "Permanent failure",
                    messageType = MMS_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE,
                    expirySeconds = (fakeClockMs / 1_000L) + 3_600L,
                )
            val expiredId =
                insertMmsRow(
                    threadId = VAULT_THREAD_ID,
                    sender = VAULT_SENDER,
                    subject = "Expired notice",
                    messageType = MMS_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_UNSTARTED,
                    expirySeconds = (fakeClockMs / 1_000L) - 60L,
                )

            val reconciler = buildReconciler()
            reconciler.reconcileWithProvider(null)

            assertTrue("Active NotificationInd remains in provider", mmsProvider.hasMmsRow(activeId))
            assertFalse("Permanent-failure NotificationInd must be vaulted", mmsProvider.hasMmsRow(permFailId))
            assertFalse("Expired NotificationInd must be vaulted", mmsProvider.hasMmsRow(expiredId))
            assertNotNull(dao.findTombstoneByProviderId(MessageProtocol.MMS, permFailId))
            assertNotNull(dao.findTombstoneByProviderId(MessageProtocol.MMS, expiredId))
            assertEquals(2, countVaultOwnedMms())
        }

    @Test
    fun `fallback download completion vaults expired NotificationInd on failure`() =
        runTest {
            val dao = database.vaultTrashDao()
            dao.upsertVaultedThread(VaultedThreadEntity(VAULT_THREAD_ID, VAULT_SENDER, fakeClockMs - 10_000L))
            val mmsId =
                insertMmsRow(
                    threadId = VAULT_THREAD_ID,
                    sender = VAULT_SENDER,
                    subject = "Expired fallback download",
                    messageType = MMS_TYPE_NOTIFICATION_IND,
                    status = TelephonyCustodyContract.MMS_STATUS_UNSTARTED,
                    expirySeconds = (fakeClockMs / 1_000L) - 120L,
                )
            val handler =
                InboundMmsPersistenceHandler(
                    context = app,
                    smsTransportGateway = NoOpSmsGateway,
                    mobileDataChecker =
                        object : MobileDataAvailabilityChecker {
                            override fun isMobileDataAvailable(): Boolean = true
                        },
                    postPersistenceCoordinator = buildCoordinator(buildReconciler()),
                )

            val result =
                handler.markMmsDownloadCompletedSuspend(
                    mmsId = mmsId,
                    stagingUri = null,
                    subId = 1,
                    receivedAtEpochMs = fakeClockMs,
                )

            assertFalse(result)
            assertFalse("Expired vaulted NotificationInd must be archived and deleted", mmsProvider.hasMmsRow(mmsId))
            assertNotNull(dao.findTombstoneByProviderId(MessageProtocol.MMS, mmsId))
            assertEquals(1, countVaultOwnedMms())
        }

    @Test
    fun `primary MmsTransportCoordinator vaults NotificationInd on permanent download failure`() =
        runTest {
            val dao = database.vaultTrashDao()
            dao.upsertVaultedThread(VaultedThreadEntity(VAULT_THREAD_ID, VAULT_SENDER, fakeClockMs - 10_000L))
            val coordinator = buildPrimaryMmsCoordinator(buildCoordinator(buildReconciler()))
            val wapPushBytes =
                MmsPduCodec.encode(
                    NotificationIndPdu(
                        transactionId = "tx-n932-perm-fail",
                        contentLocation = "http://mmsc.example.net/mms/n932",
                        messageSizeBytes = 2048L,
                        expirySeconds = 3_600L,
                        from = MmsAddress(VAULT_SENDER),
                        subject = MmsEncodedText("Vaulted permanent fail"),
                    ),
                )

            val outcome = coordinator.handleInboundWapPushSuspend(wapPushBytes, subscriptionId = 1, autoDownload = true)
            assertTrue(outcome is InboundWapPushOutcome.DownloadStarted)
            val started = outcome as InboundWapPushOutcome.DownloadStarted

            // Simulate permanent carrier failure (HTTP 410 Gone is non-retryable).
            coordinator.onPendingIntentResultSuspend(
                transferId = started.transferId,
                resultCode = SmsManager.MMS_ERROR_HTTP_FAILURE,
                responseData = null,
                httpStatusCode = 410,
                transferMetadata = null,
            )

            assertFalse(
                "Permanent-failure vaulted NotificationInd must be removed from provider",
                mmsProvider.hasMmsRow(started.notificationMmsId),
            )
            assertNotNull(dao.findTombstoneByProviderId(MessageProtocol.MMS, started.notificationMmsId))
            assertEquals(1, countVaultOwnedMms())
        }

    private fun buildPrimaryMmsCoordinator(
        postPersistenceCoordinator: InboundMessagePostPersistenceCoordinator,
    ): DefaultMmsTransportCoordinator {
        val providerInfo =
            ProviderInfo().apply {
                authority = MmsPduFileProvider.authorityFor(app)
                exported = false
                grantUriPermissions = true
            }
        Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)
        val accessGuard = authorizedGuard()
        val stagingStore =
            MmsPduStagingStore(
                context = app,
                uriResolver = { ctx, file ->
                    FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
                },
                clockEpochMs = { fakeClockMs },
            )
        val lifecycleHooks =
            DefaultMmsTransferLifecycleHooks(
                notificationDispatcher = NoOpNotificationDispatcher,
                backgroundInboxSorter = NoOpInboxSorter,
                postPersistenceCoordinator = postPersistenceCoordinator,
                hookDispatcher = Dispatchers.Unconfined,
            )
        return DefaultMmsTransportCoordinator(
            context = app,
            accessGuard = accessGuard,
            carrierConfigResolver = AndroidMmsCarrierConfigResolver(FakeMmsSmsManagerGateway),
            attachmentPreparer = MmsAttachmentPreparer(),
            stagingStore = stagingStore,
            pruneScheduler = NoOpPruneScheduler,
            persistenceAdapter = AndroidMmsProviderPersistenceAdapter(app, accessGuard),
            smsManagerGateway = FakeMmsSmsManagerGateway,
            logger = PrivacySafeLogger(),
            clockEpochMs = { fakeClockMs },
            transferJournal = SharedPreferencesMmsTransferJournal(app),
            lifecycleHooks = lifecycleHooks,
            vaultTrashDaoProvider = { database.vaultTrashDao() },
        )
    }

    private fun buildStateMachine(): VaultTrashStateMachine =
        VaultTrashStateMachine(
            dao = database.vaultTrashDao(),
            providerGateway = AndroidTelephonyProviderGateway(app),
            attachmentCrypto =
                TinkStreamingAttachmentCrypto(
                    appFilesDir = tempFolder.newFolder("vault_n932_${System.nanoTime()}"),
                    keyWrapper = EphemeralAesGcmKeyWrapper(),
                ),
            clockMillis = { fakeClockMs },
        )

    private fun buildReconciler(stateMachine: VaultTrashStateMachine = buildStateMachine()): TelephonySyncReconciler =
        TelephonySyncReconciler(
            dao = database.vaultTrashDao(),
            providerGateway = AndroidTelephonyProviderGateway(app),
            stateMachine = stateMachine,
            clockMillis = { fakeClockMs },
        )

    private fun buildCoordinator(reconciler: TelephonySyncReconciler): InboundMessagePostPersistenceCoordinator =
        InboundMessagePostPersistenceCoordinator(
            context = app,
            notificationDispatcher = NoOpNotificationDispatcher,
            backgroundInboxSorter = NoOpInboxSorter,
            notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
            telephonySyncReconciler = reconciler,
            threadTriageStateDao = database.threadTriageStateDao(),
            vaultTrashDao = database.vaultTrashDao(),
            isUserUnlocked = { true },
        )

    @Suppress("LongParameterList")
    private fun insertMmsRow(
        threadId: Long,
        sender: String,
        subject: String,
        messageType: Int,
        status: Int,
        expirySeconds: Long = (fakeClockMs / 1_000L) + 86_400L,
    ): Long {
        val uri =
            mmsProvider.insert(
                Telephony.Mms.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Mms.THREAD_ID, threadId)
                    put(Telephony.Mms.DATE, fakeClockMs / 1_000L)
                    put(Telephony.Mms.READ, 0)
                    put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                    put(Telephony.Mms.MESSAGE_TYPE, messageType)
                    put(Telephony.Mms.STATUS, status)
                    put(Telephony.Mms.EXPIRY, expirySeconds)
                    put(Telephony.Mms.SUBJECT, subject)
                },
            )
        val mmsId = ContentUris.parseId(uri)
        mmsProvider.insert(
            Uri.parse("content://mms/$mmsId/addr"),
            ContentValues().apply {
                put(Telephony.Mms.Addr.ADDRESS, sender)
                put(Telephony.Mms.Addr.TYPE, MMS_ADDR_TYPE_FROM)
                put(Telephony.Mms.Addr.CHARSET, 106)
            },
        )
        return mmsId
    }

    private fun countFtsRowsFor(rowId: Long): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM message_search_fts WHERE rowid = $rowId")
            .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    private fun countVaultOwnedMms(): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM message_meta WHERE protocol = 'MMS' AND storage_state = 'VAULT_OWNED'")
            .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState: StateFlow<OnboardingCompletionState> =
                        MutableStateFlow(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit
                },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = app.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
        )

    private object NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() = Unit
    }

    private object NoOpPruneScheduler : MmsStagedFilePruneScheduler {
        override fun scheduleOrphanPrune(
            initialDelayMinutes: Long,
            maxAgeMillis: Long,
        ) = Unit
    }

    private object NoOpSmsGateway : SmsTransportGateway {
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

    private object FakeMmsSmsManagerGateway : MmsSmsManagerGateway {
        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) = Unit

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = null
    }

    private object NoOpNotificationDispatcher : SmsNotificationDispatcher {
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
        ) = Unit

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
        ): Boolean = true
    }

    class SelectionAwareMmsProvider : ContentProvider() {
        private val nextMmsId = AtomicLong(200L)
        private val nextAddrId = AtomicLong(900L)
        private val mmsRows = ConcurrentHashMap<Long, ContentValues>()
        private val addrRows = ConcurrentHashMap<Long, MutableList<ContentValues>>()

        fun reset() {
            mmsRows.clear()
            addrRows.clear()
        }

        fun hasMmsRow(mmsId: Long): Boolean = mmsRows.containsKey(mmsId)

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val copy = values?.let(::ContentValues) ?: ContentValues()
            val segments = uri.pathSegments.orEmpty()
            return if (segments.size == 2 && segments[1] == "addr") {
                val mmsId = segments[0].toLong()
                val addrId = nextAddrId.incrementAndGet()
                copy.put(BaseColumns._ID, addrId)
                copy.put(Telephony.Mms.Addr.MSG_ID, mmsId)
                addrRows.computeIfAbsent(mmsId) { mutableListOf() }.add(copy)
                ContentUris.withAppendedId(uri, addrId)
            } else {
                val mmsId = nextMmsId.incrementAndGet()
                copy.put(BaseColumns._ID, mmsId)
                mmsRows[mmsId] = copy
                ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val mmsId = uri.pathSegments.singleOrNull()?.toLongOrNull() ?: return 0
            val existing = mmsRows[mmsId] ?: return 0
            values?.let { existing.putAll(it) }
            return 1
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val singleId = uri.pathSegments.singleOrNull()?.toLongOrNull()
            if (singleId != null) {
                addrRows.remove(singleId)
                return if (mmsRows.remove(singleId) != null) 1 else 0
            }
            if (!selection.isNullOrBlank() && selection.contains("_id IN")) {
                val ids =
                    if (!selectionArgs.isNullOrEmpty()) {
                        selectionArgs.mapNotNull { it.toLongOrNull() }
                    } else {
                        Regex("\\d+").findAll(selection).mapNotNull { it.value.toLongOrNull() }.toList()
                    }
                var deleted = 0
                for (id in ids) {
                    addrRows.remove(id)
                    if (mmsRows.remove(id) != null) deleted++
                }
                return deleted
            }
            return 0
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments.orEmpty()
            val rawRows =
                when {
                    segments.size == 2 && segments[1] == "addr" ->
                        addrRows[segments[0].toLongOrNull()].orEmpty()
                    segments.size == 1 && segments[0] == "addr" ->
                        addrRows.values.flatten()
                    segments.size == 1 && segments[0].toLongOrNull() != null ->
                        mmsRows[segments[0].toLong()]?.let(::listOf).orEmpty()
                    else -> filterMmsRows(selection, selectionArgs)
                }
            val cols = projection ?: arrayOf(BaseColumns._ID)
            return MatrixCursor(cols).apply {
                for (row in rawRows) {
                    addRow(Array<Any?>(cols.size) { idx -> row.get(cols[idx]) })
                }
            }
        }

        private fun filterMmsRows(
            selection: String?,
            selectionArgs: Array<out String>?,
        ): List<ContentValues> {
            val sorted = mmsRows.values.sortedBy { it.getAsLong(BaseColumns._ID) ?: 0L }
            if (selection.isNullOrBlank()) return sorted
            if (selection.contains("_id > ?") && !selectionArgs.isNullOrEmpty()) {
                val threshold = selectionArgs.last().toLongOrNull() ?: 0L
                return sorted.filter { (it.getAsLong(BaseColumns._ID) ?: 0L) > threshold }
            }
            return sorted
        }

        override fun getType(uri: Uri): String? = null
    }

    private companion object {
        const val BASE_NOW_MS = 1_750_000_500_000L
        const val PUBLIC_THREAD_ID = 700L
        const val VAULT_THREAD_ID = 701L
        const val ALT_VAULT_THREAD_ID = 702L
        const val PUBLIC_SENDER = "+919800009320"
        const val VAULT_SENDER = "+919800009321"
        const val MMS_TYPE_NOTIFICATION_IND = 130
        const val MMS_TYPE_RETRIEVE_CONF = 132
        const val MMS_ADDR_TYPE_FROM = 137
    }
}
