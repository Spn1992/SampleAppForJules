package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class RemindersFinanceLockTest {
    private lateinit var database: PrivateSmsDatabase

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
    fun `RemindersViewModel hides AutoPay notices while locked, keeps non-financial reminders, and reveals on unlock`() =
        runBlocking {
            seedRemindersAndAutoPay()
            val financeAuth =
                FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    configureFinancePin("2468".toCharArray())
                    setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                    lockSession()
                }
            val viewModel = buildViewModel(financeAuth)

            val lockedState = withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }
            assertTrue(lockedState.isFinanceLocked)
            assertTrue(lockedState.autoPayNotices.isEmpty())
            assertEquals(1, lockedState.activeReminders.size)
            assertEquals("BESCOM Electricity Bill", lockedState.activeReminders.single().title)

            financeAuth.unlockWithBiometricSuccess()
            val unlockedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && !it.isFinanceLocked && it.autoPayNotices.isNotEmpty() }
                }
            assertFalse(unlockedState.isFinanceLocked)
            assertEquals(1, unlockedState.autoPayNotices.size)
            assertEquals("rem-1", unlockedState.autoPayNotices.single().reminderId)
            assertEquals(1, unlockedState.activeReminders.size)

            financeAuth.lockSession()
            val relockedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.isFinanceLocked }
                }
            assertTrue(relockedState.autoPayNotices.isEmpty())
            assertEquals(1, relockedState.activeReminders.size)
        }

    @Test
    fun `RemindersViewModel exposes AutoPay notices when Finance Passbook Lock is disabled`() =
        runBlocking {
            seedRemindersAndAutoPay()
            val financeAuth = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel = buildViewModel(financeAuth)

            val state = withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }
            assertFalse(state.isFinanceLocked)
            assertEquals(1, state.autoPayNotices.size)
            assertEquals("rem-1", state.autoPayNotices.single().reminderId)
            assertEquals(1, state.activeReminders.size)
        }

    @Test
    fun `RemindersViewModel onEditReminder preserves BILL type providerName and amountPaise while Finance Lock is active`() =
        runBlocking {
            seedRemindersAndAutoPay()
            val financeAuth =
                FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    configureFinancePin("2468".toCharArray())
                    setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                    lockSession()
                }
            val viewModel = buildViewModel(financeAuth)
            val updatedDue = 1_765_900_000_000L + 172_800_000L

            // Attempt type switch + metadata wipe while Finance Lock is active
            viewModel.onEditReminder(
                reminderId = "bill-1",
                title = "BESCOM Updated Title",
                reminderType = ReminderType.CUSTOM,
                triggerEpochMillis = updatedDue,
                providerName = null,
                amountPaise = null,
                updateBillMetadata = true,
            )

            val updatedRow =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.activeReminders.any {
                            it.reminderId == "bill-1" && it.title == "BESCOM Updated Title"
                        }
                    }
                    requireNotNull(database.reminderScheduleDao().getReminderWithSchedules("bill-1")).reminder
                }

            assertEquals("BESCOM Updated Title", updatedRow.title)
            assertEquals(ReminderType.BILL.name, updatedRow.reminderType)
            assertEquals("BESCOM", updatedRow.providerName)
            assertEquals(184_000L, updatedRow.amountPaise)

            // Also verify older overload path (updateBillMetadata = false) cannot wipe via type switch
            viewModel.onEditReminder(
                reminderId = "bill-1",
                title = "BESCOM Second Edit",
                reminderType = ReminderType.CUSTOM,
                triggerEpochMillis = updatedDue + 3_600_000L,
                updateBillMetadata = false,
            )

            val secondRow =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.activeReminders.any {
                            it.reminderId == "bill-1" && it.title == "BESCOM Second Edit"
                        }
                    }
                    requireNotNull(database.reminderScheduleDao().getReminderWithSchedules("bill-1")).reminder
                }

            assertEquals("BESCOM Second Edit", secondRow.title)
            assertEquals(ReminderType.BILL.name, secondRow.reminderType)
            assertEquals("BESCOM", secondRow.providerName)
            assertEquals(184_000L, secondRow.amountPaise)
        }

    private suspend fun seedRemindersAndAutoPay() {
        val now = 1_765_900_000_000L
        database.passbookDao().upsertReminders(
            listOf(
                SmartReminderEntity(
                    reminderId = "rem-1",
                    sourceSmsId = "sms-fin-1",
                    linkedTransactionId = "txn-fin-1",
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
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = "bill-1",
                reminderType = ReminderType.BILL.name,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                eventEpochMillis = now + 86_400_000L,
                status = ReminderStatus.ACTIVE.name,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
    }

    private fun buildViewModel(financeAuth: FinanceAuthSessionManager): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val exactAlarmCapability = createExactAlarmCapability()
        val (coordinator, radioDispatcher) = createScheduleStack(context, exactAlarmCapability)
        return RemindersViewModel(
            reminderDao = database.reminderScheduleDao(),
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = financeAuth,
        )
    }

    private fun createExactAlarmCapability(): ExactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent()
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
        val smsRoleController = createSmsRoleController(context)
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val radioTransport =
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
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = radioTransport,
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
                smsRoleController = smsRoleController,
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
