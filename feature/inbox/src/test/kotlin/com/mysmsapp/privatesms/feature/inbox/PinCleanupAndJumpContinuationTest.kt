package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.MessageDeletionCleanupCoordinator
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PinCleanupAndJumpContinuationTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = NoOpSmsTransportGateway,
                notificationDispatcher = NoOpSmsNotificationDispatcher,
                backgroundInboxSorter = NoOpBackgroundInboxSorter,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `emptySpamMessages clears pinnedMessage in UI state and Room when cleared spam is pinned`() =
        runBlocking {
            val threadId = 50L
            val spamRecord =
                ThreadSmsRecord(
                    providerId = 501L,
                    threadId = threadId,
                    address = "VM-SCAMTX-P",
                    body = "URGENT: Your KYC is blocked! Click http://bit.ly/fake-kyc-999 now to verify account.",
                    timestampEpochMs = 1_766_000_100_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                )
            val normalRecord =
                ThreadSmsRecord(
                    providerId = 502L,
                    threadId = threadId,
                    address = "VM-SCAMTX-P",
                    body = "Regular update from sender",
                    timestampEpochMs = 1_766_000_200_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                )
            val repo = PaginatedJumpFakeRepo(mutableListOf(spamRecord, normalRecord))
            val vm = createViewModel(repo)
            vm.bindConversation(senderAddress = "VM-SCAMTX-P", threadId = threadId)
            val spamItem =
                vm.uiState.value.messages
                    .first { it.sms.messageId == "sms:501" }
            assertNotNull(spamItem.decision.phishingBanner)

            vm.togglePinMessage(spamItem)
            assertEquals(
                "sms:501",
                vm.uiState.value.pinnedMessage
                    ?.messageId,
            )
            assertEquals("sms:501", db.pinnedMessageDao().getPinnedMessage(threadId)?.messageId)

            var persistedDeletedIds: List<String> = emptyList()
            vm.emptySpamMessages { deleted -> persistedDeletedIds = deleted.map { it.sms.messageId } }

            assertEquals(listOf("sms:501"), persistedDeletedIds)
            assertNull(vm.uiState.value.pinnedMessage)
            assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
        }

    @Test
    fun `single-message Trash cleanup unpins Room row and removes banner in paginated thread`() =
        runBlocking {
            val threadId = 51L
            val records = buildSequentialThread(count = 120, threadId = threadId).toMutableList()
            val newest = records.last()
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = newest.stableMessageId,
                    previewText = newest.body,
                    messageTimestampEpochMillis = newest.timestampEpochMs,
                    pinnedAtEpochMillis = newest.timestampEpochMs + 100L,
                ),
            )
            val repo = PaginatedJumpFakeRepo(records)
            val vm = createViewModel(repo, initialPageSize = 20)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)
            assertTrue(vm.uiState.value.hasMoreOlderMessages)
            assertEquals(
                newest.stableMessageId,
                vm.uiState.value.pinnedMessage
                    ?.messageId,
            )

            // Simulate single-message Trash deletion through MessageDeletionCleanupCoordinator + refresh
            records.removeAt(records.lastIndex)
            MessageDeletionCleanupCoordinator(pinnedMessageDao = db.pinnedMessageDao())
                .cleanupDeletedMessages(listOf(newest.stableMessageId))
            vm.refreshThreadAfterMutation()

            assertTrue(vm.uiState.value.hasMoreOlderMessages)
            assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
            assertNull(vm.uiState.value.pinnedMessage)
        }

    @Test
    fun `loadOlderMessages after capped pinned jump retries jump and highlights target once loaded`() =
        runBlocking {
            val threadId = 52L
            val records = buildSequentialThread(count = 1_560, threadId = threadId)
            val veryOldTarget = records[10] // beyond MAX_IN_MEMORY_SEARCH_RECORDS (1,500) cap
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = veryOldTarget.stableMessageId,
                    previewText = veryOldTarget.body,
                    messageTimestampEpochMillis = veryOldTarget.timestampEpochMs,
                    pinnedAtEpochMillis = veryOldTarget.timestampEpochMs + 100L,
                ),
            )
            val repo = PaginatedJumpFakeRepo(records.toMutableList())
            val vm = createViewModel(repo, initialPageSize = 50)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            vm.jumpToPinnedMessage()
            assertTrue(vm.uiState.value.isDateJumpLoadCapped)
            assertNotNull(vm.uiState.value.dateJumpStatusMessage)
            assertNull(vm.uiState.value.highlightedMessageId)

            // First Load older loads 50 more records (1510..1550 -> down to index 10)
            vm.loadOlderMessages()
            assertEquals(veryOldTarget.stableMessageId, vm.uiState.value.highlightedMessageId)
            assertFalse(vm.uiState.value.isDateJumpLoadCapped)
            assertNull(vm.uiState.value.dateJumpStatusMessage)
        }

    @Test
    fun `loadOlderMessages after capped pinned jump clears banner and missing pin when history ends`() =
        runBlocking {
            val threadId = 53L
            val records = buildSequentialThread(count = 1_530, threadId = threadId)
            val missingPinTs = records.first().timestampEpochMs - 5_000L
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:999999",
                    previewText = "Missing old pin",
                    messageTimestampEpochMillis = missingPinTs,
                    pinnedAtEpochMillis = missingPinTs + 100L,
                ),
            )
            val repo = PaginatedJumpFakeRepo(records.toMutableList(), returnEmptyTerminalPage = true)
            val vm = createViewModel(repo, initialPageSize = 50)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            vm.jumpToPinnedMessage()
            assertTrue(vm.uiState.value.isDateJumpLoadCapped)
            assertNotNull(vm.uiState.value.dateJumpStatusMessage)

            // First loadOlderMessages loads remaining 30 records; repo still claims hasMoreOlder = true
            vm.loadOlderMessages()
            assertTrue(vm.uiState.value.isDateJumpLoadCapped)

            // Second loadOlderMessages receives empty page -> sets hasMoreOlderMessages = false and retries
            vm.loadOlderMessages()
            assertFalse(vm.uiState.value.hasMoreOlderMessages)
            assertFalse(vm.uiState.value.isDateJumpLoadCapped)
            assertNull(vm.uiState.value.dateJumpStatusMessage)
            assertNull(vm.uiState.value.pinnedMessage)
            assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
        }

    @Test
    fun `loadOlderMessages after capped date jump retries jump, highlights target, and clears banner`() =
        runBlocking {
            val threadId = 54L
            val zone = ZoneOffset.UTC
            val baseEpochMs =
                LocalDate
                    .of(2025, 1, 1)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli()
            val records = buildSequentialThread(count = 1_540, threadId = threadId, baseEpochMs = baseEpochMs, stepMs = 8_640_000L)
            val targetDay = LocalDate.of(2025, 1, 1)
            val repo = PaginatedJumpFakeRepo(records.toMutableList())
            val vm = createViewModel(repo, initialPageSize = 50)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            vm.jumpToDateEpochDay(targetDay.toEpochDay(), zoneId = zone)
            assertTrue(vm.uiState.value.isDateJumpLoadCapped)
            assertNotNull(vm.uiState.value.dateJumpStatusMessage)

            vm.loadOlderMessages()
            assertEquals(records.first().stableMessageId, vm.uiState.value.highlightedMessageId)
            assertFalse(vm.uiState.value.isDateJumpLoadCapped)
            assertNull(vm.uiState.value.dateJumpStatusMessage)
            assertFalse(vm.uiState.value.hasMoreOlderMessages)
        }

    @Test
    fun `dismissDateJumpStatus and thread rebind clear pending jump target`() =
        runBlocking {
            val records = buildSequentialThread(count = 1_560, threadId = 55L)
            val oldTarget = records[10]
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = 55L,
                    messageId = oldTarget.stableMessageId,
                    previewText = oldTarget.body,
                    messageTimestampEpochMillis = oldTarget.timestampEpochMs,
                    pinnedAtEpochMillis = oldTarget.timestampEpochMs + 100L,
                ),
            )
            val repo = PaginatedJumpFakeRepo(records.toMutableList())
            val vm = createViewModel(repo, initialPageSize = 50)
            vm.bindConversation(senderAddress = "+919876543210", threadId = 55L)

            // 1. Dismissing status banner clears pending jump target
            vm.jumpToPinnedMessage()
            assertTrue(vm.uiState.value.isDateJumpLoadCapped)
            vm.dismissDateJumpStatus()
            assertFalse(vm.uiState.value.isDateJumpLoadCapped)
            assertNull(vm.uiState.value.dateJumpStatusMessage)

            vm.loadOlderMessages()
            assertNull(vm.uiState.value.highlightedMessageId)

            // 2. Rebinding to another thread clears pending jump target
            val vm2 = createViewModel(repo, initialPageSize = 50)
            vm2.bindConversation(senderAddress = "+919876543210", threadId = 55L)
            vm2.jumpToPinnedMessage()
            assertTrue(vm2.uiState.value.isDateJumpLoadCapped)

            vm2.bindConversation(senderAddress = "+919999999999", threadId = 56L)
            assertFalse(vm2.uiState.value.isDateJumpLoadCapped)
            assertNull(vm2.uiState.value.dateJumpStatusMessage)
            vm2.loadOlderMessages()
            assertNull(vm2.uiState.value.highlightedMessageId)
        }

    private fun createViewModel(
        repo: TelephonyThreadRepository,
        initialPageSize: Int = 50,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundHandler,
            ioDispatcher = Dispatchers.Unconfined,
            pinnedMessageDao = db.pinnedMessageDao(),
            initialPageSize = initialPageSize,
            threadSearchDebounceMs = 0L,
        )

    private fun buildSequentialThread(
        count: Int,
        threadId: Long,
        baseEpochMs: Long = 1_730_000_000_000L,
        stepMs: Long = 1_000L,
    ): List<ThreadSmsRecord> =
        (1..count).map { index ->
            ThreadSmsRecord(
                providerId = index.toLong(),
                threadId = threadId,
                address = "+919876543210",
                body = "Message #$index",
                timestampEpochMs = baseEpochMs + index * stepMs,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            )
        }

    private class PaginatedJumpFakeRepo(
        private val chronologicalRecords: MutableList<ThreadSmsRecord>,
        private val returnEmptyTerminalPage: Boolean = false,
    ) : TelephonyThreadRepository {
        override suspend fun resolveThreadId(address: String): Long = chronologicalRecords.firstOrNull()?.threadId ?: 1L

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = chronologicalRecords.toList()

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage {
            val eligible =
                if (beforeCursor != null) {
                    chronologicalRecords.filter { beforeCursor.isStrictlyAfter(it) }
                } else {
                    chronologicalRecords
                }
            if (eligible.isEmpty()) {
                return ThreadMessagePage(records = emptyList(), hasMoreOlder = false)
            }
            val page = eligible.takeLast(pageSize)
            val hasMore = if (returnEmptyTerminalPage) true else eligible.size > page.size
            return ThreadMessagePage(records = page, hasMoreOlder = hasMore)
        }

        override suspend fun loadMessagesRangeForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeCursor: ThreadMessageCursor?,
            minTimestampEpochMs: Long,
            maxRecords: Int,
        ): ThreadMessagePage {
            val eligible =
                if (beforeCursor != null) {
                    chronologicalRecords.filter { beforeCursor.isStrictlyAfter(it) }
                } else {
                    chronologicalRecords
                }
            val flooredMin = if (minTimestampEpochMs <= 0L) minTimestampEpochMs else (minTimestampEpochMs / 1_000L) * 1_000L
            val inRange = eligible.filter { it.timestampEpochMs >= flooredMin }
            val reachedCap = inRange.size > maxRecords
            val selected = if (reachedCap) inRange.takeLast(maxRecords) else inRange
            val hasMoreOlder = reachedCap || eligible.size > selected.size
            return ThreadMessagePage(
                records = selected,
                hasMoreOlder = hasMoreOlder,
                reachedRangeCap = reachedCap,
            )
        }

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

    private object NoOpSmsTransportGateway : SmsTransportGateway {
        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private object NoOpSmsNotificationDispatcher : SmsNotificationDispatcher {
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

    private object NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }
}
