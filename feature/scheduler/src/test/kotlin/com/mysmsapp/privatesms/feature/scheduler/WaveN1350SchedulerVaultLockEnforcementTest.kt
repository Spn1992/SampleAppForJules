package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1350SchedulerVaultLockEnforcementTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var exactAlarmCapability: ExactAlarmCapability
    private val viewModelStores = mutableListOf<ViewModelStore>()

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        appContext
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(appContext.cacheDir, "wave_n1350_scheduler_${UUID.randomUUID()}.db").apply { delete() }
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
    }

    @After
    fun tearDown() {
        viewModelStores.forEach { it.clear() }
        viewModelStores.clear()
        database.close()
        dbFile.delete()
    }

    @Test
    fun clearAllSheets_resetsAllSheetUuidsAndDraftInSavedStateHandle() {
        val handle = SavedStateHandle()
        val controller = SchedulerSheetStateController(handle)
        controller.openActionSheet("uuid-active")
        controller.openInlineEdit("uuid-edit")
        controller.openNeedsAttentionSheet("uuid-attention")
        controller.requestCancelConfirmation("uuid-cancel")
        controller.updateDraft(
            SchedulerActionSheetDraftState(
                scheduleUuid = "uuid-edit",
                draftBody = "Sensitive vaulted draft",
                bodyDirty = true,
            ),
        )

        controller.clearAllSheets()

        assertEquals(SchedulerSheetHostState(), controller.hostState.value)
        assertNull(controller.draftState.value)
        val restored = SchedulerSheetStateController(handle)
        assertEquals(SchedulerSheetHostState(), restored.hostState.value)
        assertNull(restored.draftState.value)
    }

    @Test
    fun lockVaultSession_clearsNeedsAttentionSheetAndRetainedDraftBodyImmediately() {
        val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        vaultAuth.unlockVaultWithBiometricSuccess()
        val handle = SavedStateHandle()
        val viewModel = buildViewModel(vaultAuth = vaultAuth, savedStateHandle = handle)
        val vaultedUuid = "11111111-1111-4111-8111-111111111111"

        viewModel.openActionSheet(vaultedUuid)
        viewModel.openInlineEdit(vaultedUuid)
        viewModel.openNeedsAttentionSheet(vaultedUuid)
        viewModel.requestCancelConfirmation("99999999-9999-4999-8999-999999999999")
        viewModel.onUpdateActionSheetDraft(
            SchedulerActionSheetDraftState(
                scheduleUuid = vaultedUuid,
                draftBody = "Secret vaulted text",
                bodyDirty = true,
            ),
        )
        assertEquals(vaultedUuid, viewModel.sheetHostState.value.needsAttentionSheetUuid)
        assertEquals("Secret vaulted text", viewModel.actionSheetDraftState.value?.draftBody)

        vaultAuth.lockVaultSession()
        composeRule.waitForIdle()

        assertNull(viewModel.sheetHostState.value.needsAttentionSheetUuid)
        assertNull(viewModel.sheetHostState.value.activeSheetUuid)
        assertNull(viewModel.sheetHostState.value.editingUuid)
        assertNull(viewModel.sheetHostState.value.pendingCancelUuid)
        assertNull(viewModel.actionSheetDraftState.value?.draftBody)
        assertNull(viewModel.actionSheetDraftState.value)
    }

    @Test
    fun needsAttentionSheet_dismissesOnMissingItemAndNeverInvokesComposeEditFallback() {
        val now = System.currentTimeMillis()
        val vaultedUuid = "22222222-2222-4222-8222-222222222222"
        runBlocking {
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            seedScheduledRow(
                scheduleUuid = vaultedUuid,
                conversationId = 42L,
                recipient = "+15550100123",
                state = ScheduledMessageState.NEEDS_ATTENTION,
            )
        }
        val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val viewModel = buildViewModel(vaultAuth = vaultAuth)
        val composeFallbackUuids = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                SchedulerRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onEditScheduledSmsClick = { composeFallbackUuids += it },
                )
            }
        }
        composeRule.waitForIdle()

        // Force a stale vaulted UUID into needsAttentionSheetUuid while Vault is locked
        viewModel.openNeedsAttentionSheet(vaultedUuid)
        composeRule.waitForIdle()

        assertTrue(
            composeRule
                .onAllNodesWithTag("scheduler_needs_attention_action_sheet", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertNull(viewModel.sheetHostState.value.needsAttentionSheetUuid)
        assertTrue(composeFallbackUuids.isEmpty())
    }

    @Test
    fun lockedVault_allowsNonVaultedEditWhilePreservingVaultedCancelAndUnlockedVaultedEdit() =
        runBlocking {
            val now = System.currentTimeMillis()
            val vaultedUuid = "33333333-3333-4333-8333-333333333333"
            val publicUuid = "44444444-4444-4444-8444-444444444444"
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            seedScheduledRow(vaultedUuid, 42L, "+15550100123", ScheduledMessageState.SCHEDULED)
            seedScheduledRow(publicUuid, 99L, "+15550199999", ScheduledMessageState.SCHEDULED)

            val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel = buildViewModel(vaultAuth = vaultAuth)

            // Locked: non-vaulted edit succeeds, vaulted cancel is blocked
            viewModel.onEditScheduledMessage(publicUuid, now + 7_200_000L, bodyText = "Public edited", nowEpochMillis = now)
            viewModel.onCancelScheduledMessage(vaultedUuid)
            composeRule.waitForIdle()
            assertEquals(
                "Public edited",
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(publicUuid)
                    ?.message
                    ?.bodyText,
            )
            assertNotNull(database.scheduledMessageLedgerDao().getWithParts(vaultedUuid))

            // Unlocked: vaulted edit succeeds
            vaultAuth.unlockVaultWithBiometricSuccess()
            viewModel.onEditScheduledMessage(vaultedUuid, now + 7_200_000L, bodyText = "Vaulted edited", nowEpochMillis = now)
            composeRule.waitForIdle()
            assertEquals(
                "Vaulted edited",
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(vaultedUuid)
                    ?.message
                    ?.bodyText,
            )
        }

    private fun buildViewModel(
        vaultAuth: VaultAuthSessionManager,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): SchedulerViewModel {
        val store = ViewModelStore().also { viewModelStores += it }
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = appContext,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = key
                    },
            )
        lateinit var coordinator: DirectBootScheduleCoordinator
        val dispatcher =
            ScheduledSmsRadioDispatcher(
                context = appContext,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = TestFixtures.noOpTransport(),
                providerStore = TelephonySmsProviderStore(appContext, TestFixtures.noOpInboxSorter()),
                smsRoleController = TestFixtures.grantedRoleController(appContext.packageName),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
                vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
                vaultAuthSessionManager = vaultAuth,
            )
        coordinator = TestFixtures.buildCoordinator(appContext, database, indexStore, exactAlarmCapability, dispatcher)
        val dispatchers =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Main.immediate
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
            }
        return ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SchedulerViewModel(
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        coordinator = coordinator,
                        radioDispatcher = dispatcher,
                        exactAlarmCapability = exactAlarmCapability,
                        appContext = appContext,
                        dispatcherProvider = dispatchers,
                        vaultAuthSessionManager = vaultAuth,
                        vaultTrashDao = database.vaultTrashDao(),
                        savedStateHandle = savedStateHandle,
                    ) as T
            },
        )[SchedulerViewModel::class.java]
    }

    private suspend fun seedScheduledRow(
        scheduleUuid: String,
        conversationId: Long,
        recipient: String,
        state: ScheduledMessageState,
    ) {
        val now = System.currentTimeMillis()
        val message =
            ScheduledMessageEntity(
                scheduleUuid = scheduleUuid,
                conversationId = conversationId,
                recipientAddress = recipient,
                recipientDisplayName = "Contact",
                bodyText = "Original body",
                scheduledForEpochMillis = now + 3_600_000L,
                exactAlarmGranted = true,
                state = state.name,
                attemptCount = 0,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val partState =
            if (state == ScheduledMessageState.NEEDS_ATTENTION) {
                ScheduledMessagePartState.FAILED.name
            } else {
                ScheduledMessagePartState.QUEUED.name
            }
        val part =
            ScheduledMessagePartEntity(
                scheduleUuid = scheduleUuid,
                partIndex = 0,
                totalParts = 1,
                charStartOffset = 0,
                charEndOffset = message.bodyText.length,
                state = partState,
                requestCode = scheduleUuid.hashCode(),
                attemptCount = 0,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(message, listOf(part))
    }

    private object TestFixtures {
        fun buildCoordinator(
            appContext: Application,
            database: PrivateSmsDatabase,
            indexStore: DirectBootTriggerIndexStore,
            exactAlarmCapability: ExactAlarmCapability,
            dispatcher: ScheduledSmsRadioDispatcher,
        ): DirectBootScheduleCoordinator =
            DirectBootScheduleCoordinator(
                context = appContext,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(appContext),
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
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )

        fun noOpTransport(): SmsRadioTransport =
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

        fun noOpInboxSorter(): BackgroundInboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }

        fun grantedRoleController(packageName: String): SmsRoleController =
            object : SmsRoleController {
                override val packageName: String = packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
    }
}
