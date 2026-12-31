package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupScheduleDialog
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.formatBackupScheduleSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WeeklyScheduleWeekdaySelectorTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            beforeResetMain = { testDispatcher.scheduler.advanceUntilIdle() },
        )
    }

    @Test
    fun legacyJsonWithoutDayOfWeek_deserializesToSundayDefault() {
        val legacyJson =
            """{"frequency":"WEEKLY","wifiOnlyForDriveMirror":true,"chargingOnly":false,"hourOfDay":3,"minute":15}"""
        val decoded = Json.decodeFromString<BackupScheduleConfig>(legacyJson)
        assertEquals(ScheduleFrequency.WEEKLY, decoded.frequency)
        assertEquals(BackupScheduleConfig.DEFAULT_WEEKLY_DAY_OF_WEEK, decoded.dayOfWeek)
        assertEquals(7, decoded.dayOfWeek)

        val wednesday = BackupScheduleConfig(frequency = ScheduleFrequency.WEEKLY, dayOfWeek = 3, hourOfDay = 4, minute = 0)
        val roundTripped = Json.decodeFromString<BackupScheduleConfig>(Json.encodeToString(wednesday))
        assertEquals(3, roundTripped.dayOfWeek)
    }

    @Test
    fun computeInitialDelayMs_weeklyTargetDay_handlesSameDayCrossWeekAndDst() {
        val utc = ZoneId.of("UTC")
        // 2026-05-10 is Sunday
        val sundayMorning = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, utc)

        // Same day future: Sunday 10:00 -> Sunday 15:00 = 5h
        assertEquals(
            TimeUnit.HOURS.toMillis(5),
            BackupScheduler.computeInitialDelayMs(15, 0, sundayMorning, DayOfWeek.SUNDAY),
        )

        // Same day past: Sunday 10:00 -> next Sunday 09:00 = 6d 23h
        assertEquals(
            TimeUnit.DAYS.toMillis(6) + TimeUnit.HOURS.toMillis(23),
            BackupScheduler.computeInitialDelayMs(9, 0, sundayMorning, DayOfWeek.SUNDAY),
        )

        // Exact current minute rolls +7 days
        assertEquals(
            TimeUnit.DAYS.toMillis(7),
            BackupScheduler.computeInitialDelayMs(10, 0, sundayMorning, DayOfWeek.SUNDAY),
        )

        // Cross-week target: Sunday 10:00 -> Wednesday 02:30 = 2d 16h 30m
        assertEquals(
            TimeUnit.DAYS.toMillis(2) + TimeUnit.HOURS.toMillis(16) + TimeUnit.MINUTES.toMillis(30),
            BackupScheduler.computeInitialDelayMs(2, 30, sundayMorning, DayOfWeek.WEDNESDAY),
        )

        // DST spring-forward in America/New_York (2026-03-08 02:00 jumps to 03:00):
        // 2026-03-02 Monday 03:00 EST -> 2026-03-09 Monday 03:00 EDT = 7 days - 1 hour = 167 hours
        val ny = ZoneId.of("America/New_York")
        val mondayBeforeDst = ZonedDateTime.of(2026, 3, 2, 3, 0, 0, 0, ny)
        assertEquals(
            TimeUnit.HOURS.toMillis(167),
            BackupScheduler.computeInitialDelayMs(3, 0, mondayBeforeDst, DayOfWeek.MONDAY),
        )
    }

    @Test
    fun buildPeriodicRequest_weeklyAlignsInitialDelayToConfiguredWeekday() {
        val utc = ZoneId.of("UTC")
        // 2026-05-10 is Sunday 10:00 UTC -> Tuesday (2) at 04:00 = 1d 18h
        val now = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, utc)
        val request =
            BackupScheduler.buildPeriodicRequest(
                BackupScheduleConfig(
                    frequency = ScheduleFrequency.WEEKLY,
                    dayOfWeek = DayOfWeek.TUESDAY.value,
                    hourOfDay = 4,
                    minute = 0,
                ),
                now = now,
            )
        assertNotNull(request)
        assertEquals(
            TimeUnit.DAYS.toMillis(1) + TimeUnit.HOURS.toMillis(18),
            request!!.workSpec.initialDelay,
        )
    }

    @Test
    fun formatSummary_andLocalizedSummary_includeWeeklyWeekday() {
        val config =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.WEEKLY,
                dayOfWeek = DayOfWeek.WEDNESDAY.value,
                hourOfDay = 3,
                minute = 0,
            )
        assertTrue(config.formatSummary().startsWith("Weekly on Wednesday at 03:00"))

        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        val localized =
            formatBackupScheduleSummary(
                config = config,
                isDriveSupportedInFlavor = false,
                is24Hour = true,
                locale = Locale.US,
                resources = resources,
            )
        assertTrue("Expected localized Wednesday summary, got: $localized", localized.startsWith("Weekly on Wednesday at "))
    }

    @Test
    fun viewModelOnUpdateSchedule_persistsDayOfWeekAndRejectsInvalidValues() =
        runTest(testDispatcher) {
            val configRepository = FakeBackupConfigRepository()
            val backupDir = tempFolder.newFolder("weekly_vm_test")
            val logger = PrivacySafeLogger()
            val orchestrator =
                BackupOrchestrator(
                    safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(backupDir), logger),
                    driveSyncClient = DriveSyncClientFactory.create(logger),
                    configRepository = configRepository,
                    logger = logger,
                )
            val viewModel =
                BackupSettingsViewModel(
                    orchestrator = orchestrator,
                    restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                    configRepository = configRepository,
                    options =
                        BackupSettingsViewModelOptions(
                            ioDispatcher = testDispatcher,
                        ),
                )
            advanceUntilIdle()

            viewModel.onUpdateSchedule(
                frequency = ScheduleFrequency.WEEKLY,
                wifiOnlyForDriveMirror = true,
                chargingOnly = false,
                hourOfDay = 21,
                minute = 15,
                dayOfWeek = DayOfWeek.FRIDAY.value,
            )
            advanceUntilIdle()

            assertEquals(DayOfWeek.FRIDAY.value, configRepository.getScheduleConfig().dayOfWeek)
            assertEquals(DayOfWeek.FRIDAY.value, viewModel.uiState.value.scheduleConfig.dayOfWeek)

            assertThrows(IllegalArgumentException::class.java) {
                viewModel.onUpdateSchedule(
                    frequency = ScheduleFrequency.WEEKLY,
                    wifiOnlyForDriveMirror = true,
                    dayOfWeek = 0,
                )
            }
            assertThrows(IllegalArgumentException::class.java) {
                viewModel.onUpdateSchedule(
                    frequency = ScheduleFrequency.WEEKLY,
                    wifiOnlyForDriveMirror = true,
                    dayOfWeek = 8,
                )
            }
        }

    @Test
    fun backupScheduleDialog_showsWeekdaySelectorOnlyForWeeklyAndSavesSelection() {
        var savedDayOfWeek: Int? = null
        composeRule.setContent {
            MaterialTheme {
                BackupScheduleDialog(
                    scheduleConfig =
                        BackupScheduleConfig(
                            frequency = ScheduleFrequency.DAILY,
                            dayOfWeek = DayOfWeek.SUNDAY.value,
                            hourOfDay = 2,
                            minute = 0,
                        ),
                    isDriveSupportedInFlavor = false,
                    is24Hour = true,
                    onSaveSchedule = { _, _, _, _, _ -> },
                    onSaveScheduleDraft = { draft -> savedDayOfWeek = draft.dayOfWeek },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Hidden when DAILY
        composeRule.onNodeWithTag("schedule_weekday_selector").assertDoesNotExist()

        // Switch to WEEKLY -> selector appears
        composeRule.onNodeWithTag("schedule_freq_weekly").performScrollTo().performClick()
        composeRule.onNodeWithTag("schedule_weekday_selector").performScrollTo().assertIsDisplayed()

        // Select Thursday and save
        composeRule.onNodeWithTag("schedule_weekday_thursday").performScrollTo().performClick()
        composeRule.onNodeWithTag("schedule_save_btn").performClick()

        assertEquals(DayOfWeek.THURSDAY.value, savedDayOfWeek)
    }
}
