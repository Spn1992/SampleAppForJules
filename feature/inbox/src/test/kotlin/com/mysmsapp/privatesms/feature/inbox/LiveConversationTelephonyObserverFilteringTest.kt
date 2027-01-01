package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.telephony.ParsedTelephonyChangeUri
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyChangeBatch
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.TelephonyUriProtocol
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.parseTelephonyChangeUri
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
class LiveConversationTelephonyObserverFilteringTest {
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
    fun `unrelated thread and message URI batches skip readThreadSignature for open conversation`() =
        runTest(testDispatcher) {
            val repo =
                BatchFilteringFakeTelephonyRepo(
                    openThreadId = 42L,
                    initialRecords = listOf(sampleRecord(id = 1L, threadId = 42L, body = "Hello")),
                    smsThreadById = mapOf(1L to 42L, 501L to 99L),
                    mmsThreadById = mapOf(601L to 99L),
                )
            val vm = createViewModel(repo)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L, allowMarkAsRead = false)
            advanceUntilIdle()
            val baselineSignatureCalls = repo.readSignatureCount.get()
            val baselinePageLoads = repo.pageLoadCount.get()

            // Unrelated single-row SMS, MMS, and thread-scoped notifications must not trigger readThreadSignature
            repo.telephonyChanges.tryEmit(TelephonyChangeBatch.Targeted(listOf("content://sms/501")))
            repo.telephonyChanges.tryEmit(TelephonyChangeBatch.Targeted(listOf("content://mms/601")))
            repo.telephonyChanges.tryEmit(TelephonyChangeBatch.Targeted(listOf("content://sms/conversations/99")))
            advanceUntilIdle()

            assertEquals(baselineSignatureCalls, repo.readSignatureCount.get())
            assertEquals(baselinePageLoads, repo.pageLoadCount.get())
        }

    @Test
    fun `matching thread or message URI and coarse URI batches trigger readThreadSignature and reload`() =
        runTest(testDispatcher) {
            val repo =
                BatchFilteringFakeTelephonyRepo(
                    openThreadId = 42L,
                    initialRecords = listOf(sampleRecord(id = 1L, threadId = 42L, body = "Initial")),
                    smsThreadById = mapOf(1L to 42L, 502L to 42L, 503L to 42L),
                )
            val vm = createViewModel(repo)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L, allowMarkAsRead = false)
            advanceUntilIdle()
            val baselineSignatureCalls = repo.readSignatureCount.get()

            // 1. Matching single-row message URI triggers signature check and reload
            repo.records += sampleRecord(id = 502L, threadId = 42L, body = "Reply 1", timestampMs = 1_750_000_005_000L)
            repo.telephonyChanges.tryEmit(TelephonyChangeBatch.Targeted(listOf("content://sms/502")))
            advanceUntilIdle()

            assertEquals(baselineSignatureCalls + 1, repo.readSignatureCount.get())
            assertEquals(
                listOf("Initial", "Reply 1"),
                vm.uiState.value.messages
                    .map { it.sms.body },
            )

            // 2. Coarse/null notification still triggers signature check and reload
            repo.records += sampleRecord(id = 503L, threadId = 42L, body = "Reply 2", timestampMs = 1_750_000_010_000L)
            repo.telephonyChanges.tryEmit(TelephonyChangeBatch.Coarse)
            advanceUntilIdle()

            assertEquals(baselineSignatureCalls + 2, repo.readSignatureCount.get())
            assertEquals(
                listOf("Initial", "Reply 1", "Reply 2"),
                vm.uiState.value.messages
                    .map { it.sms.body },
            )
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
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return LiveConversationViewModel(
            scopedInboxRepository = scopedRepo,
            offlinePassbookRepository = passbookRepo,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            appMetadataDao = db.appMetadataDao(),
            trustedSenderDao = db.trustedSenderDao(),
            blockRuleDao = db.blockRuleDao(),
            smsRoleController = roleController,
            ioDispatcher = testDispatcher,
            draftSaveDebounceMs = 0L,
        )
    }

    private fun sampleRecord(
        id: Long,
        threadId: Long,
        body: String,
        timestampMs: Long = 1_750_000_000_000L,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = id,
            threadId = threadId,
            address = "+919876543210",
            body = body,
            timestampEpochMs = timestampMs,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
        )
}

private class BatchFilteringFakeTelephonyRepo(
    private val openThreadId: Long,
    initialRecords: List<ThreadSmsRecord>,
    private val smsThreadById: Map<Long, Long> = emptyMap(),
    private val mmsThreadById: Map<Long, Long> = emptyMap(),
) : TelephonyThreadRepository {
    val records = CopyOnWriteArrayList(initialRecords)
    val telephonyChanges = MutableSharedFlow<TelephonyChangeBatch>(extraBufferCapacity = 8)
    val readSignatureCount = AtomicInteger(0)
    val pageLoadCount = AtomicInteger(0)

    override suspend fun resolveThreadId(address: String): Long = openThreadId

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
    ): Int = 0

    override fun observeTelephonyChanges(): Flow<TelephonyChangeBatch> = telephonyChanges

    override suspend fun isChangeBatchRelevantToThread(
        batch: TelephonyChangeBatch,
        threadId: Long,
        loadedSmsIds: Set<Long>,
        loadedMmsIds: Set<Long>,
    ): Boolean {
        if (batch !is TelephonyChangeBatch.Targeted) return true
        if (threadId <= 0L) return true
        return batch.uris.any { rawUri ->
            when (val parsed = parseTelephonyChangeUri(rawUri)) {
                ParsedTelephonyChangeUri.Coarse -> true
                is ParsedTelephonyChangeUri.ThreadScoped -> parsed.threadId == threadId
                is ParsedTelephonyChangeUri.SingleMessage -> {
                    when (parsed.protocol) {
                        TelephonyUriProtocol.SMS ->
                            parsed.providerId in loadedSmsIds ||
                                (smsThreadById[parsed.providerId]?.let { it == threadId } ?: true)
                        TelephonyUriProtocol.MMS ->
                            parsed.providerId in loadedMmsIds ||
                                (mmsThreadById[parsed.providerId]?.let { it == threadId } ?: true)
                    }
                }
            }
        }
    }
}
