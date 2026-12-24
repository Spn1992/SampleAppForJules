package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.BackupHealthIssueKind
import com.mysmsapp.privatesms.core.model.BackupHealthLevel
import com.mysmsapp.privatesms.core.model.BackupHealthSnapshot
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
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
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsSystemHealthRefreshAndBrandTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `manual system health refresh reloads muted category channels before confirmation snackbar`() =
        runTest(testDispatcher) {
            var otpMuted = true
            val viewModel =
                buildHealthViewModel(
                    ioDispatcher = testDispatcher,
                    notificationChannelReader = {
                        listOf(
                            channelStatus(
                                channelId = NotificationChannelStatusReader.CHANNEL_OTP,
                                title = "One-Time Passwords (OTP)",
                                muted = otpMuted,
                            ),
                        )
                    },
                )
            advanceUntilIdle()
            assertEquals(
                SystemHealthDetailCode.NOTIFICATIONS_CHANNELS_MUTED,
                viewModel.uiState.value.systemHealthChecklist
                    .itemFor(SystemHealthCheckId.NOTIFICATIONS)
                    ?.detailCode,
            )

            val observedStates = mutableListOf<SettingsUiState>()
            val collector = launch { viewModel.uiState.collect { observedStates += it } }
            advanceUntilIdle()
            observedStates.clear()

            otpMuted = false
            viewModel.onRefreshSystemHealthClicked()
            advanceUntilIdle()
            collector.cancel()

            val confirmationState =
                observedStates.firstOrNull {
                    it.snackbarEvent?.message == "System health checks refreshed."
                }
            assertTrue("Expected refreshed confirmation snackbar", confirmationState != null)
            assertTrue(
                "Channels must already be unmuted when confirmation is emitted",
                confirmationState!!.notificationChannels.none { it.isMuted },
            )
            assertTrue(
                confirmationState.systemHealthChecklist.isPassing(SystemHealthCheckId.NOTIFICATIONS),
            )
            assertEquals(1, observedStates.size)
        }

    @Test
    fun `foreground resume and manual refresh reload activeSims and per-SIM channels on ioDispatcher`() =
        runBlocking {
            val workerName = "health-sim-io-worker"
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, workerName) }
            val ioDispatcher = executor.asCoroutineDispatcher()
            val readerThreads = CopyOnWriteArrayList<String>()
            var activeSims = listOf(simSlot(101, 0, "Work", "Jio"))
            var sim1Muted = true

            try {
                val viewModel =
                    buildSimHealthViewModel(
                        ioDispatcher = ioDispatcher,
                        readerThreads = readerThreads,
                        activeSimsProvider = { activeSims },
                        isSim1Muted = { sim1Muted },
                    )
                viewModel.onTogglePerSimNotificationChannels(true)
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.perSimNotificationChannelsEnabled &&
                            state.systemHealthChecklist
                                .itemFor(SystemHealthCheckId.NOTIFICATIONS)
                                ?.detailCode == SystemHealthDetailCode.NOTIFICATIONS_CHANNELS_MUTED
                    }
                }
                readerThreads.clear()

                sim1Muted = false
                activeSims = listOf(simSlot(101, 0, "Work", "Jio"), simSlot(202, 1, "Home", "Airtel"))
                viewModel.onRefreshSystemHealthClicked()
                val refreshed =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { it.snackbarEvent?.message == "System health checks refreshed." }
                    }

                assertEquals(2, refreshed.activeSims.size)
                assertEquals(2, refreshed.simNotificationChannels.size)
                assertTrue(refreshed.systemHealthChecklist.isPassing(SystemHealthCheckId.NOTIFICATIONS))
                assertTrue(readerThreads.isNotEmpty() && readerThreads.all { it.startsWith(workerName) })

                sim1Muted = true
                viewModel.onForegroundResume()
                val resumed =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { !it.systemHealthChecklist.isPassing(SystemHealthCheckId.NOTIFICATIONS) }
                    }
                assertEquals(
                    SystemHealthDetailCode.NOTIFICATIONS_CHANNELS_MUTED,
                    resumed.systemHealthChecklist.itemFor(SystemHealthCheckId.NOTIFICATIONS)?.detailCode,
                )
            } finally {
                ioDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `checklist renders custom appName for default SMS pass state without hardcoded brand`() {
        val passChecklist =
            SystemHealthEvaluator.evaluate(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                notificationChannels = NotificationChannelStatusReader.defaultChannels(),
                batteryOptimizationStatus = BatteryOptimizationStatus.EXEMPTED,
                canScheduleExactAlarms = true,
                isContactsGranted = true,
                backupHealth = BackupHealthSnapshot(BackupHealthLevel.HEALTHY, BackupHealthIssueKind.NONE),
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsSystemHealthChecklistSection(
                    checklist = passChecklist,
                    appName = "VaultText",
                    selectedOemSkin = OemSkin.PIXEL,
                    onRefreshClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppNotificationSettings = {},
                    onOpenChannelSettings = {},
                    onOpenBatteryOptimizationSettingsClick = {},
                    onOpenExactAlarmSettingsClick = {},
                    onRequestContactsPermissionClick = {},
                    onOpenContactsAppInfoClick = {},
                    onOpenBackupClick = null,
                )
            }
        }

        composeRule
            .onNodeWithText("VaultText holds the default SMS role and can receive and send messages normally.")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("MySMSApp", substring = true)
            .assertDoesNotExist()
    }

    @Test
    fun `checklist renders custom appName for default SMS critical state without hardcoded brand`() {
        val criticalChecklist =
            SystemHealthEvaluator.evaluate(
                isSmsRoleHeld = false,
                isNotificationsGranted = true,
                notificationChannels = NotificationChannelStatusReader.defaultChannels(),
                batteryOptimizationStatus = BatteryOptimizationStatus.EXEMPTED,
                canScheduleExactAlarms = true,
                isContactsGranted = true,
                backupHealth = BackupHealthSnapshot(BackupHealthLevel.HEALTHY, BackupHealthIssueKind.NONE),
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsSystemHealthChecklistSection(
                    checklist = criticalChecklist,
                    appName = "VaultText",
                    selectedOemSkin = OemSkin.PIXEL,
                    onRefreshClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppNotificationSettings = {},
                    onOpenChannelSettings = {},
                    onOpenBatteryOptimizationSettingsClick = {},
                    onOpenExactAlarmSettingsClick = {},
                    onRequestContactsPermissionClick = {},
                    onOpenContactsAppInfoClick = {},
                    onOpenBackupClick = null,
                )
            }
        }

        composeRule
            .onNodeWithText(
                "VaultText is not your default SMS app. Incoming texts and sending are paused until restored.",
            ).assertIsDisplayed()
        composeRule
            .onNodeWithText("MySMSApp", substring = true)
            .assertDoesNotExist()
    }
}

