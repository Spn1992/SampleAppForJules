package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DeliveryStage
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
import java.time.LocalDate
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class DeliveryCardLiveStatusTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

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

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "delivery_card_live_status_${System.nanoTime()}.db").apply { delete() }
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
    fun deliveryCards_transitionArrivingTomorrowToArrivingTodayToExpectedDateAcrossDayRollovers() =
        runBlocking {
            val dec10Morning = epochMillis(2026, 12, 10, 9, 0)
            val dec11Expected = epochMillis(2026, 12, 11, 10, 0)
            val dec11Morning = epochMillis(2026, 12, 11, 8, 0)
            val dec12Morning = epochMillis(2026, 12, 12, 8, 0)
            var currentNow = dec10Morning

            val viewModel = buildViewModel { currentNow }
            insertDeliveryReminder(
                reminderId = "del-active",
                title = "Amazon Package Delivery",
                provider = "Amazon",
                referenceCode = "Track AWB12345",
                eventEpochMillis = dec11Expected,
                status = ReminderStatus.ACTIVE,
                deliveryStage = DeliveryStage.SCHEDULED.name,
            )
            insertDeliveryReminder(
                reminderId = "del-suggested",
                title = "Flipkart Package Delivery",
                provider = "Flipkart",
                referenceCode = "Track FLP99887",
                eventEpochMillis = dec11Expected,
                status = ReminderStatus.SUGGESTED,
                deliveryStage = DeliveryStage.SCHEDULED.name,
            )

            val day0State = viewModel.uiState.first { it.activeReminders.isNotEmpty() && it.suggestedReminders.isNotEmpty() }
            assertEquals("Amazon Package Delivery", day0State.activeReminders.single().title)
            assertEquals(DeliveryStatusDisplay.ArrivingTomorrow, day0State.activeReminders.single().deliveryStatusDisplay)
            assertEquals(DeliveryStatusDisplay.ArrivingTomorrow, day0State.suggestedReminders.single().deliveryStatusDisplay)

            // Midnight rollover -> Dec 11
            currentNow = dec11Morning
            viewModel.onForegroundResume()
            val day1State =
                viewModel.uiState.first {
                    it.activeReminders.single().deliveryStatusDisplay ==
                        DeliveryStatusDisplay.ArrivingToday
                }
            assertEquals(DeliveryStatusDisplay.ArrivingToday, day1State.activeReminders.single().deliveryStatusDisplay)
            assertEquals(DeliveryStatusDisplay.ArrivingToday, day1State.suggestedReminders.single().deliveryStatusDisplay)

            // Next day rollover -> Dec 12
            currentNow = dec12Morning
            viewModel.onForegroundResume()
            val day2State =
                viewModel.uiState.first {
                    it.activeReminders.single().deliveryStatusDisplay is DeliveryStatusDisplay.ExpectedDate
                }
            assertEquals(DeliveryStatusDisplay.ExpectedDate("11 Dec"), day2State.activeReminders.single().deliveryStatusDisplay)
            assertEquals(DeliveryStatusDisplay.ExpectedDate("11 Dec"), day2State.suggestedReminders.single().deliveryStatusDisplay)
        }

    @Test
    fun outForDeliveryStatus_showsOnlyOnExpectedDayAndFallsBackToExpectedDateAfterRollover() =
        runBlocking {
            val dec11Expected = epochMillis(2026, 12, 11, 16, 0)
            val dec11Morning = epochMillis(2026, 12, 11, 9, 0)
            val dec12Morning = epochMillis(2026, 12, 12, 9, 0)
            var currentNow = dec11Morning

            val viewModel = buildViewModel { currentNow }
            insertDeliveryReminder(
                reminderId = "del-ofd",
                title = "Blue Dart Package Delivery",
                provider = "Blue Dart",
                referenceCode = "Track BDR55555",
                eventEpochMillis = dec11Expected,
                status = ReminderStatus.ACTIVE,
                deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
            )

            val sameDay = viewModel.uiState.first { it.activeReminders.isNotEmpty() }
            assertEquals(DeliveryStatusDisplay.OutForDelivery, sameDay.activeReminders.single().deliveryStatusDisplay)

            currentNow = dec12Morning
            viewModel.onForegroundResume()
            val nextDay =
                viewModel.uiState.first {
                    it.activeReminders.single().deliveryStatusDisplay is DeliveryStatusDisplay.ExpectedDate
                }
            assertEquals(DeliveryStatusDisplay.ExpectedDate("11 Dec"), nextDay.activeReminders.single().deliveryStatusDisplay)
        }

    @Test
    fun completedDelivery_showsDeliveredLabelAndReopenRestoresActiveDateStatus() =
        runBlocking {
            val dec11Expected = epochMillis(2026, 12, 11, 16, 0)
            val dec11Morning = epochMillis(2026, 12, 11, 10, 0)

            val viewModel = buildViewModel { dec11Morning }
            insertDeliveryReminder(
                reminderId = "del-complete-reopen",
                title = "Amazon Package Delivery",
                provider = "Amazon",
                referenceCode = "Track AWB77777",
                eventEpochMillis = dec11Expected,
                status = ReminderStatus.ACTIVE,
                deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
            )

            viewModel.uiState.first { it.activeReminders.size == 1 }
            viewModel.onMarkReminderCompleted("del-complete-reopen")

            val completedState = viewModel.uiState.first { it.completedReminders.size == 1 }
            val completedCard = completedState.completedReminders.single()
            assertEquals("Amazon Package Delivery", completedCard.title)
            val completedSchedule = completedCard.scheduleDisplay as ReminderScheduleDisplay.Completed
            assertEquals(R.string.reminders_completed_delivered, completedSchedule.completedLabelRes)
            assertEquals(DeliveryStatusDisplay.Delivered, completedCard.deliveryStatusDisplay)

            viewModel.onReopenReminder("del-complete-reopen")

            val reopenedState = viewModel.uiState.first { it.activeReminders.size == 1 }
            val reopenedCard = reopenedState.activeReminders.single()
            assertEquals("Amazon Package Delivery", reopenedCard.title)
            assertEquals(DeliveryStatusDisplay.ArrivingToday, reopenedCard.deliveryStatusDisplay)
        }

    @Test
    fun legacyDeliveryTitles_areNormalizedForUneditedCardsAndPreservedForUserEditedCards() =
        runBlocking {
            val dec11Expected = epochMillis(2026, 12, 11, 15, 0)
            val dec11Morning = epochMillis(2026, 12, 11, 9, 0)
            val dec12Morning = epochMillis(2026, 12, 12, 9, 0)
            var currentNow = dec11Morning

            val viewModel = buildViewModel { currentNow }
            insertDeliveryReminder(
                reminderId = "del-legacy-unedited",
                title = "Blue Dart Package Delivery · Out for delivery",
                provider = "Blue Dart",
                referenceCode = "Track BDR11111",
                eventEpochMillis = dec11Expected,
                status = ReminderStatus.ACTIVE,
                deliveryStage = null,
                userModifiedAtEpochMillis = null,
            )
            insertDeliveryReminder(
                reminderId = "del-user-edited",
                title = "Gift box · Out for delivery",
                provider = "Amazon",
                referenceCode = "Track AWB22222",
                eventEpochMillis = dec11Expected,
                status = ReminderStatus.ACTIVE,
                deliveryStage = null,
                userModifiedAtEpochMillis = dec11Morning - 60_000L,
            )

            val sameDay = viewModel.uiState.first { it.activeReminders.size == 2 }
            val byId = sameDay.activeReminders.associateBy { it.reminderId }
            assertEquals("Blue Dart Package Delivery", byId.getValue("del-legacy-unedited").title)
            assertEquals(DeliveryStatusDisplay.OutForDelivery, byId.getValue("del-legacy-unedited").deliveryStatusDisplay)
            assertEquals("Gift box · Out for delivery", byId.getValue("del-user-edited").title)
            assertEquals(DeliveryStatusDisplay.ArrivingToday, byId.getValue("del-user-edited").deliveryStatusDisplay)

            currentNow = dec12Morning
            viewModel.onForegroundResume()
            val nextDay =
                viewModel.uiState.first { state ->
                    state.activeReminders.first { it.reminderId == "del-legacy-unedited" }.deliveryStatusDisplay is
                        DeliveryStatusDisplay.ExpectedDate
                }
            val nextById = nextDay.activeReminders.associateBy { it.reminderId }
            assertEquals("Blue Dart Package Delivery", nextById.getValue("del-legacy-unedited").title)
            assertEquals(DeliveryStatusDisplay.ExpectedDate("11 Dec"), nextById.getValue("del-legacy-unedited").deliveryStatusDisplay)
            assertEquals("Gift box · Out for delivery", nextById.getValue("del-user-edited").title)
        }

    @Test
    fun search_matchesProviderTrackingAndLiveDeliveryStatusTerms() =
        runBlocking {
            val dec11Expected = epochMillis(2026, 12, 11, 16, 0)
            val dec11Morning = epochMillis(2026, 12, 11, 10, 0)
            val viewModel = buildViewModel { dec11Morning }
            insertDeliveryReminder(
                reminderId = "del-search-1",
                title = "Amazon Package Delivery",
                provider = "Amazon",
                referenceCode = "Track AWB12345",
                eventEpochMillis = dec11Expected,
                status = ReminderStatus.ACTIVE,
                deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
            )
            insertDeliveryReminder(
                reminderId = "del-search-2",
                title = "Blue Dart Package Delivery",
                provider = "Blue Dart",
                referenceCode = "Track BDR99999",
                eventEpochMillis = dec11Expected,
                status = ReminderStatus.COMPLETED,
                deliveryStage = DeliveryStage.DELIVERED.name,
            )

            viewModel.uiState.first { it.activeReminders.size == 1 && it.completedReminders.size == 1 }

            viewModel.onSearchQueryChange("out for delivery")
            val ofdResult = viewModel.uiState.first { it.searchQuery == "out for delivery" }
            assertEquals(listOf("del-search-1"), ofdResult.activeReminders.map { it.reminderId })
            assertTrue(ofdResult.completedReminders.isEmpty())

            viewModel.onSearchQueryChange("delivered")
            val deliveredResult = viewModel.uiState.first { it.searchQuery == "delivered" }
            assertTrue(deliveredResult.activeReminders.isEmpty())
            assertEquals(listOf("del-search-2"), deliveredResult.completedReminders.map { it.reminderId })

            viewModel.onSearchQueryChange("AWB12345")
            val trackingResult = viewModel.uiState.first { it.searchQuery == "AWB12345" }
            assertEquals(listOf("del-search-1"), trackingResult.activeReminders.map { it.reminderId })
        }

    @Suppress("LongMethod")
    @Test
    fun composeUi_rendersLiveDeliveryStatusBadgesAndCompletedDeliveredLabel() {
        val suggestedCard =
            ReminderCardUiModel(
                reminderId = "ui-del-suggested",
                reminderType = ReminderType.DELIVERY,
                title = "Flipkart Package Delivery",
                subtitle = "Flipkart · Track FLP12345",
                scheduleSummary = "Tomorrow, 10:00 AM",
                providerName = "Flipkart",
                referenceCode = "Track FLP12345",
                eventEpochMillis = epochMillis(2026, 12, 11, 10, 0),
                deliveryStatusDisplay = DeliveryStatusDisplay.ArrivingTomorrow,
            )
        val activeCard =
            ReminderCardUiModel(
                reminderId = "ui-del-active",
                reminderType = ReminderType.DELIVERY,
                title = "Amazon Package Delivery",
                subtitle = "Amazon · Track AWB98765",
                scheduleSummary = "Today, 4:00 PM",
                providerName = "Amazon",
                referenceCode = "Track AWB98765",
                eventEpochMillis = epochMillis(2026, 12, 11, 16, 0),
                deliveryStatusDisplay = DeliveryStatusDisplay.OutForDelivery,
            )
        val completedCard =
            ReminderCardUiModel(
                reminderId = "ui-del-completed",
                reminderType = ReminderType.DELIVERY,
                title = "Blue Dart Package Delivery",
                subtitle = "Blue Dart · Track BDR44444",
                scheduleSummary = "Delivered · Dec 10, 2:00 PM",
                scheduleDisplay =
                    ReminderScheduleDisplay.Completed(
                        completedLabelRes = R.string.reminders_completed_delivered,
                        formattedUpdatedDateTime = "Dec 10, 2:00 PM",
                    ),
                providerName = "Blue Dart",
                referenceCode = "Track BDR44444",
                eventEpochMillis = epochMillis(2026, 12, 10, 14, 0),
                isCompleted = true,
                deliveryStatusDisplay = DeliveryStatusDisplay.Delivered,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            suggestedReminders = listOf(suggestedCard),
                            activeReminders = listOf(activeCard),
                            completedReminders = listOf(completedCard),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.deliveryStatusBadge("ui-del-suggested"))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Arriving tomorrow").assertIsDisplayed()

        composeRule
            .onNodeWithTag(RemindersTestTags.deliveryStatusBadge("ui-del-active"))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Out for delivery").assertIsDisplayed()

        composeRule
            .onNodeWithTag(RemindersTestTags.FILTER_CHIPS_ROW)
            .performScrollToNode(hasTestTag("reminders_filter_${ReminderFilterCategory.COMPLETED.name}"))
        composeRule.onNodeWithTag("reminders_filter_${ReminderFilterCategory.COMPLETED.name}").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("completed_reminder_card_ui-del-completed").assertIsDisplayed()
        composeRule.onNodeWithText("Blue Dart Package Delivery").assertIsDisplayed()
        composeRule.onNodeWithText("Delivered · Dec 10, 2:00 PM").assertIsDisplayed()
    }

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(hour, minute)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Suppress("LongParameterList")
    private suspend fun insertDeliveryReminder(
        reminderId: String,
        title: String,
        provider: String,
        referenceCode: String,
        eventEpochMillis: Long,
        status: ReminderStatus,
        deliveryStage: String?,
        userModifiedAtEpochMillis: Long? = null,
    ) {
        val createdAt = eventEpochMillis - 86_400_000L
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                reminderType = ReminderType.DELIVERY.name,
                title = title,
                providerName = provider,
                eventEpochMillis = eventEpochMillis,
                referenceCode = referenceCode,
                status = status.name,
                createdAtEpochMillis = createdAt,
                updatedAtEpochMillis = createdAt,
                userModifiedAtEpochMillis = userModifiedAtEpochMillis,
                deliveryStage = deliveryStage,
            ),
        )
        database.reminderScheduleDao().upsertSchedules(
            listOf(
                ReminderScheduleEntity(
                    scheduleId = "sched-$reminderId",
                    reminderId = reminderId,
                    triggerEpochMillis = eventEpochMillis,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = createdAt,
                    updatedAtEpochMillis = createdAt,
                ),
            ),
        )
    }

    @Suppress("LongMethod")
    private fun buildViewModel(clockMillis: () -> Long): RemindersViewModel {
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
                zoneIdProvider = { istZone },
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
        ).apply {
            this.currentTimeMillisProvider = clockMillis
            this.zoneIdProvider = { istZone }
            onForegroundResume()
        }
    }
}
