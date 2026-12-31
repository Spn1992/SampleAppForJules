package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.flow.Flow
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class WaveK10VaultFeedbackAndLockedQueriesTest {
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
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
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
    fun privateVaultDetailActions_showInPlaceSnackbarWithoutLeavingStaleHubBanner() {
        val provider = UiTestTelephonyProvider()
        val sms1 = provider.seedSms("+919811100011", "Vault note 1")
        val sms2 = provider.seedSms("+919811100022", "Vault note 2")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("k10_vault_detail"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val (id1, id2) =
            runBlocking {
                reconciler.reconcileWithProvider()
                val v1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
                val v2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
                stateMachine.lockToVault(listOf(v1, v2))
                v1 to v2
            }

        setVaultRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("unvault_btn_$id1").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("trash_vault_btn_$id2").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("unvault_btn_$id1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_confirm_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Conversation restored to your standard inbox.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Conversation restored to your standard inbox.").assertIsDisplayed()

        composeRule.onNodeWithTag("trash_vault_btn_$id2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Moved private message to encrypted Recycle Bin.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Moved private message to encrypted Recycle Bin.").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_status_banner").fetchSemanticsNodes().size)
    }

    @Test
    fun recycleBinDetailActions_showInPlaceSnackbarWithoutLeavingStaleHubBanner() {
        val provider = UiTestTelephonyProvider()
        val sms1 = provider.seedSms("Parcel Express", "Trashed delivery 1")
        val sms2 = provider.seedSms("City Gym", "Trashed gym pass 2")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("k10_bin_detail"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val (id1, id2) =
            runBlocking {
                reconciler.reconcileWithProvider()
                val t1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
                val t2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
                stateMachine.moveToTrash(listOf(t1, t2))
                t1 to t2
            }

        setVaultRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("restore_inbox_btn_$id1").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("restore_vault_btn_$id2").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("restore_inbox_btn_$id1").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Message restored to your standard inbox.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Message restored to your standard inbox.").assertIsDisplayed()

        composeRule.onNodeWithTag("restore_vault_btn_$id2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Message restored to Private Vault.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Message restored to Private Vault.").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_status_banner").fetchSemanticsNodes().size)
    }

    @Test
    fun hubStatusAndAuthBanners_areDismissibleAndPreserveLiveRegionSemantics() {
        var statusMsg by mutableStateOf<String?>("Default SMS status: Active")
        var authMsg by mutableStateOf<String?>("Unlock Private Vault to purge private Recycle Bin items.")
        val emptyInventory =
            VaultTrashInventory(
                vaultConversationCount = 0,
                vaultMessageCount = 0,
                vaultMmsPhotoCount = 0,
                isVaultBiometricLocked = true,
                recycleBinMessageCount = 0,
                recycleBinMmsCount = 0,
                recycleBinLeadItemTitle = null,
                hiddenThreads = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinScreen(
                        inventory = emptyInventory,
                        statusMessage = statusMsg,
                        statusSeverity = AccessibleStatusBannerSeverity.Info,
                        onDismissStatusMessage = { statusMsg = null },
                        authFeedbackMessage = authMsg,
                        onDismissAuthFeedback = { authMsg = null },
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
        composeRule.waitForIdle()

        assertDismissibleBannerLiveRegion(
            bannerTag = "vault_status_banner",
            messageText = "Default SMS status: Active",
            liveRegionMode = LiveRegionMode.Polite,
            dismissTag = "vault_status_banner_dismiss",
        )
        assertDismissibleBannerLiveRegion(
            bannerTag = "vault_hub_auth_feedback_banner",
            messageText = "Unlock Private Vault to purge private Recycle Bin items.",
            liveRegionMode = LiveRegionMode.Assertive,
            dismissTag = "vault_hub_auth_feedback_dismiss",
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_status_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_hub_auth_feedback_banner").assertDoesNotExist()
    }

    private fun assertDismissibleBannerLiveRegion(
        bannerTag: String,
        messageText: String,
        liveRegionMode: LiveRegionMode,
        dismissTag: String,
    ) {
        composeRule
            .onNodeWithTag(bannerTag)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText(messageText)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, liveRegionMode))
        composeRule
            .onNodeWithTag(dismissTag)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
    }

    @Test
    fun hubEmptyRecycleBin_lockedOnlyVaultTrash_promptsAuthAndResumesConfirmAfterBiometricUnlock() {
        val provider = UiTestTelephonyProvider()
        val vaultSms1 = provider.seedSms("Private Attorney", "Draft 1")
        val vaultSms2 = provider.seedSms("Dr. Rao", "Lab 2")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("k10_locked_purge_bio"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)

        runBlocking {
            reconciler.reconcileWithProvider()
            val v1 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSms1)!!.messageMetaId
            val v2 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSms2)!!.messageMetaId
            stateMachine.lockToVault(listOf(v1, v2))
            stateMachine.moveToTrash(listOf(v1, v2))
        }

        setVaultRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        // Step 1: While locked with only vault-originated trash, Hub masks counts to 0 and disables Empty Bin (no leak).
        composeRule.onNodeWithText("0 messages · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithTag("empty_recycle_bin_button").assertIsNotEnabled()
        assertEquals(0, fakeBiometric.invocationCount)
        assertFalse(authSession.isUnlocked.value)
        assertEquals(0, composeRule.onAllNodesWithTag(DestructiveActionDialogTestTags.DIALOG).fetchSemanticsNodes().size)
        assertEquals(2, runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size })

        // Step 2: Unlock Private Vault via biometric -> Hub unmasks count and Empty Bin opens confirmation dialog.
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        fakeBiometric.nextResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)
        composeRule.onNodeWithTag("nav_back_button").performClick()
        waitForTextPresent("2 messages · Auto-purges in 30 days")
        composeRule.onNodeWithText("2 messages · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithTag("empty_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Permanently delete 2 trashed messages? This action cannot be undone.")
            .assertIsDisplayed()
        assertEquals(2, runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size })

        // Step 3: Confirm deletion -> purges both unlocked Vault-trash items.
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).isEmpty() }
        }
    }

    @Test
    fun hubEmptyRecycleBin_lockedOnlyVaultTrash_resumesConfirmAfterPinUnlockWhenBiometricUnavailable() {
        val provider = UiTestTelephonyProvider()
        val vaultSms = provider.seedSms("Private Counsel", "Confidential note")
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("k10_locked_purge_pin"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2580".toCharArray())
                lockSession()
            }
        val fakeBiometric =
            FakeVaultBiometricAuthenticator(
                availability = VaultBiometricAvailability.NONE_ENROLLED,
                nextResult = VaultBiometricAuthResult.Unavailable,
            )

        runBlocking {
            reconciler.reconcileWithProvider()
            val v1 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSms)!!.messageMetaId
            stateMachine.lockToVault(listOf(v1))
            stateMachine.moveToTrash(listOf(v1))
        }

        setVaultRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        // While locked with only vault-originated trash, Hub masks counts to 0 and disables Empty Bin.
        composeRule.onNodeWithText("0 messages · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithTag("empty_recycle_bin_button").assertIsNotEnabled()

        // Unlock Private Vault via PIN when biometrics are unavailable, then return to Hub and purge.
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Enter Vault PIN").assertIsDisplayed()

        listOf('2', '5', '8', '0').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            authSession.isUnlocked.value
        }
        composeRule.onNodeWithTag("nav_back_button").performClick()
        waitForTextPresent("1 message · Auto-purges in 30 days")
        composeRule.onNodeWithText("1 message · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithTag("empty_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("Permanently delete 1 trashed message? This action cannot be undone.")
            .assertIsDisplayed()

        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).isEmpty() }
        }
    }

    @Test
    fun defaultSmsOffboarding_pickerLaunchFailure_showsDismissibleErrorBannerInPlaceOnVaultRoute() {
        val provider = UiTestTelephonyProvider()
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("k10_picker_fail"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        setVaultRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
            onLaunchSystemDefaultSmsPicker = { false },
        )

        composeRule.onNodeWithTag("restore_or_backup_before_switching_button").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("offboarding_confirm_restore_and_switch_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("offboarding_confirm_restore_and_switch_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("vault_status_banner").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule
            .onNodeWithTag("vault_status_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Open Android Settings > Apps > Default apps to change your SMS app.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        composeRule.onNodeWithTag("vault_status_banner_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_status_banner").assertDoesNotExist()
    }

    @Test
    fun lockedVaultRoute_usesAggregateCountsAndAvoidsUnboundedHiddenRowQueriesWhileLocked() {
        val provider = UiTestTelephonyProvider()
        val vaultSms = provider.seedSms("Secret Contact", "Top secret vault message")
        val vaultTrashSms = provider.seedSms("Private Attorney", "Trashed private message")
        val standardTrashSms = provider.seedSms("Parcel Express", "Standard trashed delivery")
        val baseDao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("k10_locked_queries"), EphemeralAesGcmKeyWrapper())
        val setupStateMachine = VaultTrashStateMachine(baseDao, provider, crypto)
        val reconciler = TelephonySyncReconciler(baseDao, provider, setupStateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled)

        runBlocking {
            reconciler.reconcileWithProvider()
            val v1 = baseDao.findByProviderMessage(MessageProtocol.SMS, vaultSms)!!.messageMetaId
            val vt1 = baseDao.findByProviderMessage(MessageProtocol.SMS, vaultTrashSms)!!.messageMetaId
            val st1 = baseDao.findByProviderMessage(MessageProtocol.SMS, standardTrashSms)!!.messageMetaId
            setupStateMachine.lockToVault(listOf(v1, vt1))
            setupStateMachine.moveToTrash(listOf(vt1, st1))
        }

        val recordingDao = RecordingVaultTrashDao(baseDao)
        val stateMachine = VaultTrashStateMachine(recordingDao, provider, crypto)

        setVaultRouteContent(
            stateMachine = stateMachine,
            dao = recordingDao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        // Hub masks exact Vault and vault-originated trash counts while locked and avoids unbounded hidden row queries.
        waitForTextPresent("1 message · Auto-purges in 30 days")
        composeRule.onNodeWithText("Protected · Authenticate to view items").assertIsDisplayed()
        composeRule.onNodeWithText("1 conversation · 0 MMS photos").assertDoesNotExist()
        composeRule.onNodeWithText("1 message · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithText("2 messages · Auto-purges in 30 days").assertDoesNotExist()
        assertEquals(0, recordingDao.observeVaultCalls.get())
        assertEquals(0, recordingDao.observeTrashCalls.get())

        // Locked Private Vault does not load VAULT_OWNED rows.
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Authenticate to open Private Vault").assertIsDisplayed()
        assertEquals(0, recordingDao.observeVaultCalls.get())

        // Locked Recycle Bin loads only non-vault trash rows, hides locked vault counts, and never loads VAULT_OWNED rows.
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        waitForTextPresent("Parcel Express")
        composeRule.onNodeWithTag("recycle_bin_locked_vault_card").assertDoesNotExist()
        composeRule.onNodeWithText("1 locked Private Vault item").assertDoesNotExist()
        composeRule.onNodeWithText("Parcel Express").assertIsDisplayed()
        assertEquals(0, recordingDao.observeVaultCalls.get())
        assertEquals(0, recordingDao.observeTrashCalls.get())

        // Emptying Recycle Bin while locked uses non-vault IDs + aggregate counts, never getMessagesByState(TRASH_OWNED).
        composeRule.onNodeWithTag("bin_review_empty_all_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { baseDao.getMessagesByState(MessageStorageState.TRASH_OWNED).size == 1 }
        }
        assertEquals(0, recordingDao.getByStateCalls.get())
    }

    private fun setVaultRouteContent(
        stateMachine: VaultTrashStateMachine,
        dao: VaultTrashDao,
        authSession: VaultAuthSessionManager,
        fakeBiometric: FakeVaultBiometricAuthenticator,
        onLaunchSystemDefaultSmsPicker: () -> Boolean = { true },
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = dao,
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = onLaunchSystemDefaultSmsPicker,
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

    private fun waitForTextPresent(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}

private class RecordingVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    val observeVaultCalls = AtomicInteger(0)
    val observeTrashCalls = AtomicInteger(0)
    val getByStateCalls = AtomicInteger(0)

    override fun observeMessagesByState(state: MessageStorageState): Flow<List<MessageMetaEntity>> {
        when (state) {
            MessageStorageState.VAULT_OWNED -> observeVaultCalls.incrementAndGet()
            MessageStorageState.TRASH_OWNED -> observeTrashCalls.incrementAndGet()
            else -> Unit
        }
        return delegate.observeMessagesByState(state)
    }

    override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
        getByStateCalls.incrementAndGet()
        return delegate.getMessagesByState(state)
    }
}
