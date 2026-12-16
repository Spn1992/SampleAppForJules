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
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.OAuthPublishingMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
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
import java.util.concurrent.CountDownLatch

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
    fun recoveryKey_collectsHydrationAndAppLockStateWithoutStaleBootstrapFlag() {
        val viewModel = createRecoveryTestViewModel("recovery_hydration_saf")
        val releaseHydration = CountDownLatch(1)
        val delayedStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()
                private var record = VaultPinRecord()

                override fun read(): VaultPinRecord {
                    releaseHydration.await()
                    return record
                }

                override fun write(record: VaultPinRecord) {
                    this.record = record
                }

                override fun clear() {
                    record = VaultPinRecord()
                }
            }
        val authSession =
            VaultAuthSessionManager(
                pinStore = delayedStore,
                pbkdf2Iterations = 10_000,
                ioDispatcher = Dispatchers.IO,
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

        // 1. Before hydration completes, initial PIN bootstrap CTA must NOT be offered
        assertFalse(authSession.isAuthStateHydrated.value)
        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_auth_error_banner").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("backup_setup_vault_pin_btn").fetchSemanticsNodes().size)

        // 2. Complete hydration -> tapping recovery key now offers inline Set up Vault PIN CTA
        releaseHydration.countDown()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            authSession.isAuthStateHydrated.value
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("backup_setup_vault_pin_btn").performScrollTo().assertIsDisplayed()

        // 3. Enabling App Lock must immediately hide the bootstrap CTA via StateFlow collection
        authSession.setAppLockEnabled(true)
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("backup_setup_vault_pin_btn").fetchSemanticsNodes().size)

        // Re-tapping recovery key must keep bootstrap CTA hidden
        composeRule.onNodeWithTag("recovery_key_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("backup_setup_vault_pin_btn").fetchSemanticsNodes().size)
    }
}
