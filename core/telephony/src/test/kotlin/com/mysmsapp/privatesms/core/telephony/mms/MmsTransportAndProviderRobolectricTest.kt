package com.mysmsapp.privatesms.core.telephony.mms

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.manifest.WapPushDeliverReceiver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsRecoveryAction
import com.mysmsapp.privatesms.core.telephony.mms.codec.AcknowledgeIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilDocumentBuilder
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferResultReceiver
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class MmsTransportAndProviderRobolectricTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var mmsContentProvider: InMemoryTelephonyMmsProvider
    private lateinit var roleController: FakeSmsRoleController
    private lateinit var onboardingStore: FakeOnboardingStateStore
    private lateinit var accessGuard: TelephonyAccessGuard
    private lateinit var smsGateway: RecordingMmsSmsManagerGateway
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var pruneScheduler: CountingPruneScheduler
    private lateinit var persistenceAdapter: AndroidMmsProviderPersistenceAdapter
    private lateinit var capturingLogger: CapturingAuditLogger
    private lateinit var coordinator: DefaultMmsTransportCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val providerInfo =
            ProviderInfo().apply {
                authority = MmsPduFileProvider.authorityFor(context)
                exported = false
                grantUriPermissions = true
            }
        Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)
        mmsContentProvider = Robolectric.setupContentProvider(InMemoryTelephonyMmsProvider::class.java, "mms")
        mmsContentProvider.reset(context.cacheDir)

        roleController = FakeSmsRoleController(holdsRole = true)
        onboardingStore = FakeOnboardingStateStore(completed = true)
        accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
        smsGateway = RecordingMmsSmsManagerGateway(context)
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file ->
                    FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
                },
                clockEpochMs = { 1_796_800_123_456L },
            )
        pruneScheduler = CountingPruneScheduler()
        persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
        capturingLogger = CapturingAuditLogger()

        coordinator =
            DefaultMmsTransportCoordinator(
                context = context,
                accessGuard = accessGuard,
                carrierConfigResolver = AndroidMmsCarrierConfigResolver(smsGateway),
                attachmentPreparer = MmsAttachmentPreparer(),
                stagingStore = stagingStore,
                pruneScheduler = pruneScheduler,
                persistenceAdapter = persistenceAdapter,
                smsManagerGateway = smsGateway,
                logger = capturingLogger,
                clockEpochMs = { 1_796_800_123_456L },
            )
        MmsTransferResultReceiver.testCoordinatorOverride = coordinator
    }

    @After
    fun tearDown() {
        MmsTransferResultReceiver.testCoordinatorOverride = null
        MmsTransferResultReceiver.testDispatcherOverride = null
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
        mmsContentProvider.reset(context.cacheDir)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `outbound Hindi Unicode, oversized PNG bitmap, vCard, and group MMS routes to SIM subId, persists to Telephony Mms, and deletes staged URI on callback`() {
        // Configure SIM 2 (Airtel/Vi) with 300 KiB max message size and 640x480 image bounds
        smsGateway.carrierConfigs[2] =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, 300 * 1024)
                putInt(SmsManager.MMS_CONFIG_MAX_IMAGE_WIDTH, 640)
                putInt(SmsManager.MMS_CONFIG_MAX_IMAGE_HEIGHT, 480)
                putInt(SmsManager.MMS_CONFIG_RECIPIENT_LIMIT, 10)
                putBoolean(SmsManager.MMS_CONFIG_GROUP_MMS_ENABLED, true)
            }

        // Create a 1200x900 PNG bitmap that MmsAttachmentPreparer must downscale & JPEG-compress
        val largeBitmap =
            Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(42, 120, 215))
            }
        val pngBytes =
            ByteArrayOutputStream()
                .also {
                    largeBitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }.toByteArray()
        largeBitmap.recycle()

        val vcardBytes =
            "BEGIN:VCARD\nVERSION:3.0\nFN:Priya Nair\nTEL:+919845011223\nEND:VCARD"
                .toByteArray(StandardCharsets.UTF_8)
        val hindiBody = "नमस्ते प्रिया, यह ऑफ़लाइन MMS परीक्षण है!"

        val submission =
            coordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+91 98111-22334", "+919822233445"),
                    ccRecipients = listOf("+919833344556"),
                    subject = "समूह संदेश",
                    textBody = hindiBody,
                    attachments =
                        listOf(
                            MmsAttachmentInput("image/png", pngBytes, "receipt_scan.png"),
                            MmsAttachmentInput("text/x-vcard", vcardBytes, "priya.vcf"),
                        ),
                    subscriptionId = 2,
                    requestDeliveryReport = true,
                ),
            )

        assertTrue("Expected InFlight submission: $submission", submission is MmsSubmissionResult.InFlight)
        val inFlight = submission as MmsSubmissionResult.InFlight
        assertTrue("Staged file must exist while SmsManager IPC is in flight", stagingStore.exists(inFlight.slotId))
        assertEquals(1, pruneScheduler.scheduleCalls)

        // Verify per-SIM SmsManager dispatch on subscriptionId = 2 and readable staged PDU
        assertEquals(1, smsGateway.sentCalls.size)
        val sentCall = smsGateway.sentCalls.single()
        assertEquals(2, sentCall.subscriptionId)
        assertEquals(inFlight.stagedContentUri, sentCall.contentUri)

        val decodedStagedSendReq = (MmsPduCodec.decode(sentCall.capturedPduBytes) as MmsDecodeResult.Success).pdu as SendReqPdu
        assertEquals(listOf("+919811122334", "+919822233445"), decodedStagedSendReq.to.map { it.address })
        assertEquals(listOf("+919833344556"), decodedStagedSendReq.cc.map { it.address })
        assertEquals("image/jpeg", decodedStagedSendReq.parts[1].contentType)
        assertEquals("text/x-vcard", decodedStagedSendReq.parts[2].contentType)
        assertEquals(hindiBody, decodedStagedSendReq.parts[3].decodeTextPayload())

        // Verify OUTBOX row persisted in Telephony.Mms with whole-second timestamp
        val outboxRecord = persistenceAdapter.readPersistedMessage(inFlight.mmsId)!!
        assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, outboxRecord.messageBox)
        assertEquals(MmsMessageType.SEND_REQ.wireOctet, outboxRecord.messageType)
        assertEquals(2, outboxRecord.subscriptionId)
        assertEquals(1_796_800_123L, mmsContentProvider.getRawMmsRow(inFlight.mmsId)!!.getAsLong(Telephony.Mms.DATE))
        assertNull("Delivery status must NOT be faked before Delivery.ind arrives", outboxRecord.deliveryStatus)

        // Simulate real OS SmsManager firing PendingIntent.send(context, RESULT_OK, fillInIntent)
        // directly into the manifest-registered <receiver android:name=".mms.transport.MmsTransferResultReceiver" />
        val sendConfBytes =
            MmsPduCodec.encode(
                SendConfPdu(
                    transactionId = decodedStagedSendReq.transactionId,
                    responseStatus = MmsResponseStatus.OK,
                    messageId = "airtel-srv-msg-777",
                ),
            )
        val fillIn =
            Intent().apply {
                putExtra(SmsManager.EXTRA_MMS_DATA, sendConfBytes)
            }
        sentCall.sentIntent!!.send(context, Activity.RESULT_OK, fillIn)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runBlocking { MmsTransferResultReceiver.lastDispatchedJob?.join() }

        // Staged cache file MUST be deleted immediately after PendingIntent callback completes
        assertFalse("Staged PDU file must be deleted right after callback", stagingStore.exists(inFlight.slotId))

        val sentRecord = persistenceAdapter.readPersistedMessage(inFlight.mmsId)!!
        assertEquals(Telephony.Mms.MESSAGE_BOX_SENT, sentRecord.messageBox)
        assertEquals("airtel-srv-msg-777", sentRecord.messageId)
        assertFalse(sentRecord.deliveryStatus == MmsDeliveryStatus.RETRIEVED.wireOctet)

        // Now deliver authentic M-Delivery.ind via WapPushDeliverReceiver on SIM 2
        val deliveryPduBytes =
            MmsPduCodec.encode(
                DeliveryIndPdu(
                    messageId = "airtel-srv-msg-777",
                    to = listOf(MmsAddress("+919811122334")),
                    dateEpochSeconds = 1_796_800_200L,
                    status = MmsDeliveryStatus.RETRIEVED,
                ),
            )
        val wapReceiver =
            WapPushDeliverReceiver().also {
                it.accessGuard = accessGuard
                it.mmsTransportCoordinator = coordinator
            }
        val wapDeliveryIntent =
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = WapPushDeliverReceiver.MMS_WAP_PUSH_MIME_TYPE
                putExtra(WapPushDeliverReceiver.EXTRA_WAP_PUSH_DATA, deliveryPduBytes)
                putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 2)
            }
        wapReceiver.onReceive(context, wapDeliveryIntent)

        val deliveredRecord = persistenceAdapter.readPersistedMessage(inFlight.mmsId)!!
        assertTrue(deliveredRecord.deliveryStatus == MmsDeliveryStatus.RETRIEVED.wireOctet)

        // Verify zero PII in all captured diagnostic logs
        capturingLogger.assertZeroPii(
            forbiddenSubstrings =
                listOf(
                    "9811122334",
                    "9822233445",
                    "9833344556",
                    "9845011223",
                    "प्रिया",
                    "समूह",
                    "Priya",
                    "airtel-srv-msg-777",
                ),
        )
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `inbound WapPushDeliverReceiver downloads RetrieveConf on SIM 1, persists parts and addresses, sends AcknowledgeInd, and deletes staged files`() {
        val senderNumber = "+919910055443"
        val inboundNotifBytes =
            MmsPduCodec.encode(
                NotificationIndPdu(
                    transactionId = "jio-inbound-tx-55",
                    from = MmsAddress(senderNumber),
                    subject = MmsEncodedText("फ़ोटो प्राप्त हुई"),
                    messageSizeBytes = 2048L,
                    expirySeconds = 86_400L,
                    contentLocation = "http://10.40.1.9/mms/dl/55",
                ),
            )

        val wapReceiver =
            WapPushDeliverReceiver().also {
                it.accessGuard = accessGuard
                it.mmsTransportCoordinator = coordinator
            }
        val pushIntent =
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = WapPushDeliverReceiver.MMS_WAP_PUSH_MIME_TYPE
                putExtra(WapPushDeliverReceiver.EXTRA_WAP_PUSH_DATA, inboundNotifBytes)
                putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 1)
            }
        wapReceiver.onReceive(context, pushIntent)

        assertEquals(1, smsGateway.downloadCalls.size)
        val dlCall = smsGateway.downloadCalls.single()
        assertEquals(1, dlCall.subscriptionId)
        assertEquals("http://10.40.1.9/mms/dl/55", dlCall.locationUrl)

        val activeEntry =
            coordinator.transferStates.value.entries
                .single()
        val transferId = activeEntry.key
        val downloadingState = activeEntry.value as MmsTransferState.Downloading
        assertTrue(stagingStore.exists(downloadingState.slotId))

        // Simulate SmsManager writing downloaded Retrieve.conf with Hindi text + image to staged FileProvider URI
        val imagePayload = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        val retrievePdu =
            RetrieveConfPdu(
                transactionId = "jio-inbound-tx-55",
                messageId = "jio-msg-55",
                dateEpochSeconds = 1_796_800_100L,
                from = MmsAddress(senderNumber),
                to = listOf(MmsAddress("+919899001122")),
                subject = MmsEncodedText("फ़ोटो प्राप्त हुई"),
                contentType =
                    WspContentType(
                        mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
                        typeParam = WspContentTypeCodec.MIME_SMIL,
                        startParam = "<smil>",
                    ),
                parts =
                    SmilDocumentBuilder.assembleMultipartRelatedParts(
                        textBody = "यह चित्र देखें",
                        attachments = listOf(MmsAttachmentInput("image/png", imagePayload, "pic.png")),
                    ),
            )
        context.contentResolver.openOutputStream(dlCall.contentUri)!!.use { out ->
            out.write(MmsPduCodec.encode(retrievePdu))
        }

        // Complete download callback
        coordinator.onPendingIntentResult(
            transferId = transferId,
            resultCode = Activity.RESULT_OK,
        )

        // Download slot deleted immediately
        assertFalse("Inbound download staged file must be removed immediately", stagingStore.exists(downloadingState.slotId))

        // Notification row superseded and Retrieve.conf row persisted in INBOX
        assertNull(persistenceAdapter.readPersistedMessage(downloadingState.mmsId))
        val downloadedState = coordinator.transferStates.value[transferId] as MmsTransferState.Downloaded
        val persisted = persistenceAdapter.readPersistedMessage(downloadedState.mmsId)!!
        assertEquals(Telephony.Mms.MESSAGE_BOX_INBOX, persisted.messageBox)
        assertEquals(MmsMessageType.RETRIEVE_CONF.wireOctet, persisted.messageType)
        assertEquals(1, persisted.subscriptionId)
        assertEquals("फ़ोटो प्राप्त हुई", persisted.subject)
        assertTrue(persisted.addresses.any { it.address == senderNumber && it.addrType == Wap209Headers.FROM })
        assertEquals(3, persisted.parts.size)
        assertArrayEquals(imagePayload, persisted.parts.first { it.contentType == "image/png" }.binaryBytes)
        assertEquals("यह चित्र देखें", persisted.parts.first { it.contentType == "text/plain" }.text)

        // Verify M-Acknowledge.ind was dispatched on SIM 1 and its staged file is also cleaned on callback
        assertEquals(1, smsGateway.sentCalls.size)
        val ackCall = smsGateway.sentCalls.single()
        assertEquals(1, ackCall.subscriptionId)
        val decodedAck = (MmsPduCodec.decode(ackCall.capturedPduBytes) as MmsDecodeResult.Success).pdu as AcknowledgeIndPdu
        assertEquals("jio-inbound-tx-55", decodedAck.transactionId)

        val ackTransferId = ackCall.sentIntentTransferId!!
        val ackSlotId =
            ackCall.contentUri.lastPathSegment!!
                .removePrefix("pdu_")
                .removeSuffix(".mms")
        assertTrue(stagingStore.exists(ackSlotId))
        coordinator.onPendingIntentResult(ackTransferId, Activity.RESULT_OK)
        assertFalse(stagingStore.exists(ackSlotId))

        capturingLogger.assertZeroPii(
            forbiddenSubstrings = listOf("9910055443", "9899001122", "10.40.1.9", "चित्र", "फ़ोटो"),
        )
    }

    @Test
    fun `deletes staged file on MMS_ERROR failure, enforces size cap, guards ROLE_SMS, and maps all MMS_ERROR codes to recovery states`() {
        // 1. Outbound send failure deletes staged file and marks row MESSAGE_BOX_FAILED
        val sub =
            coordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+919800000001"),
                    textBody = "Retry test",
                    subscriptionId = 1,
                ),
            ) as MmsSubmissionResult.InFlight
        assertTrue(stagingStore.exists(sub.slotId))

        coordinator.onPendingIntentResult(
            transferId = sub.transferId,
            resultCode = MmsErrorMapper.MMS_ERROR_NO_DATA_NETWORK,
        )
        assertFalse("Staged file must be deleted even on MMS_ERROR failure", stagingStore.exists(sub.slotId))
        val failedState = coordinator.transferStates.value[sub.transferId] as MmsTransferState.Failed
        assertEquals(MmsErrorCode.NO_CELLULAR_DATA_ON_SIM, failedState.error.code)
        assertEquals(MmsRecoveryAction.ENABLE_SIM_MOBILE_DATA, failedState.error.recommendedAction)
        assertTrue(failedState.error.canRetry)
        assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, persistenceAdapter.readPersistedMessage(sub.mmsId)!!.messageBox)

        // 2. Carrier size-cap pre-flight enforcement
        smsGateway.carrierConfigs[1] =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, 32 * 1024)
            }
        val uncompressibleVideo = ByteArray(48 * 1024) { 0x55 }
        val rejectedLarge =
            coordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+919800000001"),
                    attachments = listOf(MmsAttachmentInput("video/3gpp", uncompressibleVideo, "clip.3gp")),
                    subscriptionId = 1,
                ),
            )
        assertTrue(rejectedLarge is MmsSubmissionResult.Rejected)
        assertEquals(MmsErrorCode.PAYLOAD_TOO_LARGE, (rejectedLarge as MmsSubmissionResult.Rejected).error.code)

        // 3. Corrupt WAP_PUSH_DELIVER payload rejected safely without crashing
        val corruptPush = coordinator.handleInboundWapPush(byteArrayOf(0x8C.toByte(), 0x82.toByte(), 0xFF.toByte()))
        assertTrue(corruptPush is InboundWapPushOutcome.Rejected)
        assertEquals(MmsErrorCode.CORRUPT_PDU_PAYLOAD, (corruptPush as InboundWapPushOutcome.Rejected).error.code)

        // 4. Lost ROLE_SMS blocks send, WAP push, and persistence
        roleController.holdsRole = false
        val blockedSend =
            coordinator.sendMultimediaMessage(
                OutboundMmsRequest(recipients = listOf("+919800000001"), textBody = "Blocked"),
            )
        assertEquals(
            MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED,
            (blockedSend as MmsSubmissionResult.Rejected).error.code,
        )

        // 5. Verify comprehensive MMS_ERROR_* mapping matrix
        assertEquals(
            MmsRecoveryAction.CHECK_APN_SETTINGS,
            MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_INVALID_APN).recommendedAction,
        )
        assertEquals(
            MmsRecoveryAction.CHECK_APN_SETTINGS,
            MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_CONFIGURATION_ERROR).recommendedAction,
        )
        assertEquals(
            MmsRecoveryAction.ENABLE_SIM_MOBILE_DATA,
            MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_DATA_DISABLED).recommendedAction,
        )
        assertEquals(
            MmsRecoveryAction.SELECT_ACTIVE_SIM,
            MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_INACTIVE_SUBSCRIPTION).recommendedAction,
        )
        assertFalse(MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_MMS_DISABLED_BY_CARRIER).canRetry)
        assertEquals(MmsErrorCode.PAYLOAD_TOO_LARGE, MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, 413).code)
        assertEquals(
            MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
            MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, 404).code,
        )
        assertTrue(MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, 503).canRetry)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `WapPushDeliverReceiver and MmsTransferResultReceiver persist inbound MMS during Loading and Incomplete onboarding while blocking history reads and outbound sends`() =
        runTest {
            val pausedDispatcher = StandardTestDispatcher(testScheduler)
            val dsScope = CoroutineScope(SupervisorJob() + pausedDispatcher)
            try {
                val dataStore =
                    PreferenceDataStoreFactory.create(
                        scope = dsScope,
                        produceFile = { File(tempFolder.newFolder("mms_cold_prefs"), "mysms_onboarding_prefs.preferences_pb") },
                    )
                val realStore = DataStoreOnboardingStateStore(dataStore = dataStore, ioDispatcher = pausedDispatcher)
                val coldGuard = TelephonyAccessGuard(realStore, roleController)
                val coldPersistence = AndroidMmsProviderPersistenceAdapter(context, coldGuard)
                val coldCoordinator = createCoordinator(coldGuard, coldPersistence)
                MmsTransferResultReceiver.testCoordinatorOverride = coldCoordinator

                // Phase A: Cold wakeup (OnboardingCompletionState.Loading)
                assertEquals(OnboardingCompletionState.Loading, realStore.completionStateSync())
                assertTrue(coldGuard.canAcceptInboundCustody())
                assertFalse(coldGuard.canReadHistoricalTelephony())
                deliverAndCompleteInboundMms(
                    guard = coldGuard,
                    coordinator = coldCoordinator,
                    txId = "cold-tx-01",
                    messageId = "cold-msg-01",
                    expectedDownloadIndex = 0,
                )
                assertHistoricalReadsAndSendsBlocked(coldPersistence, coldCoordinator, mmsId = 100L)

                // Phase B: Step 5 of onboarding (OnboardingCompletionState.Incomplete with ROLE_SMS held)
                pausedDispatcher.scheduler.advanceUntilIdle()
                val resolved = realStore.completionState.first { it != OnboardingCompletionState.Loading }
                assertEquals(OnboardingCompletionState.Incomplete, resolved)
                deliverAndCompleteInboundMms(
                    guard = coldGuard,
                    coordinator = coldCoordinator,
                    txId = "step5-tx-02",
                    messageId = "step5-msg-02",
                    expectedDownloadIndex = 1,
                )
                assertEquals(2, mmsContentProvider.rawMmsCount())
                assertTrue(
                    mmsContentProvider.allRawMmsRows().all {
                        it.getAsInteger(Telephony.Mms.MESSAGE_TYPE) == MmsMessageType.RETRIEVE_CONF.wireOctet
                    },
                )
                assertHistoricalReadsAndSendsBlocked(coldPersistence, coldCoordinator, mmsId = 101L)
            } finally {
                dsScope.cancel()
            }
        }

    @Test
    fun `WapPushDeliverReceiver rejects inbound MMS with zero Telephony Mms writes when ROLE_SMS is not held`() {
        roleController.holdsRole = false
        val notifBytes = encodeSampleNotificationInd(txId = "revoked-tx-01")
        val receiver =
            WapPushDeliverReceiver().also {
                it.accessGuard = accessGuard
                it.mmsTransportCoordinator = coordinator
            }
        receiver.onReceive(context, buildWapPushIntent(notifBytes, subId = 1))

        assertEquals(0, mmsContentProvider.rawMmsCount())
        assertTrue(smsGateway.downloadCalls.isEmpty())

        val directOutcome = coordinator.handleInboundWapPush(notifBytes, subscriptionId = 1)
        assertTrue(directOutcome is InboundWapPushOutcome.Rejected)
        assertEquals(
            MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED,
            (directOutcome as InboundWapPushOutcome.Rejected).error.code,
        )
        assertEquals(0, mmsContentProvider.rawMmsCount())
    }

    private fun createCoordinator(
        guard: TelephonyAccessGuard,
        adapter: AndroidMmsProviderPersistenceAdapter,
    ): DefaultMmsTransportCoordinator =
        DefaultMmsTransportCoordinator(
            context = context,
            accessGuard = guard,
            carrierConfigResolver = AndroidMmsCarrierConfigResolver(smsGateway),
            attachmentPreparer = MmsAttachmentPreparer(),
            stagingStore = stagingStore,
            pruneScheduler = pruneScheduler,
            persistenceAdapter = adapter,
            smsManagerGateway = smsGateway,
            logger = capturingLogger,
            clockEpochMs = { 1_796_800_123_456L },
        )

    private fun deliverAndCompleteInboundMms(
        guard: TelephonyAccessGuard,
        coordinator: DefaultMmsTransportCoordinator,
        txId: String,
        messageId: String,
        expectedDownloadIndex: Int,
    ) {
        val receiver =
            WapPushDeliverReceiver().also {
                it.accessGuard = guard
                it.mmsTransportCoordinator = coordinator
            }
        receiver.onReceive(context, buildWapPushIntent(encodeSampleNotificationInd(txId), subId = 1))

        assertEquals(expectedDownloadIndex + 1, smsGateway.downloadCalls.size)
        val dlCall = smsGateway.downloadCalls[expectedDownloadIndex]
        val downloading =
            coordinator.transferStates.value.values
                .last() as MmsTransferState.Downloading
        assertTrue(stagingStore.exists(downloading.slotId))
        val notifRow = mmsContentProvider.getRawMmsRow(downloading.mmsId)!!
        assertEquals(MmsMessageType.NOTIFICATION_IND.wireOctet, notifRow.getAsInteger(Telephony.Mms.MESSAGE_TYPE))

        val retrievePdu =
            RetrieveConfPdu(
                transactionId = txId,
                messageId = messageId,
                dateEpochSeconds = 1_796_800_120L,
                from = MmsAddress("+919910055443"),
                to = listOf(MmsAddress("+919899001122")),
                contentType =
                    WspContentType(
                        mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
                        typeParam = WspContentTypeCodec.MIME_SMIL,
                        startParam = "<smil>",
                    ),
                parts = SmilDocumentBuilder.assembleMultipartRelatedParts(textBody = "Inbound custody payload", attachments = emptyList()),
            )
        context.contentResolver.openOutputStream(dlCall.contentUri)!!.use { it.write(MmsPduCodec.encode(retrievePdu)) }
        dlCall.downloadedIntent!!.send(context, Activity.RESULT_OK, Intent())
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runBlocking { MmsTransferResultReceiver.lastDispatchedJob?.join() }

        assertFalse("Staged file must be deleted after callback", stagingStore.exists(downloading.slotId))
        assertNull("Notification row must be superseded", mmsContentProvider.getRawMmsRow(downloading.mmsId))
        val downloaded =
            coordinator.transferStates.value.values
                .filterIsInstance<MmsTransferState.Downloaded>()
                .last()
        val persistedRow = mmsContentProvider.getRawMmsRow(downloaded.mmsId)!!
        assertEquals(MmsMessageType.RETRIEVE_CONF.wireOctet, persistedRow.getAsInteger(Telephony.Mms.MESSAGE_TYPE))
    }

    @Test
    fun `retryFailedOutboundMms resets row to OUTBOX, re-encodes persisted parts and addresses, and completes send`() {
        val sampleImage = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val initial =
            coordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+919876543210"),
                    textBody = "Signed lease attached",
                    attachments = listOf(MmsAttachmentInput("image/jpeg", sampleImage, "lease.jpg")),
                    subscriptionId = 1,
                ),
            ) as MmsSubmissionResult.InFlight

        // Simulate carrier failure marking the row FAILED
        smsGateway.sentCalls
            .last()
            .sentIntent!!
            .send(context, SmsManager.MMS_ERROR_DATA_DISABLED, Intent())
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runBlocking { MmsTransferResultReceiver.lastDispatchedJob?.join() }
        assertEquals(
            Telephony.Mms.MESSAGE_BOX_FAILED,
            persistenceAdapter.readPersistedMessage(initial.mmsId)!!.messageBox,
        )

        // Retry on SIM 2 override -> resets row to OUTBOX, re-encodes SendReqPdu, and dispatches via SmsManager
        val retryResult = coordinator.retryFailedOutboundMms(mmsId = initial.mmsId, subscriptionIdOverride = 2)
        assertTrue("Expected InFlight retry result: $retryResult", retryResult is MmsSubmissionResult.InFlight)
        val retryInFlight = retryResult as MmsSubmissionResult.InFlight
        assertEquals(initial.mmsId, retryInFlight.mmsId)

        val outboxAfterRetry = persistenceAdapter.readPersistedMessage(initial.mmsId)!!
        assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, outboxAfterRetry.messageBox)
        assertEquals(2, outboxAfterRetry.subscriptionId)
        assertNull("Previous failure response status should be cleared", outboxAfterRetry.responseStatus)

        val retryCall = smsGateway.sentCalls.last()
        assertEquals(2, retryCall.subscriptionId)
        val reencodedPdu = (MmsPduCodec.decode(retryCall.capturedPduBytes) as MmsDecodeResult.Success).pdu as SendReqPdu
        assertEquals(listOf("+919876543210"), reencodedPdu.to.map { it.address })
        assertTrue(reencodedPdu.parts.any { it.contentType == "image/jpeg" && it.payload.contentEquals(sampleImage) })
        assertTrue(reencodedPdu.parts.any { it.decodeTextPayload() == "Signed lease attached" })

        // Complete retry with RESULT_OK -> transitions row to SENT
        val okSendConf =
            MmsPduCodec.encode(
                SendConfPdu(
                    transactionId = reencodedPdu.transactionId,
                    responseStatus = MmsResponseStatus.OK,
                    messageId = "mmsc-retry-ok-1",
                ),
            )
        val fillIn = Intent().putExtra(SmsManager.EXTRA_MMS_DATA, okSendConf)
        retryCall.sentIntent!!.send(context, Activity.RESULT_OK, fillIn)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runBlocking { MmsTransferResultReceiver.lastDispatchedJob?.join() }

        val sentAfterRetry = persistenceAdapter.readPersistedMessage(initial.mmsId)!!
        assertEquals(Telephony.Mms.MESSAGE_BOX_SENT, sentAfterRetry.messageBox)
        assertEquals("mmsc-retry-ok-1", sentAfterRetry.messageId)

        // Role revoked rejects retry cleanly
        roleController.holdsRole = false
        val blocked = coordinator.retryFailedOutboundMms(initial.mmsId)
        assertEquals(MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED, (blocked as MmsSubmissionResult.Rejected).error.code)
        roleController.holdsRole = true

        // Missing row rejects retry cleanly
        val missing = coordinator.retryFailedOutboundMms(mmsId = 999_999L)
        assertEquals(MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND, (missing as MmsSubmissionResult.Rejected).error.code)
    }

    @Test
    fun `retryDownloadNotification rejects inactive SIM before staging slot or calling gateway`() {
        val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
        val sim2 = ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Jio", displayName = "SIM 2", isDefaultSms = false)
        val simAwareCoordinator =
            createCoordinatorWithSimProvider(
                FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2), defaultSmsSubId = 11),
            )
        stagingStore.clearAllStagedAndExportedFiles()

        val result =
            simAwareCoordinator.retryDownloadNotification(
                notificationMmsId = 501L,
                contentLocation = "http://10.40.1.9/mms/dl/inactive-sim",
                transactionId = "tx-inactive-sim",
                subscriptionId = 99,
            )

        assertTrue("Expected Rejected result: $result", result is MmsSubmissionResult.Rejected)
        val rejected = result as MmsSubmissionResult.Rejected
        assertEquals(MmsErrorMapper.simSubscriptionInactive(), rejected.error)
        assertEquals(MmsErrorCode.SIM_SUBSCRIPTION_INACTIVE, rejected.error.code)
        assertEquals(MmsRecoveryAction.SELECT_ACTIVE_SIM, rejected.error.recommendedAction)
        assertTrue("Expected zero download gateway calls", smsGateway.downloadCalls.isEmpty())
        assertEquals(0, pruneScheduler.scheduleCalls)
        assertTrue(
            "Expected zero staged download slots",
            stagingStore
                .stagingDirectory()
                .listFiles()
                .orEmpty()
                .isEmpty(),
        )
        val failedStates =
            simAwareCoordinator.transferStates.value.values
                .filterIsInstance<MmsTransferState.Failed>()
        assertEquals(1, failedStates.size)
        assertEquals(501L, failedStates.single().mmsId)
        assertEquals(99, failedStates.single().subscriptionId)
        assertEquals(MmsErrorMapper.simSubscriptionInactive(), failedStates.single().error)
    }

    @Test
    fun `retryDownloadNotification passes through active SIM subscription ID to download gateway`() {
        val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
        val sim2 = ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Jio", displayName = "SIM 2", isDefaultSms = false)
        val simAwareCoordinator =
            createCoordinatorWithSimProvider(
                FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2), defaultSmsSubId = 11),
            )

        val result =
            simAwareCoordinator.retryDownloadNotification(
                notificationMmsId = 502L,
                contentLocation = "http://10.40.1.9/mms/dl/active-sim",
                transactionId = "tx-active-sim",
                subscriptionId = 22,
            )

        assertTrue("Expected InFlight result: $result", result is MmsSubmissionResult.InFlight)
        assertEquals(1, smsGateway.downloadCalls.size)
        assertEquals(22, smsGateway.downloadCalls.single().subscriptionId)
        assertEquals("http://10.40.1.9/mms/dl/active-sim", smsGateway.downloadCalls.single().locationUrl)
    }

    @Test
    fun `retryDownloadNotification falls back to sole active default SMS SIM and passes through default or invalid sub IDs`() {
        val sim1 = ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "SIM 1", isDefaultSms = true)
        val singleSimCoordinator =
            createCoordinatorWithSimProvider(
                FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1), defaultSmsSubId = 11),
            )

        val fallbackResult =
            singleSimCoordinator.retryDownloadNotification(
                notificationMmsId = 503L,
                contentLocation = "http://10.40.1.9/mms/dl/fallback-sim",
                transactionId = "tx-fallback-sim",
                subscriptionId = 99,
            )

        assertTrue("Expected InFlight fallback result: $fallbackResult", fallbackResult is MmsSubmissionResult.InFlight)
        assertEquals(1, smsGateway.downloadCalls.size)
        assertEquals(11, smsGateway.downloadCalls.single().subscriptionId)

        val noSimCoordinator =
            createCoordinatorWithSimProvider(
                FakeActiveSimProvider(
                    hasPermission = true,
                    sims = emptyList(),
                    defaultSmsSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                ),
            )

        val defaultSubResult =
            noSimCoordinator.retryDownloadNotification(
                notificationMmsId = 504L,
                contentLocation = "http://10.40.1.9/mms/dl/default-sub",
                transactionId = "tx-default-sub",
                subscriptionId = SubscriptionManager.DEFAULT_SUBSCRIPTION_ID,
            )
        assertTrue("Expected InFlight default subId result: $defaultSubResult", defaultSubResult is MmsSubmissionResult.InFlight)

        val invalidSubResult =
            noSimCoordinator.retryDownloadNotification(
                notificationMmsId = 505L,
                contentLocation = "http://10.40.1.9/mms/dl/invalid-sub",
                transactionId = "tx-invalid-sub",
                subscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            )
        assertTrue("Expected InFlight invalid subId result: $invalidSubResult", invalidSubResult is MmsSubmissionResult.InFlight)

        assertEquals(
            listOf(11, SubscriptionManager.DEFAULT_SUBSCRIPTION_ID, SubscriptionManager.INVALID_SUBSCRIPTION_ID),
            smsGateway.downloadCalls.map { it.subscriptionId },
        )
    }

    private fun createCoordinatorWithSimProvider(activeSimProvider: ActiveSimProvider): DefaultMmsTransportCoordinator =
        DefaultMmsTransportCoordinator(
            context = context,
            accessGuard = accessGuard,
            carrierConfigResolver = AndroidMmsCarrierConfigResolver(smsGateway),
            attachmentPreparer = MmsAttachmentPreparer(),
            stagingStore = stagingStore,
            pruneScheduler = pruneScheduler,
            persistenceAdapter = persistenceAdapter,
            smsManagerGateway = smsGateway,
            logger = capturingLogger,
            clockEpochMs = { 1_796_800_123_456L },
            activeSimProvider = activeSimProvider,
        )

    private class FakeActiveSimProvider(
        private val hasPermission: Boolean,
        private val sims: List<ActiveSimSlot>,
        private val defaultSmsSubId: Int,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = hasPermission

        override fun getActiveSims(): List<ActiveSimSlot> = sims

        override fun getDefaultSmsSubscriptionId(): Int = defaultSmsSubId
    }

    private fun assertHistoricalReadsAndSendsBlocked(
        adapter: AndroidMmsProviderPersistenceAdapter,
        coordinator: DefaultMmsTransportCoordinator,
        mmsId: Long,
    ) {
        assertThrows(IllegalStateException::class.java) { adapter.readPersistedMessage(mmsId) }
        val sendReq =
            SendReqPdu(
                transactionId = "blocked-out-tx",
                dateEpochSeconds = 1_796_800_123L,
                from = null,
                to = listOf(MmsAddress("+919800000001")),
                parts = SmilDocumentBuilder.assembleMultipartRelatedParts(textBody = "Blocked", attachments = emptyList()),
            )
        assertThrows(IllegalStateException::class.java) {
            adapter.persistOutboundSendReq(sendReq, encodedSizeBytes = 128, subscriptionId = 1, now = EpochMillis(1_796_800_123_456L))
        }
        val blockedSend = coordinator.sendMultimediaMessage(OutboundMmsRequest(recipients = listOf("+919800000001"), textBody = "Blocked"))
        assertEquals(MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED, (blockedSend as MmsSubmissionResult.Rejected).error.code)
        val blockedRetry = coordinator.retryDownloadNotification(mmsId, "http://10.0.0.1/dl", "tx-retry", subscriptionId = 1)
        assertEquals(MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED, (blockedRetry as MmsSubmissionResult.Rejected).error.code)
    }

    private fun encodeSampleNotificationInd(txId: String): ByteArray =
        MmsPduCodec.encode(
            NotificationIndPdu(
                transactionId = txId,
                from = MmsAddress("+919910055443"),
                subject = MmsEncodedText("Cold custody test"),
                messageSizeBytes = 1024L,
                expirySeconds = 86_400L,
                contentLocation = "http://10.40.1.9/mms/dl/$txId",
            ),
        )

    private fun buildWapPushIntent(
        pduBytes: ByteArray,
        subId: Int,
    ): Intent =
        Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
            type = WapPushDeliverReceiver.MMS_WAP_PUSH_MIME_TYPE
            putExtra(WapPushDeliverReceiver.EXTRA_WAP_PUSH_DATA, pduBytes)
            putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, subId)
        }

    private class FakeSmsRoleController(
        var holdsRole: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = holdsRole

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class FakeOnboardingStateStore(
        completed: Boolean,
    ) : OnboardingStateStore {
        private val flow =
            MutableStateFlow(
                if (completed) OnboardingCompletionState.Completed else OnboardingCompletionState.Incomplete,
            )
        override val completionState: StateFlow<OnboardingCompletionState> = flow

        override suspend fun markOnboardingCompleted() {
            flow.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            flow.value = OnboardingCompletionState.Incomplete
        }
    }

    private class CountingPruneScheduler : MmsStagedFilePruneScheduler {
        var scheduleCalls: Int = 0

        override fun scheduleOrphanPrune(
            initialDelayMinutes: Long,
            maxAgeMillis: Long,
        ) {
            scheduleCalls++
        }
    }

    private class CapturingAuditLogger : AppLogger {
        private val lines = mutableListOf<String>()

        override fun info(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) {
            lines += "I/$tag: event=${event.code} ${attributes.entries.joinToString(" ") { "${it.key}=${it.value.render()}" }}"
        }

        override fun warn(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) {
            lines += "W/$tag: event=${event.code} ${attributes.entries.joinToString(" ") { "${it.key}=${it.value.render()}" }}"
        }

        override fun error(
            tag: String,
            event: LogEvent,
            throwable: Throwable?,
            attributes: Map<String, LogAttributeValue>,
        ) {
            val renderedAttrs = attributes.entries.joinToString(" ") { "${it.key}=${it.value.render()}" }
            lines += "E/$tag: event=${event.code} $renderedAttrs (${throwable?.javaClass?.simpleName.orEmpty()})"
        }

        override fun info(
            tag: String,
            event: String,
        ) {
            lines += "I/$tag: $event"
        }

        override fun warn(
            tag: String,
            event: String,
        ) {
            lines += "W/$tag: $event"
        }

        override fun error(
            tag: String,
            event: String,
            throwableClass: String?,
        ) {
            lines += "E/$tag: $event (${throwableClass.orEmpty()})"
        }

        fun assertZeroPii(forbiddenSubstrings: List<String>) {
            for (line in lines) {
                for (secret in forbiddenSubstrings) {
                    assertFalse("PII '$secret' leaked into log line: $line", line.contains(secret, ignoreCase = true))
                }
            }
        }
    }

    private class RecordingMmsSmsManagerGateway(
        private val context: Context,
    ) : MmsSmsManagerGateway {
        data class SentCall(
            val subscriptionId: Int,
            val contentUri: Uri,
            val locationUrl: String?,
            val capturedPduBytes: ByteArray,
            val sentIntent: PendingIntent?,
            val sentIntentTransferId: String?,
        )

        data class DownloadCall(
            val subscriptionId: Int,
            val locationUrl: String,
            val contentUri: Uri,
            val downloadedIntent: PendingIntent?,
        )

        val carrierConfigs = mutableMapOf<Int, Bundle>()
        val sentCalls = mutableListOf<SentCall>()
        val downloadCalls = mutableListOf<DownloadCall>()

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = carrierConfigs[subscriptionId]

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            val bytes = context.contentResolver.openInputStream(contentUri)!!.use { it.readBytes() }
            val shadowPi = sentIntent?.let { Shadows.shadowOf(it) }
            val transferId = shadowPi?.savedIntent?.getStringExtra(MmsTransferResultReceiver.EXTRA_TRANSFER_ID)
            sentCalls += SentCall(subscriptionId, contentUri, locationUrl, bytes, sentIntent, transferId)
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) {
            downloadCalls += DownloadCall(subscriptionId, locationUrl, contentUri, downloadedIntent)
        }
    }

    class InMemoryTelephonyMmsProvider : ContentProvider() {
        private var nextMmsId = 100L
        private var nextPartId = 500L
        private val mmsRows = LinkedHashMap<Long, ContentValues>()
        private val addrRows = LinkedHashMap<Long, MutableList<ContentValues>>()
        private val partRows = LinkedHashMap<Long, ContentValues>()
        private var blobDir: File? = null

        fun reset(cacheDir: File) {
            nextMmsId = 100L
            nextPartId = 500L
            mmsRows.clear()
            addrRows.clear()
            partRows.clear()
            blobDir =
                File(cacheDir, "test_mms_provider_blobs").apply {
                    mkdirs()
                    listFiles()?.forEach { it.delete() }
                }
        }

        fun getRawMmsRow(mmsId: Long): ContentValues? = mmsRows[mmsId]

        fun rawMmsCount(): Int = mmsRows.size

        fun allRawMmsRows(): List<ContentValues> = mmsRows.values.toList()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val segments = uri.pathSegments
            return when {
                segments.isEmpty() -> {
                    val id = nextMmsId++
                    mmsRows[id] =
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, id)
                        }
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, id)
                }
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    val list = addrRows.getOrPut(mmsId) { mutableListOf() }
                    list += ContentValues(values ?: ContentValues())
                    Uri.withAppendedPath(uri, list.size.toString())
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val partId = nextPartId++
                    partRows[partId] =
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, partId)
                            put(Telephony.Mms.Part.MSG_ID, segments[0].toLong())
                        }
                    Uri.parse("content://mms/part/$partId")
                }
                else -> error("Unsupported insert URI: $uri")
            }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val segments = uri.pathSegments
            if (segments.size == 1) {
                val id = segments[0].toLong()
                val existing = mmsRows[id] ?: return 0
                if (values != null) existing.putAll(values)
                return 1
            }
            if (segments.isEmpty() && selection == "${Telephony.Mms.MESSAGE_ID} = ?" && !selectionArgs.isNullOrEmpty()) {
                val targetMsgId = selectionArgs[0]
                var count = 0
                for (row in mmsRows.values) {
                    if (row.getAsString(Telephony.Mms.MESSAGE_ID) == targetMsgId) {
                        if (values != null) row.putAll(values)
                        count++
                    }
                }
                return count
            }
            return 0
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val segments = uri.pathSegments
            if (segments.size == 1) {
                val id = segments[0].toLong()
                return if (mmsRows.remove(id) != null) 1 else 0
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
            val segments = uri.pathSegments
            val cols = projection ?: arrayOf(BaseColumns._ID)
            val cursor = MatrixCursor(cols)
            when {
                segments.size == 1 -> {
                    val id = segments[0].toLong()
                    mmsRows[id]?.let { row ->
                        cursor.addRow(cols.map { row.get(it) }.toTypedArray())
                    }
                }
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    for (row in addrRows[mmsId].orEmpty()) {
                        cursor.addRow(cols.map { row.get(it) }.toTypedArray())
                    }
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    for (row in partRows.values.filter { it.getAsLong(Telephony.Mms.Part.MSG_ID) == mmsId }) {
                        cursor.addRow(cols.map { row.get(it) }.toTypedArray())
                    }
                }
            }
            return cursor
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            val partId = uri.lastPathSegment!!.toLong()
            val dir = blobDir ?: File(System.getProperty("java.io.tmpdir"), "mms_blobs").apply { mkdirs() }
            val file = File(dir, "part_$partId.bin")
            val pfdMode =
                if (mode.contains("w")) {
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE
                } else {
                    ParcelFileDescriptor.MODE_READ_ONLY
                }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun getType(uri: Uri): String? = null
    }
}
