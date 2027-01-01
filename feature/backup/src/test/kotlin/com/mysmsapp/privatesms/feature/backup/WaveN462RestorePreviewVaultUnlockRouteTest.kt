package com.mysmsapp.privatesms.feature.backup

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.OAuthPublishingMode
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG
import com.mysmsapp.privatesms.feature.backup.ui.RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN462RestorePreviewVaultUnlockRouteTest {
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
    fun restorePreviewInlineUnlock_biometricSuccess_unlocksVaultAndRefreshesPreviewInPlace() {
        val passphrase = "wave-n462-biometric-passphrase"
        val authSession = lockedAuthSessionWithPin("4829")
        val viewModel = createViewModelWithVaultArchive(passphrase = passphrase, authSession = authSession)
        var capturedRequest: VaultBiometricPromptRequest? = null
        val biometric =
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
                    capturedRequest = request
                    onResult(VaultBiometricAuthResult.Succeeded)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = authSession,
                    biometricAuthenticator = biometric,
                )
            }
        }
        composeRule.waitForIdle()

        openRestorePreview(viewModel, passphrase)

        composeRule.onNodeWithTag("restore_preview_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithText(expectedSmsBreakdown(total = 1, newCount = 1, duplicateCount = 0))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("Unlock Private Vault", capturedRequest?.title)
        assertEquals(
            "Authenticate to preview and select Private Vault items for restore.",
            capturedRequest?.subtitle,
        )
        assertEquals(VaultSessionMode.UNLOCKED_REAL, authSession.vaultSessionMode.value)
        assertNotNull(viewModel.uiState.value.pendingRestorePreview)
        composeRule.onNodeWithTag("restore_preview_sheet").assertIsDisplayed()
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG).assertCountEquals(0)
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).assertCountEquals(0)
    }

    @Test
    fun restorePreviewInlineUnlock_pinFallback_suspendsSheetPreservesPreviewAndUnlocksWithPin() {
        val passphrase = "wave-n462-pin-passphrase"
        val authSession = lockedAuthSessionWithPin("4829")
        val viewModel = createViewModelWithVaultArchive(passphrase = passphrase, authSession = authSession)
        val biometric =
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
                    onResult(VaultBiometricAuthResult.Unavailable)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = authSession,
                    biometricAuthenticator = biometric,
                )
            }
        }
        composeRule.waitForIdle()

        openRestorePreview(viewModel, passphrase)

        // Tap Unlock Vault -> biometric unavailable -> PIN sheet opens, Restore Preview is suspended (not cleared).
        composeRule.onNodeWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertNotNull(viewModel.uiState.value.pendingRestorePreview)
        composeRule.onAllNodesWithTag("restore_preview_sheet").assertCountEquals(0)
        composeRule.onNodeWithTag("recovery_key_pin_gate_overlay").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Dismiss PIN sheet -> returns cleanly to Restore Preview still locked.
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()

        assertNotNull(viewModel.uiState.value.pendingRestorePreview)
        assertEquals(VaultSessionMode.LOCKED, authSession.vaultSessionMode.value)
        composeRule.onAllNodesWithTag("recovery_key_pin_gate_overlay").assertCountEquals(0)
        composeRule.onNodeWithTag("restore_preview_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).performScrollTo().assertIsDisplayed()

        // Tap Unlock Vault again -> submit valid Vault PIN -> unlocks real Vault and refreshes Restore Preview.
        composeRule.onNodeWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_key_pin_gate_overlay").assertIsDisplayed()

        "4829".forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            authSession.vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL
        }
        composeRule.waitForIdle()

        assertEquals(VaultSessionMode.UNLOCKED_REAL, authSession.vaultSessionMode.value)
        assertNotNull(viewModel.uiState.value.pendingRestorePreview)
        composeRule.onAllNodesWithTag("recovery_key_pin_gate_overlay").assertCountEquals(0)
        composeRule.onNodeWithTag("restore_preview_sheet").assertIsDisplayed()
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG).assertCountEquals(0)
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).assertCountEquals(0)
    }

    @Test
    fun restorePreviewInlineUnlock_decoyVaultMode_suppressesLockedBannerAndUnlockButton() {
        val passphrase = "wave-n462-decoy-passphrase"
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("4829".toCharArray())
                configureDecoyVaultPin("9999".toCharArray())
                lockSession()
                unlockVaultWithPinForMode("9999".toCharArray())
            }
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, authSession.vaultSessionMode.value)
        val viewModel = createViewModelWithVaultArchive(passphrase = passphrase, authSession = authSession)
        val biometric =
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
                    onResult(VaultBiometricAuthResult.Succeeded)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsRoute(
                    viewModel = viewModel,
                    authSessionManager = authSession,
                    biometricAuthenticator = biometric,
                )
            }
        }
        composeRule.waitForIdle()

        openRestorePreview(viewModel, passphrase)

        composeRule.onNodeWithTag("restore_preview_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithText(expectedSmsBreakdown(total = 1, newCount = 1, duplicateCount = 0))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_PROTECTED_VAULT_NOTICE_TAG).assertCountEquals(0)
        composeRule.onAllNodesWithTag(RESTORE_PREVIEW_UNLOCK_VAULT_BTN_TAG).assertCountEquals(0)
    }

    private fun expectedSmsBreakdown(
        total: Int,
        newCount: Int,
        duplicateCount: Int,
    ): String =
        composeRule.activity.getString(
            R.string.backup_restore_preview_sms_breakdown,
            total,
            newCount,
            duplicateCount,
        )

    private fun openRestorePreview(
        viewModel: BackupSettingsViewModel,
        passphrase: String,
    ) {
        viewModel.onRestoreArchiveUriSelected("content://docs/vault-restore.psmsbak", "vault-restore.psmsbak")
        composeRule.waitForIdle()
        viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.toCharArray()))
        composeRule.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            viewModel.uiState.value.pendingRestorePreview != null
        }
        composeRule.waitForIdle()
    }

    private fun createViewModelWithVaultArchive(
        passphrase: String,
        authSession: VaultAuthSessionManager,
    ): BackupSettingsViewModel {
        val safDir = tempFolder.newFolder("wave_n462_saf_${System.nanoTime()}")
        val safUri = "content://com.nutomic.syncthingandroid.documents/tree/Documents%2FSMSBackups"
        val safGateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(safUri) }
        val logger = PrivacySafeLogger()
        val repo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = safUri,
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
        val archiveBytes = buildEncryptedArchiveWithVaultItem(passphrase)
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
        return BackupSettingsViewModel(
            configRepository = repo,
            orchestrator = orchestrator,
            restoreManager = BackupRestoreManager(store = InMemorySmsRestoreStore(), logger = logger, dispatcherProvider = dispatchers),
            archiveStreamOpener = { ByteArrayInputStream(archiveBytes) },
            dispatcherProvider = dispatchers,
            vaultAuthSessionManager = authSession,
            options =
                BackupSettingsViewModelOptions(
                    isDriveSupportedOverride = true,
                    ioDispatcher = Dispatchers.Unconfined,
                    requireRestorePreview = true,
                ),
        )
    }

    private fun buildEncryptedArchiveWithVaultItem(passphrase: String): ByteArray {
        val archiveFile = tempFolder.newFile("wave_n462_${UUID.randomUUID()}.psmsbak")
        val backupId = UUID.randomUUID()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = FileOutputStream(archiveFile)

                override fun openInputStream(): InputStream = FileInputStream(archiveFile)
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.toCharArray(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = Argon2idConfig(Argon2idConfig.MIN_MEMORY_KIB, Argon2idConfig.MIN_ITERATIONS, 1),
            backupId = backupId,
            createdAtEpochMillis = 1_765_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    createdAtEpochMs = 1_765_000_000_000L,
                    backupId = backupId.toString(),
                    appVersion = "1.0.0",
                ),
            )
            writer.writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = "+15550001111",
                        body = "Public message",
                        timestampEpochMs = 1_765_000_001_000L,
                        isIncoming = true,
                    ),
                ),
            )
            writer.writeRecord(
                NdjsonArchiveRecord.VaultTrashSms(
                    VaultTrashSmsRecord(
                        originalMessageMetaId = 10L,
                        threadId = 10L,
                        address = "+15550009999",
                        storageState = "VAULT_OWNED",
                        originBeforeTrash = null,
                        timestampMillis = 1_765_000_002_000L,
                        displayTitle = "VaultMarkerContact",
                        previewSummary = "VAULT_SECRET_MARKER_123",
                        createdAtMillis = 1_765_000_002_000L,
                        updatedAtMillis = 1_765_000_002_000L,
                        body = "VAULT_SECRET_MARKER_123",
                    ),
                ),
            )
            writer.flush()
        }
        return archiveFile.readBytes()
    }

    private fun lockedAuthSessionWithPin(pin: String): VaultAuthSessionManager =
        VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockVaultWithBiometricSuccess()
            configureVaultPin(pin.toCharArray())
            lockSession()
        }
}
