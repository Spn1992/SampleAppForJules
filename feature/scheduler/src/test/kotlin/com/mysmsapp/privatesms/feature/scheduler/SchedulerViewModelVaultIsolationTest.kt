package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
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
@Suppress("LongMethod", "LongParameterList")
class SchedulerViewModelVaultIsolationTest {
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
        appContext
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        dbFile = File(appContext.cacheDir, "scheduler_vault_isolation_${System.nanoTime()}.db").apply { delete() }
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
    fun lockedVault_excludesVaultedThreadFormattedPhoneAndGroupMmsWhileKeepingPublicControl() =
        runTest {
            val now = System.currentTimeMillis()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )

            // 1. Vaulted by threadId and normalized address
            insertScheduled(
                scheduleUuid = "vaulted-thread-42",
                conversationId = 42L,
                recipientAddress = "+15550100123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
            // 2. Vaulted by formatted phone variant (bypasses raw SQL string equality, caught by ViewModel matcher)
            insertScheduled(
                scheduleUuid = "vaulted-formatted-phone",
                conversationId = 0L,
                recipientAddress = "+1 (555) 010-0123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now + 1_000L,
            )
            // 3. Vaulted via Group MMS member in groupRecipientsJson
            insertScheduled(
                scheduleUuid = "vaulted-group-mms",
                conversationId = 77L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf("+15550199999", "+1 (555) 010-0123")),
                state = ScheduledMessageState.SCHEDULED,
                now = now + 2_000L,
            )
            // 4. Public control row
            insertScheduled(
                scheduleUuid = "public-control-99",
                conversationId = 99L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now + 3_000L,
            )

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

