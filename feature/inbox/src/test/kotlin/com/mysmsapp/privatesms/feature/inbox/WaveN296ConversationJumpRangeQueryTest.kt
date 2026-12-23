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
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSearchMatchPage
import com.mysmsapp.privatesms.core.telephony.ThreadSearchMatchRecord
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN296ConversationJumpRangeQueryTest {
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
                smsTransportGateway =
                    object : SmsTransportGateway {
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
                    },
                notificationDispatcher =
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
                    },
                backgroundInboxSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
            )
    }

    @After
    fun tearDown() {
        db.close()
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
        threadId: Long = 42L,
        baseEpochMs: Long = 1_730_000_000_000L,
        stepMs: Long = 1_000L,
    ): List<ThreadSmsRecord> =
        (1..count).map { i ->
            ThreadSmsRecord(
                providerId = i.toLong(),
                threadId = threadId,
                address = "+919876543210",
                body = if (i == 201) "Unique target needle #201" else "Regular thread message #$i",
                timestampEpochMs = baseEpochMs + i * stepMs,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            )
        }

    @Test
    fun `pinned, date, and search jumps on 1000-message thread each use 1 range fetch, 0 page loops, and 1 merge`() =
        runBlocking {
            val records = buildSequentialThread(count = 1_000)
            val targetRecord = records[200] // message #201 (800th from newest)
            val targetDay =
                java.time.Instant
                    .ofEpochMilli(targetRecord.timestampEpochMs)
                    .atZone(ZoneOffset.UTC)
                    .toLocalDate()

            // 1. Pinned message jump
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = 42L,
                    messageId = targetRecord.stableMessageId,
                    previewText = targetRecord.body,
                    messageTimestampEpochMillis = targetRecord.timestampEpochMs,
                    pinnedAtEpochMillis = targetRecord.timestampEpochMs + 500L,
                ),
            )
            val pinRepo = InstrumentedRangeTelephonyRepo(records)
            val pinVm = createViewModel(pinRepo)
            pinVm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            pinRepo.resetCounters()
            val pinMergesBefore = pinVm.chronologicalMergeCallCountForTest

            pinVm.jumpToPinnedMessage()

            assertEquals(targetRecord.stableMessageId, pinVm.uiState.value.highlightedMessageId)
            assertEquals(1, pinRepo.rangeFetchCalls)
            assertEquals(0, pinRepo.pageFetchCalls)
            assertEquals(1, pinVm.chronologicalMergeCallCountForTest - pinMergesBefore)
            assertFalse(pinVm.uiState.value.isDateJumpLoadCapped)

            // 2. Calendar date jump
            val dateRepo = InstrumentedRangeTelephonyRepo(records)
            val dateVm = createViewModel(dateRepo)
            dateVm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            dateRepo.resetCounters()
            val dateMergesBefore = dateVm.chronologicalMergeCallCountForTest

            dateVm.jumpToDateEpochDay(targetDay.toEpochDay(), zoneId = ZoneOffset.UTC)

            assertEquals(1, dateRepo.rangeFetchCalls)
            assertEquals(0, dateRepo.pageFetchCalls)
            assertEquals(1, dateVm.chronologicalMergeCallCountForTest - dateMergesBefore)
            assertFalse(dateVm.uiState.value.isDateJumpLoadCapped)
            assertNull(dateVm.uiState.value.dateJumpStatusMessage)

            // 3. Thread search jump
            val searchRepo = InstrumentedRangeTelephonyRepo(records)
            val searchVm = createViewModel(searchRepo)
            searchVm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            searchRepo.resetCounters()
            val searchMergesBefore = searchVm.chronologicalMergeCallCountForTest

            searchVm.openThreadSearch()
            searchVm.onThreadSearchQueryChange("needle #201")

            assertEquals(targetRecord.stableMessageId, searchVm.uiState.value.highlightedMessageId)
            assertEquals(1, searchRepo.rangeFetchCalls)
            assertEquals(0, searchRepo.pageFetchCalls)
            assertEquals(1, searchVm.chronologicalMergeCallCountForTest - searchMergesBefore)
            assertFalse(searchVm.uiState.value.isThreadSearchJumpCapped)
        }

    private fun buildDateBoundaryRecords(
        janDay: LocalDate,
        febDay: LocalDate,
        marDay: LocalDate,
        zone: ZoneOffset,
    ): List<ThreadSmsRecord> {
        val febStartMs = febDay.atStartOfDay(zone).toInstant().toEpochMilli()
        return listOf(
            ThreadSmsRecord(
                providerId = 10L,
                threadId = 42L,
                address = "+919876543210",
                body = "Jan older msg",
                timestampEpochMs = janDay.atTime(9, 0).toInstant(zone).toEpochMilli(),
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            ),
            ThreadSmsRecord(
                providerId = 20L,
                threadId = 42L,
                address = "+919876543210",
                body = "Feb midnight MMS",
                timestampEpochMs = febStartMs,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
                isMms = true,
            ),
            ThreadSmsRecord(
                providerId = 21L,
                threadId = 42L,
                address = "+919876543210",
                body = "Feb midnight SMS",
                timestampEpochMs = febStartMs,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            ),
            ThreadSmsRecord(
                providerId = 30L,
                threadId = 42L,
                address = "+919876543210",
                body = "Mar latest msg",
                timestampEpochMs = marDay.atTime(10, 0).toInstant(zone).toEpochMilli(),
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            ),
        )
    }

    @Test
    fun `date jump boundary accuracy matches exact message ID with shared timestamps and MMS on day boundary`() =
        runBlocking {
            val zone = ZoneOffset.UTC
            val janDay = LocalDate.of(2026, 1, 15)
            val febDay = LocalDate.of(2026, 2, 10)
            val marDay = LocalDate.of(2026, 3, 20)
            val records = buildDateBoundaryRecords(janDay, febDay, marDay, zone)

            val repo = InstrumentedRangeTelephonyRepo(records)
            val vm = createViewModel(repo, initialPageSize = 1)
            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            assertEquals(1, vm.uiState.value.messages.size)
            repo.resetCounters()

            vm.jumpToDateEpochDay(febDay.toEpochDay(), zoneId = zone)

            assertEquals("mms:20", vm.uiState.value.highlightedMessageId)
            assertFalse(vm.uiState.value.isDateJumpLoadCapped)
            assertTrue(vm.uiState.value.hasMoreOlderMessages)
            assertEquals(1, repo.rangeFetchCalls)
            assertEquals(0, repo.pageFetchCalls)

            // Contiguous history preserved: scrolling/jumping earlier still loads Jan message
            vm.jumpToDateEpochDay(janDay.toEpochDay(), zoneId = zone)
            assertEquals("sms:10", vm.uiState.value.highlightedMessageId)
            assertEquals(4, vm.uiState.value.messages.size)
        }

    @Test
    fun `targets beyond 1500 cap set capped flags and deleted pinned message triggers clearMissingPinnedMessage`() =
        runBlocking {
            val baseEpochMs =
                LocalDate
                    .of(2025, 1, 1)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()
            val records = buildSequentialThread(count = 1_700, baseEpochMs = baseEpochMs, stepMs = 86_400_000L / 10L)
            val veryOldRecord = records.first() // 1,650 messages behind initial 50

            // 1. Date jump beyond 1,500 cap sets isDateJumpLoadCapped = true
            val dateRepo = InstrumentedRangeTelephonyRepo(records)
            val dateVm = createViewModel(dateRepo)
            dateVm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            dateRepo.resetCounters()

            dateVm.jumpToDateEpochDay(LocalDate.of(2025, 1, 1).toEpochDay(), zoneId = ZoneOffset.UTC)

            assertTrue(dateVm.uiState.value.isDateJumpLoadCapped)
            assertTrue(
                dateVm.uiState.value.dateJumpStatusMessage
                    ?.isNotBlank() == true,
            )
            assertEquals(1, dateRepo.rangeFetchCalls)
            assertEquals(0, dateRepo.pageFetchCalls)
            assertEquals(LiveConversationViewModel.MAX_IN_MEMORY_SEARCH_RECORDS, dateVm.uiState.value.messages.size)

            // 2. Search jump beyond 1,500 cap sets isThreadSearchJumpCapped = true
            val searchRecords =
                records.mapIndexed { idx, rec ->
                    if (idx == 0) rec.copy(body = "Ultra old needle match") else rec
                }
            val searchRepo = InstrumentedRangeTelephonyRepo(searchRecords)
            val searchVm = createViewModel(searchRepo)
            searchVm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            searchRepo.resetCounters()

            searchVm.openThreadSearch()
            searchVm.onThreadSearchQueryChange("Ultra old needle")

            assertTrue(searchVm.uiState.value.isThreadSearchJumpCapped)
            assertEquals(1, searchRepo.rangeFetchCalls)
            assertEquals(0, searchRepo.pageFetchCalls)

            // 3. Deleted pinned message (within cap, even when older messages exist) triggers clearMissingPinnedMessage
            val smallThread = buildSequentialThread(count = 300)
            val deletedPinTs = smallThread[150].timestampEpochMs
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = 42L,
                    messageId = "sms:999999",
                    previewText = "Deleted pinned message",
                    messageTimestampEpochMillis = deletedPinTs,
                    pinnedAtEpochMillis = deletedPinTs + 500L,
                ),
            )
            val pinRepo = InstrumentedRangeTelephonyRepo(smallThread)
            val pinVm = createViewModel(pinRepo)
            pinVm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            pinRepo.resetCounters()

            pinVm.jumpToPinnedMessage()

            assertNull(pinVm.uiState.value.pinnedMessage)
            assertNull(db.pinnedMessageDao().getPinnedMessage(42L))
            assertFalse(pinVm.uiState.value.isDateJumpLoadCapped)
            assertEquals(1, pinRepo.rangeFetchCalls)
            assertEquals(0, pinRepo.pageFetchCalls)
            assertTrue(veryOldRecord.providerId == 1L)
        }

    @Test
    fun `pinned jump without timestamp falls back to single bounded page fetch`() =
        runBlocking {
            val records = buildSequentialThread(count = 300)
            val targetRecord = records[100]
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = 42L,
                    messageId = targetRecord.stableMessageId,
                    previewText = targetRecord.body,
                    messageTimestampEpochMillis = 0L,
                    pinnedAtEpochMillis = 1_730_000_999_000L,
                ),
            )
            val repo = InstrumentedRangeTelephonyRepo(records)
            val vm = createViewModel(repo)
            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            repo.resetCounters()

            vm.jumpToPinnedMessage()

            assertEquals(targetRecord.stableMessageId, vm.uiState.value.highlightedMessageId)
            assertEquals(0, repo.rangeFetchCalls)
            assertEquals(1, repo.pageFetchCalls)
        }

    @Test
    fun `ThreadFullHistorySearchHelper preserves matchTimestampsById`() =
        runBlocking {
            val records = buildSequentialThread(count = 120)
            val repo = InstrumentedRangeTelephonyRepo(records)
            val result =
                ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                    request =
                        ThreadFullHistorySearchRequest(
                            threadId = 42L,
                            fallbackAddress = "+919876543210",
                            query = "Regular thread message #10",
                            inMemoryMessages = emptyList(),
                            oldestLoadedCursor = records.last().toCursor(),
                            hasMoreOlderMessages = true,
                            pageSize = 50,
                        ),
                    boundedMessageQueryDao = null,
                    telephonyThreadRepository = repo,
                )

            assertTrue("sms:10" in result.matchIds)
            assertEquals(records[9].timestampEpochMs, result.matchTimestampsById["sms:10"])
        }

    private class InstrumentedRangeTelephonyRepo(
        private val chronologicalRecords: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        var pageFetchCalls: Int = 0
            private set
        var rangeFetchCalls: Int = 0
            private set

        fun resetCounters() {
            pageFetchCalls = 0
            rangeFetchCalls = 0
        }

        override suspend fun resolveThreadId(address: String): Long = chronologicalRecords.firstOrNull()?.threadId ?: 42L

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = chronologicalRecords

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage {
            pageFetchCalls++
            val eligible =
                if (beforeCursor != null) {
                    chronologicalRecords.filter { beforeCursor.isStrictlyAfter(it) }
                } else {
                    chronologicalRecords
                }
            val page = eligible.takeLast(pageSize)
            return ThreadMessagePage(records = page, hasMoreOlder = eligible.size > page.size)
        }

        override suspend fun loadMessagesRangeForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeCursor: ThreadMessageCursor?,
            minTimestampEpochMs: Long,
            maxRecords: Int,
        ): ThreadMessagePage {
            rangeFetchCalls++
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

        override suspend fun searchSmsMatchesForThread(
            threadId: Long,
            fallbackAddress: String?,
            query: String,
            beforeCursor: ThreadMessageCursor?,
            limit: Int,
        ): ThreadSearchMatchPage {
            val lower = query.trim().lowercase(Locale.ROOT)
            val matching =
                chronologicalRecords
                    .filter { record ->
                        (beforeCursor == null || beforeCursor.isStrictlyAfter(record)) &&
                            record.body.lowercase(Locale.ROOT).contains(lower)
                    }.sortedWith(
                        compareByDescending<ThreadSmsRecord> { it.timestampEpochMs }
                            .thenByDescending { it.providerId },
                    )
            val hasMore = matching.size > limit
            val pageMatches =
                matching.take(limit).map { record ->
                    ThreadSearchMatchRecord(
                        stableMessageId = record.stableMessageId,
                        timestampEpochMs = record.timestampEpochMs,
                        cursor = record.toCursor(),
                    )
                }
            return ThreadSearchMatchPage(
                matches = pageMatches,
                hasMoreOlder = hasMore,
                nextCursor = if (hasMore) pageMatches.lastOrNull()?.cursor else null,
            )
        }

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }
}
