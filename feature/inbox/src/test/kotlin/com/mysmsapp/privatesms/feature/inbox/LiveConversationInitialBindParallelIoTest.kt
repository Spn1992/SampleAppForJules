package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class LiveConversationInitialBindParallelIoTest {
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
    fun `initial bind overlaps sim signature and page io and renders before slow signature finishes`() =
        runTest(testDispatcher) {
            val simGate = CompletableDeferred<Unit>()
            val sigGate = CompletableDeferred<Unit>()
            val pageGate = CompletableDeferred<Unit>()
            val inFlight = AtomicInteger(0)
            val maxOverlap = AtomicInteger(0)
            val simKey = requireNotNull(LiveConversationViewModel.threadSimMetadataKey(42L, "+919876543210"))
            db.appMetadataDao().upsertValue(key = simKey, value = "2", nowMillis = 1_000L)

            val gatedMetadataDao =
                GatedAppMetadataDao(
                    delegate = db.appMetadataDao(),
                    onGetByKeys = { keys ->
                        if (simKey in keys) {
                            awaitGateTrackingOverlap(simGate, inFlight, maxOverlap)
                        }
                    },
                )
            val gatedRepo =
                GatedTelephonyThreadRepository(
                    recordsByThreadId = mapOf(42L to listOf(samplePersonalRecord(42L, "+919876543210", "Hello"))),
                    onReadSignature = { awaitGateTrackingOverlap(sigGate, inFlight, maxOverlap) },
                    onLoadPage = { awaitGateTrackingOverlap(pageGate, inFlight, maxOverlap) },
                )
            val vm = createViewModel(telephonyRepo = gatedRepo, metadataDao = gatedMetadataDao)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            runCurrent()

            assertEquals(3, maxOverlap.get())
            assertTrue(vm.uiState.value.isInitialLoading)

            simGate.complete(Unit)
            pageGate.complete(Unit)
            runCurrent()

            assertFalse(vm.uiState.value.isInitialLoading)
            assertEquals(1, vm.uiState.value.messages.size)
            assertEquals(2, vm.uiState.value.selectedSubscriptionId)
            assertEquals(0, gatedRepo.markReadCount.get())

            sigGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, gatedRepo.markReadCount.get())
        }

    @Test
    fun `rebinding cancels all three in-flight initial bind io tasks cleanly without stale leak`() =
        runTest(testDispatcher) {
            val simGate = CompletableDeferred<Unit>()
            val sigGate = CompletableDeferred<Unit>()
            val pageGate = CompletableDeferred<Unit>()
            val cancelledTasks = AtomicInteger(0)
            val thread10SimKey = requireNotNull(LiveConversationViewModel.threadSimMetadataKey(10L, "+911111111111"))
            val thread20SimKey = requireNotNull(LiveConversationViewModel.threadSimMetadataKey(20L, "+912222222222"))
            db.appMetadataDao().upsertValue(key = thread10SimKey, value = "2", nowMillis = 1_000L)
            db.appMetadataDao().upsertValue(key = thread20SimKey, value = "1", nowMillis = 1_000L)

            val gatedMetadataDao =
                GatedAppMetadataDao(
                    delegate = db.appMetadataDao(),
                    onGetByKeys = { keys ->
                        if (thread10SimKey in keys) {
                            awaitGateCountingCancellation(simGate, cancelledTasks)
                        }
                    },
                )
            val gatedRepo =
                GatedTelephonyThreadRepository(
                    recordsByThreadId =
                        mapOf(
                            10L to listOf(samplePersonalRecord(10L, "+911111111111", "Stale thread 10")),
                            20L to listOf(samplePersonalRecord(20L, "+912222222222", "Active thread 20")),
                        ),
                    onReadSignature = { tid -> if (tid == 10L) awaitGateCountingCancellation(sigGate, cancelledTasks) },
                    onLoadPage = { tid -> if (tid == 10L) awaitGateCountingCancellation(pageGate, cancelledTasks) },
                )
            val vm = createViewModel(telephonyRepo = gatedRepo, metadataDao = gatedMetadataDao)

            vm.bindConversation(senderAddress = "+911111111111", threadId = 10L)
            runCurrent()

            vm.bindConversation(senderAddress = "+912222222222", threadId = 20L)
            advanceUntilIdle()

            assertEquals(3, cancelledTasks.get())
            assertFalse(vm.uiState.value.isInitialLoading)
            assertEquals(20L, vm.uiState.value.threadId)
            assertEquals(
                listOf("Active thread 20"),
                vm.uiState.value.messages
                    .map { it.sms.body },
            )
            assertEquals(1, vm.uiState.value.selectedSubscriptionId)
        }

    @Test
    fun `virtual time to first render and full bind is 100ms when sim signature and page each take 100ms`() =
        runTest(testDispatcher) {
            val simKey = requireNotNull(LiveConversationViewModel.threadSimMetadataKey(42L, "+919876543210"))
            db.appMetadataDao().upsertValue(key = simKey, value = "2", nowMillis = 1_000L)

            val delayedMetadataDao =
                GatedAppMetadataDao(
                    delegate = db.appMetadataDao(),
                    onGetByKeys = { keys -> if (simKey in keys) delay(100L) },
                )
            val delayedRepo =
                GatedTelephonyThreadRepository(
                    recordsByThreadId = mapOf(42L to listOf(samplePersonalRecord(42L, "+919876543210", "Fast bind"))),
                    onReadSignature = { delay(100L) },
                    onLoadPage = { delay(100L) },
                )
            val vm = createViewModel(telephonyRepo = delayedRepo, metadataDao = delayedMetadataDao)

            vm.bindConversation(senderAddress = "+919876543210", threadId = 42L)
            advanceTimeBy(99L)
            runCurrent()
            assertTrue(vm.uiState.value.isInitialLoading)
            assertEquals(0, delayedRepo.markReadCount.get())

            advanceTimeBy(1L)
            runCurrent()
            assertFalse(vm.uiState.value.isInitialLoading)
            assertEquals(1, vm.uiState.value.messages.size)
            assertEquals(2, vm.uiState.value.selectedSubscriptionId)
            assertEquals(1, delayedRepo.markReadCount.get())
        }

    @Test
    fun `isMarkedNotSpam and activeUnansweredNudge are identical regardless of restorer completion order`() =
        runTest(testDispatcher) {
            val sender = "+919876543210"
            val normalized = BlockRuleMatcher.normalizeTrustedSenderAddress(sender)
            db.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "trusted-1",
                    normalizedAddress = normalized,
                    displayAddress = sender,
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            val overdueTimestamp = System.currentTimeMillis() - (48L * 60L * 60L * 1000L)
            val record = samplePersonalRecord(42L, sender, "Can you confirm tonight?", timestampMs = overdueTimestamp)

            val stateRestorerFirst = runBindWithCompletionOrder(record = record, restorerFinishesFirst = true)
            val stateLoadFirst = runBindWithCompletionOrder(record = record, restorerFinishesFirst = false)

            assertTrue(stateRestorerFirst.isMarkedNotSpam)
            assertTrue(stateLoadFirst.isMarkedNotSpam)
            assertFalse(stateRestorerFirst.isSpamThread)
            assertFalse(stateLoadFirst.isSpamThread)
            assertNotNull(stateRestorerFirst.activeUnansweredNudge)
            assertEquals(
                stateRestorerFirst.activeUnansweredNudge?.copy(ageMillis = 0L),
                stateLoadFirst.activeUnansweredNudge?.copy(ageMillis = 0L),
            )
        }

    private suspend fun kotlinx.coroutines.test.TestScope.runBindWithCompletionOrder(
        record: ThreadSmsRecord,
        restorerFinishesFirst: Boolean,
    ): ConversationMoveUiState {
        val pageGate = CompletableDeferred<Unit>()
        val trustedGate = CompletableDeferred<Unit>()
        val repo =
            GatedTelephonyThreadRepository(
                recordsByThreadId = mapOf(record.threadId to listOf(record)),
                onLoadPage = { pageGate.await() },
            )
        val trustedDao =
            GatedTrustedSenderDao(
                delegate = db.trustedSenderDao(),
                onExists = { trustedGate.await() },
            )
        val vm = createViewModel(telephonyRepo = repo, trustedDao = trustedDao)
        vm.bindConversation(senderAddress = record.address, threadId = record.threadId)
        runCurrent()

        if (restorerFinishesFirst) {
            trustedGate.complete(Unit)
            runCurrent()
            pageGate.complete(Unit)
        } else {
            pageGate.complete(Unit)
            runCurrent()
            trustedGate.complete(Unit)
        }
        advanceUntilIdle()
        return vm.uiState.value
    }

    private fun createViewModel(
        telephonyRepo: TelephonyThreadRepository,
        metadataDao: AppMetadataDao = db.appMetadataDao(),
        trustedDao: TrustedSenderDao = db.trustedSenderDao(),
    ): LiveConversationViewModel {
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
            telephonyThreadRepository = telephonyRepo,
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            activeSimProvider = twoSimProvider(),
            appMetadataDao = metadataDao,
            trustedSenderDao = trustedDao,
            ioDispatcher = testDispatcher,
            draftSaveDebounceMs = 0L,
        )
    }
}