            val viewModel = buildViewModel(vaultAuthSessionManager = vaultAuth)
            val state =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading }
                }

            val allVisibleUuids =
                state.scheduledItems.map { it.scheduleUuid } +
                    state.needsAttentionItems.map { it.scheduleUuid } +
                    state.sentItems.map { it.scheduleUuid }
            assertEquals(
                "Only public control scheduled message may be visible while Vault is locked",
                listOf("public-control-99"),
                allVisibleUuids,
            )
        }

    @Test
    fun lockedVault_blocksEditCancelAndRetryMutationsForVaultedScheduleUuid() =
        runTest {
            val now = System.currentTimeMillis()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )

            val vaultedScheduledUuid = "11111111-1111-4111-8111-111111111111"
            insertScheduled(
                scheduleUuid = vaultedScheduledUuid,
                conversationId = 42L,
                recipientAddress = "+15550100123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
            val vaultedFailedUuid = "22222222-2222-4222-8222-222222222222"
            insertScheduled(
                scheduleUuid = vaultedFailedUuid,
                conversationId = 42L,
                recipientAddress = "+1 (555) 010-0123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.NEEDS_ATTENTION,
                partState = ScheduledMessagePartState.FAILED,
                now = now,
            )
            val publicUuid = "33333333-3333-4333-8333-333333333333"
            insertScheduled(
                scheduleUuid = publicUuid,
                conversationId = 99L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel = buildViewModel(vaultAuthSessionManager = vaultAuth)

            val originalBeforeEdit = database.scheduledMessageLedgerDao().getWithParts(vaultedScheduledUuid)!!.message
            viewModel.onEditScheduledMessage(
                scheduleUuid = vaultedScheduledUuid,
                scheduledForEpochMillis = now + 7_200_000L,
                bodyText = "Tampered body",
            )
            viewModel.onCancelScheduledMessage(vaultedScheduledUuid)
            viewModel.onRetryFailedParts(vaultedFailedUuid)

            val vaultedScheduledAfter = database.scheduledMessageLedgerDao().getWithParts(vaultedScheduledUuid)!!.message
            assertEquals(originalBeforeEdit.bodyText, vaultedScheduledAfter.bodyText)
            assertEquals(originalBeforeEdit.scheduledForEpochMillis, vaultedScheduledAfter.scheduledForEpochMillis)
            assertEquals(ScheduledMessageState.SCHEDULED.name, vaultedScheduledAfter.state)

            val vaultedFailedAfter = database.scheduledMessageLedgerDao().getWithParts(vaultedFailedUuid)!!.message
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, vaultedFailedAfter.state)
            assertEquals(0, vaultedFailedAfter.attemptCount)

            // Verify public control cancel still works
            viewModel.onCancelScheduledMessage(publicUuid)
            val publicAfter = database.scheduledMessageLedgerDao().getWithParts(publicUuid)
            assertTrue("Canceled public scheduled message should be deleted from ledger", publicAfter == null)
        }

    @Test
    fun lockedVault_failsClosedWhenVaultedThreadsFlowThrows() =
        runTest {
            val now = System.currentTimeMillis()
            insertScheduled(
                scheduleUuid = "ambiguous-when-vault-rules-fail",
                conversationId = 42L,
                recipientAddress = "+15550100123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )

            val realDao = database.scheduledMessageLedgerDao()
            val failingVaultRulesDao =
                java.lang.reflect.Proxy.newProxyInstance(
                    ScheduledMessageLedgerDao::class.java.classLoader,
                    arrayOf(ScheduledMessageLedgerDao::class.java),
                ) { _, method, args ->
                    if (method.name == "observeAllVaultedThreads") {
                        kotlinx.coroutines.flow.flow<List<VaultedThreadEntity>> {
                            error("Simulated vault rules query failure")
                        }
                    } else {
                        method.invoke(realDao, *(args ?: emptyArray()))
                    }
                } as ScheduledMessageLedgerDao

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel = buildViewModel(ledgerDao = failingVaultRulesDao, vaultAuthSessionManager = vaultAuth)

            val state =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading }
                }

            assertTrue("Scheduler must fail closed with empty scheduledItems on vault rule error", state.scheduledItems.isEmpty())
            assertTrue("Scheduler must fail closed with empty needsAttentionItems on vault rule error", state.needsAttentionItems.isEmpty())
            assertTrue("Scheduler must fail closed with empty sentItems on vault rule error", state.sentItems.isEmpty())
        }

    @Test
    fun onEditScheduledMessage_surfacesErrorBannerAndFailsClosedWhenVaultCheckThrows() =
        runTest {
            val now = System.currentTimeMillis()
            val scheduleUuid = "77777777-7777-4777-8777-777777777777"
            insertScheduled(
                scheduleUuid = scheduleUuid,
                conversationId = 42L,
                recipientAddress = "+15550100123",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )

            val realDao = database.scheduledMessageLedgerDao()
            val failingGetWithPartsDao =
                java.lang.reflect.Proxy.newProxyInstance(
                    ScheduledMessageLedgerDao::class.java.classLoader,
                    arrayOf(ScheduledMessageLedgerDao::class.java),
                ) { _, method, args ->
                    if (method.name == "getWithParts") {
                        error("Simulated DB exception during vault check")
                    } else {
                        method.invoke(realDao, *(args ?: emptyArray()))
                    }
                } as ScheduledMessageLedgerDao

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel = buildViewModel(ledgerDao = failingGetWithPartsDao, vaultAuthSessionManager = vaultAuth)

            val originalBefore = realDao.getWithParts(scheduleUuid)!!.message
            viewModel.onEditScheduledMessage(
                scheduleUuid = scheduleUuid,
                scheduledForEpochMillis = now + 7_200_000L,
                bodyText = "Should not be applied",
            )

            val stateWithError =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.errorMessage != null }
                }
            assertEquals(
                appContext.getString(R.string.scheduler_error_update),
                stateWithError.errorMessage,
            )
            val after = realDao.getWithParts(scheduleUuid)!!.message
            assertEquals(originalBefore.bodyText, after.bodyText)
            assertEquals(originalBefore.scheduledForEpochMillis, after.scheduledForEpochMillis)
        }

    @Test
    fun lockedVault_hidesPreRegisteredContactSchedulesAndFailsClosedOnCorruptedJson() =
        runTest {
            val now = System.currentTimeMillis()
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550108888", nowMillis = now)

            insertScheduled(
                scheduleUuid = "pre-reg-vault-schedule",
                conversationId = 71L,
                recipientAddress = "+1 (555) 010-8888",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )
            insertScheduled(
                scheduleUuid = "public-schedule",
                conversationId = 72L,
                recipientAddress = "+15550199999",
                groupRecipientsJson = null,
                state = ScheduledMessageState.SCHEDULED,
                now = now,
            )

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel =
                buildViewModel(
                    vaultAuthSessionManager = vaultAuth,
                    vaultMembershipResolver = VaultMembershipResolver(database.vaultTrashDao(), preRegStore),
                )

            val state =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading }
                }
            assertEquals(listOf("public-schedule"), state.scheduledItems.map { it.scheduleUuid })

            // Corrupt pre-registered JSON -> Scheduler must fail closed with empty list while locked
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "not-valid-json",
                    createdAtEpochMillis = now + 1L,
                    updatedAtEpochMillis = now + 1L,
                ),
            )
            val failClosedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.scheduledItems.isEmpty() }
                }
            assertTrue(failClosedState.scheduledItems.isEmpty())
        }

    private fun buildViewModel(
        ledgerDao: ScheduledMessageLedgerDao = database.scheduledMessageLedgerDao(),
        vaultAuthSessionManager: VaultAuthSessionManager,
        vaultMembershipResolver: VaultMembershipResolver? = null,
    ): SchedulerViewModel =
        SchedulerViewModel(
            appContext = appContext,
            ledgerDao = ledgerDao,
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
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

    private suspend fun insertScheduled(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        groupRecipientsJson: String?,
        state: ScheduledMessageState,
        partState: ScheduledMessagePartState = ScheduledMessagePartState.QUEUED,
        now: Long,
    ) {
        val body = "Body for $scheduleUuid"
        database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = scheduleUuid,
                    conversationId = conversationId,
                    recipientAddress = recipientAddress,
                    recipientDisplayName = recipientAddress,
                    groupRecipientsJson = groupRecipientsJson,
                    bodyText = body,
                    scheduledForEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    state = state.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = body.length,
                        state = partState.name,
                        requestCode = scheduleUuid.hashCode(),
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
        )
    }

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
