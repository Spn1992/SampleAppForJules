package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class LiveConversationReadSignatureSuppressionTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `opening unread thread suppresses self-triggered markThreadAsRead observer reload while checking post-mark signature`() =
        runTest(testDispatcher) {
            val repo =
                ReadObserverTrackingTelephonyRepo(
                    initialRecords = listOf(sampleUnreadRecord(id = 1L, body = "Unread hello")),
                    emitSelfChangeOnMarkRead = true,
                )
            val vm = createViewModel(repo)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L, allowMarkAsRead = true)
            advanceUntilIdle()

            assertEquals(1, repo.markReadCount.get())
            assertEquals(2, repo.readSignatureCount.get())
            assertEquals(1, repo.pageLoadCount.get())
            assertEquals(
                listOf("Unread hello"),
                vm.uiState.value.messages
                    .map { it.sms.body },
            )
        }

    @Test
    fun `external observeSmsChanges after unread bind triggers follow-up signature check and reloads new message`() =
        runTest(testDispatcher) {
            val repo =
                ReadObserverTrackingTelephonyRepo(
                    initialRecords = listOf(sampleUnreadRecord(id = 1L, body = "Initial unread")),
                    emitSelfChangeOnMarkRead = true,
                )
            val vm = createViewModel(repo)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L, allowMarkAsRead = true)
            advanceUntilIdle()
            assertEquals(2, repo.readSignatureCount.get())
            assertEquals(1, repo.pageLoadCount.get())

            repo.records += sampleUnreadRecord(id = 2L, body = "External reply", timestampMs = 1_750_000_005_000L)
            repo.smsChanges.tryEmit(Unit)
            advanceUntilIdle()

            assertEquals(3, repo.readSignatureCount.get())
            assertEquals(2, repo.pageLoadCount.get())
            assertEquals(
                listOf("Initial unread", "External reply"),
                vm.uiState.value.messages
                    .map { it.sms.body },
            )
        }

    @Test
    fun `markBoundThreadAsRead suppresses self-triggered observer reload while external change still reloads`() =
        runTest(testDispatcher) {
            val repo =
                ReadObserverTrackingTelephonyRepo(
                    initialRecords = listOf(sampleUnreadRecord(id = 1L, body = "Deferred unread")),
                    emitSelfChangeOnMarkRead = true,
                )
            val vm = createViewModel(repo)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L, allowMarkAsRead = false)
            advanceUntilIdle()
            assertEquals(0, repo.markReadCount.get())
            assertEquals(1, repo.readSignatureCount.get())

            vm.markBoundThreadAsRead()
            advanceUntilIdle()
            assertEquals(1, repo.markReadCount.get())
            assertEquals(1, repo.readSignatureCount.get())

            repo.records += sampleUnreadRecord(id = 2L, body = "Arrived after mark read", timestampMs = 1_750_000_010_000L)
            repo.smsChanges.tryEmit(Unit)
            advanceUntilIdle()

            assertEquals(2, repo.readSignatureCount.get())
            assertEquals(
                listOf("Deferred unread", "Arrived after mark read"),
                vm.uiState.value.messages
                    .map { it.sms.body },
            )
        }

    @Test
    fun `markBoundThreadAsUnread updates repository suppresses self-observer reload and blocks unlock re-read`() =
        runTest(testDispatcher) {
            val repo =
                ReadObserverTrackingTelephonyRepo(
                    initialRecords = listOf(sampleUnreadRecord(id = 1L, body = "Follow up later")),
                    emitSelfChangeOnMarkRead = true,
                    emitSelfChangeOnMarkUnread = true,
                )
            val vm = createViewModel(repo)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L, allowMarkAsRead = true)
            advanceUntilIdle()
            assertEquals(1, repo.markReadCount.get())
            assertEquals(2, repo.readSignatureCount.get())
            assertEquals(1, repo.pageLoadCount.get())

            vm.uiState.value.actionBridge
                ?.onMarkThreadAsUnread
                ?.invoke()
            advanceUntilIdle()

            assertEquals(1, repo.markUnreadCount.get())
            assertEquals(2, repo.readSignatureCount.get())
            assertEquals(1, repo.pageLoadCount.get())

            // Simulate Whole-App Lock unlock while exiting: must NOT re-mark as read
            vm.markBoundThreadAsRead()
            advanceUntilIdle()
            assertEquals(1, repo.markReadCount.get())

            // Re-opening the thread later resets the bind cache and marks read again
            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L, allowMarkAsRead = true)
            advanceUntilIdle()
            assertEquals(2, repo.markReadCount.get())
        }

    @Test
    fun `markBoundThreadAsUnread handles outbound-only zero updates and resets guard on new thread bind`() =
        runTest(testDispatcher) {
            val repo =
                ReadObserverTrackingTelephonyRepo(
                    initialRecords = listOf(sampleUnreadRecord(id = 1L, body = "Outbound only")),
                    emitSelfChangeOnMarkRead = false,
                    emitSelfChangeOnMarkUnread = false,
                    markUnreadReturnCount = 0,
                )
            val vm = createViewModel(repo)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L, allowMarkAsRead = true)
            advanceUntilIdle()
            assertEquals(1, repo.markReadCount.get())

            vm.markBoundThreadAsUnread()
            advanceUntilIdle()
            assertEquals(1, repo.markUnreadCount.get())

            vm.markBoundThreadAsRead()
            advanceUntilIdle()
            assertEquals(1, repo.markReadCount.get())

            vm.bindConversation(senderAddress = "+919999999999", threadId = 99L, allowMarkAsRead = true)
            advanceUntilIdle()
            assertEquals(2, repo.markReadCount.get())
        }

    private fun createViewModel(repo: TelephonyThreadRepository): LiveConversationViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val passbookRepo = OfflinePassbookRepository(db.passbookDao())
        val scopedRepo =
            ScopedInboxRepository(
                database = db,
                passbookRepository = passbookRepo,
                ioDispatcher = testDispatcher,
            )
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepo,
            offlinePassbookRepository = passbookRepo,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            appMetadataDao = db.appMetadataDao(),
            trustedSenderDao = db.trustedSenderDao(),
            blockRuleDao = db.blockRuleDao(),
            ioDispatcher = testDispatcher,
            draftSaveDebounceMs = 0L,
        )
    }

    private fun sampleUnreadRecord(
        id: Long,
        body: String,
        timestampMs: Long = 1_750_000_000_000L,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = id,
            threadId = 42L,
            address = "+919876543210",
            body = body,
            timestampEpochMs = timestampMs,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = false,
        )
}

