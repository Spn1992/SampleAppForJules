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
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditRetryPersistenceGateAndGuardsTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var smsProvider: GuardTestSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        smsProvider = Robolectric.setupContentProvider(GuardTestSmsProvider::class.java, "sms")
        smsProvider.clear()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `inactive SIM failure preserves edit mode and edited draft and cancel restores original draft`() =
        runBlocking {
            val threadId = 601L
            val failedUri = smsProvider.seedFailedSms(id = 42L, address = "+15551112222", body = "Typo text")
            val transport = RecordingTransport()
            val handler = createHandler(transport = transport, activeSimProvider = NoActiveSimsProvider)
            val vm = createViewModel(handler = handler, records = listOf(failedSmsRecord(42L, threadId, "Typo text")))
            vm.bindConversation(senderAddress = "+15551112222", threadId = threadId)

            vm.onReplyDraftChanged("Prior unsent draft")
            val target = EditingFailedMessageTarget("sms:42", failedUri.toString(), "Typo text")
            vm.onStartEditFailedMessage(target)
            vm.onReplyDraftChanged("Corrected text waiting for SIM")

            vm.onSendReply()

            assertEquals("Edit mode must remain open on inactive SIM", target, vm.uiState.value.editingFailedMessage)
            assertEquals("Edited draft must remain intact", "Corrected text waiting for SIM", vm.replyDraftState.value.draft)
            assertNotNull("Failure banner must be displayed", vm.uiState.value.mmsStatusMessage)
            assertEquals("Typo text", smsProvider.rowBody(42L))
            assertTrue(transport.sentMessages.isEmpty())

            vm.onCancelEditFailedMessage()

            assertNull(vm.uiState.value.editingFailedMessage)
            assertEquals("Prior unsent draft", vm.replyDraftState.value.draft)
        }

    @Test
    fun `missing role, missing row, and claimedRows zero keep edit mode open with edited text intact`() =
        runBlocking {
            val threadId = 602L
            val failedUri = smsProvider.seedFailedSms(id = 55L, address = "+15551112222", body = "Original")
            val target = EditingFailedMessageTarget("sms:55", failedUri.toString(), "Original")

            val missingRoleVm =
                createViewModel(
                    handler = createHandler(transport = RecordingTransport(), roleHeld = false),
                    records = listOf(failedSmsRecord(55L, threadId, "Original")),
                    roleHeld = true,
                )
            missingRoleVm.bindConversation(senderAddress = "+15551112222", threadId = threadId)
            missingRoleVm.onStartEditFailedMessage(target)
            missingRoleVm.onReplyDraftChanged("Edited while role revoked")
            missingRoleVm.onSendReply()
            assertEquals(target, missingRoleVm.uiState.value.editingFailedMessage)
            assertEquals("Edited while role revoked", missingRoleVm.replyDraftState.value.draft)
            assertNotNull(missingRoleVm.uiState.value.mmsStatusMessage)

            smsProvider.failUpdatesWithZero = true
            val zeroClaimVm =
                createViewModel(
                    handler = createHandler(transport = RecordingTransport(), roleHeld = true),
                    records = listOf(failedSmsRecord(55L, threadId, "Original")),
                    roleHeld = true,
                )
            zeroClaimVm.bindConversation(senderAddress = "+15551112222", threadId = threadId)
            zeroClaimVm.onStartEditFailedMessage(target)
            zeroClaimVm.onReplyDraftChanged("Edited when claim fails")
            zeroClaimVm.onSendReply()
            assertEquals(target, zeroClaimVm.uiState.value.editingFailedMessage)
            assertEquals("Edited when claim fails", zeroClaimVm.replyDraftState.value.draft)
            assertNotNull(zeroClaimVm.uiState.value.mmsStatusMessage)

            smsProvider.clear()
            val missingRowVm =
                createViewModel(
                    handler = createHandler(transport = RecordingTransport(), roleHeld = true),
                    records = listOf(failedSmsRecord(55L, threadId, "Original")),
                    roleHeld = true,
                )
            missingRowVm.bindConversation(senderAddress = "+15551112222", threadId = threadId)
            missingRowVm.onStartEditFailedMessage(target)
            missingRowVm.onReplyDraftChanged("Edited when row missing")
            missingRowVm.onSendReply()
            assertEquals(target, missingRowVm.uiState.value.editingFailedMessage)
            assertEquals("Edited when row missing", missingRowVm.replyDraftState.value.draft)
            assertNotNull(missingRowVm.uiState.value.mmsStatusMessage)
        }

    @Test
    fun `post-persistence dispatch failure exits edit mode and restores saved draft`() =
        runBlocking {
            val threadId = 603L
            val failedUri = smsProvider.seedFailedSms(id = 66L, address = "+15551112222", body = "Old body")
            val transport = RecordingTransport(throwOnSend = IllegalStateException("radio error"))
            val vm =
                createViewModel(
                    handler = createHandler(transport = transport),
                    records = listOf(failedSmsRecord(66L, threadId, "Old body")),
                )
            vm.bindConversation(senderAddress = "+15551112222", threadId = threadId)

            vm.onReplyDraftChanged("Saved prior draft")
            vm.onStartEditFailedMessage(EditingFailedMessageTarget("sms:66", failedUri.toString(), "Old body"))
            vm.onReplyDraftChanged("Persisted new body")
            vm.onSendReply()

            assertNull("Edit mode should exit once bodyOverride persisted", vm.uiState.value.editingFailedMessage)
            assertEquals("Saved prior draft", vm.replyDraftState.value.draft)
            assertEquals("Persisted new body", smsProvider.rowBody(66L))
            assertNotNull(vm.uiState.value.mmsStatusMessage)
        }

    @Test
    fun `onStartEditFailedMessage ignores URI with active in-flight retry and preserves draft`() =
        runTest {
            val threadId = 604L
            val failedUri = smsProvider.seedFailedSms(id = 77L, address = "+15551112222", body = "Retrying body")
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val transport = RecordingTransport()
            val vm =
                createViewModel(
                    handler = createHandler(transport = transport),
                    records = listOf(failedSmsRecord(77L, threadId, "Retrying body")),
                    ioDispatcher = ioDispatcher,
                )
            vm.bindConversation(senderAddress = "+15551112222", threadId = threadId)
            advanceUntilIdle()

            vm.onReplyDraftChanged("Active user draft")
            vm.onRetryFailedMessage(failedUri.toString())

            // While retry coroutine is queued/in-flight in inFlightRetryUris, tapping Edit must be ignored
            vm.onStartEditFailedMessage(EditingFailedMessageTarget("sms:77", failedUri.toString(), "Retrying body"))

            assertNull("Must not enter edit mode while retry is in flight", vm.uiState.value.editingFailedMessage)
            assertEquals("Active draft must not be clobbered", "Active user draft", vm.replyDraftState.value.draft)

            advanceUntilIdle()
            assertEquals(1, transport.sentMessages.size)
        }

    private fun createHandler(
        transport: RecordingTransport,
        activeSimProvider: ActiveSimProvider = SingleSimProvider(1),
        roleHeld: Boolean = true,
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = transport,
            notificationDispatcher = NoOpNotificationDispatcher,
            providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter()),
            smsRoleController = TestRoleController(roleHeld),
            preferenceReader = TelephonyMetadataPreferenceReader(context, null),
            activeSimProvider = activeSimProvider,
        )

    private fun createViewModel(
        handler: OutboundSmsCustodyHandler,
        records: List<ThreadSmsRecord>,
        roleHeld: Boolean = true,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = FakeThreadRepo(records),
            outboundSmsCustodyHandler = handler,
            backgroundInboxSorter = NoOpInboxSorter(),
            smsRoleController = TestRoleController(roleHeld),
            ioDispatcher = ioDispatcher,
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

    private class TestRoleController(
        private val held: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = held

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class SingleSimProvider(
        private val subId: Int,
    ) : ActiveSimProvider {
        override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(subId, 0, "SIM 1", "Test", isDefaultSms = true))

        override fun getDefaultSmsSubscriptionId(): Int = subId

        override fun hasReadPhoneStatePermission(): Boolean = true
    }

    private class RecordingTransport(
        private val throwOnSend: Throwable? = null,
    ) : SmsTransportGateway {
        val sentMessages = mutableListOf<Pair<String, String>>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            throwOnSend?.let { throw it }
            sentMessages += destinationAddress to body
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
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

    private object NoActiveSimsProvider : ActiveSimProvider {
        override fun getActiveSims(): List<ActiveSimSlot> = emptyList()

        override fun getDefaultSmsSubscriptionId(): Int = -1

        override fun hasReadPhoneStatePermission(): Boolean = true
    }

    private class FakeThreadRepo(
        private val records: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        override suspend fun resolveThreadId(address: String): Long = records.firstOrNull()?.threadId ?: 1L

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = records

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage = ThreadMessagePage(records = records, hasMoreOlder = false)

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0
    }

    class GuardTestSmsProvider : ContentProvider() {
        private val rows = mutableMapOf<Long, ContentValues>()
        var failUpdatesWithZero: Boolean = false

        fun clear() {
            rows.clear()
            failUpdatesWithZero = false
        }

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

        fun rowBody(id: Long): String? = rows[id]?.getAsString(Telephony.Sms.BODY)

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection ?: arrayOf(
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
                cursor.addRow(Array<Any?>(cols.size) { idx -> row.get(cols[idx]) })
            }
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            if (failUpdatesWithZero) return 0
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            val existing = rows[id] ?: return 0
            if (selection != null && selection.contains(Telephony.Sms.TYPE)) {
                val expected = selectionArgs?.firstOrNull()?.toIntOrNull()
                if (existing.getAsInteger(Telephony.Sms.TYPE) != expected) return 0
            }
            if (values != null) existing.putAll(values)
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
