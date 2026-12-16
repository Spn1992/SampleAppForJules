package com.mysmsapp.privatesms.feature.settings

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.KeystoreVaultPinStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.KeyGenerator

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
@Suppress("LargeClass")
class VaultAndRecycleBinComposeUiAndScreenshotTest {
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

    private val recordScreenshotOptions =
        RoborazziOptions(
            taskType = RoborazziTaskType.Record,
        )

    @Test
    fun vaultAndRecycleBinScreen_matchesApprovedStitchDesignAndCapturesScreenshot() {
        val sampleInventory =
            VaultTrashInventory(
                vaultConversationCount = 4,
                vaultMessageCount = 9,
                vaultMmsPhotoCount = 3,
                isVaultBiometricLocked = true,
                recycleBinMessageCount = 12,
                recycleBinMmsCount = 2,
                recycleBinLeadItemTitle = "Clinic Lab Report (MMS)",
                hiddenThreads =
                    listOf(
                        HiddenThreadSummary(
                            threadId = 1L,
                            displayTitle = "Dr. Sharma Cardiology",
                            addressSummary = "+919811122233",
                            storageState = MessageStorageState.VAULT_OWNED,
                            messageIds = listOf(1L, 2L),
                            messageCount = 2,
                            mmsAttachmentCount = 2,
                            latestTimestampMillis = 1_730_000_000_000L,
                        ),
                        HiddenThreadSummary(
                            threadId = 2L,
                            displayTitle = "Clinic Lab Report (MMS)",
                            addressSummary = "+919844455566",
                            storageState = MessageStorageState.TRASH_OWNED,
                            messageIds = listOf(3L),
                            messageCount = 1,
                            mmsAttachmentCount = 1,
                            latestTimestampMillis = 1_729_900_000_000L,
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinScreen(
                        inventory = sampleInventory,
                        onNavigateBack = {},
                        onManageVaultClick = {},
                        onReviewRecycleBinClick = {},
                        onEmptyRecycleBinClick = {},
                        onRestoreOrBackupBeforeSwitchingClick = {},
                        onCheckDefaultSmsStatusClick = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Vault & Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Zero cleartext in system SMS storage").assertIsDisplayed()
        composeRule.onNodeWithText("Private Vault").assertIsDisplayed()
        composeRule.onNodeWithText("4 conversations · 3 MMS photos").assertIsDisplayed()
        composeRule.onNodeWithText("Biometric locked").assertIsDisplayed()
        composeRule.onNodeWithText("Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("12 messages · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithText("Encrypted locally").assertIsDisplayed()
        composeRule.onNodeWithText("Clinic Lab Report (MMS) and 11 others can be restored anytime").assertIsDisplayed()
        composeRule.onNodeWithText("Switching default SMS app?").assertIsDisplayed()
        composeRule.onNodeWithText("Restore or backup before switching").assertIsDisplayed()

        composeRule.onNodeWithTag("vault_recycle_bin_screen").captureRoboImage(
            file = File("/tmp/vault_recycle_bin_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )
    }

    @Test
    fun guidedDefaultSmsOffboardingFlow_displaysCountsAndRematerializesChosenChatsBeforePickerLaunch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultSmsId = provider.seedSms("+919811100001", "Locked family trust details")
        val vaultMmsBytes = ByteArray(4096) { (it and 0xFF).toByte() }
        val vaultMmsId = provider.seedMms("Family Deed Scan", "+919811100002", vaultMmsBytes)
        val trashSmsId = provider.seedSms("+919811100003", "Deleted coupon code")

        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("ui_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val v1 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            val v2 = dao.findByProviderMessage(MessageProtocol.MMS, vaultMmsId)!!.messageMetaId
            val t1 = dao.findByProviderMessage(MessageProtocol.SMS, trashSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(v1, v2))
            stateMachine.moveToTrash(listOf(t1))
        }

        assertEquals(0, provider.smsRows.size)
        assertEquals(0, provider.mmsRows.size)

        var pickerLaunched = false
        var providerCountAtPickerLaunch = -1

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
                        onLaunchSystemDefaultSmsPicker = {
                            providerCountAtPickerLaunch = provider.smsRows.size + provider.mmsRows.size
                            pickerLaunched = true
                        },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()

        // Navigate into Guided Default-SMS Offboarding Flow
        composeRule
            .onNodeWithTag("restore_or_backup_before_switching_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        // FLAG_SECURE must be active on DefaultSmsOffboardingScreen
        assertTrue(
            "FLAG_SECURE must be active on DefaultSmsOffboardingScreen",
            FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window),
        )
        composeRule
            .onNodeWithText("Restore hidden messages before switching default SMS app")
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Hidden inventory: 2 Private Vault threads (1 MMS photo) · 1 Recycle Bin message")
            .assertIsDisplayed()

        // While locked, VAULT_OWNED thread titles MUST be masked and auth gate displayed
        composeRule.onNodeWithTag("offboarding_vault_auth_gate").assertIsDisplayed()
        assertEquals(
            "Locked VAULT_OWNED title must be hidden prior to authentication",
            0,
            composeRule.onAllNodesWithText("Family Deed Scan").fetchSemanticsNodes().size,
        )
        assertEquals(
            "Locked VAULT_OWNED address must be hidden prior to authentication",
            0,
            composeRule.onAllNodesWithText("+919811100001").fetchSemanticsNodes().size,
        )
        assertTrue(
            composeRule.onAllNodesWithText("Locked Private Vault conversation").fetchSemanticsNodes().isNotEmpty(),
        )

        composeRule.onNodeWithTag("default_sms_offboarding_screen").captureRoboImage(
            file = File("/tmp/default_sms_offboarding_locked_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )

        // Attempt to unlock with cancelled biometric -> must stay locked and write 0 rows
        composeRule.onNodeWithTag("offboarding_unlock_biometric_btn").performClick()
        composeRule.waitForIdle()
        assertFalse(authSession.isUnlocked.value)
        assertEquals(0, provider.smsRows.size)
        assertEquals(0, provider.mmsRows.size)

        // Now approve biometric authentication -> VAULT_OWNED titles unmask and become selectable
        fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("offboarding_unlock_biometric_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)
        composeRule.onNodeWithText("Family Deed Scan").assertIsDisplayed()

        composeRule.onNodeWithTag("default_sms_offboarding_screen").captureRoboImage(
            file = File("/tmp/default_sms_offboarding_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )

        // Uncheck the Recycle Bin item so only the 2 Private Vault threads are chosen for restoration
        val trashMeta =
            kotlinx.coroutines.runBlocking {
                dao.getMessagesByState(MessageStorageState.TRASH_OWNED).single()
            }
        composeRule
            .onNodeWithTag("offboarding_thread_row_TRASH_OWNED_${trashMeta.threadId}")
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Restore 2 selected & switch SMS app").assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_confirm_restore_and_switch_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { pickerLaunched }
        composeRule.waitForIdle()

        // Acceptance Criterion 5: Chosen chats are re-materialized into TelephonyProvider BEFORE launching system picker!
        assertTrue("System default SMS picker must launch after restore", pickerLaunched)
        assertEquals(
            "Both chosen Vault chats (1 SMS + 1 MMS) must exist in TelephonyProvider before picker launch",
            2,
            providerCountAtPickerLaunch,
        )
        assertEquals(1, provider.smsRows.size)
        assertEquals(1, provider.mmsRows.size)
        val remainingTrash =
            kotlinx.coroutines.runBlocking {
                dao.getMessagesByState(MessageStorageState.TRASH_OWNED)
            }
        assertEquals(1, remainingTrash.size)
    }

    @Test
    fun privateVaultAndRecycleBinScreens_enforceFlagSecureAndSupportReview() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val smsId = provider.seedSms("+919877766655", "Biometric guarded private note")
        val mmsId = provider.seedMms("Clinic Lab Report (MMS)", "+919844455566", byteArrayOf(1, 2, 3, 4))
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_flag_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("135790".toCharArray())
                lockSession()
            }
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, smsId)!!.messageMetaId
            val tId = dao.findByProviderMessage(MessageProtocol.MMS, mmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vId))
            stateMachine.moveToTrash(listOf(tId))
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
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Enter Private Vault -> FLAG_SECURE must immediately engage!
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()

        assertTrue(
            "FLAG_SECURE must be active on window while viewing Private Vault",
            (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )
        composeRule.onNodeWithText("Authenticate to open Private Vault").assertIsDisplayed()

        // Cancelled biometric attempt MUST keep isUnlocked false and hide VAULT_OWNED threads
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, fakeBiometric.invocationCount)
        assertFalse(authSession.isUnlocked.value)
        assertEquals(0, composeRule.onAllNodesWithText("+919877766655").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("vault_auth_feedback_banner").assertIsDisplayed()

        // Open inline PIN sheet and enter 3 digits to capture Stitch-aligned screenshot
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_key_1").performClick()
        composeRule.onNodeWithTag("vault_pin_key_3").performClick()
        composeRule.onNodeWithTag("vault_pin_key_5").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_management_screen").captureRoboImage(
            file = File("/tmp/private_vault_locked_pin_sheet.png"),
            roborazziOptions = recordScreenshotOptions,
        )

        // Close PIN sheet, approve biometric authentication, and verify unlock
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitForIdle()

        assertTrue(authSession.isUnlocked.value)
        composeRule.onNodeWithText("+919877766655").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_management_screen").captureRoboImage(
            file = File("/tmp/private_vault_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )

        // Navigating back to hub releases temporary FLAG_SECURE
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Enter Recycle Bin Review and capture screenshot
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clinic Lab Report (MMS)").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_review_screen").captureRoboImage(
            file = File("/tmp/recycle_bin_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )
    }

    @Test
    fun privateVaultPinSetupPersistedUnlockThrottlingAndAutoLock_enforcedEndToEnd() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val smsId = provider.seedSms("+919855544433", "Persisted PIN protected secret")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("pin_ui_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val pinDir = tempFolder.newFolder("persisted_pin_dir")
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var now = 5_000_000L
        val authSession =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = pinDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { now },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 10_000,
            )
        val fakeBiometric =
            FakeVaultBiometricAuthenticator(
                availability = VaultBiometricAvailability.NONE_ENROLLED,
                nextResult = VaultBiometricAuthResult.Unavailable,
            )
        val roleController = DefaultSmsRoleController(context)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = dao,
                        authSessionManager = authSession,
                        roleController = roleController,
                        biometricAuthenticator = fakeBiometric,
                        clockMillis = { now },
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Navigate to Private Vault while empty; initial PIN bootstrap opens Create Vault PIN directly even when biometrics are unavailable
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, fakeBiometric.invocationCount)
        assertFalse(authSession.isUnlocked.value)
        assertFalse(authSession.isPinConfigured.value)
        composeRule.onNodeWithText("Create Vault PIN").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_no_screen_lock_notice").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("private_vault_management_screen").captureRoboImage(
            file = File("/tmp/vault_pin_create_no_screen_lock.png"),
            roborazziOptions = recordScreenshotOptions,
        )

        // Set 4-digit PIN: 2580 -> Continue -> Confirm 2580 -> Save Vault PIN
        listOf('2', '5', '8', '0').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Confirm Vault PIN").assertIsDisplayed()

        listOf('2', '5', '8', '0').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            authSession.isPinConfigured.value &&
                composeRule.onAllNodesWithText("Confirm Vault PIN").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()

        // Lock session and lock a conversation into Vault after PIN is configured
        authSession.lockSession()
        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, smsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vId))
        }
        composeRule.waitForIdle()
        assertFalse(authSession.isUnlocked.value)

        // Unlock with the newly configured PIN (2580)
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Enter Vault PIN").assertIsDisplayed()
        listOf('2', '5', '8', '0').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { authSession.isUnlocked.value }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("+919855544433").assertIsDisplayed()

        // Backgrounding host activity (ON_STOP) MUST lock the Vault session immediately
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.waitForIdle()
        assertFalse("ON_STOP must lock VaultAuthSessionManager", authSession.isUnlocked.value)

        // Return to foreground -> Vault must remain locked and require fresh PIN authentication
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Authenticate to open Private Vault").assertIsDisplayed()

        // Open PIN sheet and enter wrong PIN (9999) -> triggers exponential backoff & displays countdown
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Enter Vault PIN").assertIsDisplayed()
        listOf('9', '9', '9', '9').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            authSession.failedAttempts.value == 1 &&
                composeRule.onAllNodesWithTag("vault_pin_status_message").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithTag("vault_pin_status_message").assertIsDisplayed()

        // Advance clock past 2s backoff and wait for the UI throttle countdown ticker to clear
        now += 3_000L
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Try again in", substring = true)
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeRule.waitForIdle()
        listOf('2', '5', '8', '0').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { authSession.isUnlocked.value }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("+919855544433").assertIsDisplayed()

        // Advance clock past 5-minute inactivity timeout -> auto-lock engages
        now += 5L * 60L * 1000L + 1_000L
        authSession.checkAutoLockOnTimeout()
        composeRule.waitForIdle()
        assertFalse(authSession.isUnlocked.value)

        // Verify persisted PIN survives fresh VaultAuthSessionManager instance (app restart)
        val restartedSession =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = pinDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        assertTrue(restartedSession.isPinConfigured.value)
        assertTrue(restartedSession.unlockVaultWithPin("2580".toCharArray()))
    }

    @Test
    fun legacyVaultItemsWithoutPin_blocksCreatePinSheetWithoutPriorAuth() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val smsId = provider.seedSms("+919811199999", "Legacy vaulted message")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("legacy_pin_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Unavailable)
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, smsId)!!.messageMetaId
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
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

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
    fun recycleBinWhileLocked_enforcesFlagSecureMasksVaultTrashScopesEmptyBinAndCapturesScreenshot() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultSms1 = provider.seedSms("Private Attorney", "Confidential settlement draft")
        val vaultSms2 = provider.seedSms("Dr. Rao Oncology", "Private biopsy report")
        val inboxSms = provider.seedSms("Parcel Express", "Your package arrives tomorrow between 2 PM and 4 PM.")
        val inboxMms = provider.seedMms("City Gym", "City Gym", byteArrayOf(5, 6, 7, 8))

        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("bin_mask_files"), EphemeralAesGcmKeyWrapper())
        val now = 1_730_000_000_000L
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto, clockMillis = { now })
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine, clockMillis = { now })
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("135790".toCharArray())
                lockSession()
            }
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val v1 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSms1)!!.messageMetaId
            val v2 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSms2)!!.messageMetaId
            val i1 = dao.findByProviderMessage(MessageProtocol.SMS, inboxSms)!!.messageMetaId
            val i2 = dao.findByProviderMessage(MessageProtocol.MMS, inboxMms)!!.messageMetaId
            stateMachine.lockToVault(listOf(v1, v2))
            stateMachine.moveToTrash(listOf(v1, v2, i1, i2))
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
                        clockMillis = { now },
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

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

        // Navigate back to Hub and tap Empty Bin while locked -> opens confirmation dialog first!
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("empty_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Empty Recycle Bin?").assertIsDisplayed()
        composeRule.onNodeWithText("2 standard trashed messages", substring = true).assertIsDisplayed()

        // Dismissing keeps all 4 trashed messages intact
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(
            4,
            kotlinx.coroutines.runBlocking {
                dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size
            },
        )

        // Tap Empty Bin again and confirm -> purges ONLY Inbox-originated trash!
        composeRule.onNodeWithTag("empty_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).captureRoboImage(
            file = File("/tmp/recycle_bin_confirm_dialog.png"),
            roborazziOptions = recordScreenshotOptions,
        )
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            kotlinx.coroutines.runBlocking {
                dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size == 2
            }
        }
        composeRule.waitForIdle()
        val remainingAfterLockedEmpty =
            kotlinx.coroutines.runBlocking {
                dao.getMessagesByState(MessageStorageState.TRASH_OWNED)
            }
        assertEquals(2, remainingAfterLockedEmpty.size)
        assertTrue(remainingAfterLockedEmpty.all { it.originBeforeTrash == MessageStorageState.VAULT_OWNED })

        // Re-open Recycle Bin and unlock Vault -> Vault-originated trashed items unmask
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("recycle_bin_unlock_vault_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)
        composeRule.onNodeWithText("Private Attorney").assertIsDisplayed()
        composeRule.onNodeWithText("Dr. Rao Oncology").assertIsDisplayed()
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
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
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

        composeRule
            .onNodeWithTag("restore_or_backup_before_switching_button")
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
    fun vaultOriginatedTrashWithoutPin_blocksInitialBootstrapAndShowsFeedbackOnRecycleBinUnlock() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultTrashSmsId = provider.seedSms("+919877733333", "Private message moved to Recycle Bin")

        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_trash_no_pin_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric =
            FakeVaultBiometricAuthenticator(
                availability = VaultBiometricAvailability.NONE_ENROLLED,
                nextResult = VaultBiometricAuthResult.Unavailable,
            )
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val id = dao.findByProviderMessage(MessageProtocol.SMS, vaultTrashSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(id))
            stateMachine.moveToTrash(listOf(id))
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
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Private Vault must block initial PIN bootstrap because vault-originated trash exists
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithText("Create Vault PIN").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("vault_auth_feedback_banner").assertIsDisplayed()
        assertFalse(authSession.isPinConfigured.value)

        // Recycle Bin "Unlock Vault" must show actionable feedback instead of silently no-oping
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_unlock_vault_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_auth_feedback").assertIsDisplayed()
        assertFalse(authSession.isUnlocked.value)
        assertFalse(authSession.isPinConfigured.value)
    }

    private fun submitCreatePin(digits: List<Char>) {
        repeat(2) {
            digits.forEach { digit ->
                composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
            }
            composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
            composeRule.waitForIdle()
        }
    }

    @Test
    fun vaultRoute_failsClosedBeforeInitialHiddenMessagesEmissionAndQueriesDaoDirectlyOnPinSave() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultTrashSmsId = provider.seedSms("+919877744444", "Vault trash inserted before PIN save")
        val realDao = db.vaultTrashDao()
        val hiddenFlow = MutableSharedFlow<List<MessageMetaEntity>>(replay = 1)
        val controlledDao =
            object : VaultTrashDao by realDao {
                override fun observeAllHiddenMessages(): Flow<List<MessageMetaEntity>> = hiddenFlow
            }
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_fail_closed_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(realDao, provider, crypto)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric =
            FakeVaultBiometricAuthenticator(
                availability = VaultBiometricAvailability.NONE_ENROLLED,
                nextResult = VaultBiometricAuthResult.Unavailable,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = controlledDao,
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Before Room emits, tapping Setup PIN must fail closed
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithText("Create Vault PIN").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("vault_auth_feedback_banner").assertIsDisplayed()

        // 2. Once Room emits empty list, PIN creation sheet can open
        assertTrue(hiddenFlow.tryEmit(emptyList()))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Create Vault PIN").assertIsDisplayed()

        // 3. Insert vault-originated trash directly into DAO while UI flow snapshot stays empty
        seedVaultOriginatedTrash(realDao, provider, stateMachine, vaultTrashSmsId)

        // 4. Submitting PIN must query DAO directly on IO and reject bootstrap
        submitCreatePin(listOf('2', '4', '6', '8'))
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.Shadows
                .shadowOf(Looper.getMainLooper())
                .idle()
            composeRule.onAllNodesWithTag("vault_auth_feedback_banner").fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(authSession.isPinConfigured.value)
        composeRule.onNodeWithTag("vault_auth_feedback_banner").assertIsDisplayed()
    }

    private fun seedVaultOriginatedTrash(
        dao: VaultTrashDao,
        provider: UiTestTelephonyProvider,
        stateMachine: VaultTrashStateMachine,
        providerSmsId: Long,
    ) {
        kotlinx.coroutines.runBlocking {
            TelephonySyncReconciler(dao, provider, stateMachine).reconcileWithProvider()
            val id = dao.findByProviderMessage(MessageProtocol.SMS, providerSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(id))
            stateMachine.moveToTrash(listOf(id))
        }
    }
}

