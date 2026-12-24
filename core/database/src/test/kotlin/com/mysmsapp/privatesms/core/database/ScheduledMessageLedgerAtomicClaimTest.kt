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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun promoteScheduledSmsToMmsBeforeSend_atomicallyPromotesMultiPartSmsAndRejectsSecondClaim() =
        runTest {
            val uuid = "55555555-5555-4555-8555-555555555555"
            seedScheduledMessage(
                scheduleUuid = uuid,
                messageState = ScheduledMessageState.SCHEDULED,
                partStates =
                    listOf(
                        ScheduledMessagePartState.QUEUED,
                        ScheduledMessagePartState.QUEUED,
                        ScheduledMessagePartState.QUEUED,
                    ),
            )

            val promoted =
                dao.promoteScheduledSmsToMmsBeforeSend(
                    scheduleUuid = uuid,
                    requestCode = 4242,
                    dispatchedAtEpochMillis = 6_000L,
                )
            assertNotNull("First atomic promotion must succeed", promoted)
            val secondPromotion =
                dao.promoteScheduledSmsToMmsBeforeSend(
                    scheduleUuid = uuid,
                    requestCode = 4242,
                    dispatchedAtEpochMillis = 6_500L,
                )
            assertNull("Second promotion on already-SENDING message must be rejected", secondPromotion)

            val persisted = dao.getWithParts(uuid)!!
            assertTrue(persisted.message.isMms)
            assertEquals(ScheduledMessageState.SENDING.name, persisted.message.state)
            assertEquals(1, persisted.message.attemptCount)
            assertEquals(6_000L, persisted.message.updatedAtEpochMillis)
            assertEquals(1, persisted.orderedParts.size)
            val part = persisted.orderedParts.single()
            assertEquals(0, part.partIndex)
            assertEquals(1, part.totalParts)
            assertEquals(0, part.charStartOffset)
            assertEquals(persisted.message.bodyText.length, part.charEndOffset)
            assertEquals(ScheduledMessagePartState.DISPATCHED_TO_RADIO.name, part.state)
            assertEquals(4242, part.requestCode)
            assertEquals(1, part.attemptCount)
            assertEquals(6_000L, part.dispatchedAtEpochMillis)
        }

    @Test
    fun promoteScheduledSmsToMmsBeforeSend_rejectsWhenAnyPartIsNotQueued() =
        runTest {
            val uuid = "66666666-6666-4666-8666-666666666666"
            seedScheduledMessage(
                scheduleUuid = uuid,
                messageState = ScheduledMessageState.SCHEDULED,
                partStates = listOf(ScheduledMessagePartState.QUEUED, ScheduledMessagePartState.SENT),
            )

            val promoted =
                dao.promoteScheduledSmsToMmsBeforeSend(
                    scheduleUuid = uuid,
                    requestCode = 4343,
                    dispatchedAtEpochMillis = 7_000L,
                )
            assertNull(promoted)

            val persisted = dao.getWithParts(uuid)!!
            assertFalse(persisted.message.isMms)
            assertEquals(ScheduledMessageState.SCHEDULED.name, persisted.message.state)
            assertEquals(2, persisted.orderedParts.size)
        }

    @Test
    fun promoteScheduledSmsToMmsBeforeSend_promotesNeverDispatchedFailedMessageAndRejectsSecondClaim() =
        runTest {
            val uuid = "6a6a6a6a-6a6a-4a6a-8a6a-6a6a6a6a6a6a"
            seedScheduledMessage(
                scheduleUuid = uuid,
                messageState = ScheduledMessageState.FAILED,
                partStates =
                    listOf(
                        ScheduledMessagePartState.FAILED,
                        ScheduledMessagePartState.FAILED,
                        ScheduledMessagePartState.FAILED,
                    ),
            )

            val promoted =
                dao.promoteScheduledSmsToMmsBeforeSend(
                    scheduleUuid = uuid,
                    requestCode = 4444,
                    dispatchedAtEpochMillis = 7_500L,
                )
            assertNotNull("Never-dispatched FAILED message must promote atomically", promoted)
            val secondPromotion =
                dao.promoteScheduledSmsToMmsBeforeSend(
                    scheduleUuid = uuid,
                    requestCode = 4444,
                    dispatchedAtEpochMillis = 7_600L,
                )
            assertNull("Second promotion on already-SENDING message must be rejected", secondPromotion)

            val persisted = dao.getWithParts(uuid)!!
            assertTrue(persisted.message.isMms)
            assertEquals(ScheduledMessageState.SENDING.name, persisted.message.state)
            assertEquals(1, persisted.message.attemptCount)
            assertEquals(7_500L, persisted.message.updatedAtEpochMillis)
            assertEquals(1, persisted.orderedParts.size)
            val part = persisted.orderedParts.single()
            assertEquals(0, part.partIndex)
            assertEquals(1, part.totalParts)
            assertEquals(ScheduledMessagePartState.DISPATCHED_TO_RADIO.name, part.state)
            assertEquals(4444, part.requestCode)
            assertEquals(1, part.attemptCount)
            assertEquals(7_500L, part.dispatchedAtEpochMillis)
        }

    @Test
    fun promoteScheduledSmsToMmsBeforeSend_rejectsDispatchedPartiallySentOrAlreadyMmsFailedRows() =
        runTest {
            val cases =
                listOf(
                    "6b6b6b6b-6b6b-4b6b-8b6b-6b6b6b6b6b6b" to
                        SeedOptions(
                            messageState = ScheduledMessageState.FAILED,
                            partStates = listOf(ScheduledMessagePartState.FAILED, ScheduledMessagePartState.FAILED),
                            messageAttemptCount = 1,
                        ),
                    "6c6c6c6c-6c6c-4c6c-8c6c-6c6c6c6c6c6c" to
                        SeedOptions(
                            messageState = ScheduledMessageState.FAILED,
                            partStates = listOf(ScheduledMessagePartState.FAILED, ScheduledMessagePartState.FAILED),
                            partAttemptCount = 1,
                        ),
                    "6d6d6d6d-6d6d-4d6d-8d6d-6d6d6d6d6d6d" to
                        SeedOptions(
                            messageState = ScheduledMessageState.FAILED,
                            partStates = listOf(ScheduledMessagePartState.FAILED, ScheduledMessagePartState.FAILED),
                            dispatchedAtEpochMillis = 5_000L,
                        ),
                    "6e6e6e6e-6e6e-4e6e-8e6e-6e6e6e6e6e6e" to
                        SeedOptions(
                            messageState = ScheduledMessageState.NEEDS_ATTENTION,
                            partStates = listOf(ScheduledMessagePartState.SENT, ScheduledMessagePartState.FAILED),
                        ),
                    "6f6f6f6f-6f6f-4f6f-8f6f-6f6f6f6f6f6f" to
                        SeedOptions(
                            messageState = ScheduledMessageState.FAILED,
                            partStates = listOf(ScheduledMessagePartState.FAILED),
                            isMms = true,
                        ),
                )

            cases.forEach { (uuid, options) ->
                seedScheduledMessage(scheduleUuid = uuid, options = options)
                val promoted =
                    dao.promoteScheduledSmsToMmsBeforeSend(
                        scheduleUuid = uuid,
                        requestCode = 4545,
                        dispatchedAtEpochMillis = 7_700L,
                    )
                assertNull("Expected promotion to be rejected for $uuid", promoted)
                val persisted = dao.getWithParts(uuid)!!
                assertEquals(options.isMms, persisted.message.isMms)
                assertEquals(options.messageState.name, persisted.message.state)
                assertEquals(options.partStates.size, persisted.orderedParts.size)
            }
        }

    @Test
    fun updateAllPartsRadioOutcome_updatesEveryPartOfTargetScheduleOnly() =
        runTest {
            val targetUuid = "77777777-7777-4777-8777-777777777777"
            val otherUuid = "88888888-8888-4888-8888-888888888888"
            seedScheduledMessage(
                scheduleUuid = targetUuid,
                messageState = ScheduledMessageState.SENDING,
                partStates =
                    listOf(
                        ScheduledMessagePartState.DISPATCHED_TO_RADIO,
                        ScheduledMessagePartState.DISPATCHED_TO_RADIO,
                        ScheduledMessagePartState.DISPATCHED_TO_RADIO,
                    ),
            )
            seedScheduledMessage(
                scheduleUuid = otherUuid,
                messageState = ScheduledMessageState.SENDING,
                partStates = listOf(ScheduledMessagePartState.DISPATCHED_TO_RADIO),
            )

            val updatedCount =
                dao.updateAllPartsRadioOutcome(
                    scheduleUuid = targetUuid,
                    state = ScheduledMessagePartState.FAILED.name,
                    completedAtEpochMillis = 8_000L,
                    radioResultCode = 1,
                    failureReason = "Carrier failure",
                )
            assertEquals(3, updatedCount)

            val targetAfter = dao.getWithParts(targetUuid)!!
            assertTrue(targetAfter.orderedParts.all { it.state == ScheduledMessagePartState.FAILED.name })
            assertTrue(targetAfter.orderedParts.all { it.failureReason == "Carrier failure" })
            val otherAfter = dao.getWithParts(otherUuid)!!
            assertEquals(
                ScheduledMessagePartState.DISPATCHED_TO_RADIO.name,
                otherAfter.orderedParts.single().state,
            )
        }

    private data class SeedOptions(
        val messageState: ScheduledMessageState,
        val partStates: List<ScheduledMessagePartState>,
        val isMms: Boolean = false,
        val messageAttemptCount: Int = 0,
        val partAttemptCount: Int = 0,
        val dispatchedAtEpochMillis: Long? = null,
    )

    private suspend fun seedScheduledMessage(
        scheduleUuid: String,
        messageState: ScheduledMessageState,
        partStates: List<ScheduledMessagePartState>,
    ) = seedScheduledMessage(
        scheduleUuid = scheduleUuid,
        options = SeedOptions(messageState = messageState, partStates = partStates),
    )

    private suspend fun seedScheduledMessage(
        scheduleUuid: String,
        options: SeedOptions,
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
                state = options.messageState.name,
                exactAlarmGranted = true,
                attemptCount = options.messageAttemptCount,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
                isMms = options.isMms,
            )
        val parts =
            options.partStates.mapIndexed { index, partState ->
                ScheduledMessagePartEntity(
                    scheduleUuid = scheduleUuid,
                    partIndex = index,
                    totalParts = options.partStates.size,
                    charStartOffset = 0,
                    charEndOffset = message.bodyText.length,
                    state = partState.name,
                    requestCode = 1000 + index,
                    attemptCount = options.partAttemptCount,
                    dispatchedAtEpochMillis = options.dispatchedAtEpochMillis,
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                )
            }
        dao.insertScheduledMessageWithParts(message, parts)
    }
}
