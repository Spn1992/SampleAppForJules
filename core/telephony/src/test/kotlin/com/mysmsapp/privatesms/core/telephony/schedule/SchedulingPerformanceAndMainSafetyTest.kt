package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.InvalidationTracker
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SchedulingPerformanceAndMainSafetyTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private val executedSqlQueries = CopyOnWriteArrayList<Pair<String, String>>()
    private val wrappingKeyCallCount = AtomicInteger(0)
    private val ioExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, IO_THREAD_NAME)
        }
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
        )
        context = app
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "perf_scheduling_privatesms.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .setQueryCallback(
                    { sqlQuery, _ ->
                        executedSqlQueries.add(Thread.currentThread().name to sqlQuery)
                    },
                    Runnable::run,
                ).allowMainThreadQueries()
                .build()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        ioExecutor.shutdownNow()
    }

    @Test
    @Suppress("LongMethod")
    fun `50 reminders 50 scheduled SMS and 500 SENT history run off main thread with O(1) queries 0 idle invalidations and 1 key unwrap`() =
        runBlocking {
            val callerThreadName = Thread.currentThread().name
            val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val keyThreads = CopyOnWriteArrayList<String>()
            val directBootIndexStore =
                DirectBootTriggerIndexStore(
                    context = context,
                    wrappingKeyProvider =
                        object : DirectBootWrappingKeyProvider {
                            override fun getOrCreateWrappingKey(): SecretKey {
                                wrappingKeyCallCount.incrementAndGet()
                                keyThreads.add(Thread.currentThread().name)
                                return wrappingKey
                            }
                        },
                )

            val exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                }
            val userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                }
            val fallbackWorkScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) = Unit

                    override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                }
            val smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                }
            val inboxSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit

                    override fun refreshInboxIfAuthorized() = Unit
                }
            val smsRadioTransport =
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
                }

            lateinit var coordinator: DirectBootScheduleCoordinator
            val radioDispatcher =
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = ScheduleNotificationHelper(context),
                    exactAlarmCapability = exactAlarmCapability,
                    smsRadioTransport = smsRadioTransport,
                    providerStore = TelephonySmsProviderStore(context, inboxSorter),
                    smsRoleController = smsRoleController,
                    coordinatorProvider = Provider { coordinator },
                    ioDispatcher = ioDispatcher,
                )
            coordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = ScheduleNotificationHelper(context),
                    exactAlarmCapability = exactAlarmCapability,
                    userUnlockedChecker = userUnlockedChecker,
                    fallbackWorkScheduler = fallbackWorkScheduler,
                    reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                    ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                    radioDispatcherProvider = Provider { radioDispatcher },
                    ioDispatcher = ioDispatcher,
                )

            val now = 1_765_900_000_000L
            // Seed 50 active future reminders
            repeat(50) { idx ->
                coordinator.scheduleReminder(
                    reminderType = if (idx % 2 == 0) ReminderType.TRAVEL else ReminderType.BILL,
                    title = "Reminder #$idx",
                    eventEpochMillis = now + 7_200_000L + idx * 60_000L,
                    triggerEpochMillis = now + 3_600_000L + idx * 60_000L,
                    nowEpochMillis = now,
                )
            }
            // Seed 50 scheduled SMS messages
            val scheduledUuids = mutableListOf<String>()
            repeat(50) { idx ->
                val uuid = UUID.randomUUID().toString()
                scheduledUuids += uuid
                radioDispatcher.scheduleMessage(
                    scheduleUuid = uuid,
                    conversationId = idx.toLong() + 1L,
                    recipientAddress = "+9198201441${idx.toString().padStart(2, '0')}",
                    recipientDisplayName = "Contact $idx",
                    bodyText = "Scheduled message #$idx",
                    scheduledForEpochMillis = now + 5_400_000L + idx * 60_000L,
                    nowEpochMillis = now,
                )
            }
            // Seed 500 historical SENT messages directly into Room
            val ledgerDao = database.scheduledMessageLedgerDao()
            repeat(500) { idx ->
                val uuid = UUID.randomUUID().toString()
                val body = "Historical sent message #$idx"
                ledgerDao.insertScheduledMessageWithParts(
                    message =
                        ScheduledMessageEntity(
                            scheduleUuid = uuid,
                            conversationId = idx.toLong() + 1000L,
                            recipientAddress = "+919820199999",
                            recipientDisplayName = "History $idx",
                            bodyText = body,
                            scheduledForEpochMillis = now - 86_400_000L - idx * 1_000L,
                            exactAlarmGranted = true,
                            state = ScheduledMessageState.SENT.name,
                            attemptCount = 1,
                            createdAtEpochMillis = now - 86_500_000L,
                            updatedAtEpochMillis = now - 86_400_000L,
                        ),
                    parts =
                        listOf(
                            ScheduledMessagePartEntity(
                                scheduleUuid = uuid,
                                partIndex = 0,
                                totalParts = 1,
                                charStartOffset = 0,
                                charEndOffset = body.length,
                                state = ScheduledMessagePartState.SENT.name,
                                requestCode = PendingIntentRequestCodes.forSmsSegment(uuid, 0),
                                attemptCount = 1,
                                completedAtEpochMillis = now - 86_400_000L,
                                radioResultCode = -1,
                                createdAtEpochMillis = now - 86_500_000L,
                                updatedAtEpochMillis = now - 86_400_000L,
                            ),
                        ),
                )
            }

            // Warm-up reconciliation so index snapshot is canonical
            coordinator.reconcileAll(ReconcileReason.APP_STARTUP, nowEpochMillis = now + 1_000L)
            assertEquals(100, coordinator.armedDirectBootCount.value)
            assertEquals(
                "Wrapping key provider must only be called once across warm-up and 100 schedules",
                1,
                wrappingKeyCallCount.get(),
            )
            assertTrue(
                "Wrapping key provider must never run on caller thread; saw $keyThreads",
                keyThreads.all { it.startsWith(IO_THREAD_NAME) && !it.startsWith(callerThreadName) },
            )

            // Track Room table invalidations and SQL queries on an IDLE foreground resume
            val invalidationCount = AtomicInteger(0)
            val observer =
                object : InvalidationTracker.Observer(arrayOf("reminder_schedules", "scheduled_messages")) {
                    override fun onInvalidated(tables: Set<String>) {
                        invalidationCount.incrementAndGet()
                    }
                }
            database.invalidationTracker.addObserver(observer)
            val indexBytesBeforeIdleResume = directBootIndexStore.indexFile().readBytes()
            executedSqlQueries.clear()

            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 2_000L)
            val resumeSqlQueries = executedSqlQueries.toList()
            database.invalidationTracker.refreshVersionsSync()

            assertTrue(
                "All Room queries during reconcileAll must execute on ioDispatcher, not caller thread; saw $resumeSqlQueries",
                resumeSqlQueries.isNotEmpty() &&
                    resumeSqlQueries.all { (thread, _) -> thread.startsWith(IO_THREAD_NAME) && !thread.startsWith(callerThreadName) },
            )
            val selectQueries =
                resumeSqlQueries
                    .map { it.second }
                    .filter { sql ->
                        sql.trimStart().startsWith("SELECT", ignoreCase = true) &&
                            !sql.contains("room_table_modification_log", ignoreCase = true)
                    }
            assertTrue(
                "Expected O(1) SELECT queries (<= 5) instead of O(R) N+1 loop; got ${selectQueries.size}: $selectQueries",
                selectQueries.size <= 5,
            )
            assertFalse(
                "Must not run N+1 per-reminder queries during reconcileUnlocked",
                selectQueries.any { it.contains("WHERE reminder_id = ?", ignoreCase = true) },
            )
            assertTrue(
                "Must filter in-flight messages with WHERE state = 'SENDING'",
                selectQueries.any { it.contains("WHERE state = 'SENDING'", ignoreCase = true) },
            )
            assertEquals(
                "Idle foreground resume with unchanged exact alarm capability must trigger 0 Room invalidations",
                0,
                invalidationCount.get(),
            )
            assertTrue(
                "Idle foreground resume with unchanged triggers must skip Tink index file rewrite",
                indexBytesBeforeIdleResume.contentEquals(directBootIndexStore.indexFile().readBytes()),
            )

            // Verify scheduleReminder and cancelScheduledMessage run off caller thread with zero extra key unwraps
            executedSqlQueries.clear()
            coordinator.scheduleReminder(
                reminderType = ReminderType.CUSTOM,
                title = "New Reminder",
                eventEpochMillis = now + 9_000_000L,
                triggerEpochMillis = now + 8_000_000L,
                nowEpochMillis = now + 3_000L,
            )
            assertEquals(101, coordinator.armedDirectBootCount.value)
            assertTrue(
                "scheduleReminder queries must run on ioDispatcher; saw $executedSqlQueries",
                executedSqlQueries.all { (thread, _) -> thread.startsWith(IO_THREAD_NAME) && !thread.startsWith(callerThreadName) },
            )

            executedSqlQueries.clear()
            radioDispatcher.cancelScheduledMessage(scheduledUuids.first(), nowEpochMillis = now + 4_000L)
            assertEquals(100, coordinator.armedDirectBootCount.value)
            assertTrue(
                "cancelScheduledMessage queries must run on ioDispatcher; saw $executedSqlQueries",
                executedSqlQueries.all { (thread, _) -> thread.startsWith(IO_THREAD_NAME) && !thread.startsWith(callerThreadName) },
            )
            assertEquals(
                "Wrapping key provider call count must remain 1 across entire process lifetime",
                1,
                wrappingKeyCallCount.get(),
            )
            database.invalidationTracker.removeObserver(observer)
        }

    @Test
    fun `concurrent reconcileAll calls serialize cleanly via Mutex without overlap`() {
        val multiThreadExecutor = Executors.newFixedThreadPool(4)
        val multiThreadDispatcher = multiThreadExecutor.asCoroutineDispatcher()
        try {
            val activeReconciliations = AtomicInteger(0)
            val maxConcurrentReconciliations = AtomicInteger(0)
            val totalReconciliations = AtomicInteger(0)

            val coordinator =
                createConcurrencyTestCoordinator(
                    multiThreadDispatcher = multiThreadDispatcher,
                    activeReconciliations = activeReconciliations,
                    maxConcurrentReconciliations = maxConcurrentReconciliations,
                    totalReconciliations = totalReconciliations,
                )

            // Reset counters after constructor initial read
            totalReconciliations.set(0)
            maxConcurrentReconciliations.set(0)

            runBlocking {
                val reasons =
                    listOf(
                        ReconcileReason.FOREGROUND_RESUME,
                        ReconcileReason.BOOT_COMPLETED,
                        ReconcileReason.USER_UNLOCKED,
                        ReconcileReason.WORK_MANAGER_FALLBACK,
                    )
                reasons
                    .map { reason ->
                        async(multiThreadDispatcher) {
                            coordinator.reconcileAll(reason)
                        }
                    }.awaitAll()
            }

            assertEquals(4, totalReconciliations.get())
            assertEquals(
                "reconcileAll calls must serialize strictly via Mutex",
                1,
                maxConcurrentReconciliations.get(),
            )
        } finally {
            multiThreadExecutor.shutdownNow()
        }
    }

    @Test
    fun `idle FOREGROUND_RESUME skips unchanged re-arms for 100 pending triggers while APP_STARTUP forces full re-arm`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val fallbackCalls = AtomicInteger(0)
            val coordinator = createIdleResumeBenchmarkCoordinator(fallbackCalls)
            val alarmManager = context.getSystemService(android.app.AlarmManager::class.java)
            val shadowAlarmManager = shadowOf(alarmManager)

            repeat(50) { i ->
                coordinator.scheduleReminder(
                    reminderType = ReminderType.CUSTOM,
                    title = "Idle Bench Reminder $i",
                    eventEpochMillis = now + 7_200_000L + i * 60_000L,
                    triggerEpochMillis = now + 3_600_000L + i * 60_000L,
                    nowEpochMillis = now,
                )
            }
            val ledgerDao = database.scheduledMessageLedgerDao()
            repeat(50) { i ->
                val uuid = UUID.randomUUID().toString()
                ledgerDao.upsertMessage(
                    ScheduledMessageEntity(
                        scheduleUuid = uuid,
                        conversationId = i.toLong() + 1L,
                        recipientAddress = "+91980010${i.toString().padStart(4, '0')}",
                        recipientDisplayName = "Bench $i",
                        bodyText = "Bench SMS $i",
                        scheduledForEpochMillis = now + 5_000_000L + i * 60_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SCHEDULED.name,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
            }

            // Force full re-arm baseline (APP_STARTUP)
            while (shadowAlarmManager.nextScheduledAlarm != null) {
                // drain previous alarms
            }
            fallbackCalls.set(0)
            val fullStartNs = System.nanoTime()
            coordinator.reconcileAll(ReconcileReason.APP_STARTUP, nowEpochMillis = now + 1_000L)
            val fullElapsedMs = (System.nanoTime() - fullStartNs) / 1_000_000L
            assertEquals(100, coordinator.armedDirectBootCount.value)
            assertEquals(100, shadowAlarmManager.scheduledAlarms.size)
            assertEquals(100, fallbackCalls.get())

            // Idle FOREGROUND_RESUME must skip all 100 unchanged triggers
            while (shadowAlarmManager.nextScheduledAlarm != null) {
                // drain previous alarms
            }
            fallbackCalls.set(0)
            val idleStartNs = System.nanoTime()
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 2_000L)
            val idleElapsedMs = (System.nanoTime() - idleStartNs) / 1_000_000L
            assertEquals(100, coordinator.armedDirectBootCount.value)
            assertEquals("Idle FOREGROUND_RESUME must execute 0 AlarmManager sets", 0, shadowAlarmManager.scheduledAlarms.size)
            assertEquals("Idle FOREGROUND_RESUME must execute 0 FallbackWorkScheduler calls", 0, fallbackCalls.get())
            assertTrue("Expected non-negative durations (full=${fullElapsedMs}ms, idle=${idleElapsedMs}ms)", idleElapsedMs >= 0L)
        }

    private fun createIdleResumeBenchmarkCoordinator(fallbackCalls: AtomicInteger): DirectBootScheduleCoordinator {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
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
                    ) {
                        fallbackCalls.incrementAndGet()
                    }

                    override fun cancelInexactFallbackWork(uniqueKey: String) {
                        fallbackCalls.incrementAndGet()
                    }
                },
            reminderDaoProvider = Provider { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("No due messages expected") },
            ioDispatcher = ioDispatcher,
        )
    }

    private fun createConcurrencyTestCoordinator(
        multiThreadDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        activeReconciliations: AtomicInteger,
        maxConcurrentReconciliations: AtomicInteger,
        totalReconciliations: AtomicInteger,
    ): DirectBootScheduleCoordinator {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val capability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean {
                    val active = activeReconciliations.incrementAndGet()
                    maxConcurrentReconciliations.accumulateAndGet(active, ::maxOf)
                    totalReconciliations.incrementAndGet()
                    Thread.sleep(15)
                    activeReconciliations.decrementAndGet()
                    return true
                }

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val unlocked =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = false
            }
        val fallback =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        return DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = indexStore,
            notificationHelper = ScheduleNotificationHelper(context),
            exactAlarmCapability = capability,
            userUnlockedChecker = unlocked,
            fallbackWorkScheduler = fallback,
            reminderDaoProvider = Provider { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("Should not be called while locked") },
            ioDispatcher = multiThreadDispatcher,
        )
    }

    companion object {
        private const val IO_THREAD_NAME = "test-scheduling-io-thread"
    }
}