private class ReadObserverTrackingTelephonyRepo(
    initialRecords: List<ThreadSmsRecord>,
    private val emitSelfChangeOnMarkRead: Boolean,
    private val emitSelfChangeOnMarkUnread: Boolean = false,
    private val markUnreadReturnCount: Int = 1,
) : TelephonyThreadRepository {
    val records = CopyOnWriteArrayList(initialRecords)
    val smsChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val readSignatureCount = AtomicInteger(0)
    val markReadCount = AtomicInteger(0)
    val markUnreadCount = AtomicInteger(0)
    val pageLoadCount = AtomicInteger(0)

    override suspend fun resolveThreadId(address: String): Long = 42L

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
    ): ThreadMessagePage {
        pageLoadCount.incrementAndGet()
        return ThreadMessagePage(records = records.toList(), hasMoreOlder = false)
    }

    override suspend fun readThreadSignature(
        threadId: Long,
        fallbackAddress: String?,
    ): ThreadChangeSignature {
        readSignatureCount.incrementAndGet()
        val snapshot = records.toList()
        return ThreadChangeSignature(
            smsCount = snapshot.size,
            maxSmsId = snapshot.maxOfOrNull { it.providerId } ?: 0L,
            mmsCount = 0,
            maxMmsId = 0L,
            latestSmsStatusHash = snapshot.sumOf { it.providerId.toInt() },
            latestMmsStatusHash = 0,
        )
    }

    override suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String?,
    ): Int {
        markReadCount.incrementAndGet()
        if (emitSelfChangeOnMarkRead) {
            smsChanges.tryEmit(Unit)
        }
        return 1
    }

    override suspend fun markThreadAsUnread(
        threadId: Long,
        fallbackAddress: String?,
    ): Int {
        markUnreadCount.incrementAndGet()
        if (emitSelfChangeOnMarkUnread) {
            smsChanges.tryEmit(Unit)
        }
        return markUnreadReturnCount
    }

    override fun observeSmsChanges(): Flow<Unit> = smsChanges
}
