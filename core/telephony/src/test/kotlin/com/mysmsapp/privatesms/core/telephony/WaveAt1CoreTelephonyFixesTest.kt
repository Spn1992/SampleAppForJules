package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import android.telephony.SmsMessage
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.PersistedDeliveryTrackerState
import com.mysmsapp.privatesms.core.telephony.custody.PersistedSendTrackerState
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsCompletedEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAt1CoreTelephonyFixesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        Robolectric.setupContentProvider(WaveAt1InsertProvider::class.java, "sms")
        Robolectric.setupContentProvider(WaveAt1InsertProvider::class.java, "mms")
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `VaultTrashStateMachine uses batch DAO queries and indexed vault existence checks during bulk moves and purges`() =
        runTest {
            val countingDao = CountingVaultTrashDao(database.vaultTrashDao())
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms"))
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
            val stateMachine =
                VaultTrashStateMachine(
                    dao = countingDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { 1_750_000_000_000L },
                )

            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { 1_750_000_000_000L },
                )

            provider.seedSms(address = "+919800001111", body = "Vault secret one")
            provider.seedSms(address = "+919800001111", body = "Vault secret two")
            provider.seedSms(address = "+919800002222", body = "Trash item three")
            reconciler.reconcileWithProvider()
            val activeMetas = countingDao.getMessagesByState(MessageStorageState.PROVIDER_BACKED)
            assertEquals(3, activeMetas.size)
            val meta1 = stateMachine.lockToVault(activeMetas.take(2).map { it.messageMetaId }).map { it.messageMetaId }
            val meta3 = stateMachine.moveToTrash(listOf(activeMetas.last().messageMetaId)).map { it.messageMetaId }

            countingDao.resetCounters()
            stateMachine.moveToTrash(listOf(meta1.first()))
            stateMachine.purgeVaultMessagesPermanently(listOf(meta1.last()))
            stateMachine.emptyRecycleBin()

            assertTrue(countingDao.batchMetaCalls > 0)
            assertTrue(countingDao.batchTombstoneCalls > 0)
            assertTrue(countingDao.batchArchivedSmsCalls > 0)
            assertTrue(countingDao.batchDeleteMetaAndFtsCalls > 0)
            assertTrue(countingDao.existsVaultCalls > 0)
            assertEquals(0, countingDao.singleMetaCalls)
            assertEquals(0, countingDao.singleTombstoneCalls)
            assertEquals(0, countingDao.singleArchivedSmsCalls)
            assertEquals(0, countingDao.singleDeleteFtsCalls)
            assertEquals(0, countingDao.fullVaultStateScans)
            assertTrue(meta3.isNotEmpty())
        }

    @Test
    fun `emptyRecycleBin queries only message IDs without calling getMessagesByState on populated and empty bins`() =
        runTest {
            val countingDao = CountingVaultTrashDao(database.vaultTrashDao())
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_empty_bin"))
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files_empty_bin"), EphemeralAesGcmKeyWrapper())
            val stateMachine =
                VaultTrashStateMachine(
                    dao = countingDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { 1_750_000_000_000L },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = countingDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { 1_750_000_000_000L },
                )

            // Empty Recycle Bin case: returns 0 without calling getMessagesByState or batch row fetch.
            countingDao.resetCounters()
            val emptyBinPurged = stateMachine.emptyRecycleBin()
            assertEquals(0, emptyBinPurged)
            assertEquals(0, countingDao.getMessagesByStateCalls)
            assertEquals(1, countingDao.getMessageIdsByStateCalls)
            assertEquals(0, countingDao.batchMetaCalls)

            // Populate inbox, vault, and trash messages.
            provider.seedSms(address = "+919800001001", body = "Keep in inbox")
            provider.seedSms(address = "+919800001002", body = "Keep in vault")
            provider.seedSms(address = "+919800001003", body = "Trash message 1")
            provider.seedSms(address = "+919800001004", body = "Trash message 2")
            reconciler.reconcileWithProvider()

            val activeMetas = database.vaultTrashDao().getMessagesByState(MessageStorageState.PROVIDER_BACKED)
            assertEquals(4, activeMetas.size)
            val vaultId = stateMachine.lockToVault(listOf(activeMetas[1].messageMetaId)).single().messageMetaId
            val trashIds = stateMachine.moveToTrash(activeMetas.drop(2).map { it.messageMetaId }).map { it.messageMetaId }
            assertEquals(2, trashIds.size)

            // Populated Recycle Bin case: purges all trashed rows via ID-only query, never getMessagesByState.
            countingDao.resetCounters()
            val purgedCount = stateMachine.emptyRecycleBin()
            assertEquals(2, purgedCount)
            assertEquals(0, countingDao.getMessagesByStateCalls)
            assertEquals(1, countingDao.getMessageIdsByStateCalls)
            assertTrue(countingDao.batchMetaCalls > 0)
            assertEquals(emptyList<Long>(), database.vaultTrashDao().getMessageIdsByState(MessageStorageState.TRASH_OWNED))
            assertEquals(listOf(vaultId), database.vaultTrashDao().getMessageIdsByState(MessageStorageState.VAULT_OWNED))
            assertEquals(1, database.vaultTrashDao().getMessageIdsByState(MessageStorageState.PROVIDER_BACKED).size)

            // Calling emptyRecycleBin again on the now-empty bin returns 0 and avoids getMessagesByState.
            countingDao.resetCounters()
            val secondPurgedCount = stateMachine.emptyRecycleBin()
            assertEquals(0, secondPurgedCount)
            assertEquals(0, countingDao.getMessagesByStateCalls)
            assertEquals(1, countingDao.getMessageIdsByStateCalls)
            assertEquals(0, countingDao.batchMetaCalls)
        }

    @Test
    fun `inbound SMS, MMS, and MMS transfer hooks flag phishing and propagate phishingBanner`() =
        runTest {
            val dispatcher = WaveAt1RecordingDispatcher()
            val privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())
            val phishingText =
                "URGENT: Your KYC expired and account will be blocked. Share OTP 482910 at http://198.51.100.42/kyc-login"
            val smsHandler = buildSmsHandler(dispatcher, privacyFilter)
            val mmsHandler = buildMmsHandler(dispatcher, privacyFilter)
            val transferHooks = buildMmsTransferHooks(dispatcher, privacyFilter)

            persistSingleSms(smsHandler, "VM-SBIALT-P", phishingText, 1_750_000_001_000L)
            mmsHandler.persistAndDownloadInboundMmsSuspend(
                wapPushPduBytes = buildMmsNotifPdu(from = "VM-SBIALT-P", subject = phishingText),
                subId = 1,
            )
            transferHooks.onInboundMmsCompletedSuspend(
                InboundMmsCompletedEvent(
                    mmsId = 42L,
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 42L),
                    subscriptionId = 1,
                    threadId = 99L,
                    senderAddress = "VM-SBIALT-P",
                    subject = "Account Alert",
                    textSnippet = phishingText,
                    receivedAtEpochMs = 1_750_000_002_000L,
                ),
            )

            assertEquals(1, dispatcher.smsCalls.size)
            assertTrue(dispatcher.smsCalls[0].isScamFlagged)
            assertNotNull(dispatcher.smsCalls[0].routingOptions.phishingBanner)
            assertEquals(2, dispatcher.mmsCalls.size)
            assertTrue(dispatcher.mmsCalls.all { it.isScamFlagged && it.routingOptions.phishingBanner != null })
        }

    @Test
    fun `inbound SMS, MMS, and transfer hooks apply saved sender and keyword rules to notification categoryOverride`() =
        runTest {
            val sender = "+919800007777"
            seedPromoRules(database, sender)
            val dispatcher = WaveAt1RecordingDispatcher()
            val privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())
            val smsHandler = buildSmsHandler(dispatcher, privacyFilter)
            val mmsHandler = buildMmsHandler(dispatcher, privacyFilter)
            val transferHooks = buildMmsTransferHooks(dispatcher, privacyFilter)

            persistSingleSms(smsHandler, sender, "Hello from overridden sender", 1_750_000_010_000L)
            mmsHandler.persistAndDownloadInboundMmsSuspend(
                wapPushPduBytes = buildMmsNotifPdu(from = "+919800008888", subject = "Exclusive FLASHDEAL today"),
                subId = 1,
            )
            transferHooks.onInboundMmsCompletedSuspend(
                InboundMmsCompletedEvent(
                    mmsId = 43L,
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 43L),
                    subscriptionId = 1,
                    threadId = 101L,
                    senderAddress = sender,
                    subject = "Quick note",
                    textSnippet = "Plain message body",
                    receivedAtEpochMs = 1_750_000_011_000L,
                ),
            )

            assertEquals(SmsCategory.PROMOTIONS, dispatcher.smsCalls.single().category)
            assertEquals(
                SmsCategory.PROMOTIONS,
                dispatcher.smsCalls
                    .single()
                    .routingOptions.categoryOverride,
            )
            assertEquals(2, dispatcher.mmsCalls.size)
            assertTrue(dispatcher.mmsCalls.all { it.category == SmsCategory.PROMOTIONS })
            assertTrue(dispatcher.mmsCalls.all { it.routingOptions.categoryOverride == SmsCategory.PROMOTIONS })
        }

    @Test
    fun `inbound SMS, MMS, and transfer hooks suppress notifications for muted senders`() =
        runTest {
            val normalizer = SenderAddressNormalizer()
            val mutedSender = "+919800006666"
            database.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:${normalizer.normalize(mutedSender)}",
                    isMuted = true,
                    updatedAtMillis = 1_750_000_000_000L,
                ),
            )
            val dispatcher = WaveAt1RecordingDispatcher()
            val privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())
            val smsHandler = buildSmsHandler(dispatcher, privacyFilter)
            val mmsHandler = buildMmsHandler(dispatcher, privacyFilter)
            val transferHooks = buildMmsTransferHooks(dispatcher, privacyFilter)

            persistSingleSms(smsHandler, mutedSender, "Are you free?", 1_750_000_020_000L)
            mmsHandler.persistAndDownloadInboundMmsSuspend(
                wapPushPduBytes = buildMmsNotifPdu(from = mutedSender, subject = "Photo"),
                subId = 1,
            )
            transferHooks.onInboundMmsCompletedSuspend(
                InboundMmsCompletedEvent(
                    mmsId = 44L,
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 44L),
                    subscriptionId = 1,
                    threadId = 202L,
                    senderAddress = mutedSender,
                    subject = "Photo",
                    textSnippet = "See attached",
                    receivedAtEpochMs = 1_750_000_021_000L,
                ),
            )

            assertTrue(dispatcher.smsCalls.isEmpty())
            assertTrue(dispatcher.mmsCalls.isEmpty())
        }

    @Test
    fun `DefaultMmsTransferLifecycleHooks quarantines unknown senders and respects TrustedSenderDao allowlist`() =
        runTest {
            val normalizer = SenderAddressNormalizer()
            val dispatcher = WaveAt1RecordingDispatcher()
            val privacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao())
            val quarantinePrefs = TelephonyMetadataPreferenceReader.fixed(quarantineUnknownSendersEnabled = true)
            val transferHooks = buildMmsTransferHooks(dispatcher, privacyFilter, preferenceReader = quarantinePrefs)
            val unknownSender = "+919800005555"
            val trustedSender = "+919800004444"
            database.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "trusted-1",
                    displayAddress = trustedSender,
                    normalizedAddress = normalizer.normalize(trustedSender),
                    createdAtEpochMillis = 1_750_000_000_000L,
                    updatedAtEpochMillis = 1_750_000_000_000L,
                ),
            )

            transferHooks.onInboundMmsCompletedSuspend(
                InboundMmsCompletedEvent(
                    mmsId = 50L,
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 50L),
                    subscriptionId = 1,
                    threadId = 301L,
                    senderAddress = unknownSender,
                    subject = "Unknown promo",
                    textSnippet = "Hi stranger",
                    receivedAtEpochMs = 1_750_000_030_000L,
                ),
            )
            transferHooks.onInboundMmsCompletedSuspend(
                InboundMmsCompletedEvent(
                    mmsId = 51L,
                    mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 51L),
                    subscriptionId = 1,
                    threadId = 302L,
                    senderAddress = trustedSender,
                    subject = "Trusted update",
                    textSnippet = "Hello from trusted sender",
                    receivedAtEpochMs = 1_750_000_031_000L,
                ),
            )

            assertEquals(1, dispatcher.mmsCalls.size)
            assertEquals("Trusted update", dispatcher.mmsCalls.single().subject)
            val triage = database.threadTriageStateDao().getByThreadKey("thread:301")
            assertNotNull(triage)
            assertTrue(triage?.isArchived == true)
            assertTrue(triage?.isMuted == true)
            val quarantinedMeta = database.passbookDao().getSmsById("mms:50")
            assertNotNull(quarantinedMeta)
            assertEquals(unknownSender, quarantinedMeta?.senderAddress)
        }

    @Test
    fun `OutboundSmsCustodyHandler defers SharedPreferences tracker restoration until first tracker operation`() =
        runTest {
            val trackerStore = CountingOutboundTrackerStore()
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = WaveAt1NoOpTransportGateway(),
                    notificationDispatcher = WaveAt1RecordingDispatcher(),
                    providerStore = TelephonySmsProviderStore(context, WaveAt1NoOpInboxSorter()),
                    trackerStore = trackerStore,
                )

            assertEquals(0, trackerStore.loadSendCalls)
            assertEquals(0, trackerStore.loadDeliveryCalls)

            handler.onSendStatusResultSuspend(
                smsUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, 77L),
                recipient = "+919800001234",
                partIndex = 0,
                totalParts = 1,
                resultCode = Activity.RESULT_OK,
            )

            assertEquals(1, trackerStore.loadSendCalls)
            assertEquals(1, trackerStore.loadDeliveryCalls)
        }

    @Test
    fun `OutboundSmsCustodyHandler runs cold restore once under concurrent suspend and non-suspend calls`() =
        runBlocking {
            val loadStarted = CountDownLatch(1)
            val allowFinish = CountDownLatch(1)
            val loadSendCalls = AtomicInteger(0)
            val loadDeliveryCalls = AtomicInteger(0)
            val smsUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, 88L)
            val trackerStore =
                object : OutboundSmsTrackerStore {
                    override fun loadAllSendTrackers(): Map<String, PersistedSendTrackerState> {
                        loadSendCalls.incrementAndGet()
                        loadStarted.countDown()
                        assertTrue("Timed out waiting to release cold restore gate", allowFinish.await(5, TimeUnit.SECONDS))
                        return mapOf(
                            smsUri.toString() to
                                PersistedSendTrackerState(
                                    totalParts = 2,
                                    succeededParts = setOf(0),
                                ),
                        )
                    }

                    override fun saveSendTracker(
                        trackerKey: String,
                        state: PersistedSendTrackerState,
                    ) = Unit

                    override fun removeSendTracker(trackerKey: String) = Unit

                    override fun loadAllDeliveryTrackers(): Map<String, PersistedDeliveryTrackerState> {
                        loadDeliveryCalls.incrementAndGet()
                        return emptyMap()
                    }

                    override fun saveDeliveryTracker(
                        trackerKey: String,
                        state: PersistedDeliveryTrackerState,
                    ) = Unit

                    override fun removeDeliveryTracker(trackerKey: String) = Unit
                }

            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = WaveAt1NoOpTransportGateway(),
                    notificationDispatcher = WaveAt1RecordingDispatcher(),
                    providerStore = TelephonySmsProviderStore(context, WaveAt1NoOpInboxSorter()),
                    trackerStore = trackerStore,
                )

            assertEquals(0, loadSendCalls.get())
            assertEquals(0, loadDeliveryCalls.get())

            withContext(Dispatchers.IO) {
                val firstSuspend =
                    async {
                        handler.onSendStatusResultSuspend(
                            smsUri = smsUri,
                            recipient = "+919800008888",
                            partIndex = 1,
                            totalParts = 2,
                            resultCode = Activity.RESULT_OK,
                        )
                    }
                assertTrue("Timed out waiting for cold restore to start", loadStarted.await(5, TimeUnit.SECONDS))

                val concurrentSuspend =
                    (0 until 4).map { idx ->
                        async {
                            handler.onDeliveryStatusResultSuspend(
                                smsUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, 200L + idx),
                                partIndex = 0,
                                totalParts = 1,
                                providerDeliveryStatus = Telephony.Sms.STATUS_COMPLETE,
                            )
                        }
                    }
                val concurrentNonSuspend =
                    (0 until 2).map { idx ->
                        async {
                            handler.onDeliveryStatusResultSuspend(
                                smsUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, 300L + idx),
                                partIndex = 0,
                                totalParts = 1,
                                providerDeliveryStatus = Telephony.Sms.STATUS_COMPLETE,
                            )
                        }
                    }

                allowFinish.countDown()
                (listOf(firstSuspend) + concurrentSuspend + concurrentNonSuspend).awaitAll()
            }

            assertEquals(1, loadSendCalls.get())
            assertEquals(1, loadDeliveryCalls.get())
        }

    @Test
    fun `OutboundSmsCustodyHandler resets single-flight restore claim when initial disk load throws`() =
        runTest {
            val loadSendCalls = AtomicInteger(0)
            val loadDeliveryCalls = AtomicInteger(0)
            val removedSendKeys = mutableListOf<String>()
            val smsUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, 99L)
            val trackerStore =
                object : OutboundSmsTrackerStore {
                    override fun loadAllSendTrackers(): Map<String, PersistedSendTrackerState> {
                        val attempt = loadSendCalls.incrementAndGet()
                        if (attempt == 1) {
                            throw IllegalStateException("Simulated SharedPreferences read error")
                        }
                        return mapOf(
                            smsUri.toString() to
                                PersistedSendTrackerState(
                                    totalParts = 2,
                                    succeededParts = setOf(0),
                                ),
                        )
                    }

                    override fun saveSendTracker(
                        trackerKey: String,
                        state: PersistedSendTrackerState,
                    ) = Unit

                    override fun removeSendTracker(trackerKey: String) {
                        removedSendKeys += trackerKey
                    }

                    override fun loadAllDeliveryTrackers(): Map<String, PersistedDeliveryTrackerState> {
                        loadDeliveryCalls.incrementAndGet()
                        return emptyMap()
                    }

                    override fun saveDeliveryTracker(
                        trackerKey: String,
                        state: PersistedDeliveryTrackerState,
                    ) = Unit

                    override fun removeDeliveryTracker(trackerKey: String) = Unit
                }

            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = WaveAt1NoOpTransportGateway(),
                    notificationDispatcher = WaveAt1RecordingDispatcher(),
                    providerStore = TelephonySmsProviderStore(context, WaveAt1NoOpInboxSorter()),
                    trackerStore = trackerStore,
                )

            val firstFailure =
                runCatching {
                    handler.onSendStatusResultSuspend(
                        smsUri = smsUri,
                        recipient = "+919800009999",
                        partIndex = 1,
                        totalParts = 2,
                        resultCode = Activity.RESULT_OK,
                    )
                }.exceptionOrNull()
            assertTrue(firstFailure is IllegalStateException)
            assertEquals(1, loadSendCalls.get())
            assertEquals(0, loadDeliveryCalls.get())

            // Second call must retry restoration, observe restored part 0, and finalize the 2-part tracker
            handler.onSendStatusResultSuspend(
                smsUri = smsUri,
                recipient = "+919800009999",
                partIndex = 1,
                totalParts = 2,
                resultCode = Activity.RESULT_OK,
            )

            assertEquals(2, loadSendCalls.get())
            assertEquals(1, loadDeliveryCalls.get())
            assertEquals(listOf(smsUri.toString()), removedSendKeys)
        }

    private fun buildSmsHandler(
        dispatcher: WaveAt1RecordingDispatcher,
        privacyFilter: MessageNotificationPrivacyFilter,
    ): InboundSmsPersistenceHandler =
        InboundSmsPersistenceHandler(
            context = context,
            notificationDispatcher = dispatcher,
            backgroundInboxSorter = WaveAt1NoOpInboxSorter(),
            notificationPrivacyFilter = privacyFilter,
            contactsResolver = WaveAt1EmptyPermissionGrantedContactsResolver(),
            passbookDao = database.passbookDao(),
            threadTriageStateDao = database.threadTriageStateDao(),
            scopedMoveRuleDao = database.scopedMoveRuleDao(),
            keywordSortingRuleDao = database.keywordSortingRuleDao(),
            trustedSenderDao = database.trustedSenderDao(),
        )

    private fun buildMmsHandler(
        dispatcher: WaveAt1RecordingDispatcher,
        privacyFilter: MessageNotificationPrivacyFilter,
    ): InboundMmsPersistenceHandler =
        InboundMmsPersistenceHandler(
            context = context,
            smsTransportGateway = WaveAt1NoOpTransportGateway(),
            mobileDataChecker =
                object : MobileDataAvailabilityChecker {
                    override fun isMobileDataAvailable(): Boolean = false
                },
            postPersistenceCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = context,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = WaveAt1NoOpInboxSorter(),
                    notificationPrivacyFilter = privacyFilter,
                    contactsResolver = WaveAt1EmptyPermissionGrantedContactsResolver(),
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    keywordSortingRuleDao = database.keywordSortingRuleDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                ),
        )

    private fun buildMmsTransferHooks(
        dispatcher: WaveAt1RecordingDispatcher,
        privacyFilter: MessageNotificationPrivacyFilter,
        preferenceReader: TelephonyMetadataPreferenceReader = TelephonyMetadataPreferenceReader.defaultDisabled(),
    ): DefaultMmsTransferLifecycleHooks {
        val sorter = WaveAt1NoOpInboxSorter()
        return DefaultMmsTransferLifecycleHooks(
            notificationDispatcher = dispatcher,
            backgroundInboxSorter = sorter,
            postPersistenceCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = null,
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    notificationPrivacyFilter = privacyFilter,
                    contactsResolver = WaveAt1EmptyPermissionGrantedContactsResolver(),
                    preferenceReader = preferenceReader,
                    passbookDao = database.passbookDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    scopedMoveRuleDao = database.scopedMoveRuleDao(),
                    keywordSortingRuleDao = database.keywordSortingRuleDao(),
                    trustedSenderDao = database.trustedSenderDao(),
                    isUserUnlocked = { true },
                ),
        )
    }
}