internal class FakeVaultBiometricAuthenticator(
    var availability: VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE,
    var nextResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Succeeded,
) : VaultBiometricAuthenticator {
    var invocationCount: Int = 0
    var lastRequest: VaultBiometricPromptRequest? = null

    override fun checkAvailability(
        context: Context,
        allowDeviceCredentialFallback: Boolean,
    ): VaultBiometricAvailability = availability

    override fun authenticate(
        activity: Activity,
        request: VaultBiometricPromptRequest,
        onResult: (VaultBiometricAuthResult) -> Unit,
    ) {
        invocationCount += 1
        lastRequest = request
        onResult(nextResult)
    }
}

internal class UiTestTelephonyProvider : TelephonyProviderGateway {
    private var idGen = 500L
    val smsRows = linkedMapOf<Long, SmsEnvelope>()
    val mmsRows = linkedMapOf<Long, ProviderMmsRecord>()
    val partData = linkedMapOf<Long, ByteArray>()

    fun seedSms(
        address: String,
        body: String,
    ): Long {
        val id = ++idGen
        smsRows[id] =
            SmsEnvelope(
                originalProviderId = id,
                originalThreadId = id,
                address = address,
                body = body,
                dateMillis = 1_730_000_000_000L + id,
                dateSentMillis = 1_730_000_000_000L + id,
                smsType = 1,
                read = true,
                seen = true,
            )
        return id
    }

