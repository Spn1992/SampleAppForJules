package com.mysmsapp.privatesms.core.telephony.mms

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsRetrieveStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MmsProviderPersistenceUnificationTest {
    private lateinit var context: Context
    private lateinit var provider: ConfigurableMmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        provider = Robolectric.setupContentProvider(ConfigurableMmsProvider::class.java, "mms")
    }

    @Test
    fun `insertAddressRow throws IOException when ContentResolver returns null URI`() {
        provider.failAddrInsert = true
        try {
            MmsProviderPersistenceHelper.insertAddressRow(
                resolver = context.contentResolver,
                mmsId = 10L,
                address = MmsAddress("+15550001111"),
                addrType = 0x89,
            )
            fail("Expected IOException on null address insert URI")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("Telephony.Mms.Addr"))
        }
    }

    @Test
    fun `insertPartRow throws IOException when binary output stream cannot be opened`() {
        provider.failPartOpenFile = true
        val binaryPart =
            MmsPart(
                contentType = "image/jpeg",
                payload = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
            )
        try {
            MmsProviderPersistenceHelper.insertPartRow(
                resolver = context.contentResolver,
                mmsId = 11L,
                seqOrder = 0,
                part = binaryPart,
            )
            fail("Expected IOException when binary part output stream is null")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("output stream") || expected.message.orEmpty().isNotEmpty())
        }
    }

    @Test
    fun `whitespace-only subjects are omitted by both AndroidMmsProviderPersistenceAdapter and InboundMmsPersistenceHandler`() =
        runTest {
            val retrieveConf =
                RetrieveConfPdu(
                    transactionId = "tx-blank-subj",
                    messageId = "msg-blank-subj",
                    dateEpochSeconds = 1_750_000_100L,
                    from = MmsAddress("+15551112222"),
                    to = listOf(MmsAddress("+15553334444")),
                    subject = MmsEncodedText("   \t\n"),
                    retrieveStatus = MmsRetrieveStatus.OK,
                    contentType = WspContentType(mimeType = WspContentTypeCodec.MIME_MULTIPART_MIXED),
                    parts = listOf(MmsPart(contentType = "text/plain", payload = "Hello".toByteArray())),
                )

            val accessGuard = TelephonyAccessGuard(CompletedOnboardingStore(), HeldSmsRoleController())
            val adapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
            adapter.persistRetrievedMms(
                pdu = retrieveConf,
                subscriptionId = 1,
                receivedAt = EpochMillis(1_750_000_100_000L),
                supersededNotificationMmsId = 20L,
            )
            val adapterValues = provider.insertedMmsValues.last()
            assertFalse("Adapter must omit blank subject", adapterValues.containsKey(Telephony.Mms.SUBJECT))
            assertFalse("Adapter must omit blank subject charset", adapterValues.containsKey(Telephony.Mms.SUBJECT_CHARSET))

            val stagedFile = File(context.cacheDir, "blank-subject.pdu").apply { writeBytes(MmsPduCodec.encode(retrieveConf)) }
            val handler =
                InboundMmsPersistenceHandler(
                    context = context,
                    smsTransportGateway = NoOpTransportGateway(),
                    mobileDataChecker =
                        object : MobileDataAvailabilityChecker {
                            override fun isMobileDataAvailable(): Boolean = false
                        },
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = context,
                            notificationDispatcher = NoOpNotificationDispatcher(),
                            backgroundInboxSorter = NoOpBackgroundInboxSorter(),
                        ),
                )
            handler.markMmsDownloadCompletedSuspend(
                mmsId = 21L,
                stagingUri = Uri.fromFile(stagedFile),
                subId = 1,
                receivedAtEpochMs = 1_750_000_100_000L,
            )
            val handlerValues = provider.updatedMmsValues.last()
            assertFalse("Fallback handler must omit blank subject", handlerValues.containsKey(Telephony.Mms.SUBJECT))
            assertFalse("Fallback handler must omit blank subject charset", handlerValues.containsKey(Telephony.Mms.SUBJECT_CHARSET))
            assertEquals(1, provider.insertedMmsValues.size)
            assertEquals(1, provider.updatedMmsValues.size)
        }

    @Test
    fun `persistOutboundSendReq converts relative expiry to epoch seconds and preserves absolute expiry`() {
        val accessGuard = TelephonyAccessGuard(CompletedOnboardingStore(), HeldSmsRoleController())
        val adapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
        val now = EpochMillis(1_750_000_123_456L)
        val nowSeconds = now.toMmsProviderSeconds()

        adapter.persistOutboundSendReq(
            pdu =
                SendReqPdu(
                    transactionId = "tx-send-rel",
                    to = listOf(MmsAddress("+15553334444")),
                    expirySeconds = SendReqPdu.DEFAULT_EXPIRY_RELATIVE_SECONDS,
                    expiryIsRelative = true,
                    parts = listOf(MmsPart(contentType = "text/plain", payload = "Hi".toByteArray())),
                ),
            encodedSizeBytes = 128,
            subscriptionId = 1,
            now = now,
        )
        assertEquals(
            nowSeconds + SendReqPdu.DEFAULT_EXPIRY_RELATIVE_SECONDS,
            provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY),
        )

        val absoluteExpiry = 1_800_000_000L
        adapter.persistOutboundSendReq(
            pdu =
                SendReqPdu(
                    transactionId = "tx-send-abs",
                    to = listOf(MmsAddress("+15553334444")),
                    expirySeconds = absoluteExpiry,
                    expiryIsRelative = false,
                    parts = listOf(MmsPart(contentType = "text/plain", payload = "Hi".toByteArray())),
                ),
            encodedSizeBytes = 128,
            subscriptionId = 1,
            now = now,
        )
        assertEquals(
            absoluteExpiry,
            provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY),
        )
    }

    @Test
    fun `persistNotificationInd converts relative expiry to epoch seconds and preserves absolute expiry`() {
        val accessGuard = TelephonyAccessGuard(CompletedOnboardingStore(), HeldSmsRoleController())
        val adapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
        val receivedAt = EpochMillis(1_750_000_500_999L)
        val receivedAtSeconds = receivedAt.toMmsProviderSeconds()

        adapter.persistNotificationInd(
            pdu =
                NotificationIndPdu(
                    transactionId = "tx-notif-rel",
                    from = MmsAddress("+15551112222"),
                    messageSizeBytes = 4096L,
                    expirySeconds = 604_800L,
                    expiryIsRelative = true,
                    contentLocation = "https://mmsc.example.test/mms/1",
                ),
            subscriptionId = 1,
            receivedAt = receivedAt,
        )
        assertEquals(
            receivedAtSeconds + 604_800L,
            provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY),
        )

        val absoluteExpiry = 1_790_000_000L
        adapter.persistNotificationInd(
            pdu =
                NotificationIndPdu(
                    transactionId = "tx-notif-abs",
                    from = MmsAddress("+15551112222"),
                    messageSizeBytes = 4096L,
                    expirySeconds = absoluteExpiry,
                    expiryIsRelative = false,
                    contentLocation = "https://mmsc.example.test/mms/2",
                ),
            subscriptionId = 1,
            receivedAt = receivedAt,
        )
        assertEquals(
            absoluteExpiry,
            provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY),
        )
    }

    @Test
    fun `relative expiry handles zero and negative boundary offsets safely`() {
        val accessGuard = TelephonyAccessGuard(CompletedOnboardingStore(), HeldSmsRoleController())
        val adapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
        val baseTimestamp = EpochMillis(1_750_000_100_500L)
        val baseSeconds = baseTimestamp.toMmsProviderSeconds()

        adapter.persistOutboundSendReq(
            pdu =
                SendReqPdu(
                    transactionId = "tx-send-zero",
                    to = listOf(MmsAddress("+15553334444")),
                    expirySeconds = 0L,
                    expiryIsRelative = true,
                    parts = listOf(MmsPart(contentType = "text/plain", payload = "Hi".toByteArray())),
                ),
            encodedSizeBytes = 64,
            subscriptionId = 1,
            now = baseTimestamp,
        )
        assertEquals(baseSeconds, provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY))

        adapter.persistNotificationInd(
            pdu =
                NotificationIndPdu(
                    transactionId = "tx-notif-negative",
                    from = MmsAddress("+15551112222"),
                    messageSizeBytes = 1024L,
                    expirySeconds = -3_600L,
                    expiryIsRelative = true,
                    contentLocation = "https://mmsc.example.test/mms/neg",
                ),
            subscriptionId = 1,
            receivedAt = baseTimestamp,
        )
        assertEquals(baseSeconds, provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY))

        adapter.persistOutboundSendReq(
            pdu =
                SendReqPdu(
                    transactionId = "tx-send-min-long",
                    to = listOf(MmsAddress("+15553334444")),
                    expirySeconds = Long.MIN_VALUE,
                    expiryIsRelative = true,
                    parts = listOf(MmsPart(contentType = "text/plain", payload = "Hi".toByteArray())),
                ),
            encodedSizeBytes = 64,
            subscriptionId = 1,
            now = baseTimestamp,
        )
        assertEquals(baseSeconds, provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY))
    }

    @Test
    fun `relative expiry saturates overflow boundary offsets at Long MAX_VALUE`() {
        val accessGuard = TelephonyAccessGuard(CompletedOnboardingStore(), HeldSmsRoleController())
        val adapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
        val baseTimestamp = EpochMillis(1_750_000_100_500L)
        val baseSeconds = baseTimestamp.toMmsProviderSeconds()

        adapter.persistNotificationInd(
            pdu =
                NotificationIndPdu(
                    transactionId = "tx-notif-overflow",
                    from = MmsAddress("+15551112222"),
                    messageSizeBytes = 1024L,
                    expirySeconds = Long.MAX_VALUE,
                    expiryIsRelative = true,
                    contentLocation = "https://mmsc.example.test/mms/max",
                ),
            subscriptionId = 1,
            receivedAt = baseTimestamp,
        )
        assertEquals(Long.MAX_VALUE, provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY))

        adapter.persistOutboundSendReq(
            pdu =
                SendReqPdu(
                    transactionId = "tx-send-overflow-boundary",
                    to = listOf(MmsAddress("+15553334444")),
                    expirySeconds = Long.MAX_VALUE - baseSeconds + 1L,
                    expiryIsRelative = true,
                    parts = listOf(MmsPart(contentType = "text/plain", payload = "Hi".toByteArray())),
                ),
            encodedSizeBytes = 64,
            subscriptionId = 1,
            now = baseTimestamp,
        )
        assertEquals(Long.MAX_VALUE, provider.insertedMmsValues.last().getAsLong(Telephony.Mms.EXPIRY))
    }

    private class CompletedOnboardingStore : OnboardingStateStore {
        override val completionState: StateFlow<OnboardingCompletionState> =
            MutableStateFlow(OnboardingCompletionState.Completed)

        override suspend fun markOnboardingCompleted() {
            // no-op
        }

        override suspend fun resetOnboarding() {
            // no-op
        }
    }

    private class HeldSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() {
            // no-op
        }

        override fun startInitialSortIfAuthorized() {
            // no-op
        }
    }

    private class NoOpNotificationDispatcher : SmsNotificationDispatcher {
        override fun ensureChannelsRegistered() {
            // no-op
        }

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) {
            // no-op
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            // no-op
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) {
            // no-op
        }
    }

    private class NoOpTransportGateway : SmsTransportGateway {
        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            // no-op
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) {
            // no-op
        }
    }

    class ConfigurableMmsProvider : ContentProvider() {
        var failAddrInsert: Boolean = false
        var failPartOpenFile: Boolean = false
        val insertedMmsValues: MutableList<ContentValues> = mutableListOf()
        val updatedMmsValues: MutableList<ContentValues> = mutableListOf()
        private var nextId: Long = 100L

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: arrayOf("_id")
            val cursor = MatrixCursor(cols)
            val path = uri.path.orEmpty()
            val singleRowId =
                if (!path.endsWith("/addr") && !path.endsWith("/part")) {
                    runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
                } else {
                    null
                }
            if (singleRowId != null) {
                cursor.addRow(Array<Any?>(cols.size) { index -> if (cols[index] == "_id") singleRowId else null })
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? {
            val path = uri.path.orEmpty()
            if (path.endsWith("/addr") && failAddrInsert) {
                return null
            }
            if (!path.endsWith("/addr") && !path.endsWith("/part") && values != null) {
                insertedMmsValues.add(ContentValues(values))
            }
            return ContentUris.withAppendedId(uri, nextId++)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            if (values != null) {
                updatedMmsValues.add(ContentValues(values))
            }
            return 1
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            if (failPartOpenFile) {
                return null
            }
            val file = File.createTempFile("mms-part-", ".bin")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
        }
    }
}
