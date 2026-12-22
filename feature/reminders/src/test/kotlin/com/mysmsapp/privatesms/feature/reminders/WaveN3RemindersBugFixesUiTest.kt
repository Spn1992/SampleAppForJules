package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN3RemindersBugFixesUiTest {
    private lateinit var database: PrivateSmsDatabase
    private val nowMillis = 1_765_900_000_000L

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
    val databaseRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                database = PrivateSmsDatabase.buildInMemoryForTest(app)
            }

            override fun finished(description: Description) {
                database.close()
            }
        }

    @get:Rule(order = 2)
    val composeRule = createComposeRule()

    @Test
    fun clearCompletedDialogAndSnackbar_usesSingularCopyForOneReminder() {
        runBlocking {
            seedCompletedReminder(id = "comp-one", title = "Airtel Broadband Invoice", provider = "Airtel")
        }
        val viewModel = buildViewModel()

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(viewModel = viewModel)
            }
        }
        openCompletedTabAndWaitForCard("completed_reminder_card_comp-one")

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Clear 1 completed reminder from this list? Source SMS messages stay untouched in your inbox.")
            .assertIsDisplayed()

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Cleared 1 completed reminder").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Cleared 1 completed reminder").assertIsDisplayed()
    }

    @Test
    fun clearCompletedDialogAndSnackbar_usesPluralCopyForMultipleReminders() {
        runBlocking {
            seedCompletedReminder(id = "comp-1", title = "Airtel Broadband Invoice", provider = "Airtel")
            seedCompletedReminder(id = "comp-2", title = "Renew Passport", provider = null)
        }
        val viewModel = buildViewModel()

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(viewModel = viewModel)
            }
        }
        openCompletedTabAndWaitForCard("completed_reminder_card_comp-1")

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Clear 2 completed reminders from this list? Source SMS messages stay untouched in your inbox.")
            .assertIsDisplayed()

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Cleared 2 completed reminders").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Cleared 2 completed reminders").assertIsDisplayed()
    }

    @Test
    fun clearCompletedDuringActiveSearch_clearsOnlyMatchingReminderAndKeepsUnshown() {
        runBlocking {
            seedCompletedReminder(id = "comp-airtel", title = "Airtel Broadband Invoice", provider = "Airtel")
            seedCompletedReminder(id = "comp-passport", title = "Renew Passport", provider = null)
        }
        val viewModel = buildViewModel()

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(viewModel = viewModel)
            }
        }
        openCompletedTabAndWaitForCard("completed_reminder_card_comp-airtel")

        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_INPUT).performTextInput("airtel")
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("completed_reminder_card_comp-passport").fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Clear 1 completed reminder from this list? Source SMS messages stay untouched in your inbox.")
            .assertIsDisplayed()

        composeRule.onNodeWithTag(RemindersTestTags.CLEAR_COMPLETED_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Cleared 1 completed reminder").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_CLEAR_BUTTON).performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("completed_reminder_card_comp-passport").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("completed_reminder_card_comp-passport").assertIsDisplayed()
        composeRule.onNodeWithTag("completed_reminder_card_comp-airtel").assertDoesNotExist()
    }

    @Test
    fun lockedAutoPayTab_duringActiveSearch_showsLockedNoticeWithoutStackingSearchEmptyState() {
        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            isFinanceLocked = true,
                            searchQuery = "Netflix",
                            autoPayNotices = emptyList(),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW)
            .performScrollToNode(hasTestTag("reminders_filter_AUTOPAY"))
        composeRule.onNodeWithTag("reminders_filter_AUTOPAY").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.AUTOPAY_LOCKED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_EMPTY_STATE).assertDoesNotExist()
    }

    private fun seedTravelAndBillReminders(billCount: Int) =
        runBlocking {
            database.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    reminderId = "travel-flight-1",
                    reminderType = ReminderType.TRAVEL.name,
                    title = "IndiGo Flight 6E-204",
                    providerName = "IndiGo",
                    eventEpochMillis = nowMillis + 3_600_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = nowMillis - 7_200_000L,
                    updatedAtEpochMillis = nowMillis - 3_600_000L,
                ),
            )
            for (index in 1..billCount) {
                database.reminderScheduleDao().upsertReminder(
                    ReminderEntity(
                        reminderId = "bill-$index",
                        reminderType = ReminderType.BILL.name,
                        title = "Credit Card Bill #$index",
                        providerName = "HDFC Bank",
                        amountPaise = 10_000_00L + index * 100_00L,
                        eventEpochMillis = nowMillis + index * 86_400_000L,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = nowMillis - 7_200_000L,
                        updatedAtEpochMillis = nowMillis - 3_600_000L,
                    ),
                )
            }
        }

    @Test
    fun focusedBillReminder_clearsActiveSearchSwitchesFilterScrollsToTargetAndConsumes() {
        seedTravelAndBillReminders(billCount = 10)
        val viewModel = buildViewModel()
        var focusedReminderId by mutableStateOf<String?>(null)
        var consumedCount = 0

        composeRule.setContent {
            MySmsTheme {
                RemindersRoute(
                    viewModel = viewModel,
                    focusedReminderId = focusedReminderId,
                    onFocusedReminderConsumed = {
                        consumedCount += 1
                        focusedReminderId = null
                    },
                )
            }
        }
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("reminder_card_travel-flight-1").fetchSemanticsNodes().isNotEmpty()
        }

        // Switch to a non-bill filter and enter an active search query that hides the target bill
        composeRule
            .onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW)
            .performScrollToNode(hasTestTag("reminders_filter_TRAVEL"))
        composeRule.onNodeWithTag("reminders_filter_TRAVEL").performClick()
        composeRule.onNodeWithTag(RemindersTestTags.SEARCH_INPUT).performTextInput("IndiGo")
        composeRule.waitUntil(5_000L) { viewModel.uiState.value.searchQuery == "IndiGo" }

        // Trigger focus for a bill reminder far down the list
        composeRule.runOnIdle { focusedReminderId = "bill-10" }
        composeRule.waitForIdle()
        composeRule.waitUntil(5_000L) {
            consumedCount == 1 &&
                composeRule.onAllNodesWithTag("reminder_card_bill-10").fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(1, consumedCount)
        assertNull(focusedReminderId)
        assertEquals("", viewModel.uiState.value.searchQuery)
        composeRule.onNodeWithTag("reminder_card_bill-10").assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun focusedBillReminder_missingOrCompletedId_staysOnRemindersAndConsumesAfterLoad() {
        var isLoading by mutableStateOf(true)
        var focusedReminderId by mutableStateOf<String?>("completed-or-deleted-bill")
        var consumedCount = 0

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = isLoading,
                            activeReminders = emptyList(),
                            completedReminders =
                                listOf(
                                    ReminderCardUiModel(
                                        reminderId = "completed-or-deleted-bill",
                                        reminderType = ReminderType.BILL,
                                        title = "HDFC Card Bill",
                                        subtitle = "Paid",
                                        scheduleSummary = "Completed",
                                        isCompleted = true,
                                    ),
                                ),
                        ),
                    focusedReminderId = focusedReminderId,
                    onFocusedReminderConsumed = {
                        consumedCount += 1
                        focusedReminderId = null
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // While loading, do not prematurely consume the focus request
        assertEquals(0, consumedCount)
        assertEquals("completed-or-deleted-bill", focusedReminderId)

        // Once loading finishes and the bill is not active (completed/dismissed/deleted), consume cleanly
        composeRule.runOnIdle {
            isLoading = false
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(5_000L) { consumedCount == 1 }

        assertEquals(1, consumedCount)
        assertNull(focusedReminderId)
        composeRule.onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW).assertIsDisplayed()
    }

    private fun openCompletedTabAndWaitForCard(cardTag: String) {
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW)
            .performScrollToNode(hasTestTag("reminders_filter_COMPLETED"))
        composeRule.onNodeWithTag("reminders_filter_COMPLETED").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private suspend fun seedCompletedReminder(
        id: String,
        title: String,
        provider: String?,
    ) {
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = id,
                reminderType = ReminderType.BILL.name,
                title = title,
                providerName = provider,
                eventEpochMillis = nowMillis - 3_600_000L,
                status = ReminderStatus.COMPLETED.name,
                createdAtEpochMillis = nowMillis - 7_200_000L,
                updatedAtEpochMillis = nowMillis - 3_600_000L,
            ),
        )
    }

    private fun buildViewModel(): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val exactAlarmCapability = createExactAlarmCapability()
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
                ioDispatcher = Dispatchers.Unconfined,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = AlwaysUnlockedChecker,
                fallbackWorkScheduler = NoOpFallbackWorkScheduler,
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
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            dispatcherProvider = UnconfinedDispatcherProvider,
        )
    }

    private fun createExactAlarmCapability(): ExactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent()
        }

    private object UnconfinedDispatcherProvider : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Main
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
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
