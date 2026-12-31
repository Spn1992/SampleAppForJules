package com.mysmsapp.privatesms.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1282VaultManualLockClipboardTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val setupRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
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
            .around(setupRule)
            .around(composeRule)

    @Before
    fun setUp() {
        SensitiveClipboardCopier.clearTrackedSensitiveClipboard(ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() {
        SensitiveClipboardCopier.clearTrackedSensitiveClipboard(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun manualLockVaultNow_clearsTrackedSensitiveClipboardImmediately() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(ClipboardManager::class.java)!!
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
            }
        mountPrivateVaultRoute(context, authSession)

        assertTrue(
            SensitiveClipboardCopier.copyText(
                context = context,
                label = "Private Vault",
                text = "vault-sensitive-note",
                isSensitive = true,
                autoClearDelaySeconds = 60,
                clearScheduler = { _, _ -> },
            ),
        )
        assertEquals(
            "vault-sensitive-note",
            clipboardManager.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )

        composeRule.onNodeWithTag("private_vault_lock_now_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertFalse(authSession.isUnlocked.value)
        assertNull(clipboardManager.primaryClip)
    }

    @Test
    fun manualLockVaultNow_preservesUnrelatedClipboardContent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(ClipboardManager::class.java)!!
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
            }
        mountPrivateVaultRoute(context, authSession)

        assertTrue(
            SensitiveClipboardCopier.copyText(
                context = context,
                label = "Private Vault",
                text = "vault-sensitive-note",
                isSensitive = true,
                autoClearDelaySeconds = 60,
                clearScheduler = { _, _ -> },
            ),
        )
        // Simulate another app replacing the clipboard before manual lock
        clipboardManager.setPrimaryClip(ClipData.newPlainText("Other App", "unrelated-external-clip"))

        composeRule.onNodeWithTag("private_vault_lock_now_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertFalse(authSession.isUnlocked.value)
        assertEquals(
            "unrelated-external-clip",
            clipboardManager.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
    }

    @Test
    fun backgroundOnStopLock_preservesTrackedSensitiveClipboardForCrossAppPaste() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(ClipboardManager::class.java)!!
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
            }
        mountPrivateVaultRoute(context, authSession)

        assertTrue(
            SensitiveClipboardCopier.copyText(
                context = context,
                label = "Private Vault",
                text = "vault-paste-window-secret",
                isSensitive = true,
                autoClearDelaySeconds = 60,
                clearScheduler = { _, _ -> },
            ),
        )

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.waitForIdle()

        assertFalse(authSession.isUnlocked.value)
        assertEquals(
            "vault-paste-window-secret",
            clipboardManager.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
    }

    private fun mountPrivateVaultRoute(
        context: Context,
        authSession: VaultAuthSessionManager,
    ) {
        val provider = UiTestTelephonyProvider()
        val dao = db.vaultTrashDao()
        val crypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder("vault_manual_lock_${System.nanoTime()}"),
                EphemeralAesGcmKeyWrapper(),
            )
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val roleController = DefaultSmsRoleController(context)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        composeRule.setContent {
            MySmsTheme {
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
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("manage_vault_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_lock_now_btn").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
