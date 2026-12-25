package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupHealthIssueKind
import com.mysmsapp.privatesms.core.model.BackupHealthLevel
import com.mysmsapp.privatesms.core.model.BackupHealthProvider
import com.mysmsapp.privatesms.core.model.BackupHealthSnapshot
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsWaveN311SystemHealthTest {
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
    fun `evaluator returns all six checks passing when device configuration is healthy`() {
        val checklist =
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

        assertEquals(6, checklist.items.size)
        assertEquals(0, checklist.warningCount)
        assertEquals(0, checklist.criticalCount)
        assertTrue(checklist.allPassing)
        assertTrue(checklist.items.all { it.severity == SystemHealthSeverity.PASS && it.remediationAction == null })
    }

    @Test
    fun `evaluator handles Android API level guards for exact alarms and notification permission`() {
        val preApi31 =
            SystemHealthEvaluator.evaluate(
                isSmsRoleHeld = true,
                isNotificationsGranted = false,
                notificationChannels = NotificationChannelStatusReader.defaultChannels(),
                batteryOptimizationStatus = BatteryOptimizationStatus.EXEMPTED,
                canScheduleExactAlarms = false,
                isContactsGranted = true,
                backupHealth = BackupHealthSnapshot(),
                sdkInt = Build.VERSION_CODES.R,
            )

        assertTrue(preApi31.isPassing(SystemHealthCheckId.EXACT_ALARMS))
        assertEquals(
            SystemHealthDetailCode.EXACT_ALARMS_NOT_RESTRICTED_PRE_S,
            preApi31.itemFor(SystemHealthCheckId.EXACT_ALARMS)?.detailCode,
        )
        assertTrue(preApi31.isPassing(SystemHealthCheckId.NOTIFICATIONS))

        val api31 =
            SystemHealthEvaluator.evaluate(
                isSmsRoleHeld = true,
                isNotificationsGranted = false,
                notificationChannels = NotificationChannelStatusReader.defaultChannels(),
                batteryOptimizationStatus = BatteryOptimizationStatus.EXEMPTED,
                canScheduleExactAlarms = false,
                isContactsGranted = true,
                backupHealth = BackupHealthSnapshot(),
                sdkInt = Build.VERSION_CODES.S,
            )

        assertFalse(api31.isPassing(SystemHealthCheckId.EXACT_ALARMS))
        assertEquals(SystemHealthSeverity.WARNING, api31.itemFor(SystemHealthCheckId.EXACT_ALARMS)?.severity)
        assertEquals(
            SystemHealthRemediationAction.REQUEST_EXACT_ALARM,
            api31.itemFor(SystemHealthCheckId.EXACT_ALARMS)?.remediationAction,
        )
        assertTrue(api31.isPassing(SystemHealthCheckId.NOTIFICATIONS))

        val api33 =
            SystemHealthEvaluator.evaluate(
                isSmsRoleHeld = true,
                isNotificationsGranted = false,
                notificationChannels = NotificationChannelStatusReader.defaultChannels(),
                batteryOptimizationStatus = BatteryOptimizationStatus.EXEMPTED,
                canScheduleExactAlarms = true,
                isContactsGranted = true,
                backupHealth = BackupHealthSnapshot(),
                sdkInt = Build.VERSION_CODES.TIRAMISU,
            )

        val notifItem = api33.itemFor(SystemHealthCheckId.NOTIFICATIONS)
        assertEquals(SystemHealthSeverity.CRITICAL, notifItem?.severity)
        assertEquals(SystemHealthDetailCode.NOTIFICATIONS_PERMISSION_DENIED, notifItem?.detailCode)
        assertEquals(SystemHealthRemediationAction.OPEN_NOTIFICATION_SETTINGS, notifItem?.remediationAction)
    }

    @Test
    fun `evaluator detects muted channels, contacts follow-up, and backup failure severities`() {
        val mutedChannels =
            listOf(
                NotificationChannelStatus(
                    channelId = NotificationChannelStatusReader.CHANNEL_PERSONAL,
                    title = "Personal Messages",
                    statusLabel = "Muted",
                    isMuted = true,
                ),
            )
        val checklist =
            SystemHealthEvaluator.evaluate(
                isSmsRoleHeld = false,
                isNotificationsGranted = true,
                notificationChannels = mutedChannels,
                batteryOptimizationStatus = BatteryOptimizationStatus.RESTRICTED,
                canScheduleExactAlarms = false,
                isContactsGranted = false,
                hasRequestedContactsPermission = true,
                backupHealth =
                    BackupHealthSnapshot(
                        level = BackupHealthLevel.CRITICAL,
                        issueKind = BackupHealthIssueKind.FOLDER_PERMISSION_EXPIRED,
                    ),
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            )

        assertEquals(6, checklist.warningCount)
        assertEquals(2, checklist.criticalCount)
        assertEquals(
            SystemHealthRemediationAction.OPEN_CHANNEL_SETTINGS,
            checklist.itemFor(SystemHealthCheckId.NOTIFICATIONS)?.remediationAction,
        )
        assertEquals(
            NotificationChannelStatusReader.CHANNEL_PERSONAL,
            checklist.itemFor(SystemHealthCheckId.NOTIFICATIONS)?.mutedChannelId,
        )
        assertEquals(
            SystemHealthRemediationAction.OPEN_CONTACTS_APP_INFO,
            checklist.itemFor(SystemHealthCheckId.CONTACTS_PERMISSION)?.remediationAction,
        )
        assertEquals(
            SystemHealthDetailCode.BACKUP_PERMISSION_EXPIRED,
            checklist.itemFor(SystemHealthCheckId.BACKUP_HEALTH)?.detailCode,
        )
    }

    @Test
    fun `viewModel refreshes all six health checks on ON_RESUME and manual refresh`() =
        runTest(testDispatcher) {
            val roleController = MutableHealthRoleController(roleHeld = false, notificationsGranted = false)
            val contactsResolver = MutableHealthContactsResolver(granted = false)
            var batteryStatus = BatteryOptimizationStatus.RESTRICTED
            var exactAlarmsAllowed = false
            var otpMuted = true
            var backupSnapshot =
                BackupHealthSnapshot(
                    level = BackupHealthLevel.WARNING,
                    issueKind = BackupHealthIssueKind.OVERDUE,
                )

            val viewModel =
                createHealthViewModel(
                    roleController = roleController,
                    contactsResolver = contactsResolver,
                    batteryChecker =
                        object : BatteryOptimizationChecker {
                            override fun checkStatus(): BatteryOptimizationStatus = batteryStatus
                        },
                    exactAlarmCapability =
                        object : ExactAlarmCapability {
                            override fun canScheduleExactAlarms(): Boolean = exactAlarmsAllowed

                            override fun createRequestExactAlarmIntent(): Intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        },
                    backupHealthProvider = BackupHealthProvider { backupSnapshot },
                    notificationChannelReader = { listOf(otpChannelStatus(muted = otpMuted)) },
                )
            advanceUntilIdle()

            assertEquals(6, viewModel.uiState.value.systemHealthChecklist.warningCount)

            // User resolves all restrictions in system settings and returns (ON_RESUME)
            roleController.roleHeld = true
            roleController.notificationsGranted = true
            contactsResolver.granted = true
            batteryStatus = BatteryOptimizationStatus.EXEMPTED
            exactAlarmsAllowed = true
            otpMuted = false
            backupSnapshot = BackupHealthSnapshot(BackupHealthLevel.HEALTHY, BackupHealthIssueKind.NONE)

            viewModel.onForegroundResume()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.systemHealthChecklist.allPassing)
            assertEquals(0, viewModel.uiState.value.systemHealthChecklist.warningCount)

            // Manual refresh picks up a newly detected regression and announces completion
            exactAlarmsAllowed = false
            viewModel.onRefreshSystemHealthClicked()
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.systemHealthChecklist.warningCount)
            assertFalse(
                viewModel.uiState.value.systemHealthChecklist
                    .isPassing(SystemHealthCheckId.EXACT_ALARMS),
            )
            assertEquals(
                "System health checks refreshed.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
        }

    @Test
    fun `viewModel emits OpenExactAlarmSettings effect and handles unavailable launch safely`() =
        runTest(testDispatcher) {
            val viewModel =
                createHealthViewModel(
                    roleController = MutableHealthRoleController(roleHeld = true, notificationsGranted = true),
                    contactsResolver = MutableHealthContactsResolver(granted = true),
                    batteryChecker =
                        object : BatteryOptimizationChecker {
                            override fun checkStatus(): BatteryOptimizationStatus = BatteryOptimizationStatus.EXEMPTED
                        },
                    exactAlarmCapability =
                        object : ExactAlarmCapability {
                            override fun canScheduleExactAlarms(): Boolean = false

                            override fun createRequestExactAlarmIntent(): Intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        },
                    backupHealthProvider =
                        BackupHealthProvider {
                            BackupHealthSnapshot(BackupHealthLevel.HEALTHY, BackupHealthIssueKind.NONE)
                        },
                )
            advanceUntilIdle()

            viewModel.onOpenExactAlarmSettingsClicked()
            assertEquals(SettingsEffect.OpenExactAlarmSettings, viewModel.effects.first())
            assertEquals(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                viewModel.buildRequestExactAlarmIntent().action,
            )
            viewModel.onExactAlarmSettingsLaunchResult(ActivityLaunchResult.Unavailable)
            assertEquals(
                "Exact alarm settings are unavailable on this device.",
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
        }

    @Test
    fun `formatSettingsDiagnosticsReport includes sanitized health statuses with zero PII`() {
        val diagnosticLogger = PrivacySafeLogger()
        diagnosticLogger.info("HealthDiag", "Blocked sender +919876543210 OTP 654321")

        val report =
            formatSettingsDiagnosticsReport(
                state =
                    SettingsUiState(
                        isSmsRoleHeld = true,
                        isNotificationsGranted = true,
                        isContactsGranted = false,
                        batteryOptimizationStatus = BatteryOptimizationStatus.RESTRICTED,
                        canScheduleExactAlarms = false,
                        backupHealth =
                            BackupHealthSnapshot(
                                level = BackupHealthLevel.CRITICAL,
                                issueKind = BackupHealthIssueKind.FOLDER_PERMISSION_EXPIRED,
                            ),
                        installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                        distributionFlavor = DistributionFlavor.OFFLINE,
                    ),
                diagnosticLogger = diagnosticLogger,
            )

        assertTrue(report.contains("System health warnings: 4"))
        assertTrue(report.contains("Health check [default_sms_role]: pass=true (PASS)"))
        assertTrue(report.contains("Health check [notifications]: pass=true (PASS)"))
        assertTrue(report.contains("Health check [battery_optimization]: pass=false (WARNING)"))
        assertTrue(report.contains("Health check [exact_alarms]: pass=false (WARNING)"))
        assertTrue(report.contains("Health check [contacts_permission]: pass=false (WARNING)"))
        assertTrue(report.contains("Health check [backup_health]: pass=false (CRITICAL)"))
        assertFalse("Phone number must never leak", report.contains("9876543210"))
        assertFalse("OTP must never leak", report.contains("654321"))
        assertFalse("Backup path must never leak", report.contains("content://"))
    }

    @Test
    fun `compose UI shows hub warning badge and wires every remediation CTA and refresh action`() {
        val clicks = RemediationClickRecorder()
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = buildAllIssuesUiState(),
                    onBackClick = {},
                    onRestoreDefaultSmsClick = { clicks.defaultSms++ },
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenAppNotificationSettings = { clicks.notifSettings++ },
                    onOpenChannelSettings = { clicks.mutedChannel = it },
                    onOpenBatteryOptimizationSettingsClick = { clicks.battery++ },
                    onOpenExactAlarmSettingsClick = { clicks.exactAlarm++ },
                    onRequestContactsPermissionClick = { clicks.contactsRequest++ },
                    onOpenBackupClick = { clicks.backup++ },
                    onRefreshSystemHealthClick = { clicks.refresh++ },
                )
            }
        }

        // Hub overview card displays compact warning count indicator
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsSystemHealthTestTags.HUB_WARNING_BADGE, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertContentDescriptionContains("6 issues", substring = true)

        // Open About & Support -> Interactive System Health checklist
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT)
        composeRule.scrollToSettingsTag(SettingsSystemHealthTestTags.CHECKLIST_SECTION).assertIsDisplayed()
        composeRule
            .scrollToSettingsTag(SettingsSystemHealthTestTags.SUMMARY_BADGE)
            .assertIsDisplayed()
            .assertTextContains("6 warnings", substring = true)

        composeRule.scrollToSettingsTag(SettingsSystemHealthTestTags.REFRESH_BUTTON).performClick()
        assertEquals(1, clicks.refresh)
        assertAllSixRemediationCtas(clicks)
    }

    private fun buildAllIssuesUiState(): SettingsUiState =
        SettingsUiState(
            isSmsRoleHeld = false,
            isNotificationsGranted = true,
            notificationChannels =
                listOf(
                    NotificationChannelStatus(
                        channelId = NotificationChannelStatusReader.CHANNEL_OTP,
                        title = "One-Time Passwords (OTP)",
                        statusLabel = "Muted",
                        isMuted = true,
                    ),
                ),
            batteryOptimizationStatus = BatteryOptimizationStatus.RESTRICTED,
            selectedOemSkin = OemSkin.SAMSUNG,
            canScheduleExactAlarms = false,
            isContactsGranted = false,
            hasRequestedContactsPermission = false,
            backupHealth =
                BackupHealthSnapshot(
                    level = BackupHealthLevel.WARNING,
                    issueKind = BackupHealthIssueKind.OVERDUE,
                ),
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            distributionFlavor = DistributionFlavor.OFFLINE,
            appVersionLabel = "2.1.0 (21)",
        )

    private fun assertAllSixRemediationCtas(clicks: RemediationClickRecorder) {
        composeRule
            .scrollToSettingsTag(SettingsSystemHealthTestTags.checkBadge(SystemHealthCheckId.DEFAULT_SMS_ROLE))
            .assertTextContains("Critical", substring = true)
        composeRule
            .scrollToSettingsTag(SettingsSystemHealthTestTags.fixButton(SystemHealthCheckId.DEFAULT_SMS_ROLE))
            .performClick()
        assertEquals(1, clicks.defaultSms)

        composeRule
            .scrollToSettingsTag(SettingsSystemHealthTestTags.fixButton(SystemHealthCheckId.NOTIFICATIONS))
            .performClick()
        assertEquals(NotificationChannelStatusReader.CHANNEL_OTP, clicks.mutedChannel)
        assertEquals(0, clicks.notifSettings)

        composeRule
            .scrollToSettingsTag(SettingsSystemHealthTestTags.fixButton(SystemHealthCheckId.BATTERY_OPTIMIZATION))
            .performClick()
        assertEquals(1, clicks.battery)

        composeRule
            .scrollToSettingsTag(SettingsSystemHealthTestTags.fixButton(SystemHealthCheckId.EXACT_ALARMS))
            .performClick()
        assertEquals(1, clicks.exactAlarm)

        composeRule
            .scrollToSettingsTag(SettingsSystemHealthTestTags.fixButton(SystemHealthCheckId.CONTACTS_PERMISSION))
            .performClick()
        assertEquals(1, clicks.contactsRequest)

        composeRule
            .scrollToSettingsTag(SettingsSystemHealthTestTags.fixButton(SystemHealthCheckId.BACKUP_HEALTH))
            .performClick()
        assertEquals(1, clicks.backup)
    }

    private class RemediationClickRecorder {
        var defaultSms = 0
        var notifSettings = 0
        var mutedChannel: String? = null
        var battery = 0
        var exactAlarm = 0
        var contactsRequest = 0
        var backup = 0
        var refresh = 0
    }

    @Test
    fun `compose UI hides hub warning badge when all six system health checks pass`() {
        val healthyState =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                notificationChannels = NotificationChannelStatusReader.defaultChannels(),
                batteryOptimizationStatus = BatteryOptimizationStatus.EXEMPTED,
                canScheduleExactAlarms = true,
                isContactsGranted = true,
                backupHealth = BackupHealthSnapshot(BackupHealthLevel.HEALTHY, BackupHealthIssueKind.NONE),
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = healthyState,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_ABOUT_SUPPORT).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsSystemHealthTestTags.HUB_WARNING_BADGE, useUnmergedTree = true)
            .assertDoesNotExist()
        assertNull(healthyState.systemHealthChecklist.items.firstOrNull { !it.isPassing })
    }

    @Suppress("LongParameterList")
    private fun createHealthViewModel(
        roleController: SmsRoleController,
        contactsResolver: ContactsResolver,
        batteryChecker: BatteryOptimizationChecker,
        exactAlarmCapability: ExactAlarmCapability,
        backupHealthProvider: BackupHealthProvider,
        notificationChannelReader: (android.content.Context) -> List<NotificationChannelStatus> =
            NotificationChannelStatusReader::readChannels,
    ): SettingsViewModel {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 4
                    },
                ioDispatcher = testDispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }

        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            contactsResolver = contactsResolver,
            batteryOptimizationChecker = batteryChecker,
            exactAlarmCapability = exactAlarmCapability,
            backupHealthProvider = backupHealthProvider,
            notificationChannelReader = notificationChannelReader,
            ioDispatcher = testDispatcher,
        )
    }

    private class MutableHealthRoleController(
        var roleHeld: Boolean,
        var notificationsGranted: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = notificationsGranted

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class MutableHealthContactsResolver(
        var granted: Boolean,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = granted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun clearCache() = Unit
    }
}

private fun otpChannelStatus(muted: Boolean): NotificationChannelStatus =
    NotificationChannelStatus(
        channelId = NotificationChannelStatusReader.CHANNEL_OTP,
        title = "One-Time Passwords (OTP)",
        statusLabel = if (muted) "Muted" else "Alerting",
        isMuted = muted,
    )
