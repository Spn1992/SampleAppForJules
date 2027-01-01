package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN1309SchedulerSheetStateAndGuardsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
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
        dbFile = File(appContext.cacheDir, "wave_n1309_scheduler_${UUID.randomUUID()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(appContext, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        exactAlarmCapability = testExactAlarmCapability()
        val harness = buildTestDispatcherHarness(appContext, database, exactAlarmCapability)
        dispatcher = harness.first
        coordinator = harness.second
    }

    @After
    fun tearDown() {
        viewModelStores.forEach { it.clear() }
        viewModelStores.clear()
        database.close()
        dbFile.delete()
    }

    private fun createViewModel(
        savedStateHandle: SavedStateHandle,
        sims: List<ActiveSimSlot> = emptyList(),
    ): SchedulerViewModel {
        val store = ViewModelStore().also { viewModelStores += it }
        val dispatcherProvider =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Main.immediate
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
            }
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> = sims

                override fun getDefaultSmsSubscriptionId(): Int = sims.firstOrNull()?.subscriptionId ?: -1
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
                        dispatcherProvider = dispatcherProvider,
                        activeSimProvider = simProvider,
                        savedStateHandle = savedStateHandle,
                    ) as T
            },
        )[SchedulerViewModel::class.java]
    }

    @Test
    fun viewModel_restoresAllSheetUuidsAndAll19DraftFieldsFromSavedStateHandleAndClearsOnDismiss() {
        val handle = SavedStateHandle()
        val originalVm = createViewModel(handle)
        val fullDraft =
            SchedulerActionSheetDraftState(
                scheduleUuid = "uuid-active",
                openedDirectlyInEditMode = true,
                mode = ActionSheetMode.DUPLICATE,
                showCancelConfirmDialog = true,
                showDatePicker = true,
                showTimePicker = true,
                draftBody = "Edited draft message",
                bodyDirty = true,
                submitAttempted = true,
                initialFormPreset = ReschedulePreset.PLUS_15_MIN,
                selectedPreset = ReschedulePreset.CUSTOM,
                customEpochMillis = 1_900_000_000_000L,
                selectedSubId = 2,
                simSelectionChanged = true,
                selectedRecurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                recurrenceSelectionChanged = true,
                selectedRecurrenceEndEpochMillis = 1_950_000_000_000L,
                selectedRecurrenceMaxOccurrences = 4,
                recurrenceEndRulesChanged = true,
                showPastTimeError = true,
                pendingDiscardTarget = PendingEditDiscardTarget.DISMISS_SHEET,
            )

        originalVm.openActionSheet("uuid-active")
        originalVm.openInlineEdit("uuid-edit")
        originalVm.openNeedsAttentionSheet("uuid-attention")
        originalVm.requestCancelConfirmation("uuid-cancel")
        originalVm.onUpdateActionSheetDraft(fullDraft)

        val recreatedVm = createViewModel(handle)
        assertEquals(
            SchedulerSheetHostState(
                activeSheetUuid = "uuid-active",
                editingUuid = "uuid-edit",
                needsAttentionSheetUuid = "uuid-attention",
                pendingConfirmation =
                    SchedulerPendingActionConfirmation(
                        scheduleUuid = "uuid-cancel",
                        actionType = SchedulerPendingActionType.CANCEL,
                    ),
            ),
            recreatedVm.sheetHostState.value,
        )
        assertEquals("uuid-cancel", recreatedVm.sheetHostState.value.pendingCancelUuid)
        assertEquals(fullDraft, recreatedVm.actionSheetDraftState.value)

        recreatedVm.dismissActionSheet()
        assertNull(recreatedVm.sheetHostState.value.activeSheetUuid)
        assertNull(recreatedVm.actionSheetDraftState.value)

        val afterDismissVm = createViewModel(handle)
        assertNull(afterDismissVm.sheetHostState.value.activeSheetUuid)
        assertNull(afterDismissVm.actionSheetDraftState.value)
    }

    @Test
    fun schedulerRoute_recreationPreservesOpenSheetEditsPresetSimRecurrenceAndCancelDialog() {
        val scheduleUuid = "11111111-2222-4333-8444-555555555555"
        runBlocking {
            database.scheduledMessageLedgerDao().replaceScheduledMessageWithParts(
                testScheduledEntity(scheduleUuid = scheduleUuid, now = System.currentTimeMillis()),
                emptyList(),
            )
        }
        val sims = testDualSims()
        val handle = SavedStateHandle()
        var currentVm = createViewModel(handle, sims)
        var recreationGeneration by mutableIntStateOf(0)

        composeRule.setContent {
            val generation = recreationGeneration
            MySmsTheme {
                androidx.compose.runtime.key(generation) {
                    SchedulerRoute(viewModel = currentVm, onBackClick = {})
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            currentVm.uiState.value.scheduledItems
                .any { it.scheduleUuid == scheduleUuid }
        }
        composeRule.onNodeWithTag("scheduled_queue_card_$scheduleUuid").performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD).performTextReplacement("Survives rotation")
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H).performScrollTo().performClick()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.simChip(2)).performScrollTo().performClick()
        composeRule
            .onNodeWithTag(
                ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.WEEKLY),
            ).performScrollTo()
            .performClick()

        currentVm = createViewModel(handle, sims)
        recreationGeneration += 1
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(
                ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD,
            ).assertIsDisplayed()
            .assertTextContains("Survives rotation")
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_1H).performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.simChip(2)).performScrollTo().assertIsSelected()
        composeRule
            .onNodeWithTag(
                ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.WEEKLY),
            ).performScrollTo()
            .assertIsSelected()

        currentVm.requestCancelConfirmation(scheduleUuid)
        currentVm = createViewModel(handle, sims)
        recreationGeneration += 1
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scheduler_cancel_confirm_dialog").assertIsDisplayed()
    }

    @Test
    fun actionSheet_hidesDuplicateAndScheduleAgainRowsWhenOnDuplicateIsNull() {
        val now = 1_800_000_000_000L
        var sentHistoryMode by mutableIntStateOf(0)
        var provideDuplicateCallback by mutableIntStateOf(0)

        composeRule.setContent {
            val isSent = sentHistoryMode == 1
            val duplicateCallback: (
                (
                    String,
                    String?,
                    Long,
                    Int?,
                    Boolean,
                    String?,
                    String?,
                    Boolean,
                    Long?,
                    Int?,
                    Boolean,
                ) -> Unit
            )? =
                if (provideDuplicateCallback == 1) {
                    { _, _, _, _, _, _, _, _, _, _, _ -> }
                } else {
                    null
                }
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target =
                        ScheduledMessageActionSheetTarget(
                            scheduleUuid = if (isSent) "sent-null-dup" else "pending-null-dup",
                            recipientTitle = "Alex",
                            scheduleSubtitle = "Tomorrow, 9:00 AM",
                            bodyText = "Hello",
                            scheduledForEpochMillis = now + 3_600_000L,
                            isPending = !isSent,
                            isSentHistory = isSent,
                        ),
                    clockMillis = { now },
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                    onDuplicate = duplicateCallback,
                )
            }
        }

        // Pending item with onDuplicate == null hides DUPLICATE_ROW
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.DUPLICATE_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).assertIsDisplayed()

        // Sent item with onDuplicate == null hides SCHEDULE_AGAIN_ROW
        sentHistoryMode = 1
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SCHEDULE_AGAIN_ROW).assertDoesNotExist()

        // Sent item with onDuplicate != null shows SCHEDULE_AGAIN_ROW
        provideDuplicateCallback = 1
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SCHEDULE_AGAIN_ROW).assertIsDisplayed()

        // Pending item with onDuplicate != null shows DUPLICATE_ROW
        sentHistoryMode = 0
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.DUPLICATE_ROW).assertIsDisplayed()
    }
}

