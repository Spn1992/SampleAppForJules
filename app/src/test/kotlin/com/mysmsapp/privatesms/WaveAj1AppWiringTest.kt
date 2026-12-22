package com.mysmsapp.privatesms

import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseResetResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAj1AppWiringTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun databaseRecoveryOverlay_requiresExplicitConfirmation_handlesFailure_andShowsRestartOnSuccess() {
        var recoveryState by mutableStateOf<DatabaseKeyRecoveryState>(
            DatabaseKeyRecoveryState.KeyUnwrapFailed(
                reason = DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING,
                existingDatabasePreserved = true,
                preservedDatabasePath = "/data/user/0/app/databases/privatesms_encrypted.db",
                message = "Keystore alias was cleared.",
            ),
        )
        var resetAttempts = 0
        var restartClicked = false

        composeRule.setContent {
            MySmsTheme {
                DatabaseRecoveryOverlay(
                    recoveryState = recoveryState,
                    onConfirmReset = {
                        resetAttempts += 1
                        if (resetAttempts == 1) {
                            DatabaseResetResult.Failed(message = "Temporary I/O lock error")
                        } else {
                            recoveryState =
                                DatabaseKeyRecoveryState.ResetCompleted(
                                    removedDatabaseFiles = listOf("privatesms_encrypted.db"),
                                    newWrappingKeyVersion = 2,
                                    resetAtEpochMillis = 1_700_000_000_000L,
                                )
                            DatabaseResetResult.Success(
                                removedDatabaseFiles = listOf("privatesms_encrypted.db"),
                                newWrappingKeyVersion = 2,
                                newWrappingKeyAlias = "privatesms_sqlcipher_wrapping_key_v2",
                            )
                        }
                    },
                    onContinueTemporarySession = {},
                    onRestartApp = { restartClicked = true },
                )
            }
        }

        // Recovery overlay must enforce FLAG_SECURE and display reason without auto-resetting.
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.OVERLAY).assertIsDisplayed()
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.FAILURE_REASON).assertIsDisplayed()
        assertEquals(0, resetAttempts)

        // Clicking Reset opens confirmation dialog; still no reset until confirmed.
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.RESET_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        assertEquals(0, resetAttempts)

        // First confirmation fails -> displays actionable error message.
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.CONFIRM_RESET_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, resetAttempts)
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.ERROR_MESSAGE).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Temporary I/O lock error").performScrollTo().assertIsDisplayed()

        // Retry succeeds -> transitions to ResetCompleted with Restart CTA.
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.RESET_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.CONFIRM_RESET_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, resetAttempts)
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.RESET_COMPLETED_CARD).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.RESTART_APP_BUTTON).performScrollTo().performClick()
        assertTrue(restartClicked)
    }

    @Test
    fun appSecurityPreferencesStore_persistsOtpClipboardAutoClearSecondsAcrossRestarts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context
            .getSharedPreferences(
                SharedPreferencesAppSecurityPreferencesStore.PREFS_NAME,
                Context.MODE_PRIVATE,
            ).edit()
            .clear()
            .commit()

        val store = SharedPreferencesAppSecurityPreferencesStore(context, Dispatchers.Unconfined)
        assertEquals(0, store.otpClipboardAutoClearSeconds.value)

        store.setOtpClipboardAutoClearSeconds(120)
        assertEquals(120, store.otpClipboardAutoClearSeconds.value)

        val reloaded = SharedPreferencesAppSecurityPreferencesStore(context, Dispatchers.Unconfined)
        assertEquals(120, reloaded.otpClipboardAutoClearSeconds.value)

        // Negative values clamp safely to 0
        reloaded.setOtpClipboardAutoClearSeconds(-15)
        assertEquals(0, reloaded.otpClipboardAutoClearSeconds.value)
    }

    @Test
    fun wholeAppFlagSecureCallback_updatesWindowImmediately_andPreservesScreenLevelTokens() {
        val prefsStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        var vaultTokenActive by mutableStateOf(false)

        composeRule.setContent {
            val wholeAppEnabled by prefsStore.wholeAppFlagSecureEnabled.collectAsStateWithLifecycle()
            FlagSecureScreenEffect(enabled = wholeAppEnabled)
            FlagSecureScreenEffect(enabled = vaultTokenActive)
        }
        composeRule.waitForIdle()

        val window = composeRule.activity.window
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))

        // Simulate SettingsRoute onWholeAppFlagSecureChanged(true)
        prefsStore.setWholeAppFlagSecureEnabled(true)
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Activate a screen-level FLAG_SECURE token (e.g. Vault)
        vaultTokenActive = true
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Turning off whole-app FLAG_SECURE must keep FLAG_SECURE active while Vault token is held
        prefsStore.setWholeAppFlagSecureEnabled(false)
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        vaultTokenActive = false
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))
    }

    @Test
    fun mainActivityWiring_connectsAllFiveWaveAj1Requirements() {
        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")
        val mainActivitySource =
            File(repoRoot, "app/src/main/kotlin/com/mysmsapp/privatesms/MainActivity.kt").readText()
        val appGradleSource = File(repoRoot, "app/build.gradle.kts").readText()

        // 1. SQLCipher recovery controller wired in MainActivity
        assertTrue(mainActivitySource.contains("lateinit var databaseRecoveryController: DatabaseRecoveryController"))
        assertTrue(mainActivitySource.contains("DatabaseRecoveryOverlay("))

        // 2. Whole-app FLAG_SECURE callback + store reconciliation wired
        val settingsBlock =
            mainActivitySource
                .substringAfter("composable(AppRoutes.SETTINGS)")
                .substringBefore("composable(AppRoutes.APP_LOCK)")
        assertTrue(
            "MainActivity SettingsRoute must pass onWholeAppFlagSecureChanged",
            settingsBlock.contains("onWholeAppFlagSecureChanged ="),
        )
        assertTrue(
            "MainActivity SettingsRoute must pass onOtpClipboardAutoClearSecondsChanged",
            settingsBlock.contains("onOtpClipboardAutoClearSecondsChanged ="),
        )

        // 3. Licensee bundleAndroidAsset enabled in app/build.gradle.kts
        assertTrue(
            "app/build.gradle.kts must enable Licensee bundleAndroidAsset",
            appGradleSource.contains("bundleAndroidAsset.set(true)"),
        )

        // 4. OTP clipboard auto-clear delay wired to SensitiveClipboardCopier.copyOtp
        assertTrue(mainActivitySource.contains("autoClearDelaySeconds = otpClipboardAutoClearSeconds"))

        // 5. MainActivity delegates to ConversationHostContent, which wires onToggleSignatureEnabled
        val conversationHostContentSource =
            File(repoRoot, "app/src/main/kotlin/com/mysmsapp/privatesms/ConversationHostContent.kt").readText()
        assertTrue(mainActivitySource.contains("ConversationHostContent("))
        assertTrue(conversationHostContentSource.contains("onToggleSignatureEnabled = conversationViewModel::setSignatureEnabled"))
    }

    @Test
    fun copyConversationMessageToClipboard_autoClearsOtpMessages_andPreservesNonOtpMessages() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)!!

        // OTP message honors configured auto-clear delay
        assertTrue(
            copyConversationMessageToClipboard(
                context = context,
                label = "Message",
                messageBody = "Your OTP is 482910. Valid for 10 minutes.",
                isOtp = true,
                otpClipboardAutoClearSeconds = 30,
            ),
        )
        assertEquals(
            "Your OTP is 482910. Valid for 10 minutes.",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        ShadowLooper.idleMainLooper(30, TimeUnit.SECONDS)
        val afterOtpClear =
            clipboard.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
        assertTrue("Expected OTP message clipboard entry to be auto-cleared", afterOtpClear.isNullOrEmpty())

        // Non-OTP message does not auto-clear even when OTP auto-clear delay is configured
        assertTrue(
            copyConversationMessageToClipboard(
                context = context,
                label = "Message",
                messageBody = "See you at 7pm for dinner",
                isOtp = false,
                otpClipboardAutoClearSeconds = 30,
            ),
        )
        ShadowLooper.idleMainLooper(30, TimeUnit.SECONDS)
        assertEquals(
            "See you at 7pm for dinner",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
    }
}
