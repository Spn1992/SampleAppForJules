package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN57BillAutoReconciliationCoordinatorTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private val executedSql = CopyOnWriteArrayList<String>()
    private val exactAlarmChecks = AtomicInteger(0)

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context = app
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        executedSql.clear()
        exactAlarmChecks.set(0)
        dbFile = File(context.cacheDir, "wave_n57_coordinator_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .setQueryCallback({ sqlQuery, _ -> executedSql.add(sqlQuery) }, Runnable::run)
                .allowMainThreadQueries()
                .build()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        coordinator = buildCoordinator()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `completeAutoReconciledBills marks COMPLETED persists provenance cancels alarms and clears Direct Boot`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 5L * 86_400_000L
            val reminderId = UUID.randomUUID().toString().lowercase()

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                eventEpochMillis = dueAt,
                triggerEpochMillis = dueAt - 86_400_000L,
                amountPaise = 184_000L,
                referenceCode = "CA 123456",
                nowEpochMillis = now,
            )

            val alarmManager = shadowOf(context.getSystemService(AlarmManager::class.java))
            assertEquals(1, alarmManager.scheduledAlarms.size)
            assertEquals(1, directBootIndexStore.readEntries().size)

            val completedCount =
                coordinator.completeAutoReconciledBills(
                    matchedTransactionIdByReminderId = mapOf(reminderId to "txn-bescom-901"),
                    nowEpochMillis = now + 60_000L,
                )

            assertEquals(1, completedCount)
            val updated = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertNotNull(updated)
            assertEquals(ReminderStatus.COMPLETED.name, updated?.status)
            assertEquals("txn-bescom-901", updated?.matchedTransactionId)
            assertEquals(0, alarmManager.scheduledAlarms.size)
            assertEquals(0, directBootIndexStore.readEntries().size)
        }

    @Test
    fun `completeAutoReconciledBills advances recurring bill to next cycle and clears matchedTransactionId`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 3L * 86_400_000L
            val reminderId = UUID.randomUUID().toString().lowercase()

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Airtel Broadband Bill",
                providerName = "Airtel",
                eventEpochMillis = dueAt,
                triggerEpochMillis = dueAt,
                amountPaise = 99_900L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = now,
            )

            val completedCount =
                coordinator.completeAutoReconciledBills(
                    matchedTransactionIdByReminderId = mapOf(reminderId to "txn-airtel-1"),
                    nowEpochMillis = now + 60_000L,
                )

            assertEquals(1, completedCount)
            val updated = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertNotNull(updated)
            assertEquals(ReminderStatus.ACTIVE.name, updated?.status)
            assertNull(updated?.matchedTransactionId)
            assertTrue((updated?.eventEpochMillis ?: 0L) > dueAt)
            assertEquals(1, directBootIndexStore.readEntries().size)
        }

    @Test
    fun `completeAutoReconciledBills persists payment watermark on recurring bill and retains highest timestamp`() =
        runTest {
            val dayMs = 86_400_000L
            val now = 1_795_000_000_000L
            val dueAt = now + 10L * dayMs
            val reminderId = UUID.randomUUID().toString().lowercase()

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Airtel Broadband Bill",
                providerName = "Airtel",
                eventEpochMillis = dueAt,
                triggerEpochMillis = dueAt,
                amountPaise = 99_900L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = now,
            )

            val firstPaymentTs = now + 5L * dayMs
            val firstCount =
                coordinator.completeAutoReconciledBills(
                    matchedPaymentsByReminderId =
                        mapOf(reminderId to AutoReconciledBillPayment("txn-airtel-cycle-1", firstPaymentTs)),
                    nowEpochMillis = firstPaymentTs + 60_000L,
                )
            assertEquals(1, firstCount)

            val afterFirst = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertNotNull(afterFirst)
            assertEquals(reminderId, afterFirst?.reminderId)
            assertEquals(ReminderStatus.ACTIVE.name, afterFirst?.status)
            assertNull(afterFirst?.matchedTransactionId)
            assertEquals(firstPaymentTs, afterFirst?.lastReconciledPaymentEpochMillis)
            assertEquals("txn-airtel-cycle-1", afterFirst?.lastReconciledTransactionId)
            val secondCycleDueAt = afterFirst!!.eventEpochMillis
            assertTrue(secondCycleDueAt > dueAt)

            val secondPaymentTs = secondCycleDueAt - 3L * dayMs
            val secondCount =
                coordinator.completeAutoReconciledBills(
                    matchedPaymentsByReminderId =
                        mapOf(reminderId to AutoReconciledBillPayment("txn-airtel-cycle-2", secondPaymentTs)),
                    nowEpochMillis = secondPaymentTs + 60_000L,
                )
            assertEquals(1, secondCount)

            val afterSecond = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertNotNull(afterSecond)
            assertEquals(ReminderStatus.ACTIVE.name, afterSecond?.status)
            assertNull(afterSecond?.matchedTransactionId)
            assertEquals(secondPaymentTs, afterSecond?.lastReconciledPaymentEpochMillis)
            assertEquals("txn-airtel-cycle-2", afterSecond?.lastReconciledTransactionId)
            assertTrue((afterSecond?.eventEpochMillis ?: 0L) > secondCycleDueAt)
        }

    @Test
    fun `manual markReminderCompleted on recurring bill sets completion watermark floor`() =
        runTest {
            val dayMs = 86_400_000L
            val now = 1_795_000_000_000L
            val dueAt = now + 5L * dayMs
            val reminderId = UUID.randomUUID().toString().lowercase()

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                eventEpochMillis = dueAt,
                triggerEpochMillis = dueAt,
                amountPaise = 184_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = now,
            )

            val manualCompletionTs = now + 2L * dayMs
            coordinator.markReminderCompleted(
                reminderId = reminderId,
                nowEpochMillis = manualCompletionTs,
            )

            val afterManual = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertNotNull(afterManual)
            assertEquals(ReminderStatus.ACTIVE.name, afterManual?.status)
            assertNull(afterManual?.matchedTransactionId)
            assertEquals(manualCompletionTs, afterManual?.lastReconciledPaymentEpochMillis)
            assertNull(afterManual?.lastReconciledTransactionId)
            assertTrue((afterManual?.eventEpochMillis ?: 0L) > dueAt)
        }

    @Test
    fun `reopenReminder restores ACTIVE clears provenance records userModifiedAt and rearms triggers`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 5L * 86_400_000L
            val reminderId = UUID.randomUUID().toString().lowercase()

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "HDFC Credit Card Bill",
                providerName = "HDFC Bank",
                eventEpochMillis = dueAt,
                triggerEpochMillis = dueAt,
                amountPaise = 1_250_000L,
                referenceCode = "Card XX4821",
                nowEpochMillis = now,
            )
            coordinator.completeAutoReconciledBills(
                matchedTransactionIdByReminderId = mapOf(reminderId to "txn-hdfc-4821"),
                nowEpochMillis = now + 10_000L,
            )
            assertEquals(0, directBootIndexStore.readEntries().size)

            val reopenTs = now + 30_000L
            coordinator.reopenReminder(reminderId = reminderId, nowEpochMillis = reopenTs)

            val reopened = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, reopened?.status)
            assertNull(reopened?.matchedTransactionId)
            assertEquals(reopenTs, reopened?.userModifiedAtEpochMillis)
            assertEquals(1, directBootIndexStore.readEntries().size)
            val alarmManager = shadowOf(context.getSystemService(AlarmManager::class.java))
            assertEquals(1, alarmManager.scheduledAlarms.size)
        }

    @Test
    fun `completeAutoReconciledBills batches Room reads and writes and Direct Boot removals for mixed bills`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 5L * 86_400_000L
            val fixture = seedMixedAutoReconcileBillsFixture(now, dueAt)

            executedSql.clear()
            exactAlarmChecks.set(0)
            directBootIndexStore.resetIndexWriteCountForTesting()

            val completedCount =
                coordinator.completeAutoReconciledBills(
                    matchedTransactionIdByReminderId = fixture.matchedTransactionMap,
                    nowEpochMillis = now + 60_000L,
                )

            val batchSql = executedSql.toList()
            assertEquals(fixture.oneTimeIds.size + fixture.recurringIds.size, completedCount)
            assertBatchRoomAndDirectBootMetrics(batchSql)
            assertMixedBatchPersistedState(fixture, dueAt)
        }

    private data class MixedBillFixture(
        val oneTimeIds: List<String>,
        val recurringIds: List<String>,
        val alreadyCompletedId: String,
        val matchedTransactionMap: Map<String, String>,
    )

    private suspend fun seedMixedAutoReconcileBillsFixture(
        now: Long,
        dueAt: Long,
    ): MixedBillFixture {
        val oneTimeIds = (0 until 4).map { UUID.randomUUID().toString().lowercase() }
        val recurringIds = (0 until 3).map { UUID.randomUUID().toString().lowercase() }
        val alreadyCompletedId = UUID.randomUUID().toString().lowercase()
        val suppressedId = UUID.randomUUID().toString().lowercase()

        oneTimeIds.forEachIndexed { idx, id ->
            val eventTime = dueAt + idx * 3_600_000L
            coordinator.scheduleReminder(
                reminderId = id,
                reminderType = ReminderType.BILL,
                title = "One-Time Bill #$idx",
                providerName = "Utility $idx",
                eventEpochMillis = eventTime,
                triggerEpochMillisList = listOf(eventTime - 86_400_000L, eventTime),
                amountPaise = 100_000L + idx * 10_000L,
                nowEpochMillis = now,
            )
        }
        recurringIds.forEachIndexed { idx, id ->
            val eventTime = dueAt + idx * 7_200_000L
            coordinator.scheduleReminder(
                reminderId = id,
                reminderType = ReminderType.BILL,
                title = "Recurring Bill #$idx",
                providerName = "Broadband $idx",
                eventEpochMillis = eventTime,
                triggerEpochMillisList = listOf(eventTime - 86_400_000L, eventTime),
                amountPaise = 99_900L + idx * 5_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = now,
            )
        }
        seedCompletedAndSuppressedBills(alreadyCompletedId, suppressedId, now, dueAt)
        assertEquals((4 + 3 + 1) * 2 - 1, directBootIndexStore.readEntries().size)

        val matchedMap =
            buildMap {
                oneTimeIds.forEachIndexed { idx, id -> put(id, "txn-onetime-$idx") }
                recurringIds.forEachIndexed { idx, id -> put(id, "txn-recurring-$idx") }
                put(alreadyCompletedId, "txn-should-ignore")
                put(suppressedId, "txn-should-suppress")
            }
        return MixedBillFixture(oneTimeIds, recurringIds, alreadyCompletedId, matchedMap)
    }

    private suspend fun seedCompletedAndSuppressedBills(
        alreadyCompletedId: String,
        suppressedId: String,
        now: Long,
        dueAt: Long,
    ) {
        coordinator.scheduleReminder(
            reminderId = alreadyCompletedId,
            reminderType = ReminderType.BILL,
            title = "Already Completed Bill",
            providerName = "Old Utility",
            eventEpochMillis = dueAt,
            triggerEpochMillis = dueAt,
            amountPaise = 50_000L,
            nowEpochMillis = now,
        )
        coordinator.markReminderCompleted(
            reminderId = alreadyCompletedId,
            nowEpochMillis = now + 1_000L,
            matchedTransactionId = "txn-prior",
        )
        coordinator.scheduleReminder(
            reminderId = suppressedId,
            sourceMessageId = 77_001L,
            reminderType = ReminderType.BILL,
            title = "Vaulted Bill",
            providerName = "Secret Bank",
            eventEpochMillis = dueAt,
            triggerEpochMillis = dueAt,
            amountPaise = 250_000L,
            nowEpochMillis = now,
        )
        val vaultedMetaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 10L,
                    address = "+919800001234",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 77_001L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = now + 2_000L,
                    isRead = true,
                    displayTitle = "Vaulted",
                    previewSummary = "",
                    createdAtMillis = now + 2_000L,
                    updatedAtMillis = now + 2_000L,
                ),
            )
        database.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = vaultedMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = 77_001L,
                suppressedProviderUri = "content://sms/77001",
                envelopeFingerprint = "fp-77001",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = now + 2_000L,
            ),
        )
    }

    private fun assertBatchRoomAndDirectBootMetrics(batchSql: List<String>) {
        val perReminderReads =
            batchSql.filter {
                it.contains("FROM reminders", ignoreCase = true) &&
                    it.contains("reminder_id = ?", ignoreCase = true)
            }
        assertEquals(
            "completeAutoReconciledBills must use chunked IN queries instead of per-reminder reads; saw $perReminderReads",
            0,
            perReminderReads.size,
        )
        val batchReminderReads =
            batchSql.filter {
                it.contains("FROM reminders", ignoreCase = true) &&
                    it.contains("reminder_id IN (", ignoreCase = true)
            }
        assertEquals("Expected 1 chunked batch reminder SELECT", 1, batchReminderReads.size)

        val preReconcileSql =
            batchSql.takeWhile { !it.contains("SET exact_alarm_granted", ignoreCase = true) }
        assertEquals(
            "Batch bill settlement must commit all reminder and schedule mutations in 1 Room write transaction",
            1,
            countWriteTransactions(preReconcileSql),
        )
        assertEquals(
            "Expected 1 exact-alarm check for the recurring batch + 1 in reconcileAll",
            2,
            exactAlarmChecks.get(),
        )
        assertEquals(
            "Expected 1 batch Direct Boot removal write + 1 reconcileAll write for recurring next cycles",
            2L,
            directBootIndexStore.indexWriteCountForTesting(),
        )
    }

    private suspend fun assertMixedBatchPersistedState(
        fixture: MixedBillFixture,
        dueAt: Long,
    ) {
        for ((idx, id) in fixture.oneTimeIds.withIndex()) {
            val bundle = database.reminderScheduleDao().getReminderWithSchedules(id)
            assertNotNull(bundle)
            assertEquals(ReminderStatus.COMPLETED.name, bundle!!.reminder.status)
            assertEquals("txn-onetime-$idx", bundle.reminder.matchedTransactionId)
            assertEquals("One-time bill must preserve schedule history", 2, bundle.schedules.size)
        }
        for (id in fixture.recurringIds) {
            val bundle = database.reminderScheduleDao().getReminderWithSchedules(id)
            assertNotNull(bundle)
            assertEquals(ReminderStatus.ACTIVE.name, bundle!!.reminder.status)
            assertNull(bundle.reminder.matchedTransactionId)
            assertTrue(bundle.reminder.eventEpochMillis > dueAt)
            assertEquals(2, bundle.schedules.size)
            assertTrue(bundle.schedules.all { it.triggerEpochMillis > dueAt })
        }
        val priorCompleted = database.reminderScheduleDao().getReminderWithSchedules(fixture.alreadyCompletedId)
        assertEquals("txn-prior", priorCompleted?.reminder?.matchedTransactionId)
    }

    @Test
    fun `completeAutoReconciledBills for multiple one-time bills performs at most one Direct Boot file write`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 5L * 86_400_000L
            val billIds = (0 until 5).map { UUID.randomUUID().toString().lowercase() }

            for ((idx, id) in billIds.withIndex()) {
                coordinator.scheduleReminder(
                    reminderId = id,
                    reminderType = ReminderType.BILL,
                    title = "One-Time Utility #$idx",
                    providerName = "Provider $idx",
                    eventEpochMillis = dueAt + idx * 3_600_000L,
                    triggerEpochMillisList =
                        listOf(
                            dueAt + idx * 3_600_000L - 86_400_000L,
                            dueAt + idx * 3_600_000L,
                        ),
                    amountPaise = 75_000L,
                    nowEpochMillis = now,
                )
            }
            assertEquals(10, directBootIndexStore.readEntries().size)

            exactAlarmChecks.set(0)
            directBootIndexStore.resetIndexWriteCountForTesting()

            val completedCount =
                coordinator.completeAutoReconciledBills(
                    matchedTransactionIdByReminderId = billIds.associateWith { "txn-$it" },
                    nowEpochMillis = now + 60_000L,
                )

            assertEquals(5, completedCount)
            assertEquals(0, directBootIndexStore.readEntries().size)
            assertEquals(
                "One-time batch settlement must perform strictly 1 Direct Boot index write (0 in reconcileAll)",
                1L,
                directBootIndexStore.indexWriteCountForTesting(),
            )
            assertEquals(
                "One-time-only batch must skip exact-alarm check in batch loop and only check once in reconcileAll",
                1,
                exactAlarmChecks.get(),
            )
        }

    @Test
    fun `completeAutoReconciledBills performs zero Direct Boot file writes when no armed entries match`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 5L * 86_400_000L
            val suggestedIds = (0 until 3).map { UUID.randomUUID().toString().lowercase() }

            coordinator.scheduleExtractedReminders(
                requests =
                    suggestedIds.mapIndexed { idx, id ->
                        ExtractedReminderRequest(
                            reminderId = id,
                            sourceMessageId = null,
                            reminderType = ReminderType.BILL,
                            title = "Suggested Bill #$idx",
                            providerName = "Bank $idx",
                            eventEpochMillis = dueAt + idx * 3_600_000L,
                            triggerEpochMillisList = listOf(dueAt + idx * 3_600_000L),
                            amountPaise = 50_000L,
                            status = ReminderStatus.SUGGESTED,
                        )
                    },
                nowEpochMillis = now,
            )
            assertEquals(0, directBootIndexStore.readEntries().size)
            directBootIndexStore.resetIndexWriteCountForTesting()

            val completedCount =
                coordinator.completeAutoReconciledBills(
                    matchedTransactionIdByReminderId = suggestedIds.associateWith { "txn-$it" },
                    nowEpochMillis = now + 60_000L,
                )

            assertEquals(3, completedCount)
            assertEquals(
                "Completing unarmed SUGGESTED bills must perform 0 Direct Boot index writes",
                0L,
                directBootIndexStore.indexWriteCountForTesting(),
            )
        }

    private fun countWriteTransactions(sqlLog: List<String>): Int {
        var txDepth = 0
        var sawWriteInTopLevelTx = false
        var writeTxCount = 0
        for (rawSql in sqlLog) {
            val sql = rawSql.trim().uppercase()
            if (sql.startsWith("BEGIN")) {
                if (txDepth == 0) sawWriteInTopLevelTx = false
                txDepth++
            } else if ((sql.startsWith("END") || sql.startsWith("COMMIT")) && txDepth > 0) {
                txDepth--
                if (txDepth == 0 && sawWriteInTopLevelTx) {
                    writeTxCount++
                    sawWriteInTopLevelTx = false
                }
            } else if (isUserTableWriteSql(sql)) {
                if (txDepth > 0) sawWriteInTopLevelTx = true else writeTxCount++
            }
        }
        return writeTxCount
    }

    private fun isUserTableWriteSql(upperSql: String): Boolean {
        val isWrite = upperSql.startsWith("INSERT") || upperSql.startsWith("UPDATE") || upperSql.startsWith("DELETE")
        return isWrite && !upperSql.contains("ROOM_TABLE_MODIFICATION_LOG")
    }

    private fun buildCoordinator(): DirectBootScheduleCoordinator {
        val dispatcher = UnconfinedTestDispatcher()
        val notificationHelper = ScheduleNotificationHelper(context)
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean {
                    exactAlarmChecks.incrementAndGet()
                    return true
                }

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun requestDebouncedRefreshIfAuthorized() = Unit
            }
        lateinit var coordinatorRef: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport =
                    object : SmsRadioTransport {
                        override fun sendSinglePart(
                            subId: Int?,
                            recipientAddress: String,
                            text: String,
                            sentIntent: PendingIntent,
                        ) = Unit

                        override fun sendMultipart(
                            subId: Int?,
                            recipientAddress: String,
                            parts: List<String>,
                            sentIntents: List<PendingIntent>,
                        ) = Unit
                    },
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
                smsRoleController =
                    object : SmsRoleController {
                        override val packageName: String = context.packageName
                        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                        override fun isSmsRoleAvailable(): Boolean = true

                        override fun isSmsRoleHeld(): Boolean = true

                        override fun isNotificationsPermissionGranted(): Boolean = true

                        override fun createRequestSmsRoleIntent(): Intent = Intent()

                        override fun createAppInfoSettingsIntent(): Intent = Intent()
                    },
                coordinatorProvider = Provider { coordinatorRef },
                ioDispatcher = dispatcher,
            )
        coordinatorRef =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = dispatcher,
                zoneIdProvider = { ZoneId.of("UTC") },
            )
        return coordinatorRef
    }
}
