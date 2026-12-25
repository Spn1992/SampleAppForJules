package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureMapper
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
class LiveConversationThreadHydrationParallelIoTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        SharedPreferencesOutboundSmsTrackerStore(context).clearAll()
    }

    @After
    fun tearDown() {
        SharedPreferencesOutboundSmsTrackerStore(context).clearAll()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `applyLoadedThreadRecords overlaps all four hydration stages and emits one hydrated state`() =
        runTest(testDispatcher) {
            val gates = ThreadHydrationStageForTest.entries.associateWith { CompletableDeferred<Unit>() }
            val inFlight = AtomicInteger(0)
            val maxOverlap = AtomicInteger(0)
            val carrierCalls = AtomicInteger(0)
            val failedRecord = sampleFailedSmsRecord(threadId = 42L, providerId = 4201L, address = "+14155550101")
            seedRecordedFailure(context, failedRecord)
            val vm =
                createViewModel(
                    recordsByThreadId = mapOf(42L to listOf(failedRecord)),
                    participantsByThreadId = mapOf(42L to listOf("+14155550101", "+14155550102")),
                    contactsByAddress =
                        mapOf(
                            "+14155550101" to ContactSummary(displayName = "Alice", phoneNumber = "+14155550101"),
                            "+14155550102" to ContactSummary(displayName = "Bob", phoneNumber = "+14155550102"),
                        ),
                    carrierConfigResolver =
                        countingCarrierResolver(carrierCalls) { subId ->
                            MmsCarrierConfig(subscriptionId = subId, groupMmsEnabled = false)
                        },
                )
            vm.onThreadHydrationStageForTest = { stage ->
                awaitHydrationGateTrackingOverlap(gates.getValue(stage), inFlight, maxOverlap)
            }

            vm.bindConversation(senderAddress = "+14155550101", threadId = 42L)
            runCurrent()

            assertEquals(4, maxOverlap.get())
            assertTrue(vm.uiState.value.isInitialLoading)
            val carrierCallsBeforeRelease = carrierCalls.get()

            gates.values.forEach { it.complete(Unit) }
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.isInitialLoading)
            assertEquals("Alice", state.contactDisplayName)
            assertEquals(1, state.messages.size)
            assertTrue(state.isGroupMmsThread)
            assertEquals(2, state.groupParticipants.size)
            assertFalse(state.isGroupMmsSupportedByCarrier)
            assertEquals(carrierCallsBeforeRelease + 1, carrierCalls.get())
            assertEquals(
                SmsSendFailureReason.NO_SERVICE,
                state.outboundMetaByMessageId[failedRecord.stableMessageId]?.smsFailureDetails?.reason,
            )
        }

    @Test
    fun `one to one thread skips carrier group mms config lookup while running all four stages`() =
        runTest(testDispatcher) {
            val carrierCalls = AtomicInteger(0)
            val groupGate = CompletableDeferred<Unit>()
            val record = sampleInboundRecord(threadId = 55L, providerId = 5501L, address = "+14155550199", body = "Hi")
            val vm =
                createViewModel(
                    recordsByThreadId = mapOf(55L to listOf(record)),
                    participantsByThreadId = mapOf(55L to listOf("+14155550199")),
                    contactsByAddress =
                        mapOf("+14155550199" to ContactSummary(displayName = "Cara", phoneNumber = "+14155550199")),
                    carrierConfigResolver =
                        countingCarrierResolver(carrierCalls) { subId ->
                            MmsCarrierConfig(subscriptionId = subId, groupMmsEnabled = false)
                        },
                )
            vm.onThreadHydrationStageForTest = { stage ->
                if (stage == ThreadHydrationStageForTest.GROUP_MMS_RESOLUTION) {
                    groupGate.await()
                }
            }

            vm.bindConversation(senderAddress = "+14155550199", threadId = 55L)
            runCurrent()
            val carrierCallsBeforeGroupStage = carrierCalls.get()

            groupGate.complete(Unit)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.isGroupMmsThread)
            assertTrue(state.isGroupMmsSupportedByCarrier)
            assertEquals(carrierCallsBeforeGroupStage, carrierCalls.get())
            assertEquals("Cara", state.contactDisplayName)
        }

    @Test
    fun `virtual time to complete four 100ms hydration stages is 100ms instead of 400ms`() =
        runTest(testDispatcher) {
            val failedRecord = sampleFailedSmsRecord(threadId = 77L, providerId = 7701L, address = "+14155550101")
            seedRecordedFailure(context, failedRecord)
            val vm =
                createViewModel(
                    recordsByThreadId = mapOf(77L to listOf(failedRecord)),
                    participantsByThreadId = mapOf(77L to listOf("+14155550101", "+14155550102")),
                    contactsByAddress =
                        mapOf("+14155550101" to ContactSummary(displayName = "Alice", phoneNumber = "+14155550101")),
                )
            vm.onThreadHydrationStageForTest = { delay(100L) }

            vm.bindConversation(senderAddress = "+14155550101", threadId = 77L)
            advanceTimeBy(99L)
            runCurrent()
            assertTrue(vm.uiState.value.isInitialLoading)
            assertTrue(
                vm.uiState.value.messages
                    .isEmpty(),
            )

            advanceTimeBy(1L)
            runCurrent()
            val state = vm.uiState.value
            assertFalse(state.isInitialLoading)
            assertEquals("Alice", state.contactDisplayName)
            assertEquals(1, state.messages.size)
            assertTrue(state.isGroupMmsThread)
            assertEquals(
                SmsSendFailureReason.NO_SERVICE,
                state.outboundMetaByMessageId[failedRecord.stableMessageId]?.smsFailureDetails?.reason,
            )
        }

    @Test
    fun `rebinding mid hydration cancels all four in flight branches and blocks stale state updates`() =
        runTest(testDispatcher) {
            val gates = ThreadHydrationStageForTest.entries.associateWith { CompletableDeferred<Unit>() }
            val cancelledTasks = AtomicInteger(0)
            val staleRecord = sampleInboundRecord(threadId = 10L, providerId = 1001L, address = "+14155550110", body = "Stale 10")
            val activeRecord = sampleInboundRecord(threadId = 20L, providerId = 2001L, address = "+14155550120", body = "Active 20")
            val vm =
                createViewModel(
                    recordsByThreadId = mapOf(10L to listOf(staleRecord), 20L to listOf(activeRecord)),
                    participantsByThreadId =
                        mapOf(
                            10L to listOf("+14155550110", "+14155550111"),
                            20L to listOf("+14155550120"),
                        ),
                    contactsByAddress =
                        mapOf(
                            "+14155550110" to ContactSummary(displayName = "Stale Contact", phoneNumber = "+14155550110"),
                            "+14155550120" to ContactSummary(displayName = "Active Contact", phoneNumber = "+14155550120"),
                        ),
                )
            var shouldGate = true
            vm.onThreadHydrationStageForTest = { stage ->
                if (shouldGate) {
                    awaitHydrationGateCountingCancellation(gates.getValue(stage), cancelledTasks)
                }
            }

            vm.bindConversation(senderAddress = "+14155550110", threadId = 10L)
            runCurrent()

            shouldGate = false
            vm.bindConversation(senderAddress = "+14155550120", threadId = 20L)
            advanceUntilIdle()

            assertEquals(4, cancelledTasks.get())
            val state = vm.uiState.value
            assertFalse(state.isInitialLoading)
            assertEquals(20L, state.threadId)
            assertEquals("Active Contact", state.contactDisplayName)
            assertEquals(listOf("Active 20"), state.messages.map { it.sms.body })
            assertFalse(state.isGroupMmsThread)
            assertTrue(state.groupParticipants.isEmpty())
        }

    @Test
    fun `early null from evaluateThreadRecordsDelta cancels remaining sibling branches immediately`() =
        runTest(testDispatcher) {
            val gates = ThreadHydrationStageForTest.entries.associateWith { CompletableDeferred<Unit>() }
            val cancelledSiblings = AtomicInteger(0)
            val activeRecord = sampleInboundRecord(threadId = 30L, providerId = 3001L, address = "+14155550130", body = "Current 30")
            val staleRecord = sampleInboundRecord(threadId = 31L, providerId = 3101L, address = "+14155550131", body = "Stale 31")
            val vm =
                createViewModel(
                    recordsByThreadId = mapOf(30L to listOf(activeRecord), 31L to listOf(staleRecord)),
                    participantsByThreadId = mapOf(30L to listOf("+14155550130"), 31L to listOf("+14155550131", "+14155550132")),
                    contactsByAddress =
                        mapOf("+14155550130" to ContactSummary(displayName = "Current Contact", phoneNumber = "+14155550130")),
                )

            vm.bindConversation(senderAddress = "+14155550130", threadId = 30L)
            advanceUntilIdle()

            vm.onThreadHydrationStageForTest = { stage ->
                if (stage == ThreadHydrationStageForTest.MESSAGE_DELTA_EVALUATION) {
                    gates.getValue(stage).await()
                } else {
                    awaitHydrationGateCountingCancellation(gates.getValue(stage), cancelledSiblings)
                }
            }
            val directHydrationJob =
                launch {
                    vm.applyLoadedThreadRecords(
                        threadRecords = listOf(staleRecord),
                        senderAddress = "+14155550131",
                        hasMoreOlder = false,
                        isLoadingOlder = false,
                    )
                }
            runCurrent()

            vm.onThreadHydrationStageForTest = null
            vm.bindConversation(senderAddress = "+14155550130", threadId = 30L)
            gates.getValue(ThreadHydrationStageForTest.MESSAGE_DELTA_EVALUATION).complete(Unit)
            advanceUntilIdle()

            assertTrue(directHydrationJob.isCompleted)
            assertEquals(3, cancelledSiblings.get())
            assertEquals(
                listOf("Current 30"),
                vm.uiState.value.messages
                    .map { it.sms.body },
            )
            assertEquals("Current Contact", vm.uiState.value.contactDisplayName)
            assertFalse(vm.uiState.value.isGroupMmsThread)
        }

    private fun createViewModel(
        recordsByThreadId: Map<Long, List<ThreadSmsRecord>>,
        participantsByThreadId: Map<Long, List<String>>,
        contactsByAddress: Map<String, ContactSummary>,
        carrierConfigResolver: MmsCarrierConfigResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(subscriptionId = subscriptionId, groupMmsEnabled = true)
            },
    ): LiveConversationViewModel {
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
            telephonyThreadRepository =
                HydrationFakeTelephonyThreadRepository(
                    recordsByThreadId = recordsByThreadId,
                    participantsByThreadId = participantsByThreadId,
                ),
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            activeSimProvider = hydrationSimProvider(),
            mmsCarrierConfigResolver = carrierConfigResolver,
            contactsResolver = MapContactsResolver(contactsByAddress),
            ioDispatcher = testDispatcher,
            draftSaveDebounceMs = 0L,
        )
    }
}