private suspend fun seedPromoRules(
    database: PrivateSmsDatabase,
    sender: String,
) {
    val normalized = SenderAddressNormalizer().normalize(sender)
    database.scopedMoveRuleDao().upsertRule(
        ScopedMoveRuleEntity(
            ruleId = "rule-sender-promo",
            normalizedSender = normalized,
            displaySender = sender,
            scope = RuleScope.ALL_NON_OTP.name,
            targetCategory = SmsCategory.PROMOTIONS.name,
            customFolderName = null,
            normalizedTemplateHash = "",
            scopedCompositeKey = "$normalized:${RuleScope.ALL_NON_OTP.name}",
            intentLabelsCsv = "",
            createdAtEpochMs = 1_750_000_000_000L,
            updatedAtEpochMs = 1_750_000_000_000L,
        ),
    )
    database.keywordSortingRuleDao().upsert(
        KeywordSortingRuleEntity(
            ruleId = "rule-kw-promo",
            keyword = "FLASHDEAL",
            targetCategory = SmsCategory.PROMOTIONS.name,
            matchMode = "CONTAINS",
            isEnabled = true,
            priority = 10,
            createdAtEpochMs = 1_750_000_000_000L,
            updatedAtEpochMs = 1_750_000_000_000L,
        ),
    )
}

