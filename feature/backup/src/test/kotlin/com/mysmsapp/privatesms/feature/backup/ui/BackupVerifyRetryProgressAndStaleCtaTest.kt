package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunDestination
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunHistoryEntry
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupVerifyRetryProgressAndStaleCtaTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private fun sampleSafFolder(hasPermission: Boolean = true): SafFolderConfig =
        SafFolderConfig(
            treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
            displayPath = "Documents/PrivateSMSBackups",
            providerType = SafProviderType.LOCAL_STORAGE,
            hasPersistedReadWritePermission = hasPermission,
        )

    @Test
    fun canRetryFailedBackupOperation_handlesVerifyLatestBackupAndExistingOperations() {
        val activeState =
            BackupSettingsUiState(
                safFolder = sampleSafFolder(hasPermission = true),
                failedOperation = BackupRetryOperation.VerifyLatestBackup,
            )
        assertTrue(canRetryFailedBackupOperation(activeState))
        assertFalse(canRetryFailedBackupOperation(activeState.copy(isBackingUp = true)))
        assertFalse(canRetryFailedBackupOperation(activeState.copy(isVerifyingBackup = true)))
        assertFalse(canRetryFailedBackupOperation(activeState.copy(safFolder = null)))
        assertFalse(canRetryFailedBackupOperation(activeState.copy(safFolder = sampleSafFolder(hasPermission = false))))

        assertTrue(
            canRetryFailedBackupOperation(
                activeState.copy(failedOperation = BackupRetryOperation.LocalBackup),
            ),
        )
        assertTrue(
            canRetryFailedBackupOperation(
                activeState.copy(failedOperation = BackupRetryOperation.Restore),
            ),
        )
        assertTrue(
            canRetryFailedBackupOperation(
                activeState.copy(failedOperation = BackupRetryOperation.XmlImport),
            ),
        )
        assertTrue(
            canRetryFailedBackupOperation(
                activeState.copy(failedOperation = BackupRetryOperation.RequestDefaultSmsRole),
            ),
        )
        assertFalse(
            canRetryFailedBackupOperation(
                activeState.copy(
                    failedOperation = BackupRetryOperation.RequestDefaultSmsRole,
                    isImportingXml = true,
                ),
            ),
        )
        assertFalse(
            canRetryFailedBackupOperation(
                activeState.copy(
                    failedOperation = BackupRetryOperation.RequestDefaultSmsRole,
                    isRestoring = true,
                ),
            ),
        )
    }

    @Test
    fun evaluateStaleBackupAlert_missingFolderOrNotConfigured_emitsChooseFolder() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nowMs = 1_765_500_000_000L

        val overdueMissingFolder =
            evaluateStaleBackupAlert(
                safFolder = null,
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                recentRuns = emptyList(),
                nowEpochMs = nowMs,
                resources = app.resources,
            )
        assertNotNull(overdueMissingFolder)
        assertEquals(StaleBackupAlertAction.CHOOSE_FOLDER, overdueMissingFolder!!.action)
        assertEquals(app.getString(R.string.backup_stale_alert_no_folder_message), overdueMissingFolder.message)

        val failedNotConfiguredRun =
            listOf(
                BackupRunHistoryEntry(
                    timestampEpochMs = nowMs - 60_000L,
                    trigger = BackupRunTrigger.SCHEDULED,
                    destination = BackupRunDestination.SAF,
                    outcome = BackupRunOutcome.FAILED,
                    failureCategory = BackupOrchestrator.FAILURE_CATEGORY_FOLDER_NOT_CONFIGURED,
                ),
            )
        val failedNotConfiguredAlert =
            evaluateStaleBackupAlert(
                safFolder = sampleSafFolder(hasPermission = true),
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                recentRuns = failedNotConfiguredRun,
                nowEpochMs = nowMs,
                resources = app.resources,
            )
        assertNotNull(failedNotConfiguredAlert)
        assertEquals(StaleBackupAlertAction.CHOOSE_FOLDER, failedNotConfiguredAlert!!.action)
        assertTrue(failedNotConfiguredAlert.message.contains("Choose a backup folder"))

        val failedNullFolderAlert =
            evaluateStaleBackupAlert(
                safFolder = null,
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                recentRuns = failedNotConfiguredRun,
                nowEpochMs = nowMs,
                resources = app.resources,
            )
        assertNotNull(failedNullFolderAlert)
        assertEquals(StaleBackupAlertAction.CHOOSE_FOLDER, failedNullFolderAlert!!.action)
    }

    @Test
    fun evaluateStaleBackupAlert_revokedOrFailedPermission_emitsReauthorizeFolder() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nowMs = 1_765_500_000_000L

        val revokedPermissionAlert =
            evaluateStaleBackupAlert(
                safFolder = sampleSafFolder(hasPermission = false),
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                recentRuns = emptyList(),
                nowEpochMs = nowMs,
                resources = app.resources,
            )
        assertNotNull(revokedPermissionAlert)
        assertEquals(StaleBackupAlertAction.REAUTHORIZE_FOLDER, revokedPermissionAlert!!.action)

        val failedPermissionRun =
            listOf(
                BackupRunHistoryEntry(
                    timestampEpochMs = nowMs - 60_000L,
                    trigger = BackupRunTrigger.SCHEDULED,
                    destination = BackupRunDestination.SAF,
                    outcome = BackupRunOutcome.FAILED,
                    failureCategory = BackupOrchestrator.FAILURE_CATEGORY_FOLDER_PERMISSION,
                ),
            )
        val failedPermissionAlert =
            evaluateStaleBackupAlert(
                safFolder = sampleSafFolder(hasPermission = true),
                scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY),
                recentRuns = failedPermissionRun,
                nowEpochMs = nowMs,
                resources = app.resources,
            )
        assertNotNull(failedPermissionAlert)
        assertEquals(StaleBackupAlertAction.REAUTHORIZE_FOLDER, failedPermissionAlert!!.action)
    }

    @Test
    fun backupSettingsScreen_verificationError_showsRetryWhenPermittedAndHidesWhenExpired() {
        val retryInvocations = AtomicInteger(0)
        val errorState =
            BackupSettingsTestFixtures
                .previewMockupState(driveBannerAlert = null)
                .copy(
                    safFolder = sampleSafFolder(hasPermission = true),
                    statusMessage = "Latest backup could not be verified. Run a new backup to ensure your messages are protected.",
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.VerifyLatestBackup,
                )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupSettingsScreen(
                    state = errorState,
                    onRetryFailedOperation = { retryInvocations.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("status_error_retry_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, retryInvocations.get())
    }

    @Test
    fun backupSettingsScreen_verificationErrorWithExpiredPermission_hidesRetryButton() {
        val expiredErrorState =
            BackupSettingsTestFixtures
                .previewMockupState(driveBannerAlert = null)
                .copy(
                    safFolder = sampleSafFolder(hasPermission = false),
                    statusMessage = "Backup folder access expired. Choose the backup folder again to verify.",
                    statusKind = BackupStatusKind.ERROR,
                    failedOperation = BackupRetryOperation.VerifyLatestBackup,
                )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupSettingsScreen(state = expiredErrorState)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("status_error_retry_button").assertDoesNotExist()
    }

    @Test
    fun primarySafBackupCard_verifyingBackup_rendersProgressIndicatorWithVerificationSemantics() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val verifyProgressCd = app.getString(R.string.backup_verify_latest_progress_cd)
        val verifyingState =
            BackupSettingsTestFixtures
                .previewMockupState(driveBannerAlert = null)
                .copy(
                    safFolder = sampleSafFolder(hasPermission = true),
                    isBackingUp = false,
                    isVerifyingBackup = true,
                )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupSettingsScreen(state = verifyingState)
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("backup_progress_indicator")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(verifyProgressCd)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun staleBackupWarningBanner_chooseFolderAction_showsChooseFolderLabelAndStaysEnabledWhenBusy() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val chooseFolderClicks = AtomicInteger(0)
        val state =
            BackupSettingsTestFixtures
                .previewMockupState(driveBannerAlert = null)
                .copy(
                    safFolder = null,
                    isVerifyingBackup = true,
                    staleBackupAlert =
                        StaleBackupAlert(
                            title = app.getString(R.string.backup_stale_alert_overdue_title),
                            message = app.getString(R.string.backup_stale_alert_no_folder_message),
                            action = StaleBackupAlertAction.CHOOSE_FOLDER,
                            isCritical = false,
                        ),
                )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupSettingsScreen(
                    state = state,
                    onChangeSafFolder = { chooseFolderClicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("stale_backup_alert_action_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertTextEquals(app.getString(R.string.backup_choose_folder))
            .performClick()
        assertEquals(1, chooseFolderClicks.get())
    }

    @Test
    fun staleBackupWarningBanner_reauthorizeFolderAction_showsReauthorizeLabelAndStaysEnabledWhenBusy() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val reauthorizeClicks = AtomicInteger(0)
        val state =
            BackupSettingsTestFixtures
                .previewMockupState(driveBannerAlert = null)
                .copy(
                    safFolder = sampleSafFolder(hasPermission = false),
                    isBackingUp = true,
                    staleBackupAlert =
                        StaleBackupAlert(
                            title = app.getString(R.string.backup_stale_alert_permission_title),
                            message = app.getString(R.string.backup_stale_alert_permission_message),
                            action = StaleBackupAlertAction.REAUTHORIZE_FOLDER,
                            isCritical = true,
                        ),
                )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupSettingsScreen(
                    state = state,
                    onChangeSafFolder = { reauthorizeClicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("stale_backup_alert_action_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertTextEquals(app.getString(R.string.backup_stale_alert_action_reauthorize))
            .performClick()
        assertEquals(1, reauthorizeClicks.get())
    }
}
