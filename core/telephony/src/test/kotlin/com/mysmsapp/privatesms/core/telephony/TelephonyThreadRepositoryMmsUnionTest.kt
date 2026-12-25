package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TelephonyThreadRepositoryMmsUnionTest {
    private lateinit var context: Context
    private lateinit var smsProvider: UnionFakeSmsProvider
    private lateinit var mmsProvider: UnionFakeMmsProvider
    private lateinit var repository: AndroidTelephonyThreadRepository

    private var refreshCalledCount = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(UnionFakeSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(UnionFakeMmsProvider::class.java, "mms")
        smsProvider.reset()
        mmsProvider.reset()
        refreshCalledCount = 0

        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() {
                    // No-op in test
                }

                override suspend fun resetOnboarding() {
                    // No-op in test
                }
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()

                override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
            }
        val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() {
                    // No-op in test
                }

                override fun startInitialSortIfAuthorized() {
                    // No-op in test
                }

                override fun refreshInboxIfAuthorized() {
                    refreshCalledCount += 1
                }
            }
        repository =
            AndroidTelephonyThreadRepository(
                context = context,
                accessGuard = accessGuard,
                backgroundInboxSorter = sorter,
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @Test
    fun `loadMessagesForThread merges SMS and MMS rows chronologically with parts and captions`() =
        runBlocking {
            // SMS at t = 1_730_000_100_000 ms
            smsProvider.addSms(
                id = 1L,
                threadId = 42L,
                address = "+919876543210",
                body = "Sending you the receipt now",
                dateMs = 1_730_000_100_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = 0,
            )

            // Inbound MMS at t = 1_730_000_200 seconds (normalized to 1_730_000_200_000 ms)
            mmsProvider.addMms(
                id = 10L,
                threadId = 42L,
                dateSeconds = 1_730_000_200L,
                msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                msgType = 132, // RETRIEVE_CONF
                read = 0,
                status = 0,
                subId = 1,
                fromAddress = "+919876543210",
                parts =
                    listOf(
                        FakeMmsPart(partId = 100L, seq = 0, contentType = "application/smil", text = "<smil/>"),
                        FakeMmsPart(partId = 101L, seq = 1, contentType = "text/plain", text = "Here is the receipt from lunch today"),
                        FakeMmsPart(partId = 102L, seq = 2, contentType = "image/jpeg", filename = "receipt.jpg"),
                        FakeMmsPart(partId = 103L, seq = 3, contentType = "audio/mpeg", filename = "note.mp3"),
                        FakeMmsPart(partId = 104L, seq = 4, contentType = "video/mp4", filename = "clip.mp4"),
                        FakeMmsPart(partId = 105L, seq = 5, contentType = "text/x-vcard", filename = "priya.vcf"),
                    ),
            )

            // Outbound SMS at t = 1_730_000_300_000 ms
            smsProvider.addSms(
                id = 2L,
                threadId = 42L,
                address = "+919876543210",
                body = "Got it, thanks!",
                dateMs = 1_730_000_300_000L,
                type = Telephony.Sms.MESSAGE_TYPE_SENT,
                read = 1,
            )

            val records = repository.loadMessagesForThread(threadId = 42L, fallbackAddress = "+919876543210")

            assertEquals(3, records.size)
            assertEquals("sms:1", records[0].stableMessageId)
            assertEquals("mms:10", records[1].stableMessageId)
            assertEquals("sms:2", records[2].stableMessageId)

            val mms = records[1]
            assertTrue(mms.isMms)
            assertEquals(1_730_000_200_000L, mms.timestampEpochMs)
            assertEquals("Here is the receipt from lunch today", mms.body)
            assertEquals(MmsDownloadState.DOWNLOADED, mms.mmsDownloadState)
            assertEquals(4, mms.mmsParts.size) // smil + text/plain excluded from attachment parts
            assertTrue(mms.mmsParts[0].isImage)
            assertTrue(mms.mmsParts[1].isAudio)
            assertTrue(mms.mmsParts[2].isVideo)
            assertTrue(mms.mmsParts[3].isVCard)
        }

    @Test
    fun `markThreadAsRead marks both unread SMS and unread MMS rows as READ=1`() =
        runBlocking {
            smsProvider.addSms(
                id = 1L,
                threadId = 42L,
                address = "+919876543210",
                body = "Unread SMS",
                dateMs = 1_730_000_100_000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = 0,
            )
            mmsProvider.addMms(
                id = 10L,
                threadId = 42L,
                dateSeconds = 1_730_000_200L,
                msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                msgType = 132,
                read = 0,
                status = 0,
                subId = 1,
                fromAddress = "+919876543210",
                parts = emptyList(),
            )

            val updated = repository.markThreadAsRead(threadId = 42L, fallbackAddress = "+919876543210")

            assertEquals(2, updated)
            assertEquals(1, smsProvider.readFlagFor(1L))
            assertEquals(1, mmsProvider.readFlagFor(10L))
            assertTrue(refreshCalledCount >= 1)
        }

    @Test
    fun `findPendingMmsNotificationForThread returns metadata for failed NOTIFICATION_IND`() =
        runBlocking {
            mmsProvider.addMms(
                id = 25L,
                threadId = 42L,
                dateSeconds = 1_730_000_250L,
                msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                msgType = 130, // NOTIFICATION_IND
                read = 0,
                status = 130, // TRANSIENT_FAILURE
                subId = 2,
                fromAddress = "+919876543210",
                contentLocation = "http://mms.carrier.local/dl/25",
                transactionId = "TXN-25",
                messageSize = 319_488L,
                parts = emptyList(),
            )

            val pending =
                repository.findPendingMmsNotificationForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                )

            assertNotNull(pending)
            assertEquals(25L, pending!!.mmsId)
            assertEquals("http://mms.carrier.local/dl/25", pending.contentLocation)
            assertEquals("TXN-25", pending.transactionId)
            assertEquals(2, pending.subscriptionId)
            assertEquals(319_488L, pending.messageSizeBytes)
        }

    @Test
    fun `observeSmsChanges emits when Telephony Mms CONTENT_URI notifies`() =
        runBlocking {
            val emission =
                async(Dispatchers.Unconfined) {
                    withTimeout(3_000L) {
                        repository.observeSmsChanges().first()
                    }
                }
            context.contentResolver.notifyChange(Telephony.Mms.CONTENT_URI, null)
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idle()
            emission.await()
        }

    @Test
    fun `loadMessagesForThread falls back to per-message addr and part URIs when collection URIs throw`() =
        runBlocking {
            mmsProvider.throwOnCollectionAddr = true
            mmsProvider.throwOnCollectionPart = true
            mmsProvider.addMms(
                id = 31L,
                threadId = 42L,
                dateSeconds = 1_730_000_500L,
                msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                msgType = 132,
                read = 1,
                status = 0,
                subId = 1,
                fromAddress = "+919876543210",
                parts =
                    listOf(
                        FakeMmsPart(partId = 301L, seq = 0, contentType = "text/plain", text = "Fallback caption"),
                        FakeMmsPart(partId = 302L, seq = 1, contentType = "image/jpeg", filename = "fallback.jpg"),
                    ),
            )

            val records = repository.loadMessagesForThread(threadId = 42L, fallbackAddress = "+919876543210")

            assertEquals(1, records.size)
            assertEquals("mms:31", records[0].stableMessageId)
            assertEquals("+919876543210", records[0].address)
            assertEquals("Fallback caption", records[0].body)
            assertEquals(1, records[0].mmsParts.size)
            assertEquals("fallback.jpg", records[0].mmsParts[0].filename)
        }

    @Test
    fun `findPendingMmsNotificationForThread skips part queries completely`() =
        runBlocking {
            mmsProvider.addMms(
                id = 40L,
                threadId = 42L,
                dateSeconds = 1_730_000_600L,
                msgBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                msgType = 130,
                read = 0,
                status = 130,
                subId = 1,
                fromAddress = "+919876543210",
                contentLocation = "http://mms.carrier.local/dl/40",
                transactionId = "TXN-40",
                messageSize = 120_000L,
                parts = emptyList(),
            )
            mmsProvider.partQueryCount = 0

            val pending =
                repository.findPendingMmsNotificationForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                )

            assertNotNull(pending)
            assertEquals(40L, pending!!.mmsId)
            assertEquals(0, mmsProvider.partQueryCount)
        }

    data class FakeMmsPart(
        val partId: Long,
        val seq: Int,
        val contentType: String,
        val text: String? = null,
        val filename: String? = null,
    )

    class UnionFakeSmsProvider : ContentProvider() {
        private data class Row(
            val id: Long,
            val threadId: Long,
            val address: String,
            val body: String,
            val dateMs: Long,
            val type: Int,
            var read: Int,
        )

        private val rows = ArrayList<Row>()

        fun reset() {
            rows.clear()
        }

        fun addSms(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            dateMs: Long,
            type: Int,
            read: Int,
        ) {
            rows += Row(id, threadId, address, body, dateMs, type, read)
        }

        fun readFlagFor(id: Long): Int = rows.first { it.id == id }.read

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                    Telephony.Sms.READ,
                )
            val cursor = MatrixCursor(cols)
            for (r in rows) {
                cursor.addRow(arrayOf<Any?>(r.id, r.threadId, r.address, r.body, r.dateMs, r.dateMs, r.type, 1, r.read))
            }
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val newRead = values?.getAsInteger(Telephony.Sms.READ) ?: return 0
            val tid = selectionArgs?.firstOrNull()?.toLongOrNull()
            var count = 0
            for (r in rows) {
                if ((tid == null || r.threadId == tid) && r.read == 0) {
                    r.read = newRead
                    count += 1
                }
            }
            return count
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
    }

    class UnionFakeMmsProvider : ContentProvider() {
        private data class MmsRow(
            val id: Long,
            val threadId: Long,
            val dateSeconds: Long,
            val msgBox: Int,
            val msgType: Int,
            var read: Int,
            val status: Int,
            val subId: Int,
            val fromAddress: String,
            val contentLocation: String?,
            val transactionId: String?,
            val messageSize: Long,
            val parts: List<FakeMmsPart>,
        )

        private val rows = ArrayList<MmsRow>()
        var throwOnCollectionAddr: Boolean = false
        var throwOnCollectionPart: Boolean = false
        var partQueryCount: Int = 0

        fun reset() {
            rows.clear()
            throwOnCollectionAddr = false
            throwOnCollectionPart = false
            partQueryCount = 0
        }

        fun addMms(
            id: Long,
            threadId: Long,
            dateSeconds: Long,
            msgBox: Int,
            msgType: Int,
            read: Int,
            status: Int,
            subId: Int,
            fromAddress: String,
            contentLocation: String? = null,
            transactionId: String? = null,
            messageSize: Long = 0L,
            parts: List<FakeMmsPart>,
        ) {
            rows +=
                MmsRow(
                    id = id,
                    threadId = threadId,
                    dateSeconds = dateSeconds,
                    msgBox = msgBox,
                    msgType = msgType,
                    read = read,
                    status = status,
                    subId = subId,
                    fromAddress = fromAddress,
                    contentLocation = contentLocation,
                    transactionId = transactionId,
                    messageSize = messageSize,
                    parts = parts,
                )
        }

        fun readFlagFor(id: Long): Int = rows.first { it.id == id }.read

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments
            if (segments.size == 1 && segments[0] == "addr" && throwOnCollectionAddr) {
                throw UnsupportedOperationException("Collection addr URI not supported")
            }
            if (segments.size == 1 && segments[0] == "part") {
                partQueryCount += 1
                if (throwOnCollectionPart) {
                    throw UnsupportedOperationException("Collection part URI not supported")
                }
            }
            if (segments.size == 2 && segments[1] == "addr") {
                val mmsId = segments[0].toLongOrNull()
                val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS))
                rows.firstOrNull { it.id == mmsId }?.let { row ->
                    cursor.addRow(arrayOf<Any?>(137, row.fromAddress))
                }
                return cursor
            }
            if (segments.size == 2 && segments[1] == "part") {
                partQueryCount += 1
                val mmsId = segments[0].toLongOrNull()
                val cursor =
                    MatrixCursor(
                        arrayOf(
                            BaseColumns._ID,
                            Telephony.Mms.Part.SEQ,
                            Telephony.Mms.Part.CONTENT_TYPE,
                            Telephony.Mms.Part.TEXT,
                            Telephony.Mms.Part.NAME,
                            Telephony.Mms.Part.FILENAME,
                            Telephony.Mms.Part.CONTENT_LOCATION,
                        ),
                    )
                rows.firstOrNull { it.id == mmsId }?.parts?.forEach { p ->
                    cursor.addRow(arrayOf<Any?>(p.partId, p.seq, p.contentType, p.text, p.filename, p.filename, p.filename))
                }
                return cursor
            }

            val cursor =
                MatrixCursor(
                    arrayOf(
                        BaseColumns._ID,
                        Telephony.Mms.THREAD_ID,
                        Telephony.Mms.DATE,
                        Telephony.Mms.DATE_SENT,
                        Telephony.Mms.READ,
                        Telephony.Mms.MESSAGE_BOX,
                        Telephony.Mms.MESSAGE_TYPE,
                        Telephony.Mms.SUBJECT,
                        Telephony.Mms.MESSAGE_SIZE,
                        Telephony.Mms.STATUS,
                        Telephony.Mms.SUBSCRIPTION_ID,
                        Telephony.Mms.CONTENT_LOCATION,
                        Telephony.Mms.TRANSACTION_ID,
                    ),
                )
            for (r in rows) {
                cursor.addRow(
                    arrayOf<Any?>(
                        r.id,
                        r.threadId,
                        r.dateSeconds,
                        r.dateSeconds,
                        r.read,
                        r.msgBox,
                        r.msgType,
                        null,
                        r.messageSize,
                        r.status,
                        r.subId,
                        r.contentLocation,
                        r.transactionId,
                    ),
                )
            }
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val newRead = values?.getAsInteger(Telephony.Mms.READ) ?: return 0
            val idFromUri = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
            val tid = selectionArgs?.firstOrNull()?.toLongOrNull()
            var count = 0
            for (r in rows) {
                val matches =
                    if (idFromUri != null) {
                        r.id == idFromUri
                    } else {
                        (tid == null || r.threadId == tid) && r.read == 0
                    }
                if (matches) {
                    r.read = newRead
                    count += 1
                }
            }
            return count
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
    }
}
