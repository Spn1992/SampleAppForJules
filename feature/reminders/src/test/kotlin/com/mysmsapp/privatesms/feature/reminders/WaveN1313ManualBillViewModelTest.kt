package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class WaveN1313ManualBillViewModelTest {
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
        dbFile = File(context.cacheDir, "wave_n1313_vm_${System.nanoTime()}.db").apply { delete() }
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
    fun createManualBillWithAmountAndBiller_updatesUnpaidBillsTotalAndRanksMatchingPassbookDebit() =
        runBlocking {
            val now = System.currentTimeMillis()
            seedPassbookDebits(now)
            val viewModel = buildViewModel()

            viewModel.onCreateReminder(
                title = "Monthly Apartment Rent",
                reminderType = ReminderType.BILL,
                triggerEpochMillis = now + 86_400_000L,
                providerName = "Sunrise Properties",
                recurrenceRule = "FREQ=MONTHLY",
                alertOffsetsMillis = listOf(0L, 3_600_000L),
                amountPaise = 2_500_000L,
            )

            val createdState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.activeReminders.size == 1 }
                }
            val manualBill = createdState.activeReminders.single()
            assertEquals("Sunrise Properties", manualBill.providerName)
            assertEquals(2_500_000L, manualBill.amountPaise)
            assertEquals(2_500_000L, createdState.unpaidBillsTotalPaise)
            assertEquals(1, createdState.unpaidBillsCount)

            // Open bill payment ledger dialog -> Passbook debit matching biller & amount ranks first
            viewModel.onBillPaymentLedgerDialogOpened(manualBill.reminderId)
            val rankedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.passbookDebitCandidates.size == 2 }
                }
            assertEquals("txn-rent-match", rankedState.passbookDebitCandidates.first().transactionId)
        }

    @Test
    fun editManualBill_updatesAmountAndBillerPreservingAlertsAndRecurrence_andSwitchAwayClearsTotal() =
        runBlocking {
            val now = System.currentTimeMillis()
            val dueMillis = now + 5 * 86_400_000L
            val viewModel = buildViewModel()

            viewModel.onCreateReminder(
                title = "Electricity Bill",
                reminderType = ReminderType.BILL,
                triggerEpochMillis = dueMillis,
                providerName = "BESCOM",
                recurrenceRule = "FREQ=MONTHLY",
                alertOffsetsMillis = listOf(0L, 86_400_000L),
                amountPaise = 184_000L,
            )

            val initialState =
                viewModel.awaitState { !it.isLoading && it.activeReminders.size == 1 }
            val billId = initialState.activeReminders.single().reminderId
            assertEquals(184_000L, initialState.unpaidBillsTotalPaise)

            viewModel.onEditReminder(
                reminderId = billId,
                title = "Electricity Bill",
                reminderType = ReminderType.BILL,
                triggerEpochMillis = dueMillis,
                recurrenceRule = "FREQ=MONTHLY",
                providerName = "Tata Power",
                amountPaise = 215_050L,
                updateBillMetadata = true,
            )

            val editedState =
                viewModel.awaitState { it.activeReminders.singleOrNull()?.amountPaise == 215_050L }
            val editedBill = editedState.activeReminders.single()
            assertEquals("Tata Power", editedBill.providerName)
            assertEquals(215_050L, editedBill.amountPaise)
            assertEquals("FREQ=MONTHLY;INTERVAL=1", editedBill.recurrenceRule)
            assertEquals(listOf(0L, 86_400_000L), editedBill.alertOffsetsMillis.sorted())
            assertEquals(215_050L, editedState.unpaidBillsTotalPaise)

            viewModel.onEditReminder(
                reminderId = billId,
                title = "Check meter reading",
                reminderType = ReminderType.CUSTOM,
                triggerEpochMillis = dueMillis,
                recurrenceRule = null,
                providerName = null,
                amountPaise = null,
                updateBillMetadata = true,
            )

            val switchedState =
                viewModel.awaitState { it.activeReminders.singleOrNull()?.reminderType == ReminderType.CUSTOM }
            val switched = switchedState.activeReminders.single()
            assertNull(switched.providerName)
            assertNull(switched.amountPaise)
            assertEquals(0L, switchedState.unpaidBillsTotalPaise)
            assertEquals(0, switchedState.unpaidBillsCount)
        }

    private suspend fun RemindersViewModel.awaitState(predicate: (RemindersUiState) -> Boolean): RemindersUiState =
        withTimeout(5_000L) { uiState.first(predicate) }

    @Suppress("LongMethod")
    private suspend fun seedPassbookDebits(now: Long) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms-1",
                    senderAddress = "AX-HDFCBK-S",
                    previewBody = "Rs 450 debited to Swiggy",
                    timestampEpochMillis = now - 60_000L,
                    simSlot = 0,
                    category = "FINANCE",
                    createdAt = now - 60_000L,
                    updatedAt = now - 60_000L,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms-2",
                    senderAddress = "AX-HDFCBK-S",
                    previewBody = "Rs 25000 debited to Sunrise Properties",
                    timestampEpochMillis = now - 3_600_000L,
                    simSlot = 0,
                    category = "FINANCE",
                    createdAt = now - 3_600_000L,
                    updatedAt = now - 3_600_000L,
                ),
            ),
        )
        database.passbookDao().upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "acct-hdfc-4821",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank XX4821",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4821",
                    reportedBalancePaise = 5_000_000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = now - 60_000L,
                    lastSmsId = "sms-1",
                    createdAt = now - 86_400_000L,
                    updatedAt = now,
                ),
            ),
        )
        database.passbookDao().upsertTransactions(
            listOf(
                FinancialTransactionEntity(
                    id = "txn-other-newer",
                    sourceSmsId = "sms-1",
                    pairedSourceSmsId = null,
                    accountId = "acct-hdfc-4821",
                    counterpartyAccountId = null,
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4821",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = "501512345671",
                    merchantRaw = "Swiggy",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    amountPaise = 45_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = now - 60_000L,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = 5_000_000L,
                    availableLimitAfterPaise = null,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = now - 60_000L,
                    updatedAt = now - 60_000L,
                ),
                FinancialTransactionEntity(
                    id = "txn-rent-match",
                    sourceSmsId = "sms-2",
                    pairedSourceSmsId = null,
                    accountId = "acct-hdfc-4821",
                    counterpartyAccountId = null,
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4821",
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = "501512345672",
                    merchantRaw = "Sunrise Properties",
                    merchantNormalized = "sunrise properties",
                    merchantDisplayName = "Sunrise Properties",
                    amountPaise = 2_500_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = now - 3_600_000L,
                    paymentRail = PaymentRail.NEFT,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = 4_955_000L,
                    availableLimitAfterPaise = null,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = now - 3_600_000L,
                    updatedAt = now - 3_600_000L,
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

                override fun createRequestExactAlarmIntent(): Intent = Intent()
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
