package com.mysmsapp.privatesms.feature.backup

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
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
}
