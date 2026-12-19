package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveG1AppFollowupsTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `merged manifest registers non-exported NotificationActionReceiver for ACTION_DELETE and all contract actions`() {
        assertEquals(
            NotificationActionContract.ACTION_DELETE,
            NotificationActionReceiver.ACTION_DELETE_MESSAGE,
        )
        val pm = context.packageManager
        val actions =
            listOf(
                NotificationActionContract.ACTION_REPLY,
                NotificationActionContract.ACTION_MARK_AS_READ,
                NotificationActionContract.ACTION_DELETE,
                NotificationActionContract.ACTION_COPY_OTP,
                NotificationActionContract.ACTION_COPY_AND_DELETE_OTP,
                NotificationActionContract.ACTION_BLOCK_SENDER,
                NotificationActionContract.ACTION_SNOOZE_REMINDER,
                NotificationActionContract.ACTION_MARK_REMINDER_DONE,
                NotificationActionContract.ACTION_RETRY_SCHEDULED_SMS,
            )
        for (action in actions) {
            val matches =
                pm.queryBroadcastReceivers(
                    Intent(action).setPackage(context.packageName),
                    0,
                )
            val receiver =
                matches.firstOrNull {
                    it.activityInfo.name == NotificationActionContract.ACTION_RECEIVER_CLASS_NAME
                }
            assertTrue("Expected NotificationActionReceiver to handle $action", receiver != null)
            assertFalse(
                "NotificationActionReceiver must remain android:exported=\"false\" for $action",
                receiver!!.activityInfo.exported,
            )
        }
    }

    @Test
    fun `smart-card batch ingestion uses batched reminder DAO lookups and atomic write with zero N+1 queries`() =
        runTest {
            val anchorMs = 1_797_000_000_000L // 2026-12-11
            val countingReminderDao = CountingReminderScheduleDao(db.reminderScheduleDao())
            val unlockChecks = AtomicInteger(0)
            val exactAlarmChecks = AtomicInteger(0)
            val coordinator = buildCoordinator(countingReminderDao, unlockChecks, exactAlarmChecks)
            val passbookRepo = OfflinePassbookRepository(db.passbookDao())
            val ingestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = ScopedInboxRepository(database = db, passbookRepository = passbookRepo),
                    offlinePassbookRepository = passbookRepo,
                    scheduleCoordinator = coordinator,
                    clockMillis = { anchorMs },
                )

            // Seed one pre-existing COMPLETED reminder so batch lookup must respect existing status.
            val completedReminderId =
                UUID
                    .nameUUIDFromBytes("privatesms:smart-card:sms:901:TRAIN".toByteArray())
                    .toString()
                    .lowercase()
            db.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    reminderId = completedReminderId,
                    sourceMessageId = 901L,
                    reminderType = ReminderType.TRAVEL.name,
                    title = "Completed train trip",
                    providerName = "IRCTC",
                    eventEpochMillis = anchorMs + 86_400_000L,
                    amountPaise = null,
                    referenceCode = "8421904412",
                    status = ReminderStatus.COMPLETED.name,
                    createdAtEpochMillis = anchorMs - 1_000L,
                    updatedAtEpochMillis = anchorMs - 1_000L,
                ),
            )
            countingReminderDao.reset()
            unlockChecks.set(0)
            exactAlarmChecks.set(0)

            ingestor.ingestBatch(sampleSmartCardMessages(anchorMs))

            assertEquals(1, unlockChecks.get())
            assertEquals(1, exactAlarmChecks.get())
            assertEquals(1, countingReminderDao.getSuppressedSourceIdsCalls.get())
            assertEquals(1, countingReminderDao.getRemindersByIdsCalls.get())
            assertEquals(1, countingReminderDao.upsertRemindersWithSchedulesBatchCalls.get())
            assertEquals(0, countingReminderDao.getReminderWithSchedulesCalls.get())
            assertEquals(0, countingReminderDao.observeAllRemindersWithSchedulesCalls.get())
            assertEquals(0, countingReminderDao.upsertReminderSingleCalls.get())
            assertEquals(0, countingReminderDao.upsertScheduleSingleCalls.get())

            val persisted = db.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            val byId = persisted.associateBy { it.reminder.reminderId }
            assertEquals(3, persisted.size)
            assertEquals(ReminderStatus.COMPLETED.name, byId.getValue(completedReminderId).reminder.status)
        }

    private fun buildCoordinator(
        reminderDao: ReminderScheduleDao,
        unlockChecks: AtomicInteger,
        exactAlarmChecks: AtomicInteger,
    ): DirectBootScheduleCoordinator {
        val wrappingKey =
            KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        return DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = indexStore,
            notificationHelper = ScheduleNotificationHelper(context),
            exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean {
                        exactAlarmChecks.incrementAndGet()
                        return true
                    }

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                },
            userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean {
                        unlockChecks.incrementAndGet()
                        return true
                    }
                },
            fallbackWorkScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) = Unit

                    override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                },
            reminderDaoProvider = Provider { reminderDao },
            ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("Not used in Wave G1 reminder test") },
        )
    }

    private fun sampleSmartCardMessages(anchorMs: Long): List<IngestedTelephonyMessage> =
        listOf(
            IngestedTelephonyMessage(
                smsId = "sms:901",
                threadId = 91L,
                senderAddress = "AD-IRCTCi-T",
                body =
                    "IRCTC: PNR 8421904412 Train No 12009 Shatabdi Express from Mumbai to Ahmedabad " +
                        "DOJ 16-Dec-2026 06:20 Coach C4 Seat 21 Confirmed.",
                timestampEpochMs = anchorMs,
                formattedTime = "11 Dec",
                simSlot = 0,
                isMms = false,
            ),
            IngestedTelephonyMessage(
                smsId = "sms:902",
                threadId = 92L,
                senderAddress = "AX-AIRIND-S",
                body = "Air India flight update for your BOM to DEL travel on 20 Dec 2026 at 09:30 AM.",
                timestampEpochMs = anchorMs,
                formattedTime = "11 Dec",
                simSlot = 0,
                isMms = false,
            ),
            IngestedTelephonyMessage(
                smsId = "sms:903",
                threadId = 93L,
                senderAddress = "VM-BESCOM-S",
                body = "BESCOM Electricity Bill Rs 1,840 due on 18-Dec-2026 for Account 1234567890.",
                timestampEpochMs = anchorMs,
                formattedTime = "11 Dec",
                simSlot = 0,
                isMms = false,
            ),
        )

    private class CountingReminderScheduleDao(
        private val delegate: ReminderScheduleDao,
    ) : ReminderScheduleDao by delegate {
        val getSuppressedSourceIdsCalls = AtomicInteger(0)
        val getRemindersByIdsCalls = AtomicInteger(0)
        val getReminderWithSchedulesCalls = AtomicInteger(0)
        val observeAllRemindersWithSchedulesCalls = AtomicInteger(0)
        val upsertRemindersWithSchedulesBatchCalls = AtomicInteger(0)
        val upsertReminderSingleCalls = AtomicInteger(0)
        val upsertScheduleSingleCalls = AtomicInteger(0)

        fun reset() {
            getSuppressedSourceIdsCalls.set(0)
            getRemindersByIdsCalls.set(0)
            getReminderWithSchedulesCalls.set(0)
            observeAllRemindersWithSchedulesCalls.set(0)
            upsertRemindersWithSchedulesBatchCalls.set(0)
            upsertReminderSingleCalls.set(0)
            upsertScheduleSingleCalls.set(0)
        }

        override suspend fun getSuppressedSourceMessageIds(sourceMessageIds: List<Long>): List<Long> {
            getSuppressedSourceIdsCalls.incrementAndGet()
            return delegate.getSuppressedSourceMessageIds(sourceMessageIds)
        }

        override suspend fun getRemindersByIds(reminderIds: List<String>): List<ReminderEntity> {
            getRemindersByIdsCalls.incrementAndGet()
            return delegate.getRemindersByIds(reminderIds)
        }

        override suspend fun getReminderWithSchedules(reminderId: String): ReminderWithSchedules? {
            getReminderWithSchedulesCalls.incrementAndGet()
            return delegate.getReminderWithSchedules(reminderId)
        }

        override fun observeAllRemindersWithSchedules(): Flow<List<ReminderWithSchedules>> {
            observeAllRemindersWithSchedulesCalls.incrementAndGet()
            return delegate.observeAllRemindersWithSchedules()
        }

        override suspend fun upsertRemindersWithSchedulesBatch(
            reminders: List<ReminderEntity>,
            schedules: List<ReminderScheduleEntity>,
        ) {
            upsertRemindersWithSchedulesBatchCalls.incrementAndGet()
            delegate.upsertRemindersWithSchedulesBatch(reminders, schedules)
        }

        override suspend fun upsertReminder(reminder: ReminderEntity) {
            upsertReminderSingleCalls.incrementAndGet()
            delegate.upsertReminder(reminder)
        }

        override suspend fun upsertSchedule(schedule: ReminderScheduleEntity) {
            upsertScheduleSingleCalls.incrementAndGet()
            delegate.upsertSchedule(schedule)
        }
    }
}
