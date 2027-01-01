package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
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
class WaveN1336BiometricPolicyUiTest {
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
    fun recoverHiddenVaultAccess_whenBiometricUnlockDisabled_opensPinSheetDirectlyAndHidesBiometricButton() {
        var nowMillis = 20_000L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                pbkdf2Iterations = 10_000,
            ).apply {
                configureVaultPin("123456".toCharArray(), hasExistingProtectedVaultItems = false)
                configureDecoyVaultPin("999999".toCharArray())
                setHideVaultEntryPoints(true)
                setBiometricUnlockEnabled(false)
                lockSession()
            }
        val authenticator = AvailableRecordingAuthenticator()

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

        assertEquals(0, authenticator.capturedRequests.size)
        composeRule.onNodeWithTag("app_lock_pin_sheet_overlay").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)

        composeRule.submitSheetPin("999999")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.failedAttempts.value == 1 }
        assertTrue(authSession.isHideVaultEntryPointsEnabled.value)

        nowMillis += authSession.remainingThrottleMillis(nowMillis) + 2_000L
        composeRule.submitSheetPin("123456")
        composeRule.waitUntil(timeoutMillis = 5_000L) { !authSession.isHideVaultEntryPointsEnabled.value }
        composeRule.waitForIdle()

        assertEquals(0, authenticator.capturedRequests.size)
        assertEquals(VaultSessionMode.LOCKED, authSession.vaultSessionMode.value)
        assertFalse(authSession.isUnlocked.value)
        composeRule
            .onNodeWithText("Visible Private Vault entry points restored in Inbox and Settings.")
            .assertIsDisplayed()
    }

    @Test
    fun reEnableBiometricUnlock_withConfiguredPinAndAppLockDisabled_requiresPinViaAtomicHelper() {
        var nowMillis = 50_000L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                pbkdf2Iterations = 10_000,
            ).apply {
                configureVaultPin("7391".toCharArray(), hasExistingProtectedVaultItems = false)
                setAppLockEnabled(false)
                setBiometricUnlockEnabled(false)
                lockSession()
            }
        val authenticator = AvailableRecordingAuthenticator()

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

        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertFalse(authSession.isBiometricUnlockEnabled.value)
        assertEquals(0, authenticator.capturedRequests.size)
        composeRule.onNodeWithTag("app_lock_pin_sheet_overlay").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)

        composeRule.submitSheetPin("1111")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.failedAttempts.value == 1 }
        assertFalse(authSession.isBiometricUnlockEnabled.value)

        nowMillis += authSession.remainingThrottleMillis(nowMillis) + 2_000L
        composeRule.submitSheetPin("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isBiometricUnlockEnabled.value }
        composeRule.waitForIdle()

        assertTrue(authSession.isBiometricUnlockEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, authSession.vaultSessionMode.value)
        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithText("Biometric unlock enabled for App Lock.").assertIsDisplayed()
    }
}

private fun AndroidComposeTestRule<ActivityScenarioRule<FragmentActivity>, FragmentActivity>.submitSheetPin(digits: String) {
    digits.forEach { digit ->
        onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
    }
    onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
    waitForIdle()
}

private class AvailableRecordingAuthenticator : VaultBiometricAuthenticator {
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
        onResult(VaultBiometricAuthResult.Succeeded)
    }
}
