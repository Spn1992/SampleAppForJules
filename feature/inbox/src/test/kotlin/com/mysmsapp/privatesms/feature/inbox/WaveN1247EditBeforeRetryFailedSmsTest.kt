package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Settings
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1247EditBeforeRetryFailedSmsTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var smsProvider: InMemoryFailedSmsProvider
    private lateinit var transportGateway: RecordingSmsTransportGateway
    private lateinit var inboxSorter: NoOpBackgroundInboxSorter
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        smsProvider = Robolectric.setupContentProvider(InMemoryFailedSmsProvider::class.java, "sms")
        transportGateway = RecordingSmsTransportGateway()
        inboxSorter = NoOpBackgroundInboxSorter()
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = transportGateway,
                notificationDispatcher = NoOpNotificationDispatcher,
                backgroundInboxSorter = inboxSorter,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `start edit saves unsent draft, loads failed body, and cancel restores prior draft`() =
        runBlocking {
            val threadId = 501L
            val failedUri = smsProvider.seedFailedSms(id = 42L, address = "+15551112222", body = "Typo text")
            val repo = FakeThreadRepo(mutableListOf(failedSmsRecord(42L, threadId, "Typo text")))
            val vm = createViewModel(repo)
            vm.bindConversation(senderAddress = "+15551112222", threadId = threadId)

            vm.onReplyDraftChanged("Unsent composer draft")
            assertEquals("Unsent composer draft", vm.replyDraftState.value.draft)

            val target =
                EditingFailedMessageTarget(
                    messageId = "sms:42",
                    providerUri = failedUri.toString(),
                    originalBody = "Typo text",
                )
            vm.onStartEditFailedMessage(target)

            assertEquals(target, vm.uiState.value.editingFailedMessage)
            assertEquals("Typo text", vm.replyDraftState.value.draft)

            vm.onReplyDraftChanged("Halfway edited text")
            assertEquals("Halfway edited text", vm.replyDraftState.value.draft)

            vm.onCancelEditFailedMessage()

            assertNull(vm.uiState.value.editingFailedMessage)
            assertEquals("Unsent composer draft", vm.replyDraftState.value.draft)
            assertTrue(transportGateway.sentMessages.isEmpty())
        }

    @Test
    fun `onSendReply in edit mode retries failed SMS in place with edited body without duplicates or deleted rows`() =
        runBlocking {
            val threadId = 502L
            val failedUri = smsProvider.seedFailedSms(id = 77L, address = "+15551112222", body = "Broken text")
            val repo = FakeThreadRepo(mutableListOf(failedSmsRecord(77L, threadId, "Broken text")))
            val vm = createViewModel(repo)
            vm.bindConversation(senderAddress = "+15551112222", threadId = threadId)

            vm.onReplyDraftChanged("Prior unsent draft")
            vm.onStartEditFailedMessage(
                EditingFailedMessageTarget(
                    messageId = "sms:77",
                    providerUri = failedUri.toString(),
                    originalBody = "Broken text",
                ),
            )
            vm.onReplyDraftChanged("Fixed message text")
            vm.onSendReply()

            assertNull("Edit mode should clear after send", vm.uiState.value.editingFailedMessage)
            assertEquals("Prior unsent draft should be restored after send", "Prior unsent draft", vm.replyDraftState.value.draft)
            assertEquals("Provider must retain exactly 1 row (no duplicates or deletes)", 1, smsProvider.rowCount())
            assertEquals("Fixed message text", smsProvider.rowBody(77L))
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, smsProvider.rowType(77L))
            assertEquals(listOf("+15551112222" to "Fixed message text"), transportGateway.sentMessages)
        }

    @Test
    fun `onSendReply in edit mode rejects blank edited text without calling custody handler`() =
        runBlocking {
            val threadId = 503L
            val failedUri = smsProvider.seedFailedSms(id = 88L, address = "+15551112222", body = "Original failed body")
            val repo = FakeThreadRepo(mutableListOf(failedSmsRecord(88L, threadId, "Original failed body")))
            val vm = createViewModel(repo)
            vm.bindConversation(senderAddress = "+15551112222", threadId = threadId)

            val target =
                EditingFailedMessageTarget(
                    messageId = "sms:88",
                    providerUri = failedUri.toString(),
                    originalBody = "Original failed body",
                )
            vm.onStartEditFailedMessage(target)
            vm.onReplyDraftChanged("   ")
            vm.onSendReply()

            assertEquals("Edit mode remains active when blank text is rejected", target, vm.uiState.value.editingFailedMessage)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, smsProvider.rowType(88L))
            assertEquals("Original failed body", smsProvider.rowBody(88L))
            assertTrue(transportGateway.sentMessages.isEmpty())
        }

    @Test
    fun `edit mode clears safely and restores draft when failed row is retried concurrently or deleted`() =
        runBlocking {
            val threadId = 504L
            val failedUri = smsProvider.seedFailedSms(id = 99L, address = "+15551112222", body = "Will retry")
            val repo = FakeThreadRepo(mutableListOf(failedSmsRecord(99L, threadId, "Will retry")))
            val vm = createViewModel(repo)
            vm.bindConversation(senderAddress = "+15551112222", threadId = threadId)

            vm.onReplyDraftChanged("My saved draft")
            vm.onStartEditFailedMessage(
                EditingFailedMessageTarget(
                    messageId = "sms:99",
                    providerUri = failedUri.toString(),
                    originalBody = "Will retry",
                ),
            )
            assertNotNull(vm.uiState.value.editingFailedMessage)

            // Concurrent one-tap retry on the same URI must clear edit mode and restore draft
            vm.onRetryFailedMessage(failedUri.toString())

            assertNull(vm.uiState.value.editingFailedMessage)
            assertEquals("My saved draft", vm.replyDraftState.value.draft)
            assertEquals(listOf("+15551112222" to "Will retry"), transportGateway.sentMessages)
        }

    @Test
    fun `onStartEditFailedMessage ignores failed MMS rows`() =
        runBlocking {
            val threadId = 505L
            val repo = FakeThreadRepo(mutableListOf(failedSmsRecord(10L, threadId, "SMS")))
            val vm = createViewModel(repo)
            vm.bindConversation(senderAddress = "+15551112222", threadId = threadId)

            vm.onStartEditFailedMessage(
                EditingFailedMessageTarget(
                    messageId = "mms:55",
                    providerUri = "content://mms/55",
                    originalBody = "MMS caption",
                ),
            )

            assertNull(vm.uiState.value.editingFailedMessage)
            assertEquals("", vm.replyDraftState.value.draft)
        }

    private fun createViewModel(repo: TelephonyThreadRepository): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundHandler,
            backgroundInboxSorter = inboxSorter,
            smsRoleController = HeldRoleController,
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined,
        )

    private fun failedSmsRecord(
        id: Long,
        threadId: Long,
        body: String,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = id,
            threadId = threadId,
            address = "+15551112222",
            body = body,
            timestampEpochMs = 1_766_000_000_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
            subId = 1,
            isRead = true,
            isMms = false,
        )

    private object HeldRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class RecordingSmsTransportGateway : SmsTransportGateway {
        val sentMessages = mutableListOf<Pair<String, String>>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            sentMessages += destinationAddress to body
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit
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

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    private class FakeThreadRepo(
        private val records: MutableList<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        override suspend fun resolveThreadId(address: String): Long = records.firstOrNull()?.threadId ?: 1L

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = records.toList()

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage = ThreadMessagePage(records = records.toList(), hasMoreOlder = false)

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0
    }

    class InMemoryFailedSmsProvider : ContentProvider() {
        private val rows = mutableMapOf<Long, ContentValues>()

        fun seedFailedSms(
            id: Long,
            address: String,
            body: String,
        ): Uri {
            rows[id] =
                ContentValues().apply {
                    put(Telephony.Sms._ID, id)
                    put(Telephony.Sms.ADDRESS, address)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED)
                    put(Telephony.Sms.SUBSCRIPTION_ID, 1)
                    put(Telephony.Sms.ERROR_CODE, 1)
                }
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        fun rowCount(): Int = rows.size

        fun rowBody(id: Long): String? = rows[id]?.getAsString(Telephony.Sms.BODY)

        fun rowType(id: Long): Int? = rows[id]?.getAsInteger(Telephony.Sms.TYPE)

        override fun onCreate(): Boolean = true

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
                        Telephony.Sms._ID,
                        Telephony.Sms.ADDRESS,
                        Telephony.Sms.BODY,
                        Telephony.Sms.SUBSCRIPTION_ID,
                        Telephony.Sms.TYPE,
                    )
            val cursor = MatrixCursor(cols)
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()
            val row = if (id != null && id > 0L) rows[id] else null
            if (row != null) {
                cursor.addRow(Array<Any?>(cols.size) { index -> row.get(cols[index]) })
            }
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            val existing = rows[id] ?: return 0
            if (selection != null && selection.contains(Telephony.Sms.TYPE)) {
                val expectedType = selectionArgs?.firstOrNull()?.toIntOrNull()
                if (existing.getAsInteger(Telephony.Sms.TYPE) != expectedType) return 0
            }
            if (values != null) {
                existing.putAll(values)
            }
            return 1
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String? = null
    }
}
