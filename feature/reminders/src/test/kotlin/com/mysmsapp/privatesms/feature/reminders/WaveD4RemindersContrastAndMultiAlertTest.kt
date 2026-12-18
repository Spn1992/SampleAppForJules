package com.mysmsapp.privatesms.feature.reminders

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
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

        composeRule.onNodeWithTag("new_reminder_save_button").performScrollTo().performClick()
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
