package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class UnpaidBillsSummaryAndOverdueViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "unpaid_bills_summary_${System.nanoTime()}.db").apply { delete() }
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
        Dispatchers.resetMain()
        database.close()
        dbFile.delete()
    }

    @Test
    @Suppress("LongMethod")
    fun uiState_computesOverdueFlagsAndUnpaidBillTotals_withEdgeCasesAndExclusions() =
        runBlocking {
            val viewModel = buildViewModel()
            val now = System.currentTimeMillis()

            insertReminder(
                reminderId = "bill-overdue-1",
                type = ReminderType.BILL,
                title = "HDFC Credit Card",
                provider = "HDFC",
                amountPaise = 125_000L,
                eventEpochMillis = now - 3_600_000L,
                status = ReminderStatus.ACTIVE,
                snoozedUntilMillis = now + 7_200_000L,
            )
            insertReminder(
                reminderId = "bill-upcoming-1",
                type = ReminderType.BILL,
                title = "BESCOM Electricity",
                provider = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = now + 86_400_000L,
                status = ReminderStatus.ACTIVE,
            )
            insertReminder(
                reminderId = "bill-null-amount",
                type = ReminderType.BILL,
                title = "Broadband Renewal",
                provider = "ACT",
                amountPaise = null,
                eventEpochMillis = now - 60_000L,
                status = ReminderStatus.ACTIVE,
            )
            insertReminder(
                reminderId = "bill-zero-amount",
                type = ReminderType.BILL,
                title = "Water Bill",
                provider = "BWSSB",
                amountPaise = 0L,
                eventEpochMillis = 0L,
                status = ReminderStatus.ACTIVE,
            )
            insertReminder(
                reminderId = "bill-suggested-past",
                type = ReminderType.BILL,
                title = "Suggested Gas Bill",
                provider = "GAIL",
                amountPaise = 90_000L,
                eventEpochMillis = now - 3_600_000L,
                status = ReminderStatus.SUGGESTED,
            )
            insertReminder(
                reminderId = "bill-completed-past",
                type = ReminderType.BILL,
                title = "Paid Mobile Bill",
                provider = "Airtel",
                amountPaise = 79_900L,
                eventEpochMillis = now - 86_400_000L,
                status = ReminderStatus.COMPLETED,
            )
            insertReminder(
                reminderId = "travel-past",
                type = ReminderType.TRAVEL,
                title = "Past Train",
                provider = "IRCTC",
                amountPaise = 50_000L,
                eventEpochMillis = now - 3_600_000L,
                status = ReminderStatus.ACTIVE,
            )

            val state = viewModel.uiState.first { !it.isLoading && it.activeReminders.size == 5 }

            assertEquals(4, state.unpaidBillsCount)
            assertEquals(309_000L, state.unpaidBillsTotalPaise)
            assertEquals(2, state.overdueBillsCount)

            val activeById = state.activeReminders.associateBy { it.reminderId }
            assertTrue("Snoozed past-due bill must stay overdue", activeById.getValue("bill-overdue-1").isOverdue)
            assertTrue("Past-due bill with null amount must be overdue", activeById.getValue("bill-null-amount").isOverdue)
            assertFalse("Future bill must not be overdue", activeById.getValue("bill-upcoming-1").isOverdue)
            assertFalse("Bill with eventEpochMillis <= 0 must not be overdue", activeById.getValue("bill-zero-amount").isOverdue)
            assertFalse("Non-bill reminder must not be overdue", activeById.getValue("travel-past").isOverdue)
            assertFalse("Suggested bill must not be overdue", state.suggestedReminders.single().isOverdue)
            assertFalse("Completed bill must not be overdue", state.completedReminders.single().isOverdue)
        }

    @Test
    fun uiState_updatesUnpaidBillsSummaryOnSearchAndStagedCompletion() =
        runBlocking {
            val viewModel = buildViewModel()
            val now = System.currentTimeMillis()

            insertReminder(
                reminderId = "bill-hdfc",
                type = ReminderType.BILL,
                title = "HDFC Card Due",
                provider = "HDFC",
                amountPaise = 200_000L,
                eventEpochMillis = now - 3_600_000L,
                status = ReminderStatus.ACTIVE,
            )
            insertReminder(
                reminderId = "bill-bescom",
                type = ReminderType.BILL,
                title = "BESCOM Power",
                provider = "BESCOM",
                amountPaise = 150_000L,
                eventEpochMillis = now + 86_400_000L,
                status = ReminderStatus.ACTIVE,
            )

            val initial = viewModel.uiState.first { !it.isLoading && it.unpaidBillsCount == 2 }
            assertEquals(350_000L, initial.unpaidBillsTotalPaise)
            assertEquals(1, initial.overdueBillsCount)

            // Search narrows totals and overdue count to matching active bills
            viewModel.onSearchQueryChange("BESCOM")
            val filtered = viewModel.uiState.first { it.searchQuery == "BESCOM" && it.unpaidBillsCount == 1 }
            assertEquals(150_000L, filtered.unpaidBillsTotalPaise)
            assertEquals(0, filtered.overdueBillsCount)

            viewModel.onSearchQueryChange("")
            viewModel.uiState.first { it.searchQuery.isEmpty() && it.unpaidBillsCount == 2 }

            // Staged completion excludes the bill immediately; cancel restores it
            viewModel.onStageReminderCompletion("bill-hdfc")
            val staged = viewModel.uiState.first { it.unpaidBillsCount == 1 }
            assertEquals(150_000L, staged.unpaidBillsTotalPaise)
            assertEquals(0, staged.overdueBillsCount)

            viewModel.onCancelStagedReminderCompletion("bill-hdfc")
            val restored = viewModel.uiState.first { it.unpaidBillsCount == 2 }
            assertEquals(350_000L, restored.unpaidBillsTotalPaise)
            assertEquals(1, restored.overdueBillsCount)
        }

    @Test
    fun onForegroundResume_refreshesTimeAndTransitionsBillToOverdue() =
        runBlocking {
            val viewModel = buildViewModel()
            val baseTime = 1_800_000_000_000L
            var fakeNow = baseTime
            viewModel.currentTimeMillisProvider = { fakeNow }
            viewModel.onForegroundResume()

            insertReminder(
                reminderId = "bill-crossing-due",
                type = ReminderType.BILL,
                title = "Postpaid Mobile",
                provider = "Jio",
                amountPaise = 59_900L,
                eventEpochMillis = baseTime + 60_000L,
                status = ReminderStatus.ACTIVE,
            )

            val beforeDue = viewModel.uiState.first { !it.isLoading && it.unpaidBillsCount == 1 }
            assertEquals(0, beforeDue.overdueBillsCount)
            assertFalse(beforeDue.activeReminders.single().isOverdue)

            fakeNow = baseTime + 120_000L
            viewModel.onForegroundResume()

            val afterDue = viewModel.uiState.first { it.overdueBillsCount == 1 }
            assertTrue(afterDue.activeReminders.single().isOverdue)
            assertEquals(59_900L, afterDue.unpaidBillsTotalPaise)
        }

    @Suppress("LongParameterList")
    private suspend fun insertReminder(
        reminderId: String,
        type: ReminderType,
        title: String,
        provider: String?,
        amountPaise: Long?,
        eventEpochMillis: Long,
        status: ReminderStatus,
        snoozedUntilMillis: Long? = null,
    ) {
        val createdAt = 1_700_000_000_000L
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                reminderType = type.name,
                title = title,
                providerName = provider,
                amountPaise = amountPaise,
                eventEpochMillis = eventEpochMillis,
                status = status.name,
                createdAtEpochMillis = createdAt,
                updatedAtEpochMillis = createdAt,
            ),
        )
        database.reminderScheduleDao().upsertSchedules(
            listOf(
                ReminderScheduleEntity(
                    scheduleId = "sched-$reminderId",
                    reminderId = reminderId,
                    triggerEpochMillis = eventEpochMillis,
                    snoozedUntilMillis = snoozedUntilMillis,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = createdAt,
                    updatedAtEpochMillis = createdAt,
                ),
            ),
        )
    }

    @Suppress("LongMethod")
    private fun buildViewModel(): RemindersViewModel {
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

                override fun createRequestExactAlarmIntent(): Intent = Intent("TEST_EXACT_ALARM")
            }
        val fallbackWorkScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        val smsRoleController =
            object : SmsRoleController {
                override val sdkInt: Int = 34
                override val packageName: String = context.packageName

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
        val dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler = fallbackWorkScheduler,
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = testDispatcher,
            )
        val testDispatchers =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = testDispatcher
                override val io: CoroutineDispatcher = testDispatcher
                override val default: CoroutineDispatcher = testDispatcher
            }
        return RemindersViewModel(
            reminderDao = database.reminderScheduleDao(),
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = dispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            dispatcherProvider = testDispatchers,
        )
    }
}
