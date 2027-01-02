package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookMergedDuplicateObserver
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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
class WaveN1431AutoPayVisibilityTest {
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
    @Suppress("LongMethod")
    fun `RemindersViewModel filters hidden accounts and dropped duplicates live and from search`() =
        runBlocking {
            val now = 1_800_000_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    sampleSms(smsId = "sms-txn-visible", now = now),
                    sampleSms(smsId = "sms-txn-hidden", now = now),
                    sampleSms(smsId = "sms-txn-dup", now = now),
                ),
            )
            database.passbookDao().upsertTransactions(
                listOf(
                    sampleTransaction(id = "txn-visible", accountId = "acct-visible", merchant = "Netflix", now = now),
                    sampleTransaction(id = "txn-hidden", accountId = "acct-hidden", merchant = "SecretGym", now = now),
                    sampleTransaction(id = "txn-dup", accountId = "acct-visible", merchant = "SpotifyDup", now = now),
                ),
            )
            database.passbookDao().upsertReminders(
                listOf(
                    sampleReminder(
                        reminderId = "rem-visible",
                        linkedTransactionId = "txn-visible",
                        title = "Netflix AutoPay",
                        provider = "Netflix",
                        dueAtEpochMillis = now + 100_000L,
                        now = now,
                    ),
                    sampleReminder(
                        reminderId = "rem-hidden",
                        linkedTransactionId = "txn-hidden",
                        title = "SecretGym AutoPay",
                        provider = "SecretGym",
                        dueAtEpochMillis = now + 200_000L,
                        now = now,
                    ),
                    sampleReminder(
                        reminderId = "rem-dup",
                        linkedTransactionId = "txn-dup",
                        title = "SpotifyDup AutoPay",
                        provider = "SpotifyDup",
                        dueAtEpochMillis = now + 300_000L,
                        now = now,
                    ),
                    sampleReminder(
                        reminderId = "rem-null-acct",
                        linkedTransactionId = "txn-unjoined",
                        title = "Orphaned AutoPay",
                        provider = "CloudStorage",
                        dueAtEpochMillis = now + 400_000L,
                        now = now,
                    ),
                ),
            )

            val droppedIdsFlow = MutableStateFlow(setOf("txn-dup"))
            val hiddenAccountsFlow = MutableStateFlow(setOf("acct-hidden"))
            val observer =
                object : PassbookMergedDuplicateObserver {
                    override fun observeDroppedDuplicateTransactionIds(): Flow<Set<String>> = droppedIdsFlow

                    override fun observeHiddenAccountIds(): Flow<Set<String>> = hiddenAccountsFlow
                }

            val financeAuth = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel = buildViewModel(financeAuth = financeAuth, observer = observer)

            val initialState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.autoPayNotices.size == 2 }
                }
            assertEquals(
                listOf("rem-visible", "rem-null-acct"),
                initialState.autoPayNotices.map { it.reminderId },
            )

            // Search must not leak hidden-account or dropped-duplicate AutoPay notices
            viewModel.onSearchQueryChange("SecretGym")
            val hiddenSearchState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.searchQuery == "SecretGym" }
                }
            assertTrue(hiddenSearchState.autoPayNotices.isEmpty())

            viewModel.onSearchQueryChange("SpotifyDup")
            val dupSearchState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.searchQuery == "SpotifyDup" }
                }
            assertTrue(dupSearchState.autoPayNotices.isEmpty())

            viewModel.onSearchQueryChange("")
            withTimeout(5_000L) {
                viewModel.uiState.first { !it.isLoading && it.searchQuery.isEmpty() && it.autoPayNotices.size == 2 }
            }

            // Live unhide account -> SecretGym reappears immediately
            hiddenAccountsFlow.value = emptySet()
            val unhiddenState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.autoPayNotices.size == 3 }
                }
            assertEquals(
                listOf("rem-visible", "rem-hidden", "rem-null-acct"),
                unhiddenState.autoPayNotices.map { it.reminderId },
            )

            // Live hide account again -> SecretGym disappears immediately
            hiddenAccountsFlow.value = setOf("acct-hidden")
            val rehiddenState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.autoPayNotices.size == 2 }
                }
            assertEquals(
                listOf("rem-visible", "rem-null-acct"),
                rehiddenState.autoPayNotices.map { it.reminderId },
            )

            // Live drop of null-account notice's linkedTransactionId -> excluded too
            droppedIdsFlow.value = setOf("txn-dup", "txn-unjoined")
            val droppedOrphanState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.autoPayNotices.size == 1 }
                }
            assertEquals(listOf("rem-visible"), droppedOrphanState.autoPayNotices.map { it.reminderId })
        }

    private fun sampleSms(
        smsId: String,
        now: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = "AD-HDFCBK",
            previewBody = "AutoPay mandate scheduled",
            timestampEpochMillis = now,
            simSlot = 0,
            category = "FINANCE",
            createdAt = now,
            updatedAt = now,
        )

    private fun sampleTransaction(
        id: String,
        accountId: String,
        merchant: String,
        now: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = "sms-$id",
            pairedSourceSmsId = null,
            accountId = accountId,
            counterpartyAccountId = null,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            counterpartyLast4 = null,
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = "UMN-$id",
            rrn = null,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = 64_900L,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = now + 86_400_000L,
            occurredAtEpochMillis = now,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = now,
            updatedAt = now,
        )

    @Suppress("LongParameterList")
    private fun sampleReminder(
        reminderId: String,
        linkedTransactionId: String,
        title: String,
        provider: String,
        dueAtEpochMillis: Long,
        now: Long,
    ): SmartReminderEntity =
        SmartReminderEntity(
            reminderId = reminderId,
            sourceSmsId = "sms-$reminderId",
            linkedTransactionId = linkedTransactionId,
            title = title,
            provider = provider,
            amountPaise = 64_900L,
            dueAtEpochMillis = dueAtEpochMillis,
            umnOrMandateRef = "UMN-$reminderId",
            accountLast4 = "4821",
            state = ReminderLifecycleState.ACTIVE,
            createdAt = now,
            updatedAt = now,
        )

    @Suppress("LongMethod")
    private fun buildViewModel(
        financeAuth: FinanceAuthSessionManager,
        observer: PassbookMergedDuplicateObserver,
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

                override fun createRequestExactAlarmIntent(): Intent = Intent("TEST_EXACT_ALARM")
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
        return RemindersViewModel(
            reminderDao = database.reminderScheduleDao(),
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = financeAuth,
            passbookMergedDuplicateObserver = observer,
        )
    }
}
