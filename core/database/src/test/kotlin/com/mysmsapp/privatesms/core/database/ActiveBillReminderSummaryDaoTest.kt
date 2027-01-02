package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ActiveBillReminderSummaryDaoTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun observeActiveBillSummariesMatchesLegacyQueryAndExcludesNonActiveNonBillAndSuppressedRows() =
        runBlocking {
            val now = 1_760_000_000_000L
            val dayMs = 24L * 60L * 60L * 1000L
            val dao = db.reminderScheduleDao()

            seedMixedRemindersAndPayments(dao, now, dayMs)
            suppressSourceMessageInVault(sourceProviderId = 777L, now = now)

            val legacyActiveBills =
                dao
                    .observeNonDismissedRemindersWithSchedules()
                    .first()
                    .filter {
                        it.reminder.status == ReminderStatus.ACTIVE.name &&
                            it.reminder.reminderType == ReminderType.BILL.name
                    }
            val narrowActiveBills = dao.observeActiveBillSummaries().first()

            assertEquals(3, narrowActiveBills.size)
            assertEquals(legacyActiveBills.map { it.reminder.reminderId }, narrowActiveBills.map { it.reminderId })
            assertEquals(legacyActiveBills.map { it.reminder.title }, narrowActiveBills.map { it.title })
            assertEquals(legacyActiveBills.map { it.paidAmountPaise }, narrowActiveBills.map { it.paidAmountPaise })
            assertEquals(legacyActiveBills.map { it.remainingAmountPaise }, narrowActiveBills.map { it.remainingAmountPaise })
            assertEquals(100_000L, narrowActiveBills[0].remainingAmountPaise)
            assertEquals(80_000L, narrowActiveBills[1].remainingAmountPaise)
            assertEquals(null, narrowActiveBills[2].remainingAmountPaise)
        }

    @Test
    fun observeActiveBillSummariesProjectsVaultSenderMetadataColumns() =
        runBlocking {
            val now = 1_760_000_000_000L
            val dao = db.reminderScheduleDao()
            dao.upsertReminders(
                listOf(
                    sampleBill("bill-with-sender", ReminderStatus.ACTIVE, "Card Bill", now + 60_000L, 120_000L)
                        .copy(
                            sourceThreadId = 42L,
                            normalizedSenderKey = "+15550107788",
                            conversationSender = "+1 (555) 010-7788",
                        ),
                    sampleBill("bill-standalone", ReminderStatus.ACTIVE, "Manual Bill", now + 120_000L, 50_000L),
                ),
            )

            val summaries = dao.observeActiveBillSummaries().first()
            assertEquals(2, summaries.size)
            assertEquals(42L, summaries[0].sourceThreadId)
            assertEquals("+15550107788", summaries[0].normalizedSenderKey)
            assertEquals("+1 (555) 010-7788", summaries[0].conversationSender)
            assertEquals(null, summaries[1].sourceThreadId)
            assertEquals(null, summaries[1].normalizedSenderKey)
            assertEquals(null, summaries[1].conversationSender)
        }

    @Test
    fun benchmarkNarrowActiveBillQueryReturnsFewerRowsAndRunsFasterThanLegacyFullHistoryQuery() =
        runBlocking {
            val now = 1_760_000_000_000L
            val dayMs = 24L * 60L * 60L * 1000L
            val dao = db.reminderScheduleDao()

            seedBenchmarkDataset(dao, now, dayMs)

            // Warm up both queries
            val legacyRows = dao.observeNonDismissedRemindersWithSchedules().first()
            val narrowRows = dao.observeActiveBillSummaries().first()
            assertEquals(505, legacyRows.size)
            assertEquals(5, narrowRows.size)

            val iterations = 15
            val legacyStartNs = System.nanoTime()
            repeat(iterations) {
                dao.observeNonDismissedRemindersWithSchedules().first()
            }
            val legacyElapsedNs = System.nanoTime() - legacyStartNs

            val narrowStartNs = System.nanoTime()
            repeat(iterations) {
                dao.observeActiveBillSummaries().first()
            }
            val narrowElapsedNs = System.nanoTime() - narrowStartNs

            assertTrue(
                "Expected narrow active-bill query (${narrowElapsedNs / 1_000_000}ms) to be faster than " +
                    "legacy full-history query (${legacyElapsedNs / 1_000_000}ms) across $iterations iterations",
                narrowElapsedNs < legacyElapsedNs,
            )
        }

    private suspend fun seedMixedRemindersAndPayments(
        dao: ReminderScheduleDao,
        now: Long,
        dayMs: Long,
    ) {
        dao.upsertReminders(
            listOf(
                sampleBill("bill-1", ReminderStatus.ACTIVE, "Electricity", now - 2 * dayMs, 150_000L),
                sampleBill("bill-2", ReminderStatus.ACTIVE, "Water", now + dayMs, 80_000L),
                sampleBill("bill-3", ReminderStatus.ACTIVE, "Amountless Bill", now + 2 * dayMs, null),
                sampleBill("bill-suppressed", ReminderStatus.ACTIVE, "Vaulted Bill", now + dayMs, 999_900L)
                    .copy(sourceMessageId = 777L),
                sampleBill("bill-completed", ReminderStatus.COMPLETED, "Paid Rent", now - 5 * dayMs, 500_000L),
                sampleBill("bill-suggested", ReminderStatus.SUGGESTED, "Suggested", now + 3 * dayMs, 300_000L),
                sampleBill("bill-dismissed", ReminderStatus.DISMISSED, "Dismissed", now + 4 * dayMs, 400_000L),
                sampleBill("travel-active", ReminderStatus.ACTIVE, "Flight", now + dayMs, 250_000L)
                    .copy(reminderType = ReminderType.TRAVEL.name),
            ),
        )
        dao.upsertSchedules(
            listOf(
                ReminderScheduleEntity(
                    scheduleId = "sched-1",
                    reminderId = "bill-1",
                    triggerEpochMillis = now - 2 * dayMs,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
        // Current-cycle payment for bill-1 (should be summed) + prior-cycle payment (must be ignored)
        dao.insertReminderPaymentsIgnoreConflict(
            listOf(
                ReminderPaymentEntity(
                    paymentId = "pay-current",
                    reminderId = "bill-1",
                    amountPaise = 50_000L,
                    paidAtEpochMillis = now - 10_000L,
                    sourceType = ReminderPaymentSource.MANUAL,
                    cycleEventEpochMillis = now - 2 * dayMs,
                    createdAtEpochMillis = now - 10_000L,
                ),
                ReminderPaymentEntity(
                    paymentId = "pay-prior-cycle",
                    reminderId = "bill-1",
                    amountPaise = 150_000L,
                    paidAtEpochMillis = now - 30 * dayMs,
                    sourceType = ReminderPaymentSource.MANUAL,
                    cycleEventEpochMillis = now - 32 * dayMs,
                    createdAtEpochMillis = now - 30 * dayMs,
                ),
            ),
        )
    }

    private suspend fun suppressSourceMessageInVault(
        sourceProviderId: Long,
        now: Long,
    ) {
        val messageMetaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 77L,
                    address = "BANK",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = "BANK",
                    previewSummary = "Bill",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        db.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = messageMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = sourceProviderId,
                suppressedProviderUri = "content://sms/$sourceProviderId",
                envelopeFingerprint = "fp-sms-$sourceProviderId",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = now,
            ),
        )
    }

    private suspend fun seedBenchmarkDataset(
        dao: ReminderScheduleDao,
        now: Long,
        dayMs: Long,
    ) {
        val reminders = ArrayList<ReminderEntity>(510)
        val schedules = ArrayList<ReminderScheduleEntity>(510)
        for (i in 1..5) {
            reminders += sampleBill("active-bill-$i", ReminderStatus.ACTIVE, "Active Bill $i", now + i * dayMs, i * 100_000L)
        }
        for (i in 1..300) {
            val id = "completed-bill-$i"
            reminders += sampleBill(id, ReminderStatus.COMPLETED, "Completed Bill $i", now - i * dayMs, 50_000L)
            schedules +=
                ReminderScheduleEntity(
                    scheduleId = "sched-$id",
                    reminderId = id,
                    triggerEpochMillis = now - i * dayMs,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
        }
        for (i in 1..200) {
            val id = "suggested-travel-$i"
            reminders +=
                sampleBill(id, ReminderStatus.SUGGESTED, "Suggested Travel $i", now + i * dayMs, null)
                    .copy(reminderType = ReminderType.TRAVEL.name)
            schedules +=
                ReminderScheduleEntity(
                    scheduleId = "sched-$id",
                    reminderId = id,
                    triggerEpochMillis = now + i * dayMs,
                    exactAlarmGranted = false,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
        }
        dao.upsertRemindersWithSchedulesBatch(reminders, schedules)
    }

    private fun sampleBill(
        id: String,
        status: ReminderStatus,
        title: String,
        dueEpochMs: Long,
        amountPaise: Long?,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = id,
            sourceMessageId = null,
            reminderType = ReminderType.BILL.name,
            title = title,
            eventEpochMillis = dueEpochMs,
            amountPaise = amountPaise,
            status = status.name,
            createdAtEpochMillis = 1_750_000_000_000L,
            updatedAtEpochMillis = 1_750_000_000_000L,
        )
}
