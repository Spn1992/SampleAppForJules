package com.mysmsapp.privatesms.feature.backup

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.OAuthPublishingMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupRecoveryKeySecurityTest {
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

    @get:Rule(order = 2)
    val tempFolder = TemporaryFolder()

    @Test
    fun recoveryKeyRequiresAuth_activatesFlagSecure_andClearsOnDismissAndBackgroundStop() {
        val safDir = tempFolder.newFolder("recovery_sec_saf")
        val syncthingUri = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups"
        val safGateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(syncthingUri)
            }
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = syncthingUri,
                        displayPath = "Documents/SMSBackups",
                        providerType = SafProviderType.SYNCTHING,
                        hasPersistedReadWritePermission = true,
                    ),
                driveSyncStatus =
                    DriveSyncStatus(
                        enabled = false,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        publishingMode = OAuthPublishingMode.TESTING,
                    ),
            )
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(safGateway, logger),
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config =
                            Argon2idConfig(
                                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                                iterations = Argon2idConfig.MIN_ITERATIONS,
                                parallelism = 1,
                            ),
                    ),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options =
                    com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
            )

        // Printable recovery key must NEVER be eagerly loaded in ViewModel UI state
        assertEquals("", viewModel.uiState.value.printableRecoveryKey)
        assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)

        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("4829".toCharArray())
                lockSession()
            }
        var nextBiometricResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Cancelled
        val fakeBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    onResult(nextBiometricResult)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = authSession,
                    biometricAuthenticator = fakeBiometric,
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Cancelled biometric does not open dialog or load recovery key (falls back to PIN sheet which can be dismissed)
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
        assertEquals("", viewModel.uiState.value.printableRecoveryKey)
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
        assertEquals("", viewModel.uiState.value.printableRecoveryKey)

        // 2. Biometric unavailable falls back to SharedVaultPinSheet; valid PIN reveals recovery key with FLAG_SECURE
        nextBiometricResult = VaultBiometricAuthResult.Unavailable
        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        listOf('4', '8', '2', '9').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            viewModel.uiState.value.showRecoveryKeyDialog
        }
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.printableRecoveryKey
                .isNotEmpty(),
        )
        assertFalse(authSession.isUnlocked.value)
        assertFalse(authSession.isAppUnlocked.value)
        composeRule.onNodeWithTag("recovery_key_value").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // 3. Dismissing dialog clears recovery key from UI state
        composeRule.onNodeWithText("Done").performClick()
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
        assertEquals("", viewModel.uiState.value.printableRecoveryKey)
        assertEquals(0, composeRule.onAllNodesWithTag("recovery_key_value").fetchSemanticsNodes().size)

        // 4. Biometric success opens dialog again without unlocking Private Vault, then ON_STOP clears key and closes dialog
        nextBiometricResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.showRecoveryKeyDialog)
        assertTrue(
            viewModel.uiState.value.printableRecoveryKey
                .isNotEmpty(),
        )
        assertFalse(authSession.isUnlocked.value)
        assertFalse(authSession.isAppUnlocked.value)

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
        assertEquals("", viewModel.uiState.value.printableRecoveryKey)
    }

    @Test
    fun recoveryKey_surfacesVisibleErrorBannerWhenNoPinConfiguredAndBiometricsUnavailable() {
        val safDir = tempFolder.newFolder("recovery_err_saf")
        val syncthingUri = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups"
        val safGateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(syncthingUri)
            }
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = syncthingUri,
                        displayPath = "Documents/SMSBackups",
                        providerType = SafProviderType.SYNCTHING,
                        hasPersistedReadWritePermission = true,
                    ),
                driveSyncStatus =
                    DriveSyncStatus(
                        enabled = false,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        publishingMode = OAuthPublishingMode.TESTING,
                    ),
            )
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = repo,
                        safStorage = SafBackupStorage(safGateway, logger),
                        driveSyncClient = DriveSyncClientFactory.create(logger),
                        logger = logger,
                        argon2Config =
                            Argon2idConfig(
                                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                                iterations = Argon2idConfig.MIN_ITERATIONS,
                                parallelism = 1,
                            ),
                    ),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options =
                    com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
            )
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val unavailableBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.NONE_ENROLLED

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    onResult(VaultBiometricAuthResult.Unavailable)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = authSession,
                    biometricAuthenticator = unavailableBiometric,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertFalse(viewModel.uiState.value.showRecoveryKeyDialog)
        composeRule.onNodeWithTag("recovery_auth_error_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("backup_setup_vault_pin_btn").performScrollTo().assertIsDisplayed()
    }

    private fun createRecoveryTestViewModel(dirName: String): BackupSettingsViewModel {
        val safDir = tempFolder.newFolder(dirName)
        val syncthingUri = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups"
        val safGateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(syncthingUri)
            }
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = syncthingUri,
                        displayPath = "Documents/SMSBackups",
                        providerType = SafProviderType.SYNCTHING,
                        hasPersistedReadWritePermission = true,
                    ),
                driveSyncStatus =
                    DriveSyncStatus(
                        enabled = false,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        publishingMode = OAuthPublishingMode.TESTING,
                    ),
            )
        return BackupSettingsViewModel(
            configRepository = repo,
            orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = SafBackupStorage(safGateway, logger),
                    driveSyncClient = DriveSyncClientFactory.create(logger),
                    logger = logger,
                    argon2Config =
                        Argon2idConfig(
                            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                            iterations = Argon2idConfig.MIN_ITERATIONS,
                            parallelism = 1,
                        ),
                ),
            restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
            options =
                com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions(
                    isDriveSupportedOverride = true,
                    ioDispatcher = Dispatchers.Unconfined,
                ),
        )
    }

    @Test
    fun recoveryKey_allowsInlineVaultPinBootstrapWhenBiometricsUnavailable() {
        val viewModel = createRecoveryTestViewModel("recovery_bootstrap_saf")
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val unavailableBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.NONE_ENROLLED

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    onResult(VaultBiometricAuthResult.Unavailable)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = authSession,
                    biometricAuthenticator = unavailableBiometric,
                    hasExistingProtectedVaultItems = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("backup_setup_vault_pin_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_no_screen_lock_notice").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)

        repeat(2) {
            listOf('3', '5', '7', '9').forEach { digit ->
                composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
            }
            composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
            composeRule.waitForIdle()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            authSession.isPinConfigured.value && viewModel.uiState.value.showRecoveryKeyDialog
        }
        composeRule.waitForIdle()

        assertTrue(authSession.isPinConfigured.value)
        assertTrue(viewModel.uiState.value.showRecoveryKeyDialog)
        assertTrue(
            viewModel.uiState.value.printableRecoveryKey
                .isNotEmpty(),
        )
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
    }

    @Test
    fun recoveryKey_reactsToAuthStateHydrationAndAppLockEnabledStateFlows() {
        val viewModel = createRecoveryTestViewModel("recovery_reactivity_saf")
        val hydrationDispatcher = StandardTestDispatcher()
        val authSession =
            VaultAuthSessionManager(
                pbkdf2Iterations = 10_000,
                ioDispatcher = hydrationDispatcher,
            )
        val unavailableBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.NONE_ENROLLED

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    onResult(VaultBiometricAuthResult.Unavailable)
                }
            }

        assertFalse(authSession.isAuthStateHydrated.value)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = authSession,
                    biometricAuthenticator = unavailableBiometric,
                    hasExistingProtectedVaultItems = false,
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Before hydration completes, initial PIN bootstrap must fail closed (button hidden)
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_auth_error_banner").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("backup_setup_vault_pin_btn").fetchSemanticsNodes().size)

        // 2. Once hydration finishes, BackupSettingsRoute recomposes and offers initial PIN bootstrap
        hydrationDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            authSession.isAuthStateHydrated.value
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("backup_setup_vault_pin_btn").performScrollTo().assertIsDisplayed()

        // 3. When whole-app lock is enabled, BackupSettingsRoute recomposes and revokes initial PIN bootstrap
        authSession.setAppLockEnabled(true)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.onAllNodesWithTag("backup_setup_vault_pin_btn").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("backup_setup_vault_pin_btn").fetchSemanticsNodes().size)
    }

    @Test
    fun viewModel_rejectsUnauthenticatedSavedKeyRestoreAndPassphraseChange_andZeroizesPassphrase() {
        val env = BackupAuthTestFixtures.createEnv(tempFolder.newFolder("vm_defense_saf"))
        val archiveUri = BackupAuthTestFixtures.createEncryptedArchiveUri(env)
        val authSession = BackupAuthTestFixtures.lockedAuthSessionWithPin("4829")
        assertFalse(authSession.isUnlocked.value)

        env.viewModel.onRestoreArchiveUriSelected(archiveUri, "canary.psmsbak")
        env.viewModel.onUnlockWithSavedDeviceKey()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(runBlocking { env.restoreStore.currentMessages() }.isEmpty())
        assertEquals(
            BackupSettingsViewModel.AUTH_REQUIRED_SAVED_KEY_ERROR,
            env.viewModel.uiState.value.pendingRestoreUnlock
                ?.errorMessage,
        )

        env.viewModel.onOpenPassphraseDialog(true)
        assertFalse(env.viewModel.uiState.value.showPassphraseDialog)

        val candidate = "new-passphrase-5678".toCharArray()
        env.viewModel.onSaveBackupPassphrase(candidate)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(candidate.all { it == '\u0000' })
        assertEquals("test-passphrase-123", String(env.repo.getPassphraseChars()))
        assertEquals(
            BackupSettingsViewModel.AUTH_REQUIRED_PASSPHRASE_ERROR,
            env.viewModel.uiState.value.passphraseError,
        )
    }

    @Test
    fun passphraseChange_requiresAuth_blocksOnCancelOrFail_andAllowsPinOrBiometric() {
        val env = BackupAuthTestFixtures.createEnv(tempFolder.newFolder("passphrase_gate_saf"))
        val authSession = BackupAuthTestFixtures.lockedAuthSessionWithPin("4829")
        val biometric = BackupAuthTestFixtures.MutableBiometricAuthenticator(VaultBiometricAuthResult.Cancelled)
        composeRule.setContent {
            MySmsTheme { BackupSettingsRoute(env.viewModel, authSessionManager = authSession, biometricAuthenticator = biometric) }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("set_passphrase_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(env.viewModel.uiState.value.showPassphraseDialog)
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()

        biometric.nextResult = VaultBiometricAuthResult.Failed(errorCode = 7, message = "Mismatch")
        composeRule.onNodeWithTag("set_passphrase_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        BackupAuthTestFixtures.enterPinAndSubmit(composeRule, "4829")
        composeRule.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            env.viewModel.uiState.value.showPassphraseDialog
        }
        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithTag("new_passphrase_input").performTextInput("UpdatedPass!2026")
        composeRule.onNodeWithTag("confirm_passphrase_input").performTextInput("UpdatedPass!2026")
        composeRule.onNodeWithTag("save_passphrase_btn").performClick()
        composeRule.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !env.viewModel.uiState.value.showPassphraseDialog
        }
        assertEquals("UpdatedPass!2026", String(env.repo.getPassphraseChars()))

        biometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("set_passphrase_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(env.viewModel.uiState.value.showPassphraseDialog)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.waitForIdle()
        assertFalse(env.viewModel.uiState.value.showPassphraseDialog)
        val afterStop = "blocked-after-stop".toCharArray()
        env.viewModel.onSaveBackupPassphrase(afterStop)
        assertTrue(afterStop.all { it == '\u0000' })
        assertEquals("UpdatedPass!2026", String(env.repo.getPassphraseChars()))
    }

    @Test
    fun savedKeyRestore_requiresAuth_blocksOnCancelOrFail_andAllowsPinBiometricOrManualRestore() {
        val env = BackupAuthTestFixtures.createEnv(tempFolder.newFolder("saved_key_gate_saf"))
        val archiveUri = BackupAuthTestFixtures.createEncryptedArchiveUri(env)
        val authSession = BackupAuthTestFixtures.lockedAuthSessionWithPin("4829")
        val biometric = BackupAuthTestFixtures.MutableBiometricAuthenticator(VaultBiometricAuthResult.Cancelled)
        composeRule.setContent {
            MySmsTheme { BackupSettingsRoute(env.viewModel, authSessionManager = authSession, biometricAuthenticator = biometric) }
        }
        env.viewModel.onRestoreArchiveUriSelected(archiveUri, "canary.psmsbak")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("unlock_use_device_key_checkbox").performClick()
        composeRule.onNodeWithTag("unlock_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(runBlocking { env.restoreStore.currentMessages() }.isEmpty())
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()

        biometric.nextResult = VaultBiometricAuthResult.Failed(errorCode = 7, message = "Mismatch")
        composeRule.onNodeWithTag("unlock_confirm_btn").performClick()
        composeRule.waitForIdle()
        BackupAuthTestFixtures.enterPinAndSubmit(composeRule, "4829")
        composeRule.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            runBlocking { env.restoreStore.currentMessages() }.size == 1
        }
        assertFalse(authSession.isUnlocked.value)
        assertFalse(authSession.isAppUnlocked.value)

        biometric.nextResult = VaultBiometricAuthResult.Succeeded
        env.viewModel.onRestoreArchiveUriSelected(archiveUri, "canary2.psmsbak")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_use_device_key_checkbox").performClick()
        composeRule.onNodeWithTag("unlock_confirm_btn").performClick()
        composeRule.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            env.viewModel.uiState.value.pendingRestoreUnlock == null &&
                env.viewModel.uiState.value.lastRestoreSummary
                    ?.duplicatesSkipped == 1
        }
        assertFalse(authSession.isUnlocked.value)

        // Manual archive restore via user-entered passphrase remains unblocked without auth.
        env.viewModel.onRestoreArchiveUriSelected(archiveUri, "manual.psmsbak")
        env.viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase("test-passphrase-123".toCharArray()))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(null, env.viewModel.uiState.value.pendingRestoreUnlock)
        assertEquals(
            1,
            env.viewModel.uiState.value.lastRestoreSummary
                ?.duplicatesSkipped,
        )
    }

    @Test
    fun restoreUnlockBottomSheet_enablesFlagSecure_andClearsOnDismiss() {
        val env = BackupAuthTestFixtures.createEnv(tempFolder.newFolder("restore_flag_secure_saf"))
        val archiveUri = BackupAuthTestFixtures.createEncryptedArchiveUri(env)
        val authSession = BackupAuthTestFixtures.lockedAuthSessionWithPin("4829")
        val biometric = BackupAuthTestFixtures.MutableBiometricAuthenticator(VaultBiometricAuthResult.Cancelled)

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = env.viewModel,
                    authSessionManager = authSession,
                    biometricAuthenticator = biometric,
                )
            }
        }
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        env.viewModel.onRestoreArchiveUriSelected(archiveUri, "secure-restore.psmsbak")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_unlock_modal").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Switching to plaintext recovery key mode must keep FLAG_SECURE active.
        composeRule.onNodeWithTag("unlock_mode_recovery_key").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_credential_input").performTextInput("K7M9-P4Q2")
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Dismissing the sheet must clear FLAG_SECURE when it was not previously set.
        composeRule.onNodeWithTag("unlock_cancel_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(null, env.viewModel.uiState.value.pendingRestoreUnlock)
        assertFalse(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // If another surface already acquired FLAG_SECURE, dismissing the sheet preserves it.
        composeRule.runOnUiThread {
            FlagSecureWindowController.acquireFlagSecureToken(composeRule.activity.window)
        }
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
        env.viewModel.onRestoreArchiveUriSelected(archiveUri, "secure-restore-nested.psmsbak")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_unlock_modal").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        composeRule.onNodeWithTag("unlock_cancel_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(null, env.viewModel.uiState.value.pendingRestoreUnlock)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
    }
}

