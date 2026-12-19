package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ScheduledMessageLedgerAtomicClaimTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var dao: ScheduledMessageLedgerDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        dao = db.scheduledMessageLedgerDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun markPartsDispatchedBeforeSend_claimsScheduledQueuedOnceAndRejectsSecondAttempt() =
        runTest {
            val uuid = "11111111-1111-4111-8111-111111111111"
            seedScheduledMessage(
                scheduleUuid = uuid,
                messageState = ScheduledMessageState.SCHEDULED,
                partStates = listOf(ScheduledMessagePartState.QUEUED, ScheduledMessagePartState.QUEUED),
            )

            val firstClaim =
                dao.markPartsDispatchedBeforeSend(
                    scheduleUuid = uuid,
                    partIndices = listOf(0, 1),
                    expectedMessageState = ScheduledMessageState.SCHEDULED.name,
                    expectedPartState = ScheduledMessagePartState.QUEUED.name,
                    dispatchedAtEpochMillis = 2_000L,
                )
            val secondClaim =
                dao.markPartsDispatchedBeforeSend(
                    scheduleUuid = uuid,
                    partIndices = listOf(0, 1),
                    expectedMessageState = ScheduledMessageState.SCHEDULED.name,
                    expectedPartState = ScheduledMessagePartState.QUEUED.name,
                    dispatchedAtEpochMillis = 3_000L,
                )

            assertTrue("First atomic claim must succeed", firstClaim)
            assertFalse("Second claim on already-SENDING message must be rejected", secondClaim)

            val after = dao.getWithParts(uuid)!!
            assertEquals(ScheduledMessageState.SENDING.name, after.message.state)
            assertEquals(1, after.message.attemptCount)
            assertEquals(2_000L, after.message.updatedAtEpochMillis)
            assertTrue(after.orderedParts.all { it.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name })
            assertTrue(after.orderedParts.all { it.attemptCount == 1 })
        }

    @Test
    fun markPartsDispatchedBeforeSend_concurrentClaimsAllowExactlyOneWinner() =
        runBlocking {
            val uuid = "22222222-2222-4222-8222-222222222222"
            seedScheduledMessage(
                scheduleUuid = uuid,
                messageState = ScheduledMessageState.SCHEDULED,
                partStates = listOf(ScheduledMessagePartState.QUEUED),
            )

            val results =
                (1..6)
                    .map { idx ->
                        async(Dispatchers.IO) {
                            dao.markPartsDispatchedBeforeSend(
                                scheduleUuid = uuid,
                                partIndices = listOf(0),
                                expectedMessageState = ScheduledMessageState.SCHEDULED.name,
                                expectedPartState = ScheduledMessagePartState.QUEUED.name,
                                dispatchedAtEpochMillis = 5_000L + idx,
                            )
                        }
                    }.awaitAll()

            assertEquals("Exactly one concurrent caller must win the atomic claim", 1, results.count { it })
            val after = dao.getWithParts(uuid)!!
            assertEquals(ScheduledMessageState.SENDING.name, after.message.state)
            assertEquals(1, after.message.attemptCount)
            assertEquals(1, after.orderedParts.single().attemptCount)
        }

    @Test
    fun markPartsDispatchedBeforeSend_multipartRetryClaimsOnlyFailedPartsAndPreservesSentParts() =
        runTest {
            val uuid = "33333333-3333-4333-8333-333333333333"
            seedScheduledMessage(
                scheduleUuid = uuid,
                messageState = ScheduledMessageState.NEEDS_ATTENTION,
                partStates =
                    listOf(
                        ScheduledMessagePartState.SENT,
                        ScheduledMessagePartState.FAILED,
                        ScheduledMessagePartState.DISPATCHED_TO_RADIO,
                    ),
            )

            // Trying to claim SENT part 0 alongside FAILED part 1 must fail without mutating DB
            val wrongPartsClaim =
                dao.markPartsDispatchedBeforeSend(
                    scheduleUuid = uuid,
                    partIndices = listOf(0, 1),
                    expectedMessageState = ScheduledMessageState.NEEDS_ATTENTION.name,
                    expectedPartState = ScheduledMessagePartState.FAILED.name,
                    dispatchedAtEpochMillis = 4_000L,
                )
            assertFalse(wrongPartsClaim)
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, dao.getWithParts(uuid)!!.message.state)

            // Claiming only FAILED part 1 succeeds once and leaves part 0 SENT and part 2 DISPATCHED_TO_RADIO untouched
            val retryClaim =
                dao.markPartsDispatchedBeforeSend(
                    scheduleUuid = uuid,
                    partIndices = listOf(1),
                    expectedMessageState = ScheduledMessageState.NEEDS_ATTENTION.name,
                    expectedPartState = ScheduledMessagePartState.FAILED.name,
                    dispatchedAtEpochMillis = 4_500L,
                )
            assertTrue(retryClaim)

            // Second retry claim for part 1 is rejected
            val duplicateRetryClaim =
                dao.markPartsDispatchedBeforeSend(
                    scheduleUuid = uuid,
                    partIndices = listOf(1),
                    expectedMessageState = ScheduledMessageState.SENDING.name,
                    expectedPartState = ScheduledMessagePartState.FAILED.name,
                    dispatchedAtEpochMillis = 4_600L,
                )
            assertFalse(duplicateRetryClaim)

            val after = dao.getWithParts(uuid)!!
            assertEquals(ScheduledMessageState.SENDING.name, after.message.state)
            assertEquals(ScheduledMessagePartState.SENT.name, after.orderedParts[0].state)
            assertEquals(0, after.orderedParts[0].attemptCount)
            assertEquals(ScheduledMessagePartState.DISPATCHED_TO_RADIO.name, after.orderedParts[1].state)
            assertEquals(1, after.orderedParts[1].attemptCount)
            assertEquals(ScheduledMessagePartState.DISPATCHED_TO_RADIO.name, after.orderedParts[2].state)
            assertEquals(0, after.orderedParts[2].attemptCount)
        }

    @Test
    fun conditionalUpdateQueries_returnZeroWhenExpectedStateDoesNotMatch() =
        runTest {
            val uuid = "44444444-4444-4444-8444-444444444444"
            seedScheduledMessage(
                scheduleUuid = uuid,
                messageState = ScheduledMessageState.SENDING,
                partStates = listOf(ScheduledMessagePartState.SENT),
            )

            val messageRows =
                dao.updateMessageStateAndAttempts(
                    scheduleUuid = uuid,
                    expectedState = ScheduledMessageState.SCHEDULED.name,
                    state = ScheduledMessageState.SENDING.name,
                    attemptCount = 9,
                    updatedAtEpochMillis = 9_000L,
                )
            val partRows =
                dao.markPartsDispatchedToRadio(
                    scheduleUuid = uuid,
                    partIndices = listOf(0),
                    expectedPartState = ScheduledMessagePartState.QUEUED.name,
                    dispatchedAtEpochMillis = 9_000L,
                )

            assertEquals(0, messageRows)
            assertEquals(0, partRows)
            val after = dao.getWithParts(uuid)!!
            assertEquals(0, after.message.attemptCount)
            assertEquals(ScheduledMessagePartState.SENT.name, after.orderedParts.single().state)
        }

    private suspend fun seedScheduledMessage(
        scheduleUuid: String,
        messageState: ScheduledMessageState,
        partStates: List<ScheduledMessagePartState>,
    ) {
        val message =
            ScheduledMessageEntity(
                scheduleUuid = scheduleUuid,
                conversationId = 101L,
                recipientAddress = "+919876543210",
                recipientDisplayName = "Test Recipient",
                bodyText = "Scheduled message body",
                scheduledForEpochMillis = 1_500L,
                subId = null,
                state = messageState.name,
                exactAlarmGranted = true,
                attemptCount = 0,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            )
        val parts =
            partStates.mapIndexed { index, partState ->
                ScheduledMessagePartEntity(
                    scheduleUuid = scheduleUuid,
                    partIndex = index,
                    totalParts = partStates.size,
                    charStartOffset = 0,
                    charEndOffset = message.bodyText.length,
                    state = partState.name,
                    requestCode = 1000 + index,
                    attemptCount = 0,
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                )
            }
        dao.insertScheduledMessageWithParts(message, parts)
    }
}
