package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookIouDao
import com.mysmsapp.privatesms.core.database.PassbookIouEntryEntity
import com.mysmsapp.privatesms.core.database.PassbookIouSettlementLinkEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalContributionEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalDao
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookStoreTransitionParityTest {
    private class RecordingPassbookIouDao(
        private val delegate: PassbookIouDao,
    ) : PassbookIouDao by delegate {
        val recordedCalls = mutableListOf<String>()

        override suspend fun upsertEntry(entity: PassbookIouEntryEntity) {
            recordedCalls.add("upsertEntry:${entity.iouId}:${entity.settlementStatus}")
            delegate.upsertEntry(entity)
        }

        override suspend fun deleteEntryById(iouId: String) {
            recordedCalls.add("deleteEntryById:$iouId")
            delegate.deleteEntryById(iouId)
        }

        override suspend fun upsertSettlementLink(entity: PassbookIouSettlementLinkEntity) {
            recordedCalls.add("upsertSettlementLink:${entity.settlementId}")
            delegate.upsertSettlementLink(entity)
        }

        override suspend fun deleteSettlementLinkById(settlementId: String) {
            recordedCalls.add("deleteSettlementLinkById:$settlementId")
            delegate.deleteSettlementLinkById(settlementId)
        }
    }

    private class RecordingPassbookSavingsGoalDao(
        private val delegate: PassbookSavingsGoalDao,
    ) : PassbookSavingsGoalDao by delegate {
        val recordedCalls = mutableListOf<String>()

        override suspend fun upsertGoal(entity: PassbookSavingsGoalEntity) {
            recordedCalls.add("upsertGoal:${entity.goalId}:${entity.isArchived}")
            delegate.upsertGoal(entity)
        }

        override suspend fun deleteGoalById(goalId: String) {
            recordedCalls.add("deleteGoalById:$goalId")
            delegate.deleteGoalById(goalId)
        }

        override suspend fun upsertContribution(entity: PassbookSavingsGoalContributionEntity) {
            recordedCalls.add("upsertContribution:${entity.contributionId}")
            delegate.upsertContribution(entity)
        }

        override suspend fun deleteContributionById(contributionId: String) {
            recordedCalls.add("deleteContributionById:$contributionId")
            delegate.deleteContributionById(contributionId)
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `InMemoryPassbookIouStore and RoomPassbookIouStore have identical transitions and preserve DAO call order`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val recordingDao = RecordingPassbookIouDao(db.passbookIouDao())
                val dispatcher = UnconfinedTestDispatcher(testScheduler)

                var memClock = 1_796_000_000_000L
                var roomClock = 1_796_000_000_000L
                var memSeq = 0
                var roomSeq = 0

                val inMemory =
                    InMemoryPassbookIouStore(
                        clockMillis = {
                            memClock += 1_000L
                            memClock
                        },
                        idGenerator = { (++memSeq).toString() },
                    )
                val room =
                    RoomPassbookIouStore(
                        dao = recordingDao,
                        ioDispatcher = dispatcher,
                        clockMillis = {
                            roomClock += 1_000L
                            roomClock
                        },
                        idGenerator = { (++roomSeq).toString() },
                    )

                // Invalid inputs must not advance clock/idGenerator or enqueue DAO writes
                assertNull(inMemory.createEntry("   ", PassbookIouDirection.LENT, 10_000L))
                assertNull(room.createEntry("   ", PassbookIouDirection.LENT, 10_000L))
                assertNull(inMemory.createEntry("Aarav", PassbookIouDirection.LENT, 0L))
                assertNull(room.createEntry("Aarav", PassbookIouDirection.LENT, 0L))
                assertFalse(inMemory.updateEntry("  ", "Aarav", PassbookIouDirection.LENT, 10_000L))
                assertFalse(room.updateEntry("  ", "Aarav", PassbookIouDirection.LENT, 10_000L))
                assertFalse(inMemory.deleteEntry("   "))
                assertFalse(room.deleteEntry("   "))
                assertNull(inMemory.recordSettlement("   ", 5_000L))
                assertNull(room.recordSettlement("   ", 5_000L))
                assertNull(inMemory.recordSettlement("iou_1", 0L))
                assertNull(room.recordSettlement("iou_1", 0L))
                assertFalse(inMemory.deleteSettlement("   "))
                assertFalse(room.deleteSettlement("   "))
                room.awaitPendingWrites()
                assertTrue(recordingDao.recordedCalls.isEmpty())

                // Create two entries with sanitization & currency normalization
                val memFirst =
                    inMemory.createEntry(
                        counterpartyName = "  Aarav   Sharma ",
                        direction = PassbookIouDirection.LENT,
                        principalAmountPaise = 100_000L,
                        currencyCode = " inr ",
                        sourceTransactionId = " SMS-1 ",
                        note = "Trip 123456789012",
                    )
                val roomFirst =
                    room.createEntry(
                        counterpartyName = "  Aarav   Sharma ",
                        direction = PassbookIouDirection.LENT,
                        principalAmountPaise = 100_000L,
                        currencyCode = " inr ",
                        sourceTransactionId = " SMS-1 ",
                        note = "Trip 123456789012",
                    )
                assertNotNull(memFirst)
                assertEquals(memFirst, roomFirst)

                val memSecond =
                    inMemory.createEntry(
                        counterpartyName = "Priya",
                        direction = PassbookIouDirection.BORROWED,
                        principalAmountPaise = 50_000L,
                    )
                val roomSecond =
                    room.createEntry(
                        counterpartyName = "Priya",
                        direction = PassbookIouDirection.BORROWED,
                        principalAmountPaise = 50_000L,
                    )
                assertEquals(memSecond, roomSecond)
                room.awaitPendingWrites()
                assertEquals(inMemory.entries.value, room.entries.value)

                // Record partial then full settlement — verify DAO order: upsertEntry before upsertSettlementLink
                recordingDao.recordedCalls.clear()
                val memPartial = inMemory.recordSettlement(" ${memFirst!!.iouId} ", 40_000L, repaymentTransactionId = " UPI-1 ")
                val roomPartial = room.recordSettlement(" ${roomFirst!!.iouId} ", 40_000L, repaymentTransactionId = " UPI-1 ")
                assertEquals(memPartial, roomPartial)
                room.awaitPendingWrites()
                assertEquals(
                    listOf(
                        "upsertEntry:${roomFirst.iouId}:OPEN",
                        "upsertSettlementLink:${roomPartial!!.settlementId}",
                    ),
                    recordingDao.recordedCalls,
                )
                assertEquals(inMemory.entries.value, room.entries.value)
                assertEquals(inMemory.settlementLinks.value, room.settlementLinks.value)

                recordingDao.recordedCalls.clear()
                val memFull = inMemory.recordSettlement(memFirst.iouId, 60_000L, settledAtEpochMillis = 1_796_000_500_000L)
                val roomFull = room.recordSettlement(roomFirst.iouId, 60_000L, settledAtEpochMillis = 1_796_000_500_000L)
                assertEquals(memFull, roomFull)
                room.awaitPendingWrites()
                assertEquals(
                    listOf(
                        "upsertEntry:${roomFirst.iouId}:SETTLED",
                        "upsertSettlementLink:${roomFull!!.settlementId}",
                    ),
                    recordingDao.recordedCalls,
                )
                assertEquals(inMemory.entries.value, room.entries.value)
                assertEquals(inMemory.settlementLinks.value, room.settlementLinks.value)

                // Update entry principal above settled sum -> reverts to OPEN
                assertTrue(
                    inMemory.updateEntry(
                        iouId = " ${memFirst.iouId} ",
                        counterpartyName = "Aarav S.",
                        direction = PassbookIouDirection.LENT,
                        principalAmountPaise = 120_000L,
                        currencyCode = "usd",
                        note = "Updated",
                    ),
                )
                assertTrue(
                    room.updateEntry(
                        iouId = " ${roomFirst.iouId} ",
                        counterpartyName = "Aarav S.",
                        direction = PassbookIouDirection.LENT,
                        principalAmountPaise = 120_000L,
                        currencyCode = "usd",
                        note = "Updated",
                    ),
                )
                room.awaitPendingWrites()
                assertEquals(inMemory.entries.value, room.entries.value)

                // Delete settlement — verify DAO order: deleteSettlementLinkById before upsertEntry
                recordingDao.recordedCalls.clear()
                assertTrue(inMemory.deleteSettlement(" ${memFull!!.settlementId} "))
                assertTrue(room.deleteSettlement(" ${roomFull.settlementId} "))
                room.awaitPendingWrites()
                assertEquals(
                    listOf(
                        "deleteSettlementLinkById:${roomFull.settlementId}",
                        "upsertEntry:${roomFirst.iouId}:OPEN",
                    ),
                    recordingDao.recordedCalls,
                )
                assertEquals(inMemory.entries.value, room.entries.value)
                assertEquals(inMemory.settlementLinks.value, room.settlementLinks.value)

                // Delete entry cascades settlement links in both stores
                recordingDao.recordedCalls.clear()
                assertTrue(inMemory.deleteEntry(" ${memFirst.iouId} "))
                assertTrue(room.deleteEntry(" ${roomFirst.iouId} "))
                room.awaitPendingWrites()
                assertEquals(listOf("deleteEntryById:${roomFirst.iouId}"), recordingDao.recordedCalls)
                assertEquals(inMemory.entries.value, room.entries.value)
                assertEquals(inMemory.settlementLinks.value, room.settlementLinks.value)
                assertEquals(memClock, roomClock)
                assertEquals(memSeq, roomSeq)
            } finally {
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `InMemoryPassbookSavingsGoalStore and RoomPassbookSavingsGoalStore have identical transitions and preserve DAO call order`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val recordingDao = RecordingPassbookSavingsGoalDao(db.passbookSavingsGoalDao())
                val dispatcher = UnconfinedTestDispatcher(testScheduler)

                var memClock = 1_796_000_000_000L
                var roomClock = 1_796_000_000_000L
                var memSeq = 0
                var roomSeq = 0

                val inMemory =
                    InMemoryPassbookSavingsGoalStore(
                        clockMillis = {
                            memClock += 1_000L
                            memClock
                        },
                        idGenerator = { (++memSeq).toString() },
                    )
                val room =
                    RoomPassbookSavingsGoalStore(
                        dao = recordingDao,
                        ioDispatcher = dispatcher,
                        clockMillis = {
                            roomClock += 1_000L
                            roomClock
                        },
                        idGenerator = { (++roomSeq).toString() },
                    )

                // Invalid inputs must not advance clock/idGenerator or enqueue DAO writes
                assertNull(inMemory.createGoal("   ", 10_000L))
                assertNull(room.createGoal("   ", 10_000L))
                assertNull(inMemory.createGoal("Fund", 0L))
                assertNull(room.createGoal("Fund", 0L))
                assertFalse(inMemory.updateGoal("  ", "Fund", 10_000L))
                assertFalse(room.updateGoal("  ", "Fund", 10_000L))
                assertFalse(inMemory.setGoalArchived("  ", true))
                assertFalse(room.setGoalArchived("  ", true))
                assertFalse(inMemory.deleteGoal("  "))
                assertFalse(room.deleteGoal("  "))
                assertNull(inMemory.logContribution("  ", 10_000L))
                assertNull(room.logContribution("  ", 10_000L))
                assertNull(inMemory.logContribution("goal_1", 0L))
                assertNull(room.logContribution("goal_1", 0L))
                assertFalse(inMemory.deleteContribution("  "))
                assertFalse(room.deleteContribution("  "))
                room.awaitPendingWrites()
                assertTrue(recordingDao.recordedCalls.isEmpty())

                // Create two goals
                val memFirst =
                    inMemory.createGoal(
                        "HDFC 123456789012 Emergency",
                        500_000L,
                        currencyCode = " inr ",
                        note = "Note 987654321098",
                    )
                val roomFirst = room.createGoal("HDFC 123456789012 Emergency", 500_000L, currencyCode = " inr ", note = "Note 987654321098")
                assertNotNull(memFirst)
                assertEquals(memFirst, roomFirst)

                val memSecond = inMemory.createGoal("Vacation", 200_000L)
                val roomSecond = room.createGoal("Vacation", 200_000L)
                assertEquals(memSecond, roomSecond)
                room.awaitPendingWrites()
                assertEquals(inMemory.goals.value, room.goals.value)

                // Log positive contribution and negative withdrawal — verify DAO order: upsertGoal before upsertContribution
                recordingDao.recordedCalls.clear()
                val memContrib1 = inMemory.logContribution(" ${memFirst!!.goalId} ", 150_000L, note = "Deposit")
                val roomContrib1 = room.logContribution(" ${roomFirst!!.goalId} ", 150_000L, note = "Deposit")
                assertEquals(memContrib1, roomContrib1)
                room.awaitPendingWrites()
                assertEquals(
                    listOf(
                        "upsertGoal:${roomFirst.goalId}:false",
                        "upsertContribution:${roomContrib1!!.contributionId}",
                    ),
                    recordingDao.recordedCalls,
                )

                val memContrib2 = inMemory.logContribution(memFirst.goalId, -25_000L, occurredAtEpochMillis = 1_796_000_500_000L)
                val roomContrib2 = room.logContribution(roomFirst.goalId, -25_000L, occurredAtEpochMillis = 1_796_000_500_000L)
                assertEquals(memContrib2, roomContrib2)
                room.awaitPendingWrites()
                assertEquals(inMemory.goals.value, room.goals.value)
                assertEquals(inMemory.contributions.value, room.contributions.value)

                // Update goal and archive it -> verify archive ordering parity
                assertTrue(inMemory.updateGoal(" ${memFirst.goalId} ", "Emergency Reserve", 600_000L, currencyCode = "usd"))
                assertTrue(room.updateGoal(" ${roomFirst.goalId} ", "Emergency Reserve", 600_000L, currencyCode = "usd"))
                assertTrue(inMemory.setGoalArchived(" ${memFirst.goalId} ", true))
                assertTrue(room.setGoalArchived(" ${roomFirst.goalId} ", true))
                room.awaitPendingWrites()
                assertEquals(inMemory.goals.value, room.goals.value)

                // Delete single contribution
                recordingDao.recordedCalls.clear()
                assertTrue(inMemory.deleteContribution(" ${memContrib2!!.contributionId} "))
                assertTrue(room.deleteContribution(" ${roomContrib2!!.contributionId} "))
                room.awaitPendingWrites()
                assertEquals(listOf("deleteContributionById:${roomContrib2.contributionId}"), recordingDao.recordedCalls)
                assertEquals(inMemory.contributions.value, room.contributions.value)

                // Delete goal cascades remaining contributions
                recordingDao.recordedCalls.clear()
                assertTrue(inMemory.deleteGoal(" ${memFirst.goalId} "))
                assertTrue(room.deleteGoal(" ${roomFirst.goalId} "))
                room.awaitPendingWrites()
                assertEquals(listOf("deleteGoalById:${roomFirst.goalId}"), recordingDao.recordedCalls)
                assertEquals(inMemory.goals.value, room.goals.value)
                assertEquals(inMemory.contributions.value, room.contributions.value)
                assertEquals(memClock, roomClock)
                assertEquals(memSeq, roomSeq)
            } finally {
                db.close()
            }
        }
}
