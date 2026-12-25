package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.DriveTokenHealthState
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.feature.backup.drive.DriveBannerAlert
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupProgressAndDismissableBannersTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun configuredSafState(): SafFolderConfig =
        SafFolderConfig(
            treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
            displayPath = "Backups",
            providerType = SafProviderType.LOCAL_STORAGE,
            hasPersistedReadWritePermission = true,
        )

    @Test
    fun primarySafBackupCard_showsAccessibleProgressIndicator_whileBackingUp() {
        var uiState by mutableStateOf(
            BackupSettingsUiState(
                safFolder = configuredSafState(),
                isBackingUp = false,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = uiState)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backup_progress_indicator").assertDoesNotExist()

        uiState = uiState.copy(isBackingUp = true)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("backup_progress_indicator")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.backup_now_progress_cd))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("backup_now_btn").assertIsNotEnabled()
    }

    @Test
    fun optionalDriveSyncCard_disablesToggleAndReconnectAndShowsProgress_whileAuthorizingDrive() {
        var toggleCalls = 0
        var reconnectCalls = 0

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            isDriveSupportedInFlavor = true,
                            driveStatus =
                                DriveSyncStatus(
                                    enabled = true,
                                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                ),
                            isAuthorizingDrive = true,
                            driveBannerAlert =
                                DriveBannerAlert(
                                    healthState = DriveTokenHealthState.AUTH_ERROR,
                                    message = "Google Drive authorization expired.",
                                ),
                        ),
                    onToggleDriveSync = { toggleCalls++ },
                    onReconnectDriveOAuth = { reconnectCalls++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("drive_auth_progress_indicator")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.backup_drive_authorizing_progress_cd))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("drive_sync_switch")
            .assertIsNotEnabled()
            .performClick()
        composeRule
            .onNodeWithTag("drive_reconnect_btn")
            .performScrollTo()
            .assertIsNotEnabled()
            .performClick()

        assertEquals(0, toggleCalls)
        assertEquals(0, reconnectCalls)
    }

    @Test
    fun driveOAuthWarningBanner_scopesLiveRegionToMessageAndKeepsReconnectButtonSeparate() {
        var reconnectCalls = 0
        val warningMessage = "Google Drive authorization expired."

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            isDriveSupportedInFlavor = true,
                            driveStatus =
                                DriveSyncStatus(
                                    enabled = true,
                                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                ),
                            isAuthorizingDrive = false,
                            driveBannerAlert =
                                DriveBannerAlert(
                                    healthState = DriveTokenHealthState.AUTH_ERROR,
                                    message = warningMessage,
                                ),
                        ),
                    onReconnectDriveOAuth = { reconnectCalls++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("drive_oauth_warning_banner")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText(warningMessage)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("drive_reconnect_btn")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals(1, reconnectCalls)
    }

    @Test
    fun importAndPlaintextExportCard_showsAccessibleProgressIndicators_whileActive() {
        var uiState by mutableStateOf(
            BackupSettingsUiState(
                isImportingXml = true,
                xmlImportProgressLabel = "Importing 25 messages…",
                isExportingPlaintext = false,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = uiState)
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.IMPORT_XML_PROGRESS_INDICATOR)
            .assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.backup_importing_xml_progress_cd))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_PROGRESS_INDICATOR)
            .assertDoesNotExist()

        uiState =
            uiState.copy(
                isImportingXml = false,
                xmlImportProgressLabel = null,
                isExportingPlaintext = true,
                plaintextExportProgressLabel = "Exporting 100 messages…",
            )
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.IMPORT_XML_PROGRESS_INDICATOR)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_PROGRESS_INDICATOR)
            .assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.backup_exporting_plaintext_progress_cd))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun deleteAllCloudBackups_showsAccessibleProgressIndicator_whileDeleting() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            isDriveSupportedInFlavor = true,
                            driveStatus =
                                DriveSyncStatus(
                                    enabled = true,
                                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                                ),
                            isDeletingDriveBackups = true,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN)
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag("delete_cloud_backups_progress_indicator")
            .performScrollTo()
            .assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.backup_deleting_all_cloud_progress_cd))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun statusBanner_allowsDismissingAllStatusKinds_andKeepsRetryErrorOnly() {
        var uiState by mutableStateOf(
            BackupSettingsUiState(
                safFolder = configuredSafState(),
                statusMessage = "Info notice",
                statusKind = BackupStatusKind.INFO,
            ),
        )
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = uiState,
                    onDismissStatusMessage = {
                        dismissClicks++
                        uiState = uiState.copy(statusMessage = null)
                    },
                )
            }
        }

        val cases =
            listOf(
                BackupStatusKind.INFO to false,
                BackupStatusKind.SUCCESS to false,
                BackupStatusKind.CONTENT_UPDATED to false,
                BackupStatusKind.ERROR to true,
            )

        cases.forEachIndexed { index, (kind, expectRetry) ->
            uiState =
                uiState.copy(
                    statusMessage = "Status message for ${kind.name}",
                    statusKind = kind,
                )
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("status_feedback_text").assertIsDisplayed()
            if (expectRetry) {
                composeRule.onNodeWithTag("status_error_retry_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            } else {
                composeRule.onNodeWithTag("status_error_retry_button").assertDoesNotExist()
            }

            composeRule
                .onNodeWithTag("status_error_dismiss_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()

            assertEquals(index + 1, dismissClicks)
            composeRule.onNodeWithTag("status_feedback_text").assertDoesNotExist()
        }
    }

    @Test
    fun recoveryAuthErrorBanner_allowsDismissing_bothWithoutAndWithVaultPinSetupAction() {
        var recoveryError by mutableStateOf<String?>("Biometric authentication cancelled.")
        var offerPinSetup by mutableStateOf(false)
        var dismissClicks = 0

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(),
                    recoveryAuthError = recoveryError,
                    onSetupVaultPinForRecovery = if (offerPinSetup) ({}) else null,
                    onDismissRecoveryAuthError = {
                        dismissClicks++
                        recoveryError = null
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Case 1: onSetupVaultPinForRecovery is null
        composeRule.onNodeWithTag("recovery_auth_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("backup_setup_vault_pin_btn").assertDoesNotExist()
        composeRule
            .onNodeWithTag("recovery_auth_error_dismiss_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissClicks)
        composeRule.onNodeWithTag("recovery_auth_error_banner").assertDoesNotExist()

        // Case 2: onSetupVaultPinForRecovery is non-null
        offerPinSetup = true
        recoveryError = "Set up a Vault PIN to verify backup recovery actions."
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recovery_auth_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("backup_setup_vault_pin_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("recovery_auth_error_dismiss_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, dismissClicks)
        composeRule.onNodeWithTag("recovery_auth_error_banner").assertDoesNotExist()
    }
}
