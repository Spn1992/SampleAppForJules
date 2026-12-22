package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class VaultPinBootstrapHardeningUiTest {
    private lateinit var db: PrivateSmsDatabase

    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val databaseRule =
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

    @get:Rule(order = 2)
    val composeRule = createComposeRule()

    @get:Rule(order = 3)
    val tempFolder = TemporaryFolder()

    @Test
    fun unloadedRoomState_failsClosedAndBlocksInitialPinBootstrap() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val unloadedDao = UnloadedRoomFlowsDao(db.vaultTrashDao())
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("unloaded_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(unloadedDao, provider, crypto)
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
                        dao = unloadedDao,
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = { true },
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
        assertFalse(authSession.isPinConfigured.value)
        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithTag("vault_auth_feedback_banner").assertIsDisplayed()
    }

    @Test
    fun vaultOriginatedRecycleBinItem_blocksInitialPinBootstrapAndSurfacesFeedbackWhenBiometricsUnavailable() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        setUpVaultOriginatedTrashRoute(
            folderName = "vault_trash_bootstrap_files",
            sender = "+919855500001",
            body = "Vault item moved to Recycle Bin",
            authSession = authSession,
        )

        // 1. Private Vault must block initial PIN bootstrap because vault-originated trash exists
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithText("Create Vault PIN").fetchSemanticsNodes().size)
        assertFalse(authSession.isPinConfigured.value)
        composeRule.onNodeWithTag("vault_auth_feedback_banner").assertIsDisplayed()

        // 2. Recycle Bin hides vault-originated trash while locked (plausible deniability: empty state, no unlock card)
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_empty_state").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("recycle_bin_locked_vault_card").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("recycle_bin_unlock_vault_btn").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_sheet").fetchSemanticsNodes().size)

        // 3. Tapping "Unlock with biometrics" on Offboarding while biometrics unavailable and no PIN -> visible feedback
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("restore_or_backup_before_switching_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offboarding_unlock_biometric_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offboarding_auth_feedback").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_sheet").fetchSemanticsNodes().size)
    }

    @Test
    fun unavailableBiometricsWithConfiguredPin_opensPinSheetOnRecycleBinAndOffboarding() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2468".toCharArray())
                lockSession()
            }
        setUpVaultOriginatedTrashRoute(
            folderName = "vault_trash_pin_fallback_files",
            sender = "+919855500002",
            body = "Vault trash with configured PIN",
            authSession = authSession,
        )

        // 1. On Offboarding, tapping Unlock with unavailable biometrics opens Enter Vault PIN sheet
        composeRule
            .onNodeWithTag("restore_or_backup_before_switching_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offboarding_unlock_biometric_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()

        // 2. On Recycle Bin while locked, vault-originated trash is masked; unlocking via Offboarding PIN reveals it
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_empty_state").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("recycle_bin_locked_vault_card").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        listOf('2', '4', '6', '8').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            authSession.isUnlocked.value
        }
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)
    }

    private fun setUpVaultOriginatedTrashRoute(
        folderName: String,
        sender: String,
        body: String,
        authSession: VaultAuthSessionManager,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val smsId = provider.seedSms(sender, body)
        val dao = db.vaultTrashDao()
        val crypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder(folderName),
                EphemeralAesGcmKeyWrapper(),
            )
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val fakeBiometric =
            FakeVaultBiometricAuthenticator(
                availability = VaultBiometricAvailability.NONE_ENROLLED,
                nextResult = VaultBiometricAuthResult.Unavailable,
            )

        runBlocking {
            reconciler.reconcileWithProvider()
            val metaId = dao.findByProviderMessage(MessageProtocol.SMS, smsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(metaId))
            stateMachine.moveToTrash(listOf(metaId))
        }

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
                        onLaunchSystemDefaultSmsPicker = { true },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private class UnloadedRoomFlowsDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        override fun observeMessagesByState(state: MessageStorageState): Flow<List<MessageMetaEntity>> = emptyFlow()

        override fun observeVaultTrashInventoryMetrics(): Flow<VaultTrashInventoryMetrics> = emptyFlow()
    }
}
