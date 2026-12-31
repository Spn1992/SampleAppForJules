package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
@Suppress("LongMethod")
class WaveN1288SchedulerDuplicateAndScheduleAgainTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var exactAlarmCapability: ExactAlarmCapability
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        appContext
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        dbFile = File(appContext.cacheDir, "wave_n1288_scheduler_${UUID.randomUUID()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(appContext, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = appContext,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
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
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val providerStore = TelephonySmsProviderStore(appContext, inboxSorter)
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

        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = appContext,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = providerStore,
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
        viewModelStore = ViewModelStore()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        database.close()
        dbFile.delete()
    }

    private fun buildViewModel(vaultAuthSessionManager: VaultAuthSessionManager? = null): SchedulerViewModel {
        val unconfinedDispatcherProvider =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Main.immediate
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
            }
        return ViewModelProvider(
            viewModelStore,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SchedulerViewModel(
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        coordinator = coordinator,
                        radioDispatcher = dispatcher,
                        exactAlarmCapability = exactAlarmCapability,
                        appContext = appContext,
                        dispatcherProvider = unconfinedDispatcherProvider,
                        vaultAuthSessionManager = vaultAuthSessionManager,
                        vaultTrashDao = database.vaultTrashDao(),
                    ) as T
            },
        )[SchedulerViewModel::class.java]
    }

    @Test
    fun sentCardTap_opensSentHistoryActionSheetWithScheduleAgainAndNoDestructiveActions() {
        val sentUuid = "sent-history-card-1"
        val now = 1_800_000_000_000L
        val sentTarget =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = sentUuid,
                recipientTitle = "Maya Rao",
                scheduleSubtitle = "Yesterday, 9:00 AM",
                bodyText = "See you at lunch!",
                scheduledForEpochMillis = now - 86_400_000L,
                sentPartCount = 1,
                subId = 2,
                simLabel = "SIM 2",
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                isPaused = false,
                isPending = false,
                isSentHistory = true,
            )
        val sentItem =
            ScheduledQueueItemUiModel(
                scheduleUuid = sentUuid,
                recipientTitle = "Maya Rao",
                timingSubtitle = "Yesterday, 9:00 AM · Sent (1 SMS part)",
                bodyPreview = "See you at lunch!",
                simBadgeLabel = "SIM 2",
                isEditable = false,
                timingDisplay = ScheduledTimingDisplay.Sent("Yesterday, 9:00 AM", totalParts = 1),
            )

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            sentItems = listOf(sentItem),
                            editableDetailsByUuid = mapOf(sentUuid to sentTarget),
                        ),
                    onDuplicateScheduledSmsClick = { _, _, _, _, _, _, _, _, _, _, _ -> },
                )
            }
        }

        composeRule
            .onNodeWithTag("scheduled_queue_card_$sentUuid")
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SCHEDULE_AGAIN_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.DUPLICATE_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PAUSE_RESUME_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW).assertDoesNotExist()
    }

    @Test
    fun upcomingAndPausedActionSheet_displaysDuplicateRowAlongsideManagementActions() {
        val now = 1_800_000_000_000L
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "upcoming-recurring-1",
                recipientTitle = "Priya Patel",
                scheduleSubtitle = "Tomorrow, 9:00 AM",
                bodyText = "Weekly status check",
                scheduledForEpochMillis = now + 3_600_000L,
                sentPartCount = 0,
                subId = 1,
                simLabel = "SIM 1",
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                isPaused = true,
                isPending = true,
                isSentHistory = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    clockMillis = { now },
                    onDismiss = {},
                    onConfirmCancel = {},
                    onSaveEdit = { _, _, _ -> },
                    onSkipNext = {},
                    onTogglePause = { _, _ -> },
                    onDuplicate = { _, _, _, _, _, _, _, _, _, _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.DUPLICATE_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PAUSE_RESUME_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SCHEDULE_AGAIN_ROW).assertDoesNotExist()
    }

    @Test
    fun cloneMode_preFillsSourceFieldsShiftsPastTimeToFuturePresetAndUnlocksBody() {
        val now = 1_800_000_000_000L
        var capturedSourceUuid: String? = null
        var capturedBody: String? = null
        var capturedEpochMillis: Long? = null
        var capturedSubId: Int? = null
        var capturedRecurrence: String? = null

        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "sent-past-item-1",
                recipientTitle = "Aarav",
                scheduleSubtitle = "Yesterday, 8:00 AM",
                bodyText = "Morning reminder",
                scheduledForEpochMillis = now - 7_200_000L,
                sentPartCount = 2,
                subId = 2,
                simLabel = "SIM 2",
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                isPaused = false,
                isPending = false,
                isSentHistory = true,
            )
        val sims =
            listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, displayName = "SIM 1", carrierName = "Carrier A"),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, displayName = "SIM 2", carrierName = "Carrier B"),
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    availableSims = sims,
                    clockMillis = { now },
                    onDismiss = {},
                    onConfirmCancel = {},
                    onDuplicate = { sourceUuid, body, epoch, subId, _, _, recurrence, _, _, _, _ ->
                        capturedSourceUuid = sourceUuid
                        capturedBody = body
                        capturedEpochMillis = epoch
                        capturedSubId = subId
                        capturedRecurrence = recurrence
                    },
                )
            }
        }

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SCHEDULE_AGAIN_ROW).performClick()

        // Body is unlocked in clone mode even though source had sentPartCount = 2
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.BODY_LOCKED_BANNER).assertDoesNotExist()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_BODY_FIELD)
            .assertTextContains("Morning reminder")
            .performTextReplacement("Morning reminder (updated)")

        // Past source time hides "Keep current time" and defaults to "+15 min"
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_KEEP).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PRESET_PLUS_15M).assertIsSelected()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.simChip(2)).assertIsSelected()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.DAILY))
            .assertIsSelected()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        assertEquals("sent-past-item-1", capturedSourceUuid)
        assertEquals("Morning reminder (updated)", capturedBody)
        assertEquals(now + 15L * 60L * 1_000L, capturedEpochMillis)
        assertEquals(2, capturedSubId)
        assertEquals(ReminderRecurrenceCalculator.RULE_DAILY, capturedRecurrence)
    }

    @Test
    fun cloneMode_onSentMmsWithAttachmentsDisplaysMissingAttachmentsWarning() {
        val now = 1_800_000_000_000L
        val target =
            ScheduledMessageActionSheetTarget(
                scheduleUuid = "sent-mms-with-att",
                recipientTitle = "Team Group",
                scheduleSubtitle = "Yesterday, 5:00 PM",
                bodyText = "Deck attached",
                scheduledForEpochMillis = now - 3_600_000L,
                sentPartCount = 1,
                isMms = true,
                mmsSubject = "Q4 Slides",
                attachmentCount = 2,
                groupRecipientCount = 3,
                isPaused = false,
                isPending = false,
                isSentHistory = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ScheduledMessageActionSheet(
                    target = target,
                    clockMillis = { now },
                    onDismiss = {},
                    onConfirmCancel = {},
                    onDuplicate = { _, _, _, _, _, _, _, _, _, _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SCHEDULE_AGAIN_ROW).performClick()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.CLONE_MMS_ATTACHMENT_WARNING)
            .assertIsDisplayed()
    }

    private fun runViewModelTest(block: suspend () -> Unit) {
        val testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        try {
            runTest(testDispatcher) {
                block()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun viewModel_onDuplicateScheduledMessage_createsFreshRecordResetsDeliveryStateAndPreservesSource() =
        runViewModelTest {
            val now = System.currentTimeMillis()
            val sourceUuid = "aaaaaaaa-1111-4111-8111-111111111111"
            val sourceEntity =
                ScheduledMessageEntity(
                    scheduleUuid = sourceUuid,
                    conversationId = 101L,
                    recipientAddress = "+15550101010",
                    recipientDisplayName = "Rohan Sharma",
                    bodyText = "Don't forget the tickets",
                    subId = 2,
                    simLabel = "SIM 2",
                    scheduledForEpochMillis = now - 60_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SENT.name,
                    attemptCount = 3,
                    providerMessageUri = "content://sms/42",
                    createdAtEpochMillis = now - 120_000L,
                    updatedAtEpochMillis = now - 30_000L,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                    recurrenceMaxOccurrences = 5,
                    recurrenceCompletedCount = 2,
                )
            val sourcePart =
                ScheduledMessagePartEntity(
                    scheduleUuid = sourceUuid,
                    partIndex = 0,
                    totalParts = 1,
                    charStartOffset = 0,
                    charEndOffset = sourceEntity.bodyText.length,
                    state = ScheduledMessagePartState.SENT.name,
                    requestCode = 9001,
                    attemptCount = 2,
                    completedAtEpochMillis = now - 30_000L,
                    createdAtEpochMillis = now - 120_000L,
                    updatedAtEpochMillis = now - 30_000L,
                )
            database.scheduledMessageLedgerDao().replaceScheduledMessageWithParts(sourceEntity, listOf(sourcePart))

            val viewModel = buildViewModel()
            val loaded = withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }
            val sentTarget = loaded.editableDetailsByUuid[sourceUuid]
            assertNotNull("Sent item must populate editableDetailsByUuid", sentTarget)
            assertTrue("Sent target must set isSentHistory = true", sentTarget!!.isSentHistory)

            val newFutureTime = now + 7_200_000L
            viewModel.onDuplicateScheduledMessage(
                sourceScheduleUuid = sourceUuid,
                scheduledForEpochMillis = newFutureTime,
                nowEpochMillis = now,
            )

            val allRows = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(2, allRows.size)

            val originalAfter = allRows.first { it.message.scheduleUuid == sourceUuid }
            assertEquals(sourceEntity, originalAfter.message)
            assertEquals(listOf(sourcePart), originalAfter.orderedParts)

            val copy = allRows.first { it.message.scheduleUuid != sourceUuid }
            assertNotEquals(sourceUuid, copy.message.scheduleUuid)
            assertEquals(sourceEntity.recipientAddress, copy.message.recipientAddress)
            assertEquals(sourceEntity.bodyText, copy.message.bodyText)
            assertEquals(sourceEntity.subId, copy.message.subId)
            assertEquals(sourceEntity.simLabel, copy.message.simLabel)
            assertEquals(newFutureTime, copy.message.scheduledForEpochMillis)
            assertEquals(ScheduledMessageState.SCHEDULED.name, copy.message.state)
            assertEquals(0, copy.message.attemptCount)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, copy.message.recurrenceRule)
            assertEquals(0, copy.message.recurrenceCompletedCount)
            assertEquals(5, copy.message.recurrenceMaxOccurrences)
            assertEquals(1, copy.orderedParts.size)
            assertEquals(ScheduledMessagePartState.QUEUED.name, copy.orderedParts.first().state)
            assertEquals(0, copy.orderedParts.first().attemptCount)
            assertTrue(
                "Direct Boot trigger must be registered for duplicated copy",
                directBootIndexStore.readEntries().any { it.scheduleUuid == copy.message.scheduleUuid },
            )

            val updatedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.statusMessageDisplay is SchedulerStatusMessage.DuplicatedFor }
                }
            assertTrue(updatedState.statusMessageDisplay is SchedulerStatusMessage.DuplicatedFor)
        }

    @Test
    fun viewModel_onDuplicateScheduledMessage_rejectsPastTimestampWithoutDbWrite() =
        runViewModelTest {
            val now = System.currentTimeMillis()
            val sourceUuid = "eeeeeeee-5555-4555-8555-555555555555"
            val sourceEntity =
                ScheduledMessageEntity(
                    scheduleUuid = sourceUuid,
                    conversationId = 105L,
                    recipientAddress = "+15550105555",
                    recipientDisplayName = "Kiran",
                    bodyText = "Check in",
                    scheduledForEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            database.scheduledMessageLedgerDao().replaceScheduledMessageWithParts(sourceEntity, emptyList())

            val viewModel = buildViewModel()
            viewModel.onDuplicateScheduledMessage(
                sourceScheduleUuid = sourceUuid,
                scheduledForEpochMillis = now - 1_000L,
                nowEpochMillis = now,
            )

            assertEquals(1, database.scheduledMessageLedgerDao().getAllWithParts().size)
            val statusState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.statusMessageDisplay == SchedulerStatusMessage.ChooseFutureTime }
                }
            assertEquals(SchedulerStatusMessage.ChooseFutureTime, statusState.statusMessageDisplay)
        }

    @Test
    fun viewModel_onDuplicateScheduledMessage_failsClosedWhenVaultLocked() =
        runViewModelTest {
            val now = System.currentTimeMillis()
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+15550100123",
                    lockedAtMillis = now,
                ),
            )
            val vaultedUuid = "bbbbbbbb-2222-4222-8222-222222222222"
            val vaultedEntity =
                ScheduledMessageEntity(
                    scheduleUuid = vaultedUuid,
                    conversationId = 42L,
                    recipientAddress = "+15550100123",
                    recipientDisplayName = "Secret Contact",
                    bodyText = "Confidential message",
                    scheduledForEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            database.scheduledMessageLedgerDao().replaceScheduledMessageWithParts(vaultedEntity, emptyList())

            val lockedVaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            val viewModel = buildViewModel(vaultAuthSessionManager = lockedVaultAuth)

            viewModel.onDuplicateScheduledMessage(
                sourceScheduleUuid = vaultedUuid,
                scheduledForEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )

            val allRows = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals("Locked Vault must block duplication with zero DB writes", 1, allRows.size)
            assertEquals(vaultedUuid, allRows.first().message.scheduleUuid)
        }

    @Test
    fun viewModel_onDuplicateSentMmsWithCleanedUpAttachments_duplicatesTextAndRecipientsSafelyWithWarning() =
        runViewModelTest {
            val now = System.currentTimeMillis()
            val sentMmsUuid = "cccccccc-3333-4333-8333-333333333333"
            val recipients = listOf("+15550101111", "+15550102222")
            val sentMmsEntity =
                ScheduledMessageEntity(
                    scheduleUuid = sentMmsUuid,
                    conversationId = 202L,
                    recipientAddress = recipients.first(),
                    recipientDisplayName = "Alex, Sam",
                    bodyText = "Meeting notes",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = now - 3_600_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SENT.name,
                    attemptCount = 1,
                    createdAtEpochMillis = now - 7_200_000L,
                    updatedAtEpochMillis = now - 3_500_000L,
                    isMms = true,
                    mmsSubject = "Weekly Sync",
                    groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(recipients),
                    attachmentCount = 1,
                )
            val staleAttachmentRow =
                ScheduledMessageAttachmentEntity(
                    attachmentUuid = "att-1",
                    scheduleUuid = sentMmsUuid,
                    sortOrder = 0,
                    contentType = "image/jpeg",
                    displayName = "photo.jpg",
                    relativeFilePath = "scheduled_mms_attachments/missing_cleaned_up.tink",
                    plaintextSha256 = "abc",
                    ciphertextSha256 = "def",
                    plaintextByteSize = 1024L,
                    associatedData = "privatesms:scheduled-mms:$sentMmsUuid:att-1",
                    createdAtEpochMillis = now - 7_200_000L,
                )
            database.scheduledMessageLedgerDao().replaceScheduledMessageWithPartsAndAttachments(
                message = sentMmsEntity,
                parts = emptyList(),
                attachments = listOf(staleAttachmentRow),
            )

            val viewModel = buildViewModel()
            val futureTime = now + 5_400_000L
            viewModel.onDuplicateScheduledMessage(
                sourceScheduleUuid = sentMmsUuid,
                scheduledForEpochMillis = futureTime,
                nowEpochMillis = now,
            )

            val allRows = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(2, allRows.size)

            val copy = allRows.first { it.message.scheduleUuid != sentMmsUuid }
            assertTrue(copy.message.isMms)
            assertEquals(recipients, copy.message.resolvedRecipients())
            assertEquals("Weekly Sync", copy.message.mmsSubject)
            assertEquals("Meeting notes", copy.message.bodyText)
            assertEquals(0, copy.message.attachmentCount)
            assertTrue(copy.orderedAttachments.isEmpty())
            assertEquals(ScheduledMessageState.SCHEDULED.name, copy.message.state)

            val statusState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        it.statusMessageDisplay is SchedulerStatusMessage.DuplicatedWithoutAttachments
                    }
                }
            assertTrue(statusState.statusMessageDisplay is SchedulerStatusMessage.DuplicatedWithoutAttachments)
        }

    @Test
    fun schedulerRoute_tappingSentCardAndConfirmingScheduleAgainPersistsCopyAndShowsConfirmation() {
        val now = System.currentTimeMillis()
        val sentUuid = "dddddddd-4444-4444-8444-444444444444"
        runBlocking {
            val sentEntity =
                ScheduledMessageEntity(
                    scheduleUuid = sentUuid,
                    conversationId = 303L,
                    recipientAddress = "+15550109999",
                    recipientDisplayName = "Neha Kapoor",
                    bodyText = "Happy birthday!",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = now - 86_400_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SENT.name,
                    attemptCount = 1,
                    createdAtEpochMillis = now - 90_000_000L,
                    updatedAtEpochMillis = now - 86_300_000L,
                )
            database.scheduledMessageLedgerDao().replaceScheduledMessageWithParts(sentEntity, emptyList())
        }

        val viewModel = buildViewModel()
        composeRule.setContent {
            MySmsTheme {
                SchedulerRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.sentItems
                .any { it.scheduleUuid == sentUuid }
        }

        composeRule
            .onNodeWithTag("scheduled_queue_card_$sentUuid")
            .performScrollTo()
            .performClick()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SCHEDULE_AGAIN_ROW).performClick()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON)
            .performScrollTo()
            .performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.scheduledItems.size == 1 &&
                viewModel.uiState.value.sentItems.size == 1
        }
        composeRule.onNodeWithTag("scheduler_status_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Scheduled copy for", substring = true).assertIsDisplayed()
    }
}