private suspend fun persistSingleSms(
    handler: InboundSmsPersistenceHandler,
    sender: String,
    body: String,
    timestampMs: Long,
) {
    val sms = createSyntheticSmsMessage(sender, body)
    assertNotNull(handler.persistInboundSmsSuspend(arrayOf(sms), subId = 1, receivedAtEpochMs = timestampMs))
}

private fun buildMmsNotifPdu(
    from: String,
    subject: String,
): ByteArray =
    MmsPduCodec.encode(
        NotificationIndPdu(
            transactionId = "tx-wave-at1-${from.hashCode()}",
            contentLocation = "http://mmsc.example.net/mms/at1",
            messageSizeBytes = 2048L,
            expirySeconds = 86_400L,
            from = MmsAddress(from),
            subject = MmsEncodedText(subject),
        ),
    )

@Suppress("MagicNumber")
private fun createSyntheticSmsMessage(
    sender: String,
    body: String,
): SmsMessage {
    val out = ByteArrayOutputStream()
    out.write(0x00)
    out.write(0x04)
    val isPhone = sender.startsWith("+") || sender.all { it.isDigit() }
    if (isPhone) {
        val digits = sender.filter { it.isDigit() }
        out.write(digits.length)
        out.write(if (sender.startsWith("+")) 0x91 else 0x81)
        var i = 0
        while (i < digits.length) {
            val d1 = digits[i].digitToInt()
            val d2 = if (i + 1 < digits.length) digits[i + 1].digitToInt() else 0x0F
            out.write((d2 shl 4) or d1)
            i += 2
        }
    } else {
        val septets = sender.map { it.code and 0x7F }
        out.write((septets.size * 7 + 3) / 4)
        out.write(0xD0)
        out.write(packGsm7Bit(septets))
    }
    out.write(0x00)
    out.write(0x08)
    out.write(byteArrayOf(0x62, 0x21, 0x70, 0x01, 0x51, 0x03, 0x00))
    val ucs2 = body.toByteArray(Charsets.UTF_16BE)
    out.write(ucs2.size)
    out.write(ucs2)
    return SmsMessage.createFromPdu(out.toByteArray(), "3gpp")
}

