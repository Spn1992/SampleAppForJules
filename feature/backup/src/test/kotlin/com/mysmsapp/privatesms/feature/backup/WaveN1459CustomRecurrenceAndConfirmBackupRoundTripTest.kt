package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class WaveN1459CustomRecurrenceAndConfirmBackupRoundTripTest {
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
    fun `backup and restore round-trips custom INTERVAL+BYDAY recurrence and askBeforeSending`() =
        runTest {
            val now = 1_800_000_000_000L
            val future = now + 86_400_000L
            val customRule = "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR"
            val dao = database.scheduledMessageLedgerDao()
            seedScheduledMessages(dao = dao, now = now, future = future, customRule = customRule)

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
            assertTrue(exported.first { it.scheduleUuid == "custom-confirm-uuid" }.askBeforeSending)
            assertEquals(customRule, exported.first { it.scheduleUuid == "custom-confirm-uuid" }.recurrenceRule)
            assertTrue(exported.first { it.scheduleUuid == "awaiting-confirm-uuid" }.askBeforeSending)

            val decoded = roundTripNdjson(exported)
            assertEquals(2, decoded.size)
            assertTrue(decoded.first { it.scheduleUuid == "custom-confirm-uuid" }.askBeforeSending)
            assertEquals(customRule, decoded.first { it.scheduleUuid == "custom-confirm-uuid" }.recurrenceRule)

            database.clearAllTables()
            val restoreStore = buildRestoreStore(UnconfinedTestDispatcher(testScheduler), now)
            val restoredCount =
                restoreStore.restorePendingScheduledSmsBatch(
                    records = decoded,
                    resolveThreadIdByNormalizedAddress = { null },
                )
            assertEquals(2, restoredCount)

            val restoredCustom = dao.getWithParts("custom-confirm-uuid")!!.message
            assertEquals(customRule, restoredCustom.recurrenceRule)
            assertTrue(restoredCustom.askBeforeSending)

            val restoredAwaiting = dao.getWithParts("awaiting-confirm-uuid")!!.message
            assertEquals("FREQ=DAILY;INTERVAL=3", restoredAwaiting.recurrenceRule)
            assertTrue(restoredAwaiting.askBeforeSending)
            assertFalse(restoredCustom.state == ScheduledMessageState.FAILED.name)
        }

    private suspend fun seedScheduledMessages(
        dao: com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao,
        now: Long,
        future: Long,
        customRule: String,
    ) {
        dao.insertScheduledMessageWithParts(
            ScheduledMessageEntity(
                scheduleUuid = "custom-confirm-uuid",
                conversationId = 10L,
                recipientAddress = "+15551110000",
                recipientDisplayName = "Alex",
                bodyText = "Confirm biweekly",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = future,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                providerMessageUri = null,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
                recurrenceRule = customRule,
                askBeforeSending = true,
            ),
            listOf(queuedPart("custom-confirm-uuid", "Confirm biweekly", now)),
        )
        dao.insertScheduledMessageWithParts(
            ScheduledMessageEntity(
                scheduleUuid = "awaiting-confirm-uuid",
                conversationId = 11L,
                recipientAddress = "+15552220000",
                recipientDisplayName = "Jordan",
                bodyText = "Awaiting user approval",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = future + 60_000L,
                exactAlarmGranted = true,
                state = ScheduledMessageState.AWAITING_CONFIRMATION.name,
                attemptCount = 0,
                providerMessageUri = null,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
                recurrenceRule = "FREQ=DAILY;INTERVAL=3",
                askBeforeSending = true,
            ),
            listOf(queuedPart("awaiting-confirm-uuid", "Awaiting user approval", now)),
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

    private fun buildRestoreStore(
        testDispatcher: CoroutineDispatcher,
        now: Long,
    ): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = application.packageName
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            logger = PrivacySafeLogger(),
            dispatcherProvider =
                object : DispatcherProvider {
                    override val io: CoroutineDispatcher = testDispatcher
                    override val default: CoroutineDispatcher = testDispatcher
                    override val main: CoroutineDispatcher = testDispatcher
                },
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
}
