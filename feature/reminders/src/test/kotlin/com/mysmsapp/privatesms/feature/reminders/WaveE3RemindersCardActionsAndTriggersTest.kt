package com.mysmsapp.privatesms.feature.reminders

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider
import kotlin.math.abs

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h840dp-xxhdpi")
class WaveE3RemindersCardActionsAndTriggersTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var testDispatcher: CoroutineDispatcher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    @Suppress("LongMethod")
    fun activeCards_renderSingleRowFooter_overflowMenu_uniformEmphasis_andMinTouchTargetsAt360dp() {
        val flightId = "flight-e3-1"
        val billId = "bill-e3-1"
        val suggestedId = "sug-e3-1"
        val openedSmsIds = mutableListOf<String>()
        val smartAssistIds = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()
        var sharedBillTitle: String? = null
        var calendarTitle: String? = null

        val flightActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "IndiGo 6E-204 · BLR to DEL",
                providerName = "IndiGo",
                referenceCode = "PNR 842190",
            )
        assertEquals(3, flightActions.size)

        val flightCard =
            ReminderCardUiModel(
                reminderId = flightId,
                reminderType = ReminderType.TRAVEL,
                title = "IndiGo 6E-204 · BLR to DEL",
                subtitle = "IndiGo · PNR 842190",
                scheduleSummary = "Today, 5:45 AM · Exact time",
                eventEpochMillis = 1_765_942_200_000L,
                sourceMessageId = 701L,
                smartAssistActions = flightActions,
            )
        val billCard =
            ReminderCardUiModel(
                reminderId = billId,
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                subtitle = "Due tomorrow · Auto-extracted locally",
                scheduleSummary = "Tomorrow, 9:00 AM · Exact time",
                amountPaise = 184_000L,
                eventEpochMillis = 1_765_980_000_000L,
                sourceMessageId = 702L,
            )
        val suggestedCard =
            ReminderCardUiModel(
                reminderId = suggestedId,
                reminderType = ReminderType.BILL,
                title = "HDFC Credit Card · ₹4,250 due in 3 days",
                subtitle = "Extracted from local SMS · HDFCBK",
                scheduleSummary = "In 3 days · Confirm to enable alert",
                eventEpochMillis = 1_766_100_000_000L,
                sourceMessageId = 703L,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            suggestedReminders = listOf(suggestedCard),
                            activeReminders = listOf(flightCard, billCard),
                        ),
                    onOpenSourceSms = { openedSmsIds.add(it) },
                    onSmartAssistActionClick = { smartAssistIds.add(it.id) },
                    onShareBillClick = { sharedBillTitle = it.title },
                    onAddToCalendarClick = { calendarTitle = it.title },
                    onDeleteReminderClick = { deletedIds.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        // Capture default 360dp layout screenshot
        saveAllRootViewsScreenshot(File("/tmp/wave_e3_reminders_cards.png"))

        // Whole-card surfaces must NOT be clickable Role.Button containers and tapping whitespace must NOT open SMS
        val noRole = SemanticsMatcher.keyNotDefined(SemanticsProperties.Role)
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("reminder_card_$flightId"))
        composeRule.onNodeWithTag("reminder_card_$flightId").assert(noRole).performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("reminder_card_$billId"))
        composeRule.onNodeWithTag("reminder_card_$billId").assert(noRole).performClick()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("suggested_reminder_card_$suggestedId"))
        composeRule.onNodeWithTag("suggested_reminder_card_$suggestedId").assert(noRole).performClick()
        composeRule.waitForIdle()
        assertTrue("Tapping card surfaces must not trigger onOpenSourceSms", openedSmsIds.isEmpty())

        // Suggested card exposes explicit View SMS button
        assertMinTouchTarget("suggested_view_sms_$suggestedId")
        composeRule.onNodeWithTag("suggested_view_sms_$suggestedId").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("sms:703"), openedSmsIds)

        // Flight card renders only primary Smart Assist inline; secondary actions + Delete are NOT inline
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("reminder_card_$flightId"))
        composeRule.onNodeWithTag("smart_assist_flight_status_$flightId").assertIsDisplayed()
        composeRule.onNodeWithTag("smart_assist_web_checkin_$flightId").assertDoesNotExist()
        composeRule.onNodeWithTag("smart_assist_book_cab_$flightId").assertDoesNotExist()
        composeRule.onNodeWithTag("reminder_delete_$flightId").assertDoesNotExist()
        composeRule.onNodeWithTag("reminder_edit_$flightId").assertDoesNotExist()
        composeRule.onNodeWithTag("reminder_view_sms_$flightId").assertDoesNotExist()

        // Two-action footer alignment on 360dp width: Snooze and Mark Done share the footer row,
        // while primary Smart Assist sits cleanly in the contextual row above the footer.
        val smartBounds = composeRule.onNodeWithTag("smart_assist_flight_status_$flightId").fetchSemanticsNode().boundsInRoot
        val snoozeBounds = composeRule.onNodeWithTag("reminder_snooze_$flightId").fetchSemanticsNode().boundsInRoot
        val doneBounds = composeRule.onNodeWithTag("reminder_mark_done_$flightId").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Flight footer controls (Snooze, Mark Done) must remain on a single row at 360dp width",
            abs(snoozeBounds.top - doneBounds.top) < 2f,
        )
        assertTrue(
            "Primary Smart Assist must sit in the contextual row above the 2-button footer",
            smartBounds.bottom <= snoozeBounds.top + 1f,
        )

        // Verify 48.dp touch targets and descriptive a11y labels
        assertMinTouchTarget("smart_assist_flight_status_$flightId")
        assertMinTouchTarget("reminder_snooze_$flightId")
        assertMinTouchTarget("reminder_mark_done_$flightId")
        assertMinTouchTarget("reminder_more_$flightId")
        composeRule
            .onNodeWithTag("reminder_more_$flightId")
            .assertContentDescriptionEquals("More actions, IndiGo 6E-204 · BLR to DEL")

        // Open Flight overflow menu: contains Edit, View SMS, Add to calendar, Web Check-in, Book Cab, and Delete
        composeRule.onNodeWithTag("reminder_more_$flightId").performClick()
        composeRule.waitForIdle()
        saveAllRootViewsScreenshot(File("/tmp/wave_e3_reminders_overflow_menu.png"))

        composeRule.onNodeWithTag("reminder_edit_$flightId").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_view_sms_$flightId").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_add_calendar_$flightId").assertIsDisplayed()
        composeRule.onNodeWithTag("smart_assist_web_checkin_$flightId").assertIsDisplayed()
        composeRule.onNodeWithTag("smart_assist_book_cab_$flightId").assertIsDisplayed()
        composeRule.onNodeWithTag("reminder_share_bill_$flightId").assertDoesNotExist()
        composeRule.onNodeWithTag("reminder_delete_$flightId").assertIsDisplayed()
        assertMinTouchTarget("reminder_delete_$flightId")

        composeRule.onNodeWithTag("smart_assist_web_checkin_$flightId").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("web_checkin"), smartAssistIds)

        // Delete via overflow menu opens confirmation dialog before invoking onDeleteReminderClick
        composeRule.onNodeWithTag("reminder_more_$flightId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_delete_$flightId").performClick()
        composeRule.waitForIdle()
        assertTrue("Delete callback must wait for confirmation dialog", deletedIds.isEmpty())
        composeRule.onNodeWithTag(RemindersTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(flightId), deletedIds)

        // Bill card has Share Bill inside overflow menu, Snooze + Mark Paid inline in one row
        composeRule.onNodeWithTag("reminder_share_bill_$billId").assertDoesNotExist()
        val billSnoozeBounds =
            composeRule
                .onNodeWithTag("reminder_snooze_$billId")
                .performScrollTo()
                .fetchSemanticsNode()
                .boundsInRoot
        val billPaidBounds = composeRule.onNodeWithTag("reminder_mark_done_$billId").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Bill footer controls must remain on a single row at 360dp width",
            abs(billSnoozeBounds.top - billPaidBounds.top) < 2f,
        )
        composeRule.onNodeWithTag("reminder_more_$billId").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_share_bill_$billId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("BESCOM Electricity Bill", sharedBillTitle)

        composeRule.onNodeWithTag("reminder_more_$billId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reminder_add_calendar_$billId").performClick()
        composeRule.waitForIdle()
        assertEquals("BESCOM Electricity Bill", calendarTitle)
    }

    @Test
    @Suppress("LongMethod")
    fun completedCard_keepsReopenInline_isolatesViewSmsAndDeleteInMoreMenu_andDisablesCardSurfaceTap() {
        val withSmsId = "done-with-sms"
        val withoutSmsId = "done-no-sms"
        val openedSmsIds = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()

        val completedWithSms =
            ReminderCardUiModel(
                reminderId = withSmsId,
                reminderType = ReminderType.BILL,
                title = "Airtel Broadband Bill",
                subtitle = "Airtel",
                scheduleSummary = "Paid · Yesterday",
                amountPaise = 99_900L,
                eventEpochMillis = 1_765_900_000_000L,
                sourceMessageId = 808L,
                isCompleted = true,
            )
        val completedWithoutSms =
            ReminderCardUiModel(
                reminderId = withoutSmsId,
                reminderType = ReminderType.CUSTOM,
                title = "Renew passport",
                subtitle = "Private local reminder",
                scheduleSummary = "Completed · Yesterday",
                eventEpochMillis = 1_765_800_000_000L,
                sourceMessageId = null,
                isCompleted = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state =
                        RemindersUiState(
                            isLoading = false,
                            completedReminders = listOf(completedWithSms, completedWithoutSms),
                        ),
                    onOpenSourceSms = { openedSmsIds.add(it) },
                    onDeleteReminderClick = { deletedIds.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.selectReminderFilter(ReminderFilterCategory.COMPLETED)

        // Whole-card tap must not trigger SMS open
        composeRule
            .onNodeWithTag("completed_reminder_card_$withSmsId")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
            .performClick()
        composeRule.waitForIdle()
        assertTrue(openedSmsIds.isEmpty())

        // Reopen is inline; Delete and View SMS are not inline
        composeRule.onNodeWithTag("completed_reopen_$withSmsId").assertIsDisplayed()
        composeRule.onNodeWithTag("completed_delete_$withSmsId").assertDoesNotExist()
        composeRule.onNodeWithTag("completed_view_sms_$withSmsId").assertDoesNotExist()
        assertMinTouchTarget("completed_more_$withSmsId")
        composeRule
            .onNodeWithTag("completed_more_$withSmsId")
            .assertContentDescriptionEquals("More actions, Airtel Broadband Bill")

        // Open More menu for completed card with SMS: shows View SMS and Delete
        composeRule.onNodeWithTag("completed_more_$withSmsId").performClick()
        composeRule.waitForIdle()
        saveAllRootViewsScreenshot(File("/tmp/wave_e3_reminders_completed_menu.png"))
        composeRule.onNodeWithTag("completed_view_sms_$withSmsId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("sms:808"), openedSmsIds)

        // Open More menu for completed card without SMS: View SMS is omitted, Delete triggers confirm dialog
        composeRule.onNodeWithTag("completed_more_$withoutSmsId").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("completed_view_sms_$withoutSmsId").assertDoesNotExist()
        composeRule.onNodeWithTag("completed_delete_$withoutSmsId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(withoutSmsId), deletedIds)
    }

    @Test
    @Suppress("LongMethod")
    fun remindersViewModel_displaysNextPendingUnfiredTrigger_andFallsBackWhenAllSchedulesFired() =
        runBlocking {
            val viewModel = buildViewModel()
            val now = System.currentTimeMillis()
            val eventMillis = now + 48L * 3_600_000L
            val firedEarlierTrigger = now - 3_600_000L
            val nextPendingTrigger = now + 24L * 3_600_000L
            val snoozedPendingTrigger = now + 30L * 3_600_000L
            val allFiredFirst = now - 7_200_000L
            val allFiredSecond = now - 3_600_000L

            val multiId = "multi-next-pending-1"
            val snoozedId = "multi-snoozed-pending-2"
            val allFiredId = "multi-all-fired-3"

            val dao = database.reminderScheduleDao()
            dao.upsertReminder(
                ReminderEntity(
                    reminderId = multiId,
                    reminderType = ReminderType.TRAVEL.name,
                    title = "Flight 6E-204",
                    eventEpochMillis = eventMillis,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now - 10_000L,
                    updatedAtEpochMillis = now - 10_000L,
                ),
            )
            dao.upsertSchedules(
                listOf(
                    ReminderScheduleEntity(
                        scheduleId = "$multiId-fired",
                        reminderId = multiId,
                        triggerEpochMillis = firedEarlierTrigger,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = firedEarlierTrigger,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = firedEarlierTrigger,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = "$multiId-pending",
                        reminderId = multiId,
                        triggerEpochMillis = nextPendingTrigger,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = null,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = now - 10_000L,
                    ),
                ),
            )

            // Multi-trigger with one fired and two unfired where the earlier unfired row was snoozed past the later row
            dao.upsertReminder(
                ReminderEntity(
                    reminderId = snoozedId,
                    reminderType = ReminderType.BILL.name,
                    title = "Broadband Bill",
                    eventEpochMillis = eventMillis,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now - 10_000L,
                    updatedAtEpochMillis = now - 10_000L,
                ),
            )
            dao.upsertSchedules(
                listOf(
                    ReminderScheduleEntity(
                        scheduleId = "$snoozedId-fired",
                        reminderId = snoozedId,
                        triggerEpochMillis = firedEarlierTrigger,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = firedEarlierTrigger,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = firedEarlierTrigger,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = "$snoozedId-snoozed",
                        reminderId = snoozedId,
                        triggerEpochMillis = now + 12L * 3_600_000L,
                        snoozedUntilMillis = snoozedPendingTrigger,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = null,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = now - 5_000L,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = "$snoozedId-sooner",
                        reminderId = snoozedId,
                        triggerEpochMillis = nextPendingTrigger,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = null,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = now - 10_000L,
                    ),
                ),
            )

            // All schedules already fired: should fall back cleanly
            dao.upsertReminder(
                ReminderEntity(
                    reminderId = allFiredId,
                    reminderType = ReminderType.CUSTOM.name,
                    title = "All Fired Reminder",
                    eventEpochMillis = eventMillis,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now - 10_000L,
                    updatedAtEpochMillis = now - 10_000L,
                ),
            )
            dao.upsertSchedules(
                listOf(
                    ReminderScheduleEntity(
                        scheduleId = "$allFiredId-1",
                        reminderId = allFiredId,
                        triggerEpochMillis = allFiredFirst,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = allFiredFirst,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = allFiredFirst,
                    ),
                    ReminderScheduleEntity(
                        scheduleId = "$allFiredId-2",
                        reminderId = allFiredId,
                        triggerEpochMillis = allFiredSecond,
                        exactAlarmGranted = true,
                        firedAtEpochMillis = allFiredSecond,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = allFiredSecond,
                    ),
                ),
            )

            val state =
                withTimeout(10_000L) {
                    viewModel.uiState.first { !it.isLoading && it.activeReminders.size == 3 }
                }

            val multiCard = state.activeReminders.first { it.reminderId == multiId }
            assertEquals(
                "Active multi-trigger card must show next unfired trigger instead of already-fired earlier trigger",
                nextPendingTrigger,
                multiCard.triggerEpochMillis,
            )

            val snoozedCard = state.activeReminders.first { it.reminderId == snoozedId }
            assertEquals(
                "Active multi-trigger card must account for snoozedUntilMillis among unfired schedules",
                nextPendingTrigger,
                snoozedCard.triggerEpochMillis,
            )

            val allFiredCard = state.activeReminders.first { it.reminderId == allFiredId }
            assertEquals(
                "All-fired reminder should fall back cleanly to earliest schedule trigger",
                allFiredFirst,
                allFiredCard.triggerEpochMillis,
            )

            viewModel.viewModelScope.cancel()
        }

    private fun assertMinTouchTarget(tag: String) {
        val bounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val widthDp = with(composeRule.density) { bounds.width.toDp() }
        val heightDp = with(composeRule.density) { bounds.height.toDp() }
        assertTrue("Expected $tag width ($widthDp) >= 48.dp", widthDp >= 48.dp)
        assertTrue("Expected $tag height ($heightDp) >= 48.dp", heightDp >= 48.dp)
    }

    @Suppress("LongMethod")
    private fun buildViewModel(): RemindersViewModel {
        val wrappingKey: SecretKey =
            KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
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
