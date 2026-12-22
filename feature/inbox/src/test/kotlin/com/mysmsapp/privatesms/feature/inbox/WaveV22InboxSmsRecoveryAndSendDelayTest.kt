package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureMapper
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveV22InboxSmsRecoveryAndSendDelayTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        InMemorySmsContentProvider.reset()
        Robolectric.buildContentProvider(InMemorySmsContentProvider::class.java).create("sms")
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    class InMemorySmsContentProvider : ContentProvider() {
        companion object {
            private var nextId = 100L
            val rows = linkedMapOf<String, ContentValues>()

            fun reset() {
                nextId = 100L
                rows.clear()
            }

            fun seedRow(
                uri: Uri,
                address: String,
                body: String,
                subId: Int,
                type: Int,
            ) {
                rows[uri.toString()] =
                    ContentValues().apply {
                        put(Telephony.Sms.ADDRESS, address)
                        put(Telephony.Sms.BODY, body)
                        put(Telephony.Sms.SUBSCRIPTION_ID, subId)
                        put(Telephony.Sms.TYPE, type)
                    }
            }
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.SUBSCRIPTION_ID)
            val cursor = MatrixCursor(cols)
            val row = rows[uri.toString()]
            if (row != null) {
                val values =
                    cols
                        .map { col ->
                            when (col) {
                                Telephony.Sms.ADDRESS -> row.getAsString(Telephony.Sms.ADDRESS)
                                Telephony.Sms.BODY -> row.getAsString(Telephony.Sms.BODY)
                                Telephony.Sms.SUBSCRIPTION_ID -> row.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: -1
                                else -> row.get(col)
                            }
                        }.toTypedArray()
                cursor.addRow(values)
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val rowUri = Uri.parse("content://sms/$id")
            rows[rowUri.toString()] = ContentValues(values ?: ContentValues())
            return rowUri
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = if (rows.remove(uri.toString()) != null) 1 else 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val existing = rows[uri.toString()] ?: return 0
            if (values != null) {
                existing.putAll(values)
            }
            return 1
        }
    }

    private class RecordingSmsTransportGateway : SmsTransportGateway {
        data class SentSms(
            val subId: Int,
            val destinationAddress: String,
            val body: String,
        )

        val sentMessages = mutableListOf<SentSms>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            sentMessages += SentSms(subId = subId, destinationAddress = destinationAddress, body = body)
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private fun createRoleController(isDefault: Boolean = true): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = 34

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = isDefault

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun createNoOpNotificationDispatcher(): SmsNotificationDispatcher =
        object : SmsNotificationDispatcher {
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

    private fun createNoOpSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }

    private fun createCustodyHandler(
        gateway: RecordingSmsTransportGateway,
        trackerStore: SharedPreferencesOutboundSmsTrackerStore = SharedPreferencesOutboundSmsTrackerStore(context),
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = createNoOpNotificationDispatcher(),
            providerStore = TelephonySmsProviderStore(context, createNoOpSorter()),
            smsRoleController = createRoleController(true),
            trackerStore = trackerStore,
        )

    @Test
    fun parseSmsSendDelaySeconds_parsesNumericAndEnumNames() {
        assertEquals(0, parseSmsSendDelaySeconds(null))
        assertEquals(0, parseSmsSendDelaySeconds(""))
        assertEquals(0, parseSmsSendDelaySeconds("0"))
        assertEquals(0, parseSmsSendDelaySeconds("OFF"))
        assertEquals(3, parseSmsSendDelaySeconds("3"))
        assertEquals(3, parseSmsSendDelaySeconds("THREE_SECONDS"))
        assertEquals(5, parseSmsSendDelaySeconds("5"))
        assertEquals(5, parseSmsSendDelaySeconds("FIVE_SECONDS"))
        assertEquals(0, parseSmsSendDelaySeconds("invalid"))
        assertEquals(5, parseSmsSendDelaySeconds("9"))
        assertEquals(30, parseSmsSendDelaySeconds("30"))
        assertEquals(30, parseSmsSendDelaySeconds("THIRTY_SECONDS"))
        assertEquals(30, parseSmsSendDelaySeconds("45"))
    }

    @Test
    fun liveConversationViewModel_loadsPersistedSmsFailureDetailsAndSupportsAlternateSimRetry() =
        runBlocking {
            val failedUri = Uri.parse("content://sms/42")
            InMemorySmsContentProvider.seedRow(
                uri = failedUri,
                address = "+15551234567",
                body = "Retry me",
                subId = 1,
                type = Telephony.Sms.MESSAGE_TYPE_FAILED,
            )
            val gateway = RecordingSmsTransportGateway()
            val trackerStore = SharedPreferencesOutboundSmsTrackerStore(context)
            trackerStore.clearAll()
            trackerStore.saveSendFailure(
                trackerKey = failedUri.toString(),
                details = SmsSendFailureMapper.fromSmsManagerResult(SmsManager.RESULT_ERROR_NO_SERVICE),
            )
            val handler = createCustodyHandler(gateway = gateway, trackerStore = trackerStore)
            val failedRecord =
                ThreadSmsRecord(
                    providerId = 42L,
                    threadId = 7L,
                    address = "+15551234567",
                    body = "Retry me",
                    timestampEpochMs = 1_764_920_040_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    subId = 1,
                    isRead = true,
                )
            val telephonyRepo = FakeInMemoryTelephonyThreadRepository(listOf(failedRecord), resolvedThreadId = 7L)
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = telephonyRepo,
                    outboundSmsCustodyHandler = handler,
                    appMetadataDao = db.appMetadataDao(),
                    appContext = context,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    sendDelayTickMs = 10L,
                )

            viewModel.bindConversation(senderAddress = "+15551234567", threadId = 7L)

            val meta = viewModel.uiState.value.outboundMetaByMessageId[failedRecord.stableMessageId]
            assertNotNull(meta)
            assertEquals(OutboundMessageStatus.FAILED, meta?.status)
            assertEquals(SmsSendFailureReason.NO_SERVICE, meta?.smsFailureDetails?.reason)

            viewModel.onRetryFailedMessageWithSim(failedUri.toString(), subscriptionId = 2)

            assertEquals(1, gateway.sentMessages.size)
            assertEquals(2, gateway.sentMessages.first().subId)
            assertEquals("+15551234567", gateway.sentMessages.first().destinationAddress)
            assertEquals("Retry me", gateway.sentMessages.first().body)
        }

    private suspend fun seedSendDelayAndAwait(
        viewModel: LiveConversationViewModel,
        seconds: Int,
    ) {
        db.appMetadataDao().upsert(
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = seconds.toString(),
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            ),
        )
        repeat(20) {
            if (viewModel.uiState.value.smsSendDelaySeconds == seconds) return
            delay(10L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(seconds, viewModel.uiState.value.smsSendDelaySeconds)
    }

    @Test
    fun liveConversationViewModel_sendDelayCountdownCanBeCancelledAndRestoresDraft() =
        runBlocking {
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                    metadataValue = "3",
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            val gateway = RecordingSmsTransportGateway()
            val handler = createCustodyHandler(gateway = gateway)
            val telephonyRepo = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 9L)
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = telephonyRepo,
                    outboundSmsCustodyHandler = handler,
                    appMetadataDao = db.appMetadataDao(),
                    appContext = context,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    sendDelayTickMs = 50L,
                )

            viewModel.bindConversation(senderAddress = "+15559876543", threadId = 9L)
            seedSendDelayAndAwait(viewModel, 3)
            viewModel.onReplyDraftChanged("Hold on")
            viewModel.onSendReply()

            val pending = viewModel.uiState.value.pendingDelayedSend
            assertNotNull(pending)
            assertEquals(3, pending?.remainingSeconds)
            assertTrue(gateway.sentMessages.isEmpty())

            viewModel.cancelPendingDelayedSend()
            assertNull(viewModel.uiState.value.pendingDelayedSend)
            assertEquals("Hold on", viewModel.uiState.value.replyDraft)
            assertTrue(gateway.sentMessages.isEmpty())
            assertEquals(
                context.getString(R.string.inbox_send_delay_cancelled_feedback),
                viewModel.uiState.value.actionFeedbackMessage,
            )
        }

    @Test
    fun liveConversationViewModel_sendDelayDispatchesAfterCountdownCompletes() =
        runBlocking {
            val gateway = RecordingSmsTransportGateway()
            val handler = createCustodyHandler(gateway = gateway)
            val telephonyRepo = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 11L)
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = telephonyRepo,
                    outboundSmsCustodyHandler = handler,
                    appMetadataDao = db.appMetadataDao(),
                    appContext = context,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    sendDelayTickMs = 15L,
                )

            viewModel.bindConversation(senderAddress = "+15550001111", threadId = 11L)
            seedSendDelayAndAwait(viewModel, 3)
            viewModel.onReplyDraftChanged("Send after delay")
            viewModel.onSendReply()

            assertNotNull(viewModel.uiState.value.pendingDelayedSend)
            assertTrue(gateway.sentMessages.isEmpty())

            // Advance Robolectric main looper past 3 ticks of 15ms so countdown completes and dispatches.
            repeat(5) {
                delay(20L)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25L))
            }

            assertNull(viewModel.uiState.value.pendingDelayedSend)
            assertEquals(1, gateway.sentMessages.size)
            assertEquals("Send after delay", gateway.sentMessages.first().body)
            assertEquals("+15550001111", gateway.sentMessages.first().destinationAddress)
        }

    @Test
    fun liveConversationViewModel_rebindFlushesPendingDelayedSendToOriginalRecipientOnce() =
        runBlocking {
            val gateway = RecordingSmsTransportGateway()
            val handler = createCustodyHandler(gateway = gateway)
            val telephonyRepo = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 12L)
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = telephonyRepo,
                    outboundSmsCustodyHandler = handler,
                    appMetadataDao = db.appMetadataDao(),
                    appContext = context,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    sendDelayTickMs = 50L,
                )

            viewModel.bindConversation(senderAddress = "+15550002222", threadId = 12L)
            seedSendDelayAndAwait(viewModel, 3)
            viewModel.onReplyDraftChanged("Deliver to original thread")
            viewModel.onSendReply()
            assertNotNull(viewModel.uiState.value.pendingDelayedSend)
            assertTrue(gateway.sentMessages.isEmpty())

            viewModel.bindConversation(senderAddress = "+15550003333", threadId = 13L)
            repeat(4) {
                delay(20L)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60L))
            }

            assertNull(viewModel.uiState.value.pendingDelayedSend)
            assertEquals(1, gateway.sentMessages.size)
            assertEquals("+15550002222", gateway.sentMessages.single().destinationAddress)
            assertEquals("Deliver to original thread", gateway.sentMessages.single().body)
        }

    @Test
    fun liveConversationViewModel_sendNowDispatchesImmediatelyWithoutDoubleSend() =
        runBlocking {
            val gateway = RecordingSmsTransportGateway()
            val handler = createCustodyHandler(gateway = gateway)
            val telephonyRepo = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 14L)
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = telephonyRepo,
                    outboundSmsCustodyHandler = handler,
                    appMetadataDao = db.appMetadataDao(),
                    appContext = context,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    sendDelayTickMs = 50L,
                )

            viewModel.bindConversation(senderAddress = "+15550004444", threadId = 14L)
            seedSendDelayAndAwait(viewModel, 5)
            viewModel.onReplyDraftChanged("Send immediately")
            viewModel.onSendReply()
            assertNotNull(viewModel.uiState.value.pendingDelayedSend)

            viewModel.sendPendingDelayedSendNow()
            viewModel.sendPendingDelayedSendNow()
            repeat(4) {
                delay(20L)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60L))
            }

            assertNull(viewModel.uiState.value.pendingDelayedSend)
            assertEquals(1, gateway.sentMessages.size)
            assertEquals("+15550004444", gateway.sentMessages.single().destinationAddress)
            assertEquals("Send immediately", gateway.sentMessages.single().body)
        }

    @Test
    fun liveConversationViewModel_flushOnBackNavigationDispatchesOnceWithoutDropping() =
        runBlocking {
            val gateway = RecordingSmsTransportGateway()
            val handler = createCustodyHandler(gateway = gateway)
            val telephonyRepo = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 15L)
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = telephonyRepo,
                    outboundSmsCustodyHandler = handler,
                    appMetadataDao = db.appMetadataDao(),
                    appContext = context,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 0L,
                    sendDelayTickMs = 50L,
                )

            viewModel.bindConversation(senderAddress = "+15550005555", threadId = 15L)
            seedSendDelayAndAwait(viewModel, 5)
            viewModel.onReplyDraftChanged("Back during countdown")
            viewModel.onSendReply()
            assertNotNull(viewModel.uiState.value.pendingDelayedSend)

            viewModel.flushPendingDelayedSendOnExit()
            viewModel.flushPendingDelayedSendOnExit()
            repeat(4) {
                delay(20L)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60L))
            }

            assertNull(viewModel.uiState.value.pendingDelayedSend)
            assertEquals(1, gateway.sentMessages.size)
            assertEquals("+15550005555", gateway.sentMessages.single().destinationAddress)
            assertEquals("Back during countdown", gateway.sentMessages.single().body)
        }

    @Test
    fun liveConversationViewModel_onClearedFlushesPendingDelayedSendOnceWithoutDropping() =
        runBlocking {
            val gateway = RecordingSmsTransportGateway()
            val handler = createCustodyHandler(gateway = gateway)
            val telephonyRepo = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 16L)
            val store = ViewModelStore()
            val factory =
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        LiveConversationViewModel(
                            scopedInboxRepository = scopedRepository,
                            telephonyThreadRepository = telephonyRepo,
                            outboundSmsCustodyHandler = handler,
                            appMetadataDao = db.appMetadataDao(),
                            appContext = context,
                            ioDispatcher = Dispatchers.Unconfined,
                            draftSaveDebounceMs = 0L,
                            sendDelayTickMs = 50L,
                        ) as T
                }
            val viewModel = ViewModelProvider(store, factory)[LiveConversationViewModel::class.java]

            viewModel.bindConversation(senderAddress = "+15550006666", threadId = 16L)
            seedSendDelayAndAwait(viewModel, 5)
            viewModel.onReplyDraftChanged("Clear during countdown")
            viewModel.onSendReply()
            assertNotNull(viewModel.uiState.value.pendingDelayedSend)
            assertTrue(gateway.sentMessages.isEmpty())

            store.clear()
            repeat(4) {
                delay(20L)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60L))
            }

            assertEquals(1, gateway.sentMessages.size)
            assertEquals("+15550006666", gateway.sentMessages.single().destinationAddress)
            assertEquals("Clear during countdown", gateway.sentMessages.single().body)
        }

    @Test
    fun liveConversationViewModel_sendDelayPersistsDraftDuringCountdownAndThreadSwitchClearsOriginalDraftOnly() =
        runBlocking {
            val gateway = RecordingSmsTransportGateway()
            val handler = createCustodyHandler(gateway = gateway)
            val telephonyRepo = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = 20L)
            val thread12DraftKey =
                requireNotNull(LiveConversationViewModel.replyDraftMetadataKey(threadId = 20L, address = "+15550007777"))
            val thread13DraftKey =
                requireNotNull(LiveConversationViewModel.replyDraftMetadataKey(threadId = 21L, address = "+15550008888"))
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = thread13DraftKey,
                    metadataValue = "Existing draft on thread 21",
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            val viewModel =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = telephonyRepo,
                    outboundSmsCustodyHandler = handler,
                    appMetadataDao = db.appMetadataDao(),
                    appContext = context,
                    ioDispatcher = Dispatchers.Unconfined,
                    draftSaveDebounceMs = 5_000L,
                    sendDelayTickMs = 50L,
                )

            viewModel.bindConversation(senderAddress = "+15550007777", threadId = 20L)
            seedSendDelayAndAwait(viewModel, 5)
            viewModel.onReplyDraftChanged("Process death safe reply")
            viewModel.onSendReply()

            assertNotNull(viewModel.uiState.value.pendingDelayedSend)
            assertTrue(gateway.sentMessages.isEmpty())
            assertEquals(
                "Draft must be persisted immediately when entering send-delay countdown",
                "Process death safe reply",
                db.appMetadataDao().getByKey(thread12DraftKey)?.metadataValue,
            )

            // Switch to thread 21 while thread 20 countdown is still active.
            viewModel.bindConversation(senderAddress = "+15550008888", threadId = 21L)
            repeat(4) {
                delay(20L)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60L))
            }

            assertEquals(1, gateway.sentMessages.size)
            assertEquals("+15550007777", gateway.sentMessages.single().destinationAddress)
            assertEquals("Process death safe reply", gateway.sentMessages.single().body)
            assertNull(
                "Original thread persisted draft should be cleared once flushed SMS succeeds",
                db.appMetadataDao().getByKey(thread12DraftKey),
            )
            assertEquals(
                "Newly bound thread draft must remain intact after flushing original thread",
                "Existing draft on thread 21",
                db.appMetadataDao().getByKey(thread13DraftKey)?.metadataValue,
            )
            assertEquals("Existing draft on thread 21", viewModel.uiState.value.replyDraft)
        }

    private fun createSendDelayViewModel(
        gateway: RecordingSmsTransportGateway,
        resolvedThreadId: Long,
        draftSaveDebounceMs: Long = 5_000L,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(emptyList(), resolvedThreadId = resolvedThreadId),
            outboundSmsCustodyHandler = createCustodyHandler(gateway = gateway),
            appMetadataDao = db.appMetadataDao(),
            appContext = context,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = draftSaveDebounceMs,
            sendDelayTickMs = 50L,
        )

    private suspend fun drainMainLooperForExitFlush() {
        repeat(4) {
            delay(20L)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60L))
        }
    }

    @Test
    fun liveConversationViewModel_pausedSendDelayDoesNotTransmitOnExitFlushOrThreadSwitchAndPreservesDraft() =
        runBlocking {
            val gateway = RecordingSmsTransportGateway()
            val draftKey =
                requireNotNull(LiveConversationViewModel.replyDraftMetadataKey(threadId = 25L, address = "+15550009901"))
            val viewModel = createSendDelayViewModel(gateway = gateway, resolvedThreadId = 25L)
            viewModel.bindConversation(senderAddress = "+15550009901", threadId = 25L)
            seedSendDelayAndAwait(viewModel, 5)
            viewModel.onReplyDraftChanged("Paused before back navigation")
            viewModel.onSendReply()
            viewModel.togglePausePendingDelayedSend()
            assertTrue(
                viewModel.uiState.value.pendingDelayedSend
                    ?.isPaused == true,
            )

            viewModel.flushPendingDelayedSendOnExit()
            drainMainLooperForExitFlush()
            assertNull(viewModel.uiState.value.pendingDelayedSend)
            assertTrue("Paused Send Delay must never transmit SMS on exit flush", gateway.sentMessages.isEmpty())
            assertEquals("Paused before back navigation", db.appMetadataDao().getByKey(draftKey)?.metadataValue)

            // Pause again and switch threads; cancelActiveBindJobs also cancels draftSaveJob.
            viewModel.onReplyDraftChanged("Paused before switching thread")
            viewModel.onSendReply()
            viewModel.togglePausePendingDelayedSend()
            assertTrue(
                viewModel.uiState.value.pendingDelayedSend
                    ?.isPaused == true,
            )
            viewModel.bindConversation(senderAddress = "+15550009903", threadId = 27L)
            drainMainLooperForExitFlush()

            assertNull(viewModel.uiState.value.pendingDelayedSend)
            assertTrue("Paused Send Delay must never transmit SMS when switching conversations", gateway.sentMessages.isEmpty())
            assertEquals("Paused before switching thread", db.appMetadataDao().getByKey(draftKey)?.metadataValue)
        }

    @Test
    fun liveConversationViewModel_pausedSendDelaySkipsTransmitOnClearedAndResumedFlushesOnce() =
        runBlocking {
            val gateway = RecordingSmsTransportGateway()
            val draftKey =
                requireNotNull(LiveConversationViewModel.replyDraftMetadataKey(threadId = 28L, address = "+15550009904"))
            val store = ViewModelStore()
            val factory =
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        createSendDelayViewModel(gateway = gateway, resolvedThreadId = 28L) as T
                }
            val viewModel = ViewModelProvider(store, factory)[LiveConversationViewModel::class.java]
            viewModel.bindConversation(senderAddress = "+15550009904", threadId = 28L)
            seedSendDelayAndAwait(viewModel, 5)
            viewModel.onReplyDraftChanged("Paused before ViewModel clear")
            viewModel.onSendReply()
            viewModel.togglePausePendingDelayedSend()
            assertTrue(
                viewModel.uiState.value.pendingDelayedSend
                    ?.isPaused == true,
            )

            store.clear()
            drainMainLooperForExitFlush()
            assertTrue("Paused Send Delay must never transmit SMS on ViewModel onCleared", gateway.sentMessages.isEmpty())
            assertEquals("Paused before ViewModel clear", db.appMetadataDao().getByKey(draftKey)?.metadataValue)

            // Resuming before exit flushes once and clears the draft.
            val resumedVm = createSendDelayViewModel(gateway = gateway, resolvedThreadId = 29L)
            val resumedDraftKey =
                requireNotNull(LiveConversationViewModel.replyDraftMetadataKey(threadId = 29L, address = "+15550009905"))
            resumedVm.bindConversation(senderAddress = "+15550009905", threadId = 29L)
            seedSendDelayAndAwait(resumedVm, 5)
            resumedVm.onReplyDraftChanged("Resumed before exit")
            resumedVm.onSendReply()
            resumedVm.togglePausePendingDelayedSend()
            resumedVm.togglePausePendingDelayedSend()
            resumedVm.flushPendingDelayedSendOnExit()
            drainMainLooperForExitFlush()

            assertNull(resumedVm.uiState.value.pendingDelayedSend)
            assertEquals(1, gateway.sentMessages.size)
            assertEquals("Resumed before exit", gateway.sentMessages.single().body)
            assertNull(db.appMetadataDao().getByKey(resumedDraftKey))
        }

    @Test
    fun outboundFailedFooter_rendersSmsFailureReasonAlternateSimAndDeleteActions() {
        var retriedSubId: Int? = null
        var deleteClicks = 0
        var retryClicks = 0
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "Airtel"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "Jio"),
            )
        val meta =
            OutboundMessageMeta(
                providerUri = "content://sms/42",
                status = OutboundMessageStatus.FAILED,
                subscriptionId = 1,
                simLabel = "SIM 1",
                smsFailureDetails =
                    SmsSendFailureDetails(
                        reason = SmsSendFailureReason.NO_SERVICE,
                        resultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                OutboundFailedFooter(
                    messageId = "sms:42",
                    meta = meta,
                    mmsMeta = null,
                    onRetryClick = { retryClicks += 1 },
                    availableSims = sims,
                    onRetryWithSimClick = { retriedSubId = it },
                    onDeleteClick = { deleteClicks += 1 },
                )
            }
        }

        val expectedReason = context.getString(SmsSendFailureReason.NO_SERVICE.messageResId)
        composeRule
            .onNodeWithTag("outbound_failed_reason_sms:42")
            .assertIsDisplayed()
            .assertTextContains(expectedReason)

        composeRule
            .onNodeWithTag("retry_sms_sms:42")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, retryClicks)

        composeRule
            .onNodeWithTag("retry_sms_alt_sim_sms:42")
            .assertIsDisplayed()
            .performClick()
        assertEquals(2, retriedSubId)

        composeRule
            .onNodeWithTag("delete_failed_sms_sms:42")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, deleteClicks)
    }

    @Test
    fun conversationDelayedSendBanner_displaysCountdownAndInvokesCancelAndSendNow() {
        var cancelled = false
        var sentNow = false
        val pending =
            PendingDelayedSmsSend(
                recipient = "+15551234567",
                draft = "Hello",
                bodyToSend = "Hello",
                subscriptionId = 1,
                totalSeconds = 5,
                remainingSeconds = 4,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationDelayedSendBanner(
                    pendingSend = pending,
                    onCancelClick = { cancelled = true },
                    onSendNowClick = { sentNow = true },
                )
            }
        }

        composeRule
            .onNodeWithTag("conversation_delayed_send_banner")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_delayed_send_cancel_button")
            .assertIsDisplayed()
            .performClick()
        assertTrue(cancelled)
        composeRule
            .onNodeWithTag("conversation_delayed_send_now_button")
            .assertIsDisplayed()
            .performClick()
        assertTrue(sentNow)
    }
}
