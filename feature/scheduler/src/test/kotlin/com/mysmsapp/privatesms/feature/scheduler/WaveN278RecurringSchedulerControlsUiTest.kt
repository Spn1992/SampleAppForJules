package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN278RecurringSchedulerControlsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: SchedulerViewModel
    private lateinit var sentSmsCount: AtomicInteger

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "wave_n278_scheduler_ui_${UUID.randomUUID()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val notificationHelper = ScheduleNotificationHelper(context)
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
        val providerStore = TelephonySmsProviderStore(context, inboxSorter)
        sentSmsCount = AtomicInteger(0)
        val smsRadioTransport =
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

        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = providerStore,
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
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

        val unconfinedDispatcherProvider =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Main.immediate
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
            }
        viewModelStore = ViewModelStore()
        viewModel =
            ViewModelProvider(
                viewModelStore,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        SchedulerViewModel(
                            ledgerDao = database.scheduledMessageLedgerDao(),
                            coordinator = coordinator,
                            radioDispatcher = dispatcher,
                            exactAlarmCapability = exactAlarmCapability,
                            appContext = context,
                            dispatcherProvider = unconfinedDispatcherProvider,
                        ) as T
                },
            )[SchedulerViewModel::class.java]
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        database.close()
        dbFile.delete()
    }

    @Test
    @Suppress("LongMethod")
    fun `Scheduler hub displays recurrence progress and executes skip next, pause, resume, and send now`() {
        val now = System.currentTimeMillis()
        val initialDue = now + 7_200_000L
        val uuid = "33333333-3333-4333-8333-333333333301"

        runBlocking {
            val scheduled =
                dispatcher.scheduleMessage(
                    scheduleUuid = uuid,
                    conversationId = 301L,
                    recipientAddress = "+15553330001",
                    recipientDisplayName = "Priya Patel",
                    bodyText = "Daily standup reminder",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = initialDue,
                    nowEpochMillis = now,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                    recurrenceMaxOccurrences = 4,
                )
            database.scheduledMessageLedgerDao().upsertMessage(
                scheduled.message.copy(recurrenceCompletedCount = 1),
            )
        }

        composeRule.setContent {
            MySmsTheme {
                SchedulerRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onScheduleSmsClick = {},
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = WAIT_TIMEOUT_MILLIS) {
            viewModel.uiState.value.scheduledItems
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        // Progress label is shown on the card
        composeRule
            .onNodeWithTag("scheduled_recurrence_progress_$uuid", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Sent 1 of 4", useUnmergedTree = true)
            .assertIsDisplayed()

        // Tap card to open action sheet
        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_ROW).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_ROW).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PAUSE_RESUME_ROW).assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        // 1. Skip next (requires confirmation)
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SKIP_NEXT_ROW).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SchedulerTestTags.SKIP_NEXT_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SchedulerTestTags.SKIP_NEXT_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        val afterSkip = runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) }
        assertTrue(afterSkip!!.message.scheduledForEpochMillis > initialDue)

        // 2. Pause
        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PAUSE_RESUME_ROW).performClick()
        composeRule.waitForIdle()
        val afterPause = runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) }
        assertEquals(ScheduledMessageState.PAUSED.name, afterPause!!.message.state)
        composeRule
            .onNodeWithTag("scheduled_paused_badge_$uuid", useUnmergedTree = true)
            .assertIsDisplayed()

        // 3. Resume
        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.PAUSE_RESUME_ROW).performClick()
        composeRule.waitForIdle()
        val afterResume = runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) }
        assertEquals(ScheduledMessageState.SCHEDULED.name, afterResume!!.message.state)

        // 4. Send now (requires confirmation)
        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SEND_NOW_ROW).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SchedulerTestTags.SEND_NOW_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SchedulerTestTags.SEND_NOW_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, sentSmsCount.get())
    }

    @Test
    fun `editing recurrence end rules in ScheduledMessageActionSheet persists max occurrences`() {
        val now = System.currentTimeMillis()
        val initialDue = now + 7_200_000L
        val uuid = "33333333-3333-4333-8333-333333333302"

        runBlocking {
            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 302L,
                recipientAddress = "+15553330002",
                recipientDisplayName = "Dev Team",
                bodyText = "Weekly sync",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = initialDue,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
            )
        }

        composeRule.setContent {
            MySmsTheme {
                SchedulerRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onScheduleSmsClick = {},
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = WAIT_TIMEOUT_MILLIS) {
            viewModel.uiState.value.scheduledItems
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scheduled_queue_card_$uuid").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduleSendSheetTestTags.Default.repeatEndAfterCount)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduleSendSheetTestTags.Default.repeatEndCountPlusButton)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        val updated = runBlocking { database.scheduledMessageLedgerDao().getWithParts(uuid) }
        assertEquals(6, updated?.message?.recurrenceMaxOccurrences)
    }

    companion object {
        private const val WAIT_TIMEOUT_MILLIS = 5_000L
    }
}