    fun seedMms(
        subject: String,
        sender: String,
        imageBytes: ByteArray,
    ): Long {
        val pduId = ++idGen
        val partId = ++idGen
        partData[partId] = imageBytes
        mmsRows[pduId] =
            ProviderMmsRecord(
                pdu =
                    MmsPduHeader(
                        originalPduId = pduId,
                        originalThreadId = pduId,
                        msgBox = 1,
                        dateSeconds = 1_730_000_000L + pduId,
                        dateSentSeconds = 1_730_000_000L + pduId,
                        read = true,
                        seen = true,
                        subject = subject,
                    ),
                addresses = listOf(MmsAddressEntry(0, sender, MmsAddressEntry.PDU_HEADER_FROM)),
                parts =
                    listOf(
                        ProviderMmsPartDescriptor(
                            partId = partId,
                            seqOrder = 0,
                            seq = 0,
                            contentType = "image/jpeg",
                            fileName = "photo.jpg",
                            dataPath = "/virtual/$partId",
                        ),
                    ),
            )
        return pduId
    }

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsRows[providerSmsId]

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = mmsRows[providerPduId]

    override fun openMmsPartInputStream(partId: Long): InputStream =
        ByteArrayInputStream(partData[partId] ?: throw IOException("No part $partId"))

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsRows.values.toList()

