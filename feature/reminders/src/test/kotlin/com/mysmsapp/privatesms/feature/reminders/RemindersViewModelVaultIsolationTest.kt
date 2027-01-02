package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod", "LongParameterList")
class RemindersViewModelVaultIsolationTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var appContext: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var radioDispatcher: ScheduledSmsRadioDispatcher
    private lateinit var exactAlarmCapability: ExactAlarmCapability
    private val sentSmsCount = AtomicInteger(0)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        sentSmsCount.set(0)
        appContext = ApplicationProvider.getApplicationContext()
        appContext
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        dbFile = File(appContext.cacheDir, "reminders_vault_isolation_${System.nanoTime()}.db").apply { delete() }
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
                smsRadioTransport = createCountingTransport(),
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
    fun lockedVault_excludesVaultedNeedsAttentionMessagesAndBlocksRetry() =
        runTest {
            val now = System.currentTimeMillis()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )

            // 1. Vaulted by threadId + address
            insertAttentionMessage(
                scheduleUuid = "vaulted-attention-42",
                conversationId = 42L,
                recipientAddress = "+15550100123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now,
            )
            // 2. Vaulted by formatted phone variant
            insertAttentionMessage(
                scheduleUuid = "vaulted-attention-formatted",
                conversationId = 0L,
                recipientAddress = "+1 (555) 010-0123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.FAILED,
                now = now + 1_000L,
            )
            // 3. Vaulted by Group MMS member in groupRecipientsJson
            insertAttentionMessage(
                scheduleUuid = "vaulted-attention-group-mms",
                conversationId = 77L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199999", "+1 (555) 010-0123")),
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now + 2_000L,
            )
            // 4. Public control row
            insertAttentionMessage(
                scheduleUuid = "public-attention-99",
                conversationId = 99L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = null,
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now + 3_000L,
            )

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel = buildViewModel(vaultAuthSessionManager = vaultAuth)

            val uiState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.needsAttentionMessages.isNotEmpty() }
                }

            assertEquals(
                "Only public control needs-attention message may be visible while Vault is locked",
                listOf("public-attention-99"),
                uiState.needsAttentionMessages.map { it.scheduleUuid },
            )

            // Guarded retry on vaulted scheduleUuid must be rejected without dispatching SMS
            viewModel.onRetryFailedSmsParts("vaulted-attention-42")
            assertEquals("Vaulted retry must not invoke SMS radio", 0, sentSmsCount.get())
            val after = database.scheduledMessageLedgerDao().getWithParts("vaulted-attention-42")!!.message
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, after.state)
            assertEquals(0, after.attemptCount)
        }

    @Test
    fun lockedVault_failsClosedWhenVaultedThreadsFlowThrows() =
        runTest {
            val now = System.currentTimeMillis()
            insertAttentionMessage(
                scheduleUuid = "ambiguous-attention-when-vault-rules-fail",
                conversationId = 42L,
                recipientAddress = "+15550100123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.NEEDS_ATTENTION,
                now = now,
            )

            val realDao = database.scheduledMessageLedgerDao()
            val failingVaultRulesDao =
                java.lang.reflect.Proxy.newProxyInstance(
                    com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao::class.java.classLoader,
                    arrayOf(com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao::class.java),
                ) { _, method, args ->
                    if (method.name == "observeAllVaultedThreads") {
                        kotlinx.coroutines.flow.flow<List<VaultedThreadEntity>> {
                            error("Simulated vault rules query failure")
                        }
                    } else {
                        method.invoke(realDao, *(args ?: emptyArray()))
                    }
                } as com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel =
                buildViewModel(
                    ledgerDao = failingVaultRulesDao,
                    vaultAuthSessionManager = vaultAuth,
                )

            val uiState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading }
                }
            assertEquals(
                "Reminders must fail closed with empty needsAttentionMessages when vault rules query fails",
                emptyList<String>(),
                uiState.needsAttentionMessages.map { it.scheduleUuid },
            )
        }

    @Test
    fun lockedVault_hidesPreRegisteredContactNeedsAttentionAndFailsClosedOnCorruptedJson() =
        runTest {
            val now = System.currentTimeMillis()
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550107788", nowMillis = now)

            insertAttentionMessage(
                scheduleUuid = "pre-reg-failed-schedule",
                conversationId = 81L,
                recipientAddress = "+1 (555) 010-7788",
                groupRecipientsJson = null,
                state = ScheduledMessageState.FAILED,
                now = now,
            )
            insertAttentionMessage(
                scheduleUuid = "public-failed-schedule",
                conversationId = 82L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = null,
                state = ScheduledMessageState.FAILED,
                now = now,
            )

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel =
                buildViewModel(
                    vaultAuthSessionManager = vaultAuth,
                    vaultMembershipResolver = VaultMembershipResolver(database.vaultTrashDao(), preRegStore),
                )

            val uiState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading }
                }
            assertEquals(listOf("public-failed-schedule"), uiState.needsAttentionMessages.map { it.scheduleUuid })

            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "broken-json",
                    createdAtEpochMillis = now + 1L,
                    updatedAtEpochMillis = now + 1L,
                ),
            )
            val failClosedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.needsAttentionMessages.isEmpty() }
                }
            assertEquals(emptyList<String>(), failClosedState.needsAttentionMessages.map { it.scheduleUuid })
        }

    @Test
    fun preRegisteredVaultContactRemindersAreHiddenAcrossAllSectionsAndFailClosedOnCorruptedJson() =
        runTest {
            val now = System.currentTimeMillis()
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550107788", nowMillis = now)

            database.reminderScheduleDao().upsertReminders(
                listOf(
                    // Pre-registered vaulted reminders across all three sections
                    sampleReminder(
                        reminderId = "vault-suggested",
                        status = ReminderStatus.SUGGESTED,
                        reminderType = ReminderType.BILL,
                        dueEpochMillis = now + 60_000L,
                        conversationSender = "+1 (555) 010-7788",
                    ),
                    sampleReminder(
                        reminderId = "vault-active",
                        status = ReminderStatus.ACTIVE,
                        reminderType = ReminderType.BILL,
                        dueEpochMillis = now + 120_000L,
                        normalizedSenderKey = "+15550107788",
                    ),
                    sampleReminder(
                        reminderId = "vault-completed",
                        status = ReminderStatus.COMPLETED,
                        reminderType = ReminderType.BILL,
                        dueEpochMillis = now - 60_000L,
                        conversationSender = "+15550107788",
                    ),
                    // Public reminders across all three sections + standalone manual CUSTOM reminder
                    sampleReminder(
                        reminderId = "public-suggested",
                        status = ReminderStatus.SUGGESTED,
                        reminderType = ReminderType.BILL,
                        dueEpochMillis = now + 60_000L,
                        conversationSender = "+15550199999",
                    ),
                    sampleReminder(
                        reminderId = "public-active",
                        status = ReminderStatus.ACTIVE,
                        reminderType = ReminderType.BILL,
                        dueEpochMillis = now + 120_000L,
                        conversationSender = "+15550199999",
                    ),
                    sampleReminder(
                        reminderId = "manual-custom-active",
                        status = ReminderStatus.ACTIVE,
                        reminderType = ReminderType.CUSTOM,
                        dueEpochMillis = now + 180_000L,
                        sourceThreadId = null,
                        normalizedSenderKey = null,
                        conversationSender = null,
                    ),
                    sampleReminder(
                        reminderId = "public-completed",
                        status = ReminderStatus.COMPLETED,
                        reminderType = ReminderType.BILL,
                        dueEpochMillis = now - 60_000L,
                        conversationSender = "+15550199999",
                    ),
                ),
            )

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel =
                buildViewModel(
                    vaultAuthSessionManager = vaultAuth,
                    vaultMembershipResolver = VaultMembershipResolver(database.vaultTrashDao(), preRegStore),
                )

            val uiState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        !it.isLoading &&
                            it.suggestedReminders.isNotEmpty() &&
                            it.activeReminders.isNotEmpty() &&
                            it.completedReminders.isNotEmpty()
                    }
                }
            assertEquals(listOf("public-suggested"), uiState.suggestedReminders.map { it.reminderId })
            assertEquals(
                listOf("public-active", "manual-custom-active"),
                uiState.activeReminders.map { it.reminderId },
            )
            assertEquals(listOf("public-completed"), uiState.completedReminders.map { it.reminderId })

            // Malformed JSON must fail closed across all three reminder sections
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "broken-json",
                    createdAtEpochMillis = now + 1L,
                    updatedAtEpochMillis = now + 1L,
                ),
            )
            val failClosedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        !it.isLoading &&
                            it.suggestedReminders.isEmpty() &&
                            it.activeReminders.isEmpty() &&
                            it.completedReminders.isEmpty()
                    }
                }
            assertEquals(emptyList<String>(), failClosedState.suggestedReminders.map { it.reminderId })
            assertEquals(emptyList<String>(), failClosedState.activeReminders.map { it.reminderId })
            assertEquals(emptyList<String>(), failClosedState.completedReminders.map { it.reminderId })
        }

    private fun sampleReminder(
        reminderId: String,
        status: ReminderStatus,
        reminderType: ReminderType,
        dueEpochMillis: Long,
        sourceThreadId: Long? = null,
        normalizedSenderKey: String? = null,
        conversationSender: String? = null,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = reminderId,
            reminderType = reminderType.name,
            title = "Reminder $reminderId",
            eventEpochMillis = dueEpochMillis,
            status = status.name,
            createdAtEpochMillis = dueEpochMillis - 10_000L,
            updatedAtEpochMillis = dueEpochMillis - 10_000L,
            sourceThreadId = sourceThreadId,
            normalizedSenderKey = normalizedSenderKey,
            conversationSender = conversationSender,
        )

    private fun buildViewModel(
        ledgerDao: com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao = database.scheduledMessageLedgerDao(),
        vaultAuthSessionManager: VaultAuthSessionManager,
        vaultMembershipResolver: VaultMembershipResolver? = null,
    ): RemindersViewModel =
        RemindersViewModel(
            reminderDao = database.reminderScheduleDao(),
            ledgerDao = ledgerDao,
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            dispatcherProvider =
                object : DispatcherProvider {
                    override val io: CoroutineDispatcher = testDispatcher
                    override val default: CoroutineDispatcher = testDispatcher
                    override val main: CoroutineDispatcher = testDispatcher
                },
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultTrashDao = database.vaultTrashDao(),
            vaultMembershipResolver = vaultMembershipResolver,
        )

    private suspend fun insertAttentionMessage(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        groupRecipientsJson: String?,
        state: ScheduledMessageState,
        now: Long,
    ) {
        val body = "Failed body $scheduleUuid"
        database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = scheduleUuid,
                    conversationId = conversationId,
                    recipientAddress = recipientAddress,
                    recipientDisplayName = recipientAddress,
                    groupRecipientsJson = groupRecipientsJson,
                    bodyText = body,
                    scheduledForEpochMillis = now - 60_000L,
                    exactAlarmGranted = true,
                    state = state.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now - 120_000L,
                    updatedAtEpochMillis = now - 60_000L,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = body.length,
                        state = ScheduledMessagePartState.FAILED.name,
                        requestCode = scheduleUuid.hashCode(),
                        attemptCount = 0,
                        createdAtEpochMillis = now - 120_000L,
                        updatedAtEpochMillis = now - 60_000L,
                    ),
                ),
        )
    }

    private fun createCountingTransport(): SmsRadioTransport =
        object : SmsRadioTransport {
            override fun sendSinglePart(
                subId: Int?,
                recipientAddress: String,
                text: String,
                sentIntent: PendingIntent,
            ) {
                sentSmsCount.incrementAndGet()
            }

            override fun sendMultipart(
                subId: Int?,
                recipientAddress: String,
                parts: List<String>,
                sentIntents: List<PendingIntent>,
            ) {
                sentSmsCount.incrementAndGet()
            }
        }

    private fun createNoOpInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private fun createGrantedRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = appContext.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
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