@Suppress("MagicNumber")
private fun packGsm7Bit(septets: List<Int>): ByteArray {
    val out = ByteArrayOutputStream()
    var bitBuffer = 0
    var bitCount = 0
    for (septet in septets) {
        bitBuffer = bitBuffer or ((septet and 0x7F) shl bitCount)
        bitCount += 7
        while (bitCount >= 8) {
            out.write(bitBuffer and 0xFF)
            bitBuffer = bitBuffer ushr 8
            bitCount -= 8
        }
    }
    if (bitCount > 0) out.write(bitBuffer and 0xFF)
    return out.toByteArray()
}

private data class WaveAt1NotificationCall(
    val subject: String?,
    val category: SmsCategory?,
    val isScamFlagged: Boolean,
    val routingOptions: IncomingNotificationRoutingOptions,
)

private class WaveAt1RecordingDispatcher : SmsNotificationDispatcher {
    val smsCalls = mutableListOf<WaveAt1NotificationCall>()
    val mmsCalls = mutableListOf<WaveAt1NotificationCall>()

    override fun ensureChannelsRegistered() = Unit

    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
    ) {
        smsCalls += WaveAt1NotificationCall(null, null, false, IncomingNotificationRoutingOptions())
    }

    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
        otpMetadata: OtpNotificationMetadata,
        smartRepliesEnabled: Boolean,
        isScamFlagged: Boolean,
        routingOptions: IncomingNotificationRoutingOptions,
    ) {
        smsCalls += WaveAt1NotificationCall(null, category, isScamFlagged, routingOptions)
    }

    override fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
    ) {
        mmsCalls += WaveAt1NotificationCall(subject, null, false, IncomingNotificationRoutingOptions())
    }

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
        mmsCalls += WaveAt1NotificationCall(subject, category, isScamFlagged, routingOptions)
    }

    override fun notifyFailedMessage(
        messageUri: Uri?,
        recipient: String,
    ) = Unit
}

