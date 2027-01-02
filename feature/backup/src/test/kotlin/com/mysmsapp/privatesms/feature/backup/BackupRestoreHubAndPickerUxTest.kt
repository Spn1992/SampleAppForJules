package com.mysmsapp.privatesms.feature.backup

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.ui.ActiveRestoreSource
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.DriveRestorePickerBottomSheet
import com.mysmsapp.privatesms.feature.backup.ui.SafRestorePickerBottomSheet
import com.mysmsapp.privatesms.feature.backup.ui.formatRestoreProgressLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupRestoreHubAndPickerUxTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hubPlacesPrimaryBackupCardAboveSingleButtonRestoreCard_andChooserGatesDriveByFlavor() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            isDriveSupportedInFlavor = false,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val primaryTop = composeRule.onNodeWithTag("primary_saf_card").getUnclippedBoundsInRoot().top
        val restoreTop = composeRule.onNodeWithTag(BackupHubTestTags.RESTORE_CARD).getUnclippedBoundsInRoot().top
        assertTrue("Primary backup card must appear above restore card", primaryTop < restoreTop)

        composeRule
            .onNodeWithTag("restore_backup_btn")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("restore_psmsbak_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("restore_saf_folder_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("restore_drive_btn").assertDoesNotExist()

        composeRule.onNodeWithTag("restore_backup_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_source_chooser_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_psmsbak_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("restore_saf_folder_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("restore_drive_btn").assertDoesNotExist()
    }

    @Test
    fun activeBackupAndRestoreProgressLabels_usePoliteLiveRegion_andDoNotMislabelSource() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsTestFixtures.previewMockupState().copy(
                            isBackingUp = true,
                            backupProgressLabel = "Encrypting and saving backup…",
                            isRestoring = true,
                            activeRestoreSource = ActiveRestoreSource.GOOGLE_DRIVE,
                            restoreProgressLabel = "Downloading from Google Drive…",
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backup_progress_indicator").assertIsDisplayed()
        composeRule
            .onNodeWithTag("backup_progress_stage_label")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("Encrypting and saving backup", substring = true)

        composeRule.onNodeWithTag("restore_progress_indicator").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("restore_progress_stage_label")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("Downloading from Google Drive", substring = true)

        // Verify helper never mislabels Drive or SAF folder restore as file restore
        val folderLabel = formatRestoreProgressLabel(ActiveRestoreSource.SAF_FOLDER, isApplyingRestore = true, resources = null)
        val driveLabel = formatRestoreProgressLabel(ActiveRestoreSource.GOOGLE_DRIVE, isApplyingRestore = false, resources = null)
        val fileLabel = formatRestoreProgressLabel(ActiveRestoreSource.FILE, isApplyingRestore = true, resources = null)
        assertTrue(folderLabel.contains("folder", ignoreCase = true))
        assertFalse(folderLabel.contains("file", ignoreCase = true))
        assertTrue(driveLabel.contains("Google Drive", ignoreCase = true))
        assertFalse(driveLabel.contains("file", ignoreCase = true))
        assertTrue(fileLabel.contains("file", ignoreCase = true))
    }

    @Test
    fun safRestorePicker_pinsContinueButtonAt200PercentFontScaleWithTenArchives() {
        val archives =
            (1..10).map { index ->
                SafArchiveEntry(
                    name = "sms-backup-202612${index.toString().padStart(2, '0')}-020000.psmsbak",
                    uriString = "content://saf/archive-$index",
                    sizeBytes = 1_048_576L * index,
                    lastModifiedEpochMs = 1_764_928_800_000L - index * 86_400_000L,
                )
            }

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                MySmsTheme {
                    SafRestorePickerBottomSheet(
                        archives = archives,
                        isLoading = false,
                        errorMessage = null,
                        onDismiss = {},
                        onContinueWithArchive = {},
                        onRetry = {},
                        onChooseAnotherFolder = {},
                        onDeleteArchive = {},
                        onViewArchive = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("saf_restore_continue_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("saf_restore_choose_other_folder_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun driveRestorePicker_pinsContinueButtonWithTenArchives_andOverflowMenuOffersViewAndDelete() {
        val archives =
            (1..10).map { index ->
                DriveRemoteArchive(
                    fileId = "drive-$index",
                    name = "sms-backup-202612${index.toString().padStart(2, '0')}.psmsbak",
                    sizeBytes = 2_097_152L * index,
                    createdTimeEpochMs = 1_797_724_800_000L - index * 86_400_000L,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )
            }
        var viewedId: String? = null
        var deletedId: String? = null

        composeRule.setContent {
            MySmsTheme {
                DriveRestorePickerBottomSheet(
                    archives = archives,
                    isLoading = false,
                    errorMessage = null,
                    onDismiss = {},
                    onContinueWithArchive = {},
                    onRetry = {},
                    onRestoreLocalInstead = {},
                    onDeleteArchive = { deletedId = it.fileId },
                    onViewArchive = { viewedId = it.fileId },
                )
            }
        }
        composeRule.waitForIdle()

        // Pinned footer visible even with 10 archives
        composeRule.onNodeWithTag("drive_restore_continue_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        // Neutral 48dp overflow menu exposes View backup and Delete backup
        composeRule
            .onNodeWithTag("drive_archive_overflow_btn_drive-1")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("drive_archive_view_btn_drive-1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("drive-1", viewedId)

        // Delete goes through DestructiveActionConfirmDialog
        composeRule.onNodeWithTag("drive_archive_overflow_btn_drive-2").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("drive_archive_delete_btn_drive-2").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("drive_delete_single_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("drive_delete_single_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals("drive-2", deletedId)

        // Primary row shows date/size + Latest badge and monospace filename
        composeRule.onNodeWithText("Latest").assertIsDisplayed()
        composeRule.onNodeWithText("sms-backup-20261201.psmsbak").assertIsDisplayed()
    }
}
