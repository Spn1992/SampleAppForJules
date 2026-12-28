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
class BillPaymentLedgerRemindersViewModelTest {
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
        dbFile = File(context.cacheDir, "bill_ledger_vm_${System.nanoTime()}.db").apply { delete() }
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
    fun `logging partial payment updates unpaidBillsTotalPaise and deleting payment reopens completed bill`() =
        runBlocking {
            val viewModel = buildViewModel()
            val now = System.currentTimeMillis()
            val dueAt = now + 86_400_000L

            database.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    reminderId = "bill-5k",
                    reminderType = ReminderType.BILL.name,
                    status = ReminderStatus.ACTIVE.name,
                    title = "HDFC Credit Card",
                    providerName = "HDFC",
                    amountPaise = 500_000L,
                    eventEpochMillis = dueAt,
                    sourceMessageId = null,
                    referenceCode = "Card XX4821",
                    recurrenceRule = null,
                    createdAtEpochMillis = now - 60_000L,
                    updatedAtEpochMillis = now - 60_000L,
                ),
            )
            database.reminderScheduleDao().upsertSchedules(
                listOf(
                    ReminderScheduleEntity(
                        scheduleId = "sched-bill-5k",
                        reminderId = "bill-5k",
                        triggerEpochMillis = dueAt,
                        snoozedUntilMillis = null,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now - 60_000L,
                        updatedAtEpochMillis = now - 60_000L,
                    ),
                ),
            )

            val initialState = viewModel.uiState.first { it.activeReminders.any { r -> r.reminderId == "bill-5k" } }
            assertEquals(500_000L, initialState.unpaidBillsTotalPaise)

            // Log Rs 2,000 manual partial payment against Rs 5,000 bill
            viewModel.onLogPartialPayment(reminderId = "bill-5k", amountPaise = 200_000L, note = "UPI part payment")
            val partialState =
                viewModel.uiState.first { state ->
                    state.activeReminders.any { it.reminderId == "bill-5k" && it.paidAmountPaise == 200_000L }
                }
            assertEquals(300_000L, partialState.unpaidBillsTotalPaise)
            val card = partialState.activeReminders.single { it.reminderId == "bill-5k" }
            assertEquals(300_000L, card.remainingAmountPaise)
            assertEquals(1, card.payments.size)

            // Log remaining Rs 3,000 -> moves to completedReminders
            viewModel.onLogPartialPayment(reminderId = "bill-5k", amountPaise = 300_000L, note = "Final part")
            val completedState =
                viewModel.uiState.first { state ->
                    state.completedReminders.any { it.reminderId == "bill-5k" }
                }
            assertEquals(0L, completedState.unpaidBillsTotalPaise)
            val completedCard = completedState.completedReminders.single { it.reminderId == "bill-5k" }
            assertEquals(2, completedCard.payments.size)

            // Delete second payment -> reopens bill as ACTIVE with remaining Rs 3,000
            val secondPaymentId = completedCard.payments.first { it.amountPaise == 300_000L }.paymentId
            viewModel.onDeleteBillPayment(secondPaymentId)
            val reopenedState =
                viewModel.uiState.first { state ->
                    state.activeReminders.any { it.reminderId == "bill-5k" }
                }
            assertEquals(300_000L, reopenedState.unpaidBillsTotalPaise)
            assertTrue(reopenedState.completedReminders.none { it.reminderId == "bill-5k" })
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
