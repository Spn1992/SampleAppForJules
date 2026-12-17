package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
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
class WaveAk4AppLockTest {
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
    fun appLockScreen_configuredPinShowsChangePinAndRotatesAfterCurrentPinVerification() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                lockSession()
            }
        val pinOnlyAuthenticator =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.NONE_ENROLLED

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    onResult(VaultBiometricAuthResult.Unavailable)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = pinOnlyAuthenticator,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Button remains visible as "Change Vault PIN" when already configured
        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Change Vault PIN").assertIsDisplayed()
        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performClick()
        composeRule.waitForIdle()

        // Enter current PIN (1234) and submit
        enterAndSubmitPin("1234")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithText("Create", substring = true, ignoreCase = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        // Enter new PIN (5678) and confirm new PIN (5678)
        enterAndSubmitPin("5678")
        composeRule.waitForIdle()
        enterAndSubmitPin("5678")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("vault_pin_sheet").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Vault PIN saved for App Lock and Private Vault.")
            .assertIsDisplayed()

        // Verify new PIN unlocks and old PIN no longer unlocks
        authSession.lockSession()
        assertTrue(
            "New PIN 5678 must unlock (configured=${authSession.isPinConfigured.value})",
            authSession.unlockVaultWithPin("5678".toCharArray()),
        )
        authSession.lockSession()
        assertFalse(
            "Old PIN 1234 must no longer unlock",
            authSession.unlockVaultWithPin("1234".toCharArray()),
        )
    }

    @Test
    fun appLockGateOverlay_autoPromptsBiometricOnceWithoutCancelLoop() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        var promptCount = 0
        val cancellingBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    promptCount++
                    onResult(VaultBiometricAuthResult.Cancelled)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                AppLockGateOverlay(
                    appName = "PrivateSMS",
                    authSessionManager = authSession,
                    biometricAuthenticator = cancellingBiometric,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals("Auto-prompt must fire once and not loop on cancel", 1, promptCount)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_BIOMETRIC_BTN).assertIsDisplayed()
    }

    @Test
    fun appLockGateOverlay_pinOnlyDeviceHidesBiometricButtonAndOpensPinSheet() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        var biometricCalls = 0
        val pinOnlyBiometric =
            object : VaultBiometricAuthenticator {
                override fun checkAvailability(
                    context: Context,
                    allowDeviceCredentialFallback: Boolean,
                ): VaultBiometricAvailability = VaultBiometricAvailability.NONE_ENROLLED

                override fun authenticate(
                    activity: Activity,
                    request: VaultBiometricPromptRequest,
                    onResult: (VaultBiometricAuthResult) -> Unit,
                ) {
                    biometricCalls++
                    onResult(VaultBiometricAuthResult.Unavailable)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                AppLockGateOverlay(
                    appName = "PrivateSMS",
                    authSessionManager = authSession,
                    biometricAuthenticator = pinOnlyBiometric,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals("Biometric prompt must not be invoked on PIN-only device", 0, biometricCalls)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        composeRule.onNodeWithTag(AppLockTestTags.GATE_BIOMETRIC_BTN).assertDoesNotExist()
        composeRule.onNodeWithTag(AppLockTestTags.GATE_PIN_BTN).assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
    }

    private fun enterAndSubmitPin(digits: String) {
        digits.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
    }
}
