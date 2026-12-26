package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class RemindersViewModelMainSafetyTest {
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
        dbFile = File(context.cacheDir, "reminders_vm_main_safety.db").apply { delete() }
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
    fun `RemindersViewModel actions never execute coordinator or index work on the main thread`() {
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

        val viewModel =
            RemindersViewModel(
                reminderDao = database.reminderScheduleDao(),
                ledgerDao = database.scheduledMessageLedgerDao(),
                passbookDao = database.passbookDao(),
                coordinator = coordinator,
                radioDispatcher = radioDispatcher,
                exactAlarmCapability = exactAlarmCapability,
                financeAuthSessionManager = FinanceAuthSessionManager(),
            )

        val triggerAt = System.currentTimeMillis() + 3_600_000L
        runOnMainThread {
            viewModel.onCreateReminder(
                title = "Pay electricity bill",
                reminderType = ReminderType.BILL,
                triggerEpochMillis = triggerAt,
                providerName = "BESCOM",
            )
        }
        waitForCondition {
            coordinator.armedDirectBootCount.value == 1 &&
                runBlocking {
                    database
                        .reminderScheduleDao()
                        .observeAllRemindersWithSchedules()
                        .first()
                        .isNotEmpty()
                }
        }
        drainExecutors()
        val createdReminderId =
            runBlocking {
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .single()
                    .reminder.reminderId
            }

        val checksBeforeResume = userUnlockedChecks.get()
        runOnMainThread {
            viewModel.onForegroundResume()
        }
        waitForCondition {
            userUnlockedChecks.get() > checksBeforeResume
        }
        drainExecutors()

        runOnMainThread {
            viewModel.onMarkReminderCompleted(createdReminderId)
        }
        waitForCondition {
            coordinator.armedDirectBootCount.value == 0 &&
                runBlocking {
                    database
                        .reminderScheduleDao()
                        .getReminderWithSchedules(createdReminderId)
                        ?.reminder
                        ?.status ==
                        ReminderStatus.COMPLETED.name
                }
        }
        drainExecutors()

        assertTrue(
            "Expected coordinator/index work to run on ioDispatcher",
            observedWorkThreads.isNotEmpty(),
        )
        assertTrue(
            "Coordinator and DirectBootTriggerIndexStore work must never run on $MAIN_THREAD_NAME; saw $observedWorkThreads",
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
    fun `search filtering and uiState combine run on default dispatcher, short-circuit blank queries, and ignore unrelated errors`() {
        val now = System.currentTimeMillis()
        runBlocking {
            seedSearchFixtures(now)
        }
        val failNextCompletedFetch = AtomicBoolean(false)
        val reminderDao =
            FailOnClearCompletedReminderDao(
                delegate = database.reminderScheduleDao(),
                failNextCompletedFetch = failNextCompletedFetch,
            )
        val permissionCheckThreads = CopyOnWriteArrayList<String>()
        val contactsResolver = RecordingPermissionContactsResolver(permissionCheckThreads)
        val viewModel =
            createViewModel(
                reminderDao = reminderDao,
                contactsResolver = contactsResolver,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            )
        viewModel.currentTimeMillisProvider = { now }

        val defaultMatcher = viewModel.searchFieldsMatcher
        val filterThreads = CopyOnWriteArrayList<String>()
        val filterQueries = CopyOnWriteArrayList<String>()
        val filterEvaluations = AtomicInteger(0)
        val mainThreadFilterEvaluations = AtomicInteger(0)
        viewModel.searchFieldsMatcher = { query, title, provider, referenceCode, amountPaise ->
            val threadName = Thread.currentThread().name
            filterThreads.add(threadName)
            filterQueries.add(query)
            filterEvaluations.incrementAndGet()
            if (threadName.startsWith(MAIN_THREAD_NAME)) {
                mainThreadFilterEvaluations.incrementAndGet()
            }
            defaultMatcher(query, title, provider, referenceCode, amountPaise)
        }

        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val collectorJob = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition { !latestState.value.isLoading && latestState.value.activeReminders.size == 2 }
            val initialState = latestState.value
            assertEquals("", initialState.searchQuery)
            assertEquals(1, initialState.suggestedReminders.size)
            assertEquals(2, initialState.activeReminders.size)
            assertEquals(1, initialState.completedReminders.size)
            assertEquals(1, initialState.autoPayNotices.size)
            assertEquals(309_000L, initialState.unpaidBillsTotalPaise)
            assertEquals(2, initialState.unpaidBillsCount)
            assertEquals(1, initialState.overdueBillsCount)
            assertEquals("Blank initial query must short-circuit search filtering", 0, filterEvaluations.get())
            assertTrue(
                "Final uiState combine must run on $DEFAULT_THREAD_NAME, never $MAIN_THREAD_NAME; saw $permissionCheckThreads",
                permissionCheckThreads.any { it.startsWith(DEFAULT_THREAD_NAME) } &&
                    permissionCheckThreads.none { it.startsWith(MAIN_THREAD_NAME) },
            )

            // Whitespace-only query preserves raw untrimmed text and still short-circuits filtering
            runOnMainThread { viewModel.onSearchQueryChange("   ") }
            waitForCondition { latestState.value.searchQuery == "   " }
            drainExecutors()
            assertEquals("   ", latestState.value.searchQuery)
            assertEquals(2, latestState.value.activeReminders.size)
            assertEquals("Whitespace-only query must short-circuit search filtering", 0, filterEvaluations.get())

            // Non-blank query with surrounding spaces preserves raw untrimmed query and filters on default dispatcher
            runOnMainThread { viewModel.onSearchQueryChange("  bescom  ") }
            waitForCondition {
                latestState.value.searchQuery == "  bescom  " &&
                    latestState.value.activeReminders.size == 1 &&
                    latestState.value.unpaidBillsCount == 1
            }
            drainExecutors()
            val filteredState = latestState.value
            assertEquals("  bescom  ", filteredState.searchQuery)
            assertEquals(listOf("bill-bescom"), filteredState.activeReminders.map { it.reminderId })
            assertEquals(184_000L, filteredState.unpaidBillsTotalPaise)
            assertEquals(1, filteredState.unpaidBillsCount)
            assertEquals(0, filteredState.overdueBillsCount)
            assertTrue("Expected non-blank search to invoke matcher", filterEvaluations.get() > 0)
            assertEquals(0, mainThreadFilterEvaluations.get())
            assertTrue(
                "All search filtering must run on $DEFAULT_THREAD_NAME; saw $filterThreads",
                filterThreads.all { it.startsWith(DEFAULT_THREAD_NAME) },
            )
            assertTrue(
                "Pre-trimmed query must be passed to matcher; saw $filterQueries",
                filterQueries.all { it == "bescom" },
            )

            // Whitespace-only edits that keep the same trimmed query update raw searchQuery without refiltering
            val evaluationsAfterBescom = filterEvaluations.get()
            runOnMainThread { viewModel.onSearchQueryChange("bescom ") }
            waitForCondition { latestState.value.searchQuery == "bescom " }
            drainExecutors()
            assertEquals(
                "Equivalent trimmed query must not refilter sections",
                evaluationsAfterBescom,
                filterEvaluations.get(),
            )

            // Unrelated header (isClearingCompleted) and error emissions must not refilter sections
            failNextCompletedFetch.set(true)
            runOnMainThread { viewModel.onClearCompletedReminders() }
            waitForCondition { latestState.value.errorMessageRes == R.string.reminders_error_clear_completed }
            drainExecutors()
            assertEquals(
                "Error emission must not refilter reminder sections",
                evaluationsAfterBescom,
                filterEvaluations.get(),
            )

            runOnMainThread { viewModel.onDismissError() }
            waitForCondition { latestState.value.errorMessageRes == null }
            drainExecutors()
            assertEquals(
                "Dismissing error must not refilter reminder sections",
                evaluationsAfterBescom,
                filterEvaluations.get(),
            )
            assertNull(latestState.value.errorMessageRes)
            assertEquals(0, mainThreadFilterEvaluations.get())
            assertTrue(
                "Final uiState combine must never execute on $MAIN_THREAD_NAME; saw $permissionCheckThreads",
                permissionCheckThreads.none { it.startsWith(MAIN_THREAD_NAME) },
            )
        } finally {
            collectorJob.cancel()
            collectorScope.cancel()
            drainExecutors()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `isFinanceLocked guard keeps autoPayNotices empty while locked and reveals filtered notices on unlock`() {
        val now = System.currentTimeMillis()
        runBlocking {
            seedSearchFixtures(now)
            database.passbookDao().upsertReminders(
                listOf(
                    SmartReminderEntity(
                        reminderId = "autopay-spotify",
                        sourceSmsId = "sms-autopay-2",
                        linkedTransactionId = "txn-autopay-2",
                        title = "Spotify AutoPay",
                        provider = "ICICI Bank",
                        amountPaise = 11_900L,
                        dueAtEpochMillis = now + 86_400_000L,
                        umnOrMandateRef = "UMN999000",
                        accountLast4 = "9012",
                        state = ReminderLifecycleState.ACTIVE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )
        }
        val financeAuth =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                lockSession()
            }
        val viewModel =
            createViewModel(
                reminderDao = database.reminderScheduleDao(),
                financeAuthSessionManager = financeAuth,
            )
        viewModel.currentTimeMillisProvider = { now }

        val defaultMatcher = viewModel.searchFieldsMatcher
        val filterThreads = CopyOnWriteArrayList<String>()
        viewModel.searchFieldsMatcher = { query, title, provider, referenceCode, amountPaise ->
            filterThreads.add(Thread.currentThread().name)
            defaultMatcher(query, title, provider, referenceCode, amountPaise)
        }

        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val collectorJob = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition { !latestState.value.isLoading && latestState.value.activeReminders.size == 2 }
            assertTrue(latestState.value.isFinanceLocked)
            assertTrue(latestState.value.autoPayNotices.isEmpty())

            // Searching while locked keeps raw query intact and autoPayNotices empty
            runOnMainThread { viewModel.onSearchQueryChange("  Netflix  ") }
            waitForCondition { latestState.value.searchQuery == "  Netflix  " && latestState.value.activeReminders.isEmpty() }
            drainExecutors()
            assertTrue(latestState.value.isFinanceLocked)
            assertTrue(latestState.value.autoPayNotices.isEmpty())

            // Unlocking reveals only the matching AutoPay notice, filtered on default dispatcher
            financeAuth.unlockWithBiometricSuccess()
            waitForCondition {
                !latestState.value.isFinanceLocked && latestState.value.autoPayNotices.size == 1
            }
            drainExecutors()
            assertFalse(latestState.value.isFinanceLocked)
            assertEquals("  Netflix  ", latestState.value.searchQuery)
            assertEquals(listOf("autopay-netflix"), latestState.value.autoPayNotices.map { it.reminderId })
            assertTrue(
                "AutoPay search filtering must run on $DEFAULT_THREAD_NAME; saw $filterThreads",
                filterThreads.isNotEmpty() && filterThreads.all { it.startsWith(DEFAULT_THREAD_NAME) },
            )

            // Relocking immediately hides AutoPay notices again
            financeAuth.lockSession()
            waitForCondition { latestState.value.isFinanceLocked && latestState.value.autoPayNotices.isEmpty() }
            assertTrue(latestState.value.isFinanceLocked)
            assertTrue(latestState.value.autoPayNotices.isEmpty())
        } finally {
            collectorJob.cancel()
            collectorScope.cancel()
            drainExecutors()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `fixed bill dataset filtering runs strictly on default dispatcher with zero main-thread work`() {
        val now = System.currentTimeMillis()
        val billCount = 20
        runBlocking {
            val dao = database.reminderScheduleDao()
            for (index in 1..billCount) {
                val isBescom = index % 4 == 0
                val isOverdue = index % 2 == 0
                dao.upsertReminder(
                    ReminderEntity(
                        reminderId = "fixed-bill-$index",
                        reminderType = ReminderType.BILL.name,
                        title = if (isBescom) "BESCOM Bill #$index" else "Utility Bill #$index",
                        providerName = if (isBescom) "BESCOM" else "ACT",
                        amountPaise = 100_000L * index,
                        eventEpochMillis = if (isOverdue) now - 60_000L * index else now + 60_000L * index,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
            }
        }
        val viewModel =
            createViewModel(
                reminderDao = database.reminderScheduleDao(),
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            )
        viewModel.currentTimeMillisProvider = { now }

        val defaultMatcher = viewModel.searchFieldsMatcher
        val filterEvaluations = AtomicInteger(0)
        val mainThreadFilterEvaluations = AtomicInteger(0)
        val filterThreads = CopyOnWriteArrayList<String>()
        viewModel.searchFieldsMatcher = { query, title, provider, referenceCode, amountPaise ->
            val threadName = Thread.currentThread().name
            filterThreads.add(threadName)
            filterEvaluations.incrementAndGet()
            if (threadName.startsWith(MAIN_THREAD_NAME)) {
                mainThreadFilterEvaluations.incrementAndGet()
            }
            defaultMatcher(query, title, provider, referenceCode, amountPaise)
        }

        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val collectorJob = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition { !latestState.value.isLoading && latestState.value.unpaidBillsCount == billCount }
            assertEquals(0, filterEvaluations.get())
            assertEquals(0, mainThreadFilterEvaluations.get())
            assertEquals(10, latestState.value.overdueBillsCount)

            val startNanos = System.nanoTime()
            runOnMainThread { viewModel.onSearchQueryChange("BESCOM") }
            waitForCondition { latestState.value.searchQuery == "BESCOM" && latestState.value.unpaidBillsCount == 5 }
            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
            drainExecutors()

            // Matching indices: 4, 8, 12, 16, 20 -> all even (overdue), sum = (4+8+12+16+20) * 100_000 = 6_000_000L
            assertEquals(5, latestState.value.unpaidBillsCount)
            assertEquals(5, latestState.value.overdueBillsCount)
            assertEquals(6_000_000L, latestState.value.unpaidBillsTotalPaise)
            assertEquals(
                "Single search pass over 20 bills must invoke matcher exactly 20 times",
                billCount,
                filterEvaluations.get(),
            )
            assertEquals(0, mainThreadFilterEvaluations.get())
            assertTrue(
                "All bill filtering must run on $DEFAULT_THREAD_NAME; saw $filterThreads",
                filterThreads.all { it.startsWith(DEFAULT_THREAD_NAME) },
            )
            assertTrue("Expected bounded runtime for 20-bill filter pass, took ${elapsedMillis}ms", elapsedMillis < 5_000L)
        } finally {
            collectorJob.cancel()
            collectorScope.cancel()
            drainExecutors()
        }
    }

    private suspend fun seedSearchFixtures(now: Long) {
        seedReminder("bill-hdfc", "HDFC Credit Card", "HDFC", 125_000L, now - 3_600_000L, ReminderStatus.ACTIVE, now)
        seedReminder("bill-bescom", "BESCOM Electricity Bill", "BESCOM", 184_000L, now + 86_400_000L, ReminderStatus.ACTIVE, now)
        seedReminder("bill-suggested", "Suggested Gas Bill", "GAIL", 90_000L, now + 86_400_000L, ReminderStatus.SUGGESTED, now)
        seedReminder("bill-completed", "Paid Mobile Bill", "Airtel", 79_900L, now - 86_400_000L, ReminderStatus.COMPLETED, now)
        database.passbookDao().upsertReminders(
            listOf(
                SmartReminderEntity(
                    reminderId = "autopay-netflix",
                    sourceSmsId = "sms-autopay-1",
                    linkedTransactionId = "txn-autopay-1",
                    title = "Netflix AutoPay",
                    provider = "HDFC Bank",
                    amountPaise = 64_900L,
                    dueAtEpochMillis = now + 86_400_000L,
                    umnOrMandateRef = "UMN123456",
                    accountLast4 = "4821",
                    state = ReminderLifecycleState.ACTIVE,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
    }

    @Suppress("LongParameterList")
    private suspend fun seedReminder(
        id: String,
        title: String,
        provider: String,
        amountPaise: Long,
        eventEpochMillis: Long,
        status: ReminderStatus,
        now: Long,
    ) {
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = id,
                reminderType = ReminderType.BILL.name,
                title = title,
                providerName = provider,
                amountPaise = amountPaise,
                eventEpochMillis = eventEpochMillis,
                status = status.name,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    @Suppress("LongMethod")
    private fun createViewModel(
        reminderDao: ReminderScheduleDao,
        financeAuthSessionManager: FinanceAuthSessionManager,
        contactsResolver: ContactsResolver = RecordingPermissionContactsResolver(CopyOnWriteArrayList()),
    ): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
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
                reminderDaoProvider = Provider { reminderDao },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = ioDispatcher,
            )
        return RemindersViewModel(
            reminderDao = reminderDao,
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = financeAuthSessionManager,
            contactsResolver = contactsResolver,
            dispatcherProvider = testDispatcherProvider,
        )
    }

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
        private const val MAIN_THREAD_NAME = "test-reminders-main-thread"
        private const val IO_THREAD_NAME = "test-reminders-io-thread"
        private const val DEFAULT_THREAD_NAME = "test-reminders-default-thread"
    }
}

private class RecordingPermissionContactsResolver(
    private val permissionCheckThreads: CopyOnWriteArrayList<String>,
) : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean {
        permissionCheckThreads.add(Thread.currentThread().name)
        return false
    }

    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}

private class FailOnClearCompletedReminderDao(
    private val delegate: ReminderScheduleDao,
    private val failNextCompletedFetch: AtomicBoolean,
) : ReminderScheduleDao by delegate {
    override suspend fun getCompletedRemindersWithSchedules(): List<ReminderWithSchedules> {
        if (failNextCompletedFetch.getAndSet(false)) {
            throw IllegalStateException("Simulated clear-completed failure")
        }
        return delegate.getCompletedRemindersWithSchedules()
    }
}
