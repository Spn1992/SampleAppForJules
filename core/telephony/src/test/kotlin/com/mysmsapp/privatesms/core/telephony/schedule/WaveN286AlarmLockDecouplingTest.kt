package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class WaveN286AlarmLockDecouplingTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper
    private lateinit var exactAlarmCapability: MutableExactAlarmCapability
    private lateinit var userUnlockedChecker: MutableUserUnlockedChecker
    private lateinit var fallbackWorkScheduler: RecordingFallbackWorkScheduler

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context = app
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "wave_n286_alarm_lock_decoupling.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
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
        notificationHelper = ScheduleNotificationHelper(context)
        exactAlarmCapability = MutableExactAlarmCapability(allowed = true)
        userUnlockedChecker = MutableUserUnlockedChecker(unlocked = true)
        fallbackWorkScheduler = RecordingFallbackWorkScheduler()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `onAlarmTriggered for unrelated item B completes immediately while reconcileAll stalls on item A`() =
        runBlocking {
            val now = 1_766_000_000_000L
            val scheduleIdA = "11111111-1111-4111-8111-1111111111a1"
            val scheduleIdB = "22222222-2222-4222-8222-2222222222b2"

            insertReminderAndSchedule(
                scheduleId = scheduleIdA,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = now - 2_000L,
                nowEpochMillis = now - 60_000L,
            )
            insertReminderAndSchedule(
                scheduleId = scheduleIdB,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = now - 1_000L,
                nowEpochMillis = now - 60_000L,
            )

            val itemAStalledInReconcile = CompletableDeferred<Unit>()
            val releaseItemA = CompletableDeferred<Unit>()
            val reconcileFinished = AtomicBoolean(false)

            val baseDao = database.reminderScheduleDao()
            val stallingDao =
                object : ReminderScheduleDao by baseDao {
                    override suspend fun getScheduleById(scheduleId: String): ReminderScheduleEntity? {
                        if (scheduleId.equals(scheduleIdA, ignoreCase = true)) {
                            itemAStalledInReconcile.complete(Unit)
                            releaseItemA.await()
                        }
                        return baseDao.getScheduleById(scheduleId)
                    }
                }

            val executor = Executors.newFixedThreadPool(2)
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val coordinator =
                    createCoordinator(
                        reminderDaoProvider = Provider { stallingDao },
                        ioDispatcher = dispatcher,
                    )

                val reconcileJob =
                    async(dispatcher) {
                        coordinator.reconcileAll(
                            reason = ReconcileReason.FOREGROUND_RESUME,
                            nowEpochMillis = now,
                        )
                        reconcileFinished.set(true)
                    }

                withTimeout(2_000L) {
                    itemAStalledInReconcile.await()
                }

                // Item B alarm must complete immediately while reconcileAll is still stalled on Item A.
                // If reconcileMutex.withLock were held by onAlarmTriggered, this would time out / deadlock.
                withTimeout(2_000L) {
                    coordinator.onAlarmTriggered(
                        itemType = DirectBootItemType.BILL_REMINDER,
                        scheduleUuid = scheduleIdB,
                        nowEpochMillis = now,
                    )
                }

                assertFalse(
                    "onAlarmTriggered(item B) must complete before reconcileAll finishes item A",
                    reconcileFinished.get(),
                )
                assertNotNull(
                    "Item B must already be marked fired while reconcileAll is still stalled on item A",
                    baseDao.getScheduleById(scheduleIdB)?.firedAtEpochMillis,
                )

                releaseItemA.complete(Unit)
                reconcileJob.await()

                assertTrue(reconcileFinished.get())
                assertNotNull(baseDao.getScheduleById(scheduleIdA)?.firedAtEpochMillis)
                val notificationManager = context.getSystemService(NotificationManager::class.java)
                assertEquals(2, shadowOf(notificationManager).allNotifications.size)
            } finally {
                releaseItemA.complete(Unit)
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `locked-mode onAlarmTriggered racing with reconcileAll posts single redacted alert without touching CE DAOs`() =
        runBlocking {
            val now = 1_766_000_100_000L
            val scheduleId = "33333333-3333-4333-8333-333333333301"
            userUnlockedChecker.unlocked = false

            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleId,
                    triggerEpochMillis = now - 1_000L,
                    itemType = DirectBootItemType.TRAVEL_REMINDER,
                ),
                now - 60_000L,
            )

            val executor = Executors.newFixedThreadPool(2)
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val coordinator =
                    DirectBootScheduleCoordinator(
                        context = context,
                        directBootIndexStore = directBootIndexStore,
                        notificationHelper = notificationHelper,
                        exactAlarmCapability = exactAlarmCapability,
                        userUnlockedChecker = userUnlockedChecker,
                        fallbackWorkScheduler = fallbackWorkScheduler,
                        reminderDaoProvider =
                            Provider {
                                error("Credential-encrypted ReminderScheduleDao must not be dereferenced while locked")
                            },
                        ledgerDaoProvider =
                            Provider {
                                error("Credential-encrypted ScheduledMessageLedgerDao must not be dereferenced while locked")
                            },
                        radioDispatcherProvider =
                            Provider {
                                error("Credential-encrypted ScheduledSmsRadioDispatcher must not be dereferenced while locked")
                            },
                        ioDispatcher = dispatcher,
                    )

                val alarmJob =
                    async(dispatcher) {
                        coordinator.onAlarmTriggered(
                            itemType = DirectBootItemType.TRAVEL_REMINDER,
                            scheduleUuid = scheduleId,
                            nowEpochMillis = now,
                        )
                    }
                val reconcileJob =
                    async(dispatcher) {
                        coordinator.reconcileAll(
                            reason = ReconcileReason.LOCKED_BOOT_COMPLETED,
                            nowEpochMillis = now,
                        )
                    }
                awaitAll(alarmJob, reconcileJob)

                val notificationManager = context.getSystemService(NotificationManager::class.java)
                val notifications = shadowOf(notificationManager).allNotifications
                assertEquals(
                    "postPreUnlockRedactedAlert must fire exactly once across locked race",
                    1,
                    notifications.size,
                )
                val updatedEntry = directBootIndexStore.readEntries().single()
                assertTrue(updatedEntry.firedWhileLocked)
            } finally {
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `SCHEDULED_SMS onAlarmTriggered racing with reconcileAll dispatches due SMS exactly once`() =
        runBlocking {
            val now = 1_766_000_200_000L
            val scheduleUuid = "44444444-4444-4444-8444-444444444401"

            val sendCalls = AtomicInteger(0)
            val enteredFirstLookup = CompletableDeferred<Unit>()
            val baseLedgerDao = database.scheduledMessageLedgerDao()
            val delayingLedgerDao =
                object : ScheduledMessageLedgerDao by baseLedgerDao {
                    override suspend fun getWithParts(scheduleUuid: String): ScheduledMessageWithParts? {
                        val row = baseLedgerDao.getWithParts(scheduleUuid)
                        enteredFirstLookup.complete(Unit)
                        delay(40L)
                        return row
                    }
                }

            val smsRadioTransport =
                object : SmsRadioTransport {
                    override fun sendSinglePart(
                        subId: Int?,
                        recipientAddress: String,
                        text: String,
                        sentIntent: PendingIntent,
                    ) {
                        sendCalls.incrementAndGet()
                    }

                    override fun sendMultipart(
                        subId: Int?,
                        recipientAddress: String,
                        parts: List<String>,
                        sentIntents: List<PendingIntent>,
                    ) {
                        sendCalls.incrementAndGet()
                    }
                }

            val executor = Executors.newFixedThreadPool(2)
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                lateinit var coordinator: DirectBootScheduleCoordinator
                val radioDispatcher =
                    ScheduledSmsRadioDispatcher(
                        context = context,
                        ledgerDaoProvider = Provider { delayingLedgerDao },
                        directBootIndexStore = directBootIndexStore,
                        notificationHelper = notificationHelper,
                        exactAlarmCapability = exactAlarmCapability,
                        smsRadioTransport = smsRadioTransport,
                        providerStore = TelephonySmsProviderStore(context, NoOpBackgroundInboxSorter()),
                        smsRoleController = AlwaysAuthorizedSmsRoleController(context.packageName),
                        coordinatorProvider = Provider { coordinator },
                        ioDispatcher = dispatcher,
                    )
                coordinator =
                    createCoordinator(
                        ledgerDaoProvider = Provider { delayingLedgerDao },
                        radioDispatcherProvider = Provider { radioDispatcher },
                        ioDispatcher = dispatcher,
                    )

                radioDispatcher.scheduleMessage(
                    scheduleUuid = scheduleUuid,
                    conversationId = 10L,
                    recipientAddress = "+15551234567",
                    recipientDisplayName = "Alice",
                    bodyText = "Scheduled SMS race test",
                    scheduledForEpochMillis = now - 1_000L,
                    nowEpochMillis = now - 60_000L,
                )

                val alarmJob =
                    async(dispatcher) {
                        coordinator.onAlarmTriggered(
                            itemType = DirectBootItemType.SCHEDULED_SMS,
                            scheduleUuid = scheduleUuid,
                            nowEpochMillis = now,
                        )
                    }
                val reconcileJob =
                    async(dispatcher) {
                        enteredFirstLookup.await()
                        coordinator.reconcileAll(
                            reason = ReconcileReason.FOREGROUND_RESUME,
                            nowEpochMillis = now,
                        )
                    }
                awaitAll(alarmJob, reconcileJob)

                assertEquals("Scheduled SMS must be dispatched exactly once", 1, sendCalls.get())
                assertTrue(
                    "Dispatched SMS entry must be removed from Direct Boot index",
                    directBootIndexStore.readEntries().none {
                        it.itemType == DirectBootItemType.SCHEDULED_SMS &&
                            it.scheduleUuid.equals(scheduleUuid, ignoreCase = true)
                    },
                )
            } finally {
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `reconcileUnlocked merge does not re-add entry concurrently fired and removed by onAlarmTriggered`() =
        runBlocking {
            val reconcileNow = 1_766_000_300_000L
            val alarmNow = reconcileNow + 10_000L
            val scheduleIdA = "55555555-5555-4555-8555-5555555555a1"
            val scheduleIdB = "55555555-5555-4555-8555-5555555555b2"

            // Item A is due during reconcileNow (used to pause reconcileUnlocked mid-pass).
            insertReminderAndSchedule(
                scheduleId = scheduleIdA,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = reconcileNow - 1_000L,
                nowEpochMillis = reconcileNow - 60_000L,
            )
            // Item B is NOT due at reconcileNow, so reconcileUnlocked adds B to activeDirectBootEntries,
            // but Item B IS due at alarmNow when onAlarmTriggered fires mid-reconciliation.
            insertReminderAndSchedule(
                scheduleId = scheduleIdB,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = reconcileNow + 5_000L,
                nowEpochMillis = reconcileNow - 60_000L,
            )
            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleIdB,
                    triggerEpochMillis = reconcileNow + 5_000L,
                    itemType = DirectBootItemType.BILL_REMINDER,
                ),
                reconcileNow - 60_000L,
            )

            val pausedMidReconcile = CompletableDeferred<Unit>()
            val resumeReconcile = CompletableDeferred<Unit>()
            val baseDao = database.reminderScheduleDao()
            val pausingDao =
                object : ReminderScheduleDao by baseDao {
                    override suspend fun getScheduleById(scheduleId: String): ReminderScheduleEntity? {
                        if (scheduleId.equals(scheduleIdA, ignoreCase = true)) {
                            pausedMidReconcile.complete(Unit)
                            resumeReconcile.await()
                        }
                        return baseDao.getScheduleById(scheduleId)
                    }
                }

            val executor = Executors.newFixedThreadPool(2)
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val coordinator =
                    createCoordinator(
                        reminderDaoProvider = Provider { pausingDao },
                        ioDispatcher = dispatcher,
                    )

                val reconcileJob =
                    async(dispatcher) {
                        coordinator.reconcileAll(
                            reason = ReconcileReason.FOREGROUND_RESUME,
                            nowEpochMillis = reconcileNow,
                        )
                    }

                withTimeout(2_000L) {
                    pausedMidReconcile.await()
                }

                // Fire Item B mid-reconciliation; onAlarmTriggered removes Item B from directBootIndexStore.
                withTimeout(2_000L) {
                    coordinator.onAlarmTriggered(
                        itemType = DirectBootItemType.BILL_REMINDER,
                        scheduleUuid = scheduleIdB,
                        nowEpochMillis = alarmNow,
                    )
                }

                resumeReconcile.complete(Unit)
                reconcileJob.await()

                val entriesAfterReconcile = directBootIndexStore.readEntries()
                assertNull(
                    "reconcileUnlocked must not re-add Item B after onAlarmTriggered fired and removed it",
                    entriesAfterReconcile.firstOrNull {
                        it.scheduleUuid.equals(scheduleIdB, ignoreCase = true)
                    },
                )
            } finally {
                resumeReconcile.complete(Unit)
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `reconcileUnlocked merge preserves NotDueYet entry re-armed mid-reconciliation and does not cancel its alarm`() =
        runBlocking {
            val now = 1_766_000_400_000L
            val scheduleIdA = "66666666-6666-4666-8666-6666666666a1"
            val scheduleIdB = "66666666-6666-4666-8666-6666666666b2"
            val rearmedTrigger = now + 300_000L

            // Item A is present when reconcileUnlocked reads pendingSchedules (used to pause mid-pass).
            insertReminderAndSchedule(
                scheduleId = scheduleIdA,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = now - 1_000L,
                nowEpochMillis = now - 60_000L,
            )
            // Seed a stale Direct Boot entry for Item B so reconcileUnlocked sees it in currentEntries
            // (making it an orphan candidate if not skipped in cancelOrphanedDirectBootEntries).
            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleIdB,
                    triggerEpochMillis = now - 5_000L,
                    itemType = DirectBootItemType.BILL_REMINDER,
                ),
                now - 60_000L,
            )

            val pausedMidReconcile = CompletableDeferred<Unit>()
            val resumeReconcile = CompletableDeferred<Unit>()
            val baseDao = database.reminderScheduleDao()
            val pausingDao =
                object : ReminderScheduleDao by baseDao {
                    override suspend fun getScheduleById(scheduleId: String): ReminderScheduleEntity? {
                        if (scheduleId.equals(scheduleIdA, ignoreCase = true)) {
                            pausedMidReconcile.complete(Unit)
                            resumeReconcile.await()
                        }
                        return baseDao.getScheduleById(scheduleId)
                    }
                }

            val executor = Executors.newFixedThreadPool(2)
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val coordinator =
                    createCoordinator(
                        reminderDaoProvider = Provider { pausingDao },
                        ioDispatcher = dispatcher,
                    )

                val reconcileJob =
                    async(dispatcher) {
                        coordinator.reconcileAll(
                            reason = ReconcileReason.FOREGROUND_RESUME,
                            nowEpochMillis = now,
                        )
                    }

                withTimeout(2_000L) {
                    pausedMidReconcile.await()
                }

                // Insert Item B AFTER reconcileUnlocked read pendingSchedules so reconcileUnlocked's
                // desiredEntries does not contain Item B. Then trigger an early alarm (NotDueYet)
                // which upserts and re-arms Item B mid-reconciliation.
                insertReminderAndSchedule(
                    scheduleId = scheduleIdB,
                    status = ReminderStatus.ACTIVE,
                    triggerEpochMillis = rearmedTrigger,
                    nowEpochMillis = now,
                )
                withTimeout(2_000L) {
                    coordinator.onAlarmTriggered(
                        itemType = DirectBootItemType.BILL_REMINDER,
                        scheduleUuid = scheduleIdB,
                        nowEpochMillis = now,
                    )
                }

                resumeReconcile.complete(Unit)
                reconcileJob.await()

                val preserved =
                    directBootIndexStore.readEntries().firstOrNull {
                        it.itemType == DirectBootItemType.BILL_REMINDER &&
                            it.scheduleUuid.equals(scheduleIdB, ignoreCase = true)
                    }
                assertNotNull(
                    "reconcileUnlocked must preserve NotDueYet entry re-armed mid-reconciliation",
                    preserved,
                )
                assertEquals(rearmedTrigger, preserved?.triggerEpochMillis)

                val alarmManager = context.getSystemService(AlarmManager::class.java)
                val scheduledAlarms = shadowOf(alarmManager).scheduledAlarms
                assertTrue(
                    "reconcileUnlocked must not cancel the re-armed alarm for Item B",
                    scheduledAlarms.any { it.triggerAtTime == rearmedTrigger },
                )
            } finally {
                resumeReconcile.complete(Unit)
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    private fun createCoordinator(
        reminderDaoProvider: Provider<ReminderScheduleDao> = Provider { database.reminderScheduleDao() },
        ledgerDaoProvider: Provider<ScheduledMessageLedgerDao> = Provider { database.scheduledMessageLedgerDao() },
        radioDispatcherProvider: Provider<ScheduledSmsRadioDispatcher> =
            Provider { error("ScheduledSmsRadioDispatcher not expected in this test") },
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker = userUnlockedChecker,
            fallbackWorkScheduler = fallbackWorkScheduler,
            reminderDaoProvider = reminderDaoProvider,
            ledgerDaoProvider = ledgerDaoProvider,
            radioDispatcherProvider = radioDispatcherProvider,
            ioDispatcher = ioDispatcher,
        )

    private suspend fun insertReminderAndSchedule(
        scheduleId: String,
        status: ReminderStatus,
        triggerEpochMillis: Long,
        nowEpochMillis: Long,
    ) {
        val reminderId = "rem-$scheduleId"
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                reminderType = ReminderType.BILL.name,
                status = status.name,
                title = "Bill reminder $scheduleId",
                providerName = "Acme Utility",
                referenceCode = "INV-286",
                eventEpochMillis = triggerEpochMillis + 3_600_000L,
                amountPaise = 50_000L,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            ),
        )
        database.reminderScheduleDao().upsertSchedule(
            ReminderScheduleEntity(
                scheduleId = scheduleId,
                reminderId = reminderId,
                triggerEpochMillis = triggerEpochMillis,
                snoozedUntilMillis = null,
                exactAlarmGranted = true,
                firedAtEpochMillis = null,
                firedInDirectBoot = false,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            ),
        )
    }

    private class MutableExactAlarmCapability(
        var allowed: Boolean,
    ) : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean = allowed

        override fun createRequestExactAlarmIntent(): Intent = Intent("test.exact.alarm")
    }

    private class MutableUserUnlockedChecker(
        var unlocked: Boolean,
    ) : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean = unlocked
    }

    private class RecordingFallbackWorkScheduler : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) = Unit

        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
    }

    private class NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit
    }

    private class AlwaysAuthorizedSmsRoleController(
        override val packageName: String,
    ) : SmsRoleController {
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }
}
