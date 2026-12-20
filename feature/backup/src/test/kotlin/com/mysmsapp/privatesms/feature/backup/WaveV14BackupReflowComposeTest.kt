package com.mysmsapp.privatesms.feature.backup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.ui.BackupRestoreArchiveRow
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestoreUnlock
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
class WaveV14BackupReflowComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun safCardAndLongPath_reflowWithoutHorizontalOverflowAt200PercentFontScale() {
        val state =
            BackupSettingsUiState(
                isDriveSupportedInFlavor = false,
                safFolder =
                    SafFolderConfig(
                        treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FPrivateSMS%2FBackups",
                        displayPath = "Documents/PrivateSMS/LongNestedFolderName/EncryptedBackups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    BackupSettingsScreen(state = state)
                }
            }
        }
        composeRule.waitForIdle()

        val activeBadgeBounds = composeRule.onNodeWithTag("saf_active_badge").assertIsDisplayed().getUnclippedBoundsInRoot()
        val pathBounds = composeRule.onNodeWithTag("saf_folder_path_text").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "SAF active badge must stay within 320dp viewport width, right=${activeBadgeBounds.right}",
            activeBadgeBounds.right <= 321.dp,
        )
        assertTrue(
            "SAF folder path must stay within 320dp viewport width, right=${pathBounds.right}",
            pathBounds.right <= 321.dp,
        )
    }

    @Test
    fun restoreUnlockModeToggle_stacksVerticallyAt200PercentFontScaleOnNarrowScreen() {
        val state =
            BackupSettingsUiState(
                isDriveSupportedInFlavor = false,
                pendingRestoreUnlock =
                    PendingRestoreUnlock(
                        displayName = "privatesms-encrypted-backup-archive-2026-12-19.psmsbak",
                        archiveSizeBytes = 24_576_000L,
                    ),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    BackupSettingsScreen(state = state)
                }
            }
        }
        composeRule.waitForIdle()

        val passphraseBounds =
            composeRule.onNodeWithTag("unlock_mode_passphrase").assertIsDisplayed().getUnclippedBoundsInRoot()
        val recoveryBounds =
            composeRule.onNodeWithTag("unlock_mode_recovery_key").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Unlock mode toggle must stack vertically at 200% font scale (passphrase.bottom=${passphraseBounds.bottom}, recovery.top=${recoveryBounds.top})",
            recoveryBounds.top >= passphraseBounds.bottom - 1.dp,
        )
        assertTrue(
            "Passphrase button must fit inside 320dp viewport, right=${passphraseBounds.right}",
            passphraseBounds.right <= 321.dp,
        )
        assertTrue(
            "Recovery Key button must fit inside 320dp viewport, right=${recoveryBounds.right}",
            recoveryBounds.right <= 321.dp,
        )
    }

    @Test
    fun scheduleDialog_timeRowWrapsCleanlyAt200PercentFontScale() {
        val state =
            BackupSettingsUiState(
                isDriveSupportedInFlavor = false,
                showScheduleDialog = true,
                scheduleConfig =
                    BackupScheduleConfig(
                        frequency = ScheduleFrequency.DAILY,
                        hourOfDay = 2,
                        minute = 30,
                        chargingOnly = true,
                    ),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    BackupSettingsScreen(state = state)
                }
            }
        }
        composeRule.waitForIdle()

        val timeRowBounds =
            composeRule.onNodeWithTag("schedule_time_row").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Schedule time row must fit within 320dp viewport, right=${timeRowBounds.right}",
            timeRowBounds.right <= 321.dp,
        )
    }

    @Test
    fun restoreArchiveRow_rendersLongArchiveNameAndMetadataWithoutOverflowAt200PercentFontScale() {
        val archiveName = "privatesms-full-encrypted-archive-2026-12-19-device-a.psmsbak"
        val metadata = "128.4 MB · Dec 19, 2026 at 11:45 PM · Verified"

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        BackupRestoreArchiveRow(
                            archiveName = archiveName,
                            metadata = metadata,
                            isLatest = true,
                            selected = true,
                            rowTestTag = "wave_v14_archive_row",
                            onClick = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val nameBounds = composeRule.onNodeWithText(archiveName).assertIsDisplayed().getUnclippedBoundsInRoot()
        val metadataBounds = composeRule.onNodeWithText(metadata).assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Archive name must fit within 320dp width, right=${nameBounds.right}",
            nameBounds.right <= 321.dp,
        )
        assertTrue(
            "Archive metadata must fit within 320dp width, right=${metadataBounds.right}",
            metadataBounds.right <= 321.dp,
        )
    }
}
