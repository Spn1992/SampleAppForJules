package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RemindersFilteredQueryTest {
    private lateinit var database: PrivateSmsDatabase
    private val nowMillis = 1_765_900_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
    }

    @Test
    fun remindersViewModel_usesFilteredDaoQueries_andExcludesDismissedAndNonAttentionRowsInSql() =
        runBlocking {
            seedReminders()
            seedScheduledMessages()
            val spyReminderDao = SpyReminderScheduleDao(database.reminderScheduleDao())
            val spyLedgerDao = SpyScheduledMessageLedgerDao(database.scheduledMessageLedgerDao())
            val viewModel = buildViewModel(spyReminderDao, spyLedgerDao)

            val state = withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }

            assertEquals(0, spyReminderDao.observeAllCalls.get())
            assertEquals(1, spyReminderDao.observeNonDismissedCalls.get())
            assertFalse("DISMISSED reminder must be excluded in SQL", "rem-dismissed" in spyReminderDao.lastEmittedIds)
            assertEquals(setOf("rem-suggested", "rem-active", "rem-completed"), spyReminderDao.lastEmittedIds)

            assertEquals(0, spyLedgerDao.observeAllCalls.get())
            assertEquals(1, spyLedgerDao.observeByStatesCalls.get())
            assertEquals(
                listOf(ScheduledMessageState.NEEDS_ATTENTION.name, ScheduledMessageState.FAILED.name),
                spyLedgerDao.recordedStates.single(),
            )
            assertEquals(setOf("sched-attention", "sched-failed"), spyLedgerDao.lastEmittedIds)

            assertEquals(listOf("rem-suggested"), state.suggestedReminders.map { it.reminderId })
            assertEquals(listOf("rem-active"), state.activeReminders.map { it.reminderId })
            assertEquals(listOf("rem-completed"), state.completedReminders.map { it.reminderId })
            assertEquals(
                setOf("sched-attention", "sched-failed"),
                state.needsAttentionMessages.map { it.scheduleUuid }.toSet(),
            )
        }

    private suspend fun seedReminders() {
        val dao = database.reminderScheduleDao()
        listOf(
            "rem-suggested" to ReminderStatus.SUGGESTED.name,
            "rem-active" to ReminderStatus.ACTIVE.name,
            "rem-completed" to ReminderStatus.COMPLETED.name,
            "rem-dismissed" to ReminderStatus.DISMISSED.name,
        ).forEachIndexed { index, (id, status) ->
            dao.upsertReminder(
                ReminderEntity(
                    reminderId = id,
                    reminderType = ReminderType.CUSTOM.name,
                    title = "Reminder $id",
                    eventEpochMillis = nowMillis + (index + 1) * 3_600_000L,
                    status = status,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }
    }

    private suspend fun seedScheduledMessages() {
        val dao = database.scheduledMessageLedgerDao()
        listOf(
            "sched-scheduled" to ScheduledMessageState.SCHEDULED.name,
            "sched-sending" to ScheduledMessageState.SENDING.name,
            "sched-sent" to ScheduledMessageState.SENT.name,
            "sched-attention" to ScheduledMessageState.NEEDS_ATTENTION.name,
            "sched-failed" to ScheduledMessageState.FAILED.name,
        ).forEachIndexed { index, (uuid, state) ->
            dao.insertScheduledMessageWithParts(
                message =
                    ScheduledMessageEntity(
                        scheduleUuid = uuid,
                        conversationId = index.toLong() + 1L,
                        recipientAddress = "+1555000000$index",
                        recipientDisplayName = "Recipient $index",
                        bodyText = "Scheduled message $uuid",
                        scheduledForEpochMillis = nowMillis + (index + 1) * 60_000L,
                        exactAlarmGranted = true,
                        state = state,
                        attemptCount = 1,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                parts =
                    listOf(
                        ScheduledMessagePartEntity(
                            scheduleUuid = uuid,
                            partIndex = 0,
                            totalParts = 1,
                            charStartOffset = 0,
                            charEndOffset = 10,
                            state = ScheduledMessagePartState.FAILED.name,
                            requestCode = 1000 + index,
                            attemptCount = 1,
                            failureReason = "Radio unavailable",
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    ),
            )
        }
    }

    private fun buildViewModel(
        reminderDao: ReminderScheduleDao,
        ledgerDao: ScheduledMessageLedgerDao,
    ): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val (coordinator, radioDispatcher) = createScheduleStack(context, exactAlarmCapability)
        return RemindersViewModel(
            reminderDao = reminderDao,
            ledgerDao = ledgerDao,
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
        )
    }

    private fun createScheduleStack(
        context: Application,
        exactAlarmCapability: ExactAlarmCapability,
    ): Pair<DirectBootScheduleCoordinator, ScheduledSmsRadioDispatcher> {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createRadioTransport(),
                providerStore = TelephonySmsProviderStore(context, createInboxSorter()),
                smsRoleController = createSmsRoleController(context),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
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
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )
        return coordinator to radioDispatcher
    }

    private fun createInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private fun createRadioTransport(): SmsRadioTransport =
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

    private fun createSmsRoleController(context: Application): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private class SpyReminderScheduleDao(
        private val delegate: ReminderScheduleDao,
    ) : ReminderScheduleDao by delegate {
        val observeAllCalls = AtomicInteger(0)
        val observeNonDismissedCalls = AtomicInteger(0)

        @Volatile
        var lastEmittedIds: Set<String> = emptySet()

        override fun observeAllRemindersWithSchedules(): Flow<List<ReminderWithSchedules>> {
            observeAllCalls.incrementAndGet()
            return delegate.observeAllRemindersWithSchedules()
        }

        override fun observeNonDismissedRemindersWithSchedules(): Flow<List<ReminderWithSchedules>> {
            observeNonDismissedCalls.incrementAndGet()
            return delegate.observeNonDismissedRemindersWithSchedules().onEach { rows ->
                lastEmittedIds = rows.map { it.reminder.reminderId }.toSet()
            }
        }
    }

    private class SpyScheduledMessageLedgerDao(
        private val delegate: ScheduledMessageLedgerDao,
    ) : ScheduledMessageLedgerDao by delegate {
        val observeAllCalls = AtomicInteger(0)
        val observeByStatesCalls = AtomicInteger(0)
        val recordedStates = CopyOnWriteArrayList<List<String>>()

        @Volatile
        var lastEmittedIds: Set<String> = emptySet()

        override fun observeAllWithParts(): Flow<List<ScheduledMessageWithParts>> {
            observeAllCalls.incrementAndGet()
            return delegate.observeAllWithParts()
        }

        override fun observeWithPartsByStates(states: List<String>): Flow<List<ScheduledMessageWithParts>> {
            observeByStatesCalls.incrementAndGet()
            recordedStates.add(states)
            return delegate.observeWithPartsByStates(states).onEach { rows ->
                lastEmittedIds = rows.map { it.message.scheduleUuid }.toSet()
            }
        }
    }
}
