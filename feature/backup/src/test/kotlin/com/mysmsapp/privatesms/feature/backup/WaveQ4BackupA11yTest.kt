package com.mysmsapp.privatesms.feature.backup

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.DriveRestorePickerBottomSheet
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ4BackupA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backupSettingsScreen_errorStatusBanner_exposesAssertiveLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            statusMessage = "Backup failed: insufficient storage",
                            statusKind = BackupStatusKind.ERROR,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("status_feedback_text")
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("status_feedback_text")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            ).assertIsDisplayed()
    }

    @Test
    fun backupSettingsScreen_recoveryAuthErrorBanner_exposesAssertiveLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(),
                    recoveryAuthError = "Authentication failed. Try again.",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("recovery_auth_error_banner")
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("recovery_auth_error_banner")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            ).assertIsDisplayed()
    }

    @Test
    fun driveRestorePickerBottomSheet_errorState_exposesAssertiveLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                DriveRestorePickerBottomSheet(
                    archives = emptyList(),
                    isLoading = false,
                    errorMessage = "Unable to list Drive backups.",
                    onDismiss = {},
                    onContinueWithArchive = {},
                    onRetry = {},
                    onRestoreLocalInstead = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("drive_restore_picker_modal")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("drive_restore_error_box")
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("drive_restore_error_box")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
            ).assertIsDisplayed()
    }

    @Test
    fun driveRestorePickerBottomSheet_emptyState_exposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                DriveRestorePickerBottomSheet(
                    archives = emptyList(),
                    isLoading = false,
                    errorMessage = null,
                    onDismiss = {},
                    onContinueWithArchive = {},
                    onRetry = {},
                    onRestoreLocalInstead = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("drive_restore_empty_box")
            .assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag("drive_restore_empty_box")) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()
    }
}
