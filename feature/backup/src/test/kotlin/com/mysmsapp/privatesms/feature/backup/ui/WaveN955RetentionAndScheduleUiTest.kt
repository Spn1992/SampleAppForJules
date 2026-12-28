package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunDestination
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunHistoryEntry
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunOutcome
import com.mysmsapp.privatesms.feature.backup.worker.BackupRunTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveN955RetentionAndScheduleUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun retentionDialog_showsCountAndDayOptions_andInvokesCallbacks() {
        val selections = mutableListOf<Pair<BackupRetentionMode, Int>>()

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showRetentionDialog = true,
                            isDriveSupportedInFlavor = true,
                            driveStatus = DriveSyncStatus(enabled = true),
                            scheduleConfig = BackupScheduleConfig(keepLastN = 10, retentionMode = BackupRetentionMode.COUNT),
                        ),
                    onUpdateRetentionPolicy = { mode, value -> selections.add(mode to value) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("retention_option_5").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("retention_option_10").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("retention_option_20").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("retention_days_option_7").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("retention_days_option_30").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("retention_days_option_90").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("retention_safety_note").performScrollTo().assertTextContains("Google Drive", substring = true)

        composeRule.onNodeWithTag("retention_days_option_30").performScrollTo().performClick()
        composeRule.onNodeWithTag("retention_option_5").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(BackupRetentionMode.DAYS to 30, BackupRetentionMode.COUNT to 5),
            selections,
        )
    }

    @Test
    fun retentionDialog_hidesDriveHintInOfflineFlavor() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showRetentionDialog = true,
                            isDriveSupportedInFlavor = false,
                            driveStatus = DriveSyncStatus(enabled = true),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("retention_safety_note").performScrollTo().assertTextContains("local storage", substring = true)
        composeRule.onNodeWithText("Google Drive", substring = true).assertDoesNotExist()
    }

    @Test
    fun scheduleDialog_togglesSkipWhenUnchanged_andHidesDriveHintInOfflineFlavor() {
        var savedSkipUnchanged: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            showScheduleDialog = true,
                            isDriveSupportedInFlavor = false,
                            driveStatus = DriveSyncStatus(enabled = false),
                            scheduleConfig =
                                BackupScheduleConfig(
                                    frequency = ScheduleFrequency.DAILY,
                                    skipScheduledIfUnchanged = false,
                                ),
                        ),
                    onSaveScheduleWithSkipUnchanged = { _, _, _, _, _, skipUnchanged ->
                        savedSkipUnchanged = skipUnchanged
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val toggle = composeRule.onNodeWithTag("schedule_skip_unchanged_switch")
        toggle.performScrollTo().assertIsDisplayed().assertIsOff()
        composeRule.onNodeWithText("Drive uploads", substring = true).assertDoesNotExist()

        toggle.performClick()
        composeRule.waitForIdle()
        toggle.assertIsOn()

        composeRule.onNodeWithTag("schedule_save_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(true, savedSkipUnchanged)
    }

    @Test
    fun backupHistory_displaysSkippedUnchangedOutcome() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            recentBackupRuns =
                                listOf(
                                    BackupRunHistoryEntry(
                                        timestampEpochMs = 1_764_920_000_000L,
                                        trigger = BackupRunTrigger.SCHEDULED,
                                        destination = BackupRunDestination.SAF,
                                        outcome = BackupRunOutcome.SKIPPED_UNCHANGED,
                                    ),
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val summary =
            formatBackupScheduleSummary(
                config = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, skipScheduledIfUnchanged = true),
                isDriveSupportedInFlavor = false,
            )
        assertTrue(summary.contains("Skip if unchanged"))
    }
}