private class WaveAt1NoOpInboxSorter : BackgroundInboxSorter {
    override val sortingState: StateFlow<InboxSortingState> =
        MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

    override fun syncAuthorizationState() = Unit

    override fun startInitialSortIfAuthorized() = Unit
}

private class WaveAt1NoOpTransportGateway : SmsTransportGateway {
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

private class WaveAt1EmptyPermissionGrantedContactsResolver : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean = true

    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

    override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> = addresses.associateWith { null }

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}

private class CountingOutboundTrackerStore : OutboundSmsTrackerStore {
    var loadSendCalls = 0
    var loadDeliveryCalls = 0

    override fun loadAllSendTrackers(): Map<String, PersistedSendTrackerState> {
        loadSendCalls += 1
        return emptyMap()
    }

    override fun saveSendTracker(
        trackerKey: String,
        state: PersistedSendTrackerState,
    ) = Unit

    override fun removeSendTracker(trackerKey: String) = Unit

    override fun loadAllDeliveryTrackers(): Map<String, PersistedDeliveryTrackerState> {
        loadDeliveryCalls += 1
        return emptyMap()
    }

    override fun saveDeliveryTracker(
        trackerKey: String,
        state: PersistedDeliveryTrackerState,
    ) = Unit

    override fun removeDeliveryTracker(trackerKey: String) = Unit
}

