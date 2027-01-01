package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyTimeFormatters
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.Instant
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveO4StagedSnoozeAndRecurrenceTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
                Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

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
        dbFile = File(context.cacheDir, "wave_o4_staged_snooze_${System.nanoTime()}.db").apply { delete() }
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
    @Suppress("LongMethod")
    fun stagedSnooze_overlaysPreview_undoCausesZeroDbWrites_andCommitPreservesEventAndSiblings() =
        runBlocking {
            val viewModel = buildViewModel()
            val now = System.currentTimeMillis()
            val eventMillis = now + 24L * 3_600_000L
            val firedPreAlertMillis = now - 30L * 60_000L
            val upcomingPreAlertMillis = now + 2L * 3_600_000L
            val reminderId = "10101010-aaaa-4bbb-8ccc-dddddddddddd"
            val firedScheduleId = "20202020-aaaa-4bbb-8ccc-dddddddddddd"
            val upcomingScheduleId = "30303030-aaaa-4bbb-8ccc-dddddddddddd"
            val eventScheduleId = "40404040-aaaa-4bbb-8ccc-dddddddddddd"

            database.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    reminderId = reminderId,
                    reminderType = ReminderType.BILL.name,
                    title = "Credit Card Statement",
                    eventEpochMillis = eventMillis,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now - 3_600_000L,
                    updatedAtEpochMillis = now - 3_600_000L,
                ),
            )
            database.reminderScheduleDao().upsertSchedules(
                listOf(
                    ReminderScheduleEntity(
                        scheduleId = firedScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = firedPreAlertMillis,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = firedPreAlertMillis + 1_000L,
                        createdAtEpochMillis = now - 3_600_000L,
                        updatedAtEpochMillis = firedPreAlertMillis + 1_000L,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = upcomingScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = upcomingPreAlertMillis,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now - 3_600_000L,
                        updatedAtEpochMillis = now - 3_600_000L,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = eventScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = eventMillis,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now - 3_600_000L,
                        updatedAtEpochMillis = now - 3_600_000L,
                    ),
                ),
            )

            val initialCard =
                viewModel.uiState
                    .first { state -> state.activeReminders.any { it.reminderId == reminderId } }
                    .activeReminders
                    .first { it.reminderId == reminderId }
            assertEquals(upcomingPreAlertMillis, initialCard.triggerEpochMillis)

            // 1. Stage snooze -> UI card shows preview immediately; Room untouched
            val snoozeDuration = 3L * 3_600_000L
            val stageNow = now + 5_000L
            val expectedPreview = stageNow + snoozeDuration
            viewModel.onStageReminderSnooze(reminderId, snoozeDuration, nowEpochMillis = stageNow)

            val stagedCard =
                viewModel.uiState
                    .first { state ->
                        state.activeReminders.firstOrNull { it.reminderId == reminderId }?.triggerEpochMillis ==
                            expectedPreview
                    }.activeReminders
                    .first { it.reminderId == reminderId }
            val stagedDisplay = stagedCard.scheduleDisplay as ReminderScheduleDisplay.Active
            assertEquals(TelephonyTimeFormatters.formatDateTime(expectedPreview), stagedDisplay.formattedTriggerDateTime)

            val duringStageDb = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(eventMillis, duringStageDb.reminder.eventEpochMillis)
            assertEquals(3, duringStageDb.schedules.size)
            assertTrue(duringStageDb.schedules.all { it.snoozedUntilMillis == null })

            // 2. Cancel staged snooze (Undo) -> UI reverts immediately; zero DB mutations
            viewModel.onCancelStagedReminderSnooze(reminderId)
            val revertedCard =
                viewModel.uiState
                    .first { state ->
                        state.activeReminders.firstOrNull { it.reminderId == reminderId }?.triggerEpochMillis ==
                            upcomingPreAlertMillis
                    }.activeReminders
                    .first { it.reminderId == reminderId }
            assertEquals(upcomingPreAlertMillis, revertedCard.triggerEpochMillis)

            val afterUndoDb = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(eventMillis, afterUndoDb.reminder.eventEpochMillis)
            assertEquals(
                firedPreAlertMillis + 1_000L,
                afterUndoDb.schedules.first { it.scheduleId == firedScheduleId }.firedAtEpochMillis,
            )
            assertTrue(afterUndoDb.schedules.all { it.snoozedUntilMillis == null })

            // 3. Stage again and commit on snackbar dismiss -> snooze persisted, event & siblings preserved
            viewModel.onStageReminderSnooze(reminderId, snoozeDuration, nowEpochMillis = stageNow)
            viewModel.onCommitStagedReminderSnooze(reminderId)

            val afterCommitDb = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(eventMillis, afterCommitDb.reminder.eventEpochMillis)
            assertEquals(3, afterCommitDb.schedules.size)
            assertNotNull(afterCommitDb.schedules.firstOrNull { it.snoozedUntilMillis != null })
            assertEquals(
                eventMillis,
                afterCommitDb.schedules.first { it.scheduleId == eventScheduleId }.triggerEpochMillis,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun stagedSnooze_secondStageCommitsFirst_flushCommitsRemaining_andEditCancelsStaged() =
        runBlocking {
            val viewModel = buildViewModel()
            val now = System.currentTimeMillis()
            val firstId = "aaaaaaaa-1111-4222-8333-111111111111"
            val secondId = "bbbbbbbb-1111-4222-8333-222222222222"
            val thirdId = "cccccccc-1111-4222-8333-333333333333"
            val dueMillis = now + 6L * 3_600_000L

            listOf(firstId to "First Bill", secondId to "Second Bill", thirdId to "Third Bill").forEach { (id, title) ->
                database.reminderScheduleDao().upsertReminderWithSchedule(
                    ReminderEntity(
                        reminderId = id,
                        reminderType = ReminderType.BILL.name,
                        title = title,
                        eventEpochMillis = dueMillis,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = "sched-$id",
                        reminderId = id,
                        triggerEpochMillis = dueMillis,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
            }

            viewModel.uiState.first { state -> state.activeReminders.size == 3 }

            // Staging second commits first automatically
            viewModel.onStageReminderSnooze(firstId, 15L * 60_000L, nowEpochMillis = now)
            viewModel.onStageReminderSnooze(secondId, 60L * 60_000L, nowEpochMillis = now)

            val firstDb = database.reminderScheduleDao().getReminderWithSchedules(firstId)!!
            assertNotNull(firstDb.schedules.single().snoozedUntilMillis)
            val secondDbBeforeFlush = database.reminderScheduleDao().getReminderWithSchedules(secondId)!!
            assertNull(secondDbBeforeFlush.schedules.single().snoozedUntilMillis)

            // Flush commits second
            viewModel.flushStagedSnoozes()
            val secondDbAfterFlush = database.reminderScheduleDao().getReminderWithSchedules(secondId)!!
            assertNotNull(secondDbAfterFlush.schedules.single().snoozedUntilMillis)

            // Editing a reminder while its snooze is staged cancels the staged snooze
            viewModel.onStageReminderSnooze(thirdId, 60L * 60_000L, nowEpochMillis = now)
            viewModel.onEditReminder(
                reminderId = thirdId,
                title = "Third Bill Edited",
                reminderType = ReminderType.BILL,
                triggerEpochMillis = dueMillis + 3_600_000L,
            )
            viewModel.flushStagedSnoozes()
            val thirdDb = database.reminderScheduleDao().getReminderWithSchedules(thirdId)!!
            assertEquals("Third Bill Edited", thirdDb.reminder.title)
            assertNull(thirdDb.schedules.single().snoozedUntilMillis)
        }

    @Test
    fun recurrencePresets_parseAndFormatBimonthlyAndQuarterly() {
        assertEquals(
            ReminderRecurrencePreset.BIMONTHLY,
            ReminderRecurrencePreset.fromRecurrenceRule("FREQ=MONTHLY;INTERVAL=2"),
        )
        assertEquals(
            ReminderRecurrencePreset.QUARTERLY,
            ReminderRecurrencePreset.fromRecurrenceRule("FREQ=MONTHLY;INTERVAL=3"),
        )
        assertEquals("Every 2 months", ReminderRecurrencePreset.formatLabel("FREQ=MONTHLY;INTERVAL=2"))
        assertEquals("Every 3 months", ReminderRecurrencePreset.formatLabel("FREQ=MONTHLY;INTERVAL=3"))
        assertEquals(
            R.string.reminder_repeat_bimonthly,
            ReminderRecurrencePreset.formatLabelRes("FREQ=MONTHLY;INTERVAL=2"),
        )
        assertEquals(
            R.string.reminder_repeat_quarterly,
            ReminderRecurrencePreset.formatLabelRes("FREQ=MONTHLY;INTERVAL=3"),
        )
    }

    @Test
    fun recurrenceEditorUi_supportsBimonthlyAndQuarterly() {
        val futureMillis = Instant.parse("2027-01-15T09:00:00Z").toEpochMilli()
        val billId = "dddddddd-2222-4333-8444-1234567890ab"
        var createdRule: String? = null
        var editedRule: String? = null

        val quarterlyCard =
            ReminderCardUiModel(
                reminderId = billId,
                reminderType = ReminderType.BILL,
                title = "Property Tax",
                subtitle = "Quarterly payment",
                scheduleSummary = "Jan 15, 9:00 AM · Exact alarm",
                eventEpochMillis = futureMillis,
                triggerEpochMillis = futureMillis,
                recurrenceRule = "FREQ=MONTHLY;INTERVAL=3",
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            activeReminders = listOf(quarterlyCard),
                        ),
                    onCreateReminderWithRecurrence = { _, _, _, _, rule -> createdRule = rule },
                    onEditReminderWithRecurrence = { _, _, _, _, rule -> editedRule = rule },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reminder_repeat_badge_$billId").assertIsDisplayed()
        composeRule.onNodeWithText("Every 3 months").assertIsDisplayed()

        // Edit preserves QUARTERLY and allows switching to BIMONTHLY
        composeRule.onNodeWithTag("reminder_more_$billId").performClick()
        composeRule.onNodeWithTag("reminder_edit_$billId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_repeat_QUARTERLY").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("new_reminder_repeat_BIMONTHLY").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals("FREQ=MONTHLY;INTERVAL=2", editedRule)

        // Create with QUARTERLY
        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_title_input").performTextInput("Water Bill")
        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_repeat_QUARTERLY").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals("FREQ=MONTHLY;INTERVAL=3", createdRule)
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

                override fun createRequestExactAlarmIntent(): Intent = Intent("TEST_EXACT_ALARM")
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
