package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.content.Context
import android.telephony.SmsManager
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.common.Clock
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RoomMmsMetadataSyncRepository
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsPushNotification
import com.mysmsapp.privatesms.core.model.MmsSendRequest
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StagingAndCleanupTest {

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        InMemoryTelephonyMmsProvider.resetAndRegister()
        File(context.cacheDir, MmsStagingFileManager.STAGING_SUBDIR).deleteRecursively()

        db = PrivateSmsDatabase.buildEncrypted(
            context = context,
            keyProvider = object : DatabaseKeyProvider {
                override fun getOrCreatePassphrase(): ByteArray = ByteArray(32) { 0x11 }
            },
            customHelperFactory = FrameworkSQLiteOpenHelperFactory()
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `stages single-file FileProvider URI in private cache and deletes immediately when PendingIntent callback fires`() = runTest {
        val logger = PrivacySafeLogger(emitToLogcat = false)
        val smsFactory = SubscriptionSmsManagerFactory(context, logger)
        val carrierReader = MmsCarrierConfigReader(smsFactory)
        val payloadBuilder = MmsPduPayloadBuilder(context, logger)
        val stagingManager = MmsStagingFileManager(context = context, logger = logger)
        val persistence = MmsPersistenceCoordinator(
            context = context,
            metadataSyncRepository = RoomMmsMetadataSyncRepository(db.mmsMetadataDao()),
            logger = logger
        )

        val recordedIpcCalls = mutableListOf<MultimediaIpcCall>()
        val client = PlatformMmsClient(
            context = context,
            smsManagerProvider = smsFactory,
            carrierConfigReader = carrierReader,
            payloadBuilder = payloadBuilder,
            stagingFileManager = stagingManager,
            persistenceCoordinator = persistence,
            ipcGateway = { call -> recordedIpcCalls += call },
            logger = logger
        )

        // 1. Outbound send stages a single file under cacheDir/mms_pdu_staging/ with content:// authority
        val initiated = client.sendMultimediaMessage(
            MmsSendRequest(
                transferId = "outbound-clean-1",
                subscriptionId = 1,
                recipients = listOf("+919876500001"),
                bodyText = "Testing FileProvider staging and cleanup"
            )
        )

        val stagedOutboundFile = stagingManager.resolveStagedFile("outbound-clean-1", isInboundDownload = false)
        assertTrue("Staged PDU file must exist while IPC is in flight", stagedOutboundFile.exists())
        assertEquals("content", initiated.stagedContentUri.scheme)
        assertEquals("${context.packageName}.mmsprovider", initiated.stagedContentUri.authority)

        // Verify FileProvider serves the exact staged bytes via ContentResolver
        val servedBytes = context.contentResolver.openInputStream(initiated.stagedContentUri)!!.use { it.readBytes() }
        assertArrayEquals(stagedOutboundFile.readBytes(), servedBytes)
        assertEquals(1, recordedIpcCalls.size)

        // Verify unauthenticated forged callback is rejected and does NOT tamper with in-flight transfer
        val forgedIntent = client.buildCallbackIntentForTestingOrInternal(
            transferId = initiated.transferId,
            isInboundDownload = false,
            subscriptionId = initiated.subscriptionId,
            providerUri = initiated.providerUri,
            stagedContentUri = initiated.stagedContentUri
        ).apply {
            putExtra(PlatformMmsClient.EXTRA_CALLBACK_TOKEN, "forged-token")
        }
        assertNull(client.handleTransferCallback(Activity.RESULT_OK, forgedIntent))
        assertTrue(stagedOutboundFile.exists())

        // Fire legitimate PendingIntent callback -> file MUST be deleted immediately
        val validCallbackIntent = client.buildCallbackIntentForTestingOrInternal(
            transferId = initiated.transferId,
            isInboundDownload = false,
            subscriptionId = initiated.subscriptionId,
            providerUri = initiated.providerUri,
            stagedContentUri = initiated.stagedContentUri
        )
        val outcome = client.handleTransferCallback(Activity.RESULT_OK, validCallbackIntent)
        assertNotNull(outcome)
        assertTrue(outcome!!.isSuccess)
        assertFalse("Staged outbound PDU file must be deleted immediately on callback", stagedOutboundFile.exists())

        // 2. Inbound download failure ALSO deletes staged target file immediately
        val inboundInitiated = client.downloadMultimediaMessage(
            transferId = "inbound-fail-cleanup",
            notification = MmsPushNotification(
                transactionId = "TX-IN-1",
                contentLocationUrl = "http://100.1.201.171:8002/mms/fail1",
                subscriptionId = 1,
                messageSizeBytes = 20_480L,
                expiryEpochSeconds = 3600L,
                senderAddress = "+919876500002",
                subject = null
            )
        )
        val stagedInboundFile = stagingManager.resolveStagedFile("inbound-fail-cleanup", isInboundDownload = true)
        assertTrue(stagedInboundFile.exists())

        val failCallback = client.buildCallbackIntentForTestingOrInternal(
            transferId = inboundInitiated.transferId,
            isInboundDownload = true,
            subscriptionId = inboundInitiated.subscriptionId,
            providerUri = null,
            stagedContentUri = inboundInitiated.stagedContentUri
        )
        val failOutcome = client.handleTransferCallback(SmsManager.MMS_ERROR_NO_DATA_NETWORK, failCallback)
        assertNotNull(failOutcome)
        assertFalse(failOutcome!!.isSuccess)
        assertFalse("Staged inbound PDU file must be deleted even when radio transfer fails", stagedInboundFile.exists())
    }

    @Test
    fun `StalePduCleanupWorker sweeps orphaned PDU files while preserving fresh in-flight files`() = runTest {
        var fakeNow = 1_700_500_000_000L
        val manager = MmsStagingFileManager(
            context = context,
            clock = Clock { fakeNow }
        )

        val stale = manager.stageOutboundPdu("stale-orphan", byteArrayOf(0x01, 0x02, 0x03))
        stale.file.setLastModified(System.currentTimeMillis() - (2L * 60L * 60L * 1000L)) // 2 hours old

        val fresh = manager.stageOutboundPdu("fresh-inflight", byteArrayOf(0x04, 0x05, 0x06))
        fresh.file.setLastModified(System.currentTimeMillis())

        val worker = TestListenableWorkerBuilder<StalePduCleanupWorker>(context)
            .setInputData(workDataOf(StalePduCleanupWorker.KEY_MAX_AGE_MILLIS to (30L * 60L * 1000L)))
            .build()

        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertFalse("Orphaned stale PDU file should be swept by WorkManager", stale.file.exists())
        assertTrue("Fresh in-flight PDU file should remain untouched", fresh.file.exists())
    }
}
