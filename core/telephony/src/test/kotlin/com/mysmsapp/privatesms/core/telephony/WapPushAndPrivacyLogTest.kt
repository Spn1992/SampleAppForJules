package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.android.messaging.mmslib.ContentType
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RoomMmsMetadataSyncRepository
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WapPushAndPrivacyLogTest {

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var logger: PrivacySafeLogger
    private val dispatchedIpcCalls = mutableListOf<MultimediaIpcCall>()
    private lateinit var processor: WapPushProcessor

    @Before
    fun setUp() {
        ShadowLog.clear()
        context = ApplicationProvider.getApplicationContext()
        InMemoryTelephonyMmsProvider.resetAndRegister()

        val subManager = context.getSystemService(SubscriptionManager::class.java)
        val shadowSub = Shadows.shadowOf(subManager)
        val sim2Airtel = ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder()
            .setId(9)
            .setSimSlotIndex(1)
            .setCarrierName("Airtel")
            .setDisplayName("Airtel SIM 2")
            .buildSubscriptionInfo()
        shadowSub.setActiveSubscriptionInfos(sim2Airtel)

        db = PrivateSmsDatabase.buildEncrypted(
            context = context,
            keyProvider = object : DatabaseKeyProvider {
                override fun getOrCreatePassphrase(): ByteArray = ByteArray(32) { 0x22 }
            },
            customHelperFactory = FrameworkSQLiteOpenHelperFactory()
        )
        logger = PrivacySafeLogger(emitToLogcat = true)
        dispatchedIpcCalls.clear()

        val smsFactory = SubscriptionSmsManagerFactory(context, logger)
        val carrierReader = MmsCarrierConfigReader(smsFactory)
        val persistence = MmsPersistenceCoordinator(
            context = context,
            metadataSyncRepository = RoomMmsMetadataSyncRepository(db.mmsMetadataDao()),
            logger = logger
        )
        val mmsClient = PlatformMmsClient(
            context = context,
            smsManagerProvider = smsFactory,
            carrierConfigReader = carrierReader,
            payloadBuilder = MmsPduPayloadBuilder(context, logger),
            stagingFileManager = MmsStagingFileManager(context, logger = logger),
            persistenceCoordinator = persistence,
            ipcGateway = { call -> dispatchedIpcCalls += call },
            logger = logger
        )
        processor = WapPushProcessor(
            smsManagerProvider = smsFactory,
            carrierConfigReader = carrierReader,
            persistenceCoordinator = persistence,
            mmsClient = mmsClient,
            logger = logger
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `processes valid dual-SIM WAP_PUSH_DELIVER and delegates downloadMultimediaMessage to receiving SIM without logging PII`() = runTest {
        val sensitiveSender = "+919845099887"
        val sensitiveLocation = "http://100.1.201.171:8002/mms/secret_family_photo.jpg"
        val pushBytes = AospPduCodecTest.buildBinaryNotificationInd(
            transactionId = "TX-AIRTEL-77",
            contentLocation = sensitiveLocation,
            fromNumber = sensitiveSender,
            messageSize = 65_536L
        )

        val pushIntent = Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
            type = ContentType.MMS_MESSAGE
            putExtra("data", pushBytes)
            putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 9)
        }

        val result = processor.processWapPushIntent(pushIntent)
        assertTrue(result is WapPushResult.NotificationHandled)
        val handled = result as WapPushResult.NotificationHandled
        assertTrue(handled.downloadInitiated)
        assertEquals(9, handled.notification.subscriptionId)

        assertEquals(1, dispatchedIpcCalls.size)
        val downloadCall = dispatchedIpcCalls.single() as MultimediaIpcCall.Download
        assertEquals(9, downloadCall.smsManager.subscriptionId)
        assertEquals(sensitiveLocation, downloadCall.locationUrl)

        // Assert zero PII (phone numbers, attachment names, MMSC URLs) in PrivacySafeLogger OR Android Logcat
        assertLogsContainZeroSensitiveValues(
            forbiddenTokens = listOf("9845099887", "secret_family_photo.jpg", "100.1.201.171")
        )
    }

    @Test
    fun `validates malformed, truncated, oversized, and hostile WAP_PUSH_DELIVER extras without crashing`() = runTest {
        val malformedCases = listOf<Intent?>(
            null,
            Intent("com.example.WRONG_ACTION"),
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply { type = "text/plain" },
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply { type = ContentType.MMS_MESSAGE },
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = ContentType.MMS_MESSAGE
                putExtra("data", ByteArray(0))
            },
            // Oversized (> 64 KiB) WAP push payload
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = ContentType.MMS_MESSAGE
                putExtra("data", ByteArray(70 * 1024) { 0x8C.toByte() })
            },
            // Truncated mid-header binary PDU
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = ContentType.MMS_MESSAGE
                putExtra("data", byteArrayOf(0x8C.toByte(), 0x82.toByte(), 0x98.toByte(), 0x41))
            },
            // Corrupted length-determinant integer overflow attempt
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = ContentType.MMS_MESSAGE
                putExtra(
                    "data",
                    byteArrayOf(
                        0x8C.toByte(), 0x82.toByte(),
                        0x89.toByte(), 0x1F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F
                    )
                )
            },
            // Hostile file:// content-location SSRF/local-file attempt inside otherwise valid NotificationInd
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = ContentType.MMS_MESSAGE
                putExtra(
                    "data",
                    AospPduCodecTest.buildBinaryNotificationInd(
                        transactionId = "TX-EVIL-FILE",
                        contentLocation = "file:///data/data/com.mysmsapp.privatesms/databases/secret.db",
                        fromNumber = "+919900112233"
                    )
                )
            }
        )

        malformedCases.forEach { badIntent ->
            val res = processor.processWapPushIntent(badIntent)
            assertTrue("Expected RejectedInvalidPush for $badIntent but got $res", res is WapPushResult.RejectedInvalidPush)
        }

        assertEquals("No download IPC should be triggered for malformed WAP pushes", 0, dispatchedIpcCalls.size)
        assertLogsContainZeroSensitiveValues(
            forbiddenTokens = listOf("9900112233", "secret.db")
        )
    }

    private fun assertLogsContainZeroSensitiveValues(forbiddenTokens: List<String>) {
        val structuredDump = logger.entriesSnapshot().joinToString("\n") { it.formattedMessage() }
        val logcatDump = ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }
        for (token in forbiddenTokens) {
            assertFalse("Structured log leaked sensitive token '$token': $structuredDump", structuredDump.contains(token))
            assertFalse("Logcat leaked sensitive token '$token': $logcatDump", logcatDump.contains(token))
        }
    }
}
