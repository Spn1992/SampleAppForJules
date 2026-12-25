package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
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
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class RemindersConfirmedSaveSnackbarsTest {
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
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private val nowMillis = 1_765_900_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
    }

    @Test
    fun dismissReminder_emitsConfirmedEventOnlyAfterWriteCompletes() =
        runBlocking {
            val baseDao = database.reminderScheduleDao()
            seedReminder(id = "sug-1", title = "IndiGo 6E-204", status = ReminderStatus.SUGGESTED)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val gatedDao =
                object : ReminderScheduleDao by baseDao {
                    override suspend fun updateReminderStatus(
                        reminderId: String,
                        status: String,
                        updatedAtEpochMillis: Long,
                    ) {
                        if (reminderId == "sug-1" && status == ReminderStatus.DISMISSED.name) {
                            started.complete(Unit)
                            release.await()
                        }
                        baseDao.updateReminderStatus(reminderId, status, updatedAtEpochMillis)
                    }
                }
            val viewModel = buildViewModel(reminderDao = gatedDao, ioDispatcher = Dispatchers.IO)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.suggestedReminders.size == 1 } }

            viewModel.onDismissReminder("sug-1", title = "IndiGo 6E-204")
            withTimeout(5_000L) { started.await() }

            assertNull(withTimeoutOrNull(150L) { viewModel.uiEvents.first() })

            release.complete(Unit)
            val event = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertEquals(RemindersUiEvent.ReminderDismissed("sug-1", "IndiGo 6E-204"), event)
            assertEquals(
                ReminderStatus.DISMISSED.name,
                baseDao.getReminderWithSchedules("sug-1")?.reminder?.status,
            )
        }

    @Test
    fun immediateMutations_onFailure_emitZeroSuccessEventsAndSucceedOnRetry() =
        runBlocking {
            val baseDao = database.reminderScheduleDao()
            seedReminder(id = "sug-fail", title = "HDFC Alert", status = ReminderStatus.SUGGESTED)
            seedReminder(id = "comp-fail", title = "Water Bill", status = ReminderStatus.COMPLETED)
            seedReminder(id = "del-fail", title = "Old Task", status = ReminderStatus.ACTIVE)
            seedReminder(id = "done-fail", title = "BESCOM Bill", status = ReminderStatus.ACTIVE, type = ReminderType.BILL)
            seedReminder(id = "snooze-fail", title = "Flight Check-in", status = ReminderStatus.ACTIVE, type = ReminderType.TRAVEL)

            val shouldFail = AtomicBoolean(true)
            val viewModel = buildViewModel(reminderDao = ToggleableFailingDao(baseDao, shouldFail))
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading } }

            assertFailureThenRetrySuccess(
                viewModel = viewModel,
                shouldFail = shouldFail,
                expectedErrorRes = R.string.reminders_error_dismiss,
                expectedSuccessEvent = RemindersUiEvent.ReminderDismissed("sug-fail", "HDFC Alert"),
            ) { viewModel.onDismissReminder("sug-fail", title = "HDFC Alert") }

            assertFailureThenRetrySuccess(
                viewModel = viewModel,
                shouldFail = shouldFail,
                expectedErrorRes = R.string.reminders_error_reopen,
                expectedSuccessEvent = RemindersUiEvent.ReminderReopened("comp-fail", "Water Bill"),
            ) { viewModel.onReopenReminder("comp-fail", title = "Water Bill") }

            assertFailureThenRetrySuccess(
                viewModel = viewModel,
                shouldFail = shouldFail,
                expectedErrorRes = R.string.reminders_error_delete,
                expectedSuccessEvent = RemindersUiEvent.ReminderDeleted("del-fail", "Old Task"),
            ) { viewModel.onDeleteReminder("del-fail", title = "Old Task") }

            assertFailureThenRetrySuccess(
                viewModel = viewModel,
                shouldFail = shouldFail,
                expectedErrorRes = R.string.reminders_error_complete,
                expectedSuccessEvent = RemindersUiEvent.ReminderCompleted("done-fail", "BESCOM Bill", ReminderType.BILL),
            ) { viewModel.onMarkReminderCompleted("done-fail", title = "BESCOM Bill", reminderType = ReminderType.BILL) }

            assertFailureThenRetrySuccess(
                viewModel = viewModel,
                shouldFail = shouldFail,
                expectedErrorRes = R.string.reminders_error_snooze,
                expectedSuccessEvent = RemindersUiEvent.ReminderSnoozed("snooze-fail", "Flight Check-in", "1 hour"),
            ) {
                viewModel.onSnoozeReminder(
                    reminderId = "snooze-fail",
                    snoozeDurationMillis = 3_600_000L,
                    title = "Flight Check-in",
                    snoozeLabel = "1 hour",
                )
            }
        }

    private suspend fun assertFailureThenRetrySuccess(
        viewModel: RemindersViewModel,
        shouldFail: AtomicBoolean,
        expectedErrorRes: Int,
        expectedSuccessEvent: RemindersUiEvent,
        trigger: () -> Unit,
    ) {
        shouldFail.set(true)
        trigger()
        assertEquals(
            RemindersUiEvent.ReminderMutationFailed(expectedErrorRes),
            withTimeout(5_000L) { viewModel.uiEvents.first() },
        )
        assertNull(withTimeoutOrNull(100L) { viewModel.uiEvents.first() })
        assertEquals(expectedErrorRes, viewModel.uiState.first { it.errorMessageRes != null }.errorMessageRes)

        shouldFail.set(false)
        viewModel.onRetryLastError()
        assertEquals(expectedSuccessEvent, withTimeout(5_000L) { viewModel.uiEvents.first() })
        assertNull(viewModel.uiState.first { it.errorMessageRes == null }.errorMessageRes)
    }

    @Test
    fun stagedCompletion_commitFailureRestoresVisibilityEmitsFailureAndRetriesCleanly() =
        runBlocking {
            val baseDao = database.reminderScheduleDao()
            seedReminder(id = "stage-done-1", title = "Electricity Bill", status = ReminderStatus.ACTIVE, type = ReminderType.BILL)
            val shouldFail = AtomicBoolean(true)
            val toggleableDao = ToggleableFailingDao(baseDao, shouldFail)
            val viewModel = buildViewModel(reminderDao = toggleableDao)
            withTimeout(5_000L) {
                viewModel.uiState.first {
                    !it.isLoading &&
                        it.activeReminders.any { r ->
                            r.reminderId == "stage-done-1"
                        }
                }
            }

            // Stage hides reminder without mutating Room
            viewModel.onStageReminderCompletion("stage-done-1")
            withTimeout(5_000L) { viewModel.uiState.first { it.activeReminders.none { r -> r.reminderId == "stage-done-1" } } }
            assertEquals(ReminderStatus.ACTIVE.name, baseDao.getReminderWithSchedules("stage-done-1")?.reminder?.status)

            // Commit fails -> reminder restored in activeReminders + failure event emitted (no success event)
            viewModel.onCommitStagedReminderCompletion("stage-done-1")
            val failureEvent = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertEquals(RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_complete), failureEvent)
            assertNull(withTimeoutOrNull(100L) { viewModel.uiEvents.first() })

            val restoredState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.activeReminders.any { it.reminderId == "stage-done-1" } &&
                            state.errorMessageRes == R.string.reminders_error_complete
                    }
                }
            assertTrue(restoredState.canRetryError)

            // Retry succeeds -> completed in Room and error cleared
            shouldFail.set(false)
            viewModel.onRetryLastError()
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.activeReminders.none { it.reminderId == "stage-done-1" } &&
                        state.errorMessageRes == null
                }
            }
            assertEquals(ReminderStatus.COMPLETED.name, baseDao.getReminderWithSchedules("stage-done-1")?.reminder?.status)
        }

    @Test
    fun stagedSnooze_commitFailureRevertsPreviewEmitsFailureAndRetriesCleanly() =
        runBlocking {
            val baseDao = database.reminderScheduleDao()
            val originalTrigger = nowMillis + 2L * 3_600_000L
            seedReminder(
                id = "stage-snooze-1",
                title = "Train Boarding",
                status = ReminderStatus.ACTIVE,
                type = ReminderType.TRAVEL,
                eventMillis = originalTrigger,
            )
            val shouldFail = AtomicBoolean(true)
            val toggleableDao = ToggleableFailingDao(baseDao, shouldFail)
            val viewModel = buildViewModel(reminderDao = toggleableDao)
            withTimeout(5_000L) {
                viewModel.uiState.first {
                    !it.isLoading &&
                        it.activeReminders.any { r -> r.reminderId == "stage-snooze-1" }
                }
            }

            // Stage overlays snooze preview without mutating Room
            val previewNow = nowMillis + 1_000L
            val snoozeDuration = 3_600_000L
            viewModel.onStageReminderSnooze("stage-snooze-1", snoozeDuration, nowEpochMillis = previewNow)
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.activeReminders.firstOrNull { it.reminderId == "stage-snooze-1" }?.triggerEpochMillis ==
                        previewNow + snoozeDuration
                }
            }
            assertTrue(baseDao.getReminderWithSchedules("stage-snooze-1")!!.schedules.all { it.snoozedUntilMillis == null })

            // Commit fails -> schedule preview reverts to original trigger + failure event emitted
            viewModel.onCommitStagedReminderSnooze("stage-snooze-1")
            val failureEvent = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertEquals(RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_snooze), failureEvent)
            assertNull(withTimeoutOrNull(100L) { viewModel.uiEvents.first() })

            val revertedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.activeReminders.firstOrNull { it.reminderId == "stage-snooze-1" }?.triggerEpochMillis ==
                            originalTrigger &&
                            state.errorMessageRes == R.string.reminders_error_snooze
                    }
                }
            assertTrue(revertedState.canRetryError)

            // Retry succeeds -> snooze persisted and error cleared
            shouldFail.set(false)
            viewModel.onRetryLastError()
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.errorMessageRes == null &&
                        baseDao.getReminderWithSchedules("stage-snooze-1")?.schedules?.any { it.snoozedUntilMillis != null } == true
                }
            }
            assertNotNull(
                baseDao.getReminderWithSchedules("stage-snooze-1")?.schedules?.firstOrNull { it.snoozedUntilMillis != null },
            )
        }

    @Test
    fun remindersRoute_dismissFailureShowsZeroSuccessSnackbarAndRetryThenUndoRestores() {
        val baseDao = database.reminderScheduleDao()
        runBlocking {
            seedReminder(id = "route-sug-1", title = "Airtel Postpaid", status = ReminderStatus.SUGGESTED)
        }
        val shouldFail = AtomicBoolean(true)
        val viewModel = buildViewModel(reminderDao = ToggleableFailingDao(baseDao, shouldFail))

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(viewModel = viewModel)
            }
        }
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("suggested_dismiss_route-sug-1").fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Dismiss with failing DAO -> zero success snackbar, failure message shown
        composeRule.onNodeWithTag("suggested_dismiss_route-sug-1").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Could not dismiss reminder.").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, composeRule.onAllNodesWithText("Dismissed \"Airtel Postpaid\"").fetchSemanticsNodes().size)

        // 2. Allow write to succeed and tap Retry -> confirmed dismiss snackbar with Undo appears
        shouldFail.set(false)
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_RETRY_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Dismissed \"Airtel Postpaid\"").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Dismissed \"Airtel Postpaid\"").assertIsDisplayed()

        // 3. Tapping Undo invokes onRestoreSuggestedReminder and brings card back
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("suggested_reminder_card_route-sug-1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("suggested_reminder_card_route-sug-1").assertIsDisplayed()
    }

    @Test
    fun remindersRoute_reopenAndDeleteFailureShowNoSuccessSnackbarAndSucceedWhenWritable() {
        val baseDao = database.reminderScheduleDao()
        runBlocking {
            seedReminder(id = "route-comp-1", title = "Renew Passport", status = ReminderStatus.COMPLETED)
            seedReminder(id = "route-del-1", title = "Cancel Trial", status = ReminderStatus.ACTIVE)
        }
        val shouldFail = AtomicBoolean(true)
        val viewModel = buildViewModel(reminderDao = ToggleableFailingDao(baseDao, shouldFail))

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(viewModel = viewModel)
            }
        }
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("reminder_card_route-del-1").fetchSemanticsNodes().isNotEmpty()
        }

        // Delete fails -> zero success snackbar
        composeRule.onNodeWithTag("reminder_more_route-del-1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_delete_route-del-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Could not delete reminder.").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, composeRule.onAllNodesWithText("Deleted \"Cancel Trial\"").fetchSemanticsNodes().size)

        // Retry delete succeeds -> confirmed deleted snackbar
        shouldFail.set(false)
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_RETRY_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Deleted \"Cancel Trial\"").fetchSemanticsNodes().isNotEmpty()
        }

        // Switch to Completed tab and test reopen failure -> retry succeeds
        shouldFail.set(true)
        composeRule.onNodeWithTag("reminders_filter_COMPLETED").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("completed_reopen_route-comp-1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("completed_reopen_route-comp-1").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Could not reopen reminder.").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, composeRule.onAllNodesWithText("Reopened \"Renew Passport\"").fetchSemanticsNodes().size)

        shouldFail.set(false)
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_RETRY_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Reopened \"Renew Passport\"").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun remindersRoute_stagedCompletionFailureRestoresCardAndRetryCompletes() {
        val baseDao = database.reminderScheduleDao()
        runBlocking {
            seedReminder(
                id = "route-stage-1",
                title = "Gas Bill",
                status = ReminderStatus.ACTIVE,
                type = ReminderType.BILL,
            )
        }
        val shouldFail = AtomicBoolean(true)
        val viewModel = buildViewModel(reminderDao = ToggleableFailingDao(baseDao, shouldFail))

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(viewModel = viewModel)
            }
        }
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("reminder_mark_done_route-stage-1").fetchSemanticsNodes().isNotEmpty()
        }

        // Tap Mark Paid -> staged undo snackbar shown, card hidden
        composeRule.onNodeWithTag("reminder_mark_done_route-stage-1").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Marked \"Gas Bill\" as paid").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("reminder_card_route-stage-1").assertDoesNotExist()

        // Dismiss undo snackbar -> triggers commit -> fails -> card restored + failure snackbar shown
        composeRule.onNodeWithContentDescription("Dismiss").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("reminder_card_route-stage-1").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("Could not mark reminder as completed.").fetchSemanticsNodes().isNotEmpty()
        }

        // Allow write to succeed and tap Retry -> card completed
        shouldFail.set(false)
        composeRule.onNodeWithTag(RemindersTestTags.ERROR_RETRY_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("reminder_card_route-stage-1").fetchSemanticsNodes().isEmpty()
        }
        runBlocking {
            assertEquals(ReminderStatus.COMPLETED.name, baseDao.getReminderWithSchedules("route-stage-1")?.reminder?.status)
        }
    }

    private suspend fun seedReminder(
        id: String,
        title: String,
        status: ReminderStatus,
        type: ReminderType = ReminderType.CUSTOM,
        eventMillis: Long = nowMillis + 3_600_000L,
    ) {
        val dao = database.reminderScheduleDao()
        dao.upsertReminder(
            ReminderEntity(
                reminderId = id,
                reminderType = type.name,
                title = title,
                eventEpochMillis = eventMillis,
                status = status.name,
                createdAtEpochMillis = nowMillis - 7_200_000L,
                updatedAtEpochMillis = nowMillis - 3_600_000L,
            ),
        )
        dao.upsertSchedules(
            listOf(
                ReminderScheduleEntity(
                    scheduleId = UUID.randomUUID().toString().lowercase(),
                    reminderId = id,
                    triggerEpochMillis = eventMillis,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = nowMillis - 7_200_000L,
                    updatedAtEpochMillis = nowMillis - 3_600_000L,
                ),
            ),
        )
    }

    private fun buildViewModel(
        reminderDao: ReminderScheduleDao,
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore = DirectBootTriggerIndexStore(context, FixedWrappingKeyProvider(wrappingKey))
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createRadioTransport(),
                providerStore = TelephonySmsProviderStore(context, createInboxSorter()),
                smsRoleController = createSmsRoleController(context),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = ioDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = AlwaysUnlockedChecker,
                fallbackWorkScheduler = NoOpFallbackWorkScheduler,
                reminderDaoProvider = Provider { reminderDao },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = ioDispatcher,
            )
        return RemindersViewModel(
            reminderDao = reminderDao,
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            dispatcherProvider = TestDispatcherProvider(ioDispatcher),
        )
    }

    private class ToggleableFailingDao(
        private val delegate: ReminderScheduleDao,
        private val shouldFail: AtomicBoolean,
    ) : ReminderScheduleDao by delegate {
        override suspend fun updateReminderStatus(
            reminderId: String,
            status: String,
            updatedAtEpochMillis: Long,
        ) {
            if (shouldFail.get()) throw IllegalStateException("Simulated status write failure")
            delegate.updateReminderStatus(reminderId, status, updatedAtEpochMillis)
        }

        override suspend fun reopenReminderByUser(
            reminderId: String,
            status: String,
            updatedAtEpochMillis: Long,
        ) {
            if (shouldFail.get()) throw IllegalStateException("Simulated reopen write failure")
            delegate.reopenReminderByUser(reminderId, status, updatedAtEpochMillis)
        }

        override suspend fun markReminderCompletedWithTransaction(
            reminderId: String,
            status: String,
            matchedTransactionId: String?,
            updatedAtEpochMillis: Long,
        ) {
            if (shouldFail.get()) throw IllegalStateException("Simulated complete write failure")
            delegate.markReminderCompletedWithTransaction(
                reminderId = reminderId,
                status = status,
                matchedTransactionId = matchedTransactionId,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }

        override suspend fun deleteSchedulesForReminder(reminderId: String) {
            if (shouldFail.get()) throw IllegalStateException("Simulated delete schedules failure")
            delegate.deleteSchedulesForReminder(reminderId)
        }

        override suspend fun upsertSchedules(schedules: List<ReminderScheduleEntity>) {
            if (shouldFail.get()) throw IllegalStateException("Simulated schedule upsert failure")
            delegate.upsertSchedules(schedules)
        }

        override suspend fun upsertSchedule(schedule: ReminderScheduleEntity) {
            if (shouldFail.get()) throw IllegalStateException("Simulated schedule upsert failure")
            delegate.upsertSchedule(schedule)
        }

        override suspend fun upsertReminder(reminder: ReminderEntity) {
            if (shouldFail.get()) throw IllegalStateException("Simulated reminder upsert failure")
            delegate.upsertReminder(reminder)
        }
    }

    private class TestDispatcherProvider(
        private val worker: CoroutineDispatcher,
    ) : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Main
        override val io: CoroutineDispatcher = worker
        override val default: CoroutineDispatcher = worker
    }

    private class FixedWrappingKeyProvider(
        private val key: SecretKey,
    ) : DirectBootWrappingKeyProvider {
        override fun getOrCreateWrappingKey(): SecretKey = key
    }

    private object AlwaysUnlockedChecker : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean = true
    }

    private object NoOpFallbackWorkScheduler : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) = Unit

        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
    }

    private fun createInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private fun createRadioTransport(): SmsRadioTransport =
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

    private fun createSmsRoleController(context: Application): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }
}
