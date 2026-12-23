package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.R
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupDialogFieldErrorSemanticsTest {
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

    @Test
    fun restoreUnlockCredentialInput_exposesErrorSemanticsAndPoliteLiveRegion_andClearsWhenValid() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val helperText = app.getString(R.string.backup_unlock_helper_text)
        var unlockError by mutableStateOf<String?>("Incorrect passphrase or recovery key")

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            pendingRestoreUnlock =
                                PendingRestoreUnlock(
                                    displayName = "backup_20260403.psmsbak",
                                    errorMessage = unlockError,
                                ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("unlock_credential_input")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Error,
                    "Incorrect passphrase or recovery key",
                ),
            )
        composeRule
            .onNodeWithTag("unlock_error_text", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("unlock_visibility_toggle").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        unlockError = null
        composeRule.waitForIdle()

        val clearedSemantics = composeRule.onNodeWithTag("unlock_credential_input").fetchSemanticsNode().config
        assertNull(clearedSemantics.getOrElseNullable(SemanticsProperties.Error) { null })
        composeRule.onNodeWithTag("unlock_error_text", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText(helperText).assertIsDisplayed()

        // Switch to recovery key mode and verify toggle is hidden and input remains usable
        composeRule.onNodeWithTag("unlock_mode_recovery_key").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_visibility_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("unlock_credential_input").performTextInput("K7M9-P4Q2")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("K7M9-P4Q2").assertIsDisplayed()
    }

    @Test
    fun setBackupPassphraseDialog_newPassphraseErrorAndStrengthLiveRegion() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shortError =
            app.getString(R.string.backup_passphrase_error_short, BackupSettingsViewModel.MIN_PASSPHRASE_LENGTH)

        openSetBackupPassphraseDialog()

        assertNoFieldError("new_passphrase_input")
        assertNoFieldError("confirm_passphrase_input")
        composeRule
            .onNodeWithTag("passphrase_strength_label", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag("new_passphrase_input").performTextInput("short")
        composeRule.onNodeWithTag("save_passphrase_btn").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("new_passphrase_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, shortError))
        assertNoFieldError("confirm_passphrase_input")
        composeRule
            .onNodeWithTag("passphrase_error_text", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("passphrase_strength_label", useUnmergedTree = true).assertDoesNotExist()

        composeRule.onNodeWithTag("new_passphrase_input").performTextInput("Pass!2026")
        composeRule.waitForIdle()

        assertNoFieldError("new_passphrase_input")
        composeRule
            .onNodeWithTag("passphrase_strength_label", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun setBackupPassphraseDialog_confirmPassphraseMismatchErrorSemantics() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val mismatchError = app.getString(R.string.backup_passphrase_error_mismatch)

        openSetBackupPassphraseDialog()

        composeRule.onNodeWithTag("new_passphrase_input").performTextInput("StrongPass!2026")
        composeRule.onNodeWithTag("confirm_passphrase_input").performTextInput("Different!2026")
        composeRule.onNodeWithTag("save_passphrase_btn").performClick()
        composeRule.waitForIdle()

        assertNoFieldError("new_passphrase_input")
        composeRule
            .onNodeWithTag("confirm_passphrase_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, mismatchError))
        composeRule
            .onNodeWithTag("passphrase_error_text", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("passphrase_strength_label", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag("confirm_passphrase_input").performTextInput("x")
        composeRule.waitForIdle()

        assertNoFieldError("confirm_passphrase_input")
        composeRule.onNodeWithTag("passphrase_error_text", useUnmergedTree = true).assertDoesNotExist()
    }

    private fun openSetBackupPassphraseDialog() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPassphraseDialog = true),
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertNoFieldError(tag: String) {
        val config = composeRule.onNodeWithTag(tag).fetchSemanticsNode().config
        assertNull(config.getOrElseNullable(SemanticsProperties.Error) { null })
    }
}