private suspend fun awaitGateTrackingOverlap(
    gate: CompletableDeferred<Unit>,
    inFlight: AtomicInteger,
    maxOverlap: AtomicInteger,
) {
    val active = inFlight.incrementAndGet()
    maxOverlap.accumulateAndGet(active, Math::max)
    try {
        gate.await()
    } finally {
        inFlight.decrementAndGet()
    }
}

private suspend fun awaitGateCountingCancellation(
    gate: CompletableDeferred<Unit>,
    cancelledCounter: AtomicInteger,
) {
    try {
        gate.await()
    } catch (ce: CancellationException) {
        cancelledCounter.incrementAndGet()
        throw ce
    }
}

private fun twoSimProvider(): ActiveSimProvider =
    object : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Jio", displayName = "SIM 1", isDefaultSms = true),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Airtel", displayName = "SIM 2", isDefaultSms = false),
            )

        override fun getDefaultSmsSubscriptionId(): Int = 1
    }

private fun samplePersonalRecord(
    threadId: Long,
    address: String,
    body: String,
    timestampMs: Long = 1_765_000_000_000L,
): ThreadSmsRecord =
    ThreadSmsRecord(
        providerId = threadId * 100L + 1L,
        threadId = threadId,
        address = address,
        body = body,
        timestampEpochMs = timestampMs,
        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
        subId = 1,
        isRead = false,
    )

