package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupScheduleDialog
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.ui.formatBackupScheduleSummary
import com.mysmsapp.privatesms.feature.backup.ui.formatBackupScheduleTime
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BackupScheduleTimeAndDelayTest {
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
    fun computeInitialDelayMs_handlesFuturePastMidnightNoonAndDstTransitions() {
        val utc = ZoneId.of("UTC")

        // Same day future: 10:00 -> 14:30 = 4h 30m
        val morning = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, utc)
        assertEquals(
            TimeUnit.HOURS.toMillis(4) + TimeUnit.MINUTES.toMillis(30),
            BackupScheduler.computeInitialDelayMs(14, 30, morning),
        )

        // Same day past rolls to tomorrow: 10:00 -> 02:00 next day = 16h
        assertEquals(
            TimeUnit.HOURS.toMillis(16),
            BackupScheduler.computeInitialDelayMs(2, 0, morning),
        )

        // Exact current minute rolls to tomorrow: 10:00 -> 10:00 next day = 24h
        assertEquals(
            TimeUnit.HOURS.toMillis(24),
            BackupScheduler.computeInitialDelayMs(10, 0, morning),
        )

        // Midnight (00:00) and Noon (12:00) boundaries
        val lateNight = ZonedDateTime.of(2026, 5, 10, 23, 45, 0, 0, utc)
        assertEquals(
            TimeUnit.MINUTES.toMillis(15),
            BackupScheduler.computeInitialDelayMs(0, 0, lateNight),
        )
        assertEquals(
            TimeUnit.HOURS.toMillis(12) + TimeUnit.MINUTES.toMillis(15),
            BackupScheduler.computeInitialDelayMs(12, 0, lateNight),
        )

        // DST spring-forward in America/New_York (2026-03-08 02:00 jumps to 03:00):
        // 2026-03-07 03:00 EST -> 2026-03-08 02:00 resolves to 03:00 EDT = 23 hours elapsed.
        val ny = ZoneId.of("America/New_York")
        val beforeSpringForward = ZonedDateTime.of(2026, 3, 7, 3, 0, 0, 0, ny)
        assertEquals(
            TimeUnit.HOURS.toMillis(23),
            BackupScheduler.computeInitialDelayMs(2, 0, beforeSpringForward),
        )

        // DST fall-back in America/New_York (2026-11-01 02:00 repeats 01:00):
        // 2026-10-31 23:00 EDT -> 2026-11-01 03:00 EST = 5 hours elapsed (includes extra 1 AM hour).
        val beforeFallBack = ZonedDateTime.of(2026, 10, 31, 23, 0, 0, 0, ny)
        assertEquals(
            TimeUnit.HOURS.toMillis(5),
            BackupScheduler.computeInitialDelayMs(3, 0, beforeFallBack),
        )
    }

    @Test
    fun computeInitialDelayMs_rejectsInvalidHourOrMinute() {
        val now = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, ZoneId.of("UTC"))
        assertThrows(IllegalArgumentException::class.java) {
            BackupScheduler.computeInitialDelayMs(-1, 0, now)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupScheduler.computeInitialDelayMs(24, 0, now)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupScheduler.computeInitialDelayMs(12, -1, now)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupScheduler.computeInitialDelayMs(12, 60, now)
        }
    }

    @Test
    fun buildPeriodicRequest_appliesInitialDelayAndPreservesOfflineConstraints() {
        val now = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, ZoneId.of("UTC"))

        assertNull(
            BackupScheduler.buildPeriodicRequest(
                BackupScheduleConfig(frequency = ScheduleFrequency.MANUAL),
                now = now,
            ),
        )

        val request =
            BackupScheduler.buildPeriodicRequest(
                BackupScheduleConfig(
                    frequency = ScheduleFrequency.DAILY,
                    hourOfDay = 23,
                    minute = 15,
                    chargingOnly = true,
                ),
                now = now,
            )
        assertNotNull(request)
        val spec = request!!.workSpec
        assertEquals(
            TimeUnit.HOURS.toMillis(13) + TimeUnit.MINUTES.toMillis(15),
            spec.initialDelay,
        )
        assertEquals(NetworkType.NOT_REQUIRED, spec.constraints.requiredNetworkType)
        assertEquals(true, spec.constraints.requiresCharging())
    }

    @Test
    fun viewModelOnUpdateSchedule_persistsHourAndMinuteAndNotifiesScheduleApplier() =
        runTest(testDispatcher) {
            val configRepository = FakeBackupConfigRepository()
            var appliedConfig: BackupScheduleConfig? = null
            val viewModel =
                createScheduleTestViewModel(
                    configRepository = configRepository,
                    onScheduleUpdated = { appliedConfig = it },
                )
            advanceUntilIdle()

            viewModel.onUpdateSchedule(
                frequency = ScheduleFrequency.WEEKLY,
                wifiOnlyForDriveMirror = false,
                chargingOnly = true,
                hourOfDay = 22,
                minute = 45,
            )
            advanceUntilIdle()

            val persisted = configRepository.getScheduleConfig()
            assertEquals(ScheduleFrequency.WEEKLY, persisted.frequency)
            assertEquals(false, persisted.wifiOnlyForDriveMirror)
            assertEquals(true, persisted.chargingOnly)
            assertEquals(22, persisted.hourOfDay)
            assertEquals(45, persisted.minute)
            assertEquals(persisted, appliedConfig)
            assertEquals(22, viewModel.uiState.value.scheduleConfig.hourOfDay)
            assertEquals(45, viewModel.uiState.value.scheduleConfig.minute)

            assertThrows(IllegalArgumentException::class.java) {
                viewModel.onUpdateSchedule(
                    frequency = ScheduleFrequency.DAILY,
                    wifiOnlyForDriveMirror = true,
                    hourOfDay = 25,
                    minute = 0,
                )
            }
            assertThrows(IllegalArgumentException::class.java) {
                viewModel.onUpdateSchedule(
                    frequency = ScheduleFrequency.DAILY,
                    wifiOnlyForDriveMirror = true,
                    hourOfDay = 2,
                    minute = 60,
                )
            }
        }

    private fun createScheduleTestViewModel(
        configRepository: FakeBackupConfigRepository,
        onScheduleUpdated: (BackupScheduleConfig) -> Unit,
    ): BackupSettingsViewModel {
        val logger = PrivacySafeLogger()
        val driveClient = DriveSyncClientFactory.create(logger)
        val dispatcherProvider = RoundTripTestDispatcherProvider(testDispatcher)
        val storage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder("vm_sched")), logger)
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepository,
                safStorage = storage,
                driveSyncClient = driveClient,
                logger = logger,
            )
        val restoreManager =
            BackupRestoreManager(
                store = InMemorySmsRestoreStore(),
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepository,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                archiveStreamOpener = BackupArchiveStreamOpener { throw UnsupportedOperationException("unused") },
                dispatcherProvider = dispatcherProvider,
                options =
                    BackupSettingsViewModelOptions(
                        onScheduleUpdated = onScheduleUpdated,
                        isDriveSupportedOverride = true,
                        ioDispatcher = testDispatcher,
                    ),
                safStorage = storage,
                driveSyncClient = driveClient,
            ),
        )
    }

    @Test
    fun formatBackupScheduleTimeAndSummary_supports12HourAnd24HourFormats() {
        assertEquals("12:00 AM", formatBackupScheduleTime(0, 0, is24Hour = false, locale = Locale.US))
        assertEquals("00:00", formatBackupScheduleTime(0, 0, is24Hour = true, locale = Locale.US))
        assertEquals("12:30 PM", formatBackupScheduleTime(12, 30, is24Hour = false, locale = Locale.US))
        assertEquals("12:30", formatBackupScheduleTime(12, 30, is24Hour = true, locale = Locale.US))
        assertEquals("11:45 PM", formatBackupScheduleTime(23, 45, is24Hour = false, locale = Locale.US))
        assertEquals("23:45", formatBackupScheduleTime(23, 45, is24Hour = true, locale = Locale.US))

        val dailyConfig =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.DAILY,
                hourOfDay = 21,
                minute = 15,
                wifiOnlyForDriveMirror = true,
            )
        assertEquals(
            "Daily at 09:15 PM · Wi-Fi only",
            formatBackupScheduleSummary(dailyConfig, isDriveSupportedInFlavor = true, is24Hour = false, locale = Locale.US),
        )
        assertEquals(
            "Daily at 21:15 · Wi-Fi only",
            formatBackupScheduleSummary(dailyConfig, isDriveSupportedInFlavor = true, is24Hour = true, locale = Locale.US),
        )
        assertEquals(
            "Daily at 21:15",
            formatBackupScheduleSummary(dailyConfig, isDriveSupportedInFlavor = false, is24Hour = true, locale = Locale.US),
        )
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        val chargingAndWifi = dailyConfig.copy(chargingOnly = true)
        val manualConfig = chargingAndWifi.copy(frequency = ScheduleFrequency.MANUAL)
        val summarize: (BackupScheduleConfig, Boolean) -> String = { cfg, driveEnabled ->
            formatBackupScheduleSummary(cfg, true, driveEnabled, is24Hour = true, locale = Locale.US, resources = resources)
        }
        assertEquals("Daily at 21:15", summarize(dailyConfig, false))
        assertEquals("Daily at 21:15 · Charging only · Wi-Fi only", summarize(chargingAndWifi, true))
        assertEquals("Daily at 21:15 · Charging only", summarize(chargingAndWifi, false))
        assertEquals("Manual backups only", summarize(manualConfig, false))
        assertEquals("Manual backups only · Wi-Fi only", summarize(manualConfig, true))
    }

    @Test
    fun backupScheduleDialog_showsTimeRowForScheduledFrequenciesHidesForManualAndOpensTimePicker() {
        var saved: Pair<ScheduleFrequency, Pair<Boolean, Boolean>>? = null
        var savedTime: Pair<Int, Int>? = null
        val config = BackupScheduleConfig(ScheduleFrequency.DAILY, 21, 30, chargingOnly = true, wifiOnlyForDriveMirror = true)
        val chargingTag = BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH

        composeRule.setContent {
            MaterialTheme {
                BackupScheduleDialog(
                    scheduleConfig = config,
                    isDriveSupportedInFlavor = true,
                    isDriveSyncEnabled = true,
                    is24Hour = true,
                    onDismiss = {},
                    onSaveSchedule = { freq, chargingOnly, wifiOnly, hour, minute ->
                        saved = freq to (chargingOnly to wifiOnly)
                        savedTime = hour to minute
                    },
                )
            }
        }

        composeRule.onNodeWithTag("schedule_time_row").assertIsDisplayed().assertTextContains("21:30", substring = true)
        composeRule
            .onNodeWithTag(chargingTag)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOn()
        composeRule
            .onNodeWithTag("schedule_wifi_only_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOn()

        // Switching to Manual hides time row and charging toggle, while keeping Drive Wi-Fi toggle visible
        composeRule.onNodeWithTag("schedule_freq_manual").performScrollTo().performClick()
        composeRule.onNodeWithTag("schedule_time_row").assertDoesNotExist()
        composeRule.onNodeWithTag(chargingTag).assertDoesNotExist()
        composeRule.onNodeWithTag("schedule_wifi_only_switch").performScrollTo().assertIsDisplayed()

        // Switching back to Weekly restores both rows with draft charging state preserved
        composeRule.onNodeWithTag("schedule_freq_weekly").performScrollTo().performClick()
        composeRule
            .onNodeWithTag(chargingTag)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOn()
        composeRule
            .onNodeWithTag("schedule_time_row")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        // Material 3 TimePicker dialog opens and can be confirmed
        composeRule.onNodeWithTag("schedule_time_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("schedule_time_picker_confirm_btn").performClick()
        composeRule.onNodeWithTag("schedule_time_picker_dialog").assertDoesNotExist()

        // Saving persists frequency, toggles, and hour/minute
        composeRule.onNodeWithTag("schedule_save_btn").performClick()
        assertEquals(ScheduleFrequency.WEEKLY to (true to true), saved)
        assertEquals(21 to 30, savedTime)
    }

    @Test
    fun backupScheduleDialog_hidesInactiveTogglesWhenManualOrDriveDisabledAndPreservesDrafts() {
        var savedFrequency: ScheduleFrequency? = null
        var savedChargingOnly: Boolean? = null
        var savedWifiOnly: Boolean? = null

        composeRule.setContent {
            MaterialTheme {
                BackupScheduleDialog(
                    scheduleConfig =
                        BackupScheduleConfig(
                            frequency = ScheduleFrequency.MANUAL,
                            chargingOnly = true,
                            wifiOnlyForDriveMirror = true,
                        ),
                    isDriveSupportedInFlavor = true,
                    isDriveSyncEnabled = false,
                    is24Hour = true,
                    onDismiss = {},
                    onSaveSchedule = { freq, chargingOnly, wifiOnly, _, _ ->
                        savedFrequency = freq
                        savedChargingOnly = chargingOnly
                        savedWifiOnly = wifiOnly
                    },
                )
            }
        }

        composeRule.onNodeWithTag("schedule_time_row").assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.SCHEDULE_CHARGING_ONLY_SWITCH).assertDoesNotExist()
        composeRule.onNodeWithTag("schedule_wifi_only_switch").assertDoesNotExist()

        composeRule.onNodeWithTag("schedule_save_btn").performClick()
        assertEquals(ScheduleFrequency.MANUAL, savedFrequency)
        assertEquals(true, savedChargingOnly)
        assertEquals(true, savedWifiOnly)
    }
}
