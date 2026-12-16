package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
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
class RemindersViewModelMainSafetyTest {
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, MAIN_THREAD_NAME) }
    private val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, IO_THREAD_NAME) }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()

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
        mainExecutor.awaitTermination(5, TimeUnit.SECONDS)
        ioExecutor.awaitTermination(5, TimeUnit.SECONDS)
        mainExecutor.shutdownNow()
        ioExecutor.shutdownNow()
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
    }
}