private class CountingVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    var batchMetaCalls = 0
    var singleMetaCalls = 0
    var batchTombstoneCalls = 0
    var singleTombstoneCalls = 0
    var batchArchivedSmsCalls = 0
    var singleArchivedSmsCalls = 0
    var batchArchivedMmsCalls = 0
    var singleArchivedMmsCalls = 0
    var batchDeleteMetaAndFtsCalls = 0
    var singleDeleteFtsCalls = 0
    var existsVaultCalls = 0
    var fullVaultStateScans = 0
    var getMessagesByStateCalls = 0
    var getMessageIdsByStateCalls = 0

    fun resetCounters() {
        batchMetaCalls = 0
        singleMetaCalls = 0
        batchTombstoneCalls = 0
        singleTombstoneCalls = 0
        batchArchivedSmsCalls = 0
        singleArchivedSmsCalls = 0
        batchArchivedMmsCalls = 0
        singleArchivedMmsCalls = 0
        batchDeleteMetaAndFtsCalls = 0
        singleDeleteFtsCalls = 0
        existsVaultCalls = 0
        fullVaultStateScans = 0
        getMessagesByStateCalls = 0
        getMessageIdsByStateCalls = 0
    }

    override suspend fun getMessageMetaById(messageMetaId: Long): MessageMetaEntity? {
        singleMetaCalls += 1
        return delegate.getMessageMetaById(messageMetaId)
    }

    override suspend fun getMessageMetasByIds(ids: List<Long>): List<MessageMetaEntity> {
        batchMetaCalls += 1
        return delegate.getMessageMetasByIds(ids)
    }

    override suspend fun getTombstoneForMessage(messageMetaId: Long): SuppressionTombstoneEntity? {
        singleTombstoneCalls += 1
        return delegate.getTombstoneForMessage(messageMetaId)
    }

    override suspend fun getTombstonesByMessageMetaIds(messageMetaIds: List<Long>): List<SuppressionTombstoneEntity> {
        batchTombstoneCalls += 1
        return delegate.getTombstonesByMessageMetaIds(messageMetaIds)
    }

    override suspend fun getArchivedSms(messageMetaId: Long): ArchivedSmsEnvelopeEntity? {
        singleArchivedSmsCalls += 1
        return delegate.getArchivedSms(messageMetaId)
    }

    override suspend fun getArchivedSmsByIds(messageMetaIds: List<Long>): List<ArchivedSmsEnvelopeEntity> {
        batchArchivedSmsCalls += 1
        return delegate.getArchivedSmsByIds(messageMetaIds)
    }

    override suspend fun getArchivedMmsPdu(messageMetaId: Long): ArchivedMmsPduEntity? {
        singleArchivedMmsCalls += 1
        return delegate.getArchivedMmsPdu(messageMetaId)
    }

    override suspend fun getArchivedMmsPdusByIds(messageMetaIds: List<Long>): List<ArchivedMmsPduEntity> {
        batchArchivedMmsCalls += 1
        return delegate.getArchivedMmsPdusByIds(messageMetaIds)
    }

    override suspend fun deleteFtsEntry(messageMetaId: Long) {
        singleDeleteFtsCalls += 1
        delegate.deleteFtsEntry(messageMetaId)
    }

    override suspend fun deleteMessageMetasAndFtsByIds(ids: List<Long>) {
        batchDeleteMetaAndFtsCalls += 1
        delegate.deleteMessageMetasAndFtsByIds(ids)
    }

    override suspend fun findThreadIdsWithMessageState(
        threadIds: Collection<Long>,
        state: MessageStorageState,
    ): Set<Long> {
        if (state == MessageStorageState.VAULT_OWNED) existsVaultCalls += 1
        return delegate.findThreadIdsWithMessageState(threadIds, state)
    }

    override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
        getMessagesByStateCalls += 1
        if (state == MessageStorageState.VAULT_OWNED) fullVaultStateScans += 1
        return delegate.getMessagesByState(state)
    }

    override suspend fun getMessageIdsByState(state: MessageStorageState): List<Long> {
        getMessageIdsByStateCalls += 1
        return delegate.getMessageIdsByState(state)
    }
}

class WaveAt1InsertProvider : ContentProvider() {
    private var nextId = 1L

    override fun onCreate(): Boolean = true

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, nextId++)

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(projection ?: arrayOf(BaseColumns._ID))

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 1

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun getType(uri: Uri): String = "vnd.android-dir/mms-sms"
}
