package com.mysmsapp.privatesms.feature.backup

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.CredentialVerificationStatus
import com.mysmsapp.privatesms.feature.backup.ui.RestoreUnlockMode
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class BackupCredentialVerificationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun verifyPassphrase_matchesAndMismatches_andZeroizesInputArray() {
        val repo = FakeBackupConfigRepository(passphrase = "correct-horse-battery-staple".toCharArray())
        val viewModel = createViewModel(repo)

        viewModel.onOpenCredentialVerifyDialog(RestoreUnlockMode.PASSPHRASE)
        assertTrue(viewModel.uiState.value.showCredentialVerifyDialog)

        val validInput = "correct-horse-battery-staple".toCharArray()
        viewModel.onVerifyBackupCredential(BackupUnlockCredential.Passphrase(validInput))

        assertTrue("Submitted CharArray must be zeroized", validInput.all { it == '\u0000' })
        assertEquals(CredentialVerificationStatus.MATCHED, viewModel.uiState.value.credentialVerifyStatus)
        assertFalse(viewModel.uiState.value.isVerifyingCredential)
        assertNull(viewModel.uiState.value.credentialVerifyError)

        val wrongInput = "wrong-passphrase-123".toCharArray()
        viewModel.onVerifyBackupCredential(BackupUnlockCredential.Passphrase(wrongInput))

        assertTrue("Wrong CharArray must be zeroized", wrongInput.all { it == '\u0000' })
        assertEquals(CredentialVerificationStatus.MISMATCHED, viewModel.uiState.value.credentialVerifyStatus)
        assertTrue(viewModel.uiState.value.showCredentialVerifyDialog)
    }

    @Test
    fun verifyRecoveryKey_acceptsCrockfordNormalization_andRejectsMalformedInputSafely() {
        val generated = RecoveryKey.generate()
        val repo = FakeBackupConfigRepository(recoveryKey = generated.printableCode)
        val viewModel = createViewModel(repo)

        viewModel.onOpenCredentialVerifyDialog(RestoreUnlockMode.RECOVERY_KEY)

        // Lowercase with spaces and Crockford aliases (0->o, 1->l/i)
        val normalizedVariant =
            generated.printableCode
                .lowercase()
                .replace("-", " ")
                .replace('0', 'o')
                .replace('1', 'l')
        viewModel.onVerifyBackupCredential(BackupUnlockCredential.RecoveryKey(normalizedVariant))

        assertEquals(CredentialVerificationStatus.MATCHED, viewModel.uiState.value.credentialVerifyStatus)
        assertNull(viewModel.uiState.value.credentialVerifyError)

        // Malformed key must not crash and must return clear format error
        viewModel.onVerifyBackupCredential(BackupUnlockCredential.RecoveryKey("NOT-A-VALID-KEY-$$$"))

        assertEquals(CredentialVerificationStatus.IDLE, viewModel.uiState.value.credentialVerifyStatus)
        assertNotNull(viewModel.uiState.value.credentialVerifyError)
        assertTrue(viewModel.uiState.value.showCredentialVerifyDialog)
    }

    @Test
    fun onRevokeBackupAuthState_clearsCredentialVerificationDialogState() {
        val repo = FakeBackupConfigRepository(passphrase = "secret-passphrase-42".toCharArray())
        val viewModel = createViewModel(repo)

        viewModel.onOpenCredentialVerifyDialog(RestoreUnlockMode.PASSPHRASE)
        viewModel.onVerifyBackupCredential(BackupUnlockCredential.Passphrase("secret-passphrase-42".toCharArray()))
        assertTrue(viewModel.uiState.value.showCredentialVerifyDialog)
        assertEquals(CredentialVerificationStatus.MATCHED, viewModel.uiState.value.credentialVerifyStatus)

        viewModel.onRevokeBackupAuthState()

        assertFalse(viewModel.uiState.value.showCredentialVerifyDialog)
        assertEquals(CredentialVerificationStatus.IDLE, viewModel.uiState.value.credentialVerifyStatus)
        assertNull(viewModel.uiState.value.credentialVerifyError)
    }

    @Test
    fun securityRecoverySubScreen_verifyRowOpensSecureSheet_andDisplaysPoliteFeedback() {
        val repo = FakeBackupConfigRepository(passphrase = "my-strong-passphrase".toCharArray())
        val viewModel = createViewModel(repo)

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onOpenCredentialVerifyDialog = viewModel::onOpenCredentialVerifyDialog,
                    onDismissCredentialVerifyDialog = viewModel::onDismissCredentialVerifyDialog,
                    onClearCredentialVerifyFeedback = viewModel::onClearCredentialVerifyFeedback,
                    onVerifyBackupCredential = viewModel::onVerifyBackupCredential,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("verify_credentials_row")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("verify_credential_sheet").assertIsDisplayed()
        composeRule.runOnIdle {
            val flags = composeRule.activity.window.attributes.flags
            assertTrue(
                "FLAG_SECURE must be active while VerifyBackupCredentialSheet is open",
                (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
            )
        }

        composeRule.onNodeWithTag("verify_credential_input").performTextInput("my-strong-passphrase")
        composeRule.onNodeWithTag("verify_credential_submit_btn").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("verify_credential_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("Passphrase matches", substring = true)
    }

    @Test
    fun printableRecoveryKeyDialog_confirmKeyClearsDisplayedKeyAndOpensRecoveryVerification() {
        val generated = RecoveryKey.generate()
        val repo = FakeBackupConfigRepository(recoveryKey = generated.printableCode)
        val viewModel = createViewModel(repo)

        viewModel.onRecoveryKeyAuthenticated()
        assertTrue(
            viewModel.uiState.value.printableRecoveryKey
                .isNotEmpty(),
        )
        assertTrue(viewModel.uiState.value.showRecoveryKeyDialog)

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                BackupSettingsScreen(
                    state = state,
                    onDismissRecoveryKeyDialog = viewModel::onDismissRecoveryKeyDialog,
                    onOpenCredentialVerifyDialog = viewModel::onOpenCredentialVerifyDialog,
                    onDismissCredentialVerifyDialog = viewModel::onDismissCredentialVerifyDialog,
                    onClearCredentialVerifyFeedback = viewModel::onClearCredentialVerifyFeedback,
                    onVerifyBackupCredential = viewModel::onVerifyBackupCredential,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("confirm_recovery_key_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(
            "Displayed recovery key must be cleared before verifying",
            viewModel.uiState.value.printableRecoveryKey
                .isEmpty(),
        )
        assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
        assertTrue(viewModel.uiState.value.showCredentialVerifyDialog)
        assertEquals(RestoreUnlockMode.RECOVERY_KEY, viewModel.uiState.value.credentialVerifyInitialMode)
        composeRule.onNodeWithTag("verify_credential_sheet").assertIsDisplayed()
    }

    private fun createViewModel(repo: FakeBackupConfigRepository): BackupSettingsViewModel {
        val safDir = tempFolder.newFolder("verify_cred_${System.nanoTime()}")
        val logger = PrivacySafeLogger()
        return BackupSettingsViewModel(
            configRepository = repo,
            orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(safDir), logger),
                    driveSyncClient = DriveSyncClientFactory.create(logger),
                    logger = logger,
                    argon2Config = Argon2idConfig(iterations = 1, memoryKiB = 1024, parallelism = 1),
                ),
            restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
            options =
                BackupSettingsViewModelOptions(
                    isDriveSupportedOverride = true,
                    ioDispatcher = Dispatchers.Unconfined,
                ),
        )
    }
}
