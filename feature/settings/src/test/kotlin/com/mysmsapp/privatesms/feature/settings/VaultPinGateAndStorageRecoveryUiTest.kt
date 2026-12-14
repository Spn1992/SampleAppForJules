package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import java.io.File
import java.io.IOException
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

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class VaultPinGateAndStorageRecoveryUiTest {

    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule = object : ExternalResource() {
        override fun before() {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }

        override fun after() {
            db.close()
        }
    }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain = RuleChain
        .outerRule(tempFolder)
        .around(databaseRule)
        .around(composeRule)

    private val recordScreenshotOptions = RoborazziOptions(
        taskType = RoborazziTaskType.Record,
    )

    @Test
    fun defaultSmsOffboardingSetupPinWhileLocked_gatesCreateSheetBehindBiometricVerification() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        setRouteWithSingleVaultSms(
            folderName = "offboard_pin_gate_files",
            address = "+919866600000",
            body = "Private message without PIN",
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("restore_or_backup_before_switching_button")
            .performScrollTo()
            .performClick()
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
        assertTrue(authSession.unlockWithPin("4321".toCharArray()))
    }

    @Test
    fun pinStorageReadError_failsClosedDisplaysRecoveryPromptAndRecoversAfterBiometric() {
        var failRead = true
        val backingStore = InMemoryVaultPinStore()
        val failingStore = object : VaultPinStore {
            override val policy: VaultPinKeyPolicy = backingStore.policy
            override fun read(): VaultPinRecord {
                if (failRead) throw IOException("Keystore read error")
                return backingStore.read()
            }

            override fun write(record: VaultPinRecord) = backingStore.write(record)
            override fun clear() = backingStore.clear()
        }
        val authSession = VaultAuthSessionManager(pinStore = failingStore, pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        setRouteWithSingleVaultSms(
            folderName = "corrupt_pin_files",
            address = "+919822233333",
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
            file = File("/tmp/private_vault_storage_error_recovery.png"),
            roborazziOptions = recordScreenshotOptions,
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
        assertTrue(authSession.unlockWithPin("7890".toCharArray()))
    }

    @Test
    fun legacyVaultItemsWithoutPin_blocksCreatePinSheetWithoutPriorAuth() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Unavailable)
        setRouteWithSingleVaultSms(
            folderName = "legacy_pin_files",
            address = "+919811199999",
            body = "Legacy vaulted message",
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodesWithText("Create Vault PIN").fetchSemanticsNodes().size)
        assertFalse(authSession.isUnlocked.value)
        assertFalse(authSession.isPinConfigured.value)
        composeRule.onNodeWithTag("vault_auth_feedback_banner").assertIsDisplayed()
    }

    @Test
    fun defaultSmsOffboardingWhileLocked_masksAndBlocksVaultOriginatedTrashUntilUnlocked() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultTrashSmsId = provider.seedSms("+919877711111", "Trashed private Vault thread")
        val inboxTrashSmsId = provider.seedSms("+919877722222", "Trashed standard Inbox thread")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("offboard_trash_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockWithBiometricSuccess()
            configureVaultPin("135790".toCharArray())
            lockSession()
        }
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vtId = dao.findByProviderMessage(MessageProtocol.SMS, vaultTrashSmsId)!!.messageMetaId
            val itId = dao.findByProviderMessage(MessageProtocol.SMS, inboxTrashSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vtId))
            stateMachine.moveToTrash(listOf(vtId, itId))
        }

        setRouteContent(stateMachine, dao, authSession, roleController, fakeBiometric)
        composeRule.onNodeWithTag("restore_or_backup_before_switching_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // While locked, TRASH_OWNED thread with hasVaultOrigin == true MUST be masked and auth gate displayed
        composeRule.onNodeWithTag("offboarding_vault_auth_gate").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("+919877711111").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Locked Private Vault conversation").assertIsDisplayed()
        composeRule.onNodeWithText("+919877722222").assertIsDisplayed()
        composeRule.onNodeWithText("Restore 1 selected & switch SMS app").assertIsDisplayed()

        // Unlock Vault -> Vault-originated trash thread unmasks and becomes selectable
        fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("offboarding_unlock_biometric_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)
        composeRule.onNodeWithText("+919877711111").assertIsDisplayed()
        composeRule.onNodeWithText("Restore 2 selected & switch SMS app").assertIsDisplayed()
    }

    private fun setRouteWithSingleVaultSms(
        folderName: String,
        address: String,
        body: String,
        authSession: VaultAuthSessionManager,
        fakeBiometric: FakeVaultBiometricAuthenticator,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultSmsId = provider.seedSms(address, body)
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder(folderName), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vId))
        }

        setRouteContent(stateMachine, dao, authSession, roleController, fakeBiometric)
    }

    private fun setRouteContent(
        stateMachine: VaultTrashStateMachine,
        dao: com.mysmsapp.privatesms.core.database.VaultTrashDao,
        authSession: VaultAuthSessionManager,
        roleController: DefaultSmsRoleController,
        fakeBiometric: FakeVaultBiometricAuthenticator,
    ) {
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
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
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
