package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class VaultPinGateAndRecoveryUiTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .build()
            }

            override fun after() {
                db.close()
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(databaseRule)
            .around(composeRule)

    @Test
    fun defaultSmsOffboardingSetupPinWhileLocked_gatesCreateSheetBehindBiometricVerification() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        setUpLockedVaultRoute(
            folderName = "offboard_pin_gate_files",
            sender = "+919866600000",
            body = "Private message without PIN",
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule
            .onNodeWithTag("restore_or_backup_before_switching_button")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("offboarding_unlock_pin_btn")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        // Tapping "Set up Vault PIN" while locked must prompt biometric/device-credential and deny CREATE sheet on cancel
        composeRule.onNodeWithTag("offboarding_unlock_pin_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, fakeBiometric.invocationCount)
        assertTrue(fakeBiometric.lastRequest?.allowDeviceCredentialFallback == true)
        assertEquals(0, composeRule.onAllNodesWithText("Create Vault PIN").fetchSemanticsNodes().size)
        assertFalse(authSession.isUnlocked.value)
        assertFalse(authSession.isPinConfigured.value)
        composeRule.onNodeWithTag("offboarding_auth_feedback").assertIsDisplayed()

        // When biometric succeeds, CREATE sheet opens and allows saving a new PIN
        fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("offboarding_unlock_pin_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)
        composeRule.onNodeWithText("Create Vault PIN").assertIsDisplayed()

        enterAndConfirmPin("4321")
        composeRule.waitUntil(timeoutMillis = 5_000) { authSession.isPinConfigured.value }
        composeRule.waitForIdle()

        authSession.lockSession()
        assertTrue(authSession.unlockVaultWithPin("4321".toCharArray()))
    }

    @Test
    fun pinStorageReadError_failsClosedDisplaysRecoveryPromptAndRecoversAfterBiometric() {
        var failRead = true
        val backingStore = InMemoryVaultPinStore()
        val failingStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = backingStore.policy

                override fun read(): VaultPinRecord {
                    if (failRead) throw IOException("Keystore read error")
                    return backingStore.read()
                }

                override fun write(record: VaultPinRecord) = backingStore.write(record)

                override fun clear() = backingStore.clear()
            }
        val authSession =
            VaultAuthSessionManager(
                pinStore = failingStore,
                pbkdf2Iterations = 10_000,
            )
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        setUpLockedVaultRoute(
            folderName = "corrupt_pin_files",
            sender = "+919822233333",
            body = "Corrupted PIN store protected secret",
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()

        // Vault stays locked, recovery prompt is displayed, and CREATE PIN sheet is blocked without auth
        assertTrue(authSession.hasPinStorageReadError.value)
        assertTrue(authSession.isPinConfigured.value)
        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithTag("vault_auth_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Vault PIN storage could not be read", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_management_screen").captureRoboImage(
            file = File("src/test/screenshots/private_vault_storage_error_recovery.png"),
        )

        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, fakeBiometric.invocationCount)
        assertEquals(0, composeRule.onAllNodesWithText("Create Vault PIN").fetchSemanticsNodes().size)
        assertFalse(authSession.isUnlocked.value)

        // Biometric recovery unlocks Vault and opens Create Vault PIN to persist a fresh PIN
        failRead = false
        fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)
        composeRule.onNodeWithText("Create Vault PIN").assertIsDisplayed()

        enterAndConfirmPin("7890")
        composeRule.waitUntil(timeoutMillis = 5_000) { !authSession.hasPinStorageReadError.value }
        composeRule.waitForIdle()

        authSession.lockSession()
        assertTrue(authSession.unlockVaultWithPin("7890".toCharArray()))
    }

    @Test
    fun unlockedPrivateVaultWithoutPin_darkThemeRendersSetupPinButtonAndCapturesScreenshot() {
        var pinSheetOpened = false
        val sampleVaultMessages =
            listOf(
                sampleVaultRecord(
                    id = 1L,
                    sender = "Bank Alert",
                    preview = "Your security alert was moved to Private Vault",
                    timestampMillis = 1_730_000_000_000L,
                ),
                sampleVaultRecord(
                    id = 2L,
                    sender = "Alex Rivera",
                    preview = "Let's meet at 6 PM near the station",
                    timestampMillis = 1_729_900_000_000L,
                ),
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    PrivateVaultManagementScreen(
                        isUnlocked = true,
                        isPinConfigured = false,
                        vaultMessages = sampleVaultMessages,
                        onNavigateBack = {},
                        onRequestBiometricUnlock = {},
                        onOpenPinSheet = { pinSheetOpened = true },
                        onUnvaultMessageToInbox = {},
                        onMoveVaultMessageToTrash = {},
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("unvault_btn_1").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("unvault_btn_2").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("unlocked_setup_vault_pin_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("unvault_btn_1").assertIsDisplayed()
        composeRule.onNodeWithTag("unvault_btn_2").assertIsDisplayed()

        composeRule.onNodeWithTag("private_vault_management_screen").captureRoboImage(
            file = File("src/test/screenshots/private_vault_unlocked_dark.png"),
        )

        composeRule.onNodeWithTag("unlocked_setup_vault_pin_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(pinSheetOpened)
    }

    @Test
    fun manualLockVaultButton_visibilityMatchesLockedRealDecoyAndPinSheetStates() {
        var isUnlocked by mutableStateOf(false)
        var isDecoyMode by mutableStateOf(false)
        var showPinSheet by mutableStateOf(false)
        var showDecoyPinSheet by mutableStateOf(false)
        var lockClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = isUnlocked,
                    isDecoyMode = isDecoyMode,
                    showPinSheet = showPinSheet,
                    showDecoyPinSheet = showDecoyPinSheet,
                    vaultMessages = listOf(sampleVaultRecord(1L, "Alex", "Secret", 1_730_000_000_000L)),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    onLockVaultNow = { lockClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_lock_now_btn").fetchSemanticsNodes().size)

        composeRule.runOnIdle { isUnlocked = true }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_select_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("private_vault_lock_now_btn").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Lock Private Vault").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_select_btn").assertIsDisplayed()

        composeRule.runOnIdle { showPinSheet = true }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_lock_now_btn").fetchSemanticsNodes().size)

        composeRule.runOnIdle {
            showPinSheet = false
            showDecoyPinSheet = true
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_lock_now_btn").fetchSemanticsNodes().size)

        composeRule.runOnIdle {
            isUnlocked = false
            isDecoyMode = true
            showDecoyPinSheet = false
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_lock_now_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, lockClicks)
    }

    @Test
    fun manualLockVaultButton_locksRealAndDecoySessionsClearsStateAndEvictsThumbnails() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureVaultPin("1234".toCharArray())
                unlockVaultWithPin("1234".toCharArray())
                configureDecoyVaultPin("9999".toCharArray())
                lockVaultSession()
            }
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)
        setUpLockedVaultRoute(
            folderName = "manual_lock_route_files",
            sender = "+919800011122",
            body = "Manual lock test message",
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)

        val thumbMeta =
            EncryptedAttachmentMetadata(
                relativeFilePath = "vault/manual_lock_thumb.tink",
                plaintextSha256 = "sha-manual-lock",
                ciphertextSha256 = "cipher-manual-lock",
                plaintextByteSize = 1024L,
                associatedData = "aad",
            )
        runBlocking {
            VaultPhotoThumbnailCache.getOrLoad(metadata = thumbMeta) { _, _ ->
                DecodedVaultBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
            }
        }
        assertTrue(VaultPhotoThumbnailCache.sizeKiB > 0)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_select_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("private_vault_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_lock_now_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertFalse(authSession.isUnlocked.value)
        assertEquals(0, VaultPhotoThumbnailCache.sizeKiB)
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()

        assertEquals(
            VaultSessionMode.UNLOCKED_DECOY,
            authSession.unlockVaultWithPinForMode("9999".toCharArray()),
        )
        composeRule.waitForIdle()
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, authSession.vaultSessionMode.value)
        composeRule.onNodeWithTag("private_vault_lock_now_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(VaultSessionMode.LOCKED, authSession.vaultSessionMode.value)
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()
    }

    @Test
    fun manualLockVaultButton_locksFromOpenVaultConversationScreen() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureVaultPin("4567".toCharArray())
                lockVaultSession()
            }
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)
        setUpLockedVaultRoute(
            folderName = "manual_lock_thread_files",
            sender = "+919811122233",
            body = "Open thread manual lock message",
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("+919811122233").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithText("+919811122233").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("vault_thread_gallery_btn")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_gallery_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_thread_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_thread_lock_now_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()
    }

    private fun sampleVaultRecord(
        id: Long,
        sender: String,
        preview: String,
        timestampMillis: Long,
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = id,
            threadId = 100L + id,
            address = sender,
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = sender,
            previewSummary = preview,
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    private fun setUpLockedVaultRoute(
        folderName: String,
        sender: String,
        body: String,
        authSession: VaultAuthSessionManager,
        fakeBiometric: FakeVaultBiometricAuthenticator,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultSmsId = provider.seedSms(sender, body)
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder(folderName), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val roleController = DefaultSmsRoleController(context)

        runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vId))
        }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = dao,
                        authSessionManager = authSession,
                        roleController = roleController,
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = { true },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("manage_vault_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun enterAndConfirmPin(pin: String) {
        repeat(2) {
            pin.forEach { digit ->
                composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
            }
            composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
            composeRule.waitForIdle()
        }
    }
}