private fun seedRecordedFailure(
    context: Context,
    failedRecord: ThreadSmsRecord,
) {
    SharedPreferencesOutboundSmsTrackerStore(context).saveSendFailure(
        trackerKey = failedRecord.providerUri.toString(),
        details = SmsSendFailureMapper.fromSmsManagerResult(SmsManager.RESULT_ERROR_NO_SERVICE),
    )
}

private fun countingCarrierResolver(
    counter: AtomicInteger,
    delegate: (Int) -> MmsCarrierConfig,
): MmsCarrierConfigResolver =
    object : MmsCarrierConfigResolver {
        override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig {
            counter.incrementAndGet()
            return delegate(subscriptionId)
        }
    }

private suspend fun awaitHydrationGateTrackingOverlap(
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

private suspend fun awaitHydrationGateCountingCancellation(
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

private fun hydrationSimProvider(): ActiveSimProvider =
    object : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Carrier A", displayName = "SIM 1", isDefaultSms = true),
            )

        override fun getDefaultSmsSubscriptionId(): Int = 1
    }

private fun sampleInboundRecord(
    threadId: Long,
    providerId: Long,
    address: String,
    body: String,
): ThreadSmsRecord =
    ThreadSmsRecord(
        providerId = providerId,
        threadId = threadId,
        address = address,
        body = body,
        timestampEpochMs = 1_765_000_000_000L,
        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
        subId = 1,
        isRead = false,
    )

