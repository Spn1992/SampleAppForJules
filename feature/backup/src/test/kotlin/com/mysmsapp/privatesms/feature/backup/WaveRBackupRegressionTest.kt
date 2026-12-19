package com.mysmsapp.privatesms.feature.backup

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestoreUnlock
import com.mysmsapp.privatesms.feature.backup.ui.formatDriveArchiveMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveRBackupRegressionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backupSettingsScreen_errorBanner_exposesRetryAndDismissRecoveryActions() {
        var retryClicks = 0
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            safFolder =
                                SafFolderConfig(
                                    treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
                                    displayPath = "Backups",
                                    providerType = SafProviderType.LOCAL_STORAGE,
                                    hasPersistedReadWritePermission = true,
                                ),
                            statusMessage = "Backup failed: insufficient storage",
                            statusKind = BackupStatusKind.ERROR,
                        ),
                    onBackUpNow = { retryClicks++ },
                    onDismissStatusMessage = { dismissClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("status_error_retry_button")
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithTag("status_error_dismiss_button")
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, retryClicks)
        assertEquals(1, dismissClicks)
    }

    @Test
    fun restoreUnlockDialog_savedKeyRow_exposesSingleToggleableCheckboxSemantics() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            pendingRestoreUnlock =
                                PendingRestoreUnlock(
                                    driveFileId = "file-1",
                                    driveScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                    displayName = "backup.psmsbak",
                                    archiveSizeBytes = 1024L,
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("unlock_use_device_key_checkbox")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()

        composeRule
            .onNodeWithTag("unlock_use_device_key_checkbox")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun formatDriveArchiveMetadata_respectsExplicitLocale() {
        val archive =
            DriveRemoteArchive(
                fileId = "file-locale",
                name = "backup.psmsbak",
                sizeBytes = 1_536L * 1024L,
                createdTimeEpochMs = Instant.parse("2026-03-05T07:09:00Z").toEpochMilli(),
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
            )

        val us = formatDriveArchiveMetadata(archive, zoneId = ZoneId.of("UTC"), locale = Locale.US)
        val de = formatDriveArchiveMetadata(archive, zoneId = ZoneId.of("UTC"), locale = Locale.GERMANY)

        assertNotEquals(us, de)
    }
}
