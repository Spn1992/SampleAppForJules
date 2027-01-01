package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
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
import java.io.FileOutputStream
import java.time.Instant
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveAm2RecurringRemindersTest {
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
        dbFile = File(context.cacheDir, "wave_am2_recurring_reminders.db").apply { delete() }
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
    fun recurrencePreset_mapsCanonicalRfc5545RulesAndHandlesUnknownRulesGracefully() {
        assertEquals(ReminderRecurrencePreset.NONE, ReminderRecurrencePreset.fromRecurrenceRule(null))
        assertEquals(ReminderRecurrencePreset.NONE, ReminderRecurrencePreset.fromRecurrenceRule("   "))
        assertEquals(ReminderRecurrencePreset.DAILY, ReminderRecurrencePreset.fromRecurrenceRule("FREQ=DAILY;INTERVAL=1"))
        assertEquals(ReminderRecurrencePreset.WEEKLY, ReminderRecurrencePreset.fromRecurrenceRule("FREQ=WEEKLY;INTERVAL=1"))
        assertEquals(ReminderRecurrencePreset.MONTHLY, ReminderRecurrencePreset.fromRecurrenceRule("FREQ=MONTHLY;INTERVAL=1"))
        assertEquals(ReminderRecurrencePreset.YEARLY, ReminderRecurrencePreset.fromRecurrenceRule("FREQ=YEARLY;INTERVAL=1"))
        assertEquals(ReminderRecurrencePreset.WEEKLY, ReminderRecurrencePreset.fromRecurrenceRule(" freq=weekly "))

        assertNull(ReminderRecurrencePreset.formatLabel(null))
        assertEquals("Daily", ReminderRecurrencePreset.formatLabel("FREQ=DAILY;INTERVAL=1"))
        assertEquals("Weekly", ReminderRecurrencePreset.formatLabel("FREQ=WEEKLY;INTERVAL=1"))
        assertEquals("Monthly", ReminderRecurrencePreset.formatLabel("FREQ=MONTHLY;INTERVAL=1"))
        assertEquals("Yearly", ReminderRecurrencePreset.formatLabel("FREQ=YEARLY;INTERVAL=1"))

        // Unknown / custom / malformed rules never crash and fall back to concise label
        assertNull(ReminderRecurrencePreset.fromRecurrenceRule("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,FR"))
        assertNull(ReminderRecurrencePreset.fromRecurrenceRule("INVALID_RULE_TEXT"))
        assertEquals("Repeats", ReminderRecurrencePreset.formatLabel("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,FR"))
        assertEquals("Repeats", ReminderRecurrencePreset.formatLabel("INVALID_RULE_TEXT"))
    }

    @Test
    fun remindersScreen_displaysRepeatBadge_andForwardsRecurrenceOnCreateAndEdit() {
        val futureMillis = Instant.parse("2027-01-15T09:00:00Z").toEpochMilli()
        val billId = "11111111-2222-4333-8444-1234567890ab"
        var createdRule: String? = "UNSET"
        var editedRule: String? = "UNSET"

        val recurringCard =
            ReminderCardUiModel(
                reminderId = billId,
                reminderType = ReminderType.BILL,
                title = "House Rent",
                subtitle = "Monthly transfer",
                scheduleSummary = "Jan 15, 9:00 AM · Exact alarm",
                eventEpochMillis = futureMillis,
                triggerEpochMillis = futureMillis,
                recurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            activeReminders = listOf(recurringCard),
                        ),
                    onCreateReminderWithRecurrence = { _, _, _, _, rule -> createdRule = rule },
                    onEditReminderWithRecurrence = { _, _, _, _, rule -> editedRule = rule },
                )
            }
        }
        composeRule.waitForIdle()

        // Active card displays repeat badge
        composeRule.onNodeWithTag("reminder_repeat_badge_$billId").assertIsDisplayed()
        composeRule.onNodeWithText("Monthly").assertIsDisplayed()
        saveAllRootViewsScreenshot(File("/tmp/reminders_recurring_card.png"))

        // Edit existing reminder: MONTHLY chip is pre-selected and preserved on save
        composeRule.onNodeWithTag("reminder_more_$billId").performClick()
        composeRule.onNodeWithTag("reminder_edit_$billId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_repeat_MONTHLY").performScrollTo().assertIsSelected()
        saveAllRootViewsScreenshot(File("/tmp/reminders_recurring_sheet.png"))
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals("FREQ=MONTHLY;INTERVAL=1", editedRule)

        // Create new reminder with WEEKLY preset
        composeRule.onNodeWithTag("reminders_new_reminder_fab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_title_input").performTextInput("Take vitamins")
        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_repeat_WEEKLY").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals("FREQ=WEEKLY;INTERVAL=1", createdRule)
    }

    @Test
    fun reminderEditorBottomSheet_preservesUnknownCustomRecurrenceRuleUnlessChanged() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val existingEvent = fixedNow + 3_600_000L
        var savedRule: String? = null

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "Edit Reminder",
                    initialTitle = "Bi-weekly review",
                    initialType = ReminderType.CUSTOM,
                    initialEventEpochMillis = existingEvent,
                    initialRecurrenceRule = "FREQ=WEEKLY;INTERVAL=2",
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, rule -> savedRule = rule },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals("FREQ=WEEKLY;INTERVAL=2", savedRule)
    }

    @Test
    @Suppress("LongMethod")
    fun remindersViewModel_readsPersistsAndUpdatesRecurrenceRule() =
        runBlocking {
            val viewModel = buildViewModel()
            val futureMillis = System.currentTimeMillis() + 86_400_000L

            // Seed an existing recurring reminder in Room and verify UI state surfaces it
            val seededId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            val now = System.currentTimeMillis()
            database.reminderScheduleDao().upsertReminderWithSchedule(
                ReminderEntity(
                    reminderId = seededId,
                    reminderType = ReminderType.BILL.name,
                    title = "Internet Bill",
                    eventEpochMillis = futureMillis,
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = "FREQ=MONTHLY;INTERVAL=1",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                ReminderScheduleEntity(
                    scheduleId = "11111111-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                    reminderId = seededId,
                    triggerEpochMillis = futureMillis,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val initialState = viewModel.uiState.first { state -> state.activeReminders.any { it.reminderId == seededId } }
            val seededCard = initialState.activeReminders.first { it.reminderId == seededId }
            assertEquals("FREQ=MONTHLY;INTERVAL=1", seededCard.recurrenceRule)
            assertEquals("Monthly", seededCard.repeatLabel)

            // Create a new daily recurring reminder via ViewModel
            viewModel.onCreateReminder(
                title = "Standup prep",
                reminderType = ReminderType.CUSTOM,
                triggerEpochMillis = futureMillis + 3_600_000L,
                recurrenceRule = "FREQ=DAILY;INTERVAL=1",
            )
            val afterCreate =
                viewModel.uiState.first { state ->
                    state.activeReminders.any { it.title == "Standup prep" && it.recurrenceRule == "FREQ=DAILY;INTERVAL=1" }
                }
            val createdCard = afterCreate.activeReminders.first { it.title == "Standup prep" }
            assertEquals("Daily", createdCard.repeatLabel)

            // Edit the seeded reminder to Yearly and verify persistence
            viewModel.onEditReminder(
                reminderId = seededId,
                title = "Internet Annual Plan",
                reminderType = ReminderType.BILL,
                triggerEpochMillis = futureMillis + 7_200_000L,
                recurrenceRule = "FREQ=YEARLY;INTERVAL=1",
            )
            val afterEdit =
                viewModel.uiState.first { state ->
                    state.activeReminders.any {
                        it.reminderId == seededId &&
                            it.title == "Internet Annual Plan" &&
                            it.recurrenceRule == "FREQ=YEARLY;INTERVAL=1"
                    }
                }
            val editedCard = afterEdit.activeReminders.first { it.reminderId == seededId }
            assertEquals("Yearly", editedCard.repeatLabel)

            // Clearing recurrence rule persists null
            viewModel.onEditReminder(
                reminderId = seededId,
                title = "Internet Annual Plan",
                reminderType = ReminderType.BILL,
                triggerEpochMillis = futureMillis + 7_200_000L,
                recurrenceRule = null,
            )
            val afterClear =
                viewModel.uiState.first { state ->
                    state.activeReminders.any { it.reminderId == seededId && it.recurrenceRule == null }
                }
            val clearedCard = afterClear.activeReminders.first { it.reminderId == seededId }
            assertNull(clearedCard.repeatLabel)
        }

    @Test
    @Suppress("LongMethod")
    fun recurringReminder_stagedCompletionUndoPreservesDueDateAndAlarms_andDismissOrFlushCommitsOnce() =
        runBlocking {
            val viewModel = buildViewModel()
            val now = System.currentTimeMillis()
            val firstDueMillis = now + 86_400_000L
            val secondDueMillis = now + 2 * 86_400_000L
            val firstId = "12121212-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            val firstScheduleId = "34343434-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            val secondId = "56565656-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            val secondScheduleId = "78787878-bbbb-4ccc-8ddd-eeeeeeeeeeee"

            database.reminderScheduleDao().upsertReminderWithSchedule(
                ReminderEntity(
                    reminderId = firstId,
                    reminderType = ReminderType.BILL.name,
                    title = "Weekly Groceries",
                    eventEpochMillis = firstDueMillis,
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = "FREQ=WEEKLY;INTERVAL=1",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                ReminderScheduleEntity(
                    scheduleId = firstScheduleId,
                    reminderId = firstId,
                    triggerEpochMillis = firstDueMillis,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            database.reminderScheduleDao().upsertReminderWithSchedule(
                ReminderEntity(
                    reminderId = secondId,
                    reminderType = ReminderType.CUSTOM.name,
                    title = "Daily Stretch",
                    eventEpochMillis = secondDueMillis,
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = "FREQ=DAILY;INTERVAL=1",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
                ReminderScheduleEntity(
                    scheduleId = secondScheduleId,
                    reminderId = secondId,
                    triggerEpochMillis = secondDueMillis,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            viewModel.uiState.first { state ->
                state.activeReminders.any { it.reminderId == firstId } &&
                    state.activeReminders.any { it.reminderId == secondId }
            }

            // 1. Stage completion -> hidden from active list, Room row & schedule untouched
            viewModel.onStageReminderCompletion(firstId)
            val stagedState = viewModel.uiState.first { state -> state.activeReminders.none { it.reminderId == firstId } }
            assertTrue(stagedState.activeReminders.any { it.reminderId == secondId })
            val duringStage = database.reminderScheduleDao().getReminderWithSchedules(firstId)!!
            assertEquals(firstDueMillis, duringStage.reminder.eventEpochMillis)
            assertEquals(listOf(firstScheduleId), duringStage.schedules.map { it.scheduleId })

            // 2. Undo cancels staged completion -> reappears with original due date & schedule untouched
            viewModel.onCancelStagedReminderCompletion(firstId)
            val restoredState = viewModel.uiState.first { state -> state.activeReminders.any { it.reminderId == firstId } }
            assertEquals(firstDueMillis, restoredState.activeReminders.first { it.reminderId == firstId }.eventEpochMillis)
            val afterUndo = database.reminderScheduleDao().getReminderWithSchedules(firstId)!!
            assertEquals(firstDueMillis, afterUndo.reminder.eventEpochMillis)
            assertEquals(listOf(firstScheduleId), afterUndo.schedules.map { it.scheduleId })

            // 3. Stage first, then stage second -> first flushes and advances once; second is staged
            viewModel.onStageReminderCompletion(firstId)
            viewModel.onStageReminderCompletion(secondId)
            val afterFirstFlush = database.reminderScheduleDao().getReminderWithSchedules(firstId)!!
            val advancedFirstDueMillis = afterFirstFlush.reminder.eventEpochMillis
            assertTrue("Expected recurring reminder to advance on flush", advancedFirstDueMillis > firstDueMillis)

            // Late dismiss callback for already-flushed firstId must be idempotent (no double-advance)
            viewModel.onCommitStagedReminderCompletion(firstId)
            assertEquals(
                advancedFirstDueMillis,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(firstId)!!
                    .reminder.eventEpochMillis,
            )

            // 4. Flush remaining staged completion (e.g. leaving composition) commits secondId
            viewModel.flushStagedCompletions()
            val afterSecondFlush = database.reminderScheduleDao().getReminderWithSchedules(secondId)!!
            assertTrue(
                "Expected second recurring reminder to advance on flush",
                afterSecondFlush.reminder.eventEpochMillis > secondDueMillis,
            )
        }

    @Test
    fun reminderEditorBottomSheet_showsProgrammaticErrorAndPoliteLiveRegionWhenTitleBlank() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        var saveCount = 0

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "",
                    initialType = ReminderType.CUSTOM,
                    initialEventEpochMillis = null,
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _ -> saveCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        // Initially no error before user interacts or attempts save
        composeRule.onNodeWithTag("new_reminder_title_error", useUnmergedTree = true).assertDoesNotExist()

        // Attempting to save while blank shows programmatic error and blocks save
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertEquals(0, saveCount)
        composeRule
            .onNodeWithTag("new_reminder_title_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a reminder title."))
        composeRule
            .onNodeWithTag("new_reminder_title_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Typing a title clears the error; clearing it again re-displays error (dirty state)
        composeRule.onNodeWithTag("new_reminder_title_input").performTextInput("Pay rent")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_title_error", useUnmergedTree = true).assertDoesNotExist()

        composeRule.onNodeWithTag("new_reminder_title_input").performTextClearance()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("new_reminder_title_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Enter a reminder title."))
        composeRule.onNodeWithTag("new_reminder_title_error", useUnmergedTree = true).assertIsDisplayed()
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

    private fun saveAllRootViewsScreenshot(outputFile: File) {
        outputFile.parentFile?.mkdirs()
        val wmGlobalClass = Class.forName("android.view.WindowManagerGlobal")
        val wmGlobal = wmGlobalClass.getMethod("getInstance").invoke(null)
        val viewsField = wmGlobalClass.getDeclaredField("mViews").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val rootViews = (viewsField.get(wmGlobal) as List<View>).filter { it.width > 0 && it.height > 0 }
        assertTrue("Expected at least one rendered root view", rootViews.isNotEmpty())
        val base = rootViews.first()
        val bitmap = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        rootViews.forEach { view ->
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            canvas.save()
            canvas.translate(loc[0].toFloat(), loc[1].toFloat())
            view.draw(canvas)
            canvas.restore()
        }
        FileOutputStream(outputFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
