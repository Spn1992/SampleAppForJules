package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            assertEquals(
                ReminderRecurrenceCalculator.RULE_WEEKLY,
                exported.first { it.scheduleUuid == "backup-recurring-weekly" }.recurrenceRule,
            )
            assertNull(exported.first { it.scheduleUuid == "backup-onetime" }.recurrenceRule)

            val decoded = roundTripNdjson(exported)
            assertEquals(2, decoded.size)
            assertEquals(
                ReminderRecurrenceCalculator.RULE_WEEKLY,
                decoded.first { it.scheduleUuid == "backup-recurring-weekly" }.recurrenceRule,
            )
            assertNull(decoded.first { it.scheduleUuid == "backup-onetime" }.recurrenceRule)

            database.clearAllTables()
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                )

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
}
