package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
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
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN57BillReconciliationRemindersTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "wave_n57_reminders_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
        dbFile.delete()
    }

    @Test
    fun viewModel_exposesPaidViaPassbookProvenance_andReopenRestoresActiveAndRearmsTriggers() =
        runBlocking {
            val now = 1_795_000_000_000L
            val futureDue = now + 5L * 86_400_000L
            val reminderId = UUID.randomUUID().toString().lowercase()
            val viewModel = buildViewModel(nowProvider = { now + 60_000L })

            database.reminderScheduleDao().upsertReminderWithSchedule(
                reminder =
                    ReminderEntity(
                        reminderId = reminderId,
                        sourceMessageId = 701L,
                        reminderType = ReminderType.BILL.name,
                        title = "BESCOM Electricity Bill",
                        providerName = "BESCOM",
                        eventEpochMillis = futureDue,
                        amountPaise = 184_000L,
                        referenceCode = "CA 123456",
                        status = ReminderStatus.COMPLETED.name,
                        createdAtEpochMillis = now - 86_400_000L,
                        updatedAtEpochMillis = now,
                        matchedTransactionId = "txn-passbook-701",
                    ),
                schedule =
                    ReminderScheduleEntity(
                        scheduleId = UUID.randomUUID().toString().lowercase(),
                        reminderId = reminderId,
                        triggerEpochMillis = futureDue,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now - 86_400_000L,
                        updatedAtEpochMillis = now,
                    ),
            )

            val initialState = viewModel.uiState.first { !it.isLoading && it.completedReminders.isNotEmpty() }
            val completedCard = initialState.completedReminders.single()
            assertEquals("txn-passbook-701", completedCard.matchedTransactionId)
            assertTrue(completedCard.isAutoCompletedViaPassbook)
            val completedDisplay = completedCard.scheduleDisplay as ReminderScheduleDisplay.Completed
            assertEquals(R.string.reminders_completed_paid_via_passbook, completedDisplay.completedLabelRes)

            viewModel.onReopenReminder(reminderId)

            val reopenedState = viewModel.uiState.first { !it.isLoading && it.activeReminders.isNotEmpty() }
            assertEquals(1, reopenedState.activeReminders.size)
            assertTrue(reopenedState.completedReminders.isEmpty())
            val entityAfterReopen = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, entityAfterReopen?.status)
            assertNull(entityAfterReopen?.matchedTransactionId)
            assertEquals(now + 60_000L, entityAfterReopen?.userModifiedAtEpochMillis)
            assertEquals(1, directBootIndexStore.readEntries().size)
        }

    @Test
    fun completedReminderCard_showsPassbookProvenanceWithPoliteLiveRegionAnd48dpReopenButton() {
        val reopenedIds = mutableListOf<String>()
        val completedBill =
            ReminderCardUiModel(
                reminderId = "bill-auto-1",
                reminderType = ReminderType.BILL,
                title = "HDFC Credit Card Bill",
                subtitle = "HDFC Bank · Card XX4821",
                scheduleSummary = "Paid via Passbook · Nov 20",
                scheduleDisplay =
                    ReminderScheduleDisplay.Completed(
                        completedLabelRes = R.string.reminders_completed_paid_via_passbook,
                        formattedUpdatedDateTime = "Nov 20",
                    ),
                providerName = "HDFC Bank",
                amountPaise = 2_450_000L,
                eventEpochMillis = 1_795_500_000_000L,
                matchedTransactionId = "txn-cc-4821",
                isCompleted = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(completedReminders = listOf(completedBill)),
                    onReopenReminderClick = { reopenedIds.add(it) },
                )
            }
        }

        composeRule.onNodeWithTag("reminders_filter_COMPLETED").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.COMPLETED_SECTION_HEADER)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .onNodeWithTag(RemindersTestTags.completedPassbookProvenanceBadge("bill-auto-1"))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithText("Auto-matched via Passbook").assertIsDisplayed()

        composeRule
            .onNodeWithTag("completed_reopen_bill-auto-1")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("bill-auto-1"), reopenedIds)
    }

    private fun buildViewModel(nowProvider: () -> Long): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val (coordinator, radioDispatcher) = buildTestSchedulingDependencies(context, exactAlarmCapability)
        val dispatchers =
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
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            dispatcherProvider = dispatchers,
        ).apply {
            currentTimeMillisProvider = nowProvider
        }
    }

    private fun buildTestSchedulingDependencies(
        context: Application,
        exactAlarmCapability: ExactAlarmCapability,
    ): Pair<DirectBootScheduleCoordinator, ScheduledSmsRadioDispatcher> {
        val notificationHelper = ScheduleNotificationHelper(context)
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun requestDebouncedRefreshIfAuthorized() = Unit
            }
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport =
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
                    },
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
                smsRoleController =
                    object : SmsRoleController {
                        override val packageName: String = context.packageName
                        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                        override fun isSmsRoleAvailable(): Boolean = true

                        override fun isSmsRoleHeld(): Boolean = true

                        override fun isNotificationsPermissionGranted(): Boolean = true

                        override fun createRequestSmsRoleIntent(): Intent = Intent()

                        override fun createAppInfoSettingsIntent(): Intent = Intent()
                    },
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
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
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = testDispatcher,
            )
        return coordinator to radioDispatcher
    }
}
