package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ChunkedReminderLookupSchedulingTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
        )
        context = app
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        notificationHelper = ScheduleNotificationHelper(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `scheduleExtractedReminders chunks getRemindersByIds over 500 IDs, preserves statuses and createdAt, and never scans all`() =
        runTest {
            val seedNow = 1_765_000_000_000L
            val batchNow = 1_766_000_000_000L
            val completedId = deterministicUuid("chunk-rem-0")
            val dismissedId = deterministicUuid("chunk-rem-1")
            val activeUpdateId = deterministicUuid("chunk-rem-505")

            val realDao = database.reminderScheduleDao()
            realDao.upsertReminders(
                listOf(
                    seedReminderEntity(completedId, "Completed Bill", ReminderStatus.COMPLETED, seedNow),
                    seedReminderEntity(dismissedId, "Dismissed Bill", ReminderStatus.DISMISSED, seedNow),
                    seedReminderEntity(activeUpdateId, "Original Active Bill", ReminderStatus.ACTIVE, seedNow),
                ),
            )

            val spyDao = SpyChunkingReminderScheduleDao(realDao)
            val coordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability =
                        object : ExactAlarmCapability {
                            override fun canScheduleExactAlarms(): Boolean = true

                            override fun createRequestExactAlarmIntent(): Intent = Intent()
                        },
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
                    reminderDaoProvider = Provider<ReminderScheduleDao> { spyDao },
                    ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                    radioDispatcherProvider = Provider { error("Not used in reminder tests") },
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            val totalRequests = 520
            val requests =
                (0 until totalRequests).map { idx ->
                    val id = deterministicUuid("chunk-rem-$idx")
                    ExtractedReminderRequest(
                        reminderId = id.uppercase(),
                        sourceMessageId = 2_000L + idx,
                        reminderType = ReminderType.BILL,
                        title = "Updated Reminder #$idx",
                        providerName = "Provider",
                        eventEpochMillis = batchNow + (idx + 2) * 60_000L,
                        triggerEpochMillisList = listOf(batchNow + (idx + 1) * 60_000L),
                        status = ReminderStatus.SUGGESTED,
                    )
                }

            coordinator.scheduleExtractedReminders(
                requests =
                    requests.map { req ->
                        if (req.reminderId.equals(activeUpdateId, ignoreCase = true)) {
                            req.copy(status = ReminderStatus.ACTIVE)
                        } else {
                            req
                        }
                    },
                nowEpochMillis = batchNow,
            )

            assertEquals(
                "observeAllRemindersWithSchedules must never be called by scheduleExtractedReminders",
                0,
                spyDao.observeAllCalls.get(),
            )
            assertEquals(
                "Expected 2 chunked getRemindersByIds queries for 520 unique IDs (500 + 20)",
                listOf(500, 20),
                spyDao.chunkSizes.toList(),
            )

            val completed = realDao.getReminderWithSchedules(completedId)?.reminder
            assertNotNull(completed)
            assertEquals(ReminderStatus.COMPLETED.name, completed!!.status)
            assertEquals("Completed Bill", completed.title)

            val dismissed = realDao.getReminderWithSchedules(dismissedId)?.reminder
            assertNotNull(dismissed)
            assertEquals(ReminderStatus.DISMISSED.name, dismissed!!.status)
            assertEquals("Dismissed Bill", dismissed.title)

            val updatedActive = realDao.getReminderWithSchedules(activeUpdateId)?.reminder
            assertNotNull(updatedActive)
            assertEquals(ReminderStatus.ACTIVE.name, updatedActive!!.status)
            assertEquals("Updated Reminder #505", updatedActive.title)
            assertEquals(
                "Existing createdAtEpochMillis must be preserved on update",
                seedNow,
                updatedActive.createdAtEpochMillis,
            )
        }

    private fun deterministicUuid(seed: String): String = UUID.nameUUIDFromBytes(seed.toByteArray()).toString().lowercase()

    private fun seedReminderEntity(
        id: String,
        title: String,
        status: ReminderStatus,
        timestampMillis: Long,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = id,
            sourceMessageId = 1L,
            reminderType = ReminderType.BILL.name,
            title = title,
            providerName = "Seed",
            eventEpochMillis = timestampMillis + 3_600_000L,
            status = status.name,
            createdAtEpochMillis = timestampMillis,
            updatedAtEpochMillis = timestampMillis,
        )

    private class SpyChunkingReminderScheduleDao(
        private val delegate: ReminderScheduleDao,
    ) : ReminderScheduleDao by delegate {
        val observeAllCalls = AtomicInteger(0)
        val chunkSizes = CopyOnWriteArrayList<Int>()

        override fun observeAllRemindersWithSchedules(): Flow<List<ReminderWithSchedules>> {
            observeAllCalls.incrementAndGet()
            return delegate.observeAllRemindersWithSchedules()
        }

        override suspend fun getRemindersByIds(reminderIds: List<String>): List<ReminderEntity> {
            chunkSizes.add(reminderIds.size)
            return delegate.getRemindersByIds(reminderIds)
        }
    }
}