private fun simSlot(
    subscriptionId: Int,
    slotIndex: Int,
    displayName: String,
    carrierName: String,
): ActiveSimSlot =
    ActiveSimSlot(
        subscriptionId = subscriptionId,
        simSlotIndex = slotIndex,
        displayName = displayName,
        carrierName = carrierName,
    )

private fun buildSimHealthViewModel(
    ioDispatcher: CoroutineDispatcher,
    readerThreads: CopyOnWriteArrayList<String>,
    activeSimsProvider: () -> List<ActiveSimSlot>,
    isSim1Muted: () -> Boolean,
): SettingsViewModel =
    buildHealthViewModel(
        ioDispatcher = ioDispatcher,
        activeSimProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> {
                    readerThreads += Thread.currentThread().name
                    return activeSimsProvider()
                }

                override fun getDefaultSmsSubscriptionId(): Int = activeSimsProvider().firstOrNull()?.subscriptionId ?: -1
            },
        notificationChannelReader = {
            readerThreads += Thread.currentThread().name
            NotificationChannelStatusReader.defaultChannels()
        },
        simNotificationChannelReader = { _, sims ->
            readerThreads += Thread.currentThread().name
            sims.map { sim ->
                channelStatus(
                    channelId = NotificationChannelRouter.simSlotChannelId(sim.slotNumber)!!,
                    title = "SIM ${sim.slotNumber} (${sim.carrierName})",
                    muted = sim.slotNumber == 1 && isSim1Muted(),
                )
            }
        },
    )

private fun channelStatus(
    channelId: String,
    title: String,
    muted: Boolean,
): NotificationChannelStatus =
    NotificationChannelStatus(
        channelId = channelId,
        title = title,
        statusLabel = if (muted) "Muted" else "Alerting",
        isMuted = muted,
    )

private fun buildHealthViewModel(
    ioDispatcher: CoroutineDispatcher,
    activeSimProvider: ActiveSimProvider? = null,
    notificationChannelReader: (Context) -> List<NotificationChannelStatus> =
        NotificationChannelStatusReader::readChannels,
    simNotificationChannelReader: (Context, List<ActiveSimSlot>) -> List<NotificationChannelStatus> =
        NotificationChannelStatusReader::readSimSlotChannels,
): SettingsViewModel {
    val roleController =
        object : SmsRoleController {
            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

            override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        }
    val onboardingStore =
        object : OnboardingStateStore {
            override val completionState: StateFlow<OnboardingCompletionState> =
                MutableStateFlow(OnboardingCompletionState.Completed)

            override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

            override suspend fun markOnboardingCompleted() = Unit

            override suspend fun resetOnboarding() = Unit
        }
    val sorter =
        DefaultBackgroundInboxSorter(
            onboardingStateStore = onboardingStore,
            smsRoleController = roleController,
            accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
            inboxCounter =
                object : TelephonyInboxCounter {
                    override suspend fun countInboxMessagesReadOnly(): Int = 0
                },
            ioDispatcher = ioDispatcher,
        )
    val detector =
        object : InstallSourceDetector {
            override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

            override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
        }
    return SettingsViewModel(
        context = ApplicationProvider.getApplicationContext(),
        installSourceDetector = detector,
        smsRoleController = roleController,
        backgroundInboxSorter = sorter,
        activeSimProvider = activeSimProvider,
        batteryOptimizationChecker =
            object : BatteryOptimizationChecker {
                override fun checkStatus(): BatteryOptimizationStatus = BatteryOptimizationStatus.EXEMPTED
            },
        exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            },
        backupHealthProvider = {
            BackupHealthSnapshot(BackupHealthLevel.HEALTHY, BackupHealthIssueKind.NONE)
        },
        notificationChannelReader = notificationChannelReader,
        simNotificationChannelReader = simNotificationChannelReader,
        ioDispatcher = ioDispatcher,
    )
}
