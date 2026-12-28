package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class SchedulerViewModelMainSafetyTest {
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, MAIN_THREAD_NAME) }
    private val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, IO_THREAD_NAME) }
    private val defaultExecutor = Executors.newSingleThreadExecutor { Thread(it, DEFAULT_THREAD_NAME) }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    private val defaultDispatcher = defaultExecutor.asCoroutineDispatcher()
    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = ioDispatcher
            override val default: CoroutineDispatcher = defaultDispatcher
            override val main: CoroutineDispatcher = mainDispatcher
        }

    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "scheduler_vm_main_safety.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        drainExecutors()
        Dispatchers.resetMain()
        mainExecutor.shutdown()
        ioExecutor.shutdown()
        defaultExecutor.shutdown()
        mainExecutor.awaitTermination(5, TimeUnit.SECONDS)
        ioExecutor.awaitTermination(5, TimeUnit.SECONDS)
        defaultExecutor.awaitTermination(5, TimeUnit.SECONDS)
        mainExecutor.shutdownNow()
        ioExecutor.shutdownNow()
        defaultExecutor.shutdownNow()
        database.close()
        dbFile.delete()
    }

    @Test
    @Suppress("LongMethod")
    fun `SchedulerViewModel actions never execute radio dispatcher coordinator or index work on the main thread`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val wrappingKeyCalls = AtomicInteger(0)
        val userUnlockedChecks = AtomicInteger(0)
        val observedWorkThreads = CopyOnWriteArrayList<String>()

        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey {
                            wrappingKeyCalls.incrementAndGet()
                            observedWorkThreads.add(Thread.currentThread().name)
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
                override fun isUserUnlocked(): Boolean {
                    userUnlockedChecks.incrementAndGet()
                    observedWorkThreads.add(Thread.currentThread().name)
                    return true
                }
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
                directBootIndexStore = indexStore,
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
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler = fallbackWorkScheduler,
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = ioDispatcher,
            )

        val now = System.currentTimeMillis()
        val scheduleUuid = "11111111-2222-4333-8444-555555555555"
        runBlocking {
            radioDispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 1L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Maa",
                bodyText = "Initial message",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )
        }

        val viewModel =
            SchedulerViewModel(
                ledgerDao = database.scheduledMessageLedgerDao(),
                coordinator = coordinator,
                radioDispatcher = radioDispatcher,
                exactAlarmCapability = exactAlarmCapability,
                appContext = ApplicationProvider.getApplicationContext(),
            )

        val checksBeforeResume = userUnlockedChecks.get()
        runOnMainThread {
            viewModel.onForegroundResume()
        }
        waitForCondition {
            userUnlockedChecks.get() > checksBeforeResume
        }
        drainExecutors()

        runOnMainThread {
            viewModel.onUpdateScheduledMessage(
                scheduleUuid = scheduleUuid,
                bodyText = "Updated message text",
                scheduledForEpochMillis = now + 7_200_000L,
            )
        }
        waitForCondition {
            runBlocking {
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(scheduleUuid)
                    ?.message
                    ?.bodyText ==
                    "Updated message text"
            }
        }
        drainExecutors()

        runOnMainThread {
            viewModel.onCancelScheduledMessage(scheduleUuid)
        }
        waitForCondition {
            coordinator.armedDirectBootCount.value == 0 &&
                runBlocking {
                    database.scheduledMessageLedgerDao().getWithParts(scheduleUuid) == null
                }
        }
        drainExecutors()

        assertTrue(
            "Expected coordinator/dispatcher/index work to run on ioDispatcher",
            observedWorkThreads.isNotEmpty(),
        )
        assertTrue(
            "Coordinator, radio dispatcher, and index work must never run on $MAIN_THREAD_NAME; saw $observedWorkThreads",
            observedWorkThreads.all { it.startsWith(IO_THREAD_NAME) && !it.startsWith(MAIN_THREAD_NAME) },
        )
        assertEquals(
            "DirectBootWrappingKeyProvider must be called strictly once after warm-up",
            1,
            wrappingKeyCalls.get(),
        )
    }

    @Test
    @Suppress("LongMethod")
    fun `search and filter pipeline runs on default dispatcher and skips contacts permission checks on keystrokes`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val now = System.currentTimeMillis()
        runBlocking {
            val dao = database.scheduledMessageLedgerDao()
            dao.upsertMessage(
                createSyntheticMessage(
                    uuid = "uuid-aarav",
                    address = "+15550001111",
                    displayName = "Aarav Mehta",
                    bodyText = "Flight gate update",
                    state = ScheduledMessageState.SCHEDULED,
                    now = now,
                ),
            )
            dao.upsertMessage(
                createSyntheticMessage(
                    uuid = "uuid-priya",
                    address = "+15550002222",
                    displayName = "Priya Patel",
                    bodyText = "Dinner at 8",
                    state = ScheduledMessageState.SENT,
                    now = now + 1_000L,
                ),
            )
        }

        val permissionCheckCount = AtomicInteger(0)
        val permissionCheckThreads = CopyOnWriteArrayList<String>()
        val contactsResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean {
                    permissionCheckCount.incrementAndGet()
                    permissionCheckThreads.add(Thread.currentThread().name)
                    return true
                }

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }

        val filterEvaluations = CopyOnWriteArrayList<FilterEvaluationRecord>()
        val harness = createTestHarness(context)
        val viewModel =
            SchedulerViewModel(
                ledgerDao = database.scheduledMessageLedgerDao(),
                coordinator = harness.coordinator,
                radioDispatcher = harness.radioDispatcher,
                exactAlarmCapability = harness.exactAlarmCapability,
                appContext = context,
                contactsResolver = contactsResolver,
                dispatcherProvider = testDispatcherProvider,
                onFilterEvaluated = { query, statusFilter, threadName, durationNanos ->
                    filterEvaluations.add(
                        FilterEvaluationRecord(
                            query = query,
                            statusFilter = statusFilter,
                            threadName = threadName,
                            durationNanos = durationNanos,
                        ),
                    )
                },
            )

        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val job = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition { !latestState.value.isLoading && latestState.value.totalQueueCount == 2 }
            drainExecutors()

            val permissionChecksAfterInitialLoad = permissionCheckCount.get()
            filterEvaluations.clear()

            // Fire a rapid typing burst on the main thread; searchQuery updates immediately while filtering coalesces.
            runOnMainThread {
                for (prefix in listOf("a", "aa", "aar", "aara", "aarav")) {
                    viewModel.onSearchQueryChange(prefix)
                    assertEquals(prefix, viewModel.searchQuery.value)
                }
            }

            waitForCondition { latestState.value.searchQuery == "aarav" }
            drainExecutors()

            assertEquals(
                "Rapid typing burst must coalesce into 1 debounced background pass; saw $filterEvaluations",
                1,
                filterEvaluations.size,
            )
            assertEquals("aarav", filterEvaluations.single().query)
            assertEquals(listOf("uuid-aarav"), latestState.value.scheduledItems.map { it.scheduleUuid })

            // Chip tap and clear search also run off main thread without triggering permission checks.
            runOnMainThread {
                viewModel.onSelectStatusFilter(SchedulerStatusFilter.UPCOMING)
            }
            waitForCondition { latestState.value.selectedStatusFilter == SchedulerStatusFilter.UPCOMING }

            runOnMainThread {
                viewModel.onClearSearchQuery()
            }
            waitForCondition { latestState.value.searchQuery.isEmpty() }
            drainExecutors()

            assertTrue(
                "All filter passes must run on $DEFAULT_THREAD_NAME and never $MAIN_THREAD_NAME; saw $filterEvaluations",
                filterEvaluations.all {
                    it.threadName.startsWith(DEFAULT_THREAD_NAME) && !it.threadName.startsWith(MAIN_THREAD_NAME)
                },
            )
            assertEquals(
                "Keystrokes, chip taps, and clears must never invoke hasReadContactsPermission()",
                permissionChecksAfterInitialLoad,
                permissionCheckCount.get(),
            )
            assertTrue(
                "hasReadContactsPermission() must never run on $MAIN_THREAD_NAME; saw $permissionCheckThreads",
                permissionCheckThreads.all { !it.startsWith(MAIN_THREAD_NAME) },
            )
        } finally {
            job.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `benchmark 2000-row snapshot 10-keystroke burst confirms zero main-thread filter work and single debounced pass`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val now = System.currentTimeMillis()
        val syntheticRows = buildSynthetic2000RowDataset(now)
        val syntheticSnapshot = buildSynthetic2000RowSnapshot(syntheticRows)
        val keystrokeBurst =
            listOf(
                "r",
                "re",
                "rem",
                "remi",
                "remin",
                "remind",
                "reminde",
                "reminder",
                "reminder ",
                "reminder 1",
            )

        // Baseline (before-fix): synchronous main-thread applySchedulerSearchAndFilter on every keystroke.
        var baselineMainThreadNanos = 0L
        var baselinePassCount = 0
        var baselineFinalState: SchedulerUiState? = null
        runOnMainThread {
            val start = System.nanoTime()
            for (query in keystrokeBurst) {
                baselineFinalState =
                    applySchedulerSearchAndFilter(
                        snapshot = syntheticSnapshot,
                        searchQuery = query,
                        selectedStatusFilter = SchedulerStatusFilter.ALL,
                    )
                baselinePassCount += 1
            }
            baselineMainThreadNanos = System.nanoTime() - start
        }

        val fakeLedgerDao =
            object : ScheduledMessageLedgerDao by database.scheduledMessageLedgerDao() {
                override fun observeAllWithParts(): Flow<List<ScheduledMessageWithParts>> = flowOf(syntheticRows)
            }

        val filterEvaluations = CopyOnWriteArrayList<FilterEvaluationRecord>()
        val harness = createTestHarness(context)
        val viewModel =
            SchedulerViewModel(
                ledgerDao = fakeLedgerDao,
                coordinator = harness.coordinator,
                radioDispatcher = harness.radioDispatcher,
                exactAlarmCapability = harness.exactAlarmCapability,
                appContext = context,
                dispatcherProvider = testDispatcherProvider,
                onFilterEvaluated = { query, statusFilter, threadName, durationNanos ->
                    filterEvaluations.add(
                        FilterEvaluationRecord(
                            query = query,
                            statusFilter = statusFilter,
                            threadName = threadName,
                            durationNanos = durationNanos,
                        ),
                    )
                },
            )

        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val job = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition { !latestState.value.isLoading && latestState.value.totalQueueCount == BENCHMARK_ROW_COUNT }
            drainExecutors()
            filterEvaluations.clear()

            for (query in keystrokeBurst) {
                runOnMainThread {
                    viewModel.onSearchQueryChange(query)
                }
                Thread.sleep(10L)
            }

            waitForCondition { latestState.value.searchQuery == keystrokeBurst.last() }
            drainExecutors()

            val afterFixMainThreadNanos =
                filterEvaluations
                    .filter { it.threadName.startsWith(MAIN_THREAD_NAME) }
                    .sumOf { it.durationNanos }
            val afterFixBackgroundNanos =
                filterEvaluations
                    .filter { it.threadName.startsWith(DEFAULT_THREAD_NAME) }
                    .sumOf { it.durationNanos }

            println(
                "SchedulerSearchBenchmark(rows=$BENCHMARK_ROW_COUNT, keystrokes=${keystrokeBurst.size}): " +
                    "beforeMainMs=${baselineMainThreadNanos / 1_000_000.0}, beforePasses=$baselinePassCount, " +
                    "afterMainMs=${afterFixMainThreadNanos / 1_000_000.0}, " +
                    "afterBgMs=${afterFixBackgroundNanos / 1_000_000.0}, afterPasses=${filterEvaluations.size}",
            )

            assertEquals(10, baselinePassCount)
            assertEquals(
                "After fix, main-thread filter work must be 0ns (0ms); saw $filterEvaluations",
                0L,
                afterFixMainThreadNanos,
            )
            assertEquals(
                "After fix, a 10-keystroke burst must coalesce into 1 debounced background pass; saw $filterEvaluations",
                1,
                filterEvaluations.size,
            )
            assertTrue(
                "Debounced pass must run on $DEFAULT_THREAD_NAME; saw $filterEvaluations",
                filterEvaluations.all { it.threadName.startsWith(DEFAULT_THREAD_NAME) },
            )
            val expected = requireNotNull(baselineFinalState)
            assertEquals(expected.filterCounts, latestState.value.filterCounts)
            assertEquals(expected.needsAttentionItems.size, latestState.value.needsAttentionItems.size)
            assertEquals(expected.scheduledItems.size, latestState.value.scheduledItems.size)
            assertEquals(expected.sentItems.size, latestState.value.sentItems.size)
        } finally {
            job.cancel()
            collectorScope.cancel()
        }
    }

    private data class FilterEvaluationRecord(
        val query: String,
        val statusFilter: SchedulerStatusFilter,
        val threadName: String,
        val durationNanos: Long,
    )

    private data class TestHarness(
        val coordinator: DirectBootScheduleCoordinator,
        val radioDispatcher: ScheduledSmsRadioDispatcher,
        val exactAlarmCapability: ExactAlarmCapability,
    )

    @Suppress("LongMethod")
    private fun createTestHarness(context: Application): TestHarness {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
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
                providerStore =
                    TelephonySmsProviderStore(
                        context,
                        object : BackgroundInboxSorter {
                            override val sortingState: StateFlow<InboxSortingState> =
                                MutableStateFlow(InboxSortingState.UpToDate(0))

                            override fun syncAuthorizationState() = Unit

                            override fun startInitialSortIfAuthorized() = Unit

                            override fun refreshInboxIfAuthorized() = Unit
                        },
                    ),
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
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = ioDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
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
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = ioDispatcher,
            )
        return TestHarness(
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
        )
    }

    private fun buildSynthetic2000RowDataset(now: Long): List<ScheduledMessageWithParts> =
        List(BENCHMARK_ROW_COUNT) { index ->
            val state =
                when {
                    index < 100 -> ScheduledMessageState.NEEDS_ATTENTION
                    index < 1_000 -> ScheduledMessageState.SCHEDULED
                    else -> ScheduledMessageState.SENT
                }
            val uuid = "bench-uuid-$index"
            val body =
                if (index % 20 == 0) {
                    "Reminder 1$index for synthetic benchmark payload"
                } else {
                    "Routine scheduled update payload $index"
                }
            val message =
                createSyntheticMessage(
                    uuid = uuid,
                    address = "+1555${index.toString().padStart(7, '0')}",
                    displayName = "Contact $index",
                    bodyText = body,
                    state = state,
                    now = now + index,
                )
            val part =
                ScheduledMessagePartEntity(
                    scheduleUuid = uuid,
                    partIndex = 0,
                    totalParts = 1,
                    charStartOffset = 0,
                    charEndOffset = body.length,
                    state =
                        when (state) {
                            ScheduledMessageState.SENT -> ScheduledMessagePartState.SENT.name
                            ScheduledMessageState.NEEDS_ATTENTION -> ScheduledMessagePartState.FAILED.name
                            else -> ScheduledMessagePartState.QUEUED.name
                        },
                    requestCode = index,
                    attemptCount = 1,
                    failureReason = if (state == ScheduledMessageState.NEEDS_ATTENTION) "No service" else null,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            ScheduledMessageWithParts(message = message, parts = listOf(part))
        }

    private fun buildSynthetic2000RowSnapshot(rows: List<ScheduledMessageWithParts>): SchedulerResolvedSnapshot {
        val needsAttention = mutableListOf<ResolvedNeedsAttentionEntry>()
        val scheduled = mutableListOf<ResolvedQueueEntry>()
        val sent = mutableListOf<ResolvedQueueEntry>()
        for (row in rows) {
            val message = row.message
            val metadata =
                SearchableMetadata(
                    recipientTitle = message.recipientDisplayName,
                    rawRecipientAddresses = listOf(message.recipientAddress),
                    bodyText = message.bodyText,
                    mmsSubject = message.mmsSubject,
                    isPaused = false,
                    hasRecurrence = false,
                )
            when (ScheduledMessageState.valueOf(message.state)) {
                ScheduledMessageState.NEEDS_ATTENTION,
                ScheduledMessageState.FAILED,
                -> needsAttention += toNeedsAttentionEntry(message, metadata)
                ScheduledMessageState.SENT -> sent += toQueueEntry(message, "Sent", metadata)
                else -> scheduled += toQueueEntry(message, "Scheduled", metadata)
            }
        }
        return SchedulerResolvedSnapshot(
            isLoading = false,
            hasLoadError = false,
            canScheduleExactAlarms = true,
            needsAttentionEntries = needsAttention,
            scheduledEntries = scheduled,
            sentEntries = sent,
            editableDetailsByUuid = emptyMap(),
        )
    }

    private fun toNeedsAttentionEntry(
        message: ScheduledMessageEntity,
        metadata: SearchableMetadata,
    ): ResolvedNeedsAttentionEntry =
        ResolvedNeedsAttentionEntry(
            uiModel =
                NeedsAttentionMessageCardUiModel(
                    scheduleUuid = message.scheduleUuid,
                    recipientTitle = message.recipientDisplayName,
                    simBadgeLabel = message.simLabel,
                    scheduleSubtitle = "Later",
                    segments = emptyList(),
                ),
            metadata = metadata,
        )

    private fun toQueueEntry(
        message: ScheduledMessageEntity,
        timingSubtitle: String,
        metadata: SearchableMetadata,
    ): ResolvedQueueEntry =
        ResolvedQueueEntry(
            uiModel =
                ScheduledQueueItemUiModel(
                    scheduleUuid = message.scheduleUuid,
                    recipientTitle = message.recipientDisplayName,
                    bodyPreview = message.bodyText,
                    timingSubtitle = timingSubtitle,
                ),
            metadata = metadata,
        )

    @Suppress("LongParameterList")
    private fun createSyntheticMessage(
        uuid: String,
        address: String,
        displayName: String,
        bodyText: String,
        state: ScheduledMessageState,
        now: Long,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = uuid,
            conversationId = 1L,
            recipientAddress = address,
            recipientDisplayName = displayName,
            bodyText = bodyText,
            scheduledForEpochMillis = now + 3_600_000L,
            exactAlarmGranted = true,
            state = state.name,
            attemptCount = 0,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )

    private fun runOnMainThread(block: () -> Unit) {
        val latch = CountDownLatch(1)
        var failure: Throwable? = null
        mainExecutor.execute {
            try {
                block()
            } catch (t: Throwable) {
                failure = t
            } finally {
                latch.countDown()
            }
        }
        assertTrue("Timed out waiting for main thread action", latch.await(5, TimeUnit.SECONDS))
        failure?.let { throw it }
    }

    private fun drainExecutors() {
        if (!mainExecutor.isShutdown) {
            mainExecutor.submit {}.get(10, TimeUnit.SECONDS)
        }
        if (!ioExecutor.isShutdown) {
            ioExecutor.submit {}.get(10, TimeUnit.SECONDS)
        }
        if (!defaultExecutor.isShutdown) {
            defaultExecutor.submit {}.get(10, TimeUnit.SECONDS)
        }
        if (!mainExecutor.isShutdown) {
            mainExecutor.submit {}.get(10, TimeUnit.SECONDS)
        }
    }

    private fun waitForCondition(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20)
        }
        assertTrue("Condition was not met within timeout", predicate())
    }

    companion object {
        private const val MAIN_THREAD_NAME = "test-scheduler-main-thread"
        private const val IO_THREAD_NAME = "test-scheduler-io-thread"
        private const val DEFAULT_THREAD_NAME = "test-scheduler-default-thread"
        private const val BENCHMARK_ROW_COUNT = 2_000
    }
}
