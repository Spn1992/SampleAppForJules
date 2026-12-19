package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAr7SchedulerSimCachingTest {
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "ar7-scheduler-main") }
    private val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "ar7-scheduler-io") }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()
    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = ioDispatcher
            override val default: CoroutineDispatcher = ioDispatcher
            override val main: CoroutineDispatcher = mainDispatcher
        }

    private val viewModelStore = ViewModelStore()
    private val activeViewModelJobs = CopyOnWriteArrayList<Job>()
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "wave_ar7_scheduler_sim_cache.db").apply { delete() }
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
        viewModelStore.clear()
        runBlocking {
            withTimeoutOrNull(5_000L) {
                activeViewModelJobs.forEach { it.join() }
            }
        }
        activeViewModelJobs.clear()
        if (::database.isInitialized) {
            database.close()
        }
        mainExecutor.shutdown()
        ioExecutor.shutdown()
        if (!mainExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
            mainExecutor.shutdownNow()
            mainExecutor.awaitTermination(2, TimeUnit.SECONDS)
        }
        if (!ioExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
            ioExecutor.shutdownNow()
            ioExecutor.awaitTermination(2, TimeUnit.SECONDS)
        }
        Dispatchers.resetMain()
        if (::dbFile.isInitialized) {
            dbFile.delete()
        }
    }

    @Test
    fun `dismissing transient status banner does not re-query active SIMs via Binder IPC`() {
        val simQueryCount = AtomicInteger(0)
        val countingSimProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getDefaultSmsSubscriptionId(): Int = 1

                override fun getActiveSims(): List<ActiveSimSlot> {
                    simQueryCount.incrementAndGet()
                    return listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            displayName = "SIM 1",
                            carrierName = "Carrier",
                        ),
                    )
                }
            }

        val viewModel = createViewModel(countingSimProvider)
        val collectorScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val latestState = MutableStateFlow(viewModel.uiState.value)
        val job = collectorScope.launch { viewModel.uiState.collect { latestState.value = it } }

        try {
            waitForCondition { !latestState.value.isLoading && latestState.value.availableSims.size == 1 }
            assertEquals(1, simQueryCount.get())

            val now = System.currentTimeMillis()
            viewModel.onEditScheduledMessage(
                scheduleUuid = "uuid-nonexistent",
                scheduledForEpochMillis = now - 5_000L,
                nowEpochMillis = now,
            )
            waitForCondition { latestState.value.statusMessage != null }
            assertEquals("Showing transient status must not re-query active SIMs", 1, simQueryCount.get())

            viewModel.onDismissStatusMessage()
            waitForCondition { latestState.value.statusMessage == null }
            assertEquals("Dismissing transient status must not re-query active SIMs", 1, simQueryCount.get())

            runBlocking {
                database.scheduledMessageLedgerDao().upsertMessage(
                    ScheduledMessageEntity(
                        scheduleUuid = "uuid-sim-cache-check",
                        conversationId = 1L,
                        recipientAddress = "+919820144120",
                        recipientDisplayName = "Priya",
                        bodyText = "Scheduled check",
                        scheduledForEpochMillis = now + 3_600_000L,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SCHEDULED.name,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
            }
            waitForCondition { latestState.value.scheduledItems.size == 1 }
            assertEquals("Message ledger emissions must not re-query active SIMs", 1, simQueryCount.get())
            assertBannerAndErrorDismissalReuseItemsAndSimCache(viewModel, latestState, simQueryCount, now)

            viewModel.onForegroundResume()
            waitForCondition { simQueryCount.get() >= 2 }
            assertEquals(2, simQueryCount.get())
        } finally {
            job.cancel()
            collectorScope.cancel()
        }
    }

    private fun assertBannerAndErrorDismissalReuseItemsAndSimCache(
        viewModel: SchedulerViewModel,
        latestState: MutableStateFlow<SchedulerUiState>,
        simQueryCount: AtomicInteger,
        now: Long,
    ) {
        val baselineScheduledItems = latestState.value.scheduledItems
        viewModel.onEditScheduledMessage(
            scheduleUuid = "uuid-nonexistent",
            scheduledForEpochMillis = now - 5_000L,
            nowEpochMillis = now,
        )
        waitForCondition { latestState.value.statusMessage != null }
        assertSame("Showing status must not rebuild items", baselineScheduledItems, latestState.value.scheduledItems)
        viewModel.onDismissStatusMessage()
        waitForCondition { latestState.value.statusMessage == null }
        assertSame("Dismissing status must not rebuild items", baselineScheduledItems, latestState.value.scheduledItems)

        viewModel.onEditScheduledMessage(
            scheduleUuid = "uuid-missing-for-error",
            scheduledForEpochMillis = now + 120_000L,
            nowEpochMillis = now,
        )
        waitForCondition { latestState.value.errorMessage != null }
        assertEquals("Showing error banner must not re-query active SIMs", 1, simQueryCount.get())
        assertSame("Showing error must not rebuild items", baselineScheduledItems, latestState.value.scheduledItems)

        viewModel.onDismissError()
        waitForCondition { latestState.value.errorMessage == null }
        assertEquals("Dismissing error banner must not re-query active SIMs", 1, simQueryCount.get())
        assertSame("Dismissing error must not rebuild items", baselineScheduledItems, latestState.value.scheduledItems)
    }

    private fun createViewModel(activeSimProvider: ActiveSimProvider): SchedulerViewModel {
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
        val exactAlarmCapability = createGrantedExactAlarmCapability()
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createNoOpSmsRadioTransport(),
                providerStore = createNoOpProviderStore(context),
                smsRoleController = createGrantedSmsRoleController(context),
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
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SchedulerViewModel(
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        coordinator = coordinator,
                        radioDispatcher = radioDispatcher,
                        exactAlarmCapability = exactAlarmCapability,
                        appContext = ApplicationProvider.getApplicationContext(),
                        activeSimProvider = activeSimProvider,
                        contactsResolver = EmptyContactsResolver,
                        dispatcherProvider = testDispatcherProvider,
                    ) as T
            }
        return ViewModelProvider(viewModelStore, factory)[SchedulerViewModel::class.java].also { viewModel ->
            viewModel.viewModelScope.coroutineContext[Job]?.let { activeViewModelJobs.add(it) }
        }
    }

    private fun createGrantedExactAlarmCapability(): ExactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent()
        }

    private fun createNoOpSmsRadioTransport(): SmsRadioTransport =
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

    private fun createNoOpProviderStore(context: Application): TelephonySmsProviderStore =
        TelephonySmsProviderStore(
            context,
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            },
        )

    private fun createGrantedSmsRoleController(context: Application): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun waitForCondition(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15L)
        }
        assertEquals("Timed out waiting for condition", true, predicate())
    }
}