private fun sampleFailedSmsRecord(
    threadId: Long,
    providerId: Long,
    address: String,
): ThreadSmsRecord =
    ThreadSmsRecord(
        providerId = providerId,
        threadId = threadId,
        address = address,
        body = "Failed outbound SMS",
        timestampEpochMs = 1_765_000_000_000L,
        smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
        subId = 1,
        isRead = true,
    )

private class MapContactsResolver(
    private val contactsByAddress: Map<String, ContactSummary>,
) : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean = true

    override fun lookupByPhoneNumber(address: String): ContactSummary? = contactsByAddress[address]

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}

private class HydrationFakeTelephonyThreadRepository(
    private val recordsByThreadId: Map<Long, List<ThreadSmsRecord>>,
    private val participantsByThreadId: Map<Long, List<String>>,
) : TelephonyThreadRepository {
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
    ): ThreadMessagePage =
        ThreadMessagePage(
            records = recordsByThreadId[threadId].orEmpty(),
            hasMoreOlder = false,
        )

    override suspend fun loadThreadParticipants(threadId: Long): List<String> = participantsByThreadId[threadId].orEmpty()

    override suspend fun readThreadSignature(
        threadId: Long,
        fallbackAddress: String?,
    ): ThreadChangeSignature {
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
    ): Int = 1
}
