package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.telephony.MessageDeletionCleanupCoordinator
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
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN292BatchIngestorDeletionCleanupTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private val purgedReminderSmsIds = mutableListOf<Long>()
    private val nowMs = 1_765_500_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        offlinePassbookRepository = OfflinePassbookRepository(database.passbookDao())
        purgedReminderSmsIds.clear()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `reconcileDeletedTelephonyIds passes prunedIds to coordinator and clears reminders, pins, and stars for SMS and MMS`() =
        runTest {
            val coordinator =
                MessageDeletionCleanupCoordinator(
                    pinnedMessageDao = database.pinnedMessageDao(),
                    starredMessageDao = database.starredMessageDao(),
                    reminderPurger = { smsRowIds ->
                        purgedReminderSmsIds += smsRowIds
                        for (chunk in smsRowIds.chunked(500)) {
                            database.reminderScheduleDao().deleteRemindersBySourceMessageIds(chunk)
                        }
                    },
                )
            val ingestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository =
                        ScopedInboxRepository(
                            database = database,
                            passbookRepository = offlinePassbookRepository,
                        ),
                    offlinePassbookRepository = offlinePassbookRepository,
                    pruneReconcileIntervalMs = 0L,
                    clockMillis = { nowMs },
                    deletionCleanupCoordinator = coordinator,
                )

            val totalPruned = 520
            val smsEntities = ArrayList<SmsMessageMetaEntity>(totalPruned + 1)
            for (i in 1..totalPruned) {
                val canonicalId = if (i % 2 == 0) "mms:$i" else "sms:$i"
                smsEntities +=
                    SmsMessageMetaEntity(
                        smsId = canonicalId,
                        senderAddress = "AX-HDFCBK-S",
                        previewBody = "Msg $i",
                        timestampEpochMillis = nowMs - i * 1_000L,
                        simSlot = 0,
                        category = "Transactions",
                        createdAt = nowMs,
                        updatedAt = nowMs,
                    )
                database.pinnedMessageDao().pinMessage(
                    PinnedMessageEntity(
                        threadId = i.toLong(),
                        messageId = canonicalId,
                        previewText = "Preview $canonicalId",
                        messageTimestampEpochMillis = nowMs,
                        pinnedAtEpochMillis = nowMs,
                    ),
                )
                database.starredMessageDao().star(
                    StarredMessageEntity(
                        messageId = canonicalId,
                        starredAtEpochMillis = nowMs,
                    ),
                )
            }
            // Keep one live message that should NOT be pruned
            smsEntities +=
                SmsMessageMetaEntity(
                    smsId = "sms:9999",
                    senderAddress = "AX-HDFCBK-S",
                    previewBody = "Live message",
                    timestampEpochMillis = nowMs,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = nowMs,
                    updatedAt = nowMs,
                )
            database.passbookDao().upsertSmsMessages(smsEntities)
            database.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = 9_999L,
                    messageId = "sms:9999",
                    previewText = "Live pin",
                    messageTimestampEpochMillis = nowMs,
                    pinnedAtEpochMillis = nowMs,
                ),
            )
            database.starredMessageDao().star(
                StarredMessageEntity(
                    messageId = "sms:9999",
                    starredAtEpochMillis = nowMs,
                ),
            )

            // Seed reminders for first and last pruned SMS rows + live SMS row
            seedReminder(1L)
            seedReminder(519L)
            seedReminder(9_999L)

            val prunedCount =
                ingestor.reconcileDeletedTelephonyIds(pageSize = 200) { chunk ->
                    chunk.filter { it == "sms:9999" }.toSet()
                }

            assertEquals(totalPruned, prunedCount)
            assertEquals(totalPruned / 2, purgedReminderSmsIds.size)
            assertTrue(1L in purgedReminderSmsIds)
            assertTrue(519L in purgedReminderSmsIds)
            assertFalse(9_999L in purgedReminderSmsIds)

            // Pruned reminders, pins, and stars are all cleared
            assertTrue(
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(1L, 519L))
                    .isEmpty(),
            )
            assertNull(database.pinnedMessageDao().getPinnedMessage(1L))
            assertNull(database.pinnedMessageDao().getPinnedMessage(520L))
            assertEquals(listOf("sms:9999"), database.starredMessageDao().getStarredMessageIds())

            // Live message reminder, pin, and star remain intact
            assertEquals(
                1,
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(9_999L))
                    .size,
            )
            assertNotNull(database.pinnedMessageDao().getPinnedMessage(9_999L))
        }

    private suspend fun seedReminder(sourceMessageId: Long) {
        val reminderId = UUID.randomUUID().toString()
        val scheduleId = UUID.randomUUID().toString()
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                sourceMessageId = sourceMessageId,
                reminderType = ReminderType.BILL.name,
                title = "Bill #$sourceMessageId",
                eventEpochMillis = nowMs + 3_600_000L,
                status = ReminderStatus.ACTIVE.name,
                createdAtEpochMillis = nowMs,
                updatedAtEpochMillis = nowMs,
            ),
        )
        database.reminderScheduleDao().upsertSchedule(
            ReminderScheduleEntity(
                scheduleId = scheduleId,
                reminderId = reminderId,
                triggerEpochMillis = nowMs + 3_600_000L,
                exactAlarmGranted = true,
                createdAtEpochMillis = nowMs,
                updatedAtEpochMillis = nowMs,
            ),
        )
    }
}
