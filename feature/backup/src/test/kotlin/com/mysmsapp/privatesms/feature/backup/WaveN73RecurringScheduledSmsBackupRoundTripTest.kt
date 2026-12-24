package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN73RecurringScheduledSmsBackupRoundTripTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `pendingScheduledSms export NDJSON codec and PersistentSmsRestoreStore preserve and normalize recurrenceRule`() =
        runTest {
            val now = 1_800_000_000_000L
            val dao = database.scheduledMessageLedgerDao()
            seedInitialScheduledRows(dao, now)

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                )
            val exported = dataSource.pendingScheduledSms().toList()
            assertEquals(2, exported.size)
            val exportedWeekly = exported.first { it.scheduleUuid == "backup-recurring-weekly" }
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, exportedWeekly.recurrenceRule)
            assertTrue(exportedWeekly.recurrenceBoundsRecorded)
            val exportedOneTime = exported.first { it.scheduleUuid == "backup-onetime" }
            assertNull(exportedOneTime.recurrenceRule)
            assertFalse(exportedOneTime.recurrenceBoundsRecorded)

            val decoded = roundTripNdjson(exported)
            assertEquals(2, decoded.size)
            assertEquals(
                ReminderRecurrenceCalculator.RULE_WEEKLY,
                decoded.first { it.scheduleUuid == "backup-recurring-weekly" }.recurrenceRule,
            )
            assertTrue(decoded.first { it.scheduleUuid == "backup-recurring-weekly" }.recurrenceBoundsRecorded)
            assertNull(decoded.first { it.scheduleUuid == "backup-onetime" }.recurrenceRule)

            database.clearAllTables()
            val restoreStore = buildRestoreStore(now)

            val restoreInput = decoded + extraNormalizationRecords(now)
            val restoredCount =
                restoreStore.restorePendingScheduledSmsBatch(
                    records = restoreInput,
                    resolveThreadIdByNormalizedAddress = { null },
                )
            assertEquals(4, restoredCount)

            assertEquals(
                ReminderRecurrenceCalculator.RULE_WEEKLY,
                dao.getWithParts("backup-recurring-weekly")?.message?.recurrenceRule,
            )
            assertNull(dao.getWithParts("backup-onetime")?.message?.recurrenceRule)
            assertEquals(
                ReminderRecurrenceCalculator.RULE_MONTHLY,
                dao.getWithParts("backup-normalize-monthly")?.message?.recurrenceRule,
            )
            assertNull(dao.getWithParts("backup-unsupported-hourly")?.message?.recurrenceRule)
        }

    @Test
    fun `bounded recurring SMS and MMS round trip preserves end date max occurrences and completed count`() =
        runTest {
            val now = 1_800_000_000_000L
            val dayMs = 86_400_000L
            val dao = database.scheduledMessageLedgerDao()
            val smsEnd = now + 7 * dayMs
            val mmsEnd = now + 30 * dayMs
            dao.insertScheduledMessageWithParts(
                scheduledEntity("bounded-sms-uuid", 20L, "+15552220001", now + dayMs, now).copy(
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                    recurrenceEndEpochMillis = smsEnd,
                    recurrenceMaxOccurrences = 5,
                    recurrenceCompletedCount = 2,
                ),
                listOf(queuedPart("bounded-sms-uuid", "Scheduled body", now)),
            )
            dao.insertScheduledMessageWithParts(
                scheduledEntity("bounded-mms-uuid", 21L, "+15552220002", now + 2 * dayMs, now).copy(
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                    recurrenceEndEpochMillis = mmsEnd,
                    recurrenceMaxOccurrences = 4,
                    recurrenceCompletedCount = 1,
                    isMms = true,
                    mmsSubject = "Weekly Status",
                    groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15552220002", "+15552220003")),
                ),
                listOf(queuedPart("bounded-mms-uuid", "Scheduled body", now)),
            )

            val dataSource = StreamingDeviceBackupDataSource(application, database, null, null, createdAtEpochMs = now)
            val decoded = roundTripNdjson(dataSource.pendingScheduledSms().toList())
            assertEquals(2, decoded.size)
            assertTrue(decoded.all { it.recurrenceBoundsRecorded })

            database.clearAllTables()
            val result =
                buildRestoreStore(now).restorePendingScheduledSmsBatch(decoded, { null }, emptyMap(), null)
            assertEquals(2, result.restoredCount)
            assertTrue(result.warnings.isEmpty())

            val restoredSms = dao.getWithParts("bounded-sms-uuid")!!.message
            assertEquals(ScheduledMessageState.SCHEDULED.name, restoredSms.state)
            assertEquals(ReminderRecurrenceCalculator.RULE_DAILY, restoredSms.recurrenceRule)
            assertEquals(smsEnd, restoredSms.recurrenceEndEpochMillis)
            assertEquals(5, restoredSms.recurrenceMaxOccurrences)
            assertEquals(2, restoredSms.recurrenceCompletedCount)

            val restoredMms = dao.getWithParts("bounded-mms-uuid")!!.message
            assertEquals(ScheduledMessageState.SCHEDULED.name, restoredMms.state)
            assertTrue(restoredMms.isMms)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, restoredMms.recurrenceRule)
            assertEquals(mmsEnd, restoredMms.recurrenceEndEpochMillis)
            assertEquals(4, restoredMms.recurrenceMaxOccurrences)
            assertEquals(1, restoredMms.recurrenceCompletedCount)
        }

    @Test
    fun `unsupported or blank recurrenceRule clears bounds and invalid bounds are normalized`() =
        runTest {
            val now = 1_800_000_000_000L
            val dayMs = 86_400_000L
            val base = backupRecord("base", 30L, "+15553330001", now + dayMs, now)
            val records =
                listOf(
                    base.copy(
                        scheduleUuid = "unsupported-with-bounds",
                        recurrenceRule = "FREQ=HOURLY;INTERVAL=1",
                        recurrenceEndEpochMillis = now + 10 * dayMs,
                        recurrenceMaxOccurrences = 5,
                        recurrenceCompletedCount = 1,
                        recurrenceBoundsRecorded = true,
                    ),
                    base.copy(
                        scheduleUuid = "blank-with-bounds",
                        recurrenceRule = "   ",
                        recurrenceEndEpochMillis = now + 10 * dayMs,
                        recurrenceMaxOccurrences = 3,
                        recurrenceCompletedCount = 2,
                        recurrenceBoundsRecorded = true,
                    ),
                    base.copy(
                        scheduleUuid = "normalize-invalid-bounds",
                        recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                        recurrenceEndEpochMillis = 0L,
                        recurrenceMaxOccurrences = -2,
                        recurrenceCompletedCount = -5,
                        recurrenceBoundsRecorded = true,
                    ),
                )

            val result =
                buildRestoreStore(now).restorePendingScheduledSmsBatch(
                    records = records,
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = emptyMap(),
                    blobSource = null,
                )
            assertEquals(3, result.restoredCount)
            assertTrue(result.warnings.isEmpty())

            val dao = database.scheduledMessageLedgerDao()
            for (uuid in listOf("unsupported-with-bounds", "blank-with-bounds")) {
                val msg = dao.getWithParts(uuid)!!.message
                assertEquals(ScheduledMessageState.SCHEDULED.name, msg.state)
                assertNull(msg.recurrenceRule)
                assertNull(msg.recurrenceEndEpochMillis)
                assertNull(msg.recurrenceMaxOccurrences)
                assertNull(msg.recurrenceCompletedCount)
            }

            val normalized = dao.getWithParts("normalize-invalid-bounds")!!.message
            assertEquals(ScheduledMessageState.SCHEDULED.name, normalized.state)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, normalized.recurrenceRule)
            assertNull(normalized.recurrenceEndEpochMillis)
            assertNull(normalized.recurrenceMaxOccurrences)
            assertEquals(0, normalized.recurrenceCompletedCount)
        }

    @Test
    fun `legacy pre-fix NDJSON recurring record without recurrenceBoundsRecorded is held in NEEDS_ATTENTION`() =
        runTest {
            val now = 1_800_000_000_000L
            val future = now + 86_400_000L
            val legacyNdjson =
                """{"type":"pending_scheduled_sms","record":{""" +
                    """"scheduleUuid":"legacy-recurring-uuid",""" +
                    """"conversationId":40,""" +
                    """"recipientAddress":"+15554440001",""" +
                    """"recipientDisplayName":"Legacy Contact",""" +
                    """"bodyText":"Legacy weekly ping",""" +
                    """"scheduledForEpochMillis":$future,""" +
                    """"createdAtEpochMillis":$now,""" +
                    """"updatedAtEpochMillis":$now,""" +
                    """"recurrenceRule":"FREQ=WEEKLY;INTERVAL=1"""" +
                    """}}""" + "\n"

            val decoded = mutableListOf<PendingScheduledSmsBackupRecord>()
            BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(legacyNdjson.toByteArray())) { entry ->
                if (entry is NdjsonArchiveRecord.PendingScheduledSms) {
                    decoded += entry.record
                }
            }
            assertEquals(1, decoded.size)
            assertFalse(decoded.single().recurrenceBoundsRecorded)

            val result =
                buildRestoreStore(now).restorePendingScheduledSmsBatch(
                    records = decoded,
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = emptyMap(),
                    blobSource = null,
                )
            assertEquals(1, result.restoredCount)
            assertEquals(1, result.warnings.size)

            val restored = database.scheduledMessageLedgerDao().getWithParts("legacy-recurring-uuid")!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, restored.message.state)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, restored.message.recurrenceRule)
            assertEquals(1, restored.orderedParts.size)
            assertEquals(ScheduledMessagePartState.FAILED.name, restored.orderedParts.single().state)
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_LEGACY_RECURRENCE_UNVERIFIED,
                restored.orderedParts.single().failureReason,
            )
        }

    @Test
    fun `exhausted recurrence bounds hold recurring schedules in NEEDS_ATTENTION without arming`() =
        runTest {
            val now = 1_800_000_000_000L
            val dayMs = 86_400_000L
            val records =
                listOf(
                    PendingScheduledSmsBackupRecord(
                        scheduleUuid = "exhausted-max-count-sms",
                        conversationId = 50L,
                        recipientAddress = "+15555550001",
                        recipientDisplayName = "Max Count",
                        bodyText = "Already hit max",
                        scheduledForEpochMillis = now + dayMs,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                        recurrenceMaxOccurrences = 3,
                        recurrenceCompletedCount = 3,
                        recurrenceBoundsRecorded = true,
                    ),
                    PendingScheduledSmsBackupRecord(
                        scheduleUuid = "exhausted-end-date-mms",
                        conversationId = 51L,
                        recipientAddress = "+15555550002",
                        recipientDisplayName = "Past End Date",
                        bodyText = "Scheduled past end date",
                        scheduledForEpochMillis = now + 10 * dayMs,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isMms = true,
                        recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                        recurrenceEndEpochMillis = now + 5 * dayMs,
                        recurrenceCompletedCount = 1,
                        recurrenceBoundsRecorded = true,
                    ),
                )

            val result =
                buildRestoreStore(now).restorePendingScheduledSmsBatch(
                    records = records,
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = emptyMap(),
                    blobSource = null,
                )
            assertEquals(2, result.restoredCount)
            assertEquals(2, result.warnings.size)

            val dao = database.scheduledMessageLedgerDao()
            for (uuid in listOf("exhausted-max-count-sms", "exhausted-end-date-mms")) {
                val restored = dao.getWithParts(uuid)!!
                assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, restored.message.state)
                assertEquals(1, restored.orderedParts.size)
                assertEquals(ScheduledMessagePartState.FAILED.name, restored.orderedParts.single().state)
                assertEquals(
                    ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_RECURRENCE_EXHAUSTED,
                    restored.orderedParts.single().failureReason,
                )
            }
        }

    private fun buildRestoreStore(now: Long): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            clockMillis = { now },
        )

    private fun queuedPart(
        scheduleUuid: String,
        bodyText: String,
        now: Long,
    ): ScheduledMessagePartEntity =
        ScheduledMessagePartEntity(
            scheduleUuid = scheduleUuid,
            partIndex = 0,
            totalParts = 1,
            charStartOffset = 0,
            charEndOffset = bodyText.length,
            state = ScheduledMessagePartState.QUEUED.name,
            requestCode = 1,
            attemptCount = 0,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    private suspend fun seedInitialScheduledRows(
        dao: com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao,
        now: Long,
    ) {
        dao.upsertMessage(
            ScheduledMessageEntity(
                scheduleUuid = "backup-recurring-weekly",
                conversationId = 10L,
                recipientAddress = "+15551110001",
                recipientDisplayName = "Weekly Contact",
                bodyText = "Weekly status",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = now + 86_400_000L,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
        dao.upsertMessage(
            ScheduledMessageEntity(
                scheduleUuid = "backup-onetime",
                conversationId = 11L,
                recipientAddress = "+15551110002",
                recipientDisplayName = "OneTime Contact",
                bodyText = "One-time message",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = now + 172_800_000L,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                recurrenceRule = null,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    private fun roundTripNdjson(exported: List<PendingScheduledSmsBackupRecord>): List<PendingScheduledSmsBackupRecord> {
        val buffer = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(buffer)
        exported.forEach { writer.writeRecord(NdjsonArchiveRecord.PendingScheduledSms(it)) }
        writer.flush()
        val decoded = mutableListOf<PendingScheduledSmsBackupRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(buffer.toByteArray())) { entry ->
            if (entry is NdjsonArchiveRecord.PendingScheduledSms) {
                decoded += entry.record
            }
        }
        return decoded
    }

    private fun extraNormalizationRecords(now: Long): List<PendingScheduledSmsBackupRecord> =
        listOf(
            PendingScheduledSmsBackupRecord(
                scheduleUuid = "backup-normalize-monthly",
                conversationId = 12L,
                recipientAddress = "+15551110003",
                recipientDisplayName = "Monthly",
                bodyText = "Monthly bill",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = now + 259_200_000L,
                recurrenceRule = "  freq=monthly;interval=1  ",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
            PendingScheduledSmsBackupRecord(
                scheduleUuid = "backup-unsupported-hourly",
                conversationId = 13L,
                recipientAddress = "+15551110004",
                recipientDisplayName = "Unsupported",
                bodyText = "Unsupported cadence",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = now + 345_600_000L,
                recurrenceRule = "FREQ=HOURLY;INTERVAL=1",
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )

    private fun scheduledEntity(
        uuid: String,
        conversationId: Long,
        recipient: String,
        scheduledFor: Long,
        now: Long,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = uuid,
            conversationId = conversationId,
            recipientAddress = recipient,
            recipientDisplayName = "Contact",
            bodyText = "Scheduled body",
            subId = 1,
            simLabel = "SIM 1",
            scheduledForEpochMillis = scheduledFor,
            exactAlarmGranted = true,
            state = ScheduledMessageState.SCHEDULED.name,
            attemptCount = 0,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    private fun backupRecord(
        uuid: String,
        conversationId: Long,
        recipient: String,
        scheduledFor: Long,
        now: Long,
    ): PendingScheduledSmsBackupRecord =
        PendingScheduledSmsBackupRecord(
            scheduleUuid = uuid,
            conversationId = conversationId,
            recipientAddress = recipient,
            recipientDisplayName = "Contact",
            bodyText = "Scheduled body",
            scheduledForEpochMillis = scheduledFor,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )
}
