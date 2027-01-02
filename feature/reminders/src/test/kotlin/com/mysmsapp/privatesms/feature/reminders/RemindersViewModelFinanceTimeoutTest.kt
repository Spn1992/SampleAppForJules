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
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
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
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RemindersViewModelFinanceTimeoutTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var appContext: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var radioDispatcher: ScheduledSmsRadioDispatcher
    private lateinit var exactAlarmCapability: ExactAlarmCapability

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        appContext = ApplicationProvider.getApplicationContext()
        dbFile = File(appContext.cacheDir, "reminders_finance_timeout_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(appContext, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent("android.settings.TEST")
            }
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = appContext,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = appContext,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createNoOpTransport(),
                providerStore = TelephonySmsProviderStore(appContext, createNoOpInboxSorter()),
                smsRoleController = createGrantedRoleController(),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
                vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = appContext,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler = createNoOpFallbackScheduler(),
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = testDispatcher,
            )
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        Dispatchers.resetMain()
    }

    @Test
    fun expiredFinanceSessionReportsLockedAndBlocksBillMetadataEditWithoutTimerTick() =
        runTest {
            var nowMillis = 1_750_000_000_000L
            val timeoutMillis = FinanceAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
            val financeAuth =
                FinanceAuthSessionManager(
                    clockMillis = { nowMillis },
                    inactivityTimeoutMillis = timeoutMillis,
                    pbkdf2Iterations = 10_000,
                ).apply {
                    configureFinancePin("2468".toCharArray())
                    setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                }

            database.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    reminderId = "bill-hdfc-timeout",
                    reminderType = ReminderType.BILL.name,
                    title = "HDFC Credit Card Bill",
                    providerName = "HDFC Bank",
                    amountPaise = 12_500_00L,
                    eventEpochMillis = nowMillis + 86_400_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = nowMillis - 10_000L,
                    updatedAtEpochMillis = nowMillis - 10_000L,
                ),
            )

            val activeViewModel = buildViewModel(financeAuth)
            assertFalse(activeViewModel.uiState.value.isFinanceLocked)

            // Expire Finance session without invoking checkAutoLockOnTimeout() or any UI timer.
            nowMillis += timeoutMillis

            // Editing an existing bill must fail closed and preserve protected bill metadata.
            activeViewModel.onEditReminder(
                reminderId = "bill-hdfc-timeout",
                title = "HDFC Credit Card Bill Updated",
                reminderType = ReminderType.CUSTOM,
                triggerEpochMillis = nowMillis + 172_800_000L,
                providerName = "Tampered Bank",
                amountPaise = 100L,
                updateBillMetadata = true,
            )

            val updated = database.reminderScheduleDao().getReminderWithSchedules("bill-hdfc-timeout")!!.reminder
            assertEquals(ReminderType.BILL.name, updated.reminderType)
            assertEquals("HDFC Bank", updated.providerName)
            assertEquals(12_500_00L, updated.amountPaise)
            assertFalse(financeAuth.isFinanceUnlocked.value)

            // A freshly created ViewModel also reports the expired session as locked immediately.
            val freshViewModel = buildViewModel(financeAuth)
            assertTrue(freshViewModel.uiState.value.isFinanceLocked)
        }

    private fun buildViewModel(financeAuthSessionManager: FinanceAuthSessionManager): RemindersViewModel =
        RemindersViewModel(
            reminderDao = database.reminderScheduleDao(),
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = financeAuthSessionManager,
            dispatcherProvider =
                object : DispatcherProvider {
                    override val io: CoroutineDispatcher = testDispatcher
                    override val default: CoroutineDispatcher = testDispatcher
                    override val main: CoroutineDispatcher = testDispatcher
                },
            vaultAuthSessionManager = VaultAuthSessionManager(pbkdf2Iterations = 10_000),
            vaultTrashDao = database.vaultTrashDao(),
        )

    private fun createNoOpTransport(): SmsRadioTransport =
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

    private fun createNoOpInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(categorizedMessages = 0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }

    private fun createGrantedRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = appContext.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent("android.intent.action.TEST_ROLE")

            override fun createAppInfoSettingsIntent(): Intent = Intent("android.intent.action.TEST_SETTINGS")
        }

    private fun createNoOpFallbackScheduler(): FallbackWorkScheduler =
        object : FallbackWorkScheduler {
            override fun scheduleInexactFallbackWork(
                uniqueKey: String,
                delayMillis: Long,
            ) = Unit

            override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
        }
}
