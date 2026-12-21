package com.mysmsapp.privatesms.core.telephony

import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureMapper
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.manifest.HeadlessSmsSendService
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsRecoveryAction
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("TooManyFunctions")
class WaveN9OutboundSimResolutionTest {
    private lateinit var app: Application
    private lateinit var smsProvider: RecordingOutboundSmsProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(RecordingOutboundSmsProvider::class.java, "sms")
        smsProvider.clear()
    }

    @Test
    fun `OutboundSimResolver handles active pass-through, single-SIM fallback, ambiguity, zero SIMs, and missing permission`() {
        val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
        val sim2 = ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Jio", displayName = "SIM 2", isDefaultSms = false)

        val singleSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1), defaultSmsSubId = 11)
        val dualSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2), defaultSmsSubId = 11)
        val noSimProvider = FakeActiveSimProvider(hasPermission = true, sims = emptyList(), defaultSmsSubId = -1)
        val deniedPermissionProvider = FakeActiveSimProvider(hasPermission = false, sims = emptyList(), defaultSmsSubId = -1)

        assertEquals(OutboundSimResolution.Active(null), OutboundSimResolver.resolve(null, noSimProvider))
        assertEquals(
            OutboundSimResolution.Active(SubscriptionManager.INVALID_SUBSCRIPTION_ID),
            OutboundSimResolver.resolve(SubscriptionManager.INVALID_SUBSCRIPTION_ID, noSimProvider),
        )
        assertEquals(
            OutboundSimResolution.Active(SubscriptionManager.DEFAULT_SUBSCRIPTION_ID),
            OutboundSimResolver.resolve(SubscriptionManager.DEFAULT_SUBSCRIPTION_ID, noSimProvider),
        )
        assertEquals(OutboundSimResolution.Active(22), OutboundSimResolver.resolve(22, dualSimProvider))
        assertEquals(OutboundSimResolution.Active(11), OutboundSimResolver.resolve(99, singleSimProvider))
        assertEquals(OutboundSimResolution.Inactive, OutboundSimResolver.resolve(99, dualSimProvider))
        assertEquals(OutboundSimResolution.Inactive, OutboundSimResolver.resolve(99, noSimProvider))
        assertEquals(OutboundSimResolution.Active(99), OutboundSimResolver.resolve(99, deniedPermissionProvider))
    }

    @Test
    fun `OutboundSmsCustodyHandler falls back on single SIM and persists resolved subId for direct send and retry`() =
        runTest {
            val sim1 =
                ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
            val simProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1), defaultSmsSubId = 11)
            val gateway = RecordingSmsTransportGateway()
            val notifications = RecordingNotificationDispatcher()
            val handler = createOutboundSmsHandler(gateway, notifications, simProvider)

            // Direct send with stale subId 99 -> falls back to active subId 11 and persists 11 on outbox row.
            val sendResult = handler.sendAndPersistSmsSuspend(recipients = listOf("+919876543210"), body = "Hello", subId = 99)
            assertTrue(sendResult is OutboundSmsResult.Sent)
            val sent = sendResult as OutboundSmsResult.Sent
            assertEquals(11, sent.resolvedSubId)
            assertEquals(listOf(11), gateway.dispatchedSubIds)
            val insertedRow = smsProvider.rows[ContentUris.parseId(sent.messageUris.single())]!!
            assertEquals(11, insertedRow.subId)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, insertedRow.type)

            // Failed-SMS retry with stale stored row subId 88 -> falls back to active subId 11 and updates row subId.
            val failedUri = smsProvider.seedFailedRow(recipient = "+919876543210", body = "Retry body", subId = 88)
            val retryResult = handler.retryFailedSmsSuspend(smsUri = failedUri)
            assertTrue(retryResult is OutboundSmsResult.Sent)
            assertEquals(11, (retryResult as OutboundSmsResult.Sent).resolvedSubId)
            assertEquals(listOf(11, 11), gateway.dispatchedSubIds)
            val retriedRow = smsProvider.rows[ContentUris.parseId(failedUri)]!!
            assertEquals(11, retriedRow.subId)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, retriedRow.type)
        }

    @Test
    fun `OutboundSmsCustodyHandler rejects ambiguous multi-SIM and zero-SIM before SmsManager and persists failed row`() =
        runBlocking {
            val sim1 =
                ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
            val sim2 =
                ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Jio", displayName = "SIM 2", isDefaultSms = false)
            val dualSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2), defaultSmsSubId = 11)
            val gateway = RecordingSmsTransportGateway()
            val notifications = RecordingNotificationDispatcher()
            val handler = createOutboundSmsHandler(gateway, notifications, dualSimProvider)

            val result = handler.sendAndPersistSmsSuspend(recipients = listOf("+919876543210"), body = "Do not drop me", subId = 99)
            assertTrue(result is OutboundSmsResult.Failed)
            val failed = result as OutboundSmsResult.Failed
            assertEquals(SmsSendFailureReason.INACTIVE_SIM, failed.failureDetails?.reason)
            assertTrue("SmsManager gateway must not be invoked", gateway.dispatchedSubIds.isEmpty())
            assertEquals("Failed row must be persisted so message is never silently lost", 1, failed.failedUris.size)
            val failedRow = smsProvider.rows[ContentUris.parseId(failed.failedUris.single())]!!
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, failedRow.type)
            assertEquals(SmsSendFailureMapper.RESULT_INACTIVE_SUBSCRIPTION, failedRow.errorCode)

            // Retry with zero active SIMs also rejects before SmsManager without resetting row to outbox.
            val noSimHandler =
                createOutboundSmsHandler(
                    gateway = gateway,
                    notifications = notifications,
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = emptyList(), defaultSmsSubId = -1),
                )
            val retryUri = smsProvider.seedFailedRow(recipient = "+919876543210", body = "Retry me", subId = 99)
            val retryResult = noSimHandler.retryFailedSmsSuspend(smsUri = retryUri)
            assertTrue(retryResult is OutboundSmsResult.Failed)
            assertEquals(SmsSendFailureReason.INACTIVE_SIM, (retryResult as OutboundSmsResult.Failed).failureDetails?.reason)
            assertTrue(gateway.dispatchedSubIds.isEmpty())
            val persistedRetryRow = smsProvider.rows[ContentUris.parseId(retryUri)]!!
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, persistedRetryRow.type)
            assertEquals(SmsSendFailureMapper.RESULT_INACTIVE_SUBSCRIPTION, persistedRetryRow.errorCode)
        }

    @Test
    fun `NotificationActionReceiver handleReply records resolved active subId on inline reply`() =
        runBlocking {
            val sim1 =
                ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
            val simProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1), defaultSmsSubId = 11)
            val gateway = RecordingSmsTransportGateway()
            val notifications = RecordingNotificationDispatcher()
            val handler = createOutboundSmsHandler(gateway, notifications, simProvider)
            val receiver =
                NotificationActionReceiver(
                    outboundSmsHandlerOverride = handler,
                    notificationDispatcherOverride = notifications,
                    vaultAuthSessionManagerOverride = unlockedVaultSessionManager(),
                    contactsResolverOverride = EmptyContactsResolver,
                    activeSimProviderOverride = simProvider,
                    asyncDispatcher = Dispatchers.Unconfined,
                )

            val replyIntent =
                Intent(NotificationActionContract.ACTION_REPLY).apply {
                    putExtra(NotificationActionContract.EXTRA_SENDER, "+919876543210")
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 501)
                    putExtra(NotificationActionContract.EXTRA_THREAD_ID, 12L)
                    putExtra(NotificationActionContract.EXTRA_SUB_ID, 99)
                }
            val remoteInput = RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()
            RemoteInput.addResultsToIntent(
                arrayOf(remoteInput),
                replyIntent,
                Bundle().apply { putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, "On my way") },
            )

            receiver.onReceive(app, replyIntent)
            receiver.lastAsyncJob?.join()

            assertEquals(listOf(11), gateway.dispatchedSubIds)
            assertEquals(listOf(11), notifications.inlineReplySubIds)
        }

    @Test
    fun `HeadlessSmsSendService inherits active SIM fallback and blocks inactive SIM before radio`() =
        runBlocking {
            val sim1 =
                ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
            val gateway = RecordingSmsTransportGateway()
            val notifications = RecordingNotificationDispatcher()
            val handler =
                createOutboundSmsHandler(
                    gateway = gateway,
                    notifications = notifications,
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1), defaultSmsSubId = 11),
                )
            val service =
                HeadlessSmsSendService(
                    accessGuardOverride = authorizedAccessGuard(),
                    outboundHandlerOverride = handler,
                    serviceDispatcher = Dispatchers.Unconfined,
                )

            val intent =
                Intent(TelephonyManager.ACTION_RESPOND_VIA_MESSAGE, Uri.parse("smsto:+919876543210")).apply {
                    putExtra(Intent.EXTRA_TEXT, "Can't talk now")
                    putExtra("subscription", 99)
                }
            service.onStartCommand(intent, 0, 1)
            service.lastSendJob?.join()

            assertEquals(listOf(11), gateway.dispatchedSubIds)
            assertEquals(
                11,
                smsProvider.rows.values
                    .single()
                    .subId,
            )
        }

    @Test
    fun `DefaultMmsTransportCoordinator falls back to single active SIM for send and retry`() {
        val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
        val carrierConfigResolver = RecordingCarrierConfigResolver()
        val persistenceAdapter = FakeMmsPersistenceAdapter()
        val mmsGateway = RecordingMmsGateway()
        val singleSimCoordinator =
            createMmsCoordinator(
                activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1), defaultSmsSubId = 11),
                carrierConfigResolver = carrierConfigResolver,
                persistenceAdapter = persistenceAdapter,
                mmsGateway = mmsGateway,
            )

        val sendResult =
            singleSimCoordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+919876543210"),
                    textBody = "Hello MMS",
                    subscriptionId = 99,
                ),
            )
        assertTrue(sendResult is MmsSubmissionResult.InFlight)
        assertEquals(listOf(11), carrierConfigResolver.queriedSubIds)
        assertEquals(listOf(11), persistenceAdapter.persistedSubIds)
        assertEquals(listOf(11), mmsGateway.sentSubIds)

        persistenceAdapter.persistedRecords[500L] = createFailedMmsRecord(mmsId = 500L, subscriptionId = 88)
        val retryResult = singleSimCoordinator.retryFailedOutboundMms(mmsId = 500L)
        assertTrue(retryResult is MmsSubmissionResult.InFlight)
        assertEquals(listOf(11, 11), carrierConfigResolver.queriedSubIds)
        assertEquals(listOf(11), persistenceAdapter.resetSubIds)
        assertEquals(listOf(11, 11), mmsGateway.sentSubIds)
    }

    @Test
    fun `DefaultMmsTransportCoordinator rejects ambiguous multi-SIM and passes through when permission denied`() {
        val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
        val sim2 = ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Jio", displayName = "SIM 2", isDefaultSms = false)

        val dualCarrierResolver = RecordingCarrierConfigResolver()
        val dualPersistence = FakeMmsPersistenceAdapter()
        val dualGateway = RecordingMmsGateway()
        val dualSimCoordinator =
            createMmsCoordinator(
                activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2), defaultSmsSubId = 11),
                carrierConfigResolver = dualCarrierResolver,
                persistenceAdapter = dualPersistence,
                mmsGateway = dualGateway,
            )
        val rejectedSend =
            dualSimCoordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+919876543210"),
                    textBody = "Blocked MMS",
                    subscriptionId = 99,
                ),
            )
        assertTrue(rejectedSend is MmsSubmissionResult.Rejected)
        val sendError = (rejectedSend as MmsSubmissionResult.Rejected).error
        assertEquals(MmsErrorCode.SIM_SUBSCRIPTION_INACTIVE, sendError.code)
        assertEquals(MmsRecoveryAction.SELECT_ACTIVE_SIM, sendError.recommendedAction)
        assertTrue(dualCarrierResolver.queriedSubIds.isEmpty())
        assertTrue(dualPersistence.persistedSubIds.isEmpty())
        assertTrue(dualGateway.sentSubIds.isEmpty())

        val deniedGateway = RecordingMmsGateway()
        val deniedCoordinator =
            createMmsCoordinator(
                activeSimProvider = FakeActiveSimProvider(hasPermission = false, sims = emptyList(), defaultSmsSubId = -1),
                carrierConfigResolver = RecordingCarrierConfigResolver(),
                persistenceAdapter = FakeMmsPersistenceAdapter(),
                mmsGateway = deniedGateway,
            )
        val passthroughSend =
            deniedCoordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+919876543210"),
                    textBody = "No phone-state permission",
                    subscriptionId = 99,
                ),
            )
        assertTrue(passthroughSend is MmsSubmissionResult.InFlight)
        assertEquals(listOf(99), deniedGateway.sentSubIds)
    }

    private fun createFailedMmsRecord(
        mmsId: Long,
        subscriptionId: Int,
    ): PersistedMmsRecord =
        PersistedMmsRecord(
            mmsId = mmsId,
            messageBox = Telephony.Mms.MESSAGE_BOX_FAILED,
            messageType = 128,
            subscriptionId = subscriptionId,
            threadId = 12L,
            transactionId = "tx-old",
            messageId = null,
            contentLocation = null,
            subject = null,
            subjectCharset = null,
            deliveryStatus = null,
            responseStatus = null,
            timestamps = NormalizedMessageTimestamps(date = EpochMillis(1_765_000_000_000L), dateSent = EpochMillis(0L)),
            addresses = listOf(PersistedMmsAddress(address = "+919876543210", addrType = 151, charsetMibEnum = MmsCharset.MIB_UTF_8)),
            parts =
                listOf(
                    PersistedMmsPart(
                        partId = 1L,
                        contentType = "text/plain",
                        charsetMibEnum = MmsCharset.MIB_UTF_8,
                        contentId = null,
                        contentLocation = null,
                        name = null,
                        filename = null,
                        text = "Retry MMS",
                        binaryBytes = null,
                    ),
                ),
        )

    private fun createOutboundSmsHandler(
        gateway: SmsTransportGateway,
        notifications: SmsNotificationDispatcher,
        activeSimProvider: ActiveSimProvider,
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = app,
            smsTransportGateway = gateway,
            notificationDispatcher = notifications,
            providerStore = TelephonySmsProviderStore(app, NoOpBackgroundInboxSorter),
            activeSimProvider = activeSimProvider,
        )

    private fun createMmsCoordinator(
        activeSimProvider: ActiveSimProvider,
        carrierConfigResolver: MmsCarrierConfigResolver,
        persistenceAdapter: MmsProviderPersistenceAdapter,
        mmsGateway: MmsSmsManagerGateway,
    ): DefaultMmsTransportCoordinator {
        val stagingStore =
            MmsPduStagingStore(
                context = app,
                uriResolver = { _, file -> Uri.fromFile(file) },
                clockEpochMs = { 1_765_000_000_000L },
            )
        return DefaultMmsTransportCoordinator(
            context = app,
            accessGuard = authorizedAccessGuard(),
            carrierConfigResolver = carrierConfigResolver,
            attachmentPreparer = MmsAttachmentPreparer(),
            stagingStore = stagingStore,
            pruneScheduler =
                object : MmsStagedFilePruneScheduler {
                    override fun scheduleOrphanPrune(
                        initialDelayMinutes: Long,
                        maxAgeMillis: Long,
                    ) = Unit
                },
            persistenceAdapter = persistenceAdapter,
            smsManagerGateway = mmsGateway,
            logger = PrivacySafeLogger(),
            clockEpochMs = { 1_765_000_000_000L },
            activeSimProvider = activeSimProvider,
        )
    }

    private fun authorizedAccessGuard(): TelephonyAccessGuard {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState =
                    MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit

                override fun isOnboardingCompletedSync(): Boolean = true
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = app.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboardingStore, roleController)
    }

    private fun unlockedVaultSessionManager(): VaultAuthSessionManager =
        VaultAuthSessionManager(
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                override fun read(): VaultPinRecord = VaultPinRecord(appLockEnabled = false)

                override fun write(record: VaultPinRecord) = Unit

                override fun clear() = Unit
            },
        )

    private object NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState = MutableStateFlow<InboxSortingState>(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit

        override fun markThreadReadInPlace(
            threadId: Long,
            fallbackAddress: String?,
        ) = Unit
    }

    private class FakeActiveSimProvider(
        private val hasPermission: Boolean,
        private val sims: List<ActiveSimSlot>,
        private val defaultSmsSubId: Int,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = hasPermission

        override fun getActiveSims(): List<ActiveSimSlot> = sims

        override fun getDefaultSmsSubscriptionId(): Int = defaultSmsSubId
    }

    private class RecordingSmsTransportGateway : SmsTransportGateway {
        val dispatchedSubIds = ArrayList<Int>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            dispatchedSubIds += subId
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    data class StoredSmsRow(
        val id: Long,
        var address: String,
        var body: String,
        var type: Int,
        var subId: Int,
        var errorCode: Int,
    )

    class RecordingOutboundSmsProvider : ContentProvider() {
        val rows = LinkedHashMap<Long, StoredSmsRow>()
        private var nextId = 1L

        fun clear() {
            rows.clear()
            nextId = 1L
        }

        fun seedFailedRow(
            recipient: String,
            body: String,
            subId: Int,
        ): Uri {
            val id = nextId++
            rows[id] =
                StoredSmsRow(
                    id = id,
                    address = recipient,
                    body = body,
                    type = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    subId = subId,
                    errorCode = 1,
                )
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val defaultType =
                when (uri.lastPathSegment) {
                    "outbox" -> Telephony.Sms.MESSAGE_TYPE_OUTBOX
                    "failed" -> Telephony.Sms.MESSAGE_TYPE_FAILED
                    else -> Telephony.Sms.MESSAGE_TYPE_SENT
                }
            rows[id] =
                StoredSmsRow(
                    id = id,
                    address = values?.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
                    body = values?.getAsString(Telephony.Sms.BODY).orEmpty(),
                    type = values?.getAsInteger(Telephony.Sms.TYPE) ?: defaultType,
                    subId = values?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                    errorCode = values?.getAsInteger(Telephony.Sms.ERROR_CODE) ?: 0,
                )
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrDefault(-1L)
            val row = rows[id] ?: return 0
            values?.getAsInteger(Telephony.Sms.TYPE)?.let { row.type = it }
            values?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID)?.let { row.subId = it }
            values?.getAsInteger(Telephony.Sms.ERROR_CODE)?.let { row.errorCode = it }
            return 1
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection
                    ?: arrayOf(
                        Telephony.Sms.ADDRESS,
                        Telephony.Sms.BODY,
                        Telephony.Sms.SUBSCRIPTION_ID,
                        Telephony.Sms.ERROR_CODE,
                    )
            val cursor = MatrixCursor(cols)
            val id = runCatching { ContentUris.parseId(uri) }.getOrDefault(-1L)
            val row = rows[id] ?: return cursor
            val values =
                Array<Any>(cols.size) { index ->
                    when (cols[index]) {
                        Telephony.Sms._ID -> row.id
                        Telephony.Sms.ADDRESS -> row.address
                        Telephony.Sms.BODY -> row.body
                        Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                        Telephony.Sms.ERROR_CODE -> row.errorCode
                        Telephony.Sms.TYPE -> row.type
                        else -> 0
                    }
                }
            cursor.addRow(values)
            return cursor
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }

    private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
        val inlineReplySubIds = ArrayList<Int>()
        val cancelledNotificationIds = ArrayList<Int>()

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

        override fun cancelThreadNotification(notificationId: Int) {
            cancelledNotificationIds += notificationId
        }

        override suspend fun appendInlineReplySuspend(
            notificationId: Int,
            sender: String,
            replyText: String,
            threadId: Long?,
            subId: Int,
            senderDisplayName: String?,
        ) {
            inlineReplySubIds += subId
        }
    }

    private class RecordingCarrierConfigResolver : MmsCarrierConfigResolver {
        val queriedSubIds = ArrayList<Int>()

        override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig {
            queriedSubIds += subscriptionId
            return MmsCarrierConfig(subscriptionId = subscriptionId)
        }
    }

    private class RecordingMmsGateway : MmsSmsManagerGateway {
        val sentSubIds = ArrayList<Int>()

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle = Bundle()

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            sentSubIds += subscriptionId
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class FakeMmsPersistenceAdapter : MmsProviderPersistenceAdapter {
        val persistedSubIds = ArrayList<Int>()
        val resetSubIds = ArrayList<Int>()
        val persistedRecords = HashMap<Long, PersistedMmsRecord>()
        private var nextMmsId = 100L

        override fun persistOutboundSendReq(
            pdu: SendReqPdu,
            encodedSizeBytes: Int,
            subscriptionId: Int,
            now: EpochMillis,
        ): Long {
            persistedSubIds += subscriptionId
            return nextMmsId++
        }

        override fun markOutboundSent(
            mmsId: Long,
            serverMessageId: String?,
            responseStatus: MmsResponseStatus,
            sentAt: EpochMillis,
        ): Boolean = true

        override fun markOutboundFailed(
            mmsId: Long,
            responseStatus: MmsResponseStatus?,
        ): Boolean = true

        override fun resetOutboundToOutbox(
            mmsId: Long,
            subscriptionId: Int,
            transactionId: String,
            encodedSizeBytes: Int,
            now: EpochMillis,
        ): Boolean {
            resetSubIds += subscriptionId
            return true
        }

        override fun persistNotificationInd(
            pdu: NotificationIndPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
        ): Long = 0L

        override fun persistRetrievedMms(
            pdu: RetrieveConfPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
            supersededNotificationMmsId: Long?,
        ): Long = 0L

        override fun applyDeliveryReport(pdu: DeliveryIndPdu): Int = 0

        override fun readPersistedMessage(mmsId: Long): PersistedMmsRecord? = persistedRecords[mmsId]
    }
}
