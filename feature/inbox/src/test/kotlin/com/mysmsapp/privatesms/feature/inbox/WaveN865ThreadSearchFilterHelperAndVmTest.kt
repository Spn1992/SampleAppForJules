package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSearchMatchPage
import com.mysmsapp.privatesms.core.telephony.ThreadSearchMatchRecord
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class WaveN865ThreadSearchFilterHelperAndVmTest {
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

    @Test
    fun `bounded snippet centers around match and caps length`() {
        val longPrefix = "word ".repeat(25)
        val longSuffix = "tail ".repeat(30)
        val body = "${longPrefix}TARGET_TOKEN $longSuffix"
        val snippet = buildBoundedThreadSearchSnippet(body = body, query = "target_token", maxChars = 80)
        assertTrue("Expected match in snippet: $snippet", snippet.contains("TARGET_TOKEN"))
        assertTrue("Expected ellipsis prefix: $snippet", snippet.startsWith("…"))
        assertTrue("Expected ellipsis suffix: $snippet", snippet.endsWith("…"))
        assertTrue("Expected bounded length <= 82, got ${snippet.length}", snippet.length <= 82)

        val blankQuerySnippet = buildBoundedThreadSearchSnippet(body = body, query = "   ", maxChars = 80)
        assertTrue("Expected bounded blank-query preview <= 82", blankQuerySnippet.length <= 82)
        val unhighlighted =
            buildHighlightedThreadSearchSnippet(
                snippet = blankQuerySnippet,
                query = "   ",
                highlightBackground = androidx.compose.ui.graphics.Color.Yellow,
                highlightTextColor = androidx.compose.ui.graphics.Color.Black,
            )
        assertTrue("Expected zero span styles when query is blank", unhighlighted.spanStyles.isEmpty())
    }

    @Test
    fun `blank query with active filters computes hits merges loaded ids and formats counter`() {
        val baseTs = 1_766_500_000_000L
        val alice = "+15551110001"
        val bob = "+15552220002"
        val messages =
            listOf(
                evaluatedSms("sms:1", alice, "Hello from Alice", baseTs + 1_000L),
                evaluatedSms("sms:2", bob, "Hello from Bob", baseTs + 2_000L),
                evaluatedSms("sms:3", alice, "Sent by me", baseTs + 3_000L),
            )
        val bobBounds = ThreadSearchFilterBounds(isOutbound = false, senderNormalizedAddress = bob)

        assertTrue(computeThreadSearchHits(messages = messages, query = "").isEmpty())
        assertEquals("", formatThreadSearchCounter(query = "", matchCount = 0, activeMatchIndex = -1, hasActiveFilters = false))

        val filterHits =
            computeThreadSearchHits(
                messages = messages,
                query = "   ",
                outboundMessageIds = setOf("sms:3"),
                filterBounds = bobBounds,
            )
        assertEquals(listOf("sms:2"), filterHits.map { it.messageId })
        assertEquals("Hello from Bob", filterHits.single().snippet)

        val mergedIds =
            mergeLoadedThreadMatchIds(
                existingMatchIds = emptyList(),
                evaluatedMessages = messages,
                query = "",
                outboundMessageIds = setOf("sms:3"),
                filterBounds = bobBounds,
            )
        assertEquals(listOf("sms:2"), mergedIds)
        assertEquals("1 / 1", formatThreadSearchCounter(query = "", matchCount = 1, activeMatchIndex = 0, hasActiveFilters = true))
        assertEquals("0 / 0", formatThreadSearchCounter(query = "", matchCount = 0, activeMatchIndex = -1, hasActiveFilters = true))
    }

    @Suppress("LongMethod")
    @Test
    fun `blank query filter-only helper scans inMemory Room and group MMS telephony fallback`() =
        runTest {
            val baseTs = 1_766_500_000_000L
            val threadId = 89L
            val alice = "+15551110001"
            val bob = "+15552220002"
            seedIndexedRow(threadId, 20L, alice, false, baseTs + 20_000L, "Indexed from Alice")
            seedIndexedRow(threadId, 21L, bob, false, baseTs + 21_000L, "Indexed from Bob")
            val inMemory =
                listOf(
                    evaluatedSms("sms:30", alice, "In-memory from Alice", baseTs + 30_000L),
                    evaluatedSms("sms:31", bob, "In-memory from Bob", baseTs + 31_000L),
                )
            val telephonyMatches =
                listOf(
                    ThreadSearchMatchRecord(
                        stableMessageId = "mms:10",
                        timestampEpochMs = baseTs + 10_000L,
                        cursor = ThreadMessageCursor(baseTs + 10_000L, 10L, true),
                        address = alice,
                        body = "Group MMS from Alice",
                        isOutbound = false,
                    ),
                    ThreadSearchMatchRecord(
                        stableMessageId = "mms:11",
                        timestampEpochMs = baseTs + 11_000L,
                        cursor = ThreadMessageCursor(baseTs + 11_000L, 11L, true),
                        address = bob,
                        body = "Group MMS from Bob",
                        isOutbound = false,
                    ),
                )
            val repo = FakeThreadRepo(records = emptyList(), searchMatches = telephonyMatches)

            val result =
                ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                    request =
                        ThreadFullHistorySearchRequest(
                            threadId = threadId,
                            fallbackAddress = alice,
                            query = "",
                            inMemoryMessages = inMemory,
                            oldestLoadedCursor = ThreadMessageCursor(baseTs + 30_000L, 30L, false),
                            hasMoreOlderMessages = true,
                            isOutboundFilter = false,
                            senderNormalizedAddressFilter = bob,
                        ),
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    telephonyThreadRepository = repo,
                )

            assertEquals(listOf("mms:11", "sms:21", "sms:31"), result.matchIds)
            assertEquals(1, repo.searchCalls)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `viewModel runs and continues blank-query filter-only search and clears filters`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val baseTs = 1_766_850_000_000L
                val threadId = 107L
                val sender = "+15556660000"
                seedIndexedRow(threadId, 1L, sender, true, baseTs + 1_000L, "Older outbound #1")
                seedIndexedRow(threadId, 2L, sender, false, baseTs + 2_000L, "Older inbound #2")
                seedIndexedRow(threadId, 3L, sender, true, baseTs + 3_000L, "Older outbound #3")
                val loaded = listOf(smsRecord(4L, threadId, sender, "Loaded outbound #4", baseTs + 4_000L, isOutbound = true))
                val spyDao = SpyBoundedDao(db.boundedMessageQueryDao())
                val repo = FakeThreadRepo(records = loaded, hasMoreOlder = false)
                val vm =
                    createViewModel(
                        repo = repo,
                        dao = spyDao,
                        ioDispatcher = testDispatcher,
                        indexedPageLimit = 1,
                        maxIndexedPages = 1,
                    )

                vm.bindConversation(senderAddress = sender, threadId = threadId)
                runCurrent()
                vm.openThreadSearch()
                vm.onThreadSearchSenderFilterChange(ThreadSearchSenderFilter.FromMe)
                runCurrent()

                assertTrue(vm.uiState.value.isThreadSearchTruncated)
                assertEquals(listOf("sms:3", "sms:4"), vm.uiState.value.threadSearchMatchIds)
                assertEquals("sms:4", vm.uiState.value.highlightedMessageId)

                vm.continueThreadSearchHistory()
                runCurrent()
                assertFalse(vm.uiState.value.isThreadSearchTruncated)
                assertEquals(listOf("sms:1", "sms:3", "sms:4"), vm.uiState.value.threadSearchMatchIds)

                // Clearing filters restores default state when query is blank
                vm.clearThreadSearchFilters()
                runCurrent()
                assertFalse(vm.uiState.value.threadSearchFilter.hasActiveFilters)
                assertTrue(
                    vm.uiState.value.threadSearchMatchIds
                        .isEmpty(),
                )
                assertTrue(
                    vm.uiState.value.threadSearchResults
                        .isEmpty(),
                )

                // Vault-owned threads remain strictly in-memory for blank-query filters
                val callsBeforeVault = spyDao.filteredQueryCalls
                vm.setVaultOwnedThreadForTest(true)
                vm.onThreadSearchSenderFilterChange(ThreadSearchSenderFilter.FromMe)
                runCurrent()
                assertEquals(callsBeforeVault, spyDao.filteredQueryCalls)
                assertEquals(listOf("sms:4"), vm.uiState.value.threadSearchMatchIds)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Suppress("LongMethod")
    @Test
    fun `helper filters consistently across inMemory indexed and telephony fallback`() =
        runTest {
            val baseTs = 1_766_500_000_000L
            val threadId = 88L
            val alice = "+15551110001"
            val bob = "+15552220002"
            seedIndexedRow(threadId, 20L, alice, false, baseTs + 20_000L, "Budget report from Alice indexed")
            seedIndexedRow(threadId, 21L, bob, false, baseTs + 21_000L, "Budget report from Bob indexed")
            seedIndexedRow(threadId, 22L, alice, true, baseTs + 22_000L, "Budget report from me indexed")

            val inMemory =
                listOf(
                    evaluatedSms("sms:30", alice, "Budget report from Alice inMemory", baseTs + 30_000L),
                    evaluatedSms("sms:31", bob, "Budget report from Bob inMemory", baseTs + 31_000L),
                    evaluatedSms("sms:32", alice, "Budget report from me inMemory", baseTs + 32_000L),
                )
            val telephonyMatches =
                listOf(
                    ThreadSearchMatchRecord(
                        stableMessageId = "sms:10",
                        timestampEpochMs = baseTs + 10_000L,
                        cursor = ThreadMessageCursor(baseTs + 10_000L, 10L, false),
                        address = alice,
                        body = "Budget report from Alice telephony",
                        isOutbound = false,
                    ),
                    ThreadSearchMatchRecord(
                        stableMessageId = "sms:11",
                        timestampEpochMs = baseTs + 11_000L,
                        cursor = ThreadMessageCursor(baseTs + 11_000L, 11L, false),
                        address = bob,
                        body = "Budget report from Bob telephony",
                        isOutbound = false,
                    ),
                    ThreadSearchMatchRecord(
                        stableMessageId = "sms:12",
                        timestampEpochMs = baseTs + 12_000L,
                        cursor = ThreadMessageCursor(baseTs + 12_000L, 12L, false),
                        address = alice,
                        body = "Budget report from me telephony",
                        isOutbound = true,
                    ),
                )
            val repo = FakeThreadRepo(records = emptyList(), searchMatches = telephonyMatches)

            val result =
                ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                    request =
                        ThreadFullHistorySearchRequest(
                            threadId = threadId,
                            fallbackAddress = alice,
                            query = "Budget report",
                            inMemoryMessages = inMemory,
                            oldestLoadedCursor = ThreadMessageCursor(baseTs + 30_000L, 30L, false),
                            hasMoreOlderMessages = true,
                            outboundMessageIds = setOf("sms:32"),
                            isOutboundFilter = false,
                            senderNormalizedAddressFilter = bob,
                            minTimestampMillis = baseTs + 10_500L,
                            maxTimestampMillis = baseTs + 31_500L,
                        ),
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    telephonyThreadRepository = repo,
                )

            assertEquals(listOf("sms:11", "sms:21", "sms:31"), result.matchIds)
            assertEquals(3, result.hits.size)
            assertTrue(result.hits.all { !it.isOutbound && it.senderAddress == bob && it.snippet.contains("Budget report") })
        }

    @Test
    fun `vault owned thread search runs strictly in memory and skips DAO and telephony`() =
        runTest {
            val baseTs = 1_766_600_000_000L
            val threadId = 99L
            val sender = "+15554440000"
            seedIndexedRow(threadId, 1L, sender, false, baseTs + 1_000L, "Secret keyword indexed")
            val spyDao = SpyBoundedDao(db.boundedMessageQueryDao())
            val repo =
                FakeThreadRepo(
                    records = emptyList(),
                    searchMatches =
                        listOf(
                            ThreadSearchMatchRecord(
                                stableMessageId = "sms:2",
                                timestampEpochMs = baseTs + 2_000L,
                                cursor = ThreadMessageCursor(baseTs + 2_000L, 2L, false),
                                address = sender,
                                body = "Secret keyword telephony",
                                isOutbound = false,
                            ),
                        ),
                )
            val inMemory =
                listOf(
                    evaluatedSms("sms:50", sender, "Secret keyword decrypted in memory", baseTs + 5_000L),
                    evaluatedSms("sms:51", sender, "Secret keyword sent by me", baseTs + 6_000L),
                )

            val result =
                ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                    request =
                        ThreadFullHistorySearchRequest(
                            threadId = threadId,
                            fallbackAddress = sender,
                            query = "Secret keyword",
                            inMemoryMessages = inMemory,
                            oldestLoadedCursor = ThreadMessageCursor(baseTs + 5_000L, 50L, false),
                            hasMoreOlderMessages = true,
                            outboundMessageIds = setOf("sms:51"),
                            isOutboundFilter = true,
                            isVaultOwnedThread = true,
                        ),
                    boundedMessageQueryDao = spyDao,
                    telephonyThreadRepository = repo,
                )

            assertEquals(0, spyDao.filteredQueryCalls)
            assertEquals(0, repo.searchCalls)
            assertEquals(listOf("sms:51"), result.matchIds)
            assertFalse(result.isTruncated)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `viewModel cancels in-flight search on rapid filter change and jumps from list selection`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val baseTs = 1_766_700_000_000L
                val threadId = 105L
                val sender = "+15558880000"
                val loadedRecords =
                    listOf(
                        smsRecord(10L, threadId, sender, "Receipt #100 from contact", baseTs + 10_000L, isOutbound = false),
                        smsRecord(11L, threadId, sender, "Receipt #100 from me", baseTs + 11_000L, isOutbound = true),
                    )
                val olderRecord = smsRecord(1L, threadId, sender, "Receipt #100 older from contact", baseTs + 1_000L, isOutbound = false)
                seedIndexedRow(threadId, 1L, sender, false, baseTs + 1_000L, olderRecord.body)
                seedIndexedRow(threadId, 10L, sender, false, baseTs + 10_000L, loadedRecords[0].body)
                seedIndexedRow(threadId, 11L, sender, true, baseTs + 11_000L, loadedRecords[1].body)

                val firstQueryGate = CompletableDeferred<Unit>()
                val spyDao = SpyBoundedDao(db.boundedMessageQueryDao(), gateFirstCall = firstQueryGate)
                val repo = FakeThreadRepo(records = loadedRecords, olderRecords = listOf(olderRecord), hasMoreOlder = true)
                val vm = createViewModel(repo = repo, dao = spyDao, ioDispatcher = testDispatcher)

                vm.bindConversation(senderAddress = sender, threadId = threadId)
                runCurrent()
                vm.openThreadSearch()
                vm.toggleThreadSearchListView()
                assertTrue(vm.uiState.value.isThreadSearchListView)

                vm.onThreadSearchQueryChange("Receipt #100")
                runCurrent()
                vm.onThreadSearchSenderFilterChange(ThreadSearchSenderFilter.FromContact)
                firstQueryGate.complete(Unit)
                advanceTimeBy(100L)
                runCurrent()

                assertEquals(listOf("sms:1", "sms:10"), vm.uiState.value.threadSearchMatchIds)
                assertEquals(2, vm.uiState.value.threadSearchResults.size)

                vm.selectThreadSearchResult("sms:1")
                runCurrent()
                assertFalse(vm.uiState.value.isThreadSearchListView)
                assertEquals(0, vm.uiState.value.activeThreadSearchMatchIndex)
                assertEquals("sms:1", vm.uiState.value.highlightedMessageId)
                assertTrue(
                    vm.uiState.value.messages
                        .any { it.sms.messageId == "sms:1" },
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `viewModel continuation preserves filters and vault thread stays strictly in memory`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val baseTs = 1_766_800_000_000L
                val threadId = 106L
                val sender = "+15557770000"
                seedIndexedRow(threadId, 1L, sender, true, baseTs + 1_000L, "Ticket from me #1")
                seedIndexedRow(threadId, 2L, sender, false, baseTs + 2_000L, "Ticket from contact #2")
                seedIndexedRow(threadId, 3L, sender, true, baseTs + 3_000L, "Ticket from me #3")
                val loaded = listOf(smsRecord(4L, threadId, sender, "Ticket from me #4", baseTs + 4_000L, isOutbound = true))
                val spyDao = SpyBoundedDao(db.boundedMessageQueryDao())
                val repo = FakeThreadRepo(records = loaded, hasMoreOlder = false)
                val vm =
                    createViewModel(
                        repo = repo,
                        dao = spyDao,
                        ioDispatcher = testDispatcher,
                        indexedPageLimit = 1,
                        maxIndexedPages = 1,
                    )

                vm.bindConversation(senderAddress = sender, threadId = threadId)
                runCurrent()
                vm.openThreadSearch()
                vm.onThreadSearchSenderFilterChange(ThreadSearchSenderFilter.FromMe)
                vm.onThreadSearchQueryChange("Ticket")
                runCurrent()
                assertTrue(vm.uiState.value.isThreadSearchTruncated)
                assertEquals(listOf("sms:3", "sms:4"), vm.uiState.value.threadSearchMatchIds)

                vm.continueThreadSearchHistory()
                runCurrent()
                assertFalse(vm.uiState.value.isThreadSearchTruncated)
                assertEquals(listOf("sms:1", "sms:3", "sms:4"), vm.uiState.value.threadSearchMatchIds)

                val callsBeforeVault = spyDao.filteredQueryCalls
                vm.setVaultOwnedThreadForTest(true)
                vm.onThreadSearchQueryChange("Ticket from me #4")
                runCurrent()
                assertEquals(callsBeforeVault, spyDao.filteredQueryCalls)
                assertEquals(listOf("sms:4"), vm.uiState.value.threadSearchMatchIds)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `viewModel offloads in-memory search onto defaultDispatcher and resets blank query immediately`() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val trackingDefaultDispatcher = TrackingDispatcher(StandardTestDispatcher(testScheduler))
            Dispatchers.setMain(mainDispatcher)
            try {
                val baseTs = 1_766_900_000_000L
                val threadId = 108L
                val sender = "+15556660001"
                val loaded =
                    listOf(
                        smsRecord(1L, threadId, sender, "Invoice alpha ready", baseTs + 1_000L, isOutbound = false),
                        smsRecord(2L, threadId, sender, "Invoice beta ready", baseTs + 2_000L, isOutbound = false),
                        smsRecord(3L, threadId, sender, "Unrelated note", baseTs + 3_000L, isOutbound = true),
                    )
                val vm =
                    createViewModel(
                        repo = FakeThreadRepo(records = loaded, hasMoreOlder = false),
                        dao = null,
                        ioDispatcher = mainDispatcher,
                        defaultDispatcher = trackingDefaultDispatcher,
                        threadSearchDebounceMs = 0L,
                    )

                vm.bindConversation(senderAddress = sender, threadId = threadId)
                runCurrent()
                vm.openThreadSearch()

                vm.onThreadSearchQueryChange("Invoice")
                assertEquals("Invoice", vm.uiState.value.threadSearchQuery)
                assertTrue(
                    vm.uiState.value.threadSearchMatchIds
                        .isEmpty(),
                )
                assertEquals(0, trackingDefaultDispatcher.dispatchCount)

                runCurrent()
                assertEquals(1, trackingDefaultDispatcher.dispatchCount)
                assertEquals(listOf("sms:1", "sms:2"), vm.uiState.value.threadSearchMatchIds)
                assertEquals(2, vm.uiState.value.threadSearchResults.size)

                // Blank query clears matches immediately without waiting for defaultDispatcher
                vm.onThreadSearchQueryChange("   ")
                assertTrue(
                    vm.uiState.value.threadSearchMatchIds
                        .isEmpty(),
                )
                assertTrue(
                    vm.uiState.value.threadSearchResults
                        .isEmpty(),
                )
                assertEquals(-1, vm.uiState.value.activeThreadSearchMatchIndex)
                runCurrent()
                assertEquals(1, trackingDefaultDispatcher.dispatchCount)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `viewModel cancels rapid typing and guards closed search and thread rebind`() =
        runTest {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val trackingDefaultDispatcher = TrackingDispatcher(StandardTestDispatcher(testScheduler))
            Dispatchers.setMain(mainDispatcher)
            try {
                val baseTs = 1_766_950_000_000L
                val threadId = 109L
                val sender = "+15556660002"
                val loaded =
                    listOf(
                        smsRecord(1L, threadId, sender, "alpha invoice", baseTs + 1_000L, isOutbound = false),
                        smsRecord(2L, threadId, sender, "beta receipt", baseTs + 2_000L, isOutbound = false),
                    )
                val vm =
                    createViewModel(
                        repo = FakeThreadRepo(records = loaded, hasMoreOlder = false),
                        dao = null,
                        ioDispatcher = mainDispatcher,
                        defaultDispatcher = trackingDefaultDispatcher,
                        threadSearchDebounceMs = LiveConversationViewModel.DEFAULT_THREAD_SEARCH_DEBOUNCE_MS,
                    )

                vm.bindConversation(senderAddress = sender, threadId = threadId)
                runCurrent()
                vm.openThreadSearch()

                // Rapid typing within in-memory debounce window cancels prior jobs
                listOf("a", "al", "alpha").forEach { partial ->
                    vm.onThreadSearchQueryChange(partial)
                    advanceTimeBy(10L)
                }
                runCurrent()
                assertEquals(0, trackingDefaultDispatcher.dispatchCount)

                advanceTimeBy(LiveConversationViewModel.DEFAULT_IN_MEMORY_THREAD_SEARCH_DEBOUNCE_MS + 5L)
                runCurrent()
                assertEquals(1, trackingDefaultDispatcher.dispatchCount)
                assertEquals(listOf("sms:1"), vm.uiState.value.threadSearchMatchIds)

                // Closing search cancels pending in-memory scan
                vm.onThreadSearchQueryChange("beta")
                advanceTimeBy(10L)
                vm.closeThreadSearch()
                advanceTimeBy(100L)
                runCurrent()
                val closedState = vm.uiState.value
                assertEquals(1, trackingDefaultDispatcher.dispatchCount)
                assertFalse(closedState.isThreadSearchOpen)
                assertTrue(closedState.threadSearchMatchIds.isEmpty())

                // Rebinding to another thread cancels pending search and prevents stale hits
                vm.openThreadSearch()
                vm.onThreadSearchQueryChange("beta")
                vm.bindConversation(senderAddress = "+15559990000", threadId = 202L)
                advanceTimeBy(100L)
                runCurrent()
                val reboundState = vm.uiState.value
                assertFalse(reboundState.isThreadSearchOpen)
                assertTrue(reboundState.threadSearchMatchIds.isEmpty())
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Suppress("LongParameterList")
    private suspend fun seedIndexedRow(
        threadId: Long,
        providerId: Long,
        address: String,
        isOutbound: Boolean,
        timestampMs: Long,
        body: String,
    ) {
        val vaultDao = db.vaultTrashDao()
        val rowId =
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = timestampMs,
                    isRead = true,
                    displayTitle = address,
                    previewSummary = body.take(20),
                    createdAtMillis = timestampMs,
                    updatedAtMillis = timestampMs,
                    isOutbound = isOutbound,
                ),
            )
        vaultDao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = rowId,
                senderAddress = address,
                displayTitle = address,
                searchableBody = body,
            ),
        )
    }

    private fun evaluatedSms(
        id: String,
        sender: String,
        body: String,
        timestampMs: Long,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms = IncomingSms(messageId = id, sender = sender, body = body, timestampEpochMs = timestampMs),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.9,
                    traiHeader = header,
                    normalizedTemplateHash = "tpl-test",
                    winningRuleId = "rule-test",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal phone number.",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule-test",
                            winningSignalSummary = "Personal message.",
                            compactCardSummary = "Personal contact",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }

    @Suppress("LongParameterList")
    private fun smsRecord(
        providerId: Long,
        threadId: Long,
        address: String,
        body: String,
        timestampMs: Long,
        isOutbound: Boolean,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = threadId,
            address = address,
            body = body,
            timestampEpochMs = timestampMs,
            smsType = if (isOutbound) Telephony.Sms.MESSAGE_TYPE_SENT else Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        )

    @Suppress("LongParameterList")
    private fun createViewModel(
        repo: TelephonyThreadRepository,
        dao: BoundedMessageQueryDao?,
        ioDispatcher: CoroutineDispatcher,
        defaultDispatcher: CoroutineDispatcher = ioDispatcher,
        threadSearchDebounceMs: Long = 0L,
        indexedPageLimit: Int = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
        maxIndexedPages: Int = ThreadFullHistorySearchHelper.DEFAULT_MAX_INDEXED_PAGES,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundHandler,
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = "com.mysmsapp.privatesms"
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            ioDispatcher = ioDispatcher,
            draftSaveDebounceMs = 0L,
            boundedMessageQueryDao = dao,
            threadSearchDebounceMs = threadSearchDebounceMs,
            baselineHydrationVerifiedProvider = { true },
            threadSearchIndexedPageLimit = indexedPageLimit,
            threadSearchMaxIndexedPages = maxIndexedPages,
            defaultDispatcher = defaultDispatcher,
        )

    private class TrackingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var dispatchCount: Int = 0
            private set

        override fun dispatch(
            context: kotlin.coroutines.CoroutineContext,
            block: Runnable,
        ) {
            dispatchCount++
            delegate.dispatch(context, block)
        }
    }

    private class SpyBoundedDao(
        private val delegate: BoundedMessageQueryDao,
        private val gateFirstCall: CompletableDeferred<Unit>? = null,
    ) : BoundedMessageQueryDao by delegate {
        var filteredQueryCalls: Int = 0
            private set

        override suspend fun searchProviderBackedFilteredSubstringForThreadIdPage(
            likePattern: String?,
            threadId: Long,
            isOutbound: Boolean?,
            senderNormalizedAddress: String?,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<ProviderBackedSearchRow> {
            val callIndex = ++filteredQueryCalls
            if (callIndex == 1 && gateFirstCall != null) {
                gateFirstCall.await()
            }
            return delegate.searchProviderBackedFilteredSubstringForThreadIdPage(
                likePattern = likePattern,
                threadId = threadId,
                isOutbound = isOutbound,
                senderNormalizedAddress = senderNormalizedAddress,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = limit,
            )
        }
    }

    private class FakeThreadRepo(
        private val records: List<ThreadSmsRecord>,
        private val olderRecords: List<ThreadSmsRecord> = emptyList(),
        private val hasMoreOlder: Boolean = false,
        private val searchMatches: List<ThreadSearchMatchRecord> = emptyList(),
    ) : TelephonyThreadRepository {
        var searchCalls: Int = 0
            private set

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = olderRecords + records

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage =
            if (beforeCursor == null) {
                ThreadMessagePage(records = records, hasMoreOlder = hasMoreOlder)
            } else {
                ThreadMessagePage(records = olderRecords, hasMoreOlder = false)
            }

        override suspend fun loadMessagesRangeForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeCursor: ThreadMessageCursor?,
            minTimestampEpochMs: Long,
            maxRecords: Int,
        ): ThreadMessagePage = ThreadMessagePage(records = olderRecords, hasMoreOlder = false)

        override suspend fun searchSmsMatchesForThread(
            threadId: Long,
            fallbackAddress: String?,
            query: String,
            beforeCursor: ThreadMessageCursor?,
            limit: Int,
        ): ThreadSearchMatchPage {
            searchCalls++
            return ThreadSearchMatchPage(matches = searchMatches, nextCursor = null, hasMoreOlder = false)
        }

        override suspend fun resolveThreadId(address: String): Long = records.firstOrNull()?.threadId ?: -1L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }
}
