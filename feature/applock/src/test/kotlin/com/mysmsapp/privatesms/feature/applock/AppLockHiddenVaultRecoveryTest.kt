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

    @Test
    fun appLockRoute_recoverHiddenVaultAccess_pinOnlyOpensRecoverySheetRejectsDecoyAndRestoresWithPrimaryPin() {
        var nowMillis = 10_000L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                configureDecoyVaultPin("9999".toCharArray())
                setHideVaultEntryPoints(true)
                lockVaultSession()
            }
        val authenticator =
            RecordingBiometricAuthenticator(
                result = VaultBiometricAuthResult.Unavailable,
                availability = VaultBiometricAvailability.NO_HARDWARE,
            )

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

        // Tapping Recover opens AppLockPinSheetOverlay directly without prompting biometrics.
        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, authenticator.capturedRequests.size)
        composeRule.onNodeWithTag("app_lock_pin_sheet_overlay").assertIsDisplayed()
        composeRule.onNodeWithText("Restore Vault Access").assertIsDisplayed()

        // Entering the Decoy PIN fails verification, triggers throttling, and keeps Stealth Mode active.
        submitPinDigits("9999")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            authSession.failedAttempts.value == 1
        }
        composeRule.waitForIdle()
        assertTrue(authSession.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, authSession.vaultSessionMode.value)
        composeRule.onNodeWithText("Incorrect Vault PIN. Try again.").assertIsDisplayed()

        // Advance past throttle window and enter primary PIN -> restores visible entry points without unlocking Vault.
        nowMillis += authSession.remainingThrottleMillis(nowMillis) + 5_000L
        submitPinDigits("1234")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !authSession.isHideVaultEntryPointsEnabled.value
        }
        composeRule.waitForIdle()
        assertEquals(VaultSessionMode.LOCKED, authSession.vaultSessionMode.value)
        assertFalse(authSession.isUnlocked.value)
        composeRule.onNodeWithTag("app_lock_pin_sheet_overlay").assertDoesNotExist()
        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_CARD).assertDoesNotExist()
        composeRule
            .onNodeWithText("Visible Private Vault entry points restored in Inbox and Settings.")
            .assertIsDisplayed()
    }

    @Test
    fun appLockRoute_recoverHiddenVaultAccess_fallsBackToPinSheetWhenBiometricCancelledOrFailed() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2468".toCharArray())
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

        assertEquals(1, authenticator.capturedRequests.size)
        assertEquals("Use Vault PIN", authenticator.capturedRequests.single().negativeButtonText)
        composeRule.onNodeWithTag("app_lock_pin_sheet_overlay").assertIsDisplayed()
        composeRule
            .onNodeWithText("Biometric verification cancelled. Enter your Vault PIN to restore hidden Vault access.")
            .assertIsDisplayed()

        // Also verify Failed biometric result falls back to the recovery PIN sheet.
        authenticator.nextResult = VaultBiometricAuthResult.Failed(errorCode = 7, message = "Locked out")
        composeRule.onNodeWithTag("vault_pin_key_biometric").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Biometric verification failed. Enter your Vault PIN to restore hidden Vault access.")
            .assertIsDisplayed()

        submitPinDigits("2468")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !authSession.isHideVaultEntryPointsEnabled.value
        }
        composeRule.waitForIdle()
        assertEquals(VaultSessionMode.LOCKED, authSession.vaultSessionMode.value)
        assertFalse(authSession.isUnlocked.value)
        composeRule
            .onNodeWithText("Visible Private Vault entry points restored in Inbox and Settings.")
            .assertIsDisplayed()
    }

    @Test
    fun appLockRoute_recoverHiddenVaultAccess_showsErrorBannerWhenNeitherBiometricsNorPinAvailable() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                setHideVaultEntryPoints(true)
                lockVaultSession()
            }
        val authenticator =
            RecordingBiometricAuthenticator(
                result = VaultBiometricAuthResult.Unavailable,
                availability = VaultBiometricAvailability.NO_HARDWARE,
            )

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
        composeRule.onNodeWithTag("app_lock_pin_sheet_overlay").assertDoesNotExist()
        composeRule.onNodeWithTag(AppLockTestTags.FEEDBACK_BANNER).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Biometric or device credential verification is unavailable. " +
                    "Enable a device screen lock to recover hidden Vault access.",
            ).assertIsDisplayed()
    }

    private fun submitPinDigits(digits: String) {
        digits.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performClick()
    }

    private class RecordingBiometricAuthenticator(
        result: VaultBiometricAuthResult,
        private val availability: VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE,
    ) : VaultBiometricAuthenticator {
        var nextResult: VaultBiometricAuthResult = result
        val capturedRequests = mutableListOf<VaultBiometricPromptRequest>()

        override fun checkAvailability(
            context: Context,
            allowDeviceCredentialFallback: Boolean,
        ): VaultBiometricAvailability = availability

        override fun authenticate(
            activity: Activity,
            request: VaultBiometricPromptRequest,
            onResult: (VaultBiometricAuthResult) -> Unit,
        ) {
            capturedRequests += request
            onResult(nextResult)
        }
    }
}
