package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.Telephony
import android.provider.Telephony.Mms
import android.telephony.SmsManager
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.android.messaging.mmslib.ContentType
import com.android.messaging.mmslib.pdu.PduHeaders
import com.android.messaging.mmslib.pdu.PduPersister
import com.android.messaging.mmslib.pdu.RetrieveConf
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RoomMmsMetadataSyncRepository
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsAttachmentDraft
import com.mysmsapp.privatesms.core.model.MmsDirection
import com.mysmsapp.privatesms.core.model.MmsFailureReason
import com.mysmsapp.privatesms.core.model.MmsSendRequest
import com.mysmsapp.privatesms.core.model.MmsTransferState
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import android.content.Intent

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsPersistenceAndSyncTest {

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var metadataRepo: RoomMmsMetadataSyncRepository
    private lateinit var stagingManager: MmsStagingFileManager
    private lateinit var client: PlatformMmsClient
    private lateinit var wapPushProcessor: WapPushProcessor
    private val ipcCalls = mutableListOf<MultimediaIpcCall>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        InMemoryTelephonyMmsProvider.resetAndRegister()

        db = PrivateSmsDatabase.buildEncrypted(
            context = context,
            keyProvider = object : DatabaseKeyProvider {
                override fun getOrCreatePassphrase(): ByteArray = ByteArray(32) { 0x33 }
            },
            customHelperFactory = FrameworkSQLiteOpenHelperFactory()
        )
        metadataRepo = RoomMmsMetadataSyncRepository(db.mmsMetadataDao())
        val logger = PrivacySafeLogger(emitToLogcat = false)
        val smsFactory = SubscriptionSmsManagerFactory(context, logger)
        val carrierReader = MmsCarrierConfigReader(smsFactory)
        val payloadBuilder = MmsPduPayloadBuilder(context, logger)
        stagingManager = MmsStagingFileManager(context, logger = logger)
        val persistence = MmsPersistenceCoordinator(context, metadataRepo, logger = logger)

        ipcCalls.clear()
        client = PlatformMmsClient(
            context = context,
            smsManagerProvider = smsFactory,
            carrierConfigReader = carrierReader,
            payloadBuilder = payloadBuilder,
            stagingFileManager = stagingManager,
            persistenceCoordinator = persistence,
            ipcGateway = { call -> ipcCalls += call },
            logger = logger
        )
        wapPushProcessor = WapPushProcessor(
            smsManagerProvider = smsFactory,
            carrierConfigReader = carrierReader,
            persistenceCoordinator = persistence,
            mmsClient = client,
            logger = logger
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `outbound MMS persists to Telephony Mms Outbox, moves to Sent on SendConf, and updates to DELIVERED only upon DeliveryInd`() = runTest {
        val jpegBytes = ByteArrayOutputStream().also { out ->
            val bmp = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.GREEN)
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
            bmp.recycle()
        }.toByteArray()

        val initiated = client.sendMultimediaMessage(
            MmsSendRequest(
                transferId = "send-e2e-1",
                subscriptionId = 2,
                recipients = listOf("+919812345678"),
                bodyText = "End-to-end outbound MMS test",
                attachments = listOf(MmsAttachmentDraft(rawBytes = jpegBytes, mimeType = ContentType.IMAGE_JPEG))
            )
        )

        val mmsId = ContentUris.parseId(initiated.providerUri!!)
        assertEquals(Mms.MESSAGE_BOX_OUTBOX, InMemoryTelephonyMmsProvider.messageTable[mmsId]?.values?.getAsInteger(Mms.MESSAGE_BOX))

        val inFlightMeta = metadataRepo.getMetadata(mmsId)
        assertNotNull(inFlightMeta)
        assertEquals(MmsDirection.OUTBOUND, inFlightMeta!!.direction)
        assertEquals(MmsTransferState.STAGED_IN_FLIGHT, inFlightMeta.transferState)

        // Simulate OS radio callback with M-Send.conf carrying carrier Message-ID
        val sendConfBytes = AospPduCodecTest.buildBinarySendConf(
            transactionId = "Tsend-e2e-1",
            messageId = "carrier-msg-id-777",
            responseStatus = PduHeaders.RESPONSE_STATUS_OK
        )
        val sentCallbackIntent = client.buildCallbackIntentForTestingOrInternal(
            transferId = initiated.transferId,
            isInboundDownload = false,
            subscriptionId = initiated.subscriptionId,
            providerUri = initiated.providerUri,
            stagedContentUri = initiated.stagedContentUri
        ).apply {
            putExtra(SmsManager.EXTRA_MMS_DATA, sendConfBytes)
        }

        val outcome = client.handleTransferCallback(Activity.RESULT_OK, sentCallbackIntent)
        assertNotNull(outcome)
        assertEquals(MmsTransferState.SENT, outcome!!.transferState)

        // Provider row moved from Outbox (4) to Sent (2) with carrier MESSAGE_ID; state is SENT (not DELIVERED yet!)
        val sentProviderRow = InMemoryTelephonyMmsProvider.messageTable[mmsId]!!.values
        assertEquals(Mms.MESSAGE_BOX_SENT, sentProviderRow.getAsInteger(Mms.MESSAGE_BOX))
        assertEquals("carrier-msg-id-777", sentProviderRow.getAsString(Mms.MESSAGE_ID))
        assertEquals(MmsTransferState.SENT, metadataRepo.getMetadata(mmsId)!!.transferState)

        // Now deliver an explicit carrier M-Delivery.ind WAP push confirming retrieval
        val deliveryPushBytes = AospPduCodecTest.buildBinaryDeliveryInd(
            messageId = "carrier-msg-id-777",
            recipient = "+919812345678",
            status = PduHeaders.STATUS_RETRIEVED
        )
        val deliveryIntent = Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
            type = ContentType.MMS_MESSAGE
            putExtra("data", deliveryPushBytes)
        }
        val deliveryRes = wapPushProcessor.processWapPushIntent(deliveryIntent)
        assertEquals(WapPushResult.DeliveryReportHandled, deliveryRes)
        assertEquals(MmsTransferState.DELIVERED, metadataRepo.getMetadata(mmsId)!!.transferState)
    }

    @Test
    fun `outbound MMS failure marks Telephony Mms row MESSAGE_BOX_FAILED and syncs retryable failure reason`() = runTest {
        val initiated = client.sendMultimediaMessage(
            MmsSendRequest(
                transferId = "send-fail-e2e",
                subscriptionId = 1,
                recipients = listOf("+919800011122"),
                bodyText = "Will fail due to mobile data off"
            )
        )
        val mmsId = ContentUris.parseId(initiated.providerUri!!)

        val callbackIntent = client.buildCallbackIntentForTestingOrInternal(
            transferId = initiated.transferId,
            isInboundDownload = false,
            subscriptionId = initiated.subscriptionId,
            providerUri = initiated.providerUri,
            stagedContentUri = initiated.stagedContentUri
        )
        client.handleTransferCallback(SmsManager.MMS_ERROR_NO_DATA_NETWORK, callbackIntent)

        assertEquals(
            Mms.MESSAGE_BOX_FAILED,
            InMemoryTelephonyMmsProvider.messageTable[mmsId]!!.values.getAsInteger(Mms.MESSAGE_BOX)
        )
        val synced = metadataRepo.getMetadata(mmsId)!!
        assertEquals(MmsTransferState.FAILED_RETRYABLE, synced.transferState)
        assertEquals(MmsFailureReason.NO_DATA_NETWORK, synced.failureReason)
    }

    @Test
    fun `inbound NotificationInd is persisted, downloaded RetrieveConf replaces notification in Inbox, and parts load cleanly`() = runTest {
        val notifBytes = AospPduCodecTest.buildBinaryNotificationInd(
            transactionId = "TX-INBOUND-55",
            contentLocation = "http://100.1.201.171:8002/mms/inbound55",
            fromNumber = "+919877766655",
            messageSize = 42_000L
        )
        val pushIntent = Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
            type = ContentType.MMS_MESSAGE
            putExtra("data", notifBytes)
        }

        val pushResult = wapPushProcessor.processWapPushIntent(pushIntent) as WapPushResult.NotificationHandled
        assertTrue(pushResult.downloadInitiated)
        val notifUri = android.net.Uri.parse(pushResult.notification.notificationProviderUri!!)
        val notifId = ContentUris.parseId(notifUri)
        assertNotNull(metadataRepo.getMetadata(notifId))

        // Capture the staged download URI passed to SmsManager.downloadMultimediaMessage
        val downloadIpc = ipcCalls.single() as MultimediaIpcCall.Download
        val jpegAttachment = ByteArrayOutputStream().also { out ->
            val bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.MAGENTA)
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bmp.recycle()
        }.toByteArray()

        val retrieveConfBytes = AospPduCodecTest.buildBinaryRetrieveConf(
            transactionId = "TX-INBOUND-55",
            messageId = "mmsc-inbound-55",
            fromNumber = "+919877766655",
            toNumbers = listOf("+919811112222"),
            textBody = "Downloaded MMS caption text",
            extraImageBytes = jpegAttachment
        )

        // Simulate radio process writing RetrieveConf bytes into our FileProvider URI
        context.contentResolver.openOutputStream(downloadIpc.contentUri)!!.use { out ->
            out.write(retrieveConfBytes)
        }

        // Extract transferId from staged URI filename (download_<transferId>.pdu)
        val fileName = downloadIpc.contentUri.lastPathSegment!!
        val transferId = fileName.removePrefix("download_").removeSuffix(".pdu")
        val callbackIntent = client.buildCallbackIntentForTestingOrInternal(
            transferId = transferId,
            isInboundDownload = true,
            subscriptionId = pushResult.notification.subscriptionId,
            providerUri = notifUri,
            stagedContentUri = downloadIpc.contentUri
        )

        val outcome = client.handleTransferCallback(Activity.RESULT_OK, callbackIntent)
        assertNotNull(outcome)
        assertEquals(MmsTransferState.DOWNLOADED, outcome!!.transferState)

        // Superseded NotificationInd placeholder was deleted from provider and Room metadata
        assertNull(InMemoryTelephonyMmsProvider.messageTable[notifId])
        assertNull(metadataRepo.getMetadata(notifId))

        // New RetrieveConf row exists in Telephony.Mms.Inbox and loads back via PduPersister.load()
        val persistedEntry = InMemoryTelephonyMmsProvider.messageTable.values.single()
        assertEquals(Mms.MESSAGE_BOX_INBOX, persistedEntry.values.getAsInteger(Mms.MESSAGE_BOX))

        val loadedPdu = PduPersister.getPduPersister(context)
            .load(ContentUris.withAppendedId(Mms.Inbox.CONTENT_URI, persistedEntry.id)) as? RetrieveConf
        assertNotNull(loadedPdu)
        assertEquals(2, loadedPdu!!.body.partsNum)

        val syncedMeta = metadataRepo.getMetadata(persistedEntry.id)
        assertNotNull(syncedMeta)
        assertEquals(MmsDirection.INBOUND, syncedMeta!!.direction)
        assertEquals(MmsTransferState.DOWNLOADED, syncedMeta.transferState)
        assertEquals(2, syncedMeta.attachments.size)
    }
}
