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
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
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
            assertEquals(65, vm.uiState.value.messages.size)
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

    private fun createViewModel(
        repo: TelephonyThreadRepository,
        includeDao: Boolean,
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
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            initialPageSize = 50,
            boundedMessageQueryDao = if (includeDao) db.boundedMessageQueryDao() else null,
        )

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
