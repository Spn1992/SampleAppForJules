package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN3RemindersClearCompletedViewModelTest {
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
    fun clearCompletedReminders_duringActiveSearch_onlyDismissesMatchingRemindersAndPreservesUnshown() =
        runBlocking {
            val reminderDao = database.reminderScheduleDao()
            seedCompletedReminder(reminderDao, id = "comp-airtel", title = "Airtel Broadband Invoice", provider = "Airtel")
            seedCompletedReminder(reminderDao, id = "comp-passport", title = "Renew Passport", provider = null)
            seedActiveReminder(reminderDao, id = "active-keep", title = "BESCOM Bill")

            val viewModel = buildViewModel(reminderDao = reminderDao)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.completedReminders.size == 2 } }

            viewModel.onSearchQueryChange("airtel")
            val filtered = withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery == "airtel" } }
            assertEquals(listOf("comp-airtel"), filtered.completedReminders.map { it.reminderId })

            viewModel.onClearCompletedReminders()

            val event = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertEquals(RemindersUiEvent.CompletedRemindersCleared(1), event)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isClearingCompleted && it.completedReminders.isEmpty() } }

            assertEquals(
                ReminderStatus.DISMISSED.name,
                reminderDao.getReminderWithSchedules("comp-airtel")?.reminder?.status,
            )
            assertEquals(emptyList<ReminderScheduleEntity>(), reminderDao.getSchedulesByReminderIds(listOf("comp-airtel")))
            assertEquals(
                ReminderStatus.COMPLETED.name,
                reminderDao.getReminderWithSchedules("comp-passport")?.reminder?.status,
            )
            assertEquals(1, reminderDao.getSchedulesByReminderIds(listOf("comp-passport")).size)
            assertEquals(
                ReminderStatus.ACTIVE.name,
                reminderDao.getReminderWithSchedules("active-keep")?.reminder?.status,
            )

            viewModel.onSearchQueryChange("")
            val afterReset = withTimeout(5_000L) { viewModel.uiState.first { it.searchQuery.isEmpty() } }
            assertEquals(listOf("comp-passport"), afterReset.completedReminders.map { it.reminderId })
        }

    @Test
    fun clearCompletedReminders_withoutSearch_dismissesAllCompletedAndEmitsTotalCount() =
        runBlocking {
            val reminderDao = database.reminderScheduleDao()
            seedCompletedReminder(reminderDao, id = "comp-1", title = "Airtel Broadband Invoice", provider = "Airtel")
            seedCompletedReminder(reminderDao, id = "comp-2", title = "Renew Passport", provider = null)
            seedActiveReminder(reminderDao, id = "active-keep", title = "BESCOM Bill")

            val viewModel = buildViewModel(reminderDao = reminderDao)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.completedReminders.size == 2 } }

            viewModel.onClearCompletedReminders()

            val event = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertEquals(RemindersUiEvent.CompletedRemindersCleared(2), event)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isClearingCompleted && it.completedReminders.isEmpty() } }

            assertEquals(ReminderStatus.DISMISSED.name, reminderDao.getReminderWithSchedules("comp-1")?.reminder?.status)
            assertEquals(ReminderStatus.DISMISSED.name, reminderDao.getReminderWithSchedules("comp-2")?.reminder?.status)
            assertEquals(ReminderStatus.ACTIVE.name, reminderDao.getReminderWithSchedules("active-keep")?.reminder?.status)
        }

    @Test
    fun clearCompletedReminders_emitsSuccessEventOnlyAfterOperationCompletes(): Unit =
        runBlocking {
            val baseDao = database.reminderScheduleDao()
            seedCompletedReminder(baseDao, id = "comp-gated", title = "Airtel Broadband Invoice", provider = "Airtel")
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val gatedDao =
                object : ReminderScheduleDao by baseDao {
                    override suspend fun dismissCompletedReminders(updatedAtEpochMillis: Long): Int {
                        started.complete(Unit)
                        release.await()
                        return baseDao.dismissCompletedReminders(updatedAtEpochMillis)
                    }
                }
            val viewModel = buildViewModel(reminderDao = gatedDao, ioDispatcher = Dispatchers.IO)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.completedReminders.size == 1 } }

            viewModel.onClearCompletedReminders()
            withTimeout(5_000L) { started.await() }

            assertTrue(viewModel.uiState.value.isClearingCompleted)
            assertNull(withTimeoutOrNull(150L) { viewModel.uiEvents.first() })

            release.complete(Unit)
            val event = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertEquals(RemindersUiEvent.CompletedRemindersCleared(1), event)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isClearingCompleted && it.completedReminders.isEmpty() } }
        }

    @Test
    fun clearCompletedReminders_onFailure_emitsFailureEventAndNoSuccessEvent() =
        runBlocking {
            val baseDao = database.reminderScheduleDao()
            seedCompletedReminder(baseDao, id = "comp-fail", title = "Airtel Broadband Invoice", provider = "Airtel")
            val failingDao =
                object : ReminderScheduleDao by baseDao {
                    override suspend fun dismissCompletedReminders(updatedAtEpochMillis: Long): Int =
                        throw IllegalStateException("Simulated database write failure")
                }
            val viewModel = buildViewModel(reminderDao = failingDao)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.completedReminders.size == 1 } }

            viewModel.onClearCompletedReminders()

            val event = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertEquals(
                RemindersUiEvent.ClearCompletedFailed(R.string.reminders_error_clear_completed),
                event,
            )
            assertNull(withTimeoutOrNull(100L) { viewModel.uiEvents.first() })
            val errorState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isClearingCompleted && it.errorMessageRes != null }
                }
            assertEquals(R.string.reminders_error_clear_completed, errorState.errorMessageRes)
            assertEquals(
                ReminderStatus.COMPLETED.name,
                baseDao.getReminderWithSchedules("comp-fail")?.reminder?.status,
            )
        }

    private suspend fun seedCompletedReminder(
        dao: ReminderScheduleDao,
        id: String,
        title: String,
        provider: String?,
    ) {
        dao.upsertReminder(
            ReminderEntity(
                reminderId = id,
                reminderType = ReminderType.BILL.name,
                title = title,
                providerName = provider,
                eventEpochMillis = nowMillis - 3_600_000L,
                status = ReminderStatus.COMPLETED.name,
                createdAtEpochMillis = nowMillis - 7_200_000L,
                updatedAtEpochMillis = nowMillis - 3_600_000L,
            ),
        )
        dao.upsertSchedules(
            listOf(
                ReminderScheduleEntity(
                    scheduleId = "sched-$id",
                    reminderId = id,
                    triggerEpochMillis = nowMillis - 3_600_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = nowMillis - 7_200_000L,
                    updatedAtEpochMillis = nowMillis - 3_600_000L,
                ),
            ),
        )
    }

    private suspend fun seedActiveReminder(
        dao: ReminderScheduleDao,
        id: String,
        title: String,
    ) {
        dao.upsertReminder(
            ReminderEntity(
                reminderId = id,
                reminderType = ReminderType.CUSTOM.name,
                title = title,
                eventEpochMillis = nowMillis + 3_600_000L,
                status = ReminderStatus.ACTIVE.name,
                createdAtEpochMillis = nowMillis,
                updatedAtEpochMillis = nowMillis,
            ),
        )
    }

    private fun buildViewModel(
        reminderDao: ReminderScheduleDao,
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val exactAlarmCapability = createExactAlarmCapability()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore = DirectBootTriggerIndexStore(context, FixedWrappingKeyProvider(wrappingKey))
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
                ioDispatcher = ioDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = AlwaysUnlockedChecker,
                fallbackWorkScheduler = NoOpFallbackWorkScheduler,
                reminderDaoProvider = Provider { reminderDao },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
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
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            dispatcherProvider = TestDispatcherProvider(ioDispatcher),
        )
    }

    private fun createExactAlarmCapability(): ExactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent()
        }

    private class TestDispatcherProvider(
        private val worker: CoroutineDispatcher,
    ) : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Main
        override val io: CoroutineDispatcher = worker
        override val default: CoroutineDispatcher = worker
    }

    private class FixedWrappingKeyProvider(
        private val key: SecretKey,
    ) : DirectBootWrappingKeyProvider {
        override fun getOrCreateWrappingKey(): SecretKey = key
    }

    private object AlwaysUnlockedChecker : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean = true
    }

    private object NoOpFallbackWorkScheduler : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) = Unit

        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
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
}
