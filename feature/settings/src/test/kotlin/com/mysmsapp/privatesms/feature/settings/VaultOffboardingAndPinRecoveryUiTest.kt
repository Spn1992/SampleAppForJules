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
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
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
class VaultOffboardingAndPinRecoveryUiTest {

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

    private fun mountVaultRoute(
        stateMachine: VaultTrashStateMachine,
        authSession: VaultAuthSessionManager,
        fakeBiometric: FakeVaultBiometricAuthenticator,
        clockMillis: () -> Long = System::currentTimeMillis,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController = DefaultSmsRoleController(context)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = db.vaultTrashDao(),
                        authSessionManager = authSession,
                        roleController = roleController,
                        biometricAuthenticator = fakeBiometric,
                        clockMillis = clockMillis,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun enterAndConfirmNewPin(digits: String) {
        digits.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        digits.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
    }

    private data class LockedRecycleBinFixture(
        val dao: VaultTrashDao,
        val stateMachine: VaultTrashStateMachine,
        val authSession: VaultAuthSessionManager,
        val fakeBiometric: FakeVaultBiometricAuthenticator,
    )

    private fun seedLockedRecycleBinFixture(now: Long): LockedRecycleBinFixture {
        val provider = UiTestTelephonyProvider()
        val vaultSms1 = provider.seedSms("Private Attorney", "Confidential settlement draft")
        val vaultSms2 = provider.seedSms("Dr. Rao Oncology", "Private biopsy report")
        val inboxSms = provider.seedSms("Parcel Express", "Your package arrives tomorrow between 2 PM and 4 PM.")
        val inboxMms = provider.seedMms("City Gym", "City Gym", byteArrayOf(5, 6, 7, 8))

        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("bin_mask_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto, clockMillis = { now })
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine, clockMillis = { now })
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockWithBiometricSuccess()
            configureVaultPin("135790".toCharArray())
            lockSession()
        }
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val v1 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSms1)!!.messageMetaId
            val v2 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSms2)!!.messageMetaId
            val i1 = dao.findByProviderMessage(MessageProtocol.SMS, inboxSms)!!.messageMetaId
            val i2 = dao.findByProviderMessage(MessageProtocol.MMS, inboxMms)!!.messageMetaId
            stateMachine.lockToVault(listOf(v1, v2))
            stateMachine.moveToTrash(listOf(v1, v2, i1, i2))
        }
        return LockedRecycleBinFixture(dao, stateMachine, authSession, fakeBiometric)
    }

    @Test
    fun recycleBinWhileLocked_enforcesFlagSecureMasksVaultTrashScopesEmptyBinAndCapturesScreenshot() {
        val now = 1_730_000_000_000L
        val fixture = seedLockedRecycleBinFixture(now)

        mountVaultRoute(fixture.stateMachine, fixture.authSession, fixture.fakeBiometric, clockMillis = { now })

        // Hub card must not leak Vault sender names in recycleBinLeadItemTitle
        assertEquals(0, composeRule.onAllNodesWithText("Private Attorney", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Dr. Rao Oncology", substring = true).fetchSemanticsNodes().size)

        // Open Recycle Bin while locked
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()

        // FLAG_SECURE must be active on RecycleBinReviewScreen
        assertTrue(
            "FLAG_SECURE must be active on RecycleBinReviewScreen",
            FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window),
        )

        // Locked summary card is shown; Vault titles/previews are hidden; standard Inbox trash is visible
        composeRule.onNodeWithTag("recycle_bin_locked_vault_card").assertIsDisplayed()
        composeRule.onNodeWithText("2 locked Private Vault items").assertIsDisplayed()
        composeRule.onNodeWithText("Unlock Vault").assertIsDisplayed()
        composeRule.onNodeWithText("Standard Recycle Bin (2 messages)").assertIsDisplayed()
        composeRule.onNodeWithText("Parcel Express").assertIsDisplayed()
        composeRule.onNodeWithText("City Gym").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Private Attorney").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Dr. Rao Oncology").fetchSemanticsNodes().size)

        // Capture verification screenshot matching Stitch mockup 28a9a9a62b844cd19e8e3637d507f017
        composeRule.onNodeWithTag("recycle_bin_review_screen").captureRoboImage(
            file = File("/tmp/recycle_bin_locked_vault_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )

        // Navigate back to Hub and tap Empty Bin while locked -> purges ONLY Inbox-originated trash!
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("empty_recycle_bin_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            kotlinx.coroutines.runBlocking {
                fixture.dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size == 2
            }
        }
        composeRule.waitForIdle()
        val remainingAfterLockedEmpty = kotlinx.coroutines.runBlocking {
            fixture.dao.getMessagesByState(MessageStorageState.TRASH_OWNED)
        }
        assertEquals(2, remainingAfterLockedEmpty.size)
        assertTrue(remainingAfterLockedEmpty.all { it.originBeforeTrash == MessageStorageState.VAULT_OWNED })

        // Re-open Recycle Bin and unlock Vault -> Vault-originated trashed items unmask
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        fixture.fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("recycle_bin_unlock_vault_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(fixture.authSession.isUnlocked.value)
        composeRule.onNodeWithText("Private Attorney").assertIsDisplayed()
        composeRule.onNodeWithText("Dr. Rao Oncology").assertIsDisplayed()
    }

    @Test
    fun defaultSmsOffboardingWhileLocked_masksAndBlocksVaultOriginatedTrashUntilUnlocked() {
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

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vtId = dao.findByProviderMessage(MessageProtocol.SMS, vaultTrashSmsId)!!.messageMetaId
            val itId = dao.findByProviderMessage(MessageProtocol.SMS, inboxTrashSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vtId))
            stateMachine.moveToTrash(listOf(vtId, itId))
        }

        mountVaultRoute(stateMachine, authSession, fakeBiometric)

        composeRule.onNodeWithTag("restore_or_backup_before_switching_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        // While locked, TRASH_OWNED thread with hasVaultOrigin == true MUST be masked and auth gate displayed
        composeRule.onNodeWithTag("offboarding_vault_auth_gate").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("+919877711111").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Locked Private Vault conversation").assertIsDisplayed()
        composeRule.onNodeWithText("+919877722222").assertIsDisplayed()
        // Only the 1 standard Inbox trash thread is selected by default
        composeRule.onNodeWithText("Restore 1 selected & switch SMS app").assertIsDisplayed()

        // Unlock Vault -> Vault-originated trash thread unmasks and becomes selectable
        fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("offboarding_unlock_biometric_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)
        composeRule.onNodeWithText("+919877711111").assertIsDisplayed()
        composeRule.onNodeWithText("Restore 2 selected & switch SMS app").assertIsDisplayed()
    }

    @Test
    fun defaultSmsOffboardingSetupPinWhileLocked_gatesCreateSheetBehindBiometricVerification() {
        val provider = UiTestTelephonyProvider()
        val vaultSmsId = provider.seedSms("+919866600000", "Private message without PIN")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("offboard_pin_gate_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vId))
        }

        mountVaultRoute(stateMachine, authSession, fakeBiometric)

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

        enterAndConfirmNewPin("4321")
        composeRule.waitUntil(timeoutMillis = 5_000) { authSession.isPinConfigured.value }
        composeRule.waitForIdle()

        authSession.lockSession()
        assertTrue(authSession.unlockWithPin("4321".toCharArray()))
    }

    @Test
    fun pinStorageReadError_failsClosedDisplaysRecoveryPromptAndRecoversAfterBiometric() {
        val provider = UiTestTelephonyProvider()
        val vaultSmsId = provider.seedSms("+919822233333", "Corrupted PIN store protected secret")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("corrupt_pin_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        var failRead = true
        val failingStore = createToggleableFailingPinStore { failRead }
        val authSession = VaultAuthSessionManager(pinStore = failingStore, pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vId))
        }

        mountVaultRoute(stateMachine, authSession, fakeBiometric)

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

        enterAndConfirmNewPin("7890")
        composeRule.waitUntil(timeoutMillis = 5_000) { !authSession.hasPinStorageReadError.value }
        composeRule.waitForIdle()

        authSession.lockSession()
        assertTrue(authSession.unlockWithPin("7890".toCharArray()))
    }

    private fun createToggleableFailingPinStore(shouldFail: () -> Boolean): VaultPinStore {
        val backingStore = InMemoryVaultPinStore()
        return object : VaultPinStore {
            override val policy: VaultPinKeyPolicy = backingStore.policy
            override fun read(): VaultPinRecord {
                if (shouldFail()) throw IllegalStateException("Keystore read error")
                return backingStore.read()
            }

            override fun write(record: VaultPinRecord) = backingStore.write(record)
            override fun clear() = backingStore.clear()
        }
    }
}
