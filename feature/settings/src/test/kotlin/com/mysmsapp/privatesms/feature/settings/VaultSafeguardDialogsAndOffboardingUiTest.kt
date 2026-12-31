package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class VaultSafeguardDialogsAndOffboardingUiTest {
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

    @Suppress("LongMethod")
    @Test
    fun defaultSmsOffboarding_emptySelectionWithLockedVaultLaunchesPickerImmediately_whileSelectingVaultStillPromptsAuth() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultSmsId = provider.seedSms("+919877733333", "Confidential vaulted chat")

        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("offboard_empty_sel_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = createLockedAuthSession("135790")
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vId))
        }

        var pickerLaunched = false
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
                            pickerLaunched = true
                            true
                        },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_or_backup_before_switching_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // While locked, VAULT_OWNED rows are excluded from hiddenThreads and neutral auth gate handles unlock
        val vaultMeta =
            kotlinx.coroutines.runBlocking {
                dao.getMessagesByState(MessageStorageState.VAULT_OWNED).single()
            }
        val vaultRowTag = "offboarding_thread_row_VAULT_OWNED_${vaultMeta.threadId}"
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("offboarding_vault_auth_gate")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag(vaultRowTag).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("offboarding_unlock_biometric_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, fakeBiometric.invocationCount)
        assertFalse(pickerLaunched)

        // Tapping "Keep encrypted & open SMS app picker" with 0 selected threads launches picker immediately without biometric prompt
        composeRule.onNodeWithText("Keep encrypted & open SMS app picker").assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_confirm_restore_and_switch_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { pickerLaunched }
        composeRule.waitForIdle()

        assertTrue("SMS app picker must launch immediately when keeping vaulted chats encrypted", pickerLaunched)
        assertEquals("Biometric prompt must not be invoked again for empty selection", 1, fakeBiometric.invocationCount)
        assertEquals("Vaulted chat must remain out of TelephonyProvider", 0, provider.smsRows.size)
    }

    @Test
    fun recycleBinReviewScreen_emptyActionOpensConfirmDialog_andDismissKeepsItemsIntact() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val sms1 = provider.seedSms("Parcel Express", "Trashed delivery alert 1")
        val sms2 = provider.seedSms("City Gym", "Trashed gym reminder 2")

        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("bin_review_confirm_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val id1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
            val id2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
            stateMachine.moveToTrash(listOf(id1, id2))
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
        waitForHubHydrated()

        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        waitForTag("bin_review_empty_all_btn")

        composeRule.onNodeWithTag("bin_review_empty_all_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Permanently delete 2 trashed messages? This action cannot be undone.")
            .assertIsDisplayed()

        // Dismiss -> all items remain intact
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(
            2,
            kotlinx.coroutines.runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size },
        )

        // Confirm -> all items purged
        composeRule.onNodeWithTag("bin_review_empty_all_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            kotlinx.coroutines.runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).isEmpty() }
        }
    }

    @Test
    fun privateVaultManagementScreen_hidesVaultSettingsTriggerWhenLockedOrInDecoyMode() {
        var isUnlocked by mutableStateOf(false)
        var isDecoyMode by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = isUnlocked,
                    isDecoyMode = isDecoyMode,
                    vaultMessages = emptyList(),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_settings_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertDoesNotExist()

        isDecoyMode = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_settings_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertDoesNotExist()
    }

    @Test
    fun privateVaultManagementScreen_vaultSettingsSheetDismissesOnLockAndSelectionMode() {
        var isUnlocked by mutableStateOf(true)
        var lockInvocations = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = isUnlocked,
                    isDecoyMode = false,
                    vaultMessages = listOf(sampleVaultMessage()),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onLockVaultNow = {
                        lockInvocations += 1
                        isUnlocked = false
                    },
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(VaultStealthTestTags.STEALTH_AND_DECOY_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag("vault_discreet_alerts_card").assertDoesNotExist()
        composeRule
            .onNodeWithTag("private_vault_settings_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag(VaultStealthTestTags.STEALTH_AND_DECOY_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag("vault_discreet_alerts_card").performScrollTo().assertIsDisplayed()

        // Locking immediately dismisses the sheet and hides the trigger.
        composeRule.onNodeWithTag("private_vault_lock_now_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, lockInvocations)
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_btn").assertDoesNotExist()

        // Re-unlock -> sheet stays closed; entering selection mode dismisses an open sheet.
        isUnlocked = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertIsDisplayed()

        composeRule.onNodeWithTag("private_vault_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_settings_btn").assertDoesNotExist()
    }

    private fun sampleVaultMessage(): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = 101L,
            threadId = 10L,
            address = "+15551234567",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_730_000_000_000L,
            isRead = true,
            displayTitle = "Private Contact",
            previewSummary = "Encrypted note",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    private fun waitForHubHydrated() {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("private_vault_card")
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                composeRule
                    .onAllNodesWithTag("private_vault_loading_badge")
                    .fetchSemanticsNodes()
                    .isEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag(tag)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun createLockedAuthSession(pin: String): VaultAuthSessionManager =
        VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockVaultWithBiometricSuccess()
            configureVaultPin(pin.toCharArray())
            lockSession()
        }
}