    override fun listAllMmsRecords(): List<ProviderMmsRecord> = mmsRows.values.toList()

    override fun deleteSms(providerSmsId: Long): Boolean = smsRows.remove(providerSmsId) != null

    override fun deleteMms(providerPduId: Long): Boolean {
        val rec = mmsRows.remove(providerPduId) ?: return false
        rec.parts.forEach { partData.remove(it.partId) }
        return true
    }

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        val id = ++idGen
        smsRows[id] = envelope.copy(originalProviderId = id)
        return InsertedProviderMessage(id, envelope.originalThreadId, "content://sms/$id")
    }

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage {
        val pduId = ++idGen
        val parts =
            envelope.parts.map { p ->
                val pid = ++idGen
                if (p.isBinaryMediaPart) {
                    val out = ByteArrayOutputStream()
                    writeBinaryPart(p, out)
                    partData[pid] = out.toByteArray()
                }
                ProviderMmsPartDescriptor(
                    partId = pid,
                    seqOrder = p.seqOrder,
                    seq = p.seq,
                    contentType = p.contentType,
                    fileName = p.fileName,
                    textContent = p.textContent,
                    dataPath = if (p.isBinaryMediaPart) "/virtual/$pid" else null,
                )
            }
        mmsRows[pduId] =
            ProviderMmsRecord(
                pdu = envelope.pdu.copy(originalPduId = pduId),
                addresses = envelope.addresses,
                parts = parts,
            )
        return InsertedProviderMessage(pduId, envelope.pdu.originalThreadId, "content://mms/$pduId")
    }

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = if (protocol == MessageProtocol.SMS) "content://sms/$providerId" else "content://mms/$providerId"
}
