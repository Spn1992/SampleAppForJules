package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN234PlaintextExportDialogUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @Test
    fun lockedVaultDialog_disablesVaultCheckboxShowsHintAndConfirmsWithVaultFalse() {
        var confirmedFormat: PlaintextExportFormat? = null
        var confirmedIncludeVault: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = true,
                    onConfirmPlaintextExport = { format, includeVault ->
                        confirmedFormat = format
                        confirmedIncludeVault = includeVault
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX)
            .assertIsDisplayed()
            .assertIsOff()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_VAULT_LOCKED_HINT)
            .assertIsDisplayed()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(PlaintextExportFormat.TXT, confirmedFormat)
        assertEquals(false, confirmedIncludeVault)
    }

    @Test
    fun decoyOrStealthVaultDialog_hidesVaultControlsCompletelyAndConfirmsWithVaultFalse() {
        val decoyAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 1_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1357".toCharArray())
                configureDecoyVaultPin("9999".toCharArray())
                lockVaultSession()
            }
        assertEquals(
            VaultSessionMode.UNLOCKED_DECOY,
            decoyAuth.unlockVaultWithPinForMode("9999".toCharArray()),
        )

        val showVaultControls =
            decoyAuth.vaultSessionMode.value != VaultSessionMode.UNLOCKED_DECOY &&
                !decoyAuth.isHideVaultEntryPointsEnabled.value
        assertFalse(showVaultControls)

        var confirmedIncludeVault: Boolean? = null
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = showVaultControls,
                    onConfirmPlaintextExport = { _, includeVault ->
                        confirmedIncludeVault = includeVault
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_VAULT_LOCKED_HINT).assertDoesNotExist()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()
        composeRule.waitForIdle()
        assertEquals(false, confirmedIncludeVault)
    }

    @Test
    fun unlockedRealVaultDialog_enablesCheckboxAndConfirmsSelectedFormatWithVaultTrue() {
        var confirmedFormat: PlaintextExportFormat? = null
        var confirmedIncludeVault: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = true,
                    showVaultPlaintextExportOption = true,
                    onConfirmPlaintextExport = { format, includeVault ->
                        confirmedFormat = format
                        confirmedIncludeVault = includeVault
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_VAULT_LOCKED_HINT).assertDoesNotExist()
        composeRule.onNodeWithTag("export_format_xml").performClick()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX)
            .assertIsEnabled()
            .assertIsOff()
            .performClick()
            .assertIsOn()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(PlaintextExportFormat.XML, confirmedFormat)
        assertTrue(confirmedIncludeVault == true)
    }
}