private class GatedAppMetadataDao(
    private val delegate: AppMetadataDao,
    private val onGetByKeys: suspend (List<String>) -> Unit = {},
) : AppMetadataDao by delegate {
    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
        onGetByKeys(keys)
        return delegate.getByKeys(keys)
    }
}

private class GatedTrustedSenderDao(
    private val delegate: TrustedSenderDao,
    private val onExists: suspend (String) -> Unit = {},
) : TrustedSenderDao by delegate {
    override suspend fun existsByNormalizedAddress(normalizedAddress: String): Boolean {
        onExists(normalizedAddress)
        return delegate.existsByNormalizedAddress(normalizedAddress)
    }
}

private class GatedTelephonyThreadRepository(
    private val recordsByThreadId: Map<Long, List<ThreadSmsRecord>>,
    private val onReadSignature: suspend (Long) -> Unit = {},
    private val onLoadPage: suspend (Long) -> Unit = {},
) : TelephonyThreadRepository {
    val markReadCount = AtomicInteger(0)

    override suspend fun resolveThreadId(address: String): Long? =
        recordsByThreadId.entries
            .firstOrNull { (_, recs) -> recs.any { it.address == address } }
            ?.key

    override suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): List<ThreadSmsRecord> = recordsByThreadId[threadId].orEmpty()

    override suspend fun loadMessagesPageForThread(
        threadId: Long,
        fallbackAddress: String?,
        beforeTimestampEpochMs: Long?,
        pageSize: Int,
        beforeCursor: ThreadMessageCursor?,
    ): ThreadMessagePage {
        onLoadPage(threadId)
        val records = recordsByThreadId[threadId].orEmpty()
        return ThreadMessagePage(records = records, hasMoreOlder = false)
    }

    override suspend fun readThreadSignature(
        threadId: Long,
        fallbackAddress: String?,
    ): ThreadChangeSignature? {
        onReadSignature(threadId)
        val records = recordsByThreadId[threadId].orEmpty()
        return ThreadChangeSignature(
            smsCount = records.size,
            maxSmsId = records.maxOfOrNull { it.providerId } ?: 0L,
            mmsCount = 0,
            maxMmsId = 0L,
            latestSmsStatusHash = 0,
            latestMmsStatusHash = 0,
        )
    }

    override suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String?,
    ): Int {
        markReadCount.incrementAndGet()
        return 1
    }
}
