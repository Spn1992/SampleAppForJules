package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN71ComposeSuspendCustodyTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Robolectric.setupContentProvider(FakeSmsContentProvider::class.java, "sms")
    }

    @Test
    fun `immediate compose send calls sendAndPersistSmsSuspend without runBlocking IO reads`() {
        val dao =
            TrackingPreferenceDao(
                values =
                    mapOf(
                        TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED to "true",
                        TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED to "true",
                    ),
            )
        val gateway = CapturingGateway()
        val notifications = TrackingNotificationDispatcher()
        val viewModel = buildViewModel(dao, gateway, notifications)
        ShadowLooper.idleMainLooper()

        val rawBody = "“Hello” — naïve"
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged(rawBody)
        viewModel.onSendClicked()
        ShadowLooper.idleMainLooper()

        assertEquals(SmsSimpleCharacterTransliterator.transliterate(rawBody), gateway.lastSentText)
        assertNotNull("Expected delivery report intent from suspend preference read", gateway.lastDeliveryIntent)
        assertTrue(
            "Preference reads must run on caller coroutine thread, not Dispatchers.IO runBlocking: ${dao.queryThreads}",
            dao.preferenceQueryThreads.isNotEmpty() &&
                dao.preferenceQueryThreads.none { it.startsWith("DefaultDispatcher-worker") },
        )
        assertEquals(0, notifications.syncFailedCalls.get())
    }

    @Test
    fun `flushPendingSmsSendOnExit calls sendAndPersistSmsSuspend without runBlocking IO reads`() {
        val dao =
            TrackingPreferenceDao(
                values =
                    mapOf(
                        KEY_SMS_SEND_DELAY_SECONDS to "5",
                        TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED to "true",
                        TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED to "true",
                    ),
            )
        val gateway = CapturingGateway()
        val notifications = TrackingNotificationDispatcher()
        val viewModel = buildViewModel(dao, gateway, notifications)
        ShadowLooper.idleMainLooper()

        val rawBody = "“Flush” — café"
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged(rawBody)
        viewModel.onSendClicked()
        assertEquals(5, viewModel.uiState.value.pendingSmsSendCountdownSeconds)

        viewModel.flushPendingSmsSendOnExit()
        ShadowLooper.idleMainLooper()

        assertEquals(SmsSimpleCharacterTransliterator.transliterate(rawBody), gateway.lastSentText)
        assertNotNull("Expected delivery report intent from suspend preference read", gateway.lastDeliveryIntent)
        assertTrue(
            "Preference reads must run on caller coroutine thread, not Dispatchers.IO runBlocking: ${dao.preferenceQueryThreads}",
            dao.preferenceQueryThreads.isNotEmpty() &&
                dao.preferenceQueryThreads.none { it.startsWith("DefaultDispatcher-worker") },
        )
        assertEquals(0, notifications.syncFailedCalls.get())
    }

    @Test
    fun `paused flushPendingSmsSendOnExit skips sendAndPersistSmsSuspend and keeps persisted draft`() {
        val dao =
            TrackingPreferenceDao(
                values =
                    mapOf(
                        KEY_SMS_SEND_DELAY_SECONDS to "5",
                        TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED to "true",
                        TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED to "true",
                    ),
            )
        val gateway = CapturingGateway()
        val notifications = TrackingNotificationDispatcher()
        val viewModel = buildViewModel(dao, gateway, notifications)
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Paused custody draft")
        viewModel.onSendClicked()
        assertEquals(5, viewModel.uiState.value.pendingSmsSendCountdownSeconds)

        viewModel.onTogglePausePendingSmsSend()
        assertTrue(viewModel.uiState.value.isPendingSmsSendPaused)

        viewModel.flushPendingSmsSendOnExit()
        ShadowLooper.idleMainLooper()

        assertNull("Paused exit flush must not transmit SMS via gateway", gateway.lastSentText)
        assertTrue(
            "Paused exit flush must not delete persisted compose draft body or recipient metadata: ${dao.deletedKeys}",
            dao.deletedKeys.none { it == ComposeDraftStorage.KEY_BODY || it == ComposeDraftStorage.KEY_RECIPIENTS },
        )
        assertEquals(
            "Paused exit flush must keep compose draft body persisted in metadata",
            "Paused custody draft",
            dao.upsertedValues[ComposeDraftStorage.KEY_BODY],
        )
        assertEquals(
            "Paused exit flush must keep compose draft recipients persisted in metadata",
            "+919876543210",
            dao.upsertedValues[ComposeDraftStorage.KEY_RECIPIENTS],
        )
        assertEquals(0, notifications.syncFailedCalls.get())
    }

    @Test
    fun `immediate compose send failure routes alert via notifyFailedMessageSuspend`() {
        val dao = TrackingPreferenceDao(emptyMap())
        val gateway = CapturingGateway(throwOnSend = true)
        val notifications = TrackingNotificationDispatcher()
        val viewModel = buildViewModel(dao, gateway, notifications)
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Fail test")
        viewModel.onSendClicked()
        ShadowLooper.idleMainLooper()

        assertEquals(1, notifications.suspendFailedCalls.get())
        assertEquals(0, notifications.syncFailedCalls.get())
    }

    private fun buildViewModel(
        dao: TrackingPreferenceDao,
        gateway: CapturingGateway,
        notifications: TrackingNotificationDispatcher,
    ): ComposeViewModel {
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val handler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = gateway,
                notificationDispatcher = notifications,
                backgroundInboxSorter = sorter,
                preferenceReader = TelephonyMetadataPreferenceReader(context, dao),
            )
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = stubRoleController(),
            outboundSmsCustodyHandler = handler,
            activeSimProvider = stubSimProvider(),
            mmsTransportCoordinator = stubMmsCoordinator(),
            mmsAttachmentUriLoader = stubAttachmentLoader(),
            mmsCarrierConfigResolver = stubCarrierConfigResolver(),
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            appMetadataDao = dao,
            mmsSmsManagerGateway = stubMmsGateway(),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun stubRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun stubSimProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Airtel",
                        displayName = "Personal",
                        isDefaultSms = true,
                    ),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private fun stubAttachmentLoader(): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment = DraftMmsAttachment(uri.toString(), "image/jpeg", "img.jpg", 1024L)

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2, 3), "img.jpg")
        }

    private fun stubCarrierConfigResolver(): MmsCarrierConfigResolver =
        object : MmsCarrierConfigResolver {
            override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                MmsCarrierConfig(subscriptionId = subscriptionId, maxMessageSizeBytes = 307_200)
        }

    private fun stubMmsGateway(): MmsSmsManagerGateway =
        object : MmsSmsManagerGateway {
            override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = null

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
        }

    private fun stubMmsCoordinator(): MmsTransportCoordinator =
        object : MmsTransportCoordinator {
            override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

            override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult = error("Not used")

            override fun handleInboundWapPush(
                rawPduBytes: ByteArray,
                subscriptionId: Int,
                autoDownload: Boolean,
            ): InboundWapPushOutcome = error("Not used")

            override fun retryDownloadNotification(
                notificationMmsId: Long,
                contentLocation: String,
                transactionId: String,
                subscriptionId: Int,
            ): MmsSubmissionResult = error("Not used")

            override fun retryFailedOutboundMms(
                mmsId: Long,
                subscriptionIdOverride: Int?,
            ): MmsSubmissionResult = error("Not used")

            override fun onPendingIntentResult(
                transferId: String,
                resultCode: Int,
                responseData: ByteArray?,
                httpStatusCode: Int,
            ) = Unit
        }

    private class TrackingPreferenceDao(
        private val values: Map<String, String>,
    ) : AppMetadataDao {
        val queryThreads = CopyOnWriteArrayList<String>()
        val preferenceQueryThreads = CopyOnWriteArrayList<String>()
        val upsertedValues = LinkedHashMap<String, String>()
        val deletedKeys = CopyOnWriteArrayList<String>()

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(values[key]?.let { AppMetadataEntity(key, it, 0L, 0L) })

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            val threadName = Thread.currentThread().name
            queryThreads += threadName
            if (
                key == TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED ||
                key == TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED
            ) {
                preferenceQueryThreads += threadName
            }
            return values[key]?.let { AppMetadataEntity(key, it, 0L, 0L) }
        }

        override suspend fun upsert(entity: AppMetadataEntity) {
            upsertedValues[entity.metadataKey] = entity.metadataValue
        }

        override suspend fun deleteByKey(key: String) {
            deletedKeys += key
            upsertedValues.remove(key)
        }
    }

    private class CapturingGateway(
        private val throwOnSend: Boolean = false,
    ) : SmsTransportGateway {
        var lastSentText: String? = null
        var lastDeliveryIntent: PendingIntent? = null

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            if (throwOnSend) error("Simulated radio error")
            lastSentText = body
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            if (throwOnSend) error("Simulated radio error")
            lastSentText = body
            lastDeliveryIntent = deliveryIntentFactory?.invoke(0, 1)
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class TrackingNotificationDispatcher : SmsNotificationDispatcher {
        val syncFailedCalls = AtomicInteger(0)
        val suspendFailedCalls = AtomicInteger(0)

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
        ) {
            syncFailedCalls.incrementAndGet()
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            syncFailedCalls.incrementAndGet()
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
        ) {
            suspendFailedCalls.incrementAndGet()
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            suspendFailedCalls.incrementAndGet()
        }
    }

    class FakeSmsContentProvider : ContentProvider() {
        private var nextId = 1L

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = ContentUris.withAppendedId(Uri.parse("content://sms"), nextId++)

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
        ): Int = 1
    }
}
