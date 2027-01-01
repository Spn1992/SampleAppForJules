package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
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
class AppLockScreenAndGateTest {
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
    fun appLockSettings_enablesAndRequiresAuthToDisable() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                lockSession()
            }
        var biometricResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Cancelled
        val fakeBiometric =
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
                    onResult(biometricResult)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = fakeBiometric,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertFalse(authSession.isAppLockEnabled.value)

        // Enable whole-app lock
        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppLockEnabled.value)

        // Attempt to disable with cancelled biometric -> must remain enabled and offer PIN fallback sheet
        biometricResult = VaultBiometricAuthResult.Cancelled
        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppLockEnabled.value)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AppLockTestTags.FEEDBACK_BANNER).assertIsDisplayed()

        // Attempt to disable with biometric unavailable -> falls back to PIN sheet, valid PIN disables
        biometricResult = VaultBiometricAuthResult.Unavailable
        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        listOf('7', '3', '9', '1').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !authSession.isAppLockEnabled.value
        }
        composeRule.waitForIdle()
        assertFalse(authSession.isAppLockEnabled.value)
        assertFalse(authSession.isUnlocked.value)

        // Re-enable and disable via biometric -> must also keep Private Vault locked
        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppLockEnabled.value)

        biometricResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        assertFalse(authSession.isAppLockEnabled.value)
        assertFalse(authSession.isUnlocked.value)
    }

    @Test
    fun appLockGateOverlay_blocksContentWithFlagSecure_throttlesWrongPin_andRelocksOnLockSession() {
        var now = 50_000_000L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2468".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        var biometricResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Cancelled
        val fakeBiometric =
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
                    onResult(biometricResult)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                val isAppLockEnabled by authSession.isAppLockEnabled.collectAsStateWithLifecycle()
                val isAppUnlocked by authSession.isAppUnlocked.collectAsStateWithLifecycle()
                Box(modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = "Sensitive Inbox Content",
                        modifier = Modifier.testTag("underlying_inbox_content"),
                    )
                    if (isAppLockEnabled && !isAppUnlocked) {
                        AppLockGateOverlay(
                            authSessionManager = authSession,
                            biometricAuthenticator = fakeBiometric,
                            appName = "PrivateSMS",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Cold start: gate is shown and FLAG_SECURE is active
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        composeRule.onNodeWithText("PrivateSMS Locked").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Biometric cancelled keeps gate locked
        composeRule.onNodeWithTag(AppLockTestTags.GATE_BIOMETRIC_BTN).performClick()
        composeRule.waitForIdle()
        assertFalse(authSession.isAppUnlocked.value)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_FEEDBACK).assertIsDisplayed()

        // Open Vault PIN fallback, enter wrong PIN -> throttled
        composeRule.onNodeWithTag(AppLockTestTags.GATE_PIN_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        listOf('1', '1', '1', '1').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            authSession.failedAttempts.value == 1
        }
        assertFalse(authSession.isAppUnlocked.value)
        assertTrue(authSession.isThrottled(now))

        // Advance clock past 2s throttle window, then unlock with correct PIN
        now += 3_000L
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !authSession.isThrottled(now)
        }
        listOf('2', '4', '6', '8').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            authSession.isAppUnlocked.value
        }
        composeRule.waitForIdle()
        assertFalse(authSession.isUnlocked.value)
        assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.GATE_OVERLAY).fetchSemanticsNodes().size)

        // Simulating MainActivity.onStop() -> lockSession() immediately restores the lock gate
        authSession.lockSession()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()

        // Unlocking App Lock via biometric must also keep Private Vault locked
        biometricResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag(AppLockTestTags.GATE_BIOMETRIC_BTN).performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppUnlocked.value)
        assertFalse(authSession.isUnlocked.value)
        assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.GATE_OVERLAY).fetchSemanticsNodes().size)
    }

    @Test
    fun appLockRoute_blocksEnablingWhenNoPinAndBiometricsUnavailable() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val unavailableBiometric =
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
                    biometricAuthenticator = unavailableBiometric,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()

        assertFalse(authSession.isAppLockEnabled.value)
        composeRule.onNodeWithTag(AppLockTestTags.FEEDBACK_BANNER).assertIsDisplayed()
    }

    @Test
    fun appLockRoute_requiresBiometricVerificationBeforePinCreationWhenProtectedItemsOrBiometricsExist() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        var biometricResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Cancelled
        var biometricPromptCount = 0
        val fakeBiometric =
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
                    biometricPromptCount += 1
                    onResult(biometricResult)
                }
            }

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = fakeBiometric,
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Cancelled biometric must NOT open PIN creation sheet
        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, biometricPromptCount)
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_sheet").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag(AppLockTestTags.FEEDBACK_BANNER).assertIsDisplayed()

        // Successful biometric unlocks and opens PIN creation sheet
        biometricResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, biometricPromptCount)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        // Tapping biometric key inside CONFIGURE_PIN sheet invokes authenticator (not a no-op)
        composeRule.onNodeWithTag("vault_pin_key_biometric").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(3, biometricPromptCount)

        // Create and confirm PIN
        listOf('4', '2', '4', '2').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        listOf('4', '2', '4', '2').forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            authSession.isPinConfigured.value
        }
        assertTrue(authSession.isPinConfigured.value)
        assertFalse(authSession.isUnlocked.value)
    }

    @Test
    fun appLockGateOverlay_consumesBackgroundTouchesAndInterceptsBackPress() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2468".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        val fakeBiometric =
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
                    onResult(VaultBiometricAuthResult.Cancelled)
                }
            }
        var underlyingClicks = 0

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    Button(
                        onClick = { underlyingClicks += 1 },
                        modifier =
                            Modifier
                                .align(Alignment.TopStart)
                                .testTag("underlying_action_btn"),
                    ) {
                        Text("Secret Action")
                    }
                    AppLockGateOverlay(
                        authSessionManager = authSession,
                        biometricAuthenticator = fakeBiometric,
                        appName = "PrivateSMS",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Tap at the top-left corner where the underlying button sits behind the lock gate
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).performTouchInput {
            click(Offset(24f, 24f))
        }
        composeRule.waitForIdle()
        assertEquals(0, underlyingClicks)

        // Pressing system Back while locked must not dismiss overlay or finish activity
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertFalse(composeRule.activity.isFinishing)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
    }

    private fun createUnavailableBiometric(onAuthenticate: () -> Unit = {}): VaultBiometricAuthenticator =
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
                onAuthenticate()
                onResult(VaultBiometricAuthResult.Unavailable)
            }
        }

    @Test
    fun appLockRoute_allowsInitialPinBootstrapWithoutBiometricsAndRemovesPassbookCopy() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        var biometricPromptCount = 0
        val unavailableBiometric = createUnavailableBiometric { biometricPromptCount += 1 }

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(
                    authSessionManager = authSession,
                    biometricAuthenticator = unavailableBiometric,
                    onBackClick = {},
                    hasExistingProtectedVaultItems = false,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodesWithText("Passbook", substring = true, ignoreCase = true).fetchSemanticsNodes().size)

        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, biometricPromptCount)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_pin_no_screen_lock_notice").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)

        repeat(2) {
            listOf('4', '2', '4', '2').forEach { digit ->
                composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
            }
            composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
            composeRule.waitForIdle()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isPinConfigured.value }

        assertTrue(authSession.isPinConfigured.value)
        composeRule.onNodeWithText("Vault PIN saved for App Lock and Private Vault.").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Passbook", substring = true, ignoreCase = true).fetchSemanticsNodes().size)

        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppLockEnabled.value)
    }

    @Test
    fun appLockRoute_blocksInitialPinBootstrapWhenProtectedVaultItemsExistAndBiometricsUnavailable() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val unavailableBiometric =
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
                    biometricAuthenticator = unavailableBiometric,
                    onBackClick = {},
                    hasExistingProtectedVaultItems = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_sheet").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag(AppLockTestTags.FEEDBACK_BANNER).assertIsDisplayed()
        composeRule
            .onNodeWithText("Private Vault already contains protected messages", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun appLockRoute_biometricUnlockToggle_requiresPinAuth_andRoutesPinOnlyActions() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        var biometricResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Succeeded
        var biometricPromptCount = 0
        val fakeBiometric =
            createAvailableBiometric(
                onAuthenticate = { biometricPromptCount += 1 },
                resultProvider = { biometricResult },
            )

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(authSessionManager = authSession, biometricAuthenticator = fakeBiometric, onBackClick = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isBiometricUnlockEnabled.value)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        composeRule.enterPinAndSubmit("7391")
        composeRule.enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            authSession.isPinConfigured.value && !authSession.isBiometricUnlockEnabled.value
        }

        // Re-enable biometric unlock while App Lock is off (requires Vault PIN), then enable App Lock
        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).performClick()
        composeRule.waitForIdle()
        composeRule.enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isBiometricUnlockEnabled.value }

        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppLockEnabled.value)

        biometricResult = VaultBiometricAuthResult.Cancelled
        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isBiometricUnlockEnabled.value)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule.enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { !authSession.isBiometricUnlockEnabled.value }

        biometricPromptCount = 0
        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, biometricPromptCount)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, biometricPromptCount)
        composeRule.enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { !authSession.isAppLockEnabled.value }

        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isBiometricUnlockEnabled.value }
    }

    @Test
    fun appLockGateOverlay_whenBiometricUnlockDisabled_skipsBiometricsAndUnlocksWithPin() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2468".toCharArray())
                setAppLockEnabled(true)
                setBiometricUnlockEnabled(false)
                lockSession()
            }
        var biometricPromptCount = 0
        val fakeBiometric =
            createAvailableBiometric(
                onAuthenticate = { biometricPromptCount += 1 },
                resultProvider = { VaultBiometricAuthResult.Succeeded },
            )

        composeRule.setContent {
            MySmsTheme {
                val isAppLockEnabled by authSession.isAppLockEnabled.collectAsStateWithLifecycle()
                val isAppUnlocked by authSession.isAppUnlocked.collectAsStateWithLifecycle()
                Box(modifier = Modifier.fillMaxSize()) {
                    Text("Inbox", modifier = Modifier.testTag("underlying_inbox_content"))
                    if (isAppLockEnabled && !isAppUnlocked) {
                        AppLockGateOverlay(authSession, fakeBiometric, appName = "PrivateSMS")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, biometricPromptCount)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.GATE_BIOMETRIC_BTN).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)

        composeRule.enterPinAndSubmit("2468")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isAppUnlocked.value }
        composeRule.waitForIdle()

        assertEquals(0, biometricPromptCount)
        assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.GATE_OVERLAY).fetchSemanticsNodes().size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AppLockBiometricOptOutRegressionTest {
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
    fun biometricUnlockSwitch_whenLockedWithPin_rejectsWrongPinShowsErrorAndEnablesOnValidPin() {
        var nowMillis = 40_000L
        val authSession =
            VaultAuthSessionManager(clockMillis = { nowMillis }, pbkdf2Iterations = 10_000).apply {
                configureVaultPin("7391".toCharArray(), hasExistingProtectedVaultItems = false)
                setBiometricUnlockEnabled(false)
                lockSession()
            }
        var biometricPromptCount = 0
        val fakeBiometric =
            createAvailableBiometric(
                onAuthenticate = { biometricPromptCount += 1 },
                resultProvider = { VaultBiometricAuthResult.Succeeded },
            )

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(authSessionManager = authSession, biometricAuthenticator = fakeBiometric, onBackClick = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertFalse(authSession.isBiometricUnlockEnabled.value)
        assertEquals(0, biometricPromptCount)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)

        composeRule.enterPinAndSubmit("1111")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.failedAttempts.value == 1 }
        composeRule.onNodeWithText("Incorrect Vault PIN. Try again.").assertIsDisplayed()
        assertFalse(authSession.isBiometricUnlockEnabled.value)

        nowMillis += authSession.remainingThrottleMillis(nowMillis) + 2_000L
        composeRule.enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isBiometricUnlockEnabled.value }
        assertTrue(authSession.isBiometricUnlockEnabled.value)
        assertEquals(0, biometricPromptCount)
    }

    @Test
    fun biometricUnlockSwitch_whenVaultUnlockedReal_enablesDirectlyWithoutPinSheet() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureVaultPin("7391".toCharArray(), hasExistingProtectedVaultItems = false)
                setBiometricUnlockEnabled(false)
                assertTrue(unlockVaultWithPin("7391".toCharArray()))
            }
        var biometricPromptCount = 0
        val fakeBiometric =
            createAvailableBiometric(
                onAuthenticate = { biometricPromptCount += 1 },
                resultProvider = { VaultBiometricAuthResult.Succeeded },
            )

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(authSessionManager = authSession, biometricAuthenticator = fakeBiometric, onBackClick = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(authSession.isBiometricUnlockEnabled.value)
        assertEquals(0, biometricPromptCount)
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_sheet").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Biometric unlock enabled for App Lock.").assertIsDisplayed()
    }

    @Test
    fun recoverHiddenVaultButton_whenBiometricDisabledWithPin_opensPinSheetWithZeroBiometricPrompts() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureVaultPin("2468".toCharArray(), hasExistingProtectedVaultItems = false)
                setHideVaultEntryPoints(true)
                setBiometricUnlockEnabled(false)
                lockSession()
            }
        var biometricPromptCount = 0
        val fakeBiometric =
            createAvailableBiometric(
                onAuthenticate = { biometricPromptCount += 1 },
                resultProvider = { VaultBiometricAuthResult.Succeeded },
            )

        composeRule.setContent {
            MySmsTheme {
                AppLockRoute(authSessionManager = authSession, biometricAuthenticator = fakeBiometric, onBackClick = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.RECOVER_HIDDEN_VAULT_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(0, biometricPromptCount)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_pin_key_biometric").fetchSemanticsNodes().size)

        composeRule.enterPinAndSubmit("2468")
        composeRule.waitUntil(timeoutMillis = 5_000L) { !authSession.isHideVaultEntryPointsEnabled.value }
        assertEquals(0, biometricPromptCount)
        assertFalse(authSession.isHideVaultEntryPointsEnabled.value)
    }
}

private fun createAvailableBiometric(
    onAuthenticate: () -> Unit,
    resultProvider: () -> VaultBiometricAuthResult,
): VaultBiometricAuthenticator =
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
            onAuthenticate()
            onResult(resultProvider())
        }
    }

private fun androidx.compose.ui.test.junit4.ComposeTestRule.enterPinAndSubmit(pin: String) {
    pin.forEach { digit ->
        onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
    }
    onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
    waitForIdle()
}
