package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultSessionMode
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AppLockHiddenVaultRecoveryTest {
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

    @Test
    fun appLockRoute_hidesRecoveryCardWhenStealthEntryIsDisabled() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = RecordingBiometricAuthenticator(VaultBiometricAuthResult.Succeeded),
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_CARD).assertDoesNotExist()
    }

    @Test
    fun appLockRoute_recoverHiddenVaultAccess_requiresBiometricWithDeviceCredentialFallbackAndRestoresVisibility() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                setHideVaultEntryPoints(true)
                lockVaultSession()
            }
        val authenticator = RecordingBiometricAuthenticator(VaultBiometricAuthResult.Succeeded)

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = authenticator,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, authenticator.capturedRequests.size)
        assertTrue(authenticator.capturedRequests.single().allowDeviceCredentialFallback)
        assertFalse(authSession.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, authSession.vaultSessionMode.value)
        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_CARD).assertDoesNotExist()
        composeRule
            .onNodeWithText("Visible Private Vault entry points restored in Inbox and Settings.")
            .assertIsDisplayed()
    }

    @Test
    fun appLockRoute_recoverHiddenVaultAccess_preservesStealthModeWhenBiometricCancelledOrFailed() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                setHideVaultEntryPoints(true)
                lockVaultSession()
            }
        val authenticator = RecordingBiometricAuthenticator(VaultBiometricAuthResult.Cancelled)

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = authenticator,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(authSession.isHideVaultEntryPointsEnabled.value)
        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_CARD).assertExists()
        composeRule.onNodeWithText("Verification cancelled. Hidden Vault entry remains active.").assertIsDisplayed()
    }

    private class RecordingBiometricAuthenticator(
        private val result: VaultBiometricAuthResult,
    ) : VaultBiometricAuthenticator {
        val capturedRequests = mutableListOf<VaultBiometricPromptRequest>()

        override fun checkAvailability(
            context: Context,
            allowDeviceCredentialFallback: Boolean,
        ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

        override fun authenticate(
            activity: Activity,
            request: VaultBiometricPromptRequest,
            onResult: (VaultBiometricAuthResult) -> Unit,
        ) {
            capturedRequests += request
            onResult(result)
        }
    }
}
