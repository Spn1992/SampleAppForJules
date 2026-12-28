package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.MessageSearchFtsEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SharedPreferencesReconcilerWatermarkStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSearchMatchPage
import com.mysmsapp.privatesms.core.telephony.ThreadSearchMatchRecord
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class WaveN16FullHistoryThreadSearchTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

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
    fun fullHistorySearch_discoversOlderMatchesDeduplicatesJumpsOnDemandAndIsolatesVaultTrash() =
        runBlocking {
            val threadId = 42L
            val sender = "+919820144120"
            val allRecords =
                (1..65).map { idx ->
                    val body =
                        when (idx) {
                            5 -> "Older passport renewal confirmation"
                            62 -> "Recent passport pickup reminder"
                            else -> "Regular chat message #$idx"
                        }
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = threadId,
                        address = sender,
                        body = body,
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }

            seedThreadSearchFtsFixtures(threadId = threadId, sender = sender, allRecords = allRecords)

            val repo = MultiPageFakeTelephonyRepo(allRecords)
            val vm = createViewModel(repo = repo, includeDao = true)

            vm.bindConversation(senderAddress = sender, threadId = threadId)
            assertEquals(50, vm.uiState.value.messages.size)
            assertTrue(vm.uiState.value.hasMoreOlderMessages)

            vm.openThreadSearch()
            vm.onThreadSearchQueryChange("passport")

            assertEquals(listOf("sms:5", "sms:62"), vm.uiState.value.threadSearchMatchIds)
            assertEquals(1, vm.uiState.value.activeThreadSearchMatchIndex)
            assertEquals("sms:62", vm.uiState.value.highlightedMessageId)
            assertFalse(vm.uiState.value.isSearchingThreadHistory)

            vm.navigateToPreviousThreadMatch()
            assertEquals("sms:5", vm.uiState.value.highlightedMessageId)
            assertTrue(
                vm.uiState.value.messages
                    .any { it.sms.messageId == "sms:5" },
            )
            assertEquals(61, vm.uiState.value.messages.size)
            assertTrue(vm.uiState.value.hasMoreOlderMessages)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun fullHistorySearch_cancelsInFlightScanOnCloseOrQueryEdit(): Unit =
        runBlocking {
            val threadId = 77L
            val sender = "+919820144120"
            val recentRecords =
                (21..70).map { idx ->
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = threadId,
                        address = sender,
                        body = "Message #$idx",
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }
            val gate = CompletableDeferred<Unit>()
            val blockingRepo =
                object : TelephonyThreadRepository {
                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> = recentRecords

                    override suspend fun loadMessagesPageForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                        beforeTimestampEpochMs: Long?,
                        pageSize: Int,
                        beforeCursor: ThreadMessageCursor?,
                    ): ThreadMessagePage {
                        if (beforeCursor != null) {
                            gate.await()
                        }
                        return ThreadMessagePage(records = recentRecords, hasMoreOlder = beforeCursor == null)
                    }

                    override suspend fun resolveThreadId(address: String): Long = threadId

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0

                    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
                }

            val vm = createViewModel(repo = blockingRepo, includeDao = false)
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            vm.openThreadSearch()
            vm.onThreadSearchQueryChange("older_term")
            assertTrue(vm.uiState.value.isSearchingThreadHistory)

            // Closing search cancels the in-flight scan and resets state cleanly
            vm.closeThreadSearch()
            assertFalse(vm.uiState.value.isThreadSearchOpen)
            assertFalse(vm.uiState.value.isSearchingThreadHistory)
            assertEquals("", vm.uiState.value.threadSearchQuery)
            assertTrue(
                vm.uiState.value.threadSearchMatchIds
                    .isEmpty(),
            )
            gate.complete(Unit)
        }

    @Test
    fun conversationThreadSearchTopBar_hidesManualLoadOlderAndShowsPassiveScanningIndicator() {
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadSearchTopBar(
                    query = "passport",
                    matchCount = 1,
                    activeMatchIndex = 0,
                    hasMoreOlderMessages = true,
                    isLoadingOlderMessages = false,
                    onQueryChange = {},
                    onCloseClick = {},
                    onPreviousMatchClick = {},
                    onNextMatchClick = {},
                    onLoadOlderClick = {},
                    isSearchingFullHistory = true,
                    isFullHistorySearchSupported = true,
                )
            }
        }

        composeRule.onNodeWithTag("conversation_thread_search_scanning").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_thread_search_load_older").assertDoesNotExist()
    }

    private suspend fun seedThreadSearchFtsFixtures(
        threadId: Long,
        sender: String,
        allRecords: List<ThreadSmsRecord>,
    ) {
        val vaultDao = db.vaultTrashDao()
        val fixtures =
            listOf(
                IndexedRowSpec(
                    threadId,
                    sender,
                    5L,
                    MessageStorageState.PROVIDER_BACKED,
                    allRecords[4].timestampEpochMs,
                    allRecords[4].body,
                ),
                IndexedRowSpec(
                    threadId,
                    sender,
                    62L,
                    MessageStorageState.PROVIDER_BACKED,
                    allRecords[61].timestampEpochMs,
                    allRecords[61].body,
                ),
                IndexedRowSpec(threadId, sender, 500L, MessageStorageState.VAULT_OWNED, 1_700_000_500_000L, "Secret vault passport number"),
                IndexedRowSpec(threadId, sender, 501L, MessageStorageState.TRASH_OWNED, 1_700_000_501_000L, "Trashed passport draft"),
                IndexedRowSpec(
                    999L,
                    "+919800000000",
                    502L,
                    MessageStorageState.PROVIDER_BACKED,
                    1_700_000_502_000L,
                    "Other thread passport message",
                ),
            )
        fixtures.forEach { spec -> insertIndexedRow(vaultDao, spec) }
    }

    @Test
    fun fullHistorySearch_findsOlderThreadMatchDespiteCrossThreadFtsSaturation() =
        runBlocking {
            val activeThreadId = 90L
            val sender = "+919820144120"
            val vaultDao = db.vaultTrashDao()

            // Seed an older match in the active thread
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(
                    threadId = activeThreadId,
                    address = sender,
                    providerId = 10L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMs = 1_700_000_010_000L,
                    body = "Old invoice statement from January",
                ),
            )
            // Saturate global FTS with 2,100 newer matches in other threads
            val baseTs = 1_700_001_000_000L
            for (i in 1..2_100) {
                insertIndexedRow(
                    vaultDao,
                    IndexedRowSpec(
                        threadId = 500L + (i % 50),
                        address = "+919800000${i % 99}",
                        providerId = 10_000L + i,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMs = baseTs + i * 1_000L,
                        body = "Other thread invoice #$i",
                    ),
                )
            }

            val records =
                (1..60).map { idx ->
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = activeThreadId,
                        address = sender,
                        body = if (idx == 10) "Old invoice statement from January" else "Chat #$idx",
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }

            val vm = createViewModel(repo = MultiPageFakeTelephonyRepo(records), includeDao = true)
            vm.bindConversation(senderAddress = sender, threadId = activeThreadId)
            vm.openThreadSearch()
            vm.onThreadSearchQueryChange("invoice")

            assertEquals(listOf("sms:10"), vm.uiState.value.threadSearchMatchIds)
            assertEquals("sms:10", vm.uiState.value.highlightedMessageId)
        }

    @Test
    fun fullHistorySearch_mergesFtsHitsWithOlderUnindexedMidTokenTelephonyMatches() =
        runBlocking {
            val threadId = 91L
            val sender = "+919820144120"
            val vaultDao = db.vaultTrashDao()
            // Only index recent message #55 in FTS; older message #5 is unindexed and mid-token
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(
                    threadId = threadId,
                    address = sender,
                    providerId = 55L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMs = 1_700_000_055_000L,
                    body = "Tracking REF99123 now",
                ),
            )
            val records =
                (1..60).map { idx ->
                    val body =
                        when (idx) {
                            5 -> "Order code ABC-REF99123-XYZ confirmed"
                            55 -> "Tracking REF99123 now"
                            else -> "Regular message #$idx"
                        }
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = threadId,
                        address = sender,
                        body = body,
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }

            val vm = createViewModel(repo = MultiPageFakeTelephonyRepo(records), includeDao = true)
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            vm.openThreadSearch()
            vm.onThreadSearchQueryChange("REF99123")

            assertEquals(listOf("sms:5", "sms:55"), vm.uiState.value.threadSearchMatchIds)
        }

    @Test
    fun fullHistorySearch_jumpCapClearsUnloadedHighlightAndShowsTruncationNotice(): Unit =
        runBlocking {
            val threadId = 92L
            val sender = "+919820144120"
            val vaultDao = db.vaultTrashDao()
            // 1,600 messages exceeds MAX_IN_MEMORY_SEARCH_RECORDS (1,500)
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(
                    threadId = threadId,
                    address = sender,
                    providerId = 1L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMs = 1_700_000_001_000L,
                    body = "Ancient needle message",
                ),
            )
            val records =
                (1..1_600).map { idx ->
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = threadId,
                        address = sender,
                        body = if (idx == 1) "Ancient needle message" else "Filler #$idx",
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }

            val vm = createViewModel(repo = MultiPageFakeTelephonyRepo(records), includeDao = true)
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            vm.openThreadSearch()
            vm.onThreadSearchQueryChange("needle")

            assertEquals(listOf("sms:1"), vm.uiState.value.threadSearchMatchIds)
            assertTrue(vm.uiState.value.isThreadSearchJumpCapped)
            assertEquals(null, vm.uiState.value.highlightedMessageId)

            composeRule.setContent {
                MySmsTheme {
                    ConversationThreadSearchTopBar(
                        query = "needle",
                        matchCount = 1,
                        activeMatchIndex = 0,
                        hasMoreOlderMessages = true,
                        isLoadingOlderMessages = false,
                        onQueryChange = {},
                        onCloseClick = {},
                        onPreviousMatchClick = {},
                        onNextMatchClick = {},
                        onLoadOlderClick = {},
                        isFullHistorySearchSupported = true,
                        isJumpLoadCapped = true,
                    )
                }
            }
            composeRule.onNodeWithTag("conversation_thread_search_truncated").assertIsDisplayed()
            composeRule.onNodeWithTag("conversation_thread_search_continue").assertIsDisplayed()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    @Suppress("LongMethod")
    fun fullHistorySearch_debouncesRapidSequentialKeystrokesWhileHighlightingInMemoryImmediately() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val threadId = 93L
                val sender = "+919820144120"
                val records =
                    (1..65).map { idx ->
                        val body =
                            when (idx) {
                                5 -> "Older passport renewal confirmation"
                                62 -> "Recent passport pickup reminder"
                                else -> "Regular chat message #$idx"
                            }
                        ThreadSmsRecord(
                            providerId = idx.toLong(),
                            threadId = threadId,
                            address = sender,
                            body = body,
                            timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                            subId = 1,
                            isRead = true,
                        )
                    }
                seedThreadSearchFtsFixtures(threadId = threadId, sender = sender, allRecords = records)
                val countingDao = CountingBoundedMessageQueryDao(db.boundedMessageQueryDao())
                val repo = CountingTelephonyRepo(records)
                val vm =
                    createViewModel(
                        repo = repo,
                        includeDao = true,
                        overrideDao = countingDao,
                        ioDispatcher = testDispatcher,
                        threadSearchDebounceMs = LiveConversationViewModel.DEFAULT_THREAD_SEARCH_DEBOUNCE_MS,
                    )

                vm.bindConversation(senderAddress = sender, threadId = threadId)
                runCurrent()
                vm.openThreadSearch()

                val keystrokes = listOf("p", "pa", "pas", "pass", "passp", "passpo", "passpor", "passport")
                keystrokes.forEach { partial ->
                    vm.onThreadSearchQueryChange(partial)
                    advanceTimeBy(40L)
                    runCurrent()
                }

                // In-memory highlight is immediate before the 250ms debounce fires
                assertEquals(listOf("sms:62"), vm.uiState.value.threadSearchMatchIds)
                assertEquals("sms:62", vm.uiState.value.highlightedMessageId)
                assertTrue(vm.uiState.value.isSearchingThreadHistory)
                assertEquals(0, countingDao.threadFtsQueryCalls)

                // Advance past the 250ms debounce window: exactly one full-history FTS query runs
                advanceTimeBy(LiveConversationViewModel.DEFAULT_THREAD_SEARCH_DEBOUNCE_MS)
                runCurrent()

                assertEquals(1, countingDao.threadFtsQueryCalls)
                assertEquals(listOf("sms:5", "sms:62"), vm.uiState.value.threadSearchMatchIds)
                assertFalse(vm.uiState.value.isSearchingThreadHistory)

                // Cancelling mid-debounce prevents any query execution and clears highlights
                vm.onThreadSearchQueryChange("pass")
                advanceTimeBy(100L)
                runCurrent()
                vm.closeThreadSearch()
                advanceTimeBy(500L)
                runCurrent()

                assertEquals(1, countingDao.threadFtsQueryCalls)
                assertFalse(vm.uiState.value.isThreadSearchOpen)
                assertEquals(null, vm.uiState.value.highlightedMessageId)
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun fullHistorySearch_skipsTelephonyFallbackOnIndexedZeroHitThreadAndUsesFilteredSearchWhenDaoIsNull() =
        runBlocking {
            val threadId = 94L
            val sender = "+919820144120"
            val records =
                (1..65).map { idx ->
                    val body =
                        if (idx == 5) {
                            "Older unindexed invoice receipt"
                        } else {
                            "Regular message #$idx"
                        }
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = threadId,
                        address = sender,
                        body = body,
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }
            val vaultDao = db.vaultTrashDao()
            // Index older record #5 and recent record #60 so the thread is indexed for older history
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(
                    threadId = threadId,
                    address = sender,
                    providerId = 5L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMs = records[4].timestampEpochMs,
                    body = records[4].body,
                ),
            )
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(
                    threadId = threadId,
                    address = sender,
                    providerId = 60L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMs = records[59].timestampEpochMs,
                    body = records[59].body,
                ),
            )

            // Part 1: Verified-hydrated indexed thread with zero matches -> zero loadMessagesPageForThread & zero filtered search fallback calls
            val indexedRepo = CountingTelephonyRepo(records)
            val indexedVm =
                createViewModel(
                    repo = indexedRepo,
                    includeDao = true,
                    baselineHydrationVerifiedProvider = { true },
                )
            indexedVm.bindConversation(senderAddress = sender, threadId = threadId)
            val pageCallsAfterBind = indexedRepo.loadPageFallbackCalls
            indexedVm.openThreadSearch()
            indexedVm.onThreadSearchQueryChange("nonexistent_token_xyz")

            assertTrue(
                indexedVm.uiState.value.threadSearchMatchIds
                    .isEmpty(),
            )
            assertFalse(indexedVm.uiState.value.isSearchingThreadHistory)
            assertEquals(pageCallsAfterBind, indexedRepo.loadPageFallbackCalls)
            assertEquals(0, indexedRepo.filteredSearchCalls)

            // Part 2: When boundedMessageQueryDao == null -> filtered Telephony search runs with zero loadMessagesPageForThread fallback calls
            val noDaoRepo = CountingTelephonyRepo(records)
            val helperResult =
                ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                    request =
                        ThreadFullHistorySearchRequest(
                            threadId = threadId,
                            fallbackAddress = sender,
                            query = "invoice",
                            inMemoryMessages = emptyList(),
                            oldestLoadedCursor = records[15].toCursor(),
                            hasMoreOlderMessages = true,
                            pageSize = 50,
                        ),
                    boundedMessageQueryDao = null,
                    telephonyThreadRepository = noDaoRepo,
                )
            assertEquals(listOf("sms:5"), helperResult.matchIds)
            assertEquals("Expected filtered Telephony search to run once when DAO is null", 1, noDaoRepo.filteredSearchCalls)
            assertEquals(
                "Expected zero loadMessagesPageForThread fallback calls when filtered search runs",
                0,
                noDaoRepo.loadPageFallbackCalls,
            )

            // Part 3: End-to-end ViewModel with boundedMessageQueryDao == null discovers the match via filtered search and jumps to it
            val noDaoVmRepo = CountingTelephonyRepo(records)
            val noDaoVm = createViewModel(repo = noDaoVmRepo, includeDao = false)
            noDaoVm.bindConversation(senderAddress = sender, threadId = threadId)
            noDaoVm.openThreadSearch()
            noDaoVm.onThreadSearchQueryChange("invoice")

            assertEquals(listOf("sms:5"), noDaoVm.uiState.value.threadSearchMatchIds)
            assertEquals("sms:5", noDaoVm.uiState.value.highlightedMessageId)
            assertEquals(1, noDaoVmRepo.filteredSearchCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun benchmark_waveN68ThreadScopedFtsVsLegacyGlobalFtsOnFiveThousandCrossThreadRows() =
        runBlocking {
            val activeThreadId = 777L
            val sender = "+919820144120"
            val vaultDao = db.vaultTrashDao()
            val baseTs = 1_700_000_000_000L

            // Seed 2 older matches in active thread
            listOf(3L, 8L).forEach { id ->
                insertIndexedRow(
                    vaultDao,
                    IndexedRowSpec(
                        threadId = activeThreadId,
                        address = sender,
                        providerId = id,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMs = baseTs + id * 1_000L,
                        body = "Monthly invoice statement #$id",
                    ),
                )
            }
            // Seed 5,200 newer matching rows across other threads to simulate a 5,000+ cross-thread inbox
            val crossThreadNoiseCount = 5_200
            for (i in 1..crossThreadNoiseCount) {
                insertIndexedRow(
                    vaultDao,
                    IndexedRowSpec(
                        threadId = 2_000L + (i % 100),
                        address = "+91981000${1000 + (i % 100)}",
                        providerId = 50_000L + i,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMs = baseTs + 100_000L + i * 1_000L,
                        body = "Cross-thread invoice alert #$i",
                    ),
                )
            }

            // Active thread has 1,050 messages in Telephony (newest 50 loaded, 1,000 older = 20 pages of 50)
            val threadRecords =
                (1..1_050).map { idx ->
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = activeThreadId,
                        address = sender,
                        body = if (idx == 3 || idx == 8) "Monthly invoice statement #$idx" else "Chat message #$idx",
                        timestampEpochMs = baseTs + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }
            val oldestLoadedCursor = threadRecords[1_000].toCursor()

            // --- BEFORE (legacy): global searchProviderBackedFtsPage (up to 10 pages of 200) + 20-page Telephony fallback on crowd-out ---
            val rawDao = db.boundedMessageQueryDao()
            val legacyRepo = MultiPageFakeTelephonyRepo(threadRecords)
            var legacyRowsFetched = 0
            var legacySqliteQueries = 0
            var legacyTelephonyPageCalls = 0
            val legacyElapsedNs =
                measureNanoTime {
                    var cursorTs: Long? = null
                    var cursorId = Long.MAX_VALUE
                    val hits = mutableListOf<String>()
                    repeat(10) {
                        legacySqliteQueries++
                        val page =
                            rawDao.searchProviderBackedFtsPage(
                                ftsQuery = "invoice*",
                                cursorTimestampMillis = cursorTs,
                                cursorMessageMetaId = cursorId,
                                limit = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
                            )
                        legacyRowsFetched += page.size
                        page
                            .filter { it.threadId == activeThreadId && it.storageState == MessageStorageState.PROVIDER_BACKED }
                            .forEach { hits += "sms:${it.providerMessageId}" }
                        if (page.size < BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT) return@repeat
                        cursorTs = page.last().timestampMillis
                        cursorId = page.last().messageMetaId
                    }
                    if (hits.isEmpty()) {
                        var cursor = oldestLoadedCursor
                        repeat(20) {
                            legacyTelephonyPageCalls++
                            val page =
                                legacyRepo.loadMessagesPageForThread(
                                    threadId = activeThreadId,
                                    fallbackAddress = sender,
                                    beforeTimestampEpochMs = cursor.timestampEpochMs,
                                    pageSize = 50,
                                    beforeCursor = cursor,
                                )
                            page.records
                                .filter { it.body.lowercase(Locale.ROOT).contains("invoice") }
                                .forEach { hits += it.stableMessageId }
                            val next = page.records.firstOrNull()?.toCursor() ?: return@repeat
                            if (!page.hasMoreOlder || next == cursor) return@repeat
                            cursor = next
                        }
                    }
                    assertEquals(listOf("sms:3", "sms:8"), hits.sorted())
                }

            // --- AFTER (Wave N68): thread-scoped FTS + restricted Telephony fallback ---
            val countingDao = CountingBoundedMessageQueryDao(rawDao)
            val afterRepo = CountingTelephonyRepo(threadRecords)
            val request =
                ThreadFullHistorySearchRequest(
                    threadId = activeThreadId,
                    fallbackAddress = sender,
                    query = "invoice",
                    inMemoryMessages = emptyList(),
                    oldestLoadedCursor = oldestLoadedCursor,
                    hasMoreOlderMessages = true,
                    pageSize = 50,
                    isBaselineHydrationVerified = true,
                )
            var afterResult: ThreadFullHistorySearchResult? = null
            val afterElapsedNs =
                measureNanoTime {
                    afterResult =
                        ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                            request = request,
                            boundedMessageQueryDao = countingDao,
                            telephonyThreadRepository = afterRepo,
                        )
                }

            assertEquals(listOf("sms:3", "sms:8"), afterResult?.matchIds)
            assertEquals(2_000, legacyRowsFetched)
            assertEquals(10, legacySqliteQueries)
            assertEquals(20, legacyTelephonyPageCalls)

            assertEquals(2, countingDao.threadFtsRowsFetched)
            assertEquals(1, countingDao.threadFtsQueryCalls)
            assertEquals(0, afterRepo.loadPageFallbackCalls)
            assertEquals(0, afterRepo.filteredSearchCalls)
            assertTrue(
                "Expected Wave N68 rows fetched (${countingDao.threadFtsRowsFetched}) << legacy ($legacyRowsFetched)",
                countingDao.threadFtsRowsFetched < legacyRowsFetched,
            )

            val legacyMs = legacyElapsedNs / 1_000_000.0
            val afterMs = afterElapsedNs / 1_000_000.0
            println(
                "WAVE_N68_BENCHMARK: crossThreadRows=$crossThreadNoiseCount | " +
                    "BEFORE(rowsFetched=$legacyRowsFetched, sqliteQueries=$legacySqliteQueries, " +
                    "telephonyPageCalls=$legacyTelephonyPageCalls, elapsedMs=${"%.2f".format(Locale.US, legacyMs)}) | " +
                    "AFTER(rowsFetched=${countingDao.threadFtsRowsFetched}, sqliteQueries=${countingDao.threadFtsQueryCalls}, " +
                    "olderCheckQueries=${countingDao.olderCheckCalls}, telephonyPageCalls=${afterRepo.loadPageFallbackCalls}, " +
                    "filteredTelephonyCalls=${afterRepo.filteredSearchCalls}, elapsedMs=${"%.2f".format(Locale.US, afterMs)})",
            )
        }

    @Test
    @Suppress("LongMethod")
    fun fullHistorySearch_matchesMidWordNumericAndSymbolSubstringsAndEscapesSqlWildcards() =
        runBlocking {
            val threadId = 95L
            val sender = "+919820144120"
            val vaultDao = db.vaultTrashDao()
            val allRecords =
                (1..65).map { idx ->
                    val body =
                        when (idx) {
                            5 -> "Card XX4567 debited $50 (₹500 eq)"
                            6 -> "Save 50% off today"
                            7 -> "Earn 500 reward points"
                            8 -> "Token user_id ready"
                            9 -> "Token userXid ready"
                            10 -> "Saved to C:\\temp\\export.txt"
                            11 -> "Saved to C:tempexport.txt"
                            62 -> "Recent alert for XX4567"
                            else -> "Regular chat #$idx"
                        }
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = threadId,
                        address = sender,
                        body = body,
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }

            allRecords.forEach { rec ->
                insertIndexedRow(
                    vaultDao,
                    IndexedRowSpec(
                        threadId = threadId,
                        address = sender,
                        providerId = rec.providerId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMs = rec.timestampEpochMs,
                        body = rec.body,
                    ),
                )
            }
            // Vault and Trash rows with matching tokens must remain isolated
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(threadId, sender, 900L, MessageStorageState.VAULT_OWNED, 1_700_000_900_000L, "Vault XX4567 $50 50%"),
            )
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(threadId, sender, 901L, MessageStorageState.TRASH_OWNED, 1_700_000_901_000L, "Trash XX4567 ₹500 user_id"),
            )

            val repo = CountingTelephonyRepo(allRecords)
            val vm =
                createViewModel(
                    repo = repo,
                    includeDao = true,
                    baselineHydrationVerifiedProvider = { true },
                )
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            vm.openThreadSearch()

            // Mid-word numeric suffix across older indexed + recent loaded
            vm.onThreadSearchQueryChange("4567")
            assertEquals(listOf("sms:5", "sms:62"), vm.uiState.value.threadSearchMatchIds)
            assertEquals(0, repo.filteredSearchCalls)

            // Symbols ($50, ₹500)
            vm.onThreadSearchQueryChange("$50")
            assertEquals(listOf("sms:5"), vm.uiState.value.threadSearchMatchIds)
            vm.onThreadSearchQueryChange("₹500")
            assertEquals(listOf("sms:5"), vm.uiState.value.threadSearchMatchIds)

            // Escaped SQL wildcards: %, _, \
            vm.onThreadSearchQueryChange("50%")
            assertEquals(listOf("sms:6"), vm.uiState.value.threadSearchMatchIds)
            vm.onThreadSearchQueryChange("user_id")
            assertEquals(listOf("sms:8"), vm.uiState.value.threadSearchMatchIds)
            vm.onThreadSearchQueryChange("C:\\temp")
            assertEquals(listOf("sms:10"), vm.uiState.value.threadSearchMatchIds)
        }

    @Test
    @Suppress("LongMethod")
    fun fullHistorySearch_fallsBackToTelephonyWhenBaselineHydrationIncompleteDespiteOlderIndexedRow() =
        runBlocking {
            val threadId = 96L
            val sender = "+919820144120"
            val vaultDao = db.vaultTrashDao()
            val records =
                (1..65).map { idx ->
                    val body =
                        when (idx) {
                            3 -> "Older unindexed receipt XX4567"
                            10 -> "Single indexed older receipt XX4567"
                            else -> "Regular message #$idx"
                        }
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = threadId,
                        address = sender,
                        body = body,
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }

            // Seed ONLY one older row (#10) in message_meta to simulate incomplete cold-start hydration
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(
                    threadId = threadId,
                    address = sender,
                    providerId = 10L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMs = records[9].timestampEpochMs,
                    body = records[9].body,
                ),
            )

            val oldestLoadedCursor = records[15].toCursor()
            val incompleteRequest =
                ThreadFullHistorySearchRequest(
                    threadId = threadId,
                    fallbackAddress = sender,
                    query = "4567",
                    inMemoryMessages = emptyList(),
                    oldestLoadedCursor = oldestLoadedCursor,
                    hasMoreOlderMessages = true,
                    pageSize = 50,
                    isBaselineHydrationVerified = false,
                )
            assertTrue(
                "Expected shouldFallbackToTelephony to return true when baseline hydration is incomplete",
                shouldFallbackToTelephony(
                    request = incompleteRequest,
                    startCursor = oldestLoadedCursor,
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                ),
            )

            val repo = CountingTelephonyRepo(records)
            val result =
                ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                    request = incompleteRequest,
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    telephonyThreadRepository = repo,
                )
            assertEquals(listOf("sms:3", "sms:10"), result.matchIds)
            assertEquals(1, repo.filteredSearchCalls)

            // Verify real SharedPreferencesReconcilerWatermarkStore + BackgroundInboxSorter wiring in ViewModel
            val watermarkStore = SharedPreferencesReconcilerWatermarkStore(context).also { it.reset() }
            val sortingStateFlow = MutableStateFlow<InboxSortingState>(InboxSortingState.UpToDate(65))
            val fakeSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> = sortingStateFlow

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit
                }

            val vmRepo = CountingTelephonyRepo(records)
            val vm =
                createViewModel(
                    repo = vmRepo,
                    includeDao = true,
                    appContext = context,
                    backgroundInboxSorter = fakeSorter,
                )
            vm.bindConversation(senderAddress = sender, threadId = threadId)
            vm.openThreadSearch()

            // Watermark store is reset (0) -> hydration unverified -> telephony fallback runs on zero-hit query
            vm.onThreadSearchQueryChange("nonexistent_token_unverified")
            assertEquals(1, vmRepo.filteredSearchCalls)

            // Partial SMS-only watermark + sorter UpToDate -> still incomplete without explicit completion -> fallback runs
            watermarkStore.setLastSmsId(65L)
            sortingStateFlow.value = InboxSortingState.UpToDate(65)
            vm.onThreadSearchQueryChange("nonexistent_token_partial_sms")
            assertEquals(2, vmRepo.filteredSearchCalls)

            // Explicit completion + sorter still SortingInBackground -> still incomplete -> telephony fallback runs
            watermarkStore.markBaselineHydrationCompleted()
            sortingStateFlow.value = InboxSortingState.SortingInBackground(processedMessages = 10, totalMessages = 65)
            vm.onThreadSearchQueryChange("nonexistent_token_abc")
            assertEquals(3, vmRepo.filteredSearchCalls)

            // Explicit completion + sorter UpToDate -> verified baseline hydration -> skips telephony fallback
            sortingStateFlow.value = InboxSortingState.UpToDate(65)
            vm.onThreadSearchQueryChange("nonexistent_token_def")
            assertEquals(3, vmRepo.filteredSearchCalls)

            // Reset watermark again -> clears completion flag -> telephony fallback discovers unindexed sms:3
            watermarkStore.reset()
            vm.onThreadSearchQueryChange("4567")
            assertEquals(listOf("sms:3", "sms:10"), vm.uiState.value.threadSearchMatchIds)
            assertEquals(4, vmRepo.filteredSearchCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun fullHistorySearch_reportsTruncationAndContinuesBoundedIndexedAndTelephonyBatches() =
        runBlocking {
            val threadId = 97L
            val sender = "+919820144120"
            val vaultDao = db.vaultTrashDao()
            // Include match #60 (already loaded in memory) so active highlight stays on #60
            // without auto-paging older records #1..#5 into memory before continueThreadSearchHistory().
            val records =
                (1..60).map { idx ->
                    val body =
                        if (idx in 1..5 || idx == 60) {
                            "Archived invoice XX4567 #$idx"
                        } else {
                            "Filler chat #$idx"
                        }
                    ThreadSmsRecord(
                        providerId = idx.toLong(),
                        threadId = threadId,
                        address = sender,
                        body = body,
                        timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }
            (1..5).forEach { idx ->
                insertIndexedRow(
                    vaultDao,
                    IndexedRowSpec(
                        threadId = threadId,
                        address = sender,
                        providerId = idx.toLong(),
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMs = records[idx - 1].timestampEpochMs,
                        body = records[idx - 1].body,
                    ),
                )
            }

            // Part A: Indexed substring pagination cap + continueThreadSearchHistory()
            val indexedRepo = CountingTelephonyRepo(records)
            val indexedVm =
                createViewModel(
                    repo = indexedRepo,
                    includeDao = true,
                    baselineHydrationVerifiedProvider = { true },
                    threadSearchIndexedPageLimit = 2,
                    threadSearchMaxIndexedPages = 1,
                )
            indexedVm.bindConversation(senderAddress = sender, threadId = threadId)
            indexedVm.openThreadSearch()
            indexedVm.onThreadSearchQueryChange("4567")

            assertEquals(listOf("sms:4", "sms:5", "sms:60"), indexedVm.uiState.value.threadSearchMatchIds)
            assertTrue(indexedVm.uiState.value.isThreadSearchTruncated)
            assertEquals(0, indexedRepo.filteredSearchCalls)

            indexedVm.continueThreadSearchHistory()
            assertEquals(listOf("sms:2", "sms:3", "sms:4", "sms:5", "sms:60"), indexedVm.uiState.value.threadSearchMatchIds)
            assertTrue(indexedVm.uiState.value.isThreadSearchTruncated)

            indexedVm.continueThreadSearchHistory()
            assertEquals(listOf("sms:1", "sms:2", "sms:3", "sms:4", "sms:5", "sms:60"), indexedVm.uiState.value.threadSearchMatchIds)
            assertFalse(indexedVm.uiState.value.isThreadSearchTruncated)

            // Part B: Telephony fallback pagination cap + continueThreadSearchHistory()
            val telephonyRepo = CountingTelephonyRepo(records)
            val telephonyVm =
                createViewModel(
                    repo = telephonyRepo,
                    includeDao = false,
                    initialPageSize = 2,
                    threadSearchMaxTelephonyPages = 1,
                )
            telephonyVm.bindConversation(senderAddress = sender, threadId = threadId)
            telephonyVm.openThreadSearch()
            telephonyVm.onThreadSearchQueryChange("4567")

            assertEquals(listOf("sms:4", "sms:5", "sms:60"), telephonyVm.uiState.value.threadSearchMatchIds)
            assertTrue(telephonyVm.uiState.value.isThreadSearchTruncated)

            telephonyVm.continueThreadSearchHistory()
            assertEquals(listOf("sms:2", "sms:3", "sms:4", "sms:5", "sms:60"), telephonyVm.uiState.value.threadSearchMatchIds)
            assertTrue(telephonyVm.uiState.value.isThreadSearchTruncated)

            telephonyVm.continueThreadSearchHistory()
            assertEquals(listOf("sms:1", "sms:2", "sms:3", "sms:4", "sms:5", "sms:60"), telephonyVm.uiState.value.threadSearchMatchIds)
            assertFalse(telephonyVm.uiState.value.isThreadSearchTruncated)
        }

    @Test
    fun `unresolved thread search matches formatted phone variants via normalized_address while isolating VAULT and TRASH`() =
        runTest {
            val baseTs = 1_767_000_000_000L
            val vaultDao = db.vaultTrashDao()

            // Seed PROVIDER_BACKED rows under different raw formats of +919876543210 with threadId <= 0
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(0L, "+91 98765-43210", 1L, MessageStorageState.PROVIDER_BACKED, baseTs + 1_000L, "Order invoice alpha"),
            )
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(0L, "9876543210", 2L, MessageStorageState.PROVIDER_BACKED, baseTs + 2_000L, "Order invoice beta"),
            )
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(0L, "(987) 654-3210", 3L, MessageStorageState.PROVIDER_BACKED, baseTs + 3_000L, "Order invoice gamma"),
            )
            // Hidden VAULT_OWNED and TRASH_OWNED rows for the same sender must never leak
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(0L, "+91 98765-43210", 4L, MessageStorageState.VAULT_OWNED, baseTs + 4_000L, "Secret invoice vault"),
            )
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(0L, "9876543210", 5L, MessageStorageState.TRASH_OWNED, baseTs + 5_000L, "Secret invoice trash"),
            )
            // Unrelated sender must not match
            insertIndexedRow(
                vaultDao,
                IndexedRowSpec(0L, "+91 99999-11111", 6L, MessageStorageState.PROVIDER_BACKED, baseTs + 6_000L, "Other invoice"),
            )

            val countingDao = CountingBoundedMessageQueryDao(db.boundedMessageQueryDao())
            val repo = CountingTelephonyRepo(emptyList())
            val result =
                ThreadFullHistorySearchHelper.searchFullThreadHistoryWithMetadata(
                    request =
                        ThreadFullHistorySearchRequest(
                            threadId = -1L,
                            fallbackAddress = "+91 98765-43210",
                            query = "invoice",
                            inMemoryMessages = emptyList(),
                            oldestLoadedCursor = ThreadMessageCursor(timestampEpochMs = baseTs + 10_000L, providerId = 99L, isMms = false),
                            hasMoreOlderMessages = true,
                            isBaselineHydrationVerified = true,
                        ),
                    boundedMessageQueryDao = countingDao,
                    telephonyThreadRepository = repo,
                )

            assertEquals(listOf("sms:1", "sms:2", "sms:3"), result.matchIds)
            assertEquals(1, countingDao.threadFtsQueryCalls)
            assertEquals(1, countingDao.olderCheckCalls)
            assertEquals(0, repo.filteredSearchCalls)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun benchmark_waveN967OffloadedInMemoryThreadSearchOn1500Messages() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(testDispatcher)
            try {
                val threadId = 967L
                val sender = "+919820144120"
                val vm =
                    createViewModel(
                        repo = MultiPageFakeTelephonyRepo(buildBenchmark1500Records(threadId, sender)),
                        includeDao = false,
                        ioDispatcher = testDispatcher,
                        defaultDispatcher = testDispatcher,
                        threadSearchDebounceMs = LiveConversationViewModel.DEFAULT_THREAD_SEARCH_DEBOUNCE_MS,
                        initialPageSize = 1_500,
                    )
                vm.bindConversation(senderAddress = sender, threadId = threadId)
                runCurrent()
                assertEquals(1_500, vm.uiState.value.messages.size)
                vm.openThreadSearch()

                val syncKeystrokeNs = measureNanoTime { vm.onThreadSearchQueryChange("invoice") }
                val immediateState = vm.uiState.value
                assertTrue(immediateState.threadSearchMatchIds.isEmpty())
                assertEquals("invoice", immediateState.threadSearchQuery)

                val offloadedScanNs =
                    measureNanoTime {
                        advanceTimeBy(LiveConversationViewModel.DEFAULT_IN_MEMORY_THREAD_SEARCH_DEBOUNCE_MS + 10L)
                        runCurrent()
                    }
                val resolvedState = vm.uiState.value
                assertEquals(50, resolvedState.threadSearchMatchIds.size)
                assertEquals(50, resolvedState.threadSearchResults.size)
                assertTrue(
                    resolvedState.threadSearchResults
                        .first()
                        .snippet
                        .contains("Monthly invoice statement #30 confirmed"),
                )
                val syncKeystrokeMs = syncKeystrokeNs / 1_000_000.0
                val offloadedScanMs = offloadedScanNs / 1_000_000.0
                println(
                    "WAVE_N967_BENCHMARK: messages=1500 | matches=${resolvedState.threadSearchMatchIds.size} " +
                        "| mainThreadKeystrokeMs=${String.format(Locale.US, "%.3f", syncKeystrokeMs)} " +
                        "| offloadedScanMs=${String.format(Locale.US, "%.3f", offloadedScanMs)}",
                )
                assertTrue(syncKeystrokeNs >= 0L && offloadedScanNs > 0L)
            } finally {
                Dispatchers.resetMain()
            }
        }

    private fun buildBenchmark1500Records(
        threadId: Long,
        sender: String,
    ): List<ThreadSmsRecord> =
        (1..1_500).map { idx ->
            val body =
                if (idx % 30 == 0) {
                    "Monthly   invoice\n\tstatement   #$idx   confirmed"
                } else {
                    "Regular conversation message #$idx with filler text"
                }
            ThreadSmsRecord(
                providerId = idx.toLong(),
                threadId = threadId,
                address = sender,
                body = body,
                timestampEpochMs = 1_700_000_000_000L + idx * 1_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            )
        }

    private data class IndexedRowSpec(
        val threadId: Long,
        val address: String,
        val providerId: Long,
        val storageState: MessageStorageState,
        val timestampMs: Long,
        val body: String,
    )

    private suspend fun insertIndexedRow(
        vaultDao: com.mysmsapp.privatesms.core.database.VaultTrashDao,
        spec: IndexedRowSpec,
    ) {
        val rowId =
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = spec.threadId,
                    address = spec.address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = spec.providerId,
                    storageState = spec.storageState,
                    timestampMillis = spec.timestampMs,
                    isRead = true,
                    displayTitle = spec.address,
                    previewSummary = spec.body,
                    createdAtMillis = spec.timestampMs,
                    updatedAtMillis = spec.timestampMs,
                ),
            )
        vaultDao.upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = rowId,
                senderAddress = spec.address,
                displayTitle = spec.address,
                searchableBody = spec.body,
            ),
        )
    }

    @Suppress("LongParameterList")
    private fun createViewModel(
        repo: TelephonyThreadRepository,
        includeDao: Boolean,
        overrideDao: BoundedMessageQueryDao? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        defaultDispatcher: CoroutineDispatcher = ioDispatcher,
        threadSearchDebounceMs: Long = 0L,
        initialPageSize: Int = 50,
        appContext: Context? = null,
        backgroundInboxSorter: BackgroundInboxSorter? = null,
        baselineHydrationVerifiedProvider: (() -> Boolean)? = null,
        threadSearchIndexedPageLimit: Int = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
        threadSearchMaxIndexedPages: Int = ThreadFullHistorySearchHelper.DEFAULT_MAX_INDEXED_PAGES,
        threadSearchMaxTelephonyPages: Int = ThreadFullHistorySearchHelper.DEFAULT_MAX_TELEPHONY_SCAN_PAGES,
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
            backgroundInboxSorter = backgroundInboxSorter,
            ioDispatcher = ioDispatcher,
            draftSaveDebounceMs = 0L,
            initialPageSize = initialPageSize,
            appContext = appContext,
            boundedMessageQueryDao = overrideDao ?: if (includeDao) db.boundedMessageQueryDao() else null,
            threadSearchDebounceMs = threadSearchDebounceMs,
            baselineHydrationVerifiedProvider = baselineHydrationVerifiedProvider,
            threadSearchIndexedPageLimit = threadSearchIndexedPageLimit,
            threadSearchMaxIndexedPages = threadSearchMaxIndexedPages,
            threadSearchMaxTelephonyPages = threadSearchMaxTelephonyPages,
            defaultDispatcher = defaultDispatcher,
        )

    private class CountingBoundedMessageQueryDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        var threadFtsQueryCalls: Int = 0
            private set
        var threadFtsRowsFetched: Int = 0
            private set
        var olderCheckCalls: Int = 0
            private set

        override suspend fun searchProviderBackedSubstringForThreadIdPage(
            likePattern: String,
            threadId: Long,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            threadFtsQueryCalls++
            val result =
                delegate.searchProviderBackedSubstringForThreadIdPage(
                    likePattern = likePattern,
                    threadId = threadId,
                    cursorTimestampMillis = cursorTimestampMillis,
                    cursorMessageMetaId = cursorMessageMetaId,
                    limit = limit,
                )
            threadFtsRowsFetched += result.size
            return result
        }

        override suspend fun searchProviderBackedSubstringForAddressPage(
            likePattern: String,
            normalizedAddress: String,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            threadFtsQueryCalls++
            val result =
                delegate.searchProviderBackedSubstringForAddressPage(
                    likePattern = likePattern,
                    normalizedAddress = normalizedAddress,
                    cursorTimestampMillis = cursorTimestampMillis,
                    cursorMessageMetaId = cursorMessageMetaId,
                    limit = limit,
                )
            threadFtsRowsFetched += result.size
            return result
        }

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
        ): List<com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow> {
            threadFtsQueryCalls++
            val result =
                delegate.searchProviderBackedFilteredSubstringForThreadIdPage(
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
            threadFtsRowsFetched += result.size
            return result
        }

        override suspend fun searchProviderBackedFilteredSubstringForAddressPage(
            likePattern: String?,
            normalizedAddress: String,
            isOutbound: Boolean?,
            senderNormalizedAddress: String?,
            minTimestampMillis: Long?,
            maxTimestampMillis: Long?,
            cursorTimestampMillis: Long?,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<com.mysmsapp.privatesms.core.database.ProviderBackedSearchRow> {
            threadFtsQueryCalls++
            val result =
                delegate.searchProviderBackedFilteredSubstringForAddressPage(
                    likePattern = likePattern,
                    normalizedAddress = normalizedAddress,
                    isOutbound = isOutbound,
                    senderNormalizedAddress = senderNormalizedAddress,
                    minTimestampMillis = minTimestampMillis,
                    maxTimestampMillis = maxTimestampMillis,
                    cursorTimestampMillis = cursorTimestampMillis,
                    cursorMessageMetaId = cursorMessageMetaId,
                    limit = limit,
                )
            threadFtsRowsFetched += result.size
            return result
        }

        override suspend fun hasProviderBackedMessageOlderThanForThreadId(
            threadId: Long,
            beforeTimestampMillis: Long,
        ): Boolean {
            olderCheckCalls++
            return delegate.hasProviderBackedMessageOlderThanForThreadId(threadId, beforeTimestampMillis)
        }

        override suspend fun hasProviderBackedMessageOlderThanForAddress(
            normalizedAddress: String,
            beforeTimestampMillis: Long,
        ): Boolean {
            olderCheckCalls++
            return delegate.hasProviderBackedMessageOlderThanForAddress(normalizedAddress, beforeTimestampMillis)
        }
    }

    private class CountingTelephonyRepo(
        private val chronologicalRecords: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        var loadPageFallbackCalls: Int = 0
            private set
        var filteredSearchCalls: Int = 0
            private set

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
            if (beforeCursor != null) {
                loadPageFallbackCalls++
            }
            val eligible =
                if (beforeCursor != null) {
                    chronologicalRecords.filter { beforeCursor.isStrictlyAfter(it) }
                } else {
                    chronologicalRecords
                }
            val page = eligible.takeLast(pageSize)
            val hasMore = eligible.size > page.size
            return ThreadMessagePage(records = page, hasMoreOlder = hasMore)
        }

        override suspend fun searchSmsMatchesForThread(
            threadId: Long,
            fallbackAddress: String?,
            query: String,
            beforeCursor: ThreadMessageCursor?,
            limit: Int,
        ): ThreadSearchMatchPage {
            filteredSearchCalls++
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

        override suspend fun resolveThreadId(address: String): Long = chronologicalRecords.firstOrNull()?.threadId ?: -1L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

    private class MultiPageFakeTelephonyRepo(
        private val chronologicalRecords: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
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
            val eligible =
                if (beforeCursor != null) {
                    chronologicalRecords.filter { beforeCursor.isStrictlyAfter(it) }
                } else {
                    chronologicalRecords
                }
            val page = eligible.takeLast(pageSize)
            val hasMore = eligible.size > page.size
            return ThreadMessagePage(records = page, hasMoreOlder = hasMore)
        }

        override suspend fun resolveThreadId(address: String): Long = chronologicalRecords.firstOrNull()?.threadId ?: -1L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }
}
