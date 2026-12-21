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
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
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
class WaveN73RecurringSchedulerUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: SchedulerViewModel

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "wave_n73_scheduler_ui_${UUID.randomUUID()}.db").apply { delete() }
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
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val testDispatcherProvider =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
                override val main: CoroutineDispatcher = Dispatchers.Main.immediate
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

        viewModelStore = ViewModelStore()
        val viewModelFactory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SchedulerViewModel(
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        exactAlarmCapability = exactAlarmCapability,
                        radioDispatcher = dispatcher,
                        coordinator = coordinator,
                        appContext = context,
                        dispatcherProvider = testDispatcherProvider,
                    ) as T
            }
        viewModel = ViewModelProvider(viewModelStore, viewModelFactory)[SchedulerViewModel::class.java]
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        database.close()
        dbFile.delete()
    }

    @Test
    fun `pending recurring item displays recurrence badge and edit sheet updates recurrence rule`() {
        val recurringUuid = "55555555-5555-4555-8555-555555555555"
        val oneTimeUuid = "66666666-6666-4666-8666-666666666666"
        seedScheduledQueue(recurringUuid, oneTimeUuid)

        composeRule.setContent {
            MySmsTheme {
                SchedulerRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onScheduleSmsClick = {},
                    initialSelectedScheduleUuid = recurringUuid,
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            viewModel.uiState.value.scheduledItems.size == 2
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("scheduled_recurrence_badge_$recurringUuid", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Repeats monthly", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("scheduled_recurrence_badge_$oneTimeUuid", useUnmergedTree = true)
            .assertDoesNotExist()

        // Action sheet is open for the recurring item; enter edit mode, switch to Weekly, and save.
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_ROW).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.repeatChip(ScheduleSendRecurrenceOption.WEEKLY))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.EDIT_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        val updatedRule =
            runBlocking {
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(recurringUuid)
                    ?.message
                    ?.recurrenceRule
            }
        assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, updatedRule)
    }

    private fun seedScheduledQueue(
        recurringUuid: String,
        oneTimeUuid: String,
    ) {
        val now = System.currentTimeMillis()
        runBlocking {
            dispatcher.scheduleMessage(
                scheduleUuid = recurringUuid,
                conversationId = 10L,
                recipientAddress = "+15551112222",
                recipientDisplayName = "Landlord",
                bodyText = "Monthly rent paid",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
            )
            dispatcher.scheduleMessage(
                scheduleUuid = oneTimeUuid,
                conversationId = 11L,
                recipientAddress = "+15553334444",
                recipientDisplayName = "Friend",
                bodyText = "One-time hello",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = now + 10_800_000L,
                nowEpochMillis = now,
                recurrenceRule = null,
            )
        }
    }
}