private object BackupAuthTestFixtures {
    const val SAF_URI = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups"

    data class Env(
        val repo: FakeBackupConfigRepository,
        val safStorage: SafBackupStorage,
        val orchestrator: BackupOrchestrator,
        val restoreStore: InMemorySmsRestoreStore,
        val viewModel: BackupSettingsViewModel,
    )

    class MutableBiometricAuthenticator(
        var nextResult: VaultBiometricAuthResult,
    ) : VaultBiometricAuthenticator {
        override fun checkAvailability(
            context: Context,
            allowDeviceCredentialFallback: Boolean,
        ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

        override fun authenticate(
            activity: Activity,
            request: VaultBiometricPromptRequest,
            onResult: (VaultBiometricAuthResult) -> Unit,
        ) {
            onResult(nextResult)
        }
    }

    fun createEnv(safDir: File): Env {
        val safGateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(SAF_URI) }
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = SAF_URI,
                        displayPath = "Documents/SMSBackups",
                        providerType = SafProviderType.SYNCTHING,
                        hasPersistedReadWritePermission = true,
                    ),
                driveSyncStatus =
                    DriveSyncStatus(
                        enabled = false,
                        scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        publishingMode = OAuthPublishingMode.TESTING,
                    ),
            )
        val dispatchers =
            object : DispatcherProvider {
                override val io = Dispatchers.Unconfined
                override val default = Dispatchers.Unconfined
                override val main = Dispatchers.Unconfined
            }
        val safStorage = SafBackupStorage(safGateway, logger)
        val orchestrator =
            BackupOrchestrator(
                configRepository = repo,
                safStorage = safStorage,
                driveSyncClient = DriveSyncClientFactory.create(logger),
                logger = logger,
                argon2Config = Argon2idConfig(Argon2idConfig.MIN_MEMORY_KIB, Argon2idConfig.MIN_ITERATIONS, 1),
                dispatcherProvider = dispatchers,
            )
        val restoreStore = InMemorySmsRestoreStore()
        val viewModel =
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = BackupRestoreManager(store = restoreStore, logger = logger, dispatcherProvider = dispatchers),
                archiveStreamOpener = { uri -> safStorage.openBackupStream(repo.getSafFolderConfig()!!.treeUri, uri) },
                dispatcherProvider = dispatchers,
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = true,
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
            )
        return Env(repo, safStorage, orchestrator, restoreStore, viewModel)
    }

    fun createEncryptedArchiveUri(env: Env): String =
        runBlocking {
            val report = env.orchestrator.runBackupNow(1_765_000_000_000L)
            report.safResult.writtenEntry.uriString
        }

    fun lockedAuthSessionWithPin(pin: String): VaultAuthSessionManager =
        VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockVaultWithBiometricSuccess()
            configureVaultPin(pin.toCharArray())
            lockSession()
        }

    fun enterPinAndSubmit(
        composeRule: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>,
        pin: String,
    ) {
        pin.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
    }
}
