package com.mysmsapp.privatesms.feature.backup

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestoreUnlock
import com.mysmsapp.privatesms.feature.backup.ui.isBackupStatusError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupSettingsSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun driveScopeRadioRows_exposeRadioButtonRoleAndSelectedStateInsideSelectableGroup() {
        val state =
            BackupSettingsUiState(
                isDriveSupportedInFlavor = true,
                driveStatus =
                    DriveSyncStatus(
                        enabled = true,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()

        val selectableGroups =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
                ).fetchSemanticsNodes()
        assertTrue("Drive scope options must be wrapped in a SelectableGroup", selectableGroups.isNotEmpty())

        composeRule
            .onNodeWithTag("radio_drive_file_visible")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("radio_drive_appdata_hidden")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
    }

    @Test
    fun restoreUnlockModeToggle_exposesTabRoleAndSelectedStateInsideSelectableGroup() {
        val state =
            BackupSettingsUiState(
                isDriveSupportedInFlavor = false,
                pendingRestoreUnlock = PendingRestoreUnlock(displayName = "messages-2026.psmsbak"),
            )

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        val selectableGroups =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
                ).fetchSemanticsNodes()
        assertTrue("Unlock mode toggle must expose a SelectableGroup", selectableGroups.isNotEmpty())

        composeRule
            .onNodeWithTag("unlock_mode_passphrase")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
        composeRule
            .onNodeWithTag("unlock_mode_recovery_key")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsNotSelected()

        composeRule.onNodeWithTag("unlock_mode_recovery_key").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("unlock_mode_recovery_key").assertIsSelected()
        composeRule.onNodeWithTag("unlock_mode_passphrase").assertIsNotSelected()
    }

    @Test
    fun restoreUnlockCredentialInput_exposesPasswordContentTypeOnlyInPassphraseMode() {
        val state =
            BackupSettingsUiState(
                isDriveSupportedInFlavor = false,
                pendingRestoreUnlock = PendingRestoreUnlock(displayName = "messages-2026.psmsbak"),
            )

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("unlock_credential_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))

        composeRule.onNodeWithTag("unlock_mode_recovery_key").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("unlock_credential_input")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentType))

        composeRule.onNodeWithTag("unlock_mode_passphrase").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("unlock_credential_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))
    }

    @Test
    fun setBackupPassphraseDialog_exposesNewPasswordContentTypeOnBothFields() {
        val state =
            BackupSettingsUiState(
                showPassphraseDialog = true,
            )

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_passphrase_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.NewPassword))
        composeRule
            .onNodeWithTag("confirm_passphrase_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.NewPassword))
    }

    @Test
    fun restoreUnlockBottomSheet_dismissesOnSystemBackOnlyWhenNotRestoring() {
        val dispatcherOwner = TestBackDispatcherOwner()
        var dismissCount = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides dispatcherOwner) {
                MySmsTheme {
                    BackupSettingsScreen(
                        state =
                            BackupSettingsUiState(
                                isRestoring = false,
                                pendingRestoreUnlock = PendingRestoreUnlock(displayName = "archive.psmsbak"),
                            ),
                        onDismissRestoreUnlock = { dismissCount++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnUiThread {
            dispatcherOwner.dispatchBack()
        }
        composeRule.waitForIdle()
        assertEquals(1, dismissCount)
    }

    @Test
    fun restoreUnlockBottomSheet_ignoresSystemBackWhileRestoring() {
        val dispatcherOwner = TestBackDispatcherOwner()
        var dismissCount = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides dispatcherOwner) {
                MySmsTheme {
                    BackupSettingsScreen(
                        state =
                            BackupSettingsUiState(
                                isRestoring = true,
                                pendingRestoreUnlock = PendingRestoreUnlock(displayName = "archive.psmsbak"),
                            ),
                        onDismissRestoreUnlock = { dismissCount++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnUiThread {
            dispatcherOwner.dispatchBack()
        }
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
    }

    @Test
    fun backupErrorStatus_classifiedAsErrorAndDisplayedProminentlyAtTop() {
        val errorState =
            BackupSettingsUiState(
                statusMessage = "Backup failed: storage full",
                statusKind = BackupStatusKind.ERROR,
            )
        val okState =
            BackupSettingsUiState(
                statusMessage = "Encrypted backup complete (24 messages)",
                statusKind = BackupStatusKind.SUCCESS,
            )

        assertTrue(isBackupStatusError(errorState))
        assertFalse(isBackupStatusError(okState))

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = errorState)
            }
        }
        composeRule.waitForIdle()

        // Error banner is visible near the top of the screen without scrolling
        composeRule.onNodeWithTag("status_feedback_text").assertIsDisplayed()
    }

    @Test
    fun backupRetentionDialog_exposesHeadingSemanticsOnBothSubsectionHeaders() {
        val state =
            BackupSettingsUiState(
                showRetentionDialog = true,
            )

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Keep by backup count")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("Keep by age (days)")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    private class TestBackDispatcherOwner : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = NavigationEventDispatcher()
        private val navigationEventInput =
            DirectNavigationEventInput().also { navigationEventDispatcher.addInput(it) }

        fun dispatchBack() {
            navigationEventInput.backCompleted()
        }
    }
}