private fun testExactAlarmCapability(): ExactAlarmCapability =
    object : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean = true

        override fun createRequestExactAlarmIntent(): Intent = Intent()
    }

private fun buildTestDispatcherHarness(
    appContext: Application,
    database: PrivateSmsDatabase,
    exactAlarmCapability: ExactAlarmCapability,
): Pair<ScheduledSmsRadioDispatcher, DirectBootScheduleCoordinator> {
    val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val directBootIndexStore =
        DirectBootTriggerIndexStore(
            context = appContext,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
        )
    val notificationHelper = ScheduleNotificationHelper(appContext)
    val smsRoleController =
        object : SmsRoleController {
            override val packageName: String = appContext.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }
    val inboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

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
            context = appContext,
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            smsRadioTransport = smsRadioTransport,
            providerStore = TelephonySmsProviderStore(appContext, inboxSorter),
            smsRoleController = smsRoleController,
            coordinatorProvider = Provider { coordinator },
            ioDispatcher = Dispatchers.Unconfined,
            vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
        )
    coordinator =
        DirectBootScheduleCoordinator(
            context = appContext,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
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
            reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { dispatcher },
            ioDispatcher = Dispatchers.Unconfined,
        )
    return dispatcher to coordinator
}

private fun testScheduledEntity(
    scheduleUuid: String,
    now: Long,
): ScheduledMessageEntity =
    ScheduledMessageEntity(
        scheduleUuid = scheduleUuid,
        conversationId = 901L,
        recipientAddress = "+15550101234",
        recipientDisplayName = "Aanya",
        bodyText = "Original reminder",
        subId = 1,
        simLabel = "SIM 1",
        scheduledForEpochMillis = now + 3_600_000L,
        exactAlarmGranted = true,
        state = ScheduledMessageState.SCHEDULED.name,
        attemptCount = 0,
        createdAtEpochMillis = now,
        updatedAtEpochMillis = now,
    )

private fun testDualSims(): List<ActiveSimSlot> =
    listOf(
        ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "SIM 1", carrierName = "Carrier A"),
        ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "SIM 2", carrierName = "Carrier B"),
    )
