package com.mysmsapp.privatesms.feature.reminders

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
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
import com.mysmsapp.privatesms.core.telephony.schedule.AlarmTriggerIntentFactory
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider
import kotlin.math.max
import kotlin.math.min

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveD4RemindersContrastAndMultiAlertTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var testDispatcher: CoroutineDispatcher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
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
    fun loadingSpinner_fillToTrackContrastMeetsWcag3To1AcrossAllThemes() {
        val schemes = linkedMapOf<ThemePreference, ColorScheme>()
        var defaultIndeterminateTrack: Color = Color.Unspecified
        composeRule.setContent {
            defaultIndeterminateTrack = ProgressIndicatorDefaults.circularIndeterminateTrackColor
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    schemes[preference] = MaterialTheme.colorScheme
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, scheme) in schemes) {
            val effectiveTrack =
                if (defaultIndeterminateTrack.alpha < 1f) {
                    defaultIndeterminateTrack.compositeOver(scheme.surface)
                } else {
                    defaultIndeterminateTrack
                }
            val fillToTrackRatio = contrastRatio(scheme.primary, effectiveTrack)
            assertTrue(
                "Expected circular spinner primary vs track >= 3.0:1 in $preference, got $fillToTrackRatio",
                fillToTrackRatio >= 3.0,
            )
        }
    }

    @Test
    fun alertOffsetMath_normalizesExtractsAndParsesOffsets() {
        assertEquals(listOf(0L), ReminderAlertOffsetMath.normalizeOffsets(emptyList()))
        assertEquals(listOf(0L, 900_000L, 3_600_000L), ReminderAlertOffsetMath.normalizeOffsets(listOf(3_600_000L, -5L, 0L, 900_000L, 0L)))

        val eventMillis = 1_800_000_000_000L
        val extracted =
            ReminderAlertOffsetMath.extractOffsetsFromSchedules(
                eventEpochMillis = eventMillis,
                triggerEpochMillisList = listOf(eventMillis - 86_400_000L, eventMillis - 7_200_000L),
            )
        assertEquals(listOf(7_200_000L, 86_400_000L), extracted)

        assertEquals(2_700_000L, ReminderAlertOffsetMath.parseCustomOffsetMinutes("45"))
        assertNull(ReminderAlertOffsetMath.parseCustomOffsetMinutes("0"))
        assertNull(ReminderAlertOffsetMath.parseCustomOffsetMinutes("abc"))
    }

    @Test
    fun reminderEditorBottomSheet_supportsAddingCustomAndRemovingAlertOffsets() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        var savedOffsets: List<Long> = emptyList()

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "Flight check-in",
                    initialType = ReminderType.TRAVEL,
                    initialEventEpochMillis = fixedNow + 172_800_000L,
                    initialAlertOffsetsMillis = listOf(0L),
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, offsets -> savedOffsets = offsets },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Default at-event chip is selected; tapping it when it's the only alert keeps it selected
        composeRule
            .onNodeWithTag("new_reminder_alert_offset_at_event")
            .performScrollTo()
            .assertIsSelected()
            .performClick()
        composeRule.onNodeWithTag("new_reminder_alert_offset_at_event").assertIsSelected()

        // Add 1h and 1d presets
        composeRule.onNodeWithTag("new_reminder_alert_offset_1h").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_alert_offset_1d").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_alert_offset_1h").assertIsSelected()
        composeRule.onNodeWithTag("new_reminder_alert_offset_1d").assertIsSelected()

        // Add custom 45 min offset
        composeRule.onNodeWithTag("new_reminder_alert_add_custom_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_alert_custom_minutes_input").performScrollTo().performTextInput("45")
        composeRule.onNodeWithTag("new_reminder_alert_custom_add_confirm").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_alert_custom_${45L * 60_000L}").performScrollTo().assertIsDisplayed()

        saveAllRootViewsScreenshot(File("/tmp/wave_d4_reminders_multi_alert_sheet.png"))

        // Remove the at-event offset now that other alerts exist
        composeRule.onNodeWithTag("new_reminder_alert_offset_at_event").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_reminder_alert_offset_at_event").assertIsNotSelected()

        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(45L * 60_000L, 3_600_000L, 86_400_000L),
            savedOffsets,
        )
    }

    @Test
    fun remindersViewModel_preservesAndUpdatesExtractedMultiAlertSchedulesOnEdit() =
        runBlocking {
            val viewModel = buildViewModel()
            val now = System.currentTimeMillis()
            val eventMillis = now + 172_800_000L
            val extractedId = "12345678-1111-4222-8333-444444444444"
            seedExtractedMultiAlertReminder(extractedId, eventMillis, now)

            val initialState =
                withTimeout(10_000L) {
                    viewModel.uiState.first { !it.isLoading && it.activeReminders.isNotEmpty() }
                }
            val extractedCard = initialState.activeReminders.first { it.reminderId == extractedId }
            assertEquals(listOf(7_200_000L, 86_400_000L), extractedCard.alertOffsetsMillis)

            val shiftedEvent = eventMillis + 3_600_000L
            viewModel.onEditReminder(
                reminderId = extractedId,
                title = "IndiGo 6E-204 (Terminal 2)",
                reminderType = ReminderType.TRAVEL,
                triggerEpochMillis = shiftedEvent,
            )
            val expectedPreserved = listOf(shiftedEvent - 86_400_000L, shiftedEvent - 7_200_000L)
            val preservedBundle = awaitReminderSchedules(extractedId, "IndiGo 6E-204 (Terminal 2)", expectedPreserved)
            assertEquals(expectedPreserved, preservedBundle.schedules.map { it.triggerEpochMillis }.sorted())

            viewModel.onEditReminder(
                reminderId = extractedId,
                title = "IndiGo 6E-204 (Terminal 2)",
                reminderType = ReminderType.TRAVEL,
                triggerEpochMillis = shiftedEvent,
                alertOffsetsMillis = listOf(900_000L, 7_200_000L),
            )
            val expectedUpdated = listOf(shiftedEvent - 7_200_000L, shiftedEvent - 900_000L)
            val editedBundle = awaitReminderSchedules(extractedId, "IndiGo 6E-204 (Terminal 2)", expectedUpdated)
            assertEquals(expectedUpdated, editedBundle.schedules.map { it.triggerEpochMillis }.sorted())
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun remindersViewModel_createsMultiAlertReminderWithMultipleSchedules() =
        runBlocking {
            val viewModel = buildViewModel()
            val eventMillis = System.currentTimeMillis() + 172_800_000L
            viewModel.onCreateReminder(
                title = "Pay credit card bill",
                reminderType = ReminderType.BILL,
                triggerEpochMillis = eventMillis,
                alertOffsetsMillis = listOf(0L, 3_600_000L, 86_400_000L),
            )

            val created =
                withTimeout(10_000L) {
                    database
                        .reminderScheduleDao()
                        .observeNonDismissedRemindersWithSchedules()
                        .first { list ->
                            val match = list.firstOrNull { it.reminder.title == "Pay credit card bill" }
                            match != null && match.schedules.size == 3
                        }.first { it.reminder.title == "Pay credit card bill" }
                }
            assertEquals(
                listOf(eventMillis - 86_400_000L, eventMillis - 3_600_000L, eventMillis),
                created.schedules.map { it.triggerEpochMillis }.sorted(),
            )
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun remindersViewModel_editPreservesFiredAtAndDirectBootFlagWithoutRefiring() =
        runBlocking {
            val (viewModel, _) = buildViewModelWithIndexStore()
            val notificationManager = context.getSystemService(NotificationManager::class.java)
            val shadowNotifications = Shadows.shadowOf(notificationManager)
            val now = System.currentTimeMillis()
            val eventMillis = now + 7_200_000L
            val pastTrigger = eventMillis - 86_400_000L
            val futureTrigger = eventMillis - 3_600_000L
            val originalFiredAt = pastTrigger + 5_000L
            val reminderId = "12345678-2222-4333-8444-555555555555"

            seedPartiallyFiredMultiAlertReminder(
                reminderId = reminderId,
                eventMillis = eventMillis,
                pastTrigger = pastTrigger,
                futureTrigger = futureTrigger,
                originalFiredAt = originalFiredAt,
                now = now,
            )
            notificationManager.cancelAll()

            viewModel.onEditReminder(
                reminderId = reminderId,
                title = "Flight AI-101 (Gate B4)",
                reminderType = ReminderType.TRAVEL,
                triggerEpochMillis = eventMillis,
            )

            val updatedBundle =
                awaitReminderSchedules(
                    reminderId = reminderId,
                    expectedTitle = "Flight AI-101 (Gate B4)",
                    expectedTriggers = listOf(pastTrigger, futureTrigger),
                )
            val pastSchedule = updatedBundle.schedules.first { it.triggerEpochMillis == pastTrigger }
            val futureSchedule = updatedBundle.schedules.first { it.triggerEpochMillis == futureTrigger }

            assertEquals(originalFiredAt, pastSchedule.firedAtEpochMillis)
            assertTrue("Expected firedInDirectBoot to be preserved", pastSchedule.firedInDirectBoot)
            assertNull("Expected future schedule to remain unfired", futureSchedule.firedAtEpochMillis)
            assertFalse(futureSchedule.firedInDirectBoot)
            assertTrue(
                "Editing must not re-fire already-fired schedules",
                shadowNotifications.allNotifications.isEmpty(),
            )
            viewModel.viewModelScope.cancel()
        }

    @Suppress("LongParameterList")
    private suspend fun seedPartiallyFiredMultiAlertReminder(
        reminderId: String,
        eventMillis: Long,
        pastTrigger: Long,
        futureTrigger: Long,
        originalFiredAt: Long,
        now: Long,
    ) {
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                sourceMessageId = 9002L,
                reminderType = ReminderType.TRAVEL.name,
                title = "Flight AI-101",
                eventEpochMillis = eventMillis,
                status = ReminderStatus.ACTIVE.name,
                createdAtEpochMillis = now - 90_000_000L,
                updatedAtEpochMillis = now - 90_000_000L,
            ),
        )
        database.reminderScheduleDao().upsertSchedules(
            listOf(
                ReminderScheduleEntity(
                    scheduleId = ReminderAlertOffsetMath.deterministicScheduleId(reminderId, pastTrigger),
                    reminderId = reminderId,
                    triggerEpochMillis = pastTrigger,
                    exactAlarmGranted = true,
                    firedAtEpochMillis = originalFiredAt,
                    firedInDirectBoot = true,
                    createdAtEpochMillis = now - 90_000_000L,
                    updatedAtEpochMillis = originalFiredAt,
                ),
                ReminderScheduleEntity(
                    scheduleId = ReminderAlertOffsetMath.deterministicScheduleId(reminderId, futureTrigger),
                    reminderId = reminderId,
                    triggerEpochMillis = futureTrigger,
                    exactAlarmGranted = true,
                    firedAtEpochMillis = null,
                    firedInDirectBoot = false,
                    createdAtEpochMillis = now - 90_000_000L,
                    updatedAtEpochMillis = now - 90_000_000L,
                ),
            ),
        )
    }

    @Test
    fun remindersViewModel_createWithPastOffsetAndFutureTriggerMarksPastAsFiredWithoutImmediateNotification() =
        runBlocking {
            val (viewModel, indexStore) = buildViewModelWithIndexStore()
            val notificationManager = context.getSystemService(NotificationManager::class.java)
            val shadowNotifications = Shadows.shadowOf(notificationManager)
            notificationManager.cancelAll()

            val now = System.currentTimeMillis()
            val eventMillis = now + 30L * 60_000L
            val pastTrigger = eventMillis - 60L * 60_000L

            viewModel.onCreateReminder(
                title = "Dentist checkup",
                reminderType = ReminderType.APPOINTMENT,
                triggerEpochMillis = eventMillis,
                alertOffsetsMillis = listOf(0L, 60L * 60_000L),
            )

            val created =
                withTimeout(10_000L) {
                    database
                        .reminderScheduleDao()
                        .observeNonDismissedRemindersWithSchedules()
                        .first { list ->
                            val match = list.firstOrNull { it.reminder.title == "Dentist checkup" }
                            match != null && match.schedules.size == 2
                        }.first { it.reminder.title == "Dentist checkup" }
                }
            val pastSchedule = created.schedules.first { it.triggerEpochMillis == pastTrigger }
            val futureSchedule = created.schedules.first { it.triggerEpochMillis == eventMillis }

            assertNotNull("Past offset must be marked fired on Save", pastSchedule.firedAtEpochMillis)
            assertFalse(pastSchedule.firedInDirectBoot)
            assertNull("Future trigger must remain unfired", futureSchedule.firedAtEpochMillis)
            assertTrue(
                "Creating a reminder with a past offset alongside a future trigger must not fire immediately",
                shadowNotifications.allNotifications.isEmpty(),
            )
            val armedIds = indexStore.readEntries().map { it.scheduleUuid }
            assertEquals(
                listOf(ReminderAlertOffsetMath.deterministicScheduleId(created.reminder.reminderId, eventMillis)),
                armedIds,
            )
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun remindersViewModel_singleOffsetCreateUsesDeterministicScheduleIdAndRecurrenceWithoutOrphanedAlarm() =
        runBlocking {
            val (viewModel, indexStore) = buildViewModelWithIndexStore()
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val shadowAlarmManager = Shadows.shadowOf(alarmManager)
            shadowAlarmManager.scheduledAlarms.clear()

            val eventMillis = System.currentTimeMillis() + 7_200_000L
            val offsetMillis = 900_000L
            val expectedTrigger = eventMillis - offsetMillis

            viewModel.onCreateReminder(
                title = "Weekly team standup",
                reminderType = ReminderType.CUSTOM,
                triggerEpochMillis = eventMillis,
                recurrenceRule = "FREQ=WEEKLY;INTERVAL=1",
                alertOffsetsMillis = listOf(offsetMillis),
            )

            val created =
                withTimeout(10_000L) {
                    database
                        .reminderScheduleDao()
                        .observeNonDismissedRemindersWithSchedules()
                        .first { list -> list.any { it.reminder.title == "Weekly team standup" } }
                        .first { it.reminder.title == "Weekly team standup" }
                }
            val expectedScheduleId =
                ReminderAlertOffsetMath.deterministicScheduleId(created.reminder.reminderId, expectedTrigger)

            assertEquals("FREQ=WEEKLY;INTERVAL=1", created.reminder.recurrenceRule)
            assertEquals(1, created.schedules.size)
            assertEquals(expectedScheduleId, created.schedules.first().scheduleId)
            assertEquals(expectedTrigger, created.schedules.first().triggerEpochMillis)

            val directBootIds = indexStore.readEntries().map { it.scheduleUuid }
            assertEquals(listOf(expectedScheduleId), directBootIds)

            val armedAlarmIds =
                shadowAlarmManager.scheduledAlarms
                    .mapNotNull { alarm ->
                        Shadows
                            .shadowOf(alarm.operation)
                            .savedIntent
                            ?.getStringExtra(AlarmTriggerIntentFactory.EXTRA_SCHEDULE_UUID)
                    }.distinct()
            assertEquals(listOf(expectedScheduleId), armedAlarmIds)
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun reminderEditorBottomSheet_filtersPastAlertsInPreviewAndBlocksSavingAllPastAlerts() {
        val fixedNow = Instant.parse("2026-05-15T10:00:00Z").toEpochMilli()
        val eventIn30Min = fixedNow + 30L * 60_000L
        var savedCalled = false

        composeRule.setContent {
            MySmsTheme {
                ReminderEditorBottomSheet(
                    sheetTitle = "New Reminder",
                    initialTitle = "Call bank",
                    initialType = ReminderType.CUSTOM,
                    initialEventEpochMillis = eventIn30Min,
                    initialAlertOffsetsMillis = listOf(0L),
                    nowProvider = { fixedNow },
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> savedCalled = true },
                )
            }
        }
        composeRule.waitForIdle()

        // Expand Repeat & alerts disclosure, then add 1h before offset (which falls 30 min in the past while event time is still 30 min in the future)
        composeRule.onNodeWithTag("new_reminder_repeat_alerts_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_reminder_alert_offset_1h").performScrollTo().performClick()
        composeRule.waitForIdle()

        val futureFormatted = formatReminderTriggerTimestamp(eventIn30Min)
        composeRule
            .onNodeWithTag("new_reminder_trigger_preview")
            .assertTextContains(futureFormatted, substring = true)
            .assertTextContains("1 earlier already passed", substring = true)
        composeRule.onNodeWithTag("new_reminder_save_button").assertIsEnabled()

        // Remove At-event offset so only the past 1h-before alert remains
        composeRule.onNodeWithTag("new_reminder_alert_offset_at_event").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_reminder_trigger_preview")
            .assertTextContains("All selected alert times are in the past", substring = true)
        composeRule.onNodeWithTag("new_reminder_past_time_error").assertIsDisplayed()
        composeRule.onNodeWithTag("new_reminder_save_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("new_reminder_save_button").performClick()
        composeRule.waitForIdle()
        assertFalse("Save must not invoke callback when all alert triggers are in the past", savedCalled)
    }

    private suspend fun seedExtractedMultiAlertReminder(
        extractedId: String,
        eventMillis: Long,
        now: Long,
    ) {
        val t24h = eventMillis - 86_400_000L
        val t2h = eventMillis - 7_200_000L
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = extractedId,
                sourceMessageId = 9001L,
                reminderType = ReminderType.TRAVEL.name,
                title = "IndiGo 6E-204",
                eventEpochMillis = eventMillis,
                status = ReminderStatus.ACTIVE.name,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
        )
        database.reminderScheduleDao().upsertSchedules(
            listOf(t24h, t2h).map { triggerMillis ->
                ReminderScheduleEntity(
                    scheduleId = ReminderAlertOffsetMath.deterministicScheduleId(extractedId, triggerMillis),
                    reminderId = extractedId,
                    triggerEpochMillis = triggerMillis,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            },
        )
    }

    private suspend fun awaitReminderSchedules(
        reminderId: String,
        expectedTitle: String,
        expectedTriggers: List<Long>,
    ) = withTimeout(10_000L) {
        database
            .reminderScheduleDao()
            .observeNonDismissedRemindersWithSchedules()
            .first { list ->
                val match = list.firstOrNull { it.reminder.reminderId == reminderId }
                match != null &&
                    match.reminder.title == expectedTitle &&
                    match.schedules.map { it.triggerEpochMillis }.sorted() == expectedTriggers
            }.first { it.reminder.reminderId == reminderId }
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = fg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun buildViewModel(): RemindersViewModel = buildViewModelWithIndexStore().first

    @Suppress("LongMethod")
    private fun buildViewModelWithIndexStore(): Pair<RemindersViewModel, DirectBootTriggerIndexStore> {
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
        ) to indexStore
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
